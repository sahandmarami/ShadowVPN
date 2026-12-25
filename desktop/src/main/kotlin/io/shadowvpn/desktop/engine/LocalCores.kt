package io.shadowvpn.desktop.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit

/** Helpers shared by the Psiphon and MITM methods (separate core programs + Windows proxy). */
internal object CoreProc {
    fun freePort(prefer: Int = 0): Int {
        if (prefer > 0) {
            val free = runCatching { ServerSocket(prefer, 1, java.net.InetAddress.getByName("127.0.0.1")).use { true } }.getOrDefault(false)
            if (free) return prefer
        }
        return ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
    }

    suspend fun waitPort(p: Int, proc: Process, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) return false
            if (runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", p), 300) } }.isSuccess) return true
            delay(200)
        }
        return false
    }

    fun tail(f: File, n: Int = 500): String = runCatching { f.readText().takeLast(n).trim() }.getOrDefault("")

    fun stop(p: Process?) {
        if (p == null) return
        runCatching {
            p.destroy()
            if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
        }
    }

    fun run(timeoutSec: Long, vararg cmd: String): Pair<Int, String> {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        p.outputStream.close()
        val out = StringBuilder()
        val t = Thread { runCatching { out.append(p.inputStream.bufferedReader().readText()) } }.apply { start() }
        if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) p.destroyForcibly()
        t.join(1000)
        return (runCatching { p.exitValue() }.getOrDefault(-1)) to out.toString()
    }
}

/**
 * The Windows system proxy (WinINet, what Edge / Chrome follow) for the Psiphon and MITM
 * methods. The port we set is remembered so a crash leaves nothing behind: [clearIfOurs] runs at
 * start-up and on disconnect.
 */
object SystemProxy {
    private const val KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings"

    fun set(port: Int) {
        if (!AppPaths.isWindows) return
        CoreProc.run(10, "reg.exe", "add", KEY, "/v", "ProxyServer", "/t", "REG_SZ", "/d", "127.0.0.1:$port", "/f")
        CoreProc.run(10, "reg.exe", "add", KEY, "/v", "ProxyOverride", "/t", "REG_SZ", "/d", "localhost;127.*;10.*;172.16.*;192.168.*;<local>", "/f")
        CoreProc.run(10, "reg.exe", "add", KEY, "/v", "ProxyEnable", "/t", "REG_DWORD", "/d", "1", "/f")
        AppSettings.set("sysproxy_port", port.toString())
        notifyWinInet()
        AppLog.write("system proxy set to 127.0.0.1:$port")
    }

    fun clearIfOurs() {
        if (!AppPaths.isWindows) return
        val ours = AppSettings.get("sysproxy_port", "").ifBlank { return }
        runCatching {
            val q = CoreProc.run(10, "reg.exe", "query", KEY, "/v", "ProxyServer").second
            if (q.contains("127.0.0.1:$ours")) {
                CoreProc.run(10, "reg.exe", "add", KEY, "/v", "ProxyEnable", "/t", "REG_DWORD", "/d", "0", "/f")
                notifyWinInet()
                AppLog.write("system proxy 127.0.0.1:$ours cleared")
            }
        }
        AppSettings.set("sysproxy_port", "")
    }

    private fun notifyWinInet() {
        CoreProc.run(
            20, "powershell.exe", "-NoProfile", "-NonInteractive", "-Command",
            "\$s='[DllImport(\"wininet.dll\")] public static extern bool InternetSetOption(IntPtr h,int o,IntPtr b,int l);';" +
                "\$t=Add-Type -MemberDefinition \$s -Name W -Namespace SVP -PassThru;" +
                "\$t::InternetSetOption([IntPtr]::Zero,39,[IntPtr]::Zero,0)|Out-Null;\$t::InternetSetOption([IntPtr]::Zero,37,[IntPtr]::Zero,0)|Out-Null",
        )
    }
}

/**
 * Psiphon on Windows: psiphon.exe, Psiphon's own open-source client (psiphon-tunnel-core
 * ConsoleClient, GPL-3.0, built from the pinned upstream commit), on Psiphon's public network
 * settings. Connected = its "Tunnels" notice counts at least one; its local HTTP proxy then
 * becomes the Windows system proxy.
 */
object PsiphonCore {
    private val dir: File get() = File(AppPaths.home, "psiphon").apply { mkdirs() }
    val exe: File get() = AppPaths.engine("psiphon")
    private var process: Process? = null
    @Volatile var tunnels = 0
        private set
    @Volatile var region = ""
        private set
    @Volatile var socksPort = 0
        private set
    @Volatile var httpPort = 0
        private set

    fun available() = exe.isFile
    fun running() = process?.isAlive == true

    private const val SIGNATURE_KEY =
        "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/xvL9SBH5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/y1dfq47Pdymtwzp9ikpB1C5OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42KcotLFtqp0RRwLtcBRNtCdsrVsjiI1Lqz/lH+T61sGjSjQ3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7GstZALQXwEDN/qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1OgeF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/wd8lZlzZYsje/Jr8u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/6WLbFvBsoAUBItWwctO2xalKxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM="

    /** Starts Psiphon and waits for a tunnel. Returns null on success, else a reason. */
    suspend fun connect(timeoutMs: Long = 120_000, onWaiting: (Int) -> Unit = {}): String? = withContext(Dispatchers.IO) {
        if (!available()) return@withContext "engine_missing"
        stopBlocking()
        val data = File(dir, "data").apply { mkdirs() }
        socksPort = CoreProc.freePort()
        httpPort = CoreProc.freePort(10840)
        val cfg = File(dir, "config.json")
        cfg.writeText(
            JSONObject()
                .put("LocalSocksProxyPort", socksPort)
                .put("LocalHttpProxyPort", httpPort)
                .put("PropagationChannelId", "FFFFFFFFFFFFFFFF")
                .put("SponsorId", "FFFFFFFFFFFFFFFF")
                .put("RemoteServerListUrl", "https://s3.amazonaws.com//psiphon/web/mjr4-p23r-puwl/server_list_compressed")
                .put("RemoteServerListDownloadFilename", "remote_server_list")
                .put("RemoteServerListSignaturePublicKey", SIGNATURE_KEY)
                .put("ClientPlatform", "Windows_ShadowVPN")
                .put("DataRootDirectory", data.absolutePath)
                .put("EstablishTunnelTimeoutSeconds", 0)
                .toString(2),
        )
        val log = File(AppPaths.logs, "psiphon.log")
        if (log.length() > 4L * 1024 * 1024) log.delete()
        tunnels = 0
        region = ""
        val p = runCatching {
            ProcessBuilder(exe.absolutePath, "-config", cfg.absolutePath, "-dataRootDirectory", data.absolutePath)
                .directory(dir).redirectErrorStream(true).start()
        }.getOrElse { return@withContext "start: ${it.message}" }
        p.outputStream.close()
        process = p
        Thread({
            runCatching {
                p.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        runCatching { log.appendText(line + "\n") }
                        val o = runCatching { JSONObject(line) }.getOrNull() ?: return@forEach
                        val d = o.optJSONObject("data") ?: JSONObject()
                        when (o.optString("noticeType")) {
                            "Tunnels" -> tunnels = d.optInt("count", 0)
                            "ConnectedServerRegion" -> region = d.optString("serverRegion")
                        }
                    }
                }
            }
        }, "psiphon-log").apply { isDaemon = true }.start()
        val start = System.currentTimeMillis()
        while (tunnels <= 0) {
            if (!p.isAlive) {
                val t = CoreProc.tail(log)
                stopBlocking()
                return@withContext "core: ${t.ifBlank { "stopped" }}"
            }
            val waited = System.currentTimeMillis() - start
            if (waited > timeoutMs) {
                stopBlocking()
                return@withContext "timeout"
            }
            onWaiting((waited / 1000).toInt())
            delay(500)
        }
        if (!CoreProc.waitPort(httpPort, p, 5000)) {
            stopBlocking()
            return@withContext "no local port"
        }
        SystemProxy.set(httpPort)
        null
    }

    fun proxyAddress(): InetSocketAddress? = if (running() && httpPort > 0) InetSocketAddress("127.0.0.1", httpPort) else null

    fun stopBlocking() {
        val p = process
        process = null
        CoreProc.stop(p)
        tunnels = 0
        SystemProxy.clearIfOurs()
    }
}

/**
 * MITM on Windows: xray.exe (patterniha's Xray-core build, MPL-2.0) with the
 * MITM-DomainFronting profile (GPL-3.0) as a local proxy, set as the Windows system proxy. Its
 * certificate authority is made on this PC and added to the user's Trusted Root store (Windows
 * asks once); the key stays in %APPDATA%\ShadowVPN\mitm.
 */
object MitmCore {
    private val dir: File get() = File(AppPaths.home, "mitm").apply { mkdirs() }
    val exe: File get() = AppPaths.engine("xray")
    private val certFile get() = File(dir, "ca.crt")
    private val keyFile get() = File(dir, "ca.key")
    private var process: Process? = null
    @Volatile var port = 0
        private set

    fun available() = exe.isFile && File(AppPaths.engines, "mitm-template.json").isFile
    fun running() = process?.isAlive == true

    /** Makes this PC's CA once (ten years, by the bundled Xray). Returns null or a reason. */
    @Synchronized
    fun ensureCa(): String? {
        if (certFile.length() > 0 && keyFile.length() > 0) return null
        if (!exe.isFile) return "engine_missing"
        val (code, out) = CoreProc.run(
            30, exe.absolutePath, "tls", "cert", "-ca",
            "-name=Shadow VPN MITM (this PC)", "-org=Shadow VPN",
            "-expire=87600h", "-file=" + File(dir, "ca").absolutePath,
        )
        if (certFile.length() == 0L || keyFile.length() == 0L) return "cert: exit $code ${out.takeLast(200)}"
        AppLog.write("mitm: created this PC's certificate")
        return null
    }

    private fun thumbprint(): String? = runCatching {
        val c = certFile.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate }
        MessageDigest.getInstance("SHA-1").digest(c.encoded).joinToString("") { "%02X".format(it) }
    }.getOrNull()

    fun caInstalled(): Boolean {
        if (!AppPaths.isWindows) return true
        val tp = thumbprint() ?: return false
        val (_, out) = CoreProc.run(20, "powershell.exe", "-NoProfile", "-NonInteractive", "-Command", "Test-Path Cert:\\CurrentUser\\Root\\$tp")
        return out.trim().endsWith("True")
    }

    /** Adds the CA to the user's Trusted Root store; Windows shows its own confirmation. */
    fun installCa(): String? {
        ensureCa()?.let { return it }
        if (!AppPaths.isWindows) return null
        val (code, out) = CoreProc.run(120, "certutil.exe", "-user", "-addstore", "Root", certFile.absolutePath)
        AppLog.write("mitm: certutil exit $code ${out.lines().lastOrNull { it.isNotBlank() }.orEmpty()}")
        return if (caInstalled()) null else if (code == 0) "not confirmed" else "certutil exit $code"
    }

    fun removeCa(): String? {
        val tp = thumbprint() ?: return null
        val (code, _) = CoreProc.run(60, "certutil.exe", "-user", "-delstore", "Root", tp)
        return if (code == 0) null else "certutil exit $code"
    }

    suspend fun connect(): String? = withContext(Dispatchers.IO) {
        if (!available()) return@withContext "engine_missing"
        stopBlocking()
        ensureCa()?.let { return@withContext it }
        if (!caInstalled()) return@withContext "ca_not_installed"
        // Geo files live next to xray.exe (Xray's default asset folder).
        port = CoreProc.freePort(10850)
        val h11 = CoreProc.freePort()
        val h211 = CoreProc.freePort()
        val template = File(AppPaths.engines, "mitm-template.json").readText()
        val cfg = File(dir, "config.json")
        cfg.writeText(
            template
                .replace("__CERT__", certFile.absolutePath.replace("\\", "/"))
                .replace("__KEY__", keyFile.absolutePath.replace("\\", "/"))
                .replace("__PORT__", port.toString())
                .replace("__H11__", h11.toString())
                .replace("__H211__", h211.toString()),
        )
        val log = File(AppPaths.logs, "xray-mitm.log")
        val p = runCatching {
            ProcessBuilder(exe.absolutePath, "run", "-c", cfg.absolutePath)
                .directory(dir)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.to(log))
                .apply { environment()["XRAY_LOCATION_ASSET"] = AppPaths.engines.absolutePath }
                .start()
        }.getOrElse { return@withContext "start: ${it.message}" }
        p.outputStream.close()
        process = p
        if (!CoreProc.waitPort(port, p, 12_000)) {
            val t = CoreProc.tail(log)
            stopBlocking()
            return@withContext "core: ${t.ifBlank { "no output" }}"
        }
        SystemProxy.set(port)
        null
    }

    fun proxyAddress(): InetSocketAddress? = if (running() && port > 0) InetSocketAddress("127.0.0.1", port) else null

    fun stopBlocking() {
        val p = process
        process = null
        CoreProc.stop(p)
        SystemProxy.clearIfOurs()
    }
}
