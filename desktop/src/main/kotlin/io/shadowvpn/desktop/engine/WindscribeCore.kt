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
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * The Windscribe method on Windows: the person's own Windscribe account on Windscribe's HTTPS
 * proxies (port 443), run by the same sing-box process as V2Ray and set as the system proxy.
 * The session token lives in %APPDATA%\ShadowVPN\windscribe (this Windows user only); the
 * password is never stored.
 */
object WindscribeCore {
    val api = WindscribeApi()
    private val dir: File get() = File(AppPaths.home, "windscribe").apply { mkdirs() }
    private val stateFile get() = File(dir, "state.json")
    val delays = java.util.concurrent.ConcurrentHashMap<String, Int>()

    data class Info(val username: String, val premium: Boolean, val usedBytes: Long, val maxBytes: Long)

    private fun load(): JSONObject = runCatching { JSONObject(stateFile.readText()) }.getOrDefault(JSONObject())
    private fun save(o: JSONObject) {
        runCatching { stateFile.writeText(o.toString()) }
    }

    fun signedIn(): Boolean = load().optString("session").isNotBlank()

    fun info(): Info? {
        val o = load()
        if (o.optString("session").isBlank()) return null
        return Info(o.optString("user"), o.optBoolean("premium"), o.optLong("used"), o.optLong("max", -1))
    }

    fun saveAccount(a: WindscribeApi.Account) {
        val o = load()
        o.put("session", a.authHash).put("user", a.username).put("premium", a.premium)
            .put("used", a.usedBytes).put("max", a.maxBytes)
        save(o)
    }

    /** Re-reads the session; null when signed out or Windscribe ended the session. */
    fun refresh(): WindscribeApi.Account? {
        val hash = load().optString("session")
        if (hash.isBlank()) return null
        return try {
            api.account(hash).let { it.copy(authHash = it.authHash.ifBlank { hash }) }.also { saveAccount(it) }
        } catch (e: WindscribeApi.ApiException) {
            if (e.code != -1 && (e.code == 701 || e.code == 702 || e.message.orEmpty().contains("session", true))) {
                signOutLocal()
                null
            } else throw e
        }
    }

    fun signOut() {
        val hash = load().optString("session")
        if (hash.isNotBlank()) api.signOut(hash)
        signOutLocal()
    }

    private fun signOutLocal() {
        save(JSONObject())
        delays.clear()
    }

    // ------------------------------------------------------------------ servers

    fun cities(): List<WindscribeApi.City> = runCatching {
        val arr = load().optJSONArray("cities") ?: JSONArray()
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val h = o.getJSONArray("hosts")
            WindscribeApi.City(o.getString("id"), o.optString("country"), o.optString("cc"), o.optString("city"),
                o.optString("nick"), o.optBoolean("pro"), (0 until h.length()).map { h.getString(it) })
        }
    }.getOrDefault(emptyList())

    /** The cities this account can use (free accounts: the free ones). */
    fun usable(): List<WindscribeApi.City> {
        val premium = info()?.premium == true
        return cities().filter { premium || !it.proOnly }.sortedWith(compareBy({ it.country }, { it.city }))
    }

    suspend fun reloadServers(): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val acc = refresh() ?: throw IllegalStateException("not signed in")
            val list = api.servers(acc)
            if (list.isNotEmpty()) {
                val arr = JSONArray()
                list.forEach {
                    arr.put(JSONObject().put("id", it.id).put("country", it.country).put("cc", it.countryCode)
                        .put("city", it.city).put("nick", it.nick).put("pro", it.proOnly).put("hosts", JSONArray(it.hosts)))
                }
                save(load().put("cities", arr))
            }
            list.size
        }.onFailure { AppLog.write("windscribe server list failed: ${it.message}") }
    }

    var selectedId: String
        get() = load().optString("selected")
        set(v) = save(load().put("selected", v))

    /** The chosen city, or the fastest measured one ("auto"), or the first. */
    fun selectedCity(): WindscribeApi.City? {
        val list = usable()
        val id = selectedId
        if (id.isNotBlank() && id != "auto") list.firstOrNull { it.id == id }?.let { return it }
        return list.filter { (delays[it.id] ?: 0) > 0 }.minByOrNull { delays[it.id] ?: Int.MAX_VALUE } ?: list.firstOrNull()
    }

    /** Ping each city: the TLS handshake time to its first proxy on 443 (best of two). */
    suspend fun measure(list: List<WindscribeApi.City> = usable(), onEach: (String, Int) -> Unit = { _, _ -> }) = withContext(Dispatchers.IO) {
        val gate = Semaphore(10)
        coroutineScope {
            list.map { c ->
                async(Dispatchers.IO) {
                    gate.withPermit {
                        val ms = listOf(tlsPing(c.hosts.first()), tlsPing(c.hosts.first())).filter { it > 0 }.minOrNull() ?: 0
                        delays[c.id] = ms
                        onEach(c.id, ms)
                    }
                }
            }.awaitAll()
        }
    }

    private fun tlsPing(host: String): Int = runCatching {
        val t0 = System.nanoTime()
        Socket(Proxy.NO_PROXY).use { raw ->
            raw.connect(InetSocketAddress(host, WindscribeApi.PROXY_PORT), 4000)
            raw.soTimeout = 4000
            val s = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, WindscribeApi.PROXY_PORT, true) as SSLSocket
            s.use { it.startHandshake() }
        }
        ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
    }.getOrDefault(0)

    /** Starts sing-box for [city]; null on success, else an error code / text. */
    suspend fun connect(city: WindscribeApi.City): String? = withContext(Dispatchers.IO) {
        val hash = load().optString("session")
        if (hash.isBlank()) return@withContext "signed_out"
        val cred = runCatching { api.credentials(hash) }.getOrElse { return@withContext "credentials: ${it.message}" }
        AppLog.write("windscribe connect: ${WindscribeApi.label(city)} (${city.hosts.size} hosts)")
        V2RayCore.connectConfig { port, apiPort ->
            WindscribeApi.buildConfig(city, cred, port, "local", hijackDns = false, clashApi = "127.0.0.1:$apiPort")
        }
    }
}
