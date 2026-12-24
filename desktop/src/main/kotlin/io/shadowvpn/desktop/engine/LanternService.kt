package io.shadowvpn.desktop.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The Lantern method on Windows: Lantern's own desktop daemon (lanternd.exe, from
 * getlantern/radiance at the version the Android build pins through getlantern/lantern) runs
 * as the Windows service "LanternSvc" and owns the TUN (sing-box + Wintun); the app drives it
 * through Lantern's CLI (lantern.exe) over the daemon's named pipe \\.\pipe\Lantern\lantern,
 * which interactive users may use. Installing the service needs one UAC prompt.
 */
object LanternService {
    val daemonExe: File get() = AppPaths.engine("lanternd")
    val cliExe: File get() = AppPaths.engine("lantern")

    fun available(): Boolean = daemonExe.isFile && cliExe.isFile

    data class Result(val code: Int, val out: String, val err: String)

    private suspend fun cli(vararg args: String, timeoutSec: Long = 30): Result = withContext(Dispatchers.IO) {
        val p = ProcessBuilder(listOf(cliExe.absolutePath) + args)
            .directory(cliExe.parentFile)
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

    data class Status(val status: String, val location: String, val ip: String, val latencyMs: Long)

    /** null when the daemon does not answer (service not installed or not running). */
    suspend fun status(): Status? {
        val r = runCatching { cli("status", "--json", timeoutSec = 20) }.getOrNull() ?: return null
        if (r.code != 0) return null
        val j = runCatching { JSONObject(r.out.substring(r.out.indexOf('{'))) }.getOrNull() ?: return null
        return Status(j.optString("status"), j.optString("location"), j.optString("ip"), j.optLong("latency_ms"))
    }

    suspend fun throughput(): Pair<Long, Long>? {
        val r = runCatching { cli("throughput", "--json", timeoutSec = 10) }.getOrNull() ?: return null
        if (r.code != 0) return null
        val j = runCatching { JSONObject(r.out.substring(r.out.indexOf('{'))) }.getOrNull() ?: return null
        val g = j.optJSONObject("global") ?: return null
        return g.optLong("down") to g.optLong("up")
    }

    /**
     * Installs and starts the LanternSvc service with administrator rights (one UAC prompt).
     * Returns null on success, "cancelled" if the prompt was refused, else the reason.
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

    /** Makes sure the daemon answers; installs the service once if needed. */
    suspend fun ensureDaemon(onInstalling: () -> Unit): String? {
        if (status() != null) return null
        onInstalling()
        installService()?.let { return it }
        repeat(40) {
            if (status() != null) return null
            delay(1000)
        }
        return "daemon_unreachable"
    }

    suspend fun connect(): String? {
        val r = cli("connect", "--name", "auto", timeoutSec = 90)
        return if (r.code == 0) null else (r.err.ifBlank { r.out }).lines().lastOrNull { it.isNotBlank() } ?: "connect failed"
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
