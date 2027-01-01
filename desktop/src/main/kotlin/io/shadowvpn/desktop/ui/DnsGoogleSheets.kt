package io.shadowvpn.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.shadowvpn.desktop.engine.DnsTunnelCore
import io.shadowvpn.desktop.engine.DnsTunnelProfile
import io.shadowvpn.desktop.engine.GoogleCore
import io.shadowvpn.desktop.engine.GoogleRelay
import io.shadowvpn.desktop.engine.RelayLink
import io.shadowvpn.desktop.openUrl
import io.shadowvpn.desktop.theme.ShadowStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection

private fun clipboard(): String = runCatching {
    Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as? String
}.getOrNull().orEmpty()

@Composable
private fun LtrInput(text: String, hint: String, minH: Int, maxH: Int, onChange: (String) -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = minH.dp, max = maxH.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(ShadowStyle.CardFill.copy(alpha = 0.85f))
                .border(1.dp, ShadowStyle.CardBorder, RoundedCornerShape(12.dp))
                .padding(10.dp),
        ) {
            if (text.isEmpty()) Text(hint, color = ShadowStyle.TextMuted, fontSize = 12.sp)
            BasicTextField(
                value = text,
                onValueChange = onChange,
                textStyle = TextStyle(color = ShadowStyle.TextPrimary, fontSize = 12.sp),
                cursorBrush = SolidColor(ShadowStyle.accent1),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// ====================================================================== DNS

/** DNS-tunnel configs: paste / clipboard / list URL, resolver ping, select, delete. */
@Composable
fun DnsSheet(
    visible: Boolean,
    fa: Boolean,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf(DnsTunnelCore.profiles()) }
    var selected by remember { mutableStateOf(DnsTunnelCore.selectedProfile()?.id.orEmpty()) }
    val pings = remember { mutableStateMapOf<String, Int>() }
    var testing by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var messageError by remember { mutableStateOf(false) }

    fun reload() {
        list = DnsTunnelCore.profiles()
        selected = DnsTunnelCore.selectedProfile()?.id.orEmpty()
        pings.clear()
        pings.putAll(DnsTunnelCore.delays)
    }
    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        reload()
        // Free public config lists: fetched on their own when there are none yet or they are old.
        if (!testing && DnsTunnelCore.listsStale()) {
            testing = true
            runCatching { DnsTunnelCore.refreshLists() }
            reload()
            testing = false
        }
    }

    fun add(text: String) {
        if (text.isBlank() || busy) return
        busy = true
        messageError = false
        message = if (fa) "در حال افزودن…" else "Adding…"
        scope.launch {
            val r = DnsTunnelCore.addFromText(text)
            busy = false
            if (r.added > 0) {
                input = ""
                message = if (fa) "${r.added} کانفیگ اضافه شد" else "${r.added} config(s) added"
                reload()
            } else {
                messageError = true
                message = when {
                    r.error.startsWith("list") -> (if (fa) "لینک فهرست باز نشد: " else "Could not open the list: ") + r.error.substringAfter(": ")
                    r.encrypted > 0 -> if (fa) "کانفیگ قفل‌شده (slipnet-enc) فقط در برنامهٔ سازنده‌اش باز می‌شود" else "Locked configs (slipnet-enc) open only in their own app"
                    r.unsupported > 0 -> if (fa) "این نوع تونل پشتیبانی نمی‌شود (فقط DNSTT و Slipstream)" else "Unsupported tunnel type (DNSTT and Slipstream only)"
                    else -> if (fa) "کانفیگ DNS معتبری پیدا نشد" else "No valid DNS config found"
                }
            }
        }
    }

    ShadowSheet(visible, onDismiss, if (fa) "کانفیگ‌های DNS" else "DNS configs") {
        val a1 = ShadowStyle.accent1
        val a2 = ShadowStyle.accent2
        Text(
            if (fa) "تونل DNS برای قطعی اینترنت بین‌الملل (کند ولی کار می‌کند). لینک slipnet:// یا dnst://، یا متن کانفیگ DNSTT (دامنه + کلید عمومی) یا Slipstream را از کانال‌ها بچسبانید؛ لینک فهرست (https://…) هم قبول است. ریزالور خودکار پیدا می‌شود."
            else "DNS tunnel for international-internet cuts (slow but works). Paste a slipnet:// or dnst:// link, or a DNSTT (domain + public key) or Slipstream config; a list URL (https://…) works too. Resolvers are found automatically.",
            color = ShadowStyle.TextSecondary, fontSize = 11.5.sp,
        )
        Spacer(Modifier.height(8.dp))
        LtrInput(input, "slipnet://…  dnst://…  Domain + PubKey", 64, 120) { input = it }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionPill(if (fa) "از کلیپ‌بورد" else "From clipboard", a2, Modifier.weight(1f), enabled = !busy) {
                val clip = clipboard()
                if (clip.isBlank()) {
                    messageError = true
                    message = if (fa) "کلیپ‌بورد خالی است" else "Clipboard is empty"
                } else {
                    input = clip
                    add(clip)
                }
            }
            ActionPill(if (fa) "افزودن" else "Add", ShadowStyle.Online, Modifier.weight(1f), enabled = !busy && input.isNotBlank()) { add(input) }
        }
        if (message.isNotBlank()) {
            Text(message, color = if (messageError) ShadowStyle.Error else ShadowStyle.Online, fontSize = 11.5.sp, modifier = Modifier.padding(top = 6.dp))
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (fa) "کانفیگ‌ها" else "Configs") + " (${list.size})",
                color = ShadowStyle.TextSecondary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            ActionPill(
                label = if (testing) (if (fa) "در حال تست…" else "Testing…") else (if (fa) "به‌روزرسانی و تست" else "Update & test"),
                color = a1,
                enabled = !testing,
            ) {
                testing = true
                scope.launch {
                    DnsTunnelCore.refreshLists()
                    list = DnsTunnelCore.profiles()
                    pings.clear()
                    DnsTunnelCore.measure(list) { id, ms -> pings[id] = ms }
                    testing = false
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        if (list.isEmpty()) {
            Text(
                if (testing) (if (fa) "در حال گرفتن فهرست کانفیگ‌های رایگان…" else "Fetching the free config lists…")
                else if (fa) "هنوز کانفیگ DNS ندارید. اینترنت که باز بود «به‌روزرسانی و تست» را بزنید، یا کانفیگ بچسبانید." else "No DNS configs yet. Press Update & test while the internet is open, or paste configs.",
                color = ShadowStyle.TextMuted, fontSize = 12.sp)
        }
        val ordered = list.sortedWith(compareBy<DnsTunnelProfile>({
            val p = pings[it.id]
            when { p == null -> 1; p > 0 -> 0; else -> 2 }
        }, { pings[it.id]?.takeIf { p -> p > 0 } ?: Int.MAX_VALUE }))
        ordered.forEach { p ->
            DnsRow(p, p.id == selected, pings[p.id], fa,
                onClick = { selected = p.id; onPick(p.id) },
                onDelete = { DnsTunnelCore.delete(p.id); reload() },
            )
        }
        Text(
            if (fa) "روی ویندوز، تونل DNS به‌صورت «پراکسی سیستم» وصل می‌شود. عدد کنار هر کانفیگ، پینگ بهترین ریزالور است."
            else "On Windows the DNS tunnel connects as the system proxy. The number is the best resolver's ping.",
            color = ShadowStyle.TextMuted, fontSize = 10.5.sp, modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun DnsRow(p: DnsTunnelProfile, selected: Boolean, ping: Int?, fa: Boolean, onClick: () -> Unit, onDelete: () -> Unit) {
    val a1 = ShadowStyle.accent1
    var confirm by remember(p.id) { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(ShadowStyle.CardFill.copy(alpha = 0.8f))
            .border(1.dp, if (selected) a1.copy(alpha = 0.7f) else ShadowStyle.CardBorder, RoundedCornerShape(13.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("📡", fontSize = 14.sp)
        Spacer(Modifier.width(8.dp))
        Text(p.name, color = ShadowStyle.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        PingText(ping, fa)
        Spacer(Modifier.width(8.dp))
        if (confirm) {
            Text(
                if (fa) "حذف؟" else "Delete?",
                color = ShadowStyle.Error, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(ShadowStyle.Error.copy(alpha = 0.16f))
                    .clickable { confirm = false; onDelete() }.padding(horizontal = 8.dp, vertical = 3.dp),
            )
        } else {
            Text("✕", color = ShadowStyle.TextMuted, fontSize = 12.sp,
                modifier = Modifier.clip(CircleShape).clickable { confirm = true }.padding(horizontal = 6.dp, vertical = 2.dp))
        }
        Spacer(Modifier.width(6.dp))
        SelectDot(selected)
    }
}

// ====================================================================== Google

/** One-time Google setup: Apps Script code, deployment URL, certificate. */
@Composable
fun GoogleSheet(
    visible: Boolean,
    fa: Boolean,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var frontIp by remember { mutableStateOf("") }
    var caOk by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var messageError by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<List<RelayLink>>(emptyList()) }
    val results = remember { mutableStateMapOf<String, String>() }
    var tick by remember { mutableStateOf(0) }

    LaunchedEffect(visible) {
        while (visible) { kotlinx.coroutines.delay(3000); tick++ }
    }
    LaunchedEffect(visible) {
        if (visible) {
            url = GoogleCore.relay.links.joinToString("\n") { it.url() }
            saved = GoogleCore.relay.links
            frontIp = GoogleCore.relay.frontIp
            caOk = withContext(Dispatchers.IO) { runCatching { GoogleCore.caInstalled() }.getOrDefault(false) }
        }
    }

    ShadowSheet(visible, onDismiss, if (fa) "راه‌اندازی روش گوگل" else "Google method setup") {
        val a1 = ShadowStyle.accent1
        val a2 = ShadowStyle.accent2
        val steps = if (fa) listOf(
            "با حساب گوگل رایگان خودتان. برای سهمیهٔ بیشتر همین کار را با چند حساب گوگل بکنید و همهٔ لینک‌ها را زیر هم بچسبانید؛ وقتی سهمیهٔ یکی تمام شود، برنامه سراغ بعدی می‌رود.",
            "۱. «کپی کد» را بزنید، بعد «باز کردن Apps Script» (script.google.com) و با حساب گوگل خودتان وارد شوید.",
            "۲. همهٔ کد پیش‌فرض را پاک کنید، کد را بچسبانید و ذخیره کنید (Ctrl+S).",
            "۳. Deploy ← New deployment ← چرخ‌دنده ← Web app. Execute as: Me و Who has access: Anyone ← Deploy.",
            "۴. Authorize access ← حساب خودتان ← Advanced ← Go to … (unsafe) ← Allow.",
            "۵. لینک Web app (…/exec) را پایین بچسبانید (هر خط یکی؛ لینکی که ‎#k=…‎ دارد کلید خودش را دارد) و «ذخیره و تست» را بزنید.",
            "۶. «نصب گواهی» را بزنید و در پنجرهٔ ویندوز «Yes» را بزنید (فقط برای حساب ویندوز شما).",
            "بعد «اتصال» را بزنید. فقط صفحه‌های وب در مرورگرهایی که پراکسی ویندوز را می‌پذیرند (Chrome، Edge) از گوگل رد می‌شوند؛ Firefox گواهی ویندوز را نمی‌خواند.",
        ) else listOf(
            "With your own free Google account. For more quota, do the same with several Google accounts and paste all links, one per line; when one runs out, the app moves to the next.",
            "1. Copy code, then Open Apps Script (script.google.com) and sign in with your Google account.",
            "2. Delete the default code, paste the code and save (Ctrl+S).",
            "3. Deploy → New deployment → gear → Web app. Execute as: Me, Who has access: Anyone → Deploy.",
            "4. Authorize access → your account → Advanced → Go to … (unsafe) → Allow.",
            "5. Paste the Web app URL(s) (…/exec, one per line; a link ending in #k=… carries its own key) and press Save & test.",
            "6. Press Install certificate and answer Yes in the Windows dialog (your Windows account only).",
            "Then Connect. Only web pages in browsers that follow the Windows proxy (Chrome, Edge) go through Google; Firefox does not read the Windows certificate store.",
        )
        steps.forEach { Text(it, color = ShadowStyle.TextSecondary, fontSize = 11.5.sp, modifier = Modifier.padding(bottom = 3.dp)) }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionPill(if (fa) "کپی کد" else "Copy code", a2, Modifier.weight(1f), enabled = !busy) {
                runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(GoogleCore.script()), null) }
                messageError = false
                message = if (fa) "کد کپی شد" else "Code copied"
            }
            ActionPill(if (fa) "باز کردن Apps Script" else "Open Apps Script", a1, Modifier.weight(1f), enabled = !busy) {
                openUrl("https://script.google.com/create")
            }
        }
        Spacer(Modifier.height(8.dp))
        LtrInput(url, if (fa) "لینک‌های …/macros/s/…/exec (هر خط یکی)" else "…/macros/s/…/exec links (one per line)", 44, 120) { url = it }
        Spacer(Modifier.height(6.dp))
        LtrInput(frontIp, if (fa) "IP گوگل (اختیاری، خالی = خودکار)" else "Google IP (optional, empty = auto)", 36, 50) { frontIp = it }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionPill(if (fa) "از کلیپ‌بورد" else "Paste", ShadowStyle.TextMuted, Modifier.weight(1f), enabled = !busy) {
                clipboard().trim().takeIf { it.isNotBlank() }?.let { c -> url = if (url.isBlank()) c else url.trimEnd() + "\n" + c }
            }
            ActionPill(if (fa) "ذخیره و تست" else "Save & test", ShadowStyle.Online, Modifier.weight(1f), enabled = !busy && url.isNotBlank()) {
                val list = GoogleRelay.parseLinks(url)
                if (list.isEmpty()) {
                    messageError = true
                    message = if (fa) "لینک Web app درست نیست (…/macros/s/…/exec)" else "Not a web app URL (…/macros/s/…/exec)"
                } else {
                    GoogleCore.setLinks(list)
                    GoogleCore.setFrontIp(frontIp)
                    saved = list
                    url = list.joinToString("\n") { it.url() }
                    results.clear()
                    busy = true
                    messageError = false
                    message = if (fa) "در حال تست ${list.size} لینک از طریق گوگل…" else "Testing ${list.size} link(s) through Google…"
                    scope.launch {
                        var ok = 0
                        for (link in list) {
                            val err = GoogleCore.testLink(link)
                            if (err == null) ok++
                            results[link.id] = err ?: "✓"
                        }
                        busy = false
                        messageError = ok == 0
                        message = if (fa) "$ok از ${list.size} لینک کار می‌کند" else "$ok of ${list.size} link(s) work"
                    }
                }
            }
        }
        if (saved.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                if (fa) "سهمیهٔ باقی‌ماندهٔ امروز (تخمینی؛ گوگل عدد واقعی را نمی‌دهد)" else "Quota left today (estimate; Google does not report the real number)",
                color = ShadowStyle.TextMuted, fontSize = 10.5.sp,
            )
            val active = if (tick >= 0) GoogleCore.relay.activeLinkId else ""
            saved.forEachIndexed { i, link ->
                val q = GoogleCore.relay.quotaOf(link.id)
                val barColor = when {
                    q.exhausted -> ShadowStyle.Error
                    q.fraction < 0.2f -> androidx.compose.ui.graphics.Color(0xFFFFB020)
                    else -> ShadowStyle.Online
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 5.dp)) {
                    Text(
                        "${i + 1}. ${link.label()}" + (if (link.key.isNotBlank()) " (key)" else "") +
                            (if (link.id == active && saved.size > 1) (if (fa) " · فعال" else " · in use") else ""),
                        color = ShadowStyle.TextPrimary, fontSize = 11.5.sp, modifier = Modifier.weight(1f),
                    )
                    results[link.id]?.let { r ->
                        Text(r.take(48), color = if (r == "✓") ShadowStyle.Online else ShadowStyle.Error, fontSize = 10.5.sp)
                    }
                }
                Box(Modifier.fillMaxWidth().padding(top = 3.dp).height(5.dp).clip(RoundedCornerShape(50)).background(ShadowStyle.TextMuted.copy(alpha = 0.18f))) {
                    Box(Modifier.fillMaxWidth(q.fraction.coerceIn(0f, 1f)).height(5.dp).clip(RoundedCornerShape(50)).background(barColor))
                }
                Text(
                    if (q.exhausted) (if (fa) "تمام شده — بعد از ۲۴ ساعت دوباره" else "Used up — back within 24 h") else "≈ %,d / %,d".format(q.remaining, q.limit),
                    color = ShadowStyle.TextSecondary, fontSize = 10.5.sp,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        ActionPill(
            label = when (caOk) {
                true -> if (fa) "گواهی نصب است ✓" else "Certificate installed ✓"
                else -> if (fa) "نصب گواهی (یک بار)" else "Install certificate (once)"
            },
            color = if (caOk == true) ShadowStyle.Online else a2,
            modifier = Modifier.fillMaxWidth(),
            enabled = !busy && caOk != true,
        ) {
            busy = true
            scope.launch {
                val err = withContext(Dispatchers.IO) { GoogleCore.installCa() }
                caOk = withContext(Dispatchers.IO) { runCatching { GoogleCore.caInstalled() }.getOrDefault(false) }
                busy = false
                messageError = err != null && caOk != true
                message = if (caOk == true) (if (fa) "گواهی نصب شد ✓" else "Certificate installed ✓") else (if (fa) "گواهی نصب نشد: " else "Certificate not installed: ") + err.orEmpty()
            }
        }
        if (message.isNotBlank()) {
            Text(message, color = if (messageError) ShadowStyle.Error else ShadowStyle.Online, fontSize = 11.5.sp, modifier = Modifier.padding(top = 6.dp))
        }
    }
}
