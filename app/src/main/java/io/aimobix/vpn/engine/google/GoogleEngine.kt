package io.aimobix.vpn.engine.google

import android.content.Context
import android.net.VpnService
import io.aimobix.vpn.engine.core.MethodCapabilities
import io.aimobix.vpn.engine.core.VpnMethodEngine
import io.aimobix.vpn.model.GlobalVpnPolicy
import io.aimobix.vpn.model.LogCategory
import io.aimobix.vpn.model.VpnMethodDescriptor
import io.aimobix.vpn.service.AppLog
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Google method on Android: no VPN. Android 11+ does not let apps install a certificate
 * authority, so the relay serves only Shadow VPN's own browser, which trusts this device's CA.
 * Connect opens that browser (AimobixRoot handles the tap); [start] is never the path.
 */
class GoogleEngine : VpnMethodEngine {
    override val descriptor = VpnMethodDescriptor(
        id = ID,
        nameFa = "گوگل",
        nameEn = "Google",
        engineTag = "apps-script",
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
        supportsSplitTunnel = false,
        supportsAutoMtu = false,
        hasBuiltInAdFilter = false,
        isVpnTunnel = false,
    )

    override val isCoreBundled: Boolean get() = true

    override suspend fun start(vpnService: VpnService, createBuilder: () -> VpnService.Builder, policy: GlobalVpnPolicy) {
        throw IllegalStateException("Google works only inside Shadow VPN's own browser — tap Connect on the Google method to open it")
    }

    override suspend fun stop() {}
    override suspend fun refreshConfig() {}
    override fun isRunning(): Boolean = false
    override fun currentLocation(): String = ""

    companion object {
        const val ID = "google"
    }
}

/** The one relay of this app run, with the person's relay links (one per Google account). */
object GoogleRelayHolder {
    private var relay: GoogleRelay? = null
    private val _configured = MutableStateFlow(false)
    val configured: StateFlow<Boolean> = _configured

    private fun prefs(c: Context) = c.getSharedPreferences("google_method", Context.MODE_PRIVATE)

    @Synchronized
    fun get(c: Context): GoogleRelay {
        relay?.let { return it }
        val p = prefs(c)
        var key = p.getString("key", "").orEmpty()
        if (key.isBlank()) {
            key = GoogleRelay.newAuthKey()
            p.edit().putString("key", key).apply()
        }
        val r = GoogleRelay(File(c.filesDir, "google")) { AppLog.info(LogCategory.CORE, it) }
        r.authKey = key
        val stored = p.getString("links", null)
        r.links = if (stored != null) GoogleRelay.parseLinks(stored)
        else p.getString("deployment", "").orEmpty().takeIf { it.isNotBlank() }?.let { listOf(RelayLink(it)) }.orEmpty()
        r.frontIp = p.getString("front_ip", "").orEmpty()
        relay = r
        _configured.value = r.links.isNotEmpty()
        return r
    }

    fun isConfigured(c: Context) = get(c).links.isNotEmpty()

    fun authKey(c: Context) = get(c).authKey

    fun links(c: Context): List<RelayLink> = get(c).links

    fun setLinks(c: Context, list: List<RelayLink>) {
        val clean = list.distinctBy { it.id }
        prefs(c).edit().putString("links", GoogleRelay.encodeLinks(clean)).remove("deployment").apply()
        get(c).links = clean
        _configured.value = clean.isNotEmpty()
    }

    fun setDeployment(c: Context, id: String) = setLinks(c, if (id.isBlank()) emptyList() else listOf(RelayLink(id)))

    fun deployment(c: Context) = get(c).deploymentId

    fun setFrontIp(c: Context, ip: String) {
        prefs(c).edit().putString("front_ip", ip.trim()).apply()
        get(c).frontIp = ip.trim()
    }

    fun frontIp(c: Context) = get(c).frontIp
}
