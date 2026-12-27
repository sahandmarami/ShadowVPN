package io.aimobix.vpn.engine.windscribe

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest

/**
 * Shadow VPN's own client for the Windscribe account API that Windscribe's browser extension
 * uses: sign in (with its slider puzzle and 2FA), read the session, get the proxy credentials
 * and the server list. The servers are Windscribe's HTTPS proxies on port 443.
 *
 * Plain JVM code (HttpURLConnection + org.json), shared word for word by the Android app and the
 * Windows app. Every call blocks; run it off the main thread.
 */
class WindscribeApi {

    class ApiException(message: String, val code: Int = 0) : Exception(message)

    /** The slider puzzle: two base64 PNGs and the piece's top offset, in Windscribe's units. */
    data class Puzzle(val top: Int, val backgroundB64: String, val pieceB64: String)

    data class LoginStep(val token: String?, val puzzle: Puzzle?)

    data class Account(
        val authHash: String,
        val username: String,
        val premium: Boolean,
        val locHash: String,
        val alc: List<String>,
        val usedBytes: Long,
        val maxBytes: Long,
        val emailConfirmed: Boolean,
    )

    data class Credentials(val username: String, val password: String)

    data class City(
        val id: String,
        val country: String,
        val countryCode: String,
        val city: String,
        val nick: String,
        val proOnly: Boolean,
        val hosts: List<String>,
    )

    @Volatile private var base = DOMAINS.first()

    // ------------------------------------------------------------------ sign-in

    /** Step 1: may return a puzzle the person has to solve before [signIn]. */
    fun startLogin(username: String, password: String): LoginStep {
        val d = request("POST", "AuthToken/login", signed = true, body = JSONObject().put("username", username).put("password", password))
        val data = d as? JSONObject ?: JSONObject()
        val token = if (data.isNull("token")) null else data.opt("token")?.toString()?.takeIf { it.isNotBlank() }
        val p = data.optJSONObject("captcha")
        val puzzle = p?.let {
            val bg = it.optString("background")
            val piece = it.optString("slider")
            if (bg.isBlank() || piece.isBlank()) null else Puzzle(it.optInt("top"), bg, piece)
        }
        return LoginStep(token, puzzle)
    }

    /**
     * Step 2: creates the session. [puzzleX] is where the piece was dropped and [trailX]/[trailY]
     * the drag path, all in Windscribe's 221-wide units.
     */
    fun signIn(
        username: String,
        password: String,
        token: String?,
        twoFactorCode: String? = null,
        puzzleX: Int? = null,
        trailX: List<Int> = emptyList(),
        trailY: List<Int> = emptyList(),
    ): Account {
        val body = JSONObject()
            .put("username", username)
            .put("password", password)
            .put("session_type_id", SESSION_TYPE)
        if (!token.isNullOrBlank()) {
            body.put("secure_token", token)
            body.put("secure_token_sig", hex("SHA-256", token + TOKEN_SALT))
        }
        if (puzzleX != null) {
            body.put("captcha_solution", puzzleX)
            body.put("captcha_trail", JSONObject().put("x", JSONArray(trailX)).put("y", JSONArray(trailY)))
        }
        if (!twoFactorCode.isNullOrBlank()) body.put("2fa_code", twoFactorCode.trim())
        val d = request("POST", "Session", signed = true, body = body) as? JSONObject
            ?: throw ApiException("Unexpected answer from Windscribe")
        return account(d, "")
    }

    /** The current session (also tells whether it is still valid, the plan and data used). */
    fun account(authHash: String): Account {
        val d = request("GET", "Session", bearer = authHash) as? JSONObject
            ?: throw ApiException("Unexpected answer from Windscribe")
        return account(d, authHash)
    }

    fun signOut(authHash: String) {
        runCatching { request("DELETE", "Session", bearer = authHash, body = JSONObject().put("session_type_id", SESSION_TYPE)) }
    }

    fun credentials(authHash: String): Credentials {
        val d = request("GET", "ServerCredentials", bearer = authHash) as? JSONObject
            ?: throw ApiException("No proxy credentials")
        fun b64(k: String) = String(java.util.Base64.getDecoder().decode(d.getString(k).trim()), Charsets.UTF_8)
        return Credentials(b64("username"), b64("password"))
    }

    // ------------------------------------------------------------------ servers

    fun servers(a: Account): List<City> {
        val q = if (a.alc.isEmpty()) "" else "?alc=" + a.alc.joinToString(",")
        val arr = request("GET", "serverlist/chrome/${if (a.premium) 1 else 0}/${a.locHash}$q", assets = true) as? JSONArray
            ?: return emptyList()
        val out = ArrayList<City>()
        for (i in 0 until arr.length()) {
            val loc = arr.optJSONObject(i) ?: continue
            val groups = loc.optJSONArray("groups") ?: continue
            for (g in 0 until groups.length()) {
                val grp = groups.optJSONObject(g) ?: continue
                val hostsArr = grp.optJSONArray("hosts") ?: continue
                val hosts = (0 until hostsArr.length()).mapNotNull { hostsArr.optJSONObject(it) }
                    .sortedByDescending { it.optInt("weight", 1) }
                    .map { it.optString("hostname").trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .take(MAX_HOSTS)
                if (hosts.isEmpty()) continue
                val id = grp.optString("id").ifBlank { "${loc.optString("id")}-$g" }
                out += City(
                    id = "ws-$id",
                    country = loc.optString("name"),
                    countryCode = loc.optString("country_code").uppercase(),
                    city = grp.optString("city"),
                    nick = grp.optString("nick"),
                    proOnly = grp.optInt("pro", 0) != 0,
                    hosts = hosts,
                )
            }
        }
        return out
    }

    // ------------------------------------------------------------------ HTTP

    private fun account(d: JSONObject, fallbackHash: String): Account {
        val alc = d.optJSONArray("alc")
        return Account(
            authHash = d.optString("session_auth_hash").ifBlank { fallbackHash },
            username = d.optString("username"),
            premium = d.optInt("is_premium", 0) != 0,
            locHash = d.optString("loc_hash"),
            alc = if (alc == null) emptyList() else (0 until alc.length()).map { alc.optString(it) }.filter { it.isNotBlank() },
            usedBytes = d.optLong("traffic_used", 0),
            maxBytes = d.optLong("traffic_max", -1),
            emailConfirmed = d.optInt("email_status", 0) != 0,
        )
    }

    private fun request(
        method: String,
        path: String,
        signed: Boolean = false,
        bearer: String? = null,
        assets: Boolean = false,
        body: JSONObject? = null,
    ): Any {
        var lastError: Exception? = null
        val order = listOf(base) + DOMAINS.filter { it != base }
        for (domain in order) {
            try {
                val host = (if (assets) "assets." else "api.") + domain
                val url = if (assets) "https://$host/$path" else {
                    val t = System.currentTimeMillis() / 1000
                    val sep = if ('?' in path) '&' else '?'
                    buildString {
                        append("https://").append(host).append('/').append(path).append(sep)
                        append("platform=").append(PLATFORM).append("&time=").append(t)
                        if (signed) append("&client_auth_hash=").append(hex("MD5", CLIENT_SALT + t))
                    }
                }
                val c = URL(url).openConnection(Proxy.NO_PROXY) as HttpURLConnection
                c.requestMethod = method
                c.connectTimeout = 12_000
                c.readTimeout = 15_000
                c.setRequestProperty("User-Agent", USER_AGENT)
                c.setRequestProperty("Accept", "application/json")
                if (bearer != null) c.setRequestProperty("Authorization", "Bearer $bearer")
                if (body != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "text/plain;charset=UTF-8")
                    c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                }
                val code = c.responseCode
                val text = try {
                    (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                } finally {
                    c.disconnect()
                }
                val trimmed = text.trimStart()
                val json: Any = when {
                    trimmed.startsWith("{") -> JSONObject(trimmed)
                    trimmed.startsWith("[") -> JSONArray(trimmed)
                    else -> throw java.io.IOException("HTTP $code from $host")
                }
                if (json is JSONObject && json.has("errorCode")) {
                    base = domain
                    throw ApiException(json.optString("errorMessage").ifBlank { "Windscribe error" }, json.optInt("errorCode"))
                }
                if (code >= 400) {
                    base = domain
                    throw ApiException("HTTP $code from $host", code)
                }
                base = domain
                return if (json is JSONObject && json.has("data")) json.get("data") else json
            } catch (e: ApiException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw ApiException("Windscribe is not reachable (${lastError?.message ?: "network"})", -1)
    }

    companion object {
        /** windscribe.com first; totallyacdn.com is Windscribe's own mirror for blocked networks. */
        val DOMAINS = listOf("windscribe.com", "totallyacdn.com")
        const val SIGNUP_URL = "https://windscribe.com/signup"
        const val PROXY_PORT = 443
        const val MAX_HOSTS = 4
        private const val PLATFORM = "chrome"
        private const val SESSION_TYPE = 2
        // Fixed values the extension's API expects (protocol constants, not secrets).
        private const val CLIENT_SALT = "952b4412f002315aa50751032fcaab03"
        private const val TOKEN_SALT = "if_you_copy_this_you_might_die_a_painful_death"
        private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        fun hex(alg: String, s: String): String =
            MessageDigest.getInstance(alg).digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        /** True when the error means "type your 2FA code". */
        fun needsTwoFactor(e: Throwable): Boolean {
            val m = e.message.orEmpty().lowercase()
            return m.contains("2fa") || m.contains("two factor") || m.contains("two-factor") ||
                (e is ApiException && e.code in setOf(1340, 1341))
        }

        fun needsPuzzle(e: Throwable): Boolean = e.message.orEmpty().lowercase().contains("captcha")

        /**
         * sing-box outbounds for one city: an HTTPS proxy per host, joined by a urltest that keeps
         * the fastest one. The final outbound is tagged [tag].
         */
        fun outbounds(city: City, cred: Credentials, tag: String = "proxy", testUrl: String = "https://www.gstatic.com/generate_204"): JSONArray {
            val arr = JSONArray()
            val tags = city.hosts.indices.map { if (city.hosts.size == 1) tag else "$tag-${it + 1}" }
            city.hosts.forEachIndexed { i, host ->
                arr.put(
                    JSONObject()
                        .put("type", "http")
                        .put("tag", tags[i])
                        .put("server", host)
                        .put("server_port", PROXY_PORT)
                        .put("username", cred.username)
                        .put("password", cred.password)
                        .put("tls", JSONObject().put("enabled", true).put("server_name", host))
                        .put("connect_timeout", "8s"),
                )
            }
            if (city.hosts.size > 1) {
                arr.put(
                    JSONObject()
                        .put("type", "urltest")
                        .put("tag", tag)
                        .put("outbounds", JSONArray(tags))
                        .put("url", testUrl)
                        .put("interval", "1m")
                        .put("tolerance", 150)
                        .put("interrupt_exist_connections", true),
                )
            }
            return arr
        }

        /**
         * A full sing-box config: a local mixed (SOCKS + HTTP) port, DNS over HTTPS through the
         * proxy, UDP refused (the proxies carry TCP only). [bootstrapDns] resolves the proxies'
         * own names ("local" = the system resolver). [hijackDns] answers DNS packets that come
         * in through the SOCKS port (the Android TUN bridge).
         */
        fun buildConfig(
            city: City,
            cred: Credentials,
            port: Int,
            bootstrapDns: String,
            hijackDns: Boolean,
            clashApi: String? = null,
            setSystemProxy: Boolean = false,
        ): JSONObject {
            val boot = if (bootstrapDns == "local") JSONObject().put("type", "local").put("tag", "bootstrap")
            else JSONObject().put("type", "udp").put("tag", "bootstrap").put("server", bootstrapDns.ifBlank { "8.8.8.8" })
            val outs = outbounds(city, cred)
            outs.put(JSONObject().put("type", "direct").put("tag", "direct"))
            val rules = JSONArray().put(JSONObject().put("action", "sniff"))
            if (hijackDns) rules.put(JSONObject().put("protocol", "dns").put("action", "hijack-dns"))
            rules.put(JSONObject().put("ip_is_private", true).put("outbound", "direct"))
            rules.put(JSONObject().put("network", "udp").put("action", "reject"))
            val inbound = JSONObject().put("type", "mixed").put("tag", "local").put("listen", "127.0.0.1").put("listen_port", port)
            if (setSystemProxy) inbound.put("set_system_proxy", true)
            val cfg = JSONObject()
                .put("log", JSONObject().put("level", "warn").put("timestamp", true))
                .put(
                    "dns",
                    JSONObject()
                        .put("servers", JSONArray()
                            .put(JSONObject().put("type", "https").put("tag", "remote").put("server", "1.1.1.1").put("detour", "proxy"))
                            .put(boot))
                        .put("rules", JSONArray().put(JSONObject().put("query_type", JSONArray().put("AAAA")).put("action", "predefined").put("rcode", "NOERROR")))
                        .put("final", "remote")
                        .put("strategy", "ipv4_only"),
                )
                .put("inbounds", JSONArray().put(inbound))
                .put("outbounds", outs)
                .put(
                    "route",
                    JSONObject().put("rules", rules).put("final", "proxy")
                        .put("default_domain_resolver", JSONObject().put("server", "bootstrap").put("strategy", "prefer_ipv4")),
                )
            if (clashApi != null) cfg.put("experimental", JSONObject().put("clash_api", JSONObject().put("external_controller", clashApi)))
            return cfg
        }

        /** "Country, City" or "Country, City (Nick)" for lists. */
        fun label(c: City): String = buildString {
            append(c.country)
            if (c.city.isNotBlank()) append(", ").append(c.city)
            if (c.nick.isNotBlank()) append(" (").append(c.nick).append(')')
        }
    }
}
