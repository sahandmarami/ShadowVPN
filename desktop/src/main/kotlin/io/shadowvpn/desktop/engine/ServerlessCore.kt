package io.shadowvpn.desktop.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress

/**
 * Serverless method on Windows: xray.exe (official Xray-core release, MPL-2.0) with
 * [ServerlessConfig] as the Windows system proxy. No server: direct connections with a
 * fragmented TLS ClientHello and DNS-over-HTTPS. Tries each fragment profile until a filtered
 * site really opens, remembering the one that worked.
 */
object ServerlessCore {
    private val dir: File get() = File(AppPaths.home, "serverless").apply { mkdirs() }
    val exe: File get() = AppPaths.engine("xray")
    private const val DEFAULT_HTTP_PORT = 10862

    @Volatile private var proc: Process? = null
    @Volatile var httpPort: Int = 0
        private set

    fun available() = exe.isFile

    fun running() = proc?.isAlive == true

    /** Null on success, else what went wrong (everything stopped again). */
    suspend fun connect(): String? = withContext(Dispatchers.IO) {
        stopBlocking()
        val last = AppSettings.get("serverless_profile", "")
        val order = ServerlessConfig.PROFILES.sortedBy { if (it.id == last) 0 else 1 }
        val log = File(AppPaths.logs, "xray.log")
        var lastErr = "no answer"
        for (profile in order) {
            val http = CoreProc.freePort(DEFAULT_HTTP_PORT)
            val socks = CoreProc.freePort()
            val cfg = File(dir, "config.json")
            cfg.writeText(ServerlessConfig.build(profile, socks, http).toString(2))
            val p = runCatching {
                ProcessBuilder(exe.absolutePath, "run", "-c", cfg.absolutePath)
                    .directory(dir).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.to(log))
                    .apply { environment()["XRAY_LOCATION_ASSET"] = dir.absolutePath }
                    .start().also { it.outputStream.close() }
            }.getOrElse { return@withContext "xray did not start: ${it.message}" }
            proc = p
            if (!CoreProc.waitPort(http, p, 8_000)) {
                lastErr = "xray did not listen: ${CoreProc.tail(log)}"
                stopBlocking()
                continue
            }
            val check = InternetCheck.check(12_000, InetSocketAddress("127.0.0.1", http), ServerlessConfig.CHECK_URLS)
            AppLog.write("serverless: profile ${profile.id} (${profile.length}/${profile.interval}): ${if (check.ok) "ok ${check.ms}ms" else "failed ${check.error}"}")
            if (check.ok) {
                httpPort = http
                AppSettings.set("serverless_profile", profile.id)
                SystemProxy.set(http)
                return@withContext null
            }
            lastErr = check.error
            stopBlocking()
        }
        lastErr
    }

    fun stopBlocking() {
        val hadProxy = httpPort > 0
        CoreProc.stop(proc)
        proc = null
        httpPort = 0
        if (hadProxy) SystemProxy.clearIfOurs()
    }
}
