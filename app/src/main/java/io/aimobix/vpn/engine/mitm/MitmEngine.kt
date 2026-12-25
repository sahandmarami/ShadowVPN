package io.aimobix.vpn.engine.mitm

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.provider.Settings
import android.security.KeyChain
import io.aimobix.vpn.engine.core.MethodCapabilities
import io.aimobix.vpn.engine.core.VpnMethodEngine
import io.aimobix.vpn.engine.local.LocalCoreTun
import io.aimobix.vpn.model.GlobalVpnPolicy
import io.aimobix.vpn.model.LogCategory
import io.aimobix.vpn.model.VpnMethodDescriptor
import io.aimobix.vpn.service.AppLog
import io.aimobix.vpn.service.ConnectTrace
import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * MITM method (domain fronting, no server): a local Xray proxy that opens the big blocked sites
 * (Google / YouTube, Meta, X, Reddit…) by talking to their CDNs with an allowed SNI and a
 * fragmented ClientHello, then re-encrypting to the browser with a certificate signed by a CA
 * made on this phone. Profile: patterniha/MITM-DomainFronting (GPL-3.0); core: patterniha's
 * Xray-core build (MPL-2.0) with the "merge" / "oob" masks the profile needs, shipped as
 * lib/<abi>/libxray.so. The CA's private key never leaves the phone.
 *
 * The user installs the CA once (Settings → Security → Encryption & credentials → Install a
 * certificate → CA certificate). Browsers that trust user CAs (Chrome) then work; apps that
 * pin or ignore user CAs keep failing for the fronted sites.
 */
class MitmEngine : VpnMethodEngine {
    override val descriptor = VpnMethodDescriptor(
        id = ID,
        nameFa = "MITM",
        nameEn = "MITM",
        engineTag = "xray-mitm",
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
    @Volatile private var tun: ParcelFileDescriptor? = null
    @Volatile private var tunUp = false

    override suspend fun refreshConfig() {}

    override suspend fun start(
        vpnService: VpnService,
        createBuilder: () -> VpnService.Builder,
        policy: GlobalVpnPolicy,
    ) = withContext(Dispatchers.IO) {
        val c = vpnService.applicationContext
        stopCore()
        val dir = MitmCa.dir(c)
        MitmCa.ensure(c)
        if (!MitmCa.isInstalled(c)) {
            throw IllegalStateException(
                "MITM: install the Shadow VPN certificate first (Methods → MITM certificate). / " +
                    "اول گواهی MITM را نصب کنید (روش‌ها ← گواهی MITM).",
            )
        }
        copyAssets(c, dir)
        val port = LocalCoreTun.freePort()
        val h11 = LocalCoreTun.freePort()
        val h211 = LocalCoreTun.freePort()
        val template = c.assets.open("mitm/mitm-template.json").bufferedReader().use { it.readText() }
        val cfg = File(dir, "config.json")
        cfg.writeText(
            template
                .replace("__CERT__", MitmCa.certFile(c).absolutePath)
                .replace("__KEY__", MitmCa.keyFile(c).absolutePath)
                .replace("__PORT__", port.toString())
                .replace("__H11__", h11.toString())
                .replace("__H211__", h211.toString()),
        )
        val log = File(dir, "xray.log")
        ConnectTrace.record("MITM: starting the local core")
        val p = LocalCoreTun.launch(
            LocalCoreTun.binary(c, "libxray.so"),
            listOf("run", "-c", cfg.absolutePath),
            dir, log,
            env = mapOf("XRAY_LOCATION_ASSET" to dir.absolutePath),
        )
        process = p
        if (!LocalCoreTun.waitPort(port, p, 10_000)) {
            val t = LocalCoreTun.tail(log)
            stopCore()
            throw IllegalStateException("MITM core did not start: ${t.ifBlank { "no output" }}")
        }
        ConnectTrace.record("MITM: checking YouTube through the core")
        val ms = probeFronted(c, port)
        if (ms <= 0) AppLog.warn(LogCategory.CORE, "MITM: first check through the core did not answer")
        try {
            tun = LocalCoreTun.startTun(c, dir, port, udp = true, createBuilder, policy)
        } catch (t: Throwable) {
            stopCore()
            throw t
        }
        tunUp = true
        ConnectTrace.record("MITM connected${if (ms > 0) " (${ms}ms)" else ""}")
    }

    /** HTTPS to YouTube through the core, trusting our own CA (the core re-signs it). */
    private fun probeFronted(c: Context, port: Int): Int {
        val ca = runCatching { MitmCa.loadCert(c) }.getOrNull() ?: return 0
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setCertificateEntry("shadowvpn-mitm", ca)
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
        val tm = tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port)))
            .sslSocketFactory(ssl.socketFactory, tm)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(16, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
        for (url in listOf("https://www.youtube.com/generate_204", "https://www.google.com/generate_204")) {
            val t0 = SystemClock.elapsedRealtime()
            val ok = runCatching {
                client.newCall(Request.Builder().url(url).build()).execute().use { it.code in 200..399 }
            }.getOrElse {
                AppLog.warn(LogCategory.CORE, "MITM probe $url failed: ${it.message}")
                false
            }
            if (ok) return (SystemClock.elapsedRealtime() - t0).toInt().coerceAtLeast(1)
        }
        return 0
    }

    private fun copyAssets(c: Context, dir: File) {
        for (name in listOf("geoip.dat", "geosite.dat")) {
            val out = File(dir, name)
            val size = runCatching { c.assets.openFd("mitm/$name").use { it.length } }.getOrDefault(-1L)
            if (out.exists() && (size < 0 || out.length() == size)) continue
            c.assets.open("mitm/$name").use { input -> out.outputStream().use { input.copyTo(it) } }
        }
    }

    private fun stopCore() {
        process?.let { runCatching { it.destroy() } }
        process = null
    }

    override suspend fun stop() = withContext(Dispatchers.IO) {
        if (tunUp || tun != null) LocalCoreTun.stopTun(tun)
        tun = null
        tunUp = false
        stopCore()
        ConnectTrace.record("MITM stopped")
        Unit
    }

    override fun isRunning(): Boolean = tunUp && process?.let { p ->
        try {
            p.exitValue(); false
        } catch (_: IllegalThreadStateException) {
            true
        }
    } == true

    override fun currentLocation(): String = ""

    companion object {
        const val ID = "mitm"
    }
}

/** The phone's own MITM certificate authority: made once with Xray, installed by the user. */
object MitmCa {
    private const val EXPORT_NAME = "ShadowVPN-MITM-CA.crt"

    fun dir(c: Context): File = File(c.filesDir, "mitm").apply { mkdirs() }
    fun certFile(c: Context) = File(dir(c), "ca.crt")
    fun keyFile(c: Context) = File(dir(c), "ca.key")

    /** Creates the CA on first use (ten years, ECDSA P-256, made by the bundled Xray). */
    @Synchronized
    fun ensure(c: Context) {
        if (certFile(c).length() > 0 && keyFile(c).length() > 0) return
        val exe = LocalCoreTun.binary(c, "libxray.so")
        check(exe.exists()) { "MITM core is missing from this build" }
        val p = ProcessBuilder(
            exe.absolutePath, "tls", "cert", "-ca",
            "-name=Shadow VPN MITM (this device)", "-org=Shadow VPN",
            "-expire=87600h", "-file=" + File(dir(c), "ca").absolutePath,
        ).directory(dir(c)).redirectErrorStream(true).start()
        p.inputStream.bufferedReader().readText()
        p.waitFor(20, TimeUnit.SECONDS)
        check(certFile(c).length() > 0 && keyFile(c).length() > 0) { "could not create the MITM certificate" }
        keyFile(c).setReadable(false, false)
        keyFile(c).setReadable(true, true)
        AppLog.info(LogCategory.CORE, "MITM: created this device's certificate")
    }

    fun loadCert(c: Context): X509Certificate =
        certFile(c).inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) as X509Certificate }

    /** True when the user CA store holds our certificate. */
    fun isInstalled(c: Context): Boolean = runCatching {
        if (certFile(c).length() == 0L) return false
        val ours = loadCert(c).encoded
        val ks = KeyStore.getInstance("AndroidCAStore").apply { load(null, null) }
        ks.aliases().toList().any { alias ->
            alias.startsWith("user:") && (ks.getCertificate(alias)?.encoded?.contentEquals(ours) == true)
        }
    }.getOrDefault(false)

    /**
     * Puts the certificate where the user can install it: below Android 11 the system install
     * dialog opens directly; from 11 on Android only installs CAs from Settings, so the file goes
     * to Downloads and Security settings open. Returns true when an install screen was opened.
     */
    fun startInstall(c: Context): Boolean {
        ensure(c)
        val bytes = certFile(c).readBytes()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            val i = KeyChain.createInstallIntent().apply {
                putExtra(KeyChain.EXTRA_CERTIFICATE, loadCert(c).encoded)
                putExtra(KeyChain.EXTRA_NAME, "Shadow VPN MITM")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return runCatching { c.startActivity(i); true }.getOrDefault(false)
        }
        runCatching { saveToDownloads(c, bytes) }.onFailure {
            AppLog.warn(LogCategory.CORE, "MITM: could not save the certificate to Downloads: ${it.message}")
        }
        val settings = listOf(
            Intent("android.settings.SECURITY_SETTINGS"),
            Intent(Settings.ACTION_SETTINGS),
        )
        for (i in settings) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { c.startActivity(i); true }.getOrDefault(false)) return true
        }
        return false
    }

    private fun saveToDownloads(c: Context, bytes: ByteArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = c.contentResolver
            // Replace an older copy so the list shows one file.
            runCatching {
                resolver.delete(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    "${MediaStore.MediaColumns.DISPLAY_NAME}=?",
                    arrayOf(EXPORT_NAME),
                )
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, EXPORT_NAME)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/x-x509-ca-cert")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore insert failed")
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("open failed")
        } else {
            @Suppress("DEPRECATION")
            val d = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            File(d, EXPORT_NAME).writeBytes(bytes)
        }
    }
}
