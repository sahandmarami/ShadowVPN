package io.aimobix.vpn.engine.psiphon

import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import io.aimobix.vpn.engine.core.MethodCapabilities
import io.aimobix.vpn.engine.core.VpnMethodEngine
import io.aimobix.vpn.engine.local.LocalCoreTun
import io.aimobix.vpn.engine.local.LocalCoreTun.alive
import io.aimobix.vpn.model.GlobalVpnPolicy
import io.aimobix.vpn.model.LogCategory
import io.aimobix.vpn.model.VpnMethodDescriptor
import io.aimobix.vpn.service.AppLog
import io.aimobix.vpn.service.ConnectTrace
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Psiphon method: Psiphon's own open-source client, psiphon-tunnel-core's ConsoleClient
 * (GPL-3.0, built from the pinned upstream commit by .github/workflows/psiphon-core.yml and
 * shipped as lib/<abi>/libpsiphon.so). It uses Psiphon's public network settings (the
 * community "FFFF…" ids and the public remote server list); Psiphon picks among its own
 * protocols (CDN-fronted meek, OSSH, TLS, QUIC…) in parallel on every connect.
 *
 * Psiphon opens a local SOCKS port; the TUN reaches it through the hev bridge, with DNS mapped
 * by hev so names are resolved on Psiphon's side.
 */
class PsiphonEngine : VpnMethodEngine {
    override val descriptor = VpnMethodDescriptor(
        id = ID,
        nameFa = "سایفون",
        nameEn = "Psiphon",
        engineTag = "psiphon-tunnel-core",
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
    @Volatile private var tunnels = 0
    @Volatile private var region = ""

    override suspend fun refreshConfig() {}

    private fun config(dataDir: File, socksPort: Int, httpPort: Int): JSONObject = JSONObject()
        .put("LocalSocksProxyPort", socksPort)
        .put("LocalHttpProxyPort", httpPort)
        .put("PropagationChannelId", PsiphonConfig.PROPAGATION_CHANNEL_ID)
        .put("SponsorId", PsiphonConfig.SPONSOR_ID)
        .put("RemoteServerListUrl", PsiphonConfig.REMOTE_SERVER_LIST_URL)
        .put("RemoteServerListDownloadFilename", "remote_server_list")
        .put("RemoteServerListSignaturePublicKey", PsiphonConfig.REMOTE_SERVER_LIST_SIGNATURE_KEY)
        .put("ClientPlatform", "Android_${Build.VERSION.RELEASE}_io.shadowvpn.app")
        .put("DataRootDirectory", dataDir.absolutePath)
        // Keep trying until the user disconnects; Psiphon reconnects by itself after drops.
        .put("EstablishTunnelTimeoutSeconds", 0)

    override suspend fun start(
        vpnService: VpnService,
        createBuilder: () -> VpnService.Builder,
        policy: GlobalVpnPolicy,
    ) = withContext(Dispatchers.IO) {
        val c = vpnService.applicationContext
        stopCore()
        val dir = File(c.filesDir, "psiphon").apply { mkdirs() }
        val dataDir = File(dir, "data").apply { mkdirs() }
        val socks = LocalCoreTun.freePort()
        val http = LocalCoreTun.freePort()
        val cfg = File(dir, "config.json")
        cfg.writeText(config(dataDir, socks, http).toString())
        val log = File(dir, "psiphon.log")
        tunnels = 0
        region = ""
        ConnectTrace.record("Psiphon: starting the core")
        val p = LocalCoreTun.launch(
            LocalCoreTun.binary(c, "libpsiphon.so"),
            listOf("-config", cfg.absolutePath, "-dataRootDirectory", dataDir.absolutePath),
            dir, log,
            onLine = ::onNotice,
        )
        process = p

        // Finding a working server can take a while on a filtered network.
        ConnectTrace.record("Psiphon: looking for a server")
        val deadline = SystemClock.elapsedRealtime() + CONNECT_TIMEOUT_MS
        while (tunnels <= 0 && SystemClock.elapsedRealtime() < deadline) {
            if (!p.alive()) {
                val t = LocalCoreTun.tail(log)
                stopCore()
                throw IllegalStateException("Psiphon core stopped: ${t.ifBlank { "no output" }}")
            }
            delay(500)
        }
        if (tunnels <= 0) {
            stopCore()
            throw IllegalStateException("Psiphon did not find a working server in time. Try again in a minute.")
        }
        if (!LocalCoreTun.waitPort(socks, p, 5_000)) {
            stopCore()
            throw IllegalStateException("Psiphon did not open its local port")
        }
        val ms = LocalCoreTun.probe(socks, PROBE_URLS, 12, "psiphon")
        if (ms <= 0) AppLog.warn(LogCategory.CORE, "Psiphon: tunnel up but the first check did not answer")

        try {
            tun = LocalCoreTun.startTun(c, dir, socks, udp = false, createBuilder, policy)
        } catch (t: Throwable) {
            stopCore()
            throw t
        }
        tunUp = true
        ConnectTrace.record("Psiphon connected (${region.ifBlank { "?" }}${if (ms > 0) ", ${ms}ms" else ""})")
    }

    private fun onNotice(line: String) {
        val o = runCatching { JSONObject(line) }.getOrNull() ?: return
        val data = o.optJSONObject("data") ?: JSONObject()
        when (o.optString("noticeType")) {
            "Tunnels" -> tunnels = data.optInt("count", 0)
            "ConnectedServerRegion" -> region = data.optString("serverRegion")
            "Error" -> AppLog.warn(LogCategory.CORE, "Psiphon: ${data.optString("message").take(200)}")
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
        tunnels = 0
        ConnectTrace.record("Psiphon stopped")
        Unit
    }

    override fun isRunning(): Boolean = tunUp && process?.alive() == true

    override fun currentLocation(): String = region

    companion object {
        const val ID = "psiphon"
        private const val CONNECT_TIMEOUT_MS = 120_000L
        private val PROBE_URLS = listOf(
            "http://cp.cloudflare.com/generate_204",
            "https://www.gstatic.com/generate_204",
        )
    }
}

/**
 * Psiphon's public network settings, the same values Psiphon publishes for community builds of
 * its open-source client (used by warp-plus, Hiddify and others). Replace them with Shadow VPN's
 * own ids if Psiphon Inc. issues them.
 */
object PsiphonConfig {
    const val PROPAGATION_CHANNEL_ID = "FFFFFFFFFFFFFFFF"
    const val SPONSOR_ID = "FFFFFFFFFFFFFFFF"
    const val REMOTE_SERVER_LIST_URL = "https://s3.amazonaws.com//psiphon/web/mjr4-p23r-puwl/server_list_compressed"
    const val REMOTE_SERVER_LIST_SIGNATURE_KEY =
        "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/xvL9SBH5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/y1dfq47Pdymtwzp9ikpB1C5OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42KcotLFtqp0RRwLtcBRNtCdsrVsjiI1Lqz/lH+T61sGjSjQ3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7GstZALQXwEDN/qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1OgeF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/wd8lZlzZYsje/Jr8u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/6WLbFvBsoAUBItWwctO2xalKxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM="
}
