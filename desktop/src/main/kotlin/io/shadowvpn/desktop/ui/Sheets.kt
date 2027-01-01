package io.shadowvpn.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.shadowvpn.desktop.engine.AppSettings
import io.shadowvpn.desktop.engine.LogExporter
import io.shadowvpn.desktop.engine.MethodId
import io.shadowvpn.desktop.engine.Methods
import io.shadowvpn.desktop.engine.MozillaCore
import io.shadowvpn.desktop.theme.ShadowStyle
import kotlinx.coroutines.launch
import java.util.Locale

/** Bottom sheet over the whole window, like the Android ModalBottomSheet. */
@Composable
fun ShadowSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (!visible) return
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDismiss() },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF161C36), Color(0xFF0F1428))))
                .border(1.dp, ShadowStyle.CardBorder, RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .size(width = 42.dp, height = 4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color.White.copy(alpha = 0.2f)),
            )
            Spacer(Modifier.height(12.dp))
            Text(title, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = ShadowStyle.TextPrimary)
            Spacer(Modifier.height(12.dp))
            // A visible scrollbar on the side so long lists can be dragged with the mouse.
            val scroll = rememberScrollState()
            Box(Modifier.weight(1f, fill = false)) {
                Column(modifier = Modifier.padding(end = 10.dp).verticalScroll(scroll), content = content)
                androidx.compose.foundation.VerticalScrollbar(
                    adapter = androidx.compose.foundation.rememberScrollbarAdapter(scroll),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                    style = androidx.compose.foundation.ScrollbarStyle(
                        minimalHeight = 36.dp,
                        thickness = 6.dp,
                        shape = RoundedCornerShape(3.dp),
                        hoverDurationMillis = 200,
                        unhoverColor = Color.White.copy(alpha = 0.22f),
                        hoverColor = ShadowStyle.accent1.copy(alpha = 0.75f),
                    ),
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
fun ActionPill(label: String, color: Color, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.16f))
            .border(1.dp, color.copy(alpha = 0.55f), RoundedCornerShape(50))
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
private fun CheckMark(selected: Boolean) {
    val a1 = ShadowStyle.accent1
    val a2 = ShadowStyle.accent2
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .then(
                if (selected) Modifier.background(Brush.linearGradient(listOf(a2, a1)))
                else Modifier.border(1.5.dp, ShadowStyle.TextMuted, CircleShape),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Text("✓", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/** The method sheet: Mozilla / Lantern / Proton with the user's neon icons. */
@Composable
fun MethodSheet(
    visible: Boolean,
    fa: Boolean,
    selected: String,
    mozillaAccounts: Int?,
    onSelect: (String) -> Unit,
    onOpenAccounts: () -> Unit,
    onOpenServers: () -> Unit,
    onDismiss: () -> Unit,
    onOpenLanternServers: () -> Unit = {},
    onOpenV2Ray: () -> Unit = {},
    v2rayCount: Int = 0,
    onOpenWindscribe: () -> Unit = {},
    windscribeUser: String = "",
    onOpenDns: () -> Unit = {},
    onOpenGoogle: () -> Unit = {},
) {
    ShadowSheet(visible, onDismiss, if (fa) "روش اتصال" else "Connection method") {
        val a1 = ShadowStyle.accent1
        val a2 = ShadowStyle.accent2
        Methods.forEach { m ->
            val isSel = m.id == selected
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 5.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(ShadowStyle.CardFill.copy(alpha = 0.8f))
                    .border(
                        if (isSel) 1.5.dp else 1.dp,
                        if (isSel) Brush.linearGradient(listOf(a2, a1)) else Brush.linearGradient(listOf(ShadowStyle.CardBorder, ShadowStyle.CardBorder)),
                        RoundedCornerShape(18.dp),
                    )
                    .graphicsLayer { alpha = if (m.available) 1f else 0.55f }
                    .clickable(enabled = m.available) { onSelect(m.id) }
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(bitmap = rememberBitmap(m.icon), contentDescription = null, modifier = Modifier.size(42.dp).clip(RoundedCornerShape(11.dp)))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(m.name(fa), color = ShadowStyle.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        if (!m.available) {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (fa) "به‌زودی" else "Soon",
                                color = ShadowStyle.Busy,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(ShadowStyle.Busy.copy(alpha = 0.14f))
                                    .padding(horizontal = 8.dp, vertical = 1.dp),
                            )
                        }
                    }
                    Text(m.desc(fa), color = ShadowStyle.TextSecondary, fontSize = 11.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (m.available) CheckMark(isSel)
            }
        }
        if (selected == MethodId.MOZILLA) {
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionPill(
                    label = (if (fa) "حساب‌های فایرفاکس" else "Firefox accounts") + (mozillaAccounts?.let { " ($it)" } ?: ""),
                    color = a1,
                    modifier = Modifier.weight(1f),
                    onClick = onOpenAccounts,
                )
                ActionPill(label = if (fa) "سرورها" else "Servers", color = a2, modifier = Modifier.weight(1f), onClick = onOpenServers)
            }
        }
        if (selected == MethodId.LANTERN) {
            Spacer(Modifier.height(8.dp))
            ActionPill(label = if (fa) "سرورهای لنترن" else "Lantern servers", color = a2, modifier = Modifier.fillMaxWidth(), onClick = onOpenLanternServers)
        }
        if (selected == MethodId.WINDSCRIBE) {
            Spacer(Modifier.height(8.dp))
            ActionPill(
                label = if (windscribeUser.isNotBlank()) (if (fa) "حساب و سرورهای Windscribe" else "Windscribe account & locations") + " · $windscribeUser"
                else (if (fa) "ورود / ثبت‌نام Windscribe" else "Windscribe sign in / sign up"),
                color = a2,
                modifier = Modifier.fillMaxWidth(),
                onClick = onOpenWindscribe,
            )
        }
        if (selected == MethodId.DNS) {
            Spacer(Modifier.height(8.dp))
            ActionPill(label = if (fa) "کانفیگ‌های DNS" else "DNS configs", color = a2, modifier = Modifier.fillMaxWidth(), onClick = onOpenDns)
        }
        if (selected == MethodId.GOOGLE) {
            Spacer(Modifier.height(8.dp))
            ActionPill(label = if (fa) "راه‌اندازی گوگل (Apps Script)" else "Google setup (Apps Script)", color = a2, modifier = Modifier.fillMaxWidth(), onClick = onOpenGoogle)
        }
        if (selected == MethodId.V2RAY) {
            Spacer(Modifier.height(8.dp))
            ActionPill(
                label = (if (fa) "کانفیگ‌های V2Ray" else "V2Ray configs") + if (v2rayCount > 0) " ($v2rayCount)" else "",
                color = a2,
                modifier = Modifier.fillMaxWidth(),
                onClick = onOpenV2Ray,
            )
        }
    }
}

/** Mozilla server locations from the core (/api/locations), chosen with /api/location. */
@Composable
fun MozillaServersSheet(
    visible: Boolean,
    fa: Boolean,
    selection: String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var items by remember { mutableStateOf<List<MozillaCore.Location>?>(null) }
    var error by remember { mutableStateOf("") }
    var pinging by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        error = ""
        if (!MozillaCore.ensureStarted()) {
            error = if (fa) "هستهٔ موزیلا اجرا نشد" else "The Mozilla core did not start"
            return@LaunchedEffect
        }
        runCatching { MozillaCore.locations() }
            .onSuccess { items = it }
            .onFailure { error = it.message.orEmpty() }
    }
    ShadowSheet(visible, onDismiss, if (fa) "سرورهای موزیلا" else "Mozilla servers") {
        val a1 = ShadowStyle.accent1
        @Composable
        fun Row1(code: String, title: String, sub: String, ping: Long) {
            val isSel = selection.equals(code, ignoreCase = true)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(ShadowStyle.CardFill.copy(alpha = 0.8f))
                    .border(1.dp, if (isSel) a1.copy(alpha = 0.7f) else ShadowStyle.CardBorder, RoundedCornerShape(14.dp))
                    .clickable { onPick(code); onDismiss() }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (code.length == 2) {
                    CountryFlag(code, Modifier.width(30.dp))
                } else {
                    Text("★", color = a1, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(30.dp))
                }
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, color = ShadowStyle.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    if (sub.isNotBlank()) Text(sub, color = ShadowStyle.TextSecondary, fontSize = 11.sp)
                }
                if (ping > 0) Text("$ping ms", color = ShadowStyle.Online, fontSize = 11.sp)
                Spacer(Modifier.width(8.dp))
                CheckMark(isSel)
            }
        }
        Row1("", if (fa) "پیشنهادی (خودکار)" else "Recommended (auto)", if (fa) "بهترین سرور را خود برنامه انتخاب می‌کند" else "The app picks the best server", 0)
        Row1("fastest", if (fa) "سریع‌ترین" else "Fastest", if (fa) "بر اساس پینگ" else "By ping", 0)
        ActionPill(
            label = if (pinging) (if (fa) "در حال تست پینگ…" else "Pinging…") else (if (fa) "تست پینگ همهٔ سرورها" else "Ping all servers"),
            color = ShadowStyle.accent2,
            enabled = !pinging,
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        ) {
            pinging = true
            scope.launch {
                MozillaCore.pingLocations()
                runCatching { MozillaCore.locations() }.onSuccess { items = it }
                pinging = false
            }
        }
        val list = items
        when {
            error.isNotBlank() -> Text(error, color = ShadowStyle.Error, fontSize = 12.sp)
            list == null -> Text(if (fa) "در حال دریافت فهرست…" else "Loading…", color = ShadowStyle.TextSecondary, fontSize = 12.sp)
            else -> list.filter { !it.recommended && it.code.length == 2 }.forEach { l ->
                Row1(l.code, ShadowStyle.countryName(l.code, l.name, fa), l.city, l.pingMs)
            }
        }
    }
}

/** Firefox accounts in the core: activate / remove / add. */
@Composable
fun MozillaAccountsSheet(
    visible: Boolean,
    fa: Boolean,
    onAdd: () -> Unit,
    onChanged: () -> Unit,
    onDismiss: () -> Unit,
) {
    var rows by remember { mutableStateOf<List<MozillaCore.Account>?>(null) }
    var error by remember { mutableStateOf("") }
    var reload by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(visible, reload) {
        if (!visible) return@LaunchedEffect
        if (!MozillaCore.ensureStarted()) {
            error = if (fa) "هستهٔ موزیلا اجرا نشد" else "The Mozilla core did not start"
            return@LaunchedEffect
        }
        runCatching { MozillaCore.accounts() }.onSuccess { rows = it; error = "" }.onFailure { error = it.message.orEmpty() }
    }
    ShadowSheet(visible, onDismiss, if (fa) "حساب‌های فایرفاکس" else "Firefox accounts") {
        val a1 = ShadowStyle.accent1
        val list = rows
        if (error.isNotBlank()) Text(error, color = ShadowStyle.Error, fontSize = 12.sp)
        if (list != null && list.isEmpty()) {
            Text(if (fa) "هنوز حسابی اضافه نشده" else "No account yet", color = ShadowStyle.TextSecondary, fontSize = 12.sp)
        }
        list?.forEach { acc ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(ShadowStyle.CardFill.copy(alpha = 0.8f))
                    .border(1.dp, if (acc.active) a1.copy(alpha = 0.7f) else ShadowStyle.CardBorder, RoundedCornerShape(14.dp))
                    .padding(12.dp),
            ) {
                Text(acc.email, color = ShadowStyle.TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val usage = if (acc.usageKnown) String.format(Locale.US, "%.0f%%", acc.usedPercent) else "—"
                Text(
                    (if (fa) "وضعیت: " else "Status: ") + acc.status + (if (fa) " · مصرف: " else " · Used: ") + usage + if (acc.active) (if (fa) " · فعال" else " · active") else "",
                    color = ShadowStyle.TextSecondary, fontSize = 11.sp,
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!acc.active) ActionPill(if (fa) "فعال کن" else "Use this", ShadowStyle.Online, Modifier.weight(1f)) {
                        scope.launch { runCatching { MozillaCore.activateAccount(acc.id) }; reload++; onChanged() }
                    }
                    ActionPill(if (fa) "حذف" else "Remove", ShadowStyle.Error, Modifier.weight(1f)) {
                        scope.launch { runCatching { MozillaCore.removeAccount(acc.id) }; reload++; onChanged() }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        GradientButton(text = if (fa) "افزودن حساب" else "Add account", onClick = onAdd, glyph = ShadowGlyph.LOGIN)
    }
}

/** The Windows app's version (keep in step with build.gradle.kts and the workflow's APP_VERSION). */
const val APP_VERSION = "1.0.2"

/** Settings: language, accent, Mozilla connection mode, save logs, about. */
@Composable
fun SettingsSheet(
    visible: Boolean,
    fa: Boolean,
    onLanguage: (Boolean) -> Unit,
    onPalette: (String) -> Unit,
    onDismiss: () -> Unit,
    onQuitForUpdate: () -> Unit = {},
) {
    var mode by remember { mutableStateOf(AppSettings.mozillaMode) }
    var savingLogs by remember { mutableStateOf(false) }
    var logsMessage by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    ShadowSheet(visible, onDismiss, if (fa) "تنظیمات" else "Settings") {
        val a1 = ShadowStyle.accent1
        SectionTitle(if (fa) "زبان" else "Language")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip("فارسی", fa, Modifier.weight(1f)) { onLanguage(true) }
            ChoiceChip("English", !fa, Modifier.weight(1f)) { onLanguage(false) }
        }
        Spacer(Modifier.height(14.dp))
        SectionTitle(if (fa) "رنگ‌بندی" else "Accent")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ShadowStyle.Palettes.forEach { p ->
                val names = mapOf("neon" to ("نئون" to "Neon"), "rose" to ("سرخ" to "Crimson"), "emerald" to ("زمردی" to "Emerald"), "mono" to ("کلاسیک" to "Classic"))
                val n = names[p.id] ?: (p.id to p.id)
                ChoiceChip(if (fa) n.first else n.second, ShadowStyle.palette.id == p.id, Modifier.weight(1f), dot = p.mid) { onPalette(p.id) }
            }
        }
        Spacer(Modifier.height(14.dp))
        SectionTitle(if (fa) "حالت اتصال موزیلا" else "Mozilla connection mode")
        ModeRow(
            title = if (fa) "کل سیستم (TUN)" else "Whole system (TUN)",
            sub = if (fa) "همهٔ برنامه‌ها از VPN رد می‌شوند؛ بار اول ویندوز اجازهٔ مدیر می‌خواهد" else "Every app goes through the VPN; Windows asks for admin the first time",
            selected = mode == "tun",
        ) { mode = "tun"; AppSettings.mozillaMode = "tun" }
        ModeRow(
            title = if (fa) "پراکسی سیستم" else "System proxy",
            sub = if (fa) "مرورگرها و برنامه‌هایی که پراکسی ویندوز را می‌پذیرند؛ بدون نیاز به مدیر" else "Browsers and apps that follow the Windows proxy; no admin needed",
            selected = mode == "set",
        ) { mode = "set"; AppSettings.mozillaMode = "set" }
        Text(
            if (fa) "تغییر حالت از اتصال بعدی اعمال می‌شود." else "Takes effect from the next connection.",
            color = ShadowStyle.TextMuted, fontSize = 11.sp,
        )
        Spacer(Modifier.height(14.dp))
        SectionTitle(if (fa) "عیب‌یابی" else "Troubleshooting")
        ActionPill(
            label = if (savingLogs) (if (fa) "در حال ذخیره…" else "Saving…") else "ذخیره‌ی لاگ‌ها / Save logs",
            color = a1,
            modifier = Modifier.fillMaxWidth(),
            enabled = !savingLogs,
        ) {
            savingLogs = true
            logsMessage = ""
            scope.launch {
                val r = runCatching { LogExporter.export(APP_VERSION, fa) }
                logsMessage = r.getOrNull()?.message ?: ((if (fa) "ذخیره نشد: " else "Not saved: ") + (r.exceptionOrNull()?.message ?: ""))
                savingLogs = false
            }
        }
        Text(
            if (logsMessage.isNotBlank()) logsMessage
            else if (fa) "یک فایل zip از لاگ‌های برنامه و لنترن روی دسکتاپ می‌سازد (برای لاگ‌های سرویس لنترن ویندوز اجازهٔ مدیر می‌خواهد)."
            else "Puts a zip of the app and Lantern logs on your Desktop (Windows asks for admin for the Lantern service logs).",
            color = if (logsMessage.isNotBlank()) ShadowStyle.TextSecondary else ShadowStyle.TextMuted,
            fontSize = 11.sp,
            modifier = Modifier.padding(top = 6.dp),
        )
        Spacer(Modifier.height(14.dp))
        SectionTitle(if (fa) "به‌روزرسانی" else "Updates")
        UpdateBlock(fa, onQuitForUpdate)
        Spacer(Modifier.height(14.dp))
        SectionTitle(if (fa) "درباره" else "About")
        Text("Shadow VPN for Windows $APP_VERSION", color = ShadowStyle.TextSecondary, fontSize = 12.sp)
        Text(
            if (fa) "پروتون روی ویندوز به‌زودی اضافه می‌شود." else "Proton for Windows is coming soon.",
            color = ShadowStyle.TextMuted, fontSize = 11.sp,
        )
        Text(SHADOW_VPN_GITHUB_URL, color = a1, fontSize = 11.sp)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, color = ShadowStyle.TextSecondary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 6.dp))
}

@Composable
private fun ChoiceChip(label: String, selected: Boolean, modifier: Modifier = Modifier, dot: Color? = null, onClick: () -> Unit) {
    val a1 = ShadowStyle.accent1
    val a2 = ShadowStyle.accent2
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(ShadowStyle.CardFill.copy(alpha = 0.85f))
            .border(
                if (selected) 1.5.dp else 1.dp,
                if (selected) Brush.linearGradient(listOf(a2, a1)) else Brush.linearGradient(listOf(ShadowStyle.CardBorder, ShadowStyle.CardBorder)),
                RoundedCornerShape(50),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) {
            Box(Modifier.size(9.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(5.dp))
        }
        Text(label, color = if (selected) ShadowStyle.TextPrimary else ShadowStyle.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

@Composable
private fun ModeRow(title: String, sub: String, selected: Boolean, onClick: () -> Unit) {
    val a1 = ShadowStyle.accent1
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(ShadowStyle.CardFill.copy(alpha = 0.8f))
            .border(1.dp, if (selected) a1.copy(alpha = 0.7f) else ShadowStyle.CardBorder, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = ShadowStyle.TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = ShadowStyle.TextSecondary, fontSize = 11.sp)
        }
        Spacer(Modifier.width(8.dp))
        CheckMark(selected)
    }
}
