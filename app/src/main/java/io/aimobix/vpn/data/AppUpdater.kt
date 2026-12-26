package io.aimobix.vpn.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import io.aimobix.vpn.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * In-app update from the public GitHub releases of Shadow VPN: reads the latest release, compares
 * its tag (vX.Y.Z) with this build's version, downloads the APK for this phone's CPU, checks it
 * against the release's SHA256SUMS.txt and hands it to Android's package installer. The APK is
 * signed with the same key, so Android upgrades the app in place and keeps its data.
 */
object AppUpdater {
    private const val API = "https://api.github.com/repos/sahandmarami/ShadowVPN/releases/latest"
    const val RELEASES_PAGE = "https://github.com/sahandmarami/ShadowVPN/releases/latest"

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val version: String, val notes: String, val apkUrl: String, val apkName: String, val sizeBytes: Long, val sumsUrl: String?) : State
        data class Downloading(val version: String, val percent: Int) : State
        data class Ready(val version: String, val file: File) : State
        data class Failed(val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Set once per app run after the launch check found something, so the dialog shows once. */
    @Volatile var promptShown = false

    val currentVersion: String get() = BuildConfig.VERSION_NAME.substringBefore(" (").trim()

    /** 1.2.10 > 1.2.9; anything after a '-' is ignored. */
    fun isNewer(remote: String, local: String): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v").removePrefix("V").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
        val a = parts(remote); val b = parts(local)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    private fun abiSuffix(): List<String> {
        val abis = Build.SUPPORTED_ABIS.toList()
        val first = when {
            abis.firstOrNull() == "arm64-v8a" -> "android-arm64-v8a.apk"
            abis.any { it == "armeabi-v7a" } && abis.none { it == "arm64-v8a" } -> "android-armeabi-v7a.apk"
            else -> "android-universal.apk"
        }
        return listOf(first, "android-universal.apk")
    }

    private fun get(url: String, timeoutMs: Int = 15_000): String {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "ShadowVPN-Android/$currentVersion")
        }
        try {
            if (c.responseCode !in 200..299) throw IllegalStateException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    suspend fun check(): State = withContext(Dispatchers.IO) {
        val busy = _state.value
        if (busy is State.Downloading) return@withContext busy
        _state.value = State.Checking
        val result: State = runCatching {
            val j = JSONObject(get(API))
            val tag = j.optString("tag_name")
            if (tag.isBlank() || !isNewer(tag, currentVersion)) return@runCatching State.UpToDate
            val assets = j.optJSONArray("assets")
            val list = (0 until (assets?.length() ?: 0)).map { assets!!.getJSONObject(it) }
            val apk = abiSuffix().firstNotNullOfOrNull { suf -> list.firstOrNull { it.optString("name").endsWith(suf) } }
                ?: return@runCatching State.Failed("no_apk")
            val sums = list.firstOrNull { it.optString("name") == "SHA256SUMS.txt" }?.optString("browser_download_url")
            State.Available(
                version = tag.removePrefix("v"),
                notes = j.optString("body").take(1500),
                apkUrl = apk.optString("browser_download_url"),
                apkName = apk.optString("name"),
                sizeBytes = apk.optLong("size"),
                sumsUrl = sums,
            )
        }.getOrElse { State.Failed(it.message ?: "network") }
        _state.value = result
        result
    }

    suspend fun download(context: Context): State = withContext(Dispatchers.IO) {
        val a = _state.value as? State.Available ?: return@withContext _state.value
        _state.value = State.Downloading(a.version, 0)
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, a.apkName)
        val result: State = runCatching {
            val expected = a.sumsUrl?.let { u ->
                runCatching { get(u) }.getOrNull()?.lineSequence()
                    ?.map { it.trim().split(Regex("\\s+")) }
                    ?.firstOrNull { it.size >= 2 && it.last().trimStart('*') == a.apkName }
                    ?.first()?.lowercase()
            }
            var url = a.apkUrl
            var conn: HttpURLConnection
            var hops = 0
            while (true) {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 30_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "ShadowVPN-Android/$currentVersion")
                }
                val code = conn.responseCode
                if (code in 300..399 && hops < 6) {
                    url = URL(URL(url), conn.getHeaderField("Location")).toString()
                    conn.disconnect(); hops++
                    continue
                }
                if (code !in 200..299) throw IllegalStateException("HTTP $code")
                break
            }
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: a.sizeBytes
            val md = MessageDigest.getInstance("SHA-256")
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        val pct = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else 0
                        if (pct != lastPct) {
                            lastPct = pct
                            _state.value = State.Downloading(a.version, pct)
                        }
                    }
                }
            }
            conn.disconnect()
            val actual = md.digest().joinToString("") { "%02x".format(it) }
            if (expected != null && expected != actual) {
                out.delete()
                throw IllegalStateException("checksum")
            }
            State.Ready(a.version, out)
        }.getOrElse {
            out.delete()
            State.Failed(it.message ?: "download")
        }
        _state.value = result
        result
    }

    /** True when Android lets this app open the installer; otherwise opens that setting. */
    fun canInstall(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    fun install(context: Context): Boolean {
        val r = _state.value as? State.Ready ?: return false
        if (!r.file.exists()) return false
        if (!canInstall(context)) {
            openInstallPermission(context)
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", r.file)
        return runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess
    }

    fun openReleasesPage(context: Context) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_PAGE)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
