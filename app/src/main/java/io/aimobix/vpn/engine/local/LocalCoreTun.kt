package io.aimobix.vpn.engine.local

import android.content.Context
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import io.aimobix.vpn.model.GlobalVpnPolicy
import io.aimobix.vpn.model.LogCategory
import io.aimobix.vpn.mozilla.Tun2Socks
import io.aimobix.vpn.service.AppLog
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Shared plumbing for the methods that run a bundled core as a separate program (Psiphon,
 * MITM): start the executable from nativeLibraryDir, wait for its local SOCKS port, check the
 * internet through it, then hand the phone's traffic to that port through the same
 * hev-socks5-tunnel bridge the Mozilla and V2Ray methods use.
 *
 * DNS from the TUN is answered by hev's own "mapdns" (fake addresses in 100.64.0.0/10), so the
 * core receives host names over SOCKS and resolves them on its side of the tunnel; a core that
 * does not carry UDP (Psiphon) still gets working DNS.
 */
object LocalCoreTun {
    const val MTU = 1500

    fun binary(c: Context, name: String): File = File(c.applicationInfo.nativeLibraryDir, name)

    fun freePort(): Int = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }

    fun launch(
        exe: File,
        args: List<String>,
        dir: File,
        log: File,
        env: Map<String, String> = emptyMap(),
        onLine: ((String) -> Unit)? = null,
    ): Process {
        check(exe.exists()) { "${exe.name} is missing from this build" }
        val p = ProcessBuilder(listOf(exe.absolutePath) + args)
            .directory(dir)
            .redirectErrorStream(true)
            .apply {
                environment()["HOME"] = dir.absolutePath
                env.forEach { (k, v) -> environment()[k] = v }
            }
            .start()
        Thread({
            runCatching {
                if (log.length() > 4L * 1024 * 1024) log.delete()
                log.appendText("---- start ${System.currentTimeMillis()}\n")
                p.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        runCatching { log.appendText(line + "\n") }
                        onLine?.let { cb -> runCatching { cb(line) } }
                    }
                }
            }
        }, "${exe.name}-log").apply { isDaemon = true }.start()
        return p
    }

    fun Process.alive(): Boolean = try {
        exitValue()
        false
    } catch (_: IllegalThreadStateException) {
        true
    }

    suspend fun waitPort(port: Int, p: Process, timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (!p.alive()) return false
            val ok = runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 300) } }.isSuccess
            if (ok) return true
            delay(200)
        }
        return false
    }

    fun tail(f: File, n: Int = 600): String = runCatching { f.readText().takeLast(n).trim() }.getOrDefault("")

    /** One request per URL through the SOCKS port until one answers; returns ms or 0. */
    fun probe(socksPort: Int, urls: List<String>, timeoutSec: Long = 10, tag: String = "core"): Int {
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort)))
            .connectTimeout(timeoutSec, TimeUnit.SECONDS)
            .readTimeout(timeoutSec, TimeUnit.SECONDS)
            .callTimeout(timeoutSec + 4, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
        for (url in urls) {
            val t0 = SystemClock.elapsedRealtime()
            val ok = runCatching {
                client.newCall(Request.Builder().url(url).build()).execute().use { it.code in 200..399 }
            }.getOrElse {
                AppLog.warn(LogCategory.CORE, "$tag probe $url failed: ${it.message}")
                false
            }
            if (ok) return (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
        }
        return 0
    }

    /**
     * Establishes the TUN and starts the bridge to 127.0.0.1:[socksPort]. Returns the TUN fd,
     * which the caller closes on stop (after [Tun2Socks.stop]).
     */
    fun startTun(
        c: Context,
        dir: File,
        socksPort: Int,
        udp: Boolean,
        createBuilder: () -> VpnService.Builder,
        policy: GlobalVpnPolicy,
    ): ParcelFileDescriptor {
        val hevConfig = File(dir, "tun2socks.yml")
        hevConfig.writeText(
            buildString {
                appendLine("tunnel:")
                appendLine("  mtu: $MTU")
                appendLine("  ipv4: 172.19.0.1")
                appendLine("  ipv6: 'fdfe:dcba:9876::1'")
                appendLine("socks5:")
                appendLine("  port: $socksPort")
                appendLine("  address: 127.0.0.1")
                if (udp) appendLine("  udp: 'udp'")
                appendLine("mapdns:")
                appendLine("  address: 172.19.0.2")
                appendLine("  port: 53")
                appendLine("  network: 100.64.0.0")
                appendLine("  netmask: 255.192.0.0")
                appendLine("  cache-size: 10000")
                appendLine("misc:")
                appendLine("  task-stack-size: 81920")
                appendLine("  log-level: warn")
            },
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
            ?: throw IllegalStateException("VPN permission was revoked before TUN establishment")
        try {
            if (!Tun2Socks.start(hevConfig.absolutePath, tun)) throw IllegalStateException("TUN bridge did not start")
        } catch (t: Throwable) {
            runCatching { tun.close() }
            throw t
        }
        return tun
    }

    fun stopTun(tun: ParcelFileDescriptor?) {
        runCatching { Tun2Socks.stop() }
        runCatching { tun?.close() }
    }
}
