package io.shadowvpn.desktop.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * The Mozilla method on Windows: the same Go core the Android app binds with gomobile
 * (armanlife/arman-vpn-client, pinned commit), built here as arman-vpn-core.exe and run in
 * its desktop "-app" mode. Everything goes through the core's local dashboard API with the
 * local token (X-Local-Token), exactly like the Android engine does:
 *  - /api/signin (manual Firefox Account sign-in with code / TOTP / unblock / CAPTCHA steps)
 *  - /api/accounts, /api/locations, /api/location
 *  - /api/system-proxy {mode: tun | set | clear} and /api/power {on}
 * The core keeps running while its standard input (a pipe we hold) stays open; when this app
 * exits the pipe closes and the core restores the system proxy and stops by itself.
 * TUN mode (every app) uses arman-vpn-tun.exe, a Windows service installed once with a UAC
 * prompt; it carries Wintun inside (sing-tun's embedded, WireGuard-signed wintun.dll).
 */
object MozillaCore {
    val dataDir: File = File(AppPaths.home, "mozilla").apply { mkdirs() }
    private val tokenFile get() = File(dataDir, "local-api.token")
    private val configFile get() = File(dataDir, "config.json")
    private const val DEFAULT_DASHBOARD = "127.0.0.1:10820"

    private var process: Process? = null
    private var stdin: OutputStream? = null
    @Volatile var lastStartError: String = ""
        private set

    private val http: HttpClient = HttpClient.newBuilder()
        .proxy(HttpClient.Builder.NO_PROXY)
        .connectTimeout(Duration.ofSeconds(4))
        .build()

    val coreExe: File get() = AppPaths.engine("arman-vpn-core")
    val tunExe: File get() = AppPaths.engine("arman-vpn-tun")

    fun available(): Boolean = coreExe.isFile

    private fun dashboardAddress(): String = runCatching {
        val listen = JSONObject(configFile.readText()).optJSONObject("dashboard")?.optString("listen").orEmpty()
        when {
            listen.isBlank() -> DEFAULT_DASHBOARD
            listen.startsWith(":") -> "127.0.0.1$listen"
            listen.startsWith("0.0.0.0:") -> "127.0.0.1:" + listen.substringAfter(':')
            else -> listen
        }
    }.getOrDefault(DEFAULT_DASHBOARD)

    class CoreException(message: String, val status: Int = 0) : Exception(message)

    /** Calls the core's dashboard API; returns the body or throws [CoreException]. */
    suspend fun call(method: String, path: String, body: String? = null, timeoutSec: Long = 20): String =
        withContext(Dispatchers.IO) {
            val token = runCatching { tokenFile.readText().trim() }.getOrDefault("")
            if (token.isEmpty()) throw CoreException("core not running")
            val builder = HttpRequest.newBuilder(URI.create("http://${dashboardAddress()}$path"))
                .timeout(Duration.ofSeconds(timeoutSec))
                .header("X-Local-Token", token)
                .header("Content-Type", "application/json")
            val pub = if (body != null) HttpRequest.BodyPublishers.ofString(body) else HttpRequest.BodyPublishers.noBody()
            builder.method(method, pub)
            val resp = try {
                http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
            } catch (e: Exception) {
                throw CoreException(e.message ?: e.javaClass.simpleName)
            }
            if (resp.statusCode() !in 200..299) {
                val msg = runCatching { JSONObject(resp.body()).optString("error") }.getOrNull().orEmpty()
                throw CoreException(msg.ifBlank { "HTTP ${resp.statusCode()}" }, resp.statusCode())
            }
            resp.body()
        }

    private suspend fun reachable(): Boolean = runCatching { call("GET", "/api/status", timeoutSec = 3); true }.getOrDefault(false)

    fun running(): Boolean = process?.isAlive == true

    /** Starts the core (if needed) and waits until its API answers. */
    suspend fun ensureStarted(): Boolean = withContext(Dispatchers.IO) {
        if (running() && reachable()) return@withContext true
        if (!available()) {
            lastStartError = "engine missing: ${coreExe.absolutePath}"
            return@withContext false
        }
        if (!running()) {
            // A copy left over from a crash may still serve the folder: use it if it answers.
            if (reachable()) return@withContext true
            val errLog = File(AppPaths.logs, "mozilla-core-stderr.log")
            val pb = ProcessBuilder(coreExe.absolutePath, "-app", "-data-dir", dataDir.absolutePath)
                .directory(coreExe.parentFile)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.to(errLog))
            val p = try {
                pb.start()
            } catch (e: Exception) {
                lastStartError = e.message ?: "start failed"
                return@withContext false
            }
            process = p
            stdin = p.outputStream // kept open: the core stops when this pipe ends
        }
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            if (reachable()) return@withContext true
            val p = process
            if (p != null && !p.isAlive) {
                val err = runCatching { File(AppPaths.logs, "mozilla-core-stderr.log").readLines().firstOrNull { it.startsWith("app-error:") } }
                    .getOrNull().orEmpty()
                lastStartError = when {
                    "dashboard_port_in_use" in err -> "port_in_use"
                    "already_running" in err -> if (reachable()) "" else "already_running"
                    err.isNotBlank() -> err.removePrefix("app-error: ")
                    else -> "core exited (${p.exitValue()})"
                }
                process = null
                return@withContext reachable()
            }
            delay(300)
        }
        lastStartError = "core did not answer"
        false
    }

    /** Ends the core: POST /api/app/exit, then closing its standard input. */
    fun shutdown() {
        runCatching {
            kotlinx.coroutines.runBlocking {
                kotlinx.coroutines.withTimeoutOrNull(3000) { runCatching { call("POST", "/api/power", """{"on":false}""", 3) } }
                kotlinx.coroutines.withTimeoutOrNull(3000) { runCatching { call("POST", "/api/app/exit", "{}", 3) } }
            }
        }
        runCatching { stdin?.close() }
        process?.let { p ->
            if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroy()
        }
        process = null
    }

    // ------------------------------------------------------------------ status

    data class Status(
        val phase: String,
        val message: String,
        val code: String,
        val on: Boolean,
        val systemProxy: String,
        /** The local proxy's listen address (e.g. 127.0.0.1:10808), "" when it is off. */
        val proxyListen: String,
        val tunSupported: Boolean,
        val tunInstalled: Boolean,
        val tunState: String,
        val tunCode: String,
        val tunMessage: String,
        val connectPending: Boolean,
        val connectFailure: String,
        val exitIp: String,
        val exitCountryCode: String,
        val exitCountryName: String,
        val exitCity: String,
        val latencyMs: Long,
        val upRate: Long,
        val downRate: Long,
        val total: Long,
        val selection: String,
        val selectionName: String,
        val accounts: Int,
    )

    suspend fun status(): Status {
        val j = JSONObject(call("GET", "/api/status"))
        val state = j.optJSONObject("state") ?: JSONObject()
        val tun = j.optJSONObject("tun")
        val exit = j.optJSONObject("exit")
        val traffic = j.optJSONObject("traffic")
        val accounts = j.optJSONObject("accounts")
        var count = 0
        accounts?.keys()?.forEach { k -> count += accounts.optInt(k) }
        return Status(
            phase = state.optString("phase"),
            message = state.optString("message"),
            code = state.optString("code"),
            on = j.optJSONObject("proxy") != null,
            systemProxy = j.optString("system_proxy"),
            proxyListen = j.optJSONObject("proxy")?.optString("listen").orEmpty(),
            tunSupported = j.optBoolean("tun_supported"),
            tunInstalled = tun?.optBoolean("installed") ?: false,
            tunState = tun?.optString("state").orEmpty(),
            tunCode = tun?.optString("code").orEmpty(),
            tunMessage = tun?.optString("message").orEmpty(),
            connectPending = j.optBoolean("connect_pending"),
            connectFailure = j.optString("connect_failure"),
            exitIp = exit?.optString("ipv4")?.ifBlank { exit.optString("ipv6") }.orEmpty(),
            exitCountryCode = exit?.optString("country_code").orEmpty(),
            exitCountryName = exit?.optString("country_name").orEmpty(),
            exitCity = exit?.optString("city").orEmpty(),
            latencyMs = exit?.optLong("latency_ms") ?: 0,
            upRate = traffic?.optLong("up_rate") ?: 0,
            downRate = traffic?.optLong("down_rate") ?: 0,
            total = (traffic?.optLong("up") ?: 0) + (traffic?.optLong("down") ?: 0),
            selection = j.optString("selection"),
            selectionName = j.optString("selection_name"),
            accounts = count,
        )
    }

    suspend fun setMode(mode: String) {
        call("POST", "/api/system-proxy", JSONObject().put("mode", mode).toString())
    }

    suspend fun power(on: Boolean) {
        call("POST", "/api/power", JSONObject().put("on", on).toString())
    }

    /**
     * Installs the TUN service (arman-vpn-tun.exe install): Windows shows the administrator
     * prompt. Returns null on success, "cancelled" when the prompt was refused, else the reason.
     */
    suspend fun installTunService(): String? = withContext(Dispatchers.IO) {
        if (!tunExe.isFile) return@withContext "TUN service missing"
        val p = runCatching {
            ProcessBuilder(tunExe.absolutePath, "install")
                .directory(tunExe.parentFile)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectErrorStream(false)
                .start()
        }.getOrElse { return@withContext it.message ?: "start failed" }
        val err = p.errorStream.bufferedReader().readText()
        if (!p.waitFor(180, TimeUnit.SECONDS)) {
            p.destroy(); return@withContext "timed out"
        }
        when (p.exitValue()) {
            0 -> null
            3 -> "cancelled"
            else -> err.lines().firstOrNull { it.isNotBlank() }?.removePrefix("arman-vpn-tun:")?.trim() ?: "exit ${p.exitValue()}"
        }
    }

    // --------------------------------------------------------------- sign-in

    data class SignInState(
        val id: String,
        val step: String,
        val message: String,
        val error: String,
        val errorCode: String,
        val captcha: String,
        val accountId: String,
    ) {
        val isDone get() = step == "done"
        val isFailed get() = step == "failed" || step == "cancelled"
        val needsAnswer
            get() = step == "need_email_code" || step == "need_totp" || step == "need_unblock_code" ||
                step == "need_captcha" || step == "need_email_link"
        val isRunning get() = step == "working" || needsAnswer
    }

    private fun signInFrom(j: JSONObject) = SignInState(
        id = j.optString("id"),
        step = j.optString("step"),
        message = j.optString("message"),
        error = j.optString("error"),
        errorCode = j.optString("error_code"),
        captcha = j.optString("captcha"),
        accountId = j.optString("account_id"),
    )

    suspend fun signInStart(email: String, password: String): SignInState =
        signInFrom(JSONObject(call("POST", "/api/signin", JSONObject().put("email", email).put("password", password).toString(), 60)))

    suspend fun signInPoll(id: String): SignInState = signInFrom(JSONObject(call("GET", "/api/signin/$id")))

    suspend fun signInAnswer(id: String, value: String): SignInState =
        signInFrom(JSONObject(call("POST", "/api/signin/$id", JSONObject().put("value", value).toString(), 60)))

    suspend fun signInCancel(id: String) {
        runCatching { call("DELETE", "/api/signin/$id") }
    }

    // --------------------------------------------------------------- accounts

    data class Account(
        val id: String,
        val email: String,
        val status: String,
        val active: Boolean,
        val enabled: Boolean,
        val usedPercent: Double,
        val usageKnown: Boolean,
    )

    suspend fun accounts(): List<Account> {
        val body = call("GET", "/api/accounts")
        val arr: JSONArray = when {
            body.isBlank() -> JSONArray()
            body.trimStart().startsWith("[") -> JSONArray(body)
            else -> JSONObject(body).optJSONArray("accounts") ?: JSONArray()
        }
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Account(
                id = o.optString("id"),
                email = o.optString("email").ifBlank { o.optString("name") },
                status = o.optString("status"),
                active = o.optBoolean("active"),
                enabled = o.optBoolean("enabled"),
                usedPercent = o.optDouble("used_percent", 0.0),
                usageKnown = o.optJSONObject("usage") != null,
            )
        }
    }

    suspend fun activateAccount(id: String) {
        call("POST", "/api/accounts/$id/activate", "{}")
    }

    suspend fun removeAccount(id: String) {
        call("DELETE", "/api/accounts/$id")
    }

    // -------------------------------------------------------------- locations

    data class Location(val code: String, val name: String, val city: String, val recommended: Boolean, val pingMs: Long)

    suspend fun locations(): List<Location> {
        val arr = JSONObject(call("GET", "/api/locations", timeoutSec = 30)).optJSONArray("locations") ?: JSONArray()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            Location(o.optString("code"), o.optString("name"), o.optString("city"), o.optBoolean("recommended"), o.optLong("ping_ms"))
        }
    }

    suspend fun pingLocations() {
        runCatching { call("POST", "/api/locations/ping", JSONObject().put("fresh", true).toString(), 90) }
    }

    /** "" = recommended, "fastest", or a country code. */
    suspend fun setLocation(country: String) {
        call("POST", "/api/location", JSONObject().put("country", country).toString())
    }
}
