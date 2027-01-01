package io.aimobix.vpn.engine.serverless

import android.content.Context
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import io.aimobix.vpn.engine.core.MethodCapabilities
import io.aimobix.vpn.engine.core.VpnMethodEngine
import io.aimobix.vpn.model.GlobalVpnPolicy
import io.aimobix.vpn.model.LogCategory
import io.aimobix.vpn.model.VpnMethodDescriptor
import io.aimobix.vpn.mozilla.Tun2Socks
import io.aimobix.vpn.service.AppLog
import io.aimobix.vpn.service.ConnectTrace
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Serverless method on Android: the official Xray-core binary (lib/<abi>/libxray.so, MPL-2.0)
 * with [ServerlessConfig] — direct connections with a fragmented TLS ClientHello and DoH. The
 * whole phone goes through it via the same TUN bridge (hev-socks5-tunnel) the V2Ray method uses.
 * This app is excluded from its own VPN, so Xray's sockets go out directly.
 */
class ServerlessEngine : VpnMethodEngine {
    override val descriptor = VpnMethodDescriptor(
        id = ID,
        nameFa = "بدون سرور",
        nameEn = "Serverless",
        engineTag = "xray",
        supportsConfigs = false,
        supportsMethodSettings = false,
        supportsAuthWebView = false,
        isAvailable = true,
        isComingSoon = false,
    )

    override val capabilities = MethodCapabilities(
        supportsCustomAdBlockList = false,
        supportsEncryptedDns = false,
        supportsIpv6Dns = false,
        supportsSplitTunnel = true,
        supportsAutoMtu = false,
        hasBuiltInAdFilter = false,
        isVpnTunnel = true,
    )

    override val isCoreBundled: Boolean get() = true

    @Volatile private var process: Process? = null
    @Volatile private var tunDescriptor: ParcelFileDescriptor? = null
    @Volatile private var tunUp = false
    @Volatile private var activeName = ""

    private fun prefs(c: Context) = c.getSharedPreferences("serverless_method", Context.MODE_PRIVATE)

    private fun binary(c: Context): File = File(c.applicationInfo.nativeLibraryDir, "libxray.so")

    private fun launch(c: Context, cfg: File, dir: File, log: File): Process {
        val bin = binary(c)
        check(bin.exists()) { "Xray core is missing from this build" }
        val p = ProcessBuilder(bin.absolutePath, "run", "-c", cfg.absolutePath)
            .directory(dir)
            .redirectErrorStream(true)
            .apply {
                environment()["HOME"] = dir.absolutePath
                environment()["XRAY_LOCATION_ASSET"] = dir.absolutePath
            }
            .start()
        Thread({
            runCatching { log.outputStream().use { out -> p.inputStream.copyTo(out) } }
        }, "xray-log").apply { isDaemon = true }.start()
        return p
    }

    private fun Process.alive(): Boolean = try {
        exitValue()
        false
    } catch (_: IllegalThreadStateException) {
        true
    }

    private fun freePort(): Int = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private suspend fun waitPort(port: Int, p: Process, timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (!p.alive()) return false
            val ok = runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 300) } }.isSuccess
            if (ok) return true
            delay(150)
        }
        return false
    }

    private fun readTail(f: File): String = runCatching { f.readText().takeLast(600).trim() }.getOrDefault("")

    /** One HTTPS request through the local SOCKS port to a filtered site; returns ms or 0. */
    private fun probeThrough(port: Int): Int {
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port)))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(14, TimeUnit.SECONDS)
            .build()
        for (url in ServerlessConfig.CHECK_URLS) {
            val t0 = SystemClock.elapsedRealtime()
            val ok = runCatching {
                client.newCall(Request.Builder().url(url).build()).execute().use { it.code in 200..399 }
            }.getOrElse {
                AppLog.warn(LogCategory.CORE, "Serverless probe $url failed: ${it.message}")
                false
            }
            if (ok) return (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
        }
        return 0
    }

    override suspend fun start(
        vpnService: VpnService,
        createBuilder: () -> VpnService.Builder,
        policy: GlobalVpnPolicy,
    ) = withContext(Dispatchers.IO) {
        val c = vpnService.applicationContext
        stopCore()
        val dir = File(c.filesDir, "serverless").apply { mkdirs() }
        val cfg = File(dir, "config.json")
        val log = File(dir, "xray.log")
        // Last profile that worked first, then the others.
        val last = prefs(c).getString("profile", "").orEmpty()
        val order = ServerlessConfig.PROFILES.sortedBy { if (it.id == last) 0 else 1 }
        var port = 0
        var okMs = 0
        var used: ServerlessConfig.Profile? = null
        var lastTail = ""
        for (profile in order) {
            port = freePort()
            cfg.writeText(ServerlessConfig.build(profile, port).toString())
            ConnectTrace.record("Serverless: starting Xray (fragment ${profile.length} / ${profile.interval} ms)")
            val p = launch(c, cfg, dir, log)
            process = p
            if (!waitPort(port, p, 8_000)) {
                lastTail = readTail(log)
                stopCore()
                if (!binary(c).exists()) break
                continue
            }
            okMs = probeThrough(port)
            if (okMs > 0) {
                used = profile
                break
            }
            lastTail = readTail(log)
            stopCore()
        }
        val profile = used ?: throw IllegalStateException(
            "Serverless: filtered sites did not open with any fragment setting on this network. " +
                "This method needs the international internet; try V2Ray, Mozilla or DNS." +
                if (lastTail.isNotBlank()) " [$lastTail]" else "",
        )
        prefs(c).edit().putString("profile", profile.id).apply()

        val hevConfig = File(dir, "tun2socks.yml")
        hevConfig.writeText(
            """
            tunnel:
              mtu: $MTU
              ipv4: 172.19.0.1
              ipv6: 'fdfe:dcba:9876::1'
            socks5:
              port: $port
              address: 127.0.0.1
              udp: 'udp'
            misc:
              task-stack-size: 81920
              log-level: warn
            """.trimIndent(),
        )
        if (Tun2Socks.running) runCatching { Tun2Socks.stop() }

        val builder = createBuilder()
            .setSession("Shadow VPN")
            .setMtu(MTU)
            .addAddress("172.19.0.1", 30)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("172.19.0.2")
            .addAddress("fdfe:dcba:9876::1", 126)
            .addRoute("::", 0)
        builder.addDisallowedApplication(c.packageName)
        for (pkg in policy.effectiveExcludedPackages(c.packageName)) {
            runCatching { builder.addDisallowedApplication(pkg) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        val tun = builder.establish()
            ?: run { stopCore(); throw IllegalStateException("VPN permission was revoked before TUN establishment") }
        try {
            if (!Tun2Socks.start(hevConfig.absolutePath, tun)) {
                throw IllegalStateException("Serverless TUN bridge did not start")
            }
            tunDescriptor = tun
        } catch (t: Throwable) {
            runCatching { tun.close() }
            stopCore()
            throw t
        }
        tunUp = true
        activeName = "Serverless"
        ConnectTrace.record("Serverless connected (${okMs}ms, profile ${profile.id})")
        Unit
    }

    private fun stopCore() {
        process?.let { p -> runCatching { p.destroy() } }
        process = null
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        if (tunUp || tunDescriptor != null) runCatching { Tun2Socks.stop() }
        runCatching { tunDescriptor?.close() }
        tunDescriptor = null
        stopCore()
        tunUp = false
        activeName = ""
        ConnectTrace.record("Serverless stopped")
        Unit
    }

    override suspend fun refreshConfig() {}

    override fun isRunning(): Boolean = tunUp && process?.alive() == true

    override fun currentLocation(): String = activeName

    companion object {
        const val ID = "serverless"
        private const val MTU = 1500
    }
}
