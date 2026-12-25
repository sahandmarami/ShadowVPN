package io.shadowvpn.desktop.engine

object MethodId {
    const val MOZILLA = "mozilla"
    const val LANTERN = "lantern"
    const val PROTON = "proton"
    const val V2RAY = "v2ray"
    const val PSIPHON = "psiphon"
    const val MITM = "mitm"
}

data class MethodInfo(
    val id: String,
    val nameFa: String,
    val nameEn: String,
    val descFa: String,
    val descEn: String,
    val icon: String,
    /** False = shown disabled with a "coming soon" label (no fake connect). */
    val available: Boolean,
) {
    fun name(fa: Boolean) = if (fa) nameFa else nameEn
    fun desc(fa: Boolean) = if (fa) descFa else descEn
}

val Methods = listOf(
    MethodInfo(
        MethodId.MOZILLA, "موزیلا", "Mozilla",
        "سرورهای موزیلا با حساب فایرفاکس",
        "Mozilla's servers with a Firefox account",
        "drawable/ic_method_mozilla.png", true,
    ),
    MethodInfo(
        MethodId.LANTERN, "لنترن", "Lantern",
        "شبکهٔ ضدفیلتر لنترن، بدون نیاز به حساب",
        "Lantern's anti-censorship network, no account needed",
        "drawable/ic_method_lantern.png", true,
    ),
    MethodInfo(
        MethodId.V2RAY, "V2Ray", "V2Ray",
        "کانفیگ‌های خودتان (vless، vmess، trojan، ss، hy2) با هستهٔ sing-box",
        "Your own configs (vless, vmess, trojan, ss, hy2) on the sing-box core",
        "drawable/ic_method_v2ray.png", true,
    ),
    MethodInfo(
        MethodId.PSIPHON, "سایفون", "Psiphon",
        "شبکهٔ ضدفیلتر سایفون، بدون حساب (پراکسی سیستم)",
        "Psiphon's anti-censorship network, no account (system proxy)",
        "drawable/ic_method_psiphon.png", true,
    ),
    MethodInfo(
        MethodId.MITM, "MITM", "MITM",
        "گوگل، یوتیوب، اینستاگرام و… بدون سرور، از راه CDN خودشان",
        "Google, YouTube, Instagram… with no server, through their own CDNs",
        "drawable/ic_method_mitm.png", true,
    ),
    MethodInfo(
        MethodId.PROTON, "پروتون", "Proton",
        "پروتون وی‌پی‌ان (OpenVPN / WireGuard)",
        "Proton VPN (OpenVPN / WireGuard)",
        "drawable/ic_method_proton.png", false,
    ),
)

fun methodInfo(id: String): MethodInfo = Methods.firstOrNull { it.id == id } ?: Methods[0]

enum class Phase { DISCONNECTED, CONNECTING, CONNECTED, DISCONNECTING, ERROR }

data class IpView(
    val ip: String = "",
    val countryCode: String = "",
    val countryName: String = "",
    val city: String = "",
    val latencyMs: Long = 0,
)

data class TrafficSample(val rx: Long, val tx: Long)

data class VpnUi(
    val phase: Phase = Phase.DISCONNECTED,
    val method: String = MethodId.MOZILLA,
    val detail: String = "",
    val error: String = "",
    val notice: String = "",
    val connectedAt: Long = 0L,
    val ip: IpView = IpView(),
    val ipRefreshing: Boolean = false,
    val downRate: Long = 0,
    val upRate: Long = 0,
    val totalBytes: Long = 0,
    val samples: List<TrafficSample> = emptyList(),
    val mozillaAccounts: Int? = null,
    val selection: String = "",
    val selectionName: String = "",
    /** MITM: whether this PC's certificate is in the user's Trusted Root store (null = unknown). */
    val mitmCa: Boolean? = null,
)
