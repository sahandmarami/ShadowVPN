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
        // Psiphon: psiphon-tunnel-core ConsoleClient (GPL-3.0) on Psiphon's public network settings.
        io.aimobix.vpn.engine.psiphon.PsiphonEngine(),
        // MITM: local domain-fronting proxy (patterniha Xray build + MITM-DomainFronting profile).
        io.aimobix.vpn.engine.mitm.MitmEngine(),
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
