package io.aimobix.vpn.engine.dnstunnel

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import io.aimobix.vpn.engine.core.MethodCapabilities
import io.aimobix.vpn.engine.core.VpnMethodEngine
import io.aimobix.vpn.model.GlobalVpnPolicy
import io.aimobix.vpn.model.LogCategory
import io.aimobix.vpn.model.ServerConfigItem
import io.aimobix.vpn.model.VpnMethodDescriptor
import io.aimobix.vpn.mozilla.Tun2Socks
import io.aimobix.vpn.service.AppLog
import io.aimobix.vpn.service.ConnectTrace
import io.aimobix.vpn.service.VpnStateBus
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * DNS method: a DNS tunnel (dnstt or Slipstream) for when international links are cut and only
 * DNS still gets out. The tunnel client (lib/<abi>/libdnstt.so or libslipstream.so, executables)
 * reaches the server through a public resolver; sing-box turns the tunnel into a local SOCKS port
 * and the TUN goes through the same hev-socks5-tunnel bridge the V2Ray method uses.
 *
 * Resolvers are picked automatically: the ones that worked last time for this config, the
 * config's own, the bundled Iranian list and public ones, each checked with a real query under
 * the tunnel domain, and then a real request through the tunnel.
 */
class DnsTunnelEngine : VpnMethodEngine {
    override val descriptor = VpnMethodDescriptor(
        id = ID,
        nameFa = "DNS",
        nameEn = "DNS",
        engineTag = "dnstt / slipstream",
        supportsConfigs = true,
        supportsMethodSettings = false,
        supportsAuthWebView = false,
        isAvailable = true,
        isComingSoon = false,
    )

    override val capabilities = MethodCapabilities(
        supportsCustomAdBlockList = false,
        supportsEncryptedDns = false,
        supportsIpv6Dns = false,
        supportsSplitTunnel = true,
        supportsAutoMtu = false,
        hasBuiltInAdFilter = false,
        isVpnTunnel = true,
    )

    override val isCoreBundled: Boolean get() = true

    @Volatile private var client: Process? = null
    @Volatile private var front: Process? = null
    @Volatile private var tunDescriptor: ParcelFileDescriptor? = null
    @Volatile private var tunUp = false
    @Volatile private var activeName = ""
    @Volatile private var cachedItems: List<ServerConfigItem> = emptyList()
    /** Best resolver round trip per profile id (0 = none answered). */
    private val delays = ConcurrentHashMap<String, Int>()

    private fun appContext(): Context? = io.aimobix.vpn.AimobixApp.appContextOrNull

    // ------------------------------------------------------------------ storage

    private fun prefs(c: Context) = c.getSharedPreferences("dns_method", Context.MODE_PRIVATE)

    fun profiles(c: Context): List<DnsTunnelProfile> = runCatching {
        val arr = JSONArray(prefs(c).getString(KEY_PROFILES, "[]"))
        (0 until arr.length()).map { DnsTunnelProfile.fromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun saveProfiles(c: Context, list: List<DnsTunnelProfile>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs(c).edit().putString(KEY_PROFILES, arr.toString()).apply()
    }

    fun listUrls(c: Context): List<String> =
        (DEFAULT_LIST_URLS + prefs(c).getString(KEY_LISTS, "").orEmpty().split('\n'))
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    private fun saveListUrls(c: Context, urls: List<String>) {
        prefs(c).edit().putString(KEY_LISTS, urls.filter { it !in DEFAULT_LIST_URLS }.distinct().joinToString("\n")).apply()
    }

    private fun selectedId(c: Context) = prefs(c).getString(KEY_SELECTED, "").orEmpty()

    private fun selectedProfile(c: Context): DnsTunnelProfile? {
        val list = profiles(c)
        return list.firstOrNull { it.id == selectedId(c) }
            ?: list.filter { (delays[it.id] ?: 0) > 0 }.minByOrNull { delays[it.id] ?: Int.MAX_VALUE }
            ?: list.firstOrNull()
    }

    /** Resolvers that carried this profile before, best first (cached so they work offline). */
    private fun goodResolvers(c: Context, id: String): List<String> =
        prefs(c).getString("good_$id", "").orEmpty().split(',').filter { it.isNotBlank() }

    private fun rememberResolver(c: Context, id: String, resolver: String) {
        val list = (listOf(resolver) + goodResolvers(c, id)).distinct().take(8)
        prefs(c).edit().putString("good_$id", list.joinToString(",")).apply()
    }

    class AddResult(val added: Int, val unsupported: Int, val encrypted: Int, val error: String = "")

    /** Pasted configs, or a list URL (fetched now, cached, and refreshed by "Update"). */
    suspend fun addFromText(c: Context, text: String): AddResult = withContext(Dispatchers.IO) {
        val input = text.trim()
        if (input.isEmpty()) return@withContext AddResult(0, 0, 0, "empty")
        val r = if (DnsTunnelLinks.isListUrl(input)) {
            val body = runCatching { fetch(input) }.getOrElse { return@withContext AddResult(0, 0, 0, "list: ${it.message}") }
            cacheList(c, input, body)
            saveListUrls(c, listUrls(c) + input)
            DnsTunnelLinks.parseText(body, input)
        } else {
            DnsTunnelLinks.parseText(input)
        }
        if (r.profiles.isEmpty()) return@withContext AddResult(0, r.unsupported, r.encrypted, "none")
        val existing = profiles(c)
        saveProfiles(c, existing.filter { old -> r.profiles.none { it.id == old.id } } + r.profiles)
        if (selectedId(c).isBlank()) prefs(c).edit().putString(KEY_SELECTED, r.profiles.first().id).apply()
        AppLog.info(LogCategory.CORE, "DNS: added ${r.profiles.size} configs")
        republish(c)
        AddResult(r.profiles.size, r.unsupported, r.encrypted)
    }

    suspend fun deleteProfile(c: Context, id: String) = withContext(Dispatchers.IO) {
        saveProfiles(c, profiles(c).filter { it.id != id })
        if (selectedId(c) == id) prefs(c).edit().remove(KEY_SELECTED).apply()
        delays.remove(id)
        republish(c)
    }

    private fun fetch(url: String): String {
        val client = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
        client.newCall(Request.Builder().url(url).header("User-Agent", "ShadowVPN").build()).execute().use { r ->
            check(r.isSuccessful) { "HTTP ${r.code}" }
            return r.body?.string().orEmpty()
        }
    }

    private fun cacheDir(c: Context) = File(c.filesDir, "dns-lists").apply { mkdirs() }

    private fun cacheList(c: Context, url: String, body: String) {
        runCatching { File(cacheDir(c), "list_" + url.hashCode().toUInt().toString(16) + ".txt").writeText(body) }
    }

    /** Bundled configs + every list URL (fetched when the internet is open, cached otherwise). */
    private fun refreshLists(c: Context) {
        var list = profiles(c)
        val bundled = runCatching { c.assets.open("dnstunnel/configs.txt").bufferedReader().readText() }.getOrDefault("")
        val sources = ArrayList<Pair<String, String>>()
        if (bundled.isNotBlank()) sources += "bundled" to bundled
        for (url in listUrls(c)) {
            val body = runCatching { fetch(url).also { cacheList(c, url, it) } }.getOrElse {
                AppLog.warn(LogCategory.CORE, "DNS list update failed ($url): ${it.message}")
                runCatching { File(cacheDir(c), "list_" + url.hashCode().toUInt().toString(16) + ".txt").readText() }.getOrNull()
            } ?: continue
            sources += url to body
        }
        for ((src, body) in sources) {
            val parsed = DnsTunnelLinks.parseText(body, src).profiles
            if (parsed.isEmpty()) continue
            list = list.filter { it.source != src || parsed.any { p -> p.id == it.id } }
                .filter { old -> parsed.none { it.id == old.id } } + parsed
        }
        saveProfiles(c, list)
        prefs(c).edit().putLong(KEY_LISTS_AT, System.currentTimeMillis()).apply()
        // Fresh resolver list from the repository when reachable.
        runCatching { fetch(RESOLVERS_URL) }.getOrNull()?.takeIf { DnsTunnelLinks.parseResolvers(it).size > 50 }?.let {
            runCatching { File(cacheDir(c), "resolvers-ir.json").writeText(it) }
        }
    }

    private fun iranResolvers(c: Context): List<DnsResolver> {
        val cached = runCatching { File(cacheDir(c), "resolvers-ir.json").readText() }.getOrNull()
        val text = cached ?: runCatching { c.assets.open("dnstunnel/resolvers-ir.json").bufferedReader().readText() }.getOrDefault("")
        return DnsTunnelLinks.parseResolvers(text)
    }

    // ------------------------------------------------------------------ sheet rows

    private fun items(c: Context): List<ServerConfigItem> {
        val sel = selectedProfile(c)?.id.orEmpty()
        return profiles(c).map { p ->
            val d = delays[p.id]
            ServerConfigItem(
                tag = p.id,
                type = p.transport,
                serverHost = p.domain,
                serverPort = 53,
                delayMs = if (d != null && d > 0) d else 0,
                consecutiveFailures = if (d == 0) 1 else 0,
                isSelected = p.id == sel,
                isLantern = false,
                protocolBadge = p.transportLabel,
                serverName = p.name,
            )
        }
    }

    private fun republish(c: Context) {
        cachedItems = items(c)
        VpnStateBus.updateServerConfigs(cachedItems, selectedProfile(c)?.id ?: "", methodId = ID)
    }

    override suspend fun refreshConfig() {
        val c = appContext() ?: return
        withContext(Dispatchers.IO) { republish(c) }
    }

    override suspend fun refreshServerConfigs(fetchRemote: Boolean, protocolFilter: String): List<ServerConfigItem> =
        withContext(Dispatchers.IO) {
            val c = appContext() ?: return@withContext emptyList()
            if (fetchRemote) {
                VpnStateBus.setTestingConfigs(true, ID, emptySet())
                try {
                    refreshLists(c)
                    republish(c)
                    testServerConfigs(protocolFilter)
                } finally {
                    VpnStateBus.setTestingConfigs(false, ID, emptySet())
                    republish(c)
                }
            } else {
                republish(c)
                // Free public config lists: fetched on their own when the list is empty or old
                // (the internet may be open now), cached for when it is not.
                val age = System.currentTimeMillis() - prefs(c).getLong(KEY_LISTS_AT, 0L)
                if (!isRunning() && (profiles(c).isEmpty() || age > LISTS_MAX_AGE_MS)) {
                    runCatching { refreshLists(c) }
                    republish(c)
                }
            }
            cachedItems
        }

    /** "Ping" = the best resolver round trip to each tunnel's name server. */
    override suspend fun testServerConfigs(protocolFilter: String) {
        val c = appContext() ?: return
        val list = profiles(c)
        if (list.isEmpty()) return
        val tags = list.map { it.id }.toSet()
        VpnStateBus.setTestingConfigs(true, ID, tags)
        cachedItems = cachedItems.map { it.copy(isTesting = true) }
        VpnStateBus.updateServerConfigs(cachedItems, selectedProfile(c)?.id ?: "", methodId = ID)
        try {
            val gate = Semaphore(4)
            coroutineScope {
                list.map { p -> async(Dispatchers.IO) { gate.withPermit { measure(c, p) } } }.awaitAll()
            }
        } finally {
            VpnStateBus.setTestingConfigs(false, ID, tags)
            republish(c)
        }
    }

    override suspend fun testSingleServerConfig(tag: String) {
        val c = appContext() ?: return
        val p = profiles(c).firstOrNull { it.id == tag } ?: return
        VpnStateBus.setSingleServerTesting(tag, true, ID)
        try {
            withContext(Dispatchers.IO) { measure(c, p) }
        } finally {
            VpnStateBus.setSingleServerTesting(tag, false, ID)
            republish(c)
        }
    }

    private suspend fun measure(c: Context, p: DnsTunnelProfile) {
        val found = scanResolvers(c, p, want = 1, sample = 120)
        val ms = found.firstOrNull()?.second ?: 0
        delays[p.id] = ms
        cachedItems = cachedItems.map {
            if (it.tag == p.id) it.copy(delayMs = ms, consecutiveFailures = if (ms > 0) 0 else 1, isTesting = false) else it
        }
        VpnStateBus.updateServerConfigs(cachedItems, selectedProfile(c)?.id ?: "", methodId = ID)
    }

    /**
     * Resolvers that reach [p]'s name server, fastest first: remembered ones, the config's own,
     * public ones and a random sample of the bundled Iranian list, queried in parallel.
     */
    private suspend fun scanResolvers(c: Context, p: DnsTunnelProfile, want: Int, sample: Int): List<Pair<String, Int>> =
        withContext(Dispatchers.IO) {
            val remembered = goodResolvers(c, p.id).mapNotNull { toResolver(it) }
            val own = p.resolvers.mapNotNull { toResolver(it) }
            val iran = iranResolvers(c).shuffled().take(sample)
            val ordered = (remembered + own + DnsTunnelLinks.GLOBAL_RESOLVERS + iran).distinctBy { it.address }
            val found = java.util.Collections.synchronizedList(ArrayList<Pair<String, Int>>())
            // Remembered ones first, one by one: usually the first answers and we are done.
            for (r in remembered.take(3)) {
                val ms = DnsTunnelLinks.probeResolver(r, p.domain, 2500)
                if (ms > 0) found += r.address to ms
            }
            if (found.size >= want) return@withContext found.sortedBy { it.second }
            val gate = Semaphore(48)
            coroutineScope {
                ordered.map { r ->
                    async(Dispatchers.IO) {
                        if (found.size >= want + 4) return@async
                        gate.withPermit {
                            if (found.size >= want + 4) return@withPermit
                            val ms = DnsTunnelLinks.probeResolver(r, p.domain, 2500)
                            if (ms > 0) found += r.address to ms
                        }
                    }
                }.awaitAll()
            }
            found.distinctBy { it.first }.sortedBy { it.second }
        }

    private fun toResolver(s: String): DnsResolver? {
        val ip = s.substringBefore(':').trim()
        if (!Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(ip)) return null
        return DnsResolver(ip, port = s.substringAfter(':', "53").toIntOrNull() ?: 53)
    }

    override suspend fun selectServerConfig(tag: String, protocolFilter: String?) {
        val c = appContext() ?: return
        withContext(Dispatchers.IO) {
            if (profiles(c).any { it.id == tag }) prefs(c).edit().putString(KEY_SELECTED, tag).apply()
            VpnStateBus.setSelectedConfigTag(tag, ID)
            republish(c)
        }
    }

    override fun selectedServerTag(): String {
        val c = appContext() ?: return ""
        return selectedProfile(c)?.id ?: ""
    }

    // ------------------------------------------------------------------ processes

    private fun lib(c: Context, name: String) = File(c.applicationInfo.nativeLibraryDir, name)

    private fun launch(cmd: List<String>, dir: File, log: File, tag: String): Process {
        val p = ProcessBuilder(cmd)
            .directory(dir)
            .redirectErrorStream(true)
            .apply {
                environment()["HOME"] = dir.absolutePath
                environment()["GODEBUG"] = "netdns=go"
            }
            .start()
        Thread({ runCatching { log.outputStream().use { out -> p.inputStream.copyTo(out) } } }, tag).apply { isDaemon = true }.start()
        return p
    }

    private fun Process.alive(): Boolean = try { exitValue(); false } catch (_: IllegalThreadStateException) { true }

    private fun freePort(): Int = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private suspend fun waitPort(port: Int, p: Process, timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (!p.alive()) return false
            if (runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 300) } }.isSuccess) return true
            delay(150)
        }
        return false
    }

    private fun readTail(f: File): String = runCatching { f.readText().takeLast(500).trim() }.getOrDefault("")

    private fun bootstrapDns(c: Context): String = runCatching {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val nets = cm.allNetworks.filter {
            val caps = cm.getNetworkCapabilities(it)
            caps != null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        val active = cm.activeNetwork?.takeIf { it in nets } ?: nets.firstOrNull()
        val dns = active?.let { cm.getLinkProperties(it)?.dnsServers }.orEmpty()
        (dns.firstOrNull { it is java.net.Inet4Address } ?: dns.firstOrNull())?.hostAddress
    }.getOrNull()?.substringBefore('%')?.takeIf { it.isNotBlank() } ?: "8.8.8.8"

    /** One attempt: tunnel client through [resolver] (or DoH/DoT) + sing-box front + a real request. */
    private suspend fun tryPath(
        c: Context, p: DnsTunnelProfile, dir: File, resolver: String?, doh: String?, dot: String?, socksPort: Int,
    ): Int {
        stopCore()
        val binName = if (p.transport == "slipstream") "libslipstream.so" else "libdnstt.so"
        val bin = lib(c, binName)
        if (!bin.exists()) throw IllegalStateException("DNS: the ${p.transportLabel} client is missing from this build")
        val tunnelPort = freePort()
        val certFile = if (p.cert.isNotBlank()) File(dir, "slipstream-cert.pem").apply { writeText(p.cert) }.absolutePath else null
        val clientLog = File(dir, "tunnel.log")
        val cmd = DnsTunnelLinks.clientArgs(p, bin.absolutePath, tunnelPort, resolver, doh, dot, certFile)
        val cp = launch(cmd, dir, clientLog, "dns-tunnel-log")
        client = cp
        if (!waitPort(tunnelPort, cp, 8_000)) {
            AppLog.warn(LogCategory.CORE, "DNS tunnel client did not listen: ${readTail(clientLog)}")
            stopCore()
            return 0
        }
        val cfg = File(dir, "front.json")
        cfg.writeText(DnsTunnelLinks.buildFrontConfig(p, socksPort, tunnelPort, bootstrapDns(c), hijackDns = true).toString())
        val sb = lib(c, "libsingbox.so")
        val fp = launch(listOf(sb.absolutePath, "run", "-c", cfg.absolutePath, "-D", dir.absolutePath), dir, File(dir, "sing-box.log"), "dns-front-log")
        front = fp
        if (!waitPort(socksPort, fp, 8_000)) {
            AppLog.warn(LogCategory.CORE, "DNS front did not start: ${readTail(File(dir, "sing-box.log"))}")
            stopCore()
            return 0
        }
        val ms = probeThrough(socksPort)
        if (ms <= 0) {
            AppLog.warn(LogCategory.CORE, "DNS path ${resolver ?: doh ?: dot} gave no traffic. ${readTail(clientLog)}")
            stopCore()
        }
        return ms
    }

    override suspend fun start(
        vpnService: VpnService,
        createBuilder: () -> VpnService.Builder,
        policy: GlobalVpnPolicy,
    ) = withContext(Dispatchers.IO) {
        val c = vpnService.applicationContext
        stopCore()
        val profile = selectedProfile(c)
            ?: throw IllegalStateException("DNS: no config yet — add a DNSTT / Slipstream config in Servers & configs")
        val dir = File(c.filesDir, "dnstunnel").apply { mkdirs() }
        val socksPort = freePort()

        ConnectTrace.record("DNS: finding resolvers for ${profile.domain}")
        val found = scanResolvers(c, profile, want = 4, sample = 400)
        ConnectTrace.record("DNS: ${found.size} resolvers answer; trying the tunnel")
        var okMs = 0
        var used = ""
        for ((res, _) in found.take(6)) {
            ConnectTrace.record("DNS: trying $res")
            okMs = tryPath(c, profile, dir, res, null, null, socksPort)
            if (okMs > 0) { used = res; break }
        }
        if (okMs <= 0 && profile.transport == "dnstt") {
            for (doh in DnsTunnelLinks.DOH_FALLBACKS) {
                ConnectTrace.record("DNS: trying DoH $doh")
                okMs = tryPath(c, profile, dir, null, doh, null, socksPort)
                if (okMs > 0) { used = doh; break }
            }
            if (okMs <= 0) for (dot in DnsTunnelLinks.DOT_FALLBACKS) {
                ConnectTrace.record("DNS: trying DoT $dot")
                okMs = tryPath(c, profile, dir, null, null, dot, socksPort)
                if (okMs > 0) { used = dot; break }
            }
        }
        if (okMs <= 0) {
            stopCore()
            throw IllegalStateException(
                if (found.isEmpty()) "DNS: no resolver reaches ${profile.domain}. The config may be dead or the domain blocked; try another config."
                else "DNS: resolvers answer but the tunnel carried no traffic (${profile.name}). Try another config.",
            )
        }
        if (!used.startsWith("https://") && used.count { it == '.' } == 3 && !used.endsWith(":853")) rememberResolver(c, profile.id, used)
        delays[profile.id] = okMs

        val hevConfig = File(dir, "tun2socks.yml")
        hevConfig.writeText(
            """
            tunnel:
              mtu: $MTU
              ipv4: 172.19.0.1
              ipv6: 'fdfe:dcba:9876::1'
            socks5:
              port: $socksPort
              address: 127.0.0.1
              udp: 'udp'
            misc:
              task-stack-size: 81920
              log-level: warn
            """.trimIndent(),
        )
        if (Tun2Socks.running) runCatching { Tun2Socks.stop() }
        val builder = createBuilder()
            .setSession("Shadow VPN")
            .setMtu(MTU)
            .addAddress("172.19.0.1", 30)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("172.19.0.2")
            .addAddress("fdfe:dcba:9876::1", 126)
            .addRoute("::", 0)
        builder.addDisallowedApplication(c.packageName)
        for (pkg in policy.effectiveExcludedPackages(c.packageName)) {
            runCatching { builder.addDisallowedApplication(pkg) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        val tun = builder.establish()
            ?: run { stopCore(); throw IllegalStateException("VPN permission was revoked before TUN establishment") }
        try {
            if (!Tun2Socks.start(hevConfig.absolutePath, tun)) throw IllegalStateException("DNS TUN bridge did not start")
            tunDescriptor = tun
        } catch (t: Throwable) {
            runCatching { tun.close() }
            stopCore()
            throw t
        }
        tunUp = true
        activeName = profile.name
        ConnectTrace.record("DNS connected (${profile.name} via $used, ${okMs}ms)")
        republish(c)
    }

    /** One request through the local SOCKS port (slow links: generous timeouts); ms or 0. */
    private fun probeThrough(port: Int): Int {
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port)))
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .build()
        for (url in listOf("http://cp.cloudflare.com/generate_204", "http://www.gstatic.com/generate_204")) {
            val t0 = SystemClock.elapsedRealtime()
            val ok = runCatching {
                client.newCall(Request.Builder().url(url).build()).execute().use { it.code in 200..399 }
            }.getOrElse {
                AppLog.warn(LogCategory.CORE, "DNS probe $url failed: ${it.message}")
                false
            }
            if (ok) return (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
        }
        return 0
    }

    private fun stopCore() {
        front?.let { runCatching { it.destroy() } }
        client?.let { runCatching { it.destroy() } }
        front = null
        client = null
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        if (tunUp || tunDescriptor != null) runCatching { Tun2Socks.stop() }
        runCatching { tunDescriptor?.close() }
        tunDescriptor = null
        stopCore()
        tunUp = false
        activeName = ""
        ConnectTrace.record("DNS stopped")
        Unit
    }

    override fun isRunning(): Boolean = tunUp && client?.alive() == true && front?.alive() == true

    override fun currentLocation(): String = activeName

    companion object {
        const val ID = "dns"
        private const val KEY_PROFILES = "profiles"
        private const val KEY_LISTS = "lists"
        private const val KEY_SELECTED = "selected"
        private const val KEY_LISTS_AT = "lists_at"
        private const val LISTS_MAX_AGE_MS = 6L * 3600_000
        private const val MTU = 1500
        val DEFAULT_LIST_URLS: List<String> = listOf(
            DEFAULT_LIST_URL,
            // Public collectors of free SlipNet configs (fetched at run time, nothing copied into this repo):
            // Surfboardv2ray/test-slip (MIT) and RaminTabriz/V2rayCollector (Telegram channel collectors).
            "https://raw.githubusercontent.com/Surfboardv2ray/test-slip/main/tg/config.txt",
            "https://raw.githubusercontent.com/RaminTabriz/V2rayCollector/main/%F0%9F%93%A1%20telegram/AzadNet/%F0%9F%95%B8%EF%B8%8F%20Slipnet.txt",
            "https://raw.githubusercontent.com/RaminTabriz/V2rayCollector/main/%F0%9F%93%A1%20telegram/v2rayngvpn/%F0%9F%95%B8%EF%B8%8F%20Slipnet.txt",
        )
        /** Shadow VPN's own public list (empty until genuinely public configs are added). */
        const val DEFAULT_LIST_URL = "https://raw.githubusercontent.com/sahandmarami/ShadowVPN/main/engine/dnstunnel/configs.txt"
        const val RESOLVERS_URL = "https://raw.githubusercontent.com/sahandmarami/ShadowVPN/main/engine/dnstunnel/resolvers-ir.json"
    }
}
