package io.shadowvpn.desktop.engine

object MethodId {
    const val MOZILLA = "mozilla"
    const val LANTERN = "lantern"
    const val PROTON = "proton"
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
        "سرورهای موزیلا با حساب فایرفاکس (۵۰ گیگ رایگان در ماه)",
        "Mozilla's servers with a Firefox account (50 GB free a month)",
        "drawable/ic_method_mozilla.png", true,
    ),
    MethodInfo(
        MethodId.LANTERN, "لنترن", "Lantern",
        "شبکهٔ ضدفیلتر لنترن، بدون نیاز به حساب",
        "Lantern's anti-censorship network, no account needed",
        "drawable/ic_method_lantern.png", true,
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
