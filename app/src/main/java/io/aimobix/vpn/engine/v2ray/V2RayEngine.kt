package io.aimobix.vpn.engine.v2ray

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
 * V2Ray method: the user's own configs (vless / vmess / trojan / shadowsocks / hysteria2 /
 * tuic share links or a subscription URL) run by the sing-box core — the same core Hiddify
 * uses — shipped as an executable (lib/<abi>/libsingbox.so, sing-box release binary, GPL-3).
 *
 * sing-box serves a local SOCKS5 port; the TUN goes through the same hev-socks5-tunnel bridge
 * the Mozilla method uses. DNS from the TUN (172.19.0.2) is answered by sing-box through the
 * proxy. This app is excluded from its own VPN, so sing-box's own sockets go out directly.
 */
class V2RayEngine : VpnMethodEngine {
    override val descriptor = VpnMethodDescriptor(
        id = ID,
        nameFa = "V2Ray",
        nameEn = "V2Ray",
        engineTag = "sing-box",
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

    @Volatile private var process: Process? = null
    @Volatile private var tunDescriptor: ParcelFileDescriptor? = null
    @Volatile private var tunUp = false
    @Volatile private var activeName = ""
    @Volatile private var cachedItems: List<ServerConfigItem> = emptyList()
    /** Last measured delay per profile id (0 = failed), kept across sheet refreshes. */
    private val delays = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private fun appContext(): Context? = io.aimobix.vpn.AimobixApp.appContextOrNull

    // ------------------------------------------------------------------ storage

    private fun prefs(c: Context) = c.getSharedPreferences("v2ray_method", Context.MODE_PRIVATE)

    fun profiles(c: Context): List<V2RayProfile> = runCatching {
        val arr = JSONArray(prefs(c).getString(KEY_PROFILES, "[]"))
        (0 until arr.length()).map { V2RayProfile.fromJson(arr.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    private fun saveProfiles(c: Context, list: List<V2RayProfile>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs(c).edit().putString(KEY_PROFILES, arr.toString()).apply()
    }

    fun subscriptions(c: Context): List<String> =
        prefs(c).getString(KEY_SUBS, "").orEmpty().split('\n').map { it.trim() }.filter { it.isNotEmpty() }

    private fun saveSubscriptions(c: Context, subs: List<String>) {
        prefs(c).edit().putString(KEY_SUBS, subs.distinct().joinToString("\n")).apply()
    }

    private fun selectedId(c: Context): String = prefs(c).getString(KEY_SELECTED, "").orEmpty()

    private fun selectedProfile(c: Context): V2RayProfile? {
        val list = profiles(c)
        val id = selectedId(c)
        return list.firstOrNull { it.id == id }
            ?: list.filter { (delays[it.id] ?: 0) > 0 }.minByOrNull { delays[it.id] ?: Int.MAX_VALUE }
            ?: list.firstOrNull()
    }

    class AddResult(val added: Int, val failed: Int, val error: String = "")

    /**
     * Adds share links, a block of pasted text, or a subscription URL (fetched now and
     * remembered so "Update" refreshes it). Returns how many configs were added.
     */
    suspend fun addFromText(c: Context, text: String): AddResult = withContext(Dispatchers.IO) {
        val input = text.trim()
        if (input.isEmpty()) return@withContext AddResult(0, 0, "empty")
        val (links, sub) = if (V2RayLinks.isSubscriptionUrl(input)) {
            val body = runCatching { fetchSubscription(input) }.getOrElse {
                return@withContext AddResult(0, 0, "subscription: ${it.message}")
            }
            V2RayLinks.extractLinks(body) to input
        } else {
            V2RayLinks.extractLinks(input) to ""
        }
        if (links.isEmpty()) return@withContext AddResult(0, 0, "no links")
        val (parsed, failed) = V2RayLinks.toProfiles(links, sub)
        val existing = profiles(c)
        val merged = (existing.filter { old -> parsed.none { it.id == old.id } } + parsed)
        saveProfiles(c, merged)
        if (sub.isNotEmpty()) saveSubscriptions(c, subscriptions(c) + sub)
        if (selectedId(c).isBlank() && parsed.isNotEmpty()) prefs(c).edit().putString(KEY_SELECTED, parsed.first().id).apply()
        AppLog.info(LogCategory.CORE, "V2Ray: added ${parsed.size} configs ($failed unsupported)")
        republish(c)
        AddResult(parsed.size, failed)
    }

    suspend fun deleteProfile(c: Context, id: String) = withContext(Dispatchers.IO) {
        saveProfiles(c, profiles(c).filter { it.id != id })
        if (selectedId(c) == id) prefs(c).edit().remove(KEY_SELECTED).apply()
        delays.remove(id)
        republish(c)
    }

    private fun fetchSubscription(url: String): String {
        val client = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
        val req = Request.Builder().url(url).header("User-Agent", "v2rayNG/1.9.0").build()
        client.newCall(req).execute().use { r ->
            check(r.isSuccessful) { "HTTP ${r.code}" }
            return r.body?.string().orEmpty()
        }
    }

    private fun refreshSubscriptions(c: Context) {
        val subs = subscriptions(c)
        if (subs.isEmpty()) return
        var list = profiles(c)
        for (sub in subs) {
            val body = runCatching { fetchSubscription(sub) }.onFailure {
                AppLog.warn(LogCategory.CORE, "V2Ray subscription update failed: ${it.message}")
            }.getOrNull() ?: continue
            val (parsed, _) = V2RayLinks.toProfiles(V2RayLinks.extractLinks(body), sub)
            if (parsed.isEmpty()) continue
            list = list.filter { it.subscription != sub } + parsed
        }
        saveProfiles(c, list)
    }

    // ------------------------------------------------------------------ sheet rows

    private fun items(c: Context): List<ServerConfigItem> {
        val sel = selectedProfile(c)?.id.orEmpty()
        return profiles(c).map { p ->
            val d = delays[p.id]
            ServerConfigItem(
                tag = p.id,
                type = p.protocol,
                serverHost = p.host,
                serverPort = p.port,
                delayMs = if (d != null && d > 0) d else 0,
                consecutiveFailures = if (d == 0) 1 else 0,
                isSelected = p.id == sel,
                isLantern = false,
                protocolBadge = p.protocolLabel,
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
                    refreshSubscriptions(c)
                    republish(c)
                    testServerConfigs(protocolFilter)
                } finally {
                    VpnStateBus.setTestingConfigs(false, ID, emptySet())
                    republish(c)
                }
            } else {
                republish(c)
            }
            cachedItems
        }

    override suspend fun testServerConfigs(protocolFilter: String) {
        val c = appContext() ?: return
        val list = profiles(c)
        if (list.isEmpty()) return
        val tags = list.map { it.id }.toSet()
        VpnStateBus.setTestingConfigs(true, ID, tags)
        cachedItems = cachedItems.map { it.copy(isTesting = true) }
        VpnStateBus.updateServerConfigs(cachedItems, selectedProfile(c)?.id ?: "", methodId = ID)
        try {
            measure(c, list)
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
            measure(c, listOf(p))
        } finally {
            VpnStateBus.setSingleServerTesting(tag, false, ID)
            republish(c)
        }
    }

    /**
     * Real delay test: a throwaway sing-box with every profile as an outbound and the Clash
     * API answering /proxies/t<i>/delay (an HTTPS request through each server).
     */
    private suspend fun measure(c: Context, list: List<V2RayProfile>) = withContext(Dispatchers.IO) {
        val dir = File(c.filesDir, "v2ray-test").apply { mkdirs() }
        val apiPort = freePort()
        val cfg = File(dir, "config.json")
        cfg.writeText(V2RayLinks.buildTestConfig(list, bootstrapDns(c), "127.0.0.1:$apiPort").toString())
        val p = runCatching { launch(c, cfg, dir, File(dir, "test.log")) }.getOrElse {
            AppLog.warn(LogCategory.CORE, "V2Ray test core failed: ${it.message}")
            return@withContext
        }
        try {
            if (!waitPort(apiPort, p, 6_000)) {
                AppLog.warn(LogCategory.CORE, "V2Ray test core did not open its API: ${readTail(File(dir, "test.log"))}")
                return@withContext
            }
            val client = OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .build()
            val url = java.net.URLEncoder.encode(V2RayLinks.TEST_URL, "UTF-8")
            val gate = Semaphore(8)
            coroutineScope {
                list.mapIndexed { i, prof ->
                    async(Dispatchers.IO) {
                        gate.withPermit {
                            // Two tries; the second runs on a warm connection (the server name is
                            // already resolved and the handshake cached), like Hiddify's number.
                            fun once(timeout: Int): Int = runCatching {
                                val req = Request.Builder()
                                    .url("http://127.0.0.1:$apiPort/proxies/t$i/delay?timeout=$timeout&url=$url")
                                    .build()
                                client.newCall(req).execute().use { r ->
                                    val body = r.body?.string().orEmpty()
                                    if (r.isSuccessful) JSONObject(body).optInt("delay", 0) else 0
                                }
                            }.getOrDefault(0)
                            val first = once(8000)
                            val second = if (first > 0) once(5000) else 0
                            val ms = listOf(first, second).filter { it > 0 }.minOrNull() ?: 0
                            delays[prof.id] = ms
                            cachedItems = cachedItems.map { if (it.tag == prof.id) it.copy(delayMs = ms.coerceAtLeast(0), consecutiveFailures = if (ms > 0) 0 else 1, isTesting = false) else it }
                            VpnStateBus.updateServerConfigs(cachedItems, selectedProfile(c)?.id ?: "", methodId = ID)
                        }
                    }
                }.awaitAll()
            }
        } finally {
            runCatching { p.destroy() }
        }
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

    // ------------------------------------------------------------------ core process

    private fun binary(c: Context): File = File(c.applicationInfo.nativeLibraryDir, "libsingbox.so")

    private fun launch(c: Context, cfg: File, dir: File, log: File): Process {
        val bin = binary(c)
        check(bin.exists()) { "sing-box core is missing from this build" }
        val p = ProcessBuilder(bin.absolutePath, "run", "-c", cfg.absolutePath, "-D", dir.absolutePath)
            .directory(dir)
            .redirectErrorStream(true)
            .apply { environment()["HOME"] = dir.absolutePath }
            .start()
        // ProcessBuilder.Redirect needs API 26; copy the output to the log on a thread instead.
        Thread({
            runCatching {
                log.outputStream().use { out -> p.inputStream.copyTo(out) }
            }
        }, "sing-box-log").apply { isDaemon = true }.start()
        return p
    }

    private fun Process.alive(): Boolean = try {
        exitValue()
        false
    } catch (_: IllegalThreadStateException) {
        true
    }

    private fun freePort(): Int = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private suspend fun waitPort(port: Int, p: Process, timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (!p.alive()) return false
            val ok = runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 300) } }.isSuccess
            if (ok) return true
            delay(150)
        }
        return false
    }

    private fun readTail(f: File): String = runCatching { f.readText().takeLast(600).trim() }.getOrDefault("")

    /** The physical network's first DNS server, for resolving the server's own name. */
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

    override suspend fun start(
        vpnService: VpnService,
        createBuilder: () -> VpnService.Builder,
        policy: GlobalVpnPolicy,
    ) = withContext(Dispatchers.IO) {
        val c = vpnService.applicationContext
        stopCore()
        val profile = selectedProfile(c)
            ?: throw IllegalStateException("V2Ray: no config yet — add a vless/vmess/trojan link in Servers & configs")
        val dir = File(c.filesDir, "v2ray").apply { mkdirs() }
        val port = freePort()
        val cfg = File(dir, "config.json")
        val log = File(dir, "sing-box.log")
        val json = runCatching { V2RayLinks.buildConfig(profile, port, bootstrapDns(c), hijackDns = true) }
            .getOrElse { throw IllegalStateException("V2Ray: this config is not supported (${it.message})") }
        cfg.writeText(json.toString())
        ConnectTrace.record("V2Ray: starting sing-box (${profile.protocolLabel} ${profile.host}:${profile.port})")
        val p = launch(c, cfg, dir, log)
        process = p
        if (!waitPort(port, p, 8_000)) {
            val tail = readTail(log)
            stopCore()
            throw IllegalStateException("V2Ray core did not start: ${tail.ifBlank { "no output" }}")
        }

        // Real check through the proxy before the TUN takes the phone's traffic.
        ConnectTrace.record("V2Ray: checking the server")
        val okMs = probeThrough(port)
        if (okMs <= 0) {
            val tail = readTail(log)
            stopCore()
            throw IllegalStateException(
                "V2Ray: the server did not answer (${profile.name}). Try another config." +
                    if (tail.isNotBlank()) " [$tail]" else "",
            )
        }
        delays[profile.id] = okMs

        val hevConfig = File(dir, "tun2socks.yml")
        hevConfig.writeText(
            """
            tunnel:
              mtu: $MTU
              ipv4: 172.19.0.1
              ipv6: 'fdfe:dcba:9876::1'
            socks5:
              port: $port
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
            if (!Tun2Socks.start(hevConfig.absolutePath, tun)) {
                throw IllegalStateException("V2Ray TUN bridge did not start")
            }
            tunDescriptor = tun
        } catch (t: Throwable) {
            runCatching { tun.close() }
            stopCore()
            throw t
        }
        tunUp = true
        activeName = profile.name
        ConnectTrace.record("V2Ray connected (${profile.name}, ${okMs}ms)")
        republish(c)
    }

    /** One HTTPS request through the local SOCKS port; returns ms or 0. */
    private fun probeThrough(port: Int): Int {
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port)))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(14, TimeUnit.SECONDS)
            .build()
        for (url in listOf(V2RayLinks.TEST_URL, "https://www.gstatic.com/generate_204", "https://cp.cloudflare.com/generate_204")) {
            val t0 = SystemClock.elapsedRealtime()
            val ok = runCatching {
                client.newCall(Request.Builder().url(url).build()).execute().use { it.code in 200..399 }
            }.getOrElse {
                AppLog.warn(LogCategory.CORE, "V2Ray probe $url failed: ${it.message}")
                false
            }
            if (ok) return (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
        }
        return 0
    }

    private fun stopCore() {
        process?.let { p ->
            runCatching { p.destroy() }
        }
        process = null
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        if (tunUp || tunDescriptor != null) runCatching { Tun2Socks.stop() }
        runCatching { tunDescriptor?.close() }
        tunDescriptor = null
        stopCore()
        tunUp = false
        activeName = ""
        ConnectTrace.record("V2Ray stopped")
        Unit
    }

    override fun isRunning(): Boolean = tunUp && process?.alive() == true

    override fun currentLocation(): String = activeName

    companion object {
        const val ID = "v2ray"
        private const val KEY_PROFILES = "profiles"
        private const val KEY_SUBS = "subscriptions"
        private const val KEY_SELECTED = "selected"
        private const val MTU = 1500
    }
}
