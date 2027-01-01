package io.shadowvpn.desktop.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * DNS method on Windows: a DNS tunnel (dnstt-client.exe / slipstream-client.exe) through a public
 * resolver, with sing-box in front as the Windows system proxy (the V2Ray method's process).
 */
object DnsTunnelCore {
    private val dir: File get() = File(AppPaths.home, "dnstunnel").apply { mkdirs() }
    private val stateFile get() = File(dir, "state.json")
    val dnsttExe: File get() = AppPaths.engine("dnstt-client")
    val slipstreamExe: File get() = AppPaths.engine("slipstream-client")
    const val DEFAULT_LIST_URL = "https://raw.githubusercontent.com/sahandmarami/ShadowVPN/main/engine/dnstunnel/configs.txt"
    const val RESOLVERS_URL = "https://raw.githubusercontent.com/sahandmarami/ShadowVPN/main/engine/dnstunnel/resolvers-ir.json"
    val DEFAULT_LIST_URLS: List<String> = listOf(
        DEFAULT_LIST_URL,
        // Public collectors of free SlipNet configs (fetched at run time, nothing copied into this repo):
        // Surfboardv2ray/test-slip (MIT) and RaminTabriz/V2rayCollector (Telegram channel collectors).
        "https://raw.githubusercontent.com/Surfboardv2ray/test-slip/main/tg/config.txt",
        "https://raw.githubusercontent.com/RaminTabriz/V2rayCollector/main/%F0%9F%93%A1%20telegram/AzadNet/%F0%9F%95%B8%EF%B8%8F%20Slipnet.txt",
        "https://raw.githubusercontent.com/RaminTabriz/V2rayCollector/main/%F0%9F%93%A1%20telegram/v2rayngvpn/%F0%9F%95%B8%EF%B8%8F%20Slipnet.txt",
    )

    /** True when the public lists should be fetched again (none yet, or older than 6 hours). */
    fun listsStale(): Boolean = profiles().isEmpty() || System.currentTimeMillis() - load().optLong("lists_at", 0L) > 6L * 3600_000

    private var client: Process? = null
    /** Best resolver round trip per profile id (0 = none answered). */
    val delays = ConcurrentHashMap<String, Int>()

    private val http: HttpClient = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(8)).build()

    private fun load(): JSONObject = runCatching { JSONObject(stateFile.readText()) }.getOrDefault(JSONObject())
    private fun save(o: JSONObject) { runCatching { stateFile.writeText(o.toString(2)) } }

    fun profiles(): List<DnsTunnelProfile> {
        val arr = load().optJSONArray("profiles") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(DnsTunnelProfile::fromJson) }
    }

    private fun saveProfiles(list: List<DnsTunnelProfile>) {
        val o = load()
        o.put("profiles", JSONArray().apply { list.forEach { put(it.toJson()) } })
        save(o)
    }

    fun listUrls(): List<String> {
        val arr = load().optJSONArray("lists") ?: JSONArray()
        return (DEFAULT_LIST_URLS + (0 until arr.length()).map { arr.optString(it) }).filter { it.isNotBlank() }.distinct()
    }

    private fun saveListUrls(list: List<String>) {
        val o = load()
        o.put("lists", JSONArray(list.filter { it !in DEFAULT_LIST_URLS }.distinct()))
        save(o)
    }

    var selectedId: String
        get() = load().optString("selected")
        set(v) { val o = load(); o.put("selected", v); save(o) }

    fun selectedProfile(): DnsTunnelProfile? {
        val list = profiles()
        return list.firstOrNull { it.id == selectedId }
            ?: list.filter { (delays[it.id] ?: 0) > 0 }.minByOrNull { delays[it.id] ?: Int.MAX_VALUE }
            ?: list.firstOrNull()
    }

    private fun goodResolvers(id: String): List<String> =
        load().optJSONObject("good")?.optString(id).orEmpty().split(',').filter { it.isNotBlank() }

    private fun rememberResolver(id: String, r: String) {
        val o = load()
        val g = o.optJSONObject("good") ?: JSONObject()
        g.put(id, (listOf(r) + goodResolvers(id)).distinct().take(8).joinToString(","))
        o.put("good", g)
        save(o)
    }

    data class AddResult(val added: Int, val unsupported: Int, val encrypted: Int, val error: String = "")

    private fun fetch(url: String): String {
        val r = http.send(
            HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20)).header("User-Agent", "ShadowVPN").GET().build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        check(r.statusCode() in 200..299) { "HTTP ${r.statusCode()}" }
        return r.body()
    }

    private fun cacheFile(url: String) = File(dir, "list_" + url.hashCode().toUInt().toString(16) + ".txt")

    suspend fun addFromText(text: String): AddResult = withContext(Dispatchers.IO) {
        val input = text.trim()
        if (input.isEmpty()) return@withContext AddResult(0, 0, 0, "empty")
        val r = if (DnsTunnelLinks.isListUrl(input)) {
            val body = runCatching { fetch(input) }.getOrElse { return@withContext AddResult(0, 0, 0, "list: ${it.message}") }
            runCatching { cacheFile(input).writeText(body) }
            saveListUrls(listUrls() + input)
            DnsTunnelLinks.parseText(body, input)
        } else DnsTunnelLinks.parseText(input)
        if (r.profiles.isEmpty()) return@withContext AddResult(0, r.unsupported, r.encrypted, "none")
        saveProfiles(profiles().filter { old -> r.profiles.none { it.id == old.id } } + r.profiles)
        if (selectedId.isBlank()) selectedId = r.profiles.first().id
        AppLog.write("dns: added ${r.profiles.size} configs")
        AddResult(r.profiles.size, r.unsupported, r.encrypted)
    }

    fun delete(id: String) {
        saveProfiles(profiles().filter { it.id != id })
        if (selectedId == id) selectedId = ""
        delays.remove(id)
    }

    /** Bundled configs + list URLs (fetched when open, cached otherwise) + a fresh resolver list. */
    suspend fun refreshLists() = withContext(Dispatchers.IO) {
        var list = profiles()
        val sources = ArrayList<Pair<String, String>>()
        bundled("configs.txt")?.let { sources += "bundled" to it }
        for (url in listUrls()) {
            val body = runCatching { fetch(url).also { runCatching { cacheFile(url).writeText(it) } } }.getOrElse {
                AppLog.write("dns: list update failed ($url): ${it.message}")
                runCatching { cacheFile(url).readText() }.getOrNull()
            } ?: continue
            sources += url to body
        }
        for ((src, body) in sources) {
            val parsed = DnsTunnelLinks.parseText(body, src).profiles
            if (parsed.isEmpty()) continue
            list = list.filter { it.source != src || parsed.any { p -> p.id == it.id } }
                .filter { old -> parsed.none { it.id == old.id } } + parsed
        }
        saveProfiles(list)
        run { val o = load(); o.put("lists_at", System.currentTimeMillis()); save(o) }
        runCatching { fetch(RESOLVERS_URL) }.getOrNull()?.takeIf { DnsTunnelLinks.parseResolvers(it).size > 50 }?.let {
            runCatching { File(dir, "resolvers-ir.json").writeText(it) }
        }
    }

    private fun bundled(name: String): String? = runCatching {
        val f = File(AppPaths.engines, "dnstunnel/$name")
        if (f.isFile) f.readText() else DnsTunnelCore::class.java.getResourceAsStream("/dnstunnel/$name")?.bufferedReader()?.readText()
    }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun iranResolvers(): List<DnsResolver> {
        val text = runCatching { File(dir, "resolvers-ir.json").readText() }.getOrNull() ?: bundled("resolvers-ir.json").orEmpty()
        return DnsTunnelLinks.parseResolvers(text)
    }

    private fun toResolver(s: String): DnsResolver? {
        val ip = s.substringBefore(':').trim()
        if (!Regex("^\\d{1,3}(\\.\\d{1,3}){3}$").matches(ip)) return null
        return DnsResolver(ip, port = s.substringAfter(':', "53").toIntOrNull() ?: 53)
    }

    suspend fun scan(p: DnsTunnelProfile, want: Int, sample: Int): List<Pair<String, Int>> = withContext(Dispatchers.IO) {
        val remembered = goodResolvers(p.id).mapNotNull { toResolver(it) }
        val found = java.util.Collections.synchronizedList(ArrayList<Pair<String, Int>>())
        for (r in remembered.take(3)) {
            val ms = DnsTunnelLinks.probeResolver(r, p.domain, 2500)
            if (ms > 0) found += r.address to ms
        }
        if (found.size >= want) return@withContext found.sortedBy { it.second }
        val ordered = (remembered + p.resolvers.mapNotNull { toResolver(it) } + DnsTunnelLinks.GLOBAL_RESOLVERS + iranResolvers().shuffled().take(sample))
            .distinctBy { it.address }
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

    /** Resolver ping for every config (best resolver round trip). */
    suspend fun measure(list: List<DnsTunnelProfile> = profiles(), onEach: (String, Int) -> Unit = { _, _ -> }) = coroutineScope {
        val gate = Semaphore(4)
        list.map { p ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    val ms = scan(p, 1, 120).firstOrNull()?.second ?: 0
                    delays[p.id] = ms
                    onEach(p.id, ms)
                }
            }
        }.awaitAll()
    }

    fun clientAvailable(p: DnsTunnelProfile) = (if (p.transport == "slipstream") slipstreamExe else dnsttExe).isFile

    private fun freePort(): Int = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }

    /**
     * One path: the tunnel client through [resolver] (or DoH / DoT) + sing-box as system proxy +
     * a real request. Returns ms or 0 (everything stopped again on failure).
     */
    suspend fun tryPath(p: DnsTunnelProfile, resolver: String?, doh: String?, dot: String?): Int = withContext(Dispatchers.IO) {
        stopBlocking()
        val exe = if (p.transport == "slipstream") slipstreamExe else dnsttExe
        val tunnelPort = freePort()
        val certFile = if (p.cert.isNotBlank()) File(dir, "slipstream-cert.pem").apply { writeText(p.cert) }.absolutePath else null
        val log = File(AppPaths.logs, "dns-tunnel.log")
        val cmd = DnsTunnelLinks.clientArgs(p, exe.absolutePath, tunnelPort, resolver, doh, dot, certFile)
        val proc = runCatching {
            ProcessBuilder(cmd).directory(dir).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.to(log)).start().also { it.outputStream.close() }
        }.getOrElse {
            AppLog.write("dns: client did not start: ${it.message}")
            return@withContext 0
        }
        client = proc
        if (!CoreProc.waitPort(tunnelPort, proc, 8_000)) {
            AppLog.write("dns: client did not listen: ${CoreProc.tail(log)}")
            stopBlocking()
            return@withContext 0
        }
        val err = V2RayCore.connectConfig { port, _ -> DnsTunnelLinks.buildFrontConfig(p, port, tunnelPort, "local", hijackDns = false) }
        if (err != null) {
            AppLog.write("dns: front failed: $err")
            stopBlocking()
            return@withContext 0
        }
        val check = InternetCheck.check(30_000, V2RayCore.proxyAddress(), listOf("http://www.gstatic.com/generate_204", "http://connectivitycheck.gstatic.com/generate_204"))
        AppLog.write("dns: path ${resolver ?: doh ?: dot}: ${if (check.ok) "ok ${check.ms}ms" else "failed ${check.error}"}")
        if (!check.ok) {
            stopBlocking()
            return@withContext 0
        }
        if (resolver != null) rememberResolver(p.id, resolver)
        check.ms.toInt().coerceAtLeast(1)
    }

    fun running(): Boolean = client?.isAlive == true && V2RayCore.running()

    fun stopBlocking() {
        V2RayCore.stopBlocking()
        CoreProc.stop(client)
        client = null
    }
}

/**
 * Google method on Windows: the person's own Apps Script relay as the Windows system proxy.
 * HTTPS is opened with this user's own certificate authority, installed once in the Current User
 * "Root" store (Windows shows one Yes/No dialog).
 */
object GoogleCore {
    val relay: GoogleRelay by lazy {
        var key = AppSettings.get("google_key", "")
        if (key.isBlank()) {
            key = GoogleRelay.newAuthKey()
            AppSettings.set("google_key", key)
        }
        GoogleRelay(File(AppPaths.home, "google")) { AppLog.write(it) }.apply {
            authKey = key
            val stored = AppSettings.get("google_links", "")
            links = if (stored.isNotBlank()) GoogleRelay.parseLinks(stored)
            else AppSettings.get("google_deployment", "").takeIf { it.isNotBlank() }?.let { listOf(RelayLink(it)) }.orEmpty()
            frontIp = AppSettings.get("google_front_ip", "")
        }
    }

    fun configured() = relay.links.isNotEmpty()

    fun setLinks(list: List<RelayLink>) {
        val clean = list.distinctBy { it.id }
        AppSettings.set("google_links", GoogleRelay.encodeLinks(clean))
        AppSettings.set("google_deployment", clean.firstOrNull()?.id.orEmpty())
        relay.links = clean
    }

    /** Tests one link on its own; null when it works, else the error. */
    suspend fun testLink(link: RelayLink): String? = withContext(Dispatchers.IO) {
        runCatching { relay.testLink(link) }.fold({ if (it in 200..399) null else "HTTP $it" }, { it.message ?: "error" })
    }

    fun setFrontIp(ip: String) {
        AppSettings.set("google_front_ip", ip.trim())
        relay.frontIp = ip.trim()
    }

    fun script(): String = GoogleRelay.appsScript(relay.authKey)

    /** True when this user's Root store already holds our CA. */
    fun caInstalled(): Boolean {
        if (!AppPaths.isWindows) return false
        val fp = relay.caFingerprint()
        val sha1 = java.security.MessageDigest.getInstance("SHA-1").digest(relay.caDer()).joinToString("") { "%02x".format(it) }
        val out = CoreProc.run(20, "certutil.exe", "-user", "-store", "Root", sha1).second
        return out.replace(" ", "").contains(sha1, ignoreCase = true) && fp.isNotBlank()
    }

    /** Installs the CA to Current User > Root (one Windows confirmation). Returns null or an error. */
    fun installCa(): String? {
        if (!AppPaths.isWindows) return "windows only"
        val f = File(AppPaths.home, "google/ShadowVPN-Local-CA.cer")
        f.parentFile.mkdirs()
        f.writeBytes(relay.caDer())
        val (code, out) = CoreProc.run(120, "certutil.exe", "-user", "-addstore", "Root", f.absolutePath)
        AppLog.write("google: certutil -user -addstore Root -> $code ${out.take(200)}")
        return if (code == 0) null else out.trim().lines().lastOrNull { it.isNotBlank() } ?: "certutil $code"
    }

    suspend fun test(): String? = withContext(Dispatchers.IO) {
        runCatching { relay.relay("GET", "http://www.gstatic.com/generate_204", emptyList(), ByteArray(0)).status }
            .fold({ if (it in 200..399) null else "HTTP $it" }, { it.message ?: "error" })
    }

    fun running() = relay.running

    fun start(): Int {
        val port = relay.start(10850)
        SystemProxy.set(port)
        return port
    }

    fun stopBlocking() {
        relay.stop()
        SystemProxy.clearIfOurs()
    }
}
