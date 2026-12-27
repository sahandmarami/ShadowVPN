package io.aimobix.vpn.engine.windscribe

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
import io.aimobix.vpn.security.SecureVault
import io.aimobix.vpn.service.AppLog
import io.aimobix.vpn.service.ConnectTrace
import io.aimobix.vpn.service.VpnStateBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Windscribe method: the person's own Windscribe account (free or Pro) on Windscribe's HTTPS
 * proxies (port 443, the servers its browser extension uses), carried for the whole phone by the
 * bundled sing-box core. sing-box serves a local SOCKS port; the TUN goes through the same
 * hev-socks5-tunnel bridge as V2Ray / Mozilla. DNS runs over HTTPS through the proxy; UDP is
 * refused because the proxies carry TCP only.
 */
class WindscribeEngine : VpnMethodEngine {
    override val descriptor = VpnMethodDescriptor(
        id = ID,
        nameFa = "Windscribe",
        nameEn = "Windscribe",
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
    private val delays = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private fun appContext(): Context? = io.aimobix.vpn.AimobixApp.appContextOrNull

    // ------------------------------------------------------------------ servers

    private fun cities(c: Context): List<WindscribeApi.City> = runCatching {
        val arr = JSONArray(WindscribeAccount.prefs(c).getString(KEY_CITIES, "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val h = o.getJSONArray("hosts")
            WindscribeApi.City(
                id = o.getString("id"),
                country = o.optString("country"),
                countryCode = o.optString("cc"),
                city = o.optString("city"),
                nick = o.optString("nick"),
                proOnly = o.optBoolean("pro"),
                hosts = (0 until h.length()).map { h.getString(it) },
            )
        }
    }.getOrDefault(emptyList())

    private fun saveCities(c: Context, list: List<WindscribeApi.City>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("id", it.id).put("country", it.country).put("cc", it.countryCode)
                .put("city", it.city).put("nick", it.nick).put("pro", it.proOnly).put("hosts", JSONArray(it.hosts)))
        }
        WindscribeAccount.prefs(c).edit().putString(KEY_CITIES, arr.toString()).apply()
    }

    /** Cities this account can use (free accounts: the free ones). */
    private fun usable(c: Context): List<WindscribeApi.City> {
        val premium = WindscribeAccount.current(c)?.premium == true
        return cities(c).filter { premium || !it.proOnly }
    }

    private fun selectedId(c: Context) = WindscribeAccount.prefs(c).getString(KEY_SELECTED, "").orEmpty()

    private fun selectedCity(c: Context): WindscribeApi.City? {
        val list = usable(c)
        val id = selectedId(c)
        if (id.isNotBlank() && id != VpnMethodEngine.AUTO_SERVER_TAG) list.firstOrNull { it.id == id }?.let { return it }
        return list.filter { (delays[it.id] ?: 0) > 0 }.minByOrNull { delays[it.id] ?: Int.MAX_VALUE }
            ?: list.firstOrNull()
    }

    private fun items(c: Context): List<ServerConfigItem> {
        val sel = selectedId(c)
        return usable(c).map { city ->
            val d = delays[city.id]
            ServerConfigItem(
                tag = city.id,
                type = "https",
                country = city.country,
                countryCode = city.countryCode,
                city = listOf(city.city, city.nick).filter { it.isNotBlank() }.joinToString(" · "),
                serverHost = city.hosts.first(),
                serverPort = WindscribeApi.PROXY_PORT,
                delayMs = if (d != null && d > 0) d else 0,
                consecutiveFailures = if (d == 0) 1 else 0,
                isSelected = city.id == sel,
                isLantern = false,
                protocolBadge = if (city.proOnly) "PRO" else "HTTPS",
                serverName = WindscribeApi.label(city),
            )
        }.sortedWith(compareBy({ it.country }, { it.city }))
    }

    private fun republish(c: Context) {
        cachedItems = items(c)
        val sel = selectedId(c).ifBlank { VpnMethodEngine.AUTO_SERVER_TAG }
        VpnStateBus.updateServerConfigs(cachedItems, sel, methodId = ID)
    }

    /** Downloads the server list for the signed-in account. */
    suspend fun reloadServers(c: Context): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val acc = WindscribeAccount.refresh(c) ?: throw IllegalStateException("not signed in")
            val list = WindscribeAccount.api.servers(acc)
            if (list.isNotEmpty()) saveCities(c, list)
            republish(c)
            list.size
        }.onFailure { AppLog.warn(LogCategory.CORE, "Windscribe server list: ${it.message}") }
    }

    fun clearServers(c: Context) {
        WindscribeAccount.prefs(c).edit().remove(KEY_CITIES).remove(KEY_SELECTED).apply()
        delays.clear()
        republish(c)
    }

    override suspend fun refreshConfig() {
        val c = appContext() ?: return
        withContext(Dispatchers.IO) { republish(c) }
    }

    override suspend fun refreshServerConfigs(fetchRemote: Boolean, protocolFilter: String): List<ServerConfigItem> =
        withContext(Dispatchers.IO) {
            val c = appContext() ?: return@withContext emptyList()
            if (fetchRemote && WindscribeAccount.isSignedIn(c)) {
                VpnStateBus.setTestingConfigs(true, ID, emptySet())
                try {
                    reloadServers(c)
                    testServerConfigs(protocolFilter)
                } finally {
                    VpnStateBus.setTestingConfigs(false, ID, emptySet())
                    republish(c)
                }
            } else {
                if (cities(c).isEmpty() && WindscribeAccount.isSignedIn(c)) reloadServers(c) else republish(c)
            }
            cachedItems
        }

    override suspend fun testServerConfigs(protocolFilter: String) {
        val c = appContext() ?: return
        val list = usable(c)
        if (list.isEmpty()) return
        val tags = list.map { it.id }.toSet()
        VpnStateBus.setTestingConfigs(true, ID, tags)
        cachedItems = cachedItems.map { if (it.tag in tags) it.copy(isTesting = true) else it }
        VpnStateBus.updateServerConfigs(cachedItems, selectedId(c).ifBlank { VpnMethodEngine.AUTO_SERVER_TAG }, methodId = ID)
        try {
            measure(c, list)
        } finally {
            VpnStateBus.setTestingConfigs(false, ID, tags)
            republish(c)
        }
    }

    override suspend fun testSingleServerConfig(tag: String) {
        val c = appContext() ?: return
        val city = usable(c).firstOrNull { it.id == tag } ?: return
        VpnStateBus.setSingleServerTesting(tag, true, ID)
        try {
            measure(c, listOf(city))
        } finally {
            VpnStateBus.setSingleServerTesting(tag, false, ID)
            republish(c)
        }
    }

    /** Ping = the TLS handshake time to the city's first proxy on port 443 (best of two). */
    private suspend fun measure(c: Context, list: List<WindscribeApi.City>) = withContext(Dispatchers.IO) {
        val gate = Semaphore(10)
        coroutineScope {
            list.map { city ->
                async(Dispatchers.IO) {
                    gate.withPermit {
                        val ms = listOf(tlsPing(city.hosts.first()), tlsPing(city.hosts.first())).filter { it > 0 }.minOrNull() ?: 0
                        delays[city.id] = ms
                        cachedItems = cachedItems.map {
                            if (it.tag == city.id) it.copy(delayMs = ms, consecutiveFailures = if (ms > 0) 0 else 1, isTesting = false) else it
                        }
                        VpnStateBus.updateServerConfigs(cachedItems, selectedId(c).ifBlank { VpnMethodEngine.AUTO_SERVER_TAG }, methodId = ID)
                    }
                }
            }.awaitAll()
        }
    }

    private fun tlsPing(host: String): Int = runCatching {
        val t0 = SystemClock.elapsedRealtime()
        Socket(Proxy.NO_PROXY).use { raw ->
            raw.connect(InetSocketAddress(host, WindscribeApi.PROXY_PORT), 4000)
            raw.soTimeout = 4000
            val s = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, WindscribeApi.PROXY_PORT, true) as SSLSocket
            s.use { it.startHandshake() }
        }
        (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
    }.getOrDefault(0)

    override suspend fun selectServerConfig(tag: String, protocolFilter: String?) {
        val c = appContext() ?: return
        withContext(Dispatchers.IO) {
            WindscribeAccount.prefs(c).edit().putString(KEY_SELECTED, tag).apply()
            VpnStateBus.setSelectedConfigTag(tag, ID)
            republish(c)
        }
    }

    override fun selectedServerTag(): String {
        val c = appContext() ?: return VpnMethodEngine.AUTO_SERVER_TAG
        return selectedId(c).ifBlank { VpnMethodEngine.AUTO_SERVER_TAG }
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
        Thread({ runCatching { log.outputStream().use { out -> p.inputStream.copyTo(out) } } }, "windscribe-log")
            .apply { isDaemon = true }.start()
        return p
    }

    private fun Process.alive(): Boolean = try {
        exitValue(); false
    } catch (_: IllegalThreadStateException) {
        true
    }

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

    private fun readTail(f: File): String = runCatching { f.readText().takeLast(600).trim() }.getOrDefault("")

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
        if (!WindscribeAccount.isSignedIn(c)) {
            throw IllegalStateException("Windscribe: sign in first (Connection method → Windscribe account)")
        }
        ConnectTrace.record("Windscribe: checking the account")
        val acc = runCatching { WindscribeAccount.refresh(c) }.getOrElse {
            throw IllegalStateException("Windscribe: ${it.message}")
        } ?: throw IllegalStateException("Windscribe: the session ended, sign in again")
        if (acc.maxBytes > 0 && acc.usedBytes >= acc.maxBytes) {
            throw IllegalStateException("Windscribe: this month's free data is used up")
        }
        if (cities(c).isEmpty()) reloadServers(c)
        val city = selectedCity(c) ?: throw IllegalStateException("Windscribe: no servers for this account yet; open Servers and tap Update")
        val cred = runCatching { WindscribeAccount.credentials(c) }.getOrElse {
            throw IllegalStateException("Windscribe: could not get the proxy login (${it.message})")
        }

        val dir = File(c.filesDir, "windscribe").apply { mkdirs() }
        val port = freePort()
        val cfg = File(dir, "config.json")
        val log = File(dir, "sing-box.log")
        cfg.writeText(WindscribeApi.buildConfig(city, cred, port, bootstrapDns(c), hijackDns = true).toString())
        SecureVault.restrictFilePermissions(cfg)
        ConnectTrace.record("Windscribe: starting sing-box (${WindscribeApi.label(city)})")
        val p = launch(c, cfg, dir, log)
        process = p
        if (!waitPort(port, p, 8_000)) {
            val tail = readTail(log)
            stopCore()
            throw IllegalStateException("Windscribe core did not start: ${tail.ifBlank { "no output" }}")
        }
        ConnectTrace.record("Windscribe: checking the server")
        val okMs = probeThrough(port)
        // The config holds the proxy login; it is not needed once sing-box has read it.
        runCatching { cfg.delete() }
        if (okMs <= 0) {
            val tail = readTail(log)
            stopCore()
            delays[city.id] = 0
            throw IllegalStateException(
                "Windscribe: ${WindscribeApi.label(city)} did not answer. Pick another location." +
                    if (tail.isNotBlank()) " [$tail]" else "",
            )
        }
        delays[city.id] = okMs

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
        for (pkg in policy.effectiveExcludedPackages(c.packageName)) runCatching { builder.addDisallowedApplication(pkg) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        val tun = builder.establish()
            ?: run { stopCore(); throw IllegalStateException("VPN permission was revoked before TUN establishment") }
        try {
            if (!Tun2Socks.start(hevConfig.absolutePath, tun)) throw IllegalStateException("Windscribe TUN bridge did not start")
            tunDescriptor = tun
        } catch (t: Throwable) {
            runCatching { tun.close() }
            stopCore()
            throw t
        }
        tunUp = true
        activeName = WindscribeApi.label(city)
        ConnectTrace.record("Windscribe connected (${activeName}, ${okMs}ms)")
        republish(c)
    }

    private fun probeThrough(port: Int): Int {
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port)))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(14, TimeUnit.SECONDS)
            .build()
        for (url in listOf("https://www.gstatic.com/generate_204", "https://cp.cloudflare.com/generate_204")) {
            val t0 = SystemClock.elapsedRealtime()
            val ok = runCatching {
                client.newCall(Request.Builder().url(url).build()).execute().use { it.code in 200..399 }
            }.getOrElse {
                AppLog.warn(LogCategory.CORE, "Windscribe probe $url failed: ${it.message}")
                false
            }
            if (ok) return (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
        }
        return 0
    }

    private fun stopCore() {
        process?.let { runCatching { it.destroy() } }
        process = null
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        if (tunUp || tunDescriptor != null) runCatching { Tun2Socks.stop() }
        runCatching { tunDescriptor?.close() }
        tunDescriptor = null
        stopCore()
        tunUp = false
        activeName = ""
        ConnectTrace.record("Windscribe stopped")
        Unit
    }

    override fun isRunning(): Boolean = tunUp && process?.alive() == true

    override fun currentLocation(): String = activeName

    companion object {
        const val ID = "windscribe"
        private const val KEY_CITIES = "cities"
        private const val KEY_SELECTED = "selected"
        private const val MTU = 1500
    }
}

/**
 * The signed-in Windscribe account: the session token is kept encrypted with the Android
 * Keystore (SecureVault); the password is never stored.
 */
object WindscribeAccount {
    val api = WindscribeApi()

    data class Info(val username: String, val premium: Boolean, val usedBytes: Long, val maxBytes: Long)

    private val _info = MutableStateFlow<Info?>(null)
    val info: StateFlow<Info?> = _info.asStateFlow()

    fun prefs(c: Context) = c.getSharedPreferences("windscribe_method", Context.MODE_PRIVATE)

    private fun authHash(c: Context): String = SecureVault.decrypt(prefs(c).getString("session", "").orEmpty())

    fun isSignedIn(c: Context): Boolean = authHash(c).isNotBlank()

    /** The last known account (no network). */
    fun current(c: Context): Info? {
        _info.value?.let { return it }
        val p = prefs(c)
        if (!isSignedIn(c)) return null
        return Info(p.getString("user", "").orEmpty(), p.getBoolean("premium", false), p.getLong("used", 0), p.getLong("max", -1))
            .also { _info.value = it }
    }

    fun save(c: Context, a: WindscribeApi.Account) {
        prefs(c).edit()
            .putString("session", SecureVault.encrypt(a.authHash))
            .putString("user", a.username)
            .putBoolean("premium", a.premium)
            .putLong("used", a.usedBytes)
            .putLong("max", a.maxBytes)
            .apply()
        _info.value = Info(a.username, a.premium, a.usedBytes, a.maxBytes)
    }

    /** Re-reads the session; null when signed out or the session was revoked. */
    fun refresh(c: Context): WindscribeApi.Account? {
        val hash = authHash(c)
        if (hash.isBlank()) return null
        return try {
            api.account(hash).also { save(c, it.copy(authHash = it.authHash.ifBlank { hash })) }
        } catch (e: WindscribeApi.ApiException) {
            // A rejected session (not a network error) means sign in again.
            if (e.code != -1 && (e.code == 701 || e.code == 702 || e.message.orEmpty().contains("session", true))) {
                signOutLocal(c)
                null
            } else throw e
        }
    }

    fun credentials(c: Context): WindscribeApi.Credentials = api.credentials(authHash(c))

    fun signOut(c: Context) {
        val hash = authHash(c)
        if (hash.isNotBlank()) api.signOut(hash)
        signOutLocal(c)
    }

    private fun signOutLocal(c: Context) {
        prefs(c).edit().remove("session").remove("user").remove("premium").remove("used").remove("max")
            .remove("cities").remove("selected").apply()
        _info.value = null
    }
}
