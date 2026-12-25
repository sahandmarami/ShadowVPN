package io.shadowvpn.desktop.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * The Lantern method on Windows: Lantern's own desktop daemon (lanternd.exe, from
 * getlantern/radiance at the version the Android build pins through getlantern/lantern) runs
 * as the Windows service "LanternSvc" and owns the TUN (sing-box + Wintun); the app drives it
 * through Lantern's CLI (lantern.exe) over the daemon's named pipe \\.\pipe\Lantern\lantern,
 * which interactive users may use. Installing the service needs one UAC prompt.
 *
 * lantern.exe is radiance's CLI plus one Shadow VPN subcommand, "identity", which hands the
 * daemon the device's IANA time zone and locale. The daemon gets no app options on Windows, so
 * without that Lantern's config API can take an Iranian user (reaching it through relays) for
 * a US one and hand out servers that do not pass traffic in Iran. Lantern's own Windows app and
 * the Android app both pass these values.
 */
object LanternService {
    val daemonExe: File get() = AppPaths.engine("lanternd")
    val cliExe: File get() = AppPaths.engine("lantern")

    /** Where `lanternd install` copies itself (radiance cmd/lanternd, Windows). */
    val serviceExe: File get() = File(System.getenv("ProgramFiles") ?: "C:\\Program Files", "Lantern\\LanternSvc.exe")

    /** The daemon's data + log folder on Windows (radiance internal.DefaultDataPath/DefaultLogPath). */
    val dataDir: File get() = File(System.getenv("ProgramData") ?: "C:\\ProgramData", "Lantern")

    fun available(): Boolean = daemonExe.isFile && cliExe.isFile

    data class Result(val code: Int, val out: String, val err: String) {
        val lastLine: String get() = (err.ifBlank { out }).lines().lastOrNull { it.isNotBlank() }.orEmpty()
    }

    private suspend fun run(exe: File, args: List<String>, timeoutSec: Long): Result = withContext(Dispatchers.IO) {
        val p = ProcessBuilder(listOf(exe.absolutePath) + args)
            .directory(exe.parentFile)
            .start()
        p.outputStream.close()
        val out = StringBuilder()
        val err = StringBuilder()
        val t1 = Thread { runCatching { out.append(p.inputStream.bufferedReader().readText()) } }.apply { start() }
        val t2 = Thread { runCatching { err.append(p.errorStream.bufferedReader().readText()) } }.apply { start() }
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            return@withContext Result(-1, out.toString(), "timed out")
        }
        t1.join(1000); t2.join(1000)
        Result(p.exitValue(), out.toString(), err.toString())
    }

    suspend fun cli(vararg args: String, timeoutSec: Long = 30): Result = run(cliExe, args.toList(), timeoutSec)

    private fun jsonObjectIn(text: String): JSONObject? {
        val i = text.indexOf('{')
        if (i < 0) return null
        return runCatching { JSONObject(text.substring(i)) }.getOrNull()
    }

    data class Status(val status: String, val location: String, val ip: String, val latencyMs: Long, val server: String)

    /** null when the daemon does not answer (service not installed or not running). */
    suspend fun status(): Status? {
        val r = runCatching { cli("status", "--json", timeoutSec = 20) }.getOrNull() ?: return null
        if (r.code != 0) return null
        val j = jsonObjectIn(r.out) ?: return null
        return Status(j.optString("status"), j.optString("location"), j.optString("ip"), j.optLong("latency_ms"), j.optString("server"))
    }

    suspend fun throughput(): Pair<Long, Long>? {
        val r = runCatching { cli("throughput", "--json", timeoutSec = 10) }.getOrNull() ?: return null
        if (r.code != 0) return null
        val j = jsonObjectIn(r.out) ?: return null
        val g = j.optJSONObject("global") ?: return null
        return g.optLong("down") to g.optLong("up")
    }

    // ------------------------------------------------------------ versions

    /** The radiance version this app ships (stamped by CI), e.g. "11.0.1-beta.4". */
    fun bundledVersion(): String =
        runCatching { File(AppPaths.engines, "lantern-version.txt").readText().trim() }.getOrDefault("")

    /** Version of the installed service binary ("dev" for Shadow VPN 1.0.1's), "" if unknown. */
    suspend fun installedVersion(): String {
        val exe = serviceExe
        if (!exe.isFile) return ""
        val r = runCatching { run(exe, listOf("version"), 15) }.getOrNull() ?: return ""
        if (r.code != 0) return ""
        return r.out.lines().lastOrNull { it.isNotBlank() }?.trim().orEmpty()
    }

    // ------------------------------------------------------------ identity

    data class Identity(val timeZone: String, val locale: String, val country: String)

    /** The device's IANA zone, e.g. "Asia/Tehran" ("" when Java only knows an offset). */
    fun deviceTimeZone(): String {
        val id = runCatching { ZoneId.systemDefault().id }.getOrDefault("")
        return if (id.contains('/')) id else ""
    }

    /** Same rule as the Android app (SpeedConfigProfile.resolveEngineLocale). */
    fun deviceLocale(tz: String): String {
        val l = Locale.getDefault()
        if (tz.equals("Asia/Tehran", ignoreCase = true) && !l.country.equals("IR", ignoreCase = true)) return "fa_IR"
        return when {
            l.language.isNotBlank() && l.country.isNotBlank() -> "${l.language}_${l.country}"
            l.language.isNotBlank() -> l.language
            else -> "en_US"
        }
    }

    /** Reads (and with arguments, first sets) the daemon's time zone + locale. */
    suspend fun identity(timeZone: String? = null, locale: String? = null): Identity? {
        // Both values or neither: an empty argument does not survive Windows command lines.
        val args = if (timeZone.isNullOrBlank() || locale.isNullOrBlank()) listOf("identity") else listOf("identity", timeZone, locale)
        val r = runCatching { cli(*args.toTypedArray(), timeoutSec = 30) }.getOrNull() ?: return null
        if (r.code != 0) return null
        val j = jsonObjectIn(r.out) ?: return null
        return Identity(j.optString("time_zone"), j.optString("locale"), j.optString("country"))
    }

    /** Forces a config fetch; null on success, else the reason. */
    suspend fun updateConfig(timeoutSec: Long = 90): String? {
        val r = runCatching { cli("update-config", timeoutSec = timeoutSec) }.getOrElse { return it.message ?: "failed" }
        return if (r.code == 0) null else r.lastLine.ifBlank { "exit ${r.code}" }
    }

    suspend fun clearTunnelCache() {
        runCatching { cli("clear-cache", timeoutSec = 30) }
    }

    /** Server tags, best measured latency first (as `lantern servers list` sorts them). */
    suspend fun serverTags(limit: Int = 12): List<String> {
        val r = runCatching { cli("servers", "list", "--latency", "--json", "--limit", limit.toString(), timeoutSec = 30) }.getOrNull()
            ?: return emptyList()
        if (r.code != 0) return emptyList()
        val i = r.out.indexOf('[')
        if (i < 0) return emptyList()
        val arr = runCatching { JSONArray(r.out.substring(i)) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("tag")?.takeIf { t -> t.isNotBlank() } }
    }

    data class Server(val tag: String, val type: String, val city: String, val country: String, val countryCode: String, val latencyMs: Long)

    /** Every server with its location and last latency (`lantern servers list --latency --json`). */
    suspend fun servers(limit: Int = 80): List<Server> {
        val r = runCatching { cli("servers", "list", "--latency", "--json", "--limit", limit.toString(), timeoutSec = 40) }.getOrNull()
            ?: return emptyList()
        if (r.code != 0) return emptyList()
        val i = r.out.indexOf('[')
        if (i < 0) return emptyList()
        val arr = runCatching { JSONArray(r.out.substring(i)) }.getOrNull() ?: return emptyList()
        fun JSONObject.str(vararg keys: String): String = keys.firstNotNullOfOrNull { k -> optString(k).takeIf { it.isNotBlank() } }.orEmpty()
        // The latency sits somewhere in selection_history; take the first positive number named like one.
        fun latencyIn(o: Any?): Long {
            when (o) {
                is JSONObject -> {
                    for (k in o.keySet()) {
                        val v = o.opt(k)
                        val lk = k.lowercase()
                        if ((lk.contains("latency") || lk.contains("delay") || lk == "rtt") && v is Number && v.toLong() > 0) {
                            val n = v.toLong()
                            // Go durations are nanoseconds.
                            return if (n > 10_000_000) n / 1_000_000 else n
                        }
                    }
                    for (k in o.keySet()) latencyIn(o.opt(k)).takeIf { it > 0 }?.let { return it }
                }
                is JSONArray -> for (j in 0 until o.length()) latencyIn(o.opt(j)).takeIf { it > 0 }?.let { return it }
            }
            return 0
        }
        return (0 until arr.length()).mapNotNull { idx ->
            val o = arr.optJSONObject(idx) ?: return@mapNotNull null
            val tag = o.optString("tag").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val loc = o.optJSONObject("location") ?: JSONObject()
            Server(
                tag = tag,
                type = o.optString("type"),
                city = loc.str("city", "City"),
                country = loc.str("country", "Country"),
                countryCode = loc.str("country_code", "countryCode", "CountryCode", "cc").uppercase(),
                latencyMs = latencyIn(o.opt("selection_history")),
            )
        }
    }

    // ------------------------------------------------------------ service

    /**
     * Installs (or re-installs) and starts the LanternSvc service with administrator rights (one
     * UAC prompt). Returns null on success, "cancelled" if the prompt was refused, else the reason.
     */
    suspend fun installService(): String? = withContext(Dispatchers.IO) {
        if (!daemonExe.isFile) return@withContext "lanternd missing"
        val exe = daemonExe.absolutePath.replace("'", "''")
        val script = "try { \$p = Start-Process -FilePath '$exe' -ArgumentList 'install' -Verb RunAs -WindowStyle Hidden -Wait -PassThru; exit \$p.ExitCode } catch { exit 1223 }"
        val p = runCatching {
            ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", script)
                .redirectErrorStream(true)
                .start()
        }.getOrElse { return@withContext it.message ?: "start failed" }
        p.outputStream.close()
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(180, TimeUnit.SECONDS)) {
            p.destroyForcibly(); return@withContext "timed out"
        }
        when (p.exitValue()) {
            0 -> null
            1223 -> "cancelled"
            else -> out.lines().lastOrNull { it.isNotBlank() } ?: "exit ${p.exitValue()}"
        }
    }

    private suspend fun waitForDaemon(seconds: Int): Boolean {
        repeat(seconds) {
            if (status() != null) return true
            delay(1000)
        }
        return false
    }

    /**
     * Makes sure the daemon answers and runs the binary this app ships: installs the service
     * once if needed, and re-installs it when the installed copy is an older build (1.0.1's
     * reported version "dev"). A refused update prompt keeps the old service running.
     * Returns null when the daemon answers, "cancelled" or another reason when it does not.
     */
    suspend fun ensureDaemon(onInstalling: () -> Unit, onUpdating: () -> Unit): String? {
        val answering = status() != null
        if (answering) {
            val want = bundledVersion()
            val have = installedVersion()
            if (want.isBlank() || have.isBlank() || have == want) return null
            onUpdating()
            runCatching { disconnect() }
            val res = installService()
            if (res != null) {
                AppLog.write("lantern service update to $want refused/failed: $res (keeps $have)")
                return if (waitForDaemon(10)) null else res
            }
            AppLog.write("lantern service updated $have -> $want")
            return if (waitForDaemon(40)) null else "daemon_unreachable"
        }
        onInstalling()
        installService()?.let { return it }
        return if (waitForDaemon(40)) null else "daemon_unreachable"
    }

    suspend fun connect(tag: String = "auto"): String? {
        val r = cli("connect", "--name", tag, timeoutSec = 90)
        return if (r.code == 0) null else r.lastLine.ifBlank { "connect failed" }
    }

    suspend fun disconnect() {
        runCatching { cli("disconnect", timeoutSec = 30) }
    }

    /** Blocking disconnect for app exit (the service would otherwise keep the VPN up). */
    fun disconnectBlocking() {
        if (!available()) return
        runCatching {
            val p = ProcessBuilder(cliExe.absolutePath, "disconnect").start()
            p.outputStream.close()
            if (!p.waitFor(8, TimeUnit.SECONDS)) p.destroyForcibly()
        }
    }
}
