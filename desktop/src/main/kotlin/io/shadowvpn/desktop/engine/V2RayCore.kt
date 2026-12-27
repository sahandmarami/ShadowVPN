package io.shadowvpn.desktop.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * The V2Ray method on Windows: the user's own configs (vless / vmess / trojan / ss / hy2 / tuic
 * links or a subscription URL) run by sing-box.exe — the official sing-box release, the core
 * Hiddify uses (GPL-3.0, a separate program next to the app). sing-box serves a local mixed
 * (HTTP + SOCKS) port and sets it as the Windows system proxy; we clear the proxy ourselves on
 * disconnect, on exit and after a crash.
 */
object V2RayCore {
    private val dir: File get() = File(AppPaths.home, "v2ray").apply { mkdirs() }
    private val profilesFile get() = File(dir, "profiles.json")
    val exe: File get() = AppPaths.engine("sing-box")
    const val DEFAULT_PORT = 10830

    private var process: Process? = null
    @Volatile var port: Int = 0
        private set
    @Volatile private var apiPort: Int = 0
    /** Last measured delay per profile id (0 = failed). */
    val delays = java.util.concurrent.ConcurrentHashMap<String, Int>()

    fun available(): Boolean = exe.isFile

    private val http: HttpClient = HttpClient.newBuilder()
        .proxy(HttpClient.Builder.NO_PROXY)
        .connectTimeout(Duration.ofSeconds(4))
        .build()

    // ------------------------------------------------------------------ storage

    private fun loadState(): JSONObject = runCatching { JSONObject(profilesFile.readText()) }.getOrDefault(JSONObject())

    private fun saveState(o: JSONObject) {
        runCatching { profilesFile.writeText(o.toString(2)) }
    }

    fun profiles(): List<V2RayProfile> {
        val arr = loadState().optJSONArray("profiles") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(V2RayProfile::fromJson) }
    }

    private fun saveProfiles(list: List<V2RayProfile>) {
        val o = loadState()
        o.put("profiles", JSONArray().apply { list.forEach { put(it.toJson()) } })
        saveState(o)
    }

    fun subscriptions(): List<String> {
        val arr = loadState().optJSONArray("subscriptions") ?: return emptyList()
        return (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
    }

    private fun saveSubscriptions(list: List<String>) {
        val o = loadState()
        o.put("subscriptions", JSONArray(list.distinct()))
        saveState(o)
    }

    var selectedId: String
        get() = loadState().optString("selected")
        set(v) {
            val o = loadState()
            o.put("selected", v)
            saveState(o)
        }

    fun selectedProfile(): V2RayProfile? {
        val list = profiles()
        val id = selectedId
        return list.firstOrNull { it.id == id }
            ?: list.filter { (delays[it.id] ?: 0) > 0 }.minByOrNull { delays[it.id] ?: Int.MAX_VALUE }
            ?: list.firstOrNull()
    }

    data class AddResult(val added: Int, val failed: Int, val error: String = "")

    suspend fun addFromText(text: String): AddResult = withContext(Dispatchers.IO) {
        val input = text.trim()
        if (input.isEmpty()) return@withContext AddResult(0, 0, "empty")
        val (links, sub) = if (V2RayLinks.isSubscriptionUrl(input)) {
            val body = runCatching { fetch(input) }.getOrElse { return@withContext AddResult(0, 0, "subscription: ${it.message}") }
            V2RayLinks.extractLinks(body) to input
        } else V2RayLinks.extractLinks(input) to ""
        if (links.isEmpty()) return@withContext AddResult(0, 0, "no links")
        val (parsed, failed) = V2RayLinks.toProfiles(links, sub)
        val merged = profiles().filter { old -> parsed.none { it.id == old.id } } + parsed
        saveProfiles(merged)
        if (sub.isNotEmpty()) saveSubscriptions(subscriptions() + sub)
        if (selectedId.isBlank() && parsed.isNotEmpty()) selectedId = parsed.first().id
        AppLog.write("v2ray: added ${parsed.size} configs ($failed unsupported)")
        AddResult(parsed.size, failed)
    }

    fun delete(id: String) {
        saveProfiles(profiles().filter { it.id != id })
        if (selectedId == id) selectedId = ""
        delays.remove(id)
    }

    private fun fetch(url: String): String {
        val req = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(20))
            .header("User-Agent", "v2rayN/7.0")
            .GET().build()
        val r = http.send(req, HttpResponse.BodyHandlers.ofString())
        check(r.statusCode() in 200..299) { "HTTP ${r.statusCode()}" }
        return r.body()
    }

    suspend fun refreshSubscriptions() = withContext(Dispatchers.IO) {
        var list = profiles()
        for (sub in subscriptions()) {
            val body = runCatching { fetch(sub) }.onFailure {
                AppLog.write("v2ray: subscription update failed: ${it.message}")
            }.getOrNull() ?: continue
            val (parsed, _) = V2RayLinks.toProfiles(V2RayLinks.extractLinks(body), sub)
            if (parsed.isNotEmpty()) list = list.filter { it.subscription != sub } + parsed
        }
        saveProfiles(list)
    }

    // ------------------------------------------------------------------ process helpers

    private fun freePort(prefer: Int = 0): Int {
        if (prefer > 0) {
            val free = runCatching { ServerSocket(prefer, 1, java.net.InetAddress.getByName("127.0.0.1")).use { true } }.getOrDefault(false)
            if (free) return prefer
        }
        return ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
    }

    private fun launch(cfg: File, workDir: File, log: File): Process =
        ProcessBuilder(exe.absolutePath, "run", "-c", cfg.absolutePath, "-D", workDir.absolutePath)
            .directory(workDir)
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.to(log))
            .start()
            .also { it.outputStream.close() }

    private suspend fun waitPort(p: Int, proc: Process, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) return false
            if (runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", p), 300) } }.isSuccess) return true
            delay(150)
        }
        return false
    }

    private fun tail(f: File): String = runCatching { f.readText().takeLast(500).trim() }.getOrDefault("")

    /** The system's DNS for resolving server names; the core's sockets go out directly. */
    private fun bootstrapDns(): String = "local"

    // ------------------------------------------------------------------ delay test

    /** Real delay of each profile (HTTPS through it) via a throwaway core's Clash API. */
    suspend fun measure(list: List<V2RayProfile> = profiles(), onEach: (String, Int) -> Unit = { _, _ -> }) = withContext(Dispatchers.IO) {
        if (list.isEmpty() || !available()) return@withContext
        val work = File(dir, "test").apply { mkdirs() }
        val api = freePort()
        val cfg = File(work, "config.json")
        cfg.writeText(V2RayLinks.buildTestConfig(list, bootstrapDns(), "127.0.0.1:$api").toString())
        val log = File(AppPaths.logs, "sing-box-test.log")
        val p = runCatching { launch(cfg, work, log) }.getOrElse {
            AppLog.write("v2ray test core failed: ${it.message}")
            return@withContext
        }
        try {
            if (!waitPort(api, p, 8000)) {
                AppLog.write("v2ray test core did not open its API: ${tail(log)}")
                return@withContext
            }
            val url = URLEncoder.encode(V2RayLinks.TEST_URL, "UTF-8")
            val gate = Semaphore(8)
            coroutineScope {
                list.mapIndexed { i, prof ->
                    async(Dispatchers.IO) {
                        gate.withPermit {
                            // Two tries, best of them: the second is warm (name resolved, handshake
                            // cached), which is the number Hiddify / v2rayN show.
                            fun once(timeout: Int): Int = runCatching {
                                val req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$api/proxies/t$i/delay?timeout=$timeout&url=$url"))
                                    .timeout(Duration.ofSeconds(12)).GET().build()
                                val r = http.send(req, HttpResponse.BodyHandlers.ofString())
                                if (r.statusCode() == 200) JSONObject(r.body()).optInt("delay", 0) else 0
                            }.getOrDefault(0)
                            val first = once(8000)
                            val second = if (first > 0) once(5000) else 0
                            val ms = listOf(first, second).filter { it > 0 }.minOrNull() ?: 0
                            delays[prof.id] = ms
                            onEach(prof.id, ms)
                        }
                    }
                }.awaitAll()
            }
        } finally {
            p.destroy()
            if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroyForcibly()
        }
    }

    // ------------------------------------------------------------------ connect

    fun running(): Boolean = process?.isAlive == true

    /** Returns null on success, else an error text (English; the controller words it for the user). */
    suspend fun connect(profile: V2RayProfile): String? {
        AppLog.write("v2ray connect: ${profile.protocolLabel} ${profile.host}:${profile.port}")
        return connectConfig { port, api ->
            V2RayLinks.buildConfig(profile, port, bootstrapDns(), hijackDns = false, clashApi = "127.0.0.1:$api")
        }
    }

    /**
     * Runs sing-box with a config [build] makes for the local port and Clash API port, sets it as
     * the Windows system proxy and waits for the port. Also used by the Windscribe method, so both
     * share one process, one proxy port and the same clean-up. [build] may throw: "unsupported".
     */
    suspend fun connectConfig(build: (port: Int, apiPort: Int) -> JSONObject): String? = withContext(Dispatchers.IO) {
        if (!available()) return@withContext "engine_missing"
        stopBlocking()
        val work = File(dir, "run").apply { mkdirs() }
        port = freePort(DEFAULT_PORT)
        apiPort = freePort()
        val json = runCatching { build(port, apiPort) }.getOrElse { return@withContext "unsupported: ${it.message}" }
        // sing-box sets the Windows proxy itself (WinINet, so browsers see it at once).
        if (AppPaths.isWindows) json.getJSONArray("inbounds").getJSONObject(0).put("set_system_proxy", true)
        val cfg = File(work, "config.json")
        cfg.writeText(json.toString(2))
        val log = File(AppPaths.logs, "sing-box.log")
        AppLog.write("sing-box on 127.0.0.1:$port")
        val p = runCatching { launch(cfg, work, log) }.getOrElse { return@withContext "start: ${it.message}" }
        process = p
        val up = waitPort(port, p, 10_000)
        // The config can hold a proxy login (Windscribe); sing-box has read it by now.
        if (up) runCatching { cfg.writeText("{}") }
        if (!up) {
            val t = tail(log)
            stopBlocking()
            return@withContext "core: ${t.ifBlank { "no output" }}"
        }
        AppSettings.set("v2ray_proxy_port", port.toString())
        null
    }

    fun proxyAddress(): InetSocketAddress? = if (running() && port > 0) InetSocketAddress("127.0.0.1", port) else null

    /** Total bytes (down, up) from the Clash API, or null. */
    suspend fun totals(): Pair<Long, Long>? = withContext(Dispatchers.IO) {
        if (!running() || apiPort == 0) return@withContext null
        runCatching {
            val req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$apiPort/connections")).timeout(Duration.ofSeconds(3)).GET().build()
            val r = http.send(req, HttpResponse.BodyHandlers.ofString())
            val j = JSONObject(r.body())
            j.optLong("downloadTotal") to j.optLong("uploadTotal")
        }.getOrNull()
    }

    fun stopBlocking() {
        val p = process
        process = null
        if (p != null) {
            runCatching {
                p.destroy()
                if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
            }
        }
        clearSystemProxyIfOurs()
        apiPort = 0
    }

    /**
     * Killing sing-box skips its own cleanup, so the proxy it set is cleared here when it still
     * points at our port (also run at app start in case the app crashed while connected).
     */
    fun clearSystemProxyIfOurs() {
        if (!AppPaths.isWindows) return
        val ours = AppSettings.get("v2ray_proxy_port", "").ifBlank { return }
        runCatching {
            val key = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings"
            val q = run(10, "reg.exe", "query", key, "/v", "ProxyServer")
            if (!q.contains("127.0.0.1:$ours")) return
            run(10, "reg.exe", "add", key, "/v", "ProxyEnable", "/t", "REG_DWORD", "/d", "0", "/f")
            // Tell WinINet (and so Edge / Chrome) right away.
            run(
                20, "powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
                "\$s='[DllImport(\"wininet.dll\")] public static extern bool InternetSetOption(IntPtr h,int o,IntPtr b,int l);';" +
                    "\$t=Add-Type -MemberDefinition \$s -Name W -Namespace SV -PassThru;" +
                    "\$t::InternetSetOption([IntPtr]::Zero,39,[IntPtr]::Zero,0)|Out-Null;\$t::InternetSetOption([IntPtr]::Zero,37,[IntPtr]::Zero,0)|Out-Null",
            )
            AppLog.write("v2ray: cleared the system proxy 127.0.0.1:$ours")
        }
    }

    private fun run(timeoutSec: Long, vararg cmd: String): String {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = StringBuilder()
        val t = Thread { runCatching { out.append(p.inputStream.bufferedReader().readText()) } }.apply { start() }
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) p.destroyForcibly()
        t.join(1000)
        return out.toString()
    }
}
