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

    /** Set when the screen should open the V2Ray configs sheet (no config yet). */
    var wantsV2RayConfigs by mutableStateOf(false)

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
            // A crash while V2Ray was connected can leave the Windows proxy pointing at a dead port.
            V2RayCore.clearSystemProxyIfOurs()
            SystemProxy.clearIfOurs()
            if (ui.method == MethodId.MITM) refreshMitmCa()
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
                if (id == MethodId.MITM) refreshMitmCa()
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
        // Two tunnels / proxies at once black-hole traffic: the side cores go down first.
        if (ui.method != MethodId.PSIPHON && PsiphonCore.running()) kotlinx.coroutines.withContext(Dispatchers.IO) { PsiphonCore.stopBlocking() }
        if (ui.method != MethodId.MITM && MitmCore.running()) kotlinx.coroutines.withContext(Dispatchers.IO) { MitmCore.stopBlocking() }
        val err = when (ui.method) {
            MethodId.MOZILLA -> connectMozilla()
            MethodId.LANTERN -> connectLantern()
            MethodId.V2RAY -> connectV2Ray()
            MethodId.PSIPHON -> connectPsiphon()
            MethodId.MITM -> connectMitm()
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
        if (ui.method == MethodId.LANTERN) lanternWatch = LanternWatch().apply { lastCheck = System.currentTimeMillis() }
        startPolling(ui.method)
        if (ui.method == MethodId.MOZILLA) checkMozillaInternet()
    }

    /**
     * Mozilla keeps its working flow: after connecting, a real internet check runs in the
     * background and only warns (it never disconnects).
     */
    private fun checkMozillaInternet() {
        val connectedAt = ui.connectedAt
        scope.launch {
            delay(1500)
            val st = runCatching { MozillaCore.status() }.getOrNull()
            val proxy = if (st != null && st.systemProxy == "set") proxyAddress(st.proxyListen) else null
            val r = InternetCheck.check(15_000, proxy)
            AppLog.write("mozilla internet check: ${if (r.ok) "ok ${r.url} ${r.ms}ms" else "failed ${r.url} ${r.error}"} (mode=${st?.systemProxy})")
            if (!r.ok && ui.phase == Phase.CONNECTED && ui.method == MethodId.MOZILLA && ui.connectedAt == connectedAt) {
                update {
                    it.copy(notice = t(
                        "موزیلا وصل است ولی آزمایش اینترنت جواب نداد. اگر سایت‌ها باز نمی‌شوند، قطع و وصل کنید یا موقعیت دیگری انتخاب کنید.",
                        "Mozilla is connected, but the internet check did not get through. If sites don't open, reconnect or pick another location.",
                    ))
                }
            }
        }
    }

    private fun proxyAddress(listen: String): java.net.InetSocketAddress? {
        if (listen.isBlank()) return null
        val host = listen.substringBeforeLast(':').trim('[', ']').let { if (it.isBlank() || it == "0.0.0.0" || it == "::") "127.0.0.1" else it }
        val port = listen.substringAfterLast(':').toIntOrNull() ?: return null
        return java.net.InetSocketAddress(host, port)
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
            MethodId.V2RAY -> kotlinx.coroutines.withContext(Dispatchers.IO) { V2RayCore.stopBlocking() }
            MethodId.PSIPHON -> kotlinx.coroutines.withContext(Dispatchers.IO) { PsiphonCore.stopBlocking() }
            MethodId.MITM -> kotlinx.coroutines.withContext(Dispatchers.IO) { MitmCore.stopBlocking() }
        }
        lanternWatch = LanternWatch()
        activeMethod = null
    }

    // ---------------------------------------------------------------- Mozilla

    /** Returns null on success, "" for a silent stop (sign-in needed), else the error text. */
    private suspend fun connectMozilla(): String? {
        update { it.copy(detail = t("در حال آماده‌سازی هستهٔ موزیلا…", "Starting the Mozilla core…")) }
        // Two tunnels at once black-hole traffic: take Lantern's down if it is still up.
        if (LanternService.available() && LanternService.status()?.status == "connected") {
            AppLog.write("mozilla connect: Lantern was still connected; disconnecting it")
            LanternService.disconnect()
        }
        if (V2RayCore.running()) kotlinx.coroutines.withContext(Dispatchers.IO) { V2RayCore.stopBlocking() }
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

    /** Set once this app run has handed the daemon its time zone + locale and refetched config. */
    private var lanternConfigRefreshed = false

    private suspend fun connectLantern(): String? {
        if (!LanternService.available()) return t("موتور لنترن در این نسخه نیست", "The Lantern engine is missing from this build")
        // Two tunnels at once black-hole traffic: make sure Mozilla is off.
        if (MozillaCore.running()) runCatching { MozillaCore.power(false) }
        if (V2RayCore.running()) kotlinx.coroutines.withContext(Dispatchers.IO) { V2RayCore.stopBlocking() }
        update { it.copy(detail = t("در حال آماده‌سازی سرویس لنترن…", "Preparing the Lantern service…")) }
        val d = LanternService.ensureDaemon(
            onInstalling = {
                update { it.copy(detail = t("نصب سرویس لنترن (یک بار؛ ویندوز اجازهٔ مدیر می‌خواهد)…", "Installing the Lantern service (once; Windows asks for admin)…")) }
            },
            onUpdating = {
                update { it.copy(detail = t("به‌روزرسانی سرویس لنترن (یک بار؛ ویندوز اجازهٔ مدیر می‌خواهد)…", "Updating the Lantern service (once; Windows asks for admin)…")) }
            },
        )
        if (d != null) {
            return if (d == "cancelled") t("برای لنترن اجازهٔ مدیر لازم است", "Lantern needs administrator permission once")
            else t("سرویس لنترن در دسترس نیست: ", "The Lantern service is unavailable: ") + d
        }
        LanternLogTail.start()

        // A tunnel left up from before is taken down so the new settings apply from scratch.
        if (LanternService.status()?.status == "connected") LanternService.disconnect()

        val skew = InternetCheck.clockSkewSeconds()
        AppLog.write("lantern connect: service ${LanternService.installedVersion()} (bundled ${LanternService.bundledVersion()}), clock skew ${skew ?: "?"}s")

        // Hand the daemon this PC's IANA time zone + locale, as Lantern's own Windows app and our
        // Android app do; without them Lantern's servers may take an Iranian user for a US one.
        val tz = LanternService.deviceTimeZone()
        val loc = LanternService.deviceLocale(tz)
        val before = LanternService.identity()
        val changed = tz.isNotBlank() && (before == null || before.timeZone != tz || before.locale != loc)
        if (changed) {
            update { it.copy(detail = t("ارسال منطقهٔ زمانی و زبان به لنترن…", "Sending your time zone and language to Lantern…")) }
            val after = LanternService.identity(tz, loc)
            AppLog.write("lantern identity: before=$before set tz=$tz locale=$loc -> $after")
        } else {
            AppLog.write("lantern identity: $before (device tz=$tz locale=$loc)")
        }
        if (changed || !lanternConfigRefreshed) {
            update { it.copy(detail = t("دریافت فهرست تازهٔ سرورهای لنترن…", "Getting a fresh Lantern server list…")) }
            val err = LanternService.updateConfig(timeoutSec = 60)
            AppLog.write("lantern update-config: ${err ?: "ok"}; country now ${LanternService.identity()?.country}")
            if (err == null) {
                lanternConfigRefreshed = true
                if (changed) LanternService.clearTunnelCache()
            }
        }

        update { it.copy(detail = t("در حال اتصال به لنترن…", "Connecting to Lantern…")) }
        val chosen = AppSettings.get("lantern_server", "auto")
        val firstErr = LanternService.connect(chosen)
        if (firstErr != null && chosen != "auto") {
            // A server picked earlier may be gone from a fresh list: fall back to Auto.
            AppLog.write("lantern connect $chosen failed ($firstErr); trying auto")
            LanternService.connect("auto")?.let { return t("لنترن وصل نشد: ", "Lantern did not connect: ") + it }
        } else if (firstErr != null) {
            return t("لنترن وصل نشد: ", "Lantern did not connect: ") + firstErr
        }
        var st: LanternService.Status? = null
        val deadline = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < deadline) {
            st = LanternService.status()
            if (st?.status == "connected") break
            if (st?.status == "error") {
                LanternService.disconnect()
                return t("لنترن خطا داد", "Lantern reported an error")
            }
            delay(1500)
        }
        val up = st?.takeIf { it.status == "connected" }
        if (up == null) {
            LanternService.disconnect()
            return t("اتصال لنترن در زمان مقرر برقرار نشد", "Lantern did not connect in time")
        }

        // The tunnel is up; make sure traffic really passes before saying "Connected".
        update { it.copy(detail = t("بررسی اتصال اینترنت…", "Checking the internet connection…")) }
        var check = InternetCheck.check(15_000, urls = InternetCheck.youtube)
        AppLog.write("lantern internet check (server ${up.server}): ${if (check.ok) "ok ${check.url} ${check.ms}ms" else "failed ${check.url} ${check.error}"}")
        if (check.ok) {
            applyLanternStatus(up)
            return null
        }

        // Like the Android app's first-connect stabilizer: try the best-measured other servers.
        // Prefer Shadowsocks: on some networks Lantern's UDP (hysteria2) servers time out while
        // its Shadowsocks ones work.
        val tags = preferredLanternTags(setOf(up.server), 4)
        for ((i, tag) in tags.withIndex()) {
            update { it.copy(detail = t("امتحان سرور دیگری از لنترن (${i + 1}/${tags.size})…", "Trying another Lantern server (${i + 1}/${tags.size})…")) }
            val err = LanternService.connect(tag)
            if (err != null) {
                AppLog.write("lantern connect $tag failed: $err")
                continue
            }
            delay(1500)
            check = InternetCheck.check(10_000, urls = InternetCheck.youtube)
            AppLog.write("lantern internet check (server $tag): ${if (check.ok) "ok ${check.url} ${check.ms}ms" else "failed ${check.url} ${check.error}"}")
            if (check.ok) {
                LanternService.status()?.let { applyLanternStatus(it) }
                update { it.copy(notice = t("لنترن با سرور دیگری وصل شد.", "Lantern connected through another server.")) }
                return null
            }
        }

        LanternService.disconnect()
        val clockHint = if (skew != null && kotlin.math.abs(skew) > 120) {
            val min = (kotlin.math.abs(skew) + 30) / 60
            t(
                "\nساعت ویندوز حدود $min دقیقه اشتباه است؛ از Settings › Time & language › Date & time گزینهٔ «Sync now» را بزنید.",
                "\nYour Windows clock is off by about $min min; fix it in Settings › Time & language › Date & time › Sync now.",
            )
        } else ""
        return t(
            "لنترن وصل شد ولی اینترنت از آن رد نشد، برای همین قطع شد. چند دقیقه بعد دوباره امتحان کنید یا از روش موزیلا استفاده کنید. اگر ادامه داشت، در تنظیمات «ذخیره‌ی لاگ‌ها» را بزنید و فایل را برای ما بفرستید.",
            "Lantern connected, but no internet traffic got through, so it was disconnected. Try again in a few minutes or use Mozilla. If it keeps happening, use Settings → Save logs and send us the file.",
        ) + clockHint
    }

    private fun applyLanternStatus(st: LanternService.Status) {
        update {
            it.copy(
                ip = if (st.ip.isNotBlank()) IpView(ip = st.ip, countryName = st.location.substringAfterLast(", ").trim(), city = st.location.substringBefore(",").trim(), latencyMs = st.latencyMs) else it.ip,
            )
        }
    }

    // ---------------------------------------------------------------- V2Ray

    /** (time, down total, up total) of the last Clash API reading. */
    private var v2rayLast: Triple<Long, Long, Long>? = null

    private suspend fun connectV2Ray(): String? {
        if (!V2RayCore.available()) return t("هستهٔ V2Ray (sing-box) در این نسخه نیست", "The V2Ray core (sing-box) is missing from this build")
        val profile = V2RayCore.selectedProfile()
        if (profile == null) {
            wantsV2RayConfigs = true
            return t("اول یک کانفیگ V2Ray اضافه کنید", "Add a V2Ray config first")
        }
        // Two tunnels at once black-hole traffic: take the others down.
        if (MozillaCore.running()) runCatching { MozillaCore.power(false) }
        if (LanternService.available() && LanternService.status()?.status == "connected") LanternService.disconnect()
        update { it.copy(detail = t("در حال اجرای هستهٔ V2Ray…", "Starting the V2Ray core…")) }
        V2RayCore.connect(profile)?.let { err ->
            AppLog.write("v2ray connect failed: $err")
            return when {
                err == "engine_missing" -> t("هستهٔ V2Ray در این نسخه نیست", "The V2Ray core is missing from this build")
                err.startsWith("unsupported") -> t("این کانفیگ پشتیبانی نمی‌شود: ", "This config is not supported: ") + err.substringAfter(": ")
                else -> t("هستهٔ V2Ray اجرا نشد: ", "The V2Ray core did not start: ") + err.substringAfter(": ").take(200)
            }
        }
        update { it.copy(detail = t("بررسی اتصال از طریق «${profile.name}»…", "Checking the connection through “${profile.name}”…")) }
        val check = InternetCheck.check(15_000, V2RayCore.proxyAddress())
        AppLog.write("v2ray internet check: ${if (check.ok) "ok ${check.url} ${check.ms}ms" else "failed ${check.url} ${check.error}"}")
        if (!check.ok) {
            kotlinx.coroutines.withContext(Dispatchers.IO) { V2RayCore.stopBlocking() }
            V2RayCore.delays[profile.id] = 0
            return t(
                "سرور «${profile.name}» جواب نداد. کانفیگ دیگری انتخاب کنید (در فهرست کانفیگ‌ها «تست همه» را بزنید).",
                "The server “${profile.name}” did not answer. Pick another config (use “Test all” in the configs list).",
            )
        }
        V2RayCore.delays[profile.id] = check.ms.toInt().coerceAtLeast(1)
        v2rayLast = null
        update {
            it.copy(
                selectionName = profile.name,
                notice = t(
                    "V2Ray روی «پراکسی سیستم» وصل است: مرورگرها و برنامه‌هایی که پراکسی ویندوز را می‌پذیرند از آن رد می‌شوند.",
                    "V2Ray is connected as the system proxy: browsers and apps that follow the Windows proxy go through it.",
                ),
            )
        }
        scope.launch {
            val ip = PublicIp.lookup(V2RayCore.proxyAddress())
            if (ip != null) update { it.copy(ip = ip) }
        }
        return null
    }

    fun setV2RayProfile(id: String) {
        V2RayCore.selectedId = id
        // Switching config while connected reconnects with the new one.
        if (ui.method == MethodId.V2RAY && ui.phase == Phase.CONNECTED) {
            scope.launch {
                lock.withLock {
                    stopActive()
                    connectLocked()
                }
            }
        }
    }

    // ---------------------------------------------------------------- Lantern watchdog

    /** Lantern server tags to try, Shadowsocks first, then by measured latency. */
    private suspend fun preferredLanternTags(exclude: Set<String>, limit: Int): List<String> {
        val list = LanternService.servers(60).filter { it.tag !in exclude && it.tag != "auto" }
        if (list.isEmpty()) return LanternService.serverTags(12).filter { it !in exclude && it != "auto" }.take(limit)
        fun isSs(t: String) = t.lowercase().let { it.contains("shadowsocks") || it == "ss" || it.startsWith("ss") }
        return list.sortedWith(
            compareBy<LanternService.Server>({ if (isSs(it.type) || isSs(it.tag)) 0 else 1 }, { if (it.latencyMs > 0) it.latencyMs else Long.MAX_VALUE }),
        ).map { it.tag }.take(limit)
    }

    private class LanternWatch {
        var lastCheck = 0L
        var fails = 0
        var logOffset = -1L
        val badServers = mutableSetOf<String>()
        var switching = false
    }

    private var lanternWatch = LanternWatch()

    /** Handshake / dial time-outs Lantern logged since the last look (its log tail file). */
    private fun lanternNewTimeouts(w: LanternWatch): Int = runCatching {
        val f = java.io.File(AppPaths.logs, "lantern-daemon.log")
        val len = f.length()
        if (w.logOffset < 0 || len < w.logOffset) {
            w.logOffset = len
            return 0
        }
        if (len == w.logOffset) return 0
        val n = java.io.RandomAccessFile(f, "r").use { raf ->
            raf.seek(w.logOffset)
            val buf = ByteArray((len - w.logOffset).coerceAtMost(2L * 1024 * 1024).toInt())
            raf.readFully(buf)
            String(buf).lineSequence().count { l ->
                val x = l.lowercase()
                x.contains("handshake timeout") || x.contains("i/o timeout") || (x.contains("dial") && x.contains("timeout"))
            }
        }
        w.logOffset = len
        n
    }.getOrDefault(0)

    /**
     * The Lantern guard: while connected, checks YouTube through the tunnel every ~45 s (sooner
     * when Lantern's log fills with time-outs). Two failed checks in a row move the connection to
     * another server, Shadowsocks first, and mark the bad one for this session.
     */
    private suspend fun lanternWatchdog() {
        val w = lanternWatch
        if (w.switching) return
        val now = System.currentTimeMillis()
        val timeouts = lanternNewTimeouts(w)
        val due = now - w.lastCheck > 45_000 || timeouts >= 15
        if (!due) return
        w.lastCheck = now
        val r = InternetCheck.check(9_000, urls = InternetCheck.youtube)
        if (r.ok) {
            w.fails = 0
            return
        }
        w.fails++
        AppLog.write("lantern guard: check failed (${r.error}), timeouts=$timeouts, fails=${w.fails}")
        if (w.fails < 2) return
        w.switching = true
        try {
            lock.withLock {
                if (ui.phase != Phase.CONNECTED || activeMethod != MethodId.LANTERN) return
                val current = LanternService.status()?.server.orEmpty()
                if (current.isNotBlank()) w.badServers += current
                update { it.copy(detail = t("نگهبان: سرور فعلی جواب نمی‌دهد، رفتن به سرور دیگر…", "Guard: this server stopped answering, moving to another…")) }
                val tags = preferredLanternTags(w.badServers, 4)
                for (tag in tags) {
                    if (LanternService.connect(tag) != null) {
                        w.badServers += tag
                        continue
                    }
                    delay(1500)
                    val c = InternetCheck.check(10_000, urls = InternetCheck.youtube)
                    AppLog.write("lantern guard: $tag -> ${if (c.ok) "ok ${c.ms}ms" else "failed ${c.error}"}")
                    if (c.ok) {
                        LanternService.status()?.let { applyLanternStatus(it) }
                        update { it.copy(detail = "", notice = t("نگهبان لنترن اتصال را به سرور سالم دیگری برد.", "The Lantern guard moved you to another working server.")) }
                        w.fails = 0
                        return
                    }
                    w.badServers += tag
                }
                update { it.copy(detail = "", notice = t("نگهبان لنترن سرور سالمی پیدا نکرد؛ شاید اینترنت شما قطع است. روش دیگری را امتحان کنید.", "The Lantern guard found no working server; your internet may be down. Try another method.")) }
                w.fails = 0
            }
        } finally {
            w.switching = false
            w.lastCheck = System.currentTimeMillis()
        }
    }

    // ---------------------------------------------------------------- Psiphon

    private suspend fun connectPsiphon(): String? {
        if (!PsiphonCore.available()) return t("موتور سایفون در این نسخه نیست", "The Psiphon engine is missing from this build")
        if (MozillaCore.running()) runCatching { MozillaCore.power(false) }
        if (LanternService.available() && LanternService.status()?.status == "connected") LanternService.disconnect()
        if (V2RayCore.running()) kotlinx.coroutines.withContext(Dispatchers.IO) { V2RayCore.stopBlocking() }
        update { it.copy(detail = t("در حال پیدا کردن سرور سایفون…", "Finding a Psiphon server…")) }
        val err = PsiphonCore.connect { s ->
            if (s % 5 == 0) update { it.copy(detail = t("در حال پیدا کردن سرور سایفون… ($s ثانیه)", "Finding a Psiphon server… (${s}s)")) }
        }
        if (err != null) {
            AppLog.write("psiphon connect failed: $err")
            return when {
                err == "engine_missing" -> t("موتور سایفون در این نسخه نیست", "The Psiphon engine is missing from this build")
                err == "timeout" -> t("سایفون در ۲ دقیقه سروری پیدا نکرد. کمی بعد دوباره امتحان کنید.", "Psiphon found no server in 2 minutes. Try again a bit later.")
                else -> t("سایفون اجرا نشد: ", "Psiphon did not start: ") + err.take(200)
            }
        }
        update { it.copy(detail = t("بررسی اتصال…", "Checking the connection…")) }
        val check = InternetCheck.check(15_000, PsiphonCore.proxyAddress())
        AppLog.write("psiphon internet check (${PsiphonCore.region}): ${if (check.ok) "ok ${check.url} ${check.ms}ms" else "failed ${check.error}"}")
        update {
            it.copy(
                selectionName = PsiphonCore.region,
                notice = t(
                    "سایفون روی «پراکسی سیستم» وصل است: مرورگرها و برنامه‌هایی که پراکسی ویندوز را می‌پذیرند از آن رد می‌شوند.",
                    "Psiphon is connected as the system proxy: browsers and apps that follow the Windows proxy go through it.",
                ),
            )
        }
        scope.launch {
            val ip = PublicIp.lookup(PsiphonCore.proxyAddress())
            if (ip != null) update { it.copy(ip = ip) }
        }
        return null
    }

    // ---------------------------------------------------------------- MITM

    private fun refreshMitmCa() {
        scope.launch(Dispatchers.IO) {
            val ok = runCatching { MitmCore.ensureCa() == null && MitmCore.caInstalled() }.getOrDefault(false)
            update { it.copy(mitmCa = ok) }
        }
    }

    fun installMitmCa() {
        scope.launch(Dispatchers.IO) {
            if (ui.mitmCa == true) return@launch
            update { it.copy(notice = t("ویندوز برای افزودن گواهی تأیید می‌خواهد؛ «Yes» را بزنید.", "Windows asks to confirm the certificate; choose “Yes”.")) }
            val err = MitmCore.installCa()
            val ok = err == null
            update {
                it.copy(
                    mitmCa = ok,
                    notice = if (ok) t("گواهی MITM نصب شد. حالا وصل شوید.", "The MITM certificate is installed. Connect now.")
                    else t("گواهی نصب نشد ($err).", "The certificate was not installed ($err)."),
                )
            }
        }
    }

    private suspend fun connectMitm(): String? {
        if (!MitmCore.available()) return t("موتور MITM در این نسخه نیست", "The MITM engine is missing from this build")
        if (MozillaCore.running()) runCatching { MozillaCore.power(false) }
        if (LanternService.available() && LanternService.status()?.status == "connected") LanternService.disconnect()
        if (V2RayCore.running()) kotlinx.coroutines.withContext(Dispatchers.IO) { V2RayCore.stopBlocking() }
        update { it.copy(detail = t("در حال اجرای MITM…", "Starting MITM…")) }
        val err = MitmCore.connect()
        if (err != null) {
            AppLog.write("mitm connect failed: $err")
            return when (err) {
                "ca_not_installed" -> {
                    update { it.copy(mitmCa = false) }
                    t("اول گواهی MITM را نصب کنید: روش اتصال ← «نصب گواهی MITM».", "Install the MITM certificate first: Connection method → “Install the MITM certificate”.")
                }
                "engine_missing" -> t("موتور MITM در این نسخه نیست", "The MITM engine is missing from this build")
                else -> t("MITM اجرا نشد: ", "MITM did not start: ") + err.substringAfter(": ").take(200)
            }
        }
        update {
            it.copy(
                mitmCa = true,
                selectionName = "",
                notice = t(
                    "MITM روشن است (پراکسی سیستم): گوگل، یوتیوب، اینستاگرام، X و… در کروم/اج باز می‌شوند. سایت‌های دیگر مستقیم می‌روند.",
                    "MITM is on (system proxy): Google, YouTube, Instagram, X… open in Chrome / Edge. Other sites go direct.",
                ),
            )
        }
        return null
    }

    // ---------------------------------------------------------------- polling

    private fun startPolling(method: String) {
        poller?.cancel()
        poller = scope.launch {
            var tick = 0
            while (isActive) {
                delay(if (method == MethodId.LANTERN) 3000 else 1500)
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
                    MethodId.V2RAY -> {
                        if (!V2RayCore.running()) {
                            update { it.copy(phase = Phase.ERROR, connectedAt = 0, error = t("هستهٔ V2Ray متوقف شد", "The V2Ray core stopped")) }
                            V2RayCore.stopBlocking()
                            activeMethod = null
                            return@launch
                        }
                        val now = System.currentTimeMillis()
                        val tot = V2RayCore.totals() ?: continue
                        val prev = v2rayLast
                        v2rayLast = Triple(now, tot.first, tot.second)
                        if (prev != null && now > prev.first) {
                            val secs = (now - prev.first) / 1000.0
                            val down = ((tot.first - prev.second).coerceAtLeast(0) / secs).toLong()
                            val up = ((tot.second - prev.third).coerceAtLeast(0) / secs).toLong()
                            update {
                                it.copy(downRate = down, upRate = up, totalBytes = tot.first + tot.second,
                                    samples = (it.samples + TrafficSample(down, up)).takeLast(36))
                            }
                        }
                    }
                    MethodId.PSIPHON, MethodId.MITM -> {
                        val alive = if (method == MethodId.PSIPHON) PsiphonCore.running() else MitmCore.running()
                        if (!alive) {
                            update { it.copy(phase = Phase.ERROR, connectedAt = 0, error = t("هستهٔ این روش متوقف شد", "This method's core stopped")) }
                            if (method == MethodId.PSIPHON) PsiphonCore.stopBlocking() else MitmCore.stopBlocking()
                            activeMethod = null
                            return@launch
                        }
                    }
                    MethodId.LANTERN -> {
                        if (tick % 5 == 0) scope.launch { lanternWatchdog() }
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
            } else if (ui.phase == Phase.CONNECTED && ui.method == MethodId.V2RAY) {
                val ip = PublicIp.lookup(V2RayCore.proxyAddress())
                if (ip != null) update { it.copy(ip = ip) }
            } else if (ui.phase == Phase.CONNECTED && ui.method == MethodId.PSIPHON) {
                val ip = PublicIp.lookup(PsiphonCore.proxyAddress())
                if (ip != null) update { it.copy(ip = ip) }
            } else {
                val ip = PublicIp.lookup()
                update { it.copy(ip = ip ?: IpView()) }
            }
            update { it.copy(ipRefreshing = false) }
        }
    }

    fun setLanternServer(tag: String) {
        AppSettings.set("lantern_server", tag)
        if (ui.method == MethodId.LANTERN && ui.phase == Phase.CONNECTED) {
            scope.launch {
                lock.withLock {
                    update { it.copy(detail = t("انتقال به سرور انتخاب‌شده…", "Switching to the chosen server…")) }
                    val err = LanternService.connect(tag)
                    if (err != null) update { it.copy(notice = t("سرور انتخابی وصل نشد: ", "The chosen server did not connect: ") + err) }
                    delay(1500)
                    LanternService.status()?.let { applyLanternStatus(it) }
                    update { it.copy(detail = "") }
                }
            }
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
        V2RayCore.stopBlocking()
        PsiphonCore.stopBlocking()
        MitmCore.stopBlocking()
        LanternLogTail.stop()
        MozillaCore.shutdown()
    }
}
