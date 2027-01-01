package io.aimobix.vpn.engine

import io.aimobix.vpn.model.VpnMethodDescriptor
import io.aimobix.vpn.engine.core.VpnMethodEngine
import io.aimobix.vpn.engine.lantern.LanternEngine
import io.aimobix.vpn.engine.proton.ProtonEngine

/**
 * Central pluggable registry for Aimobix connection methods.
 * To add a new method in the future, implement [VpnMethodEngine] and append it to [engines].
 */
object MethodRegistry {

    private val engines: List<VpnMethodEngine> = listOf(
        LanternEngine(),
        ProtonEngine(),
        // Mozilla: bundled core.aar + hev-socks5-tunnel (preview stub reports unavailable).
        io.aimobix.vpn.mozilla.MozillaEngine(),
        // V2Ray: the user's own configs on the bundled sing-box core.
        io.aimobix.vpn.engine.v2ray.V2RayEngine(),
        // Windscribe: the person's own Windscribe account on its HTTPS proxies (port 443), via sing-box.
        io.aimobix.vpn.engine.windscribe.WindscribeEngine(),
        // DNS: DNS tunnels (dnstt / Slipstream) for international-internet cuts, whole device.
        io.aimobix.vpn.engine.dnstunnel.DnsTunnelEngine(),
        // Google: the person's own Apps Script relay, inside Shadow VPN's own browser (no VPN).
        io.aimobix.vpn.engine.google.GoogleEngine(),
        // Serverless: no server; direct connections with a fragmented TLS ClientHello (Xray), whole device.
        io.aimobix.vpn.engine.serverless.ServerlessEngine(),
        // DnsScannerEngine temporarily removed from the roster (user request, 2026-12-15):
        // its classes stay in the tree, only the method entry is unregistered.
        // Future methods plug in here seamlessly without modifying UI screens.
    )

    val methods: List<VpnMethodDescriptor>
        get() = engines.map { it.descriptor }

    fun engineFor(methodId: String): VpnMethodEngine =
        engines.firstOrNull { it.descriptor.id == methodId } ?: engines.first()

    fun descriptorFor(methodId: String): VpnMethodDescriptor =
        engineFor(methodId).descriptor
}
