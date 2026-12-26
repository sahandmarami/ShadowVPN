package io.shadowvpn.desktop.engine

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.shadowvpn.desktop.ui.APP_VERSION
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration

/**
 * In-app update from the public GitHub releases: compares the latest release's tag (vX.Y.Z) with
 * [APP_VERSION], downloads ShadowVPN-<v>-Setup.exe, checks it against SHA256SUMS.txt and starts
 * it; the app then closes so the installer can replace it.
 */
object AppUpdater {
    private const val API = "https://api.github.com/repos/sahandmarami/ShadowVPN/releases/latest"

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val version: String, val notes: String, val url: String, val name: String, val size: Long, val sumsUrl: String?) : State
        data class Downloading(val version: String, val percent: Int) : State
        data class Ready(val version: String, val file: File) : State
        data class Failed(val message: String) : State
    }

    var state by mutableStateOf<State>(State.Idle)
        private set

    /** The launch check opens the update sheet once per run. */
    var prompted = false

    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.ALWAYS)
        .build()

    fun isNewer(remote: String, local: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v").removePrefix("V").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(remote); val b = parts(local)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun req(url: String, timeoutSec: Long = 20) = HttpRequest.newBuilder(URI.create(url))
        .timeout(Duration.ofSeconds(timeoutSec))
        .header("User-Agent", "ShadowVPN-Windows/$APP_VERSION")
        .header("Accept", "application/vnd.github+json")
        .GET().build()

    private fun getText(url: String): String {
        val r = http.send(req(url), HttpResponse.BodyHandlers.ofString())
        if (r.statusCode() !in 200..299) throw IllegalStateException("HTTP ${r.statusCode()}")
        return r.body()
    }

    suspend fun check(): State = withContext(Dispatchers.IO) {
        if (state is State.Downloading) return@withContext state
        state = State.Checking
        val result: State = runCatching {
            val j = JSONObject(getText(API))
            val tag = j.optString("tag_name")
            if (tag.isBlank() || !isNewer(tag, APP_VERSION)) return@runCatching State.UpToDate
            val arr = j.optJSONArray("assets")
            val list = (0 until (arr?.length() ?: 0)).map { arr!!.getJSONObject(it) }
            val setup = list.firstOrNull { it.optString("name").endsWith("-Setup.exe") }
                ?: list.firstOrNull { it.optString("name").endsWith(".msi") }
                ?: return@runCatching State.Failed("no_setup")
            State.Available(
                version = tag.removePrefix("v"),
                notes = j.optString("body").take(1500),
                url = setup.optString("browser_download_url"),
                name = setup.optString("name"),
                size = setup.optLong("size"),
                sumsUrl = list.firstOrNull { it.optString("name") == "SHA256SUMS.txt" }?.optString("browser_download_url"),
            )
        }.getOrElse { State.Failed(it.message ?: "network") }
        AppLog.write("update check: $result")
        state = result
        result
    }

    suspend fun download(): State = withContext(Dispatchers.IO) {
        val a = state as? State.Available ?: return@withContext state
        state = State.Downloading(a.version, 0)
        val dir = File(System.getProperty("java.io.tmpdir"), "ShadowVPN-update").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, a.name)
        val result: State = runCatching {
            val expected = a.sumsUrl?.let { u ->
                runCatching { getText(u) }.getOrNull()?.lineSequence()
                    ?.map { it.trim().split(Regex("\\s+")) }
                    ?.firstOrNull { it.size >= 2 && it.last().trimStart('*') == a.name }
                    ?.first()?.lowercase()
            }
            val r = http.send(req(a.url, 600), HttpResponse.BodyHandlers.ofInputStream())
            if (r.statusCode() !in 200..299) throw IllegalStateException("HTTP ${r.statusCode()}")
            val total = r.headers().firstValueAsLong("content-length").orElse(a.size).takeIf { it > 0 } ?: a.size
            val md = MessageDigest.getInstance("SHA-256")
            r.body().use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    var last = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        val pct = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else 0
                        if (pct != last) {
                            last = pct
                            state = State.Downloading(a.version, pct)
                        }
                    }
                }
            }
            val actual = md.digest().joinToString("") { "%02x".format(it) }
            if (expected != null && expected != actual) throw IllegalStateException("checksum")
            State.Ready(a.version, out)
        }.getOrElse {
            out.delete()
            AppLog.write("update download failed: ${it.message}")
            State.Failed(it.message ?: "download")
        }
        state = result
        result
    }

    /** Starts the installer detached; the caller closes the app right after. */
    fun launchInstaller(): Boolean {
        val r = state as? State.Ready ?: return false
        if (!r.file.exists()) return false
        return runCatching {
            // Start-Process lets Windows show its UAC prompt if the installer asks for one.
            val path = r.file.absolutePath.replace("'", "''")
            ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", "Start-Process -FilePath '$path'")
                .redirectErrorStream(true).start().waitFor(20, java.util.concurrent.TimeUnit.SECONDS)
            AppLog.write("update installer started: ${r.file.name}")
            true
        }.getOrElse {
            AppLog.write("update installer failed: ${it.message}")
            state = State.Failed(it.message ?: "launch")
            false
        }
    }
}
