package io.shadowvpn.desktop.engine

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Connects / disconnects the selected method and publishes one [VpnUi] for the screen.
 * Only one method is up at a time: switching methods disconnects the other first.
 */
class VpnController(private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)) {
    var ui by mutableStateOf(VpnUi(method = AppSettings.method))
        private set

    /** Set when the screen should open the Mozilla sign-in. */
    var wantsMozillaSignIn by mutableStateOf(false)

    private val lock = Mutex()
    private var poller: Job? = null
    /** The method whose tunnel is (or may be) up right now. */
    private var activeMethod: String? = null

    private val fa get() = AppSettings.persian
    private fun t(faText: String, en: String) = if (fa) faText else en

    private fun update(f: (VpnUi) -> VpnUi) {
        ui = f(ui)
    }

    fun start() {
        // Warm up the Mozilla core so accounts / locations are ready, and read the Lantern state.
        scope.launch {
            if (ui.method == MethodId.MOZILLA) refreshMozillaAccounts()
            if (LanternService.available()) {
                val st = LanternService.status()
                if (st?.status == "connected") {
                    activeMethod = MethodId.LANTERN
                    if (ui.method == MethodId.LANTERN) {
                        update { it.copy(phase = Phase.CONNECTED, connectedAt = System.currentTimeMillis()) }
                        startPolling(MethodId.LANTERN)
                    }
                }
            }
        }
    }

    suspend fun refreshMozillaAccounts() {
        if (!MozillaCore.ensureStarted()) {
            update { it.copy(mozillaAccounts = null) }
            return
        }
        val n = runCatching { MozillaCore.accounts().size }.getOrNull()
        val st = runCatching { MozillaCore.status() }.getOrNull()
        update { it.copy(mozillaAccounts = n, selection = st?.selection ?: it.selection, selectionName = st?.selectionName ?: it.selectionName) }
    }

    fun selectMethod(id: String) {
        val info = methodInfo(id)
        if (!info.available) return
        if (id == ui.method) return
        AppSettings.method = id
        scope.launch {
            lock.withLock {
                val wasUp = activeMethod != null && ui.phase == Phase.CONNECTED
                if (activeMethod != null) stopActive()
                update { VpnUi(method = id, mozillaAccounts = it.mozillaAccounts, selection = it.selection, selectionName = it.selectionName) }
                if (id == MethodId.MOZILLA) refreshMozillaAccounts()
                if (wasUp) connectLocked()
            }
        }
    }

    fun toggle() {
        scope.launch {
            lock.withLock {
                when (ui.phase) {
                    Phase.CONNECTED, Phase.CONNECTING -> disconnectLocked()
                    Phase.DISCONNECTING -> Unit
                    else -> connectLocked()
                }
            }
        }
    }

    fun dismissError() = update { it.copy(phase = if (it.phase == Phase.ERROR) Phase.DISCONNECTED else it.phase, error = "") }

    private suspend fun connectLocked() {
        update { it.copy(phase = Phase.CONNECTING, error = "", notice = "", detail = "") }
        val err = when (ui.method) {
            MethodId.MOZILLA -> connectMozilla()
            MethodId.LANTERN -> connectLantern()
            else -> t("این روش هنوز روی ویندوز فعال نیست", "This method is not available on Windows yet")
        }
        if (err != null) {
            if (err.isEmpty()) {
                update { it.copy(phase = Phase.DISCONNECTED, detail = "") }
            } else {
                update { it.copy(phase = Phase.ERROR, error = err, detail = "") }
            }
            return
        }
        activeMethod = ui.method
        update { it.copy(phase = Phase.CONNECTED, connectedAt = System.currentTimeMillis(), detail = "", samples = emptyList()) }
        startPolling(ui.method)
    }

    private suspend fun disconnectLocked() {
        update { it.copy(phase = Phase.DISCONNECTING) }
        stopActive()
        update { it.copy(phase = Phase.DISCONNECTED, connectedAt = 0, downRate = 0, upRate = 0, totalBytes = 0, samples = emptyList(), detail = "") }
        refreshIp()
    }

    private suspend fun stopActive() {
        poller?.cancel()
        poller = null
        when (activeMethod ?: ui.method) {
            MethodId.MOZILLA -> runCatching { MozillaCore.power(false) }
            MethodId.LANTERN -> LanternService.disconnect()
        }
        activeMethod = null
    }

    // ---------------------------------------------------------------- Mozilla

    /** Returns null on success, "" for a silent stop (sign-in needed), else the error text. */
    private suspend fun connectMozilla(): String? {
        update { it.copy(detail = t("در حال آماده‌سازی هستهٔ موزیلا…", "Starting the Mozilla core…")) }
        if (!MozillaCore.ensureStarted()) {
            return when (MozillaCore.lastStartError) {
                "port_in_use" -> t("پورت 10820 دست برنامهٔ دیگری است (مثلاً یک کلاینت دیگر). آن را ببندید و دوباره امتحان کنید.",
                    "Port 10820 is used by another program (another client?). Close it and try again.")
                else -> t("هستهٔ موزیلا اجرا نشد: ", "The Mozilla core did not start: ") + MozillaCore.lastStartError
            }
        }
        val accounts = runCatching { MozillaCore.accounts() }.getOrNull().orEmpty()
        update { it.copy(mozillaAccounts = accounts.size) }
        if (accounts.isEmpty()) {
            wantsMozillaSignIn = true
            return ""
        }
        var st = runCatching { MozillaCore.status() }.getOrElse { return it.message ?: "status" }
        var mode = AppSettings.mozillaMode
        if (mode == "tun" && !st.tunSupported) mode = "set"
        if (mode == "tun" && !st.tunInstalled) {
            update { it.copy(detail = t("نصب سرویس تونل (یک بار؛ ویندوز اجازهٔ مدیر می‌خواهد)…", "Installing the TUN service (once; Windows asks for admin)…")) }
            val res = MozillaCore.installTunService()
            if (res != null) {
                mode = "set"
                update {
                    it.copy(notice = if (res == "cancelled") t("اجازهٔ مدیر داده نشد؛ با حالت «پراکسی سیستم» وصل می‌شویم.", "Admin permission refused; connecting in system-proxy mode.")
                    else t("نصب سرویس تونل ناموفق بود ($res)؛ حالت «پراکسی سیستم» استفاده شد.", "TUN service install failed ($res); using system-proxy mode."))
                }
            }
        }
        runCatching { MozillaCore.setMode(mode) }.onFailure { return it.message ?: "mode" }
        update { it.copy(detail = t("در حال اتصال به سرورهای موزیلا…", "Connecting to Mozilla's servers…")) }
        runCatching { MozillaCore.power(true) }.onFailure { return it.message ?: "power" }
        val deadline = System.currentTimeMillis() + 75_000
        while (System.currentTimeMillis() < deadline) {
            delay(1000)
            st = runCatching { MozillaCore.status() }.getOrNull() ?: continue
            if (st.connectFailure.isNotBlank()) {
                runCatching { MozillaCore.power(false) }
                return mozillaFailure(st.connectFailure, st.message)
            }
            if (st.phase == "error" && !st.connectPending) {
                runCatching { MozillaCore.power(false) }
                return st.message.ifBlank { "error" }
            }
            val tunOk = mode != "tun" || st.tunState == "on"
            if (mode == "tun" && st.tunState == "error") {
                runCatching { MozillaCore.power(false) }
                return t("تونل باز نشد: ", "The TUN did not start: ") + st.tunMessage.ifBlank { st.tunCode }
            }
            if (st.phase == "running" && !st.connectPending && tunOk) {
                applyMozillaStatus(st)
                return null
            }
            if (st.message.isNotBlank()) update { it.copy(detail = st.message) }
        }
        runCatching { MozillaCore.power(false) }
        return t("اتصال به موزیلا در زمان مقرر برقرار نشد", "Mozilla did not connect in time")
    }

    private fun mozillaFailure(code: String, message: String): String = when (code) {
        "no_account" -> t("حساب فعالی نیست؛ وارد حساب فایرفاکس شوید", "No usable account; sign in to Firefox")
        else -> t("اتصال برقرار نشد", "Could not connect") + " (" + message.ifBlank { code } + ")"
    }

    private fun applyMozillaStatus(st: MozillaCore.Status) {
        update {
            val samples = (it.samples + TrafficSample(st.downRate, st.upRate)).takeLast(36)
            it.copy(
                ip = if (st.exitIp.isNotBlank()) IpView(st.exitIp, st.exitCountryCode, st.exitCountryName, st.exitCity, st.latencyMs) else it.ip,
                downRate = st.downRate,
                upRate = st.upRate,
                totalBytes = st.total,
                samples = samples,
                selection = st.selection,
                selectionName = st.selectionName,
            )
        }
    }

    // ---------------------------------------------------------------- Lantern

    private suspend fun connectLantern(): String? {
        if (!LanternService.available()) return t("موتور لنترن در این نسخه نیست", "The Lantern engine is missing from this build")
        update { it.copy(detail = t("در حال آماده‌سازی سرویس لنترن…", "Preparing the Lantern service…")) }
        val d = LanternService.ensureDaemon {
            update { it.copy(detail = t("نصب سرویس لنترن (یک بار؛ ویندوز اجازهٔ مدیر می‌خواهد)…", "Installing the Lantern service (once; Windows asks for admin)…")) }
        }
        if (d != null) {
            return if (d == "cancelled") t("برای لنترن اجازهٔ مدیر لازم است", "Lantern needs administrator permission once")
            else t("سرویس لنترن در دسترس نیست: ", "The Lantern service is unavailable: ") + d
        }
        update { it.copy(detail = t("در حال اتصال به لنترن…", "Connecting to Lantern…")) }
        LanternService.connect()?.let { return t("لنترن وصل نشد: ", "Lantern did not connect: ") + it }
        val deadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < deadline) {
            val st = LanternService.status()
            if (st?.status == "connected") {
                applyLanternStatus(st)
                return null
            }
            if (st?.status == "error") return t("لنترن خطا داد", "Lantern reported an error")
            delay(1500)
        }
        LanternService.disconnect()
        return t("اتصال لنترن در زمان مقرر برقرار نشد", "Lantern did not connect in time")
    }

    private fun applyLanternStatus(st: LanternService.Status) {
        update {
            it.copy(
                ip = if (st.ip.isNotBlank()) IpView(ip = st.ip, countryName = st.location.substringAfterLast(", ").trim(), city = st.location.substringBefore(",").trim(), latencyMs = st.latencyMs) else it.ip,
            )
        }
    }

    // ---------------------------------------------------------------- polling

    private fun startPolling(method: String) {
        poller?.cancel()
        poller = scope.launch {
            var tick = 0
            while (isActive) {
                delay(if (method == MethodId.MOZILLA) 1500 else 3000)
                tick++
                if (ui.phase != Phase.CONNECTED || activeMethod != method) continue
                when (method) {
                    MethodId.MOZILLA -> {
                        val st = runCatching { MozillaCore.status() }.getOrNull() ?: continue
                        if (st.phase == "off") {
                            update { it.copy(phase = Phase.DISCONNECTED, connectedAt = 0) }
                            activeMethod = null
                            return@launch
                        }
                        applyMozillaStatus(st)
                    }
                    MethodId.LANTERN -> {
                        val tp = LanternService.throughput()
                        if (tp != null) update {
                            it.copy(downRate = tp.first, upRate = tp.second,
                                samples = (it.samples + TrafficSample(tp.first, tp.second)).takeLast(36))
                        }
                        if (tick % 4 == 0) {
                            val st = LanternService.status()
                            if (st != null && st.status == "disconnected") {
                                update { it.copy(phase = Phase.DISCONNECTED, connectedAt = 0) }
                                activeMethod = null
                                return@launch
                            }
                            if (st != null) applyLanternStatus(st)
                        }
                    }
                }
            }
        }
    }

    /** Public IP when no tunnel is up (direct), from a plain HTTPS lookup. */
    fun refreshIp() {
        scope.launch {
            update { it.copy(ipRefreshing = true) }
            if (ui.phase == Phase.CONNECTED && ui.method == MethodId.MOZILLA) {
                runCatching { MozillaCore.call("POST", "/api/test", "{}", 30) }
                runCatching { MozillaCore.status() }.getOrNull()?.let { applyMozillaStatus(it) }
            } else if (ui.phase == Phase.CONNECTED && ui.method == MethodId.LANTERN) {
                LanternService.status()?.let { applyLanternStatus(it) }
            } else {
                val ip = PublicIp.lookup()
                update { it.copy(ip = ip ?: IpView()) }
            }
            update { it.copy(ipRefreshing = false) }
        }
    }

    fun setMozillaLocation(code: String) {
        scope.launch {
            runCatching { MozillaCore.setLocation(code) }
            refreshMozillaAccounts()
        }
    }

    /** Called on window close: take every tunnel down. */
    @Volatile private var shutDown = false

    fun shutdown() {
        if (shutDown) return
        shutDown = true
        poller?.cancel()
        if (activeMethod == MethodId.LANTERN) LanternService.disconnectBlocking()
        MozillaCore.shutdown()
    }
}
