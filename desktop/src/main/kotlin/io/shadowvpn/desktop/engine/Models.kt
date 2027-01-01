package io.shadowvpn.desktop.engine

object MethodId {
    const val MOZILLA = "mozilla"
    const val LANTERN = "lantern"
    const val PROTON = "proton"
    const val V2RAY = "v2ray"
    const val WINDSCRIBE = "windscribe"
    const val DNS = "dns"
    const val GOOGLE = "google"
    const val SERVERLESS = "serverless"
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
        MethodId.WINDSCRIBE, "Windscribe", "Windscribe",
        "با حساب Windscribe خودتان، پراکسی HTTPS روی پورت ۴۴۳",
        "Your own Windscribe account, HTTPS proxies on port 443",
        "drawable/ic_method_windscribe.png", true,
    ),
    MethodInfo(
        MethodId.DNS, "DNS", "DNS",
        "تونل DNS (DNSTT / Slipstream) برای قطعی اینترنت بین‌الملل",
        "DNS tunnel (DNSTT / Slipstream) for international-internet cuts",
        "drawable/ic_method_dns.png", true,
    ),
    MethodInfo(
        MethodId.GOOGLE, "گوگل", "Google",
        "رله با Apps Script حساب گوگل خودتان (فقط وب)",
        "Relay through your own Google Apps Script (web only)",
        "drawable/ic_method_google.png", true,
    ),
    MethodInfo(
        MethodId.SERVERLESS, "بدون سرور", "Serverless",
        "بدون سرور: تکه‌تکه کردن TLS و DNS امن (Xray)، برای فیلترینگ معمولی",
        "No server: fragmented TLS + secure DNS (Xray), for normal filtering",
        "drawable/ic_method_serverless.png", true,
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
)
