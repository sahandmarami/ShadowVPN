package io.shadowvpn.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.shadowvpn.desktop.engine.AppSettings
import io.shadowvpn.desktop.engine.LanternService
import io.shadowvpn.desktop.engine.V2RayCore
import io.shadowvpn.desktop.engine.V2RayProfile
import io.shadowvpn.desktop.theme.ShadowStyle
import kotlinx.coroutines.launch
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.util.Locale

// ---------------------------------------------------------------------------------- flags

private val flagCache = HashMap<String, ImageBitmap?>()

/** Bundled flag image (resources/flags/xx.png, from flagcdn.com) for a 2-letter country code. */
fun flagBitmap(code: String): ImageBitmap? {
    val cc = code.trim().lowercase(Locale.ROOT)
    if (cc.length != 2) return null
    return synchronized(flagCache) {
        flagCache.getOrPut(cc) {
            val bytes = Res::class.java.classLoader.getResourceAsStream("flags/$cc.png")?.use { it.readBytes() }
            bytes?.let { Res.decode(it) }
        }
    }
}

/** ISO code for an English country name ("Sweden" -> "SE"), for servers that only give a name. */
fun countryCodeFor(name: String): String {
    val n = name.trim()
    if (n.isEmpty()) return ""
    return Locale.getISOCountries().firstOrNull {
        Locale("", it).getDisplayCountry(Locale.ENGLISH).equals(n, ignoreCase = true)
    }.orEmpty()
}

/** The country's flag, or its code as text when no image is bundled. */
@Composable
fun CountryFlag(code: String, modifier: Modifier = Modifier) {
    val bmp = remember(code) { flagBitmap(code) }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (bmp != null) {
            Image(
                bitmap = bmp,
                contentDescription = code,
                modifier = Modifier
                    .size(width = 26.dp, height = 18.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .border(0.5.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(3.dp)),
            )
        } else {
            Text(code.uppercase(Locale.ROOT), color = ShadowStyle.accent1, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun PingText(ms: Int?, fa: Boolean) {
    when {
        ms == null -> Unit
        ms > 0 -> Text("$ms ms", color = if (ms < 600) ShadowStyle.Online else ShadowStyle.Busy, fontSize = 11.sp)
        else -> Text(if (fa) "قطع" else "fail", color = ShadowStyle.Error, fontSize = 11.sp)
    }
}

@Composable
internal fun SelectDot(selected: Boolean) {
    val a1 = ShadowStyle.accent1
    val a2 = ShadowStyle.accent2
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(CircleShape)
            .then(
                if (selected) Modifier.background(Brush.linearGradient(listOf(a2, a1)))
                else Modifier.border(1.5.dp, ShadowStyle.TextMuted, CircleShape),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Text("✓", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

// ---------------------------------------------------------------------------------- V2Ray

/** V2Ray configs: paste / clipboard / subscription, real delay test, select, delete. */
@Composable
fun V2RaySheet(
    visible: Boolean,
    fa: Boolean,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf(V2RayCore.profiles()) }
    var selected by remember { mutableStateOf(V2RayCore.selectedProfile()?.id.orEmpty()) }
    val pings = remember { mutableStateMapOf<String, Int>() }
    var testing by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var messageError by remember { mutableStateOf(false) }

    fun reload() {
        list = V2RayCore.profiles()
        selected = V2RayCore.selectedProfile()?.id.orEmpty()
        pings.clear()
        pings.putAll(V2RayCore.delays)
    }
    LaunchedEffect(visible) { if (visible) reload() }

    fun add(text: String) {
        if (text.isBlank() || busy) return
        busy = true
        messageError = false
        message = if (fa) "در حال افزودن…" else "Adding…"
        scope.launch {
            val r = V2RayCore.addFromText(text)
            busy = false
            if (r.added > 0) {
                input = ""
                message = if (fa) "${r.added} کانفیگ اضافه شد" + (if (r.failed > 0) " (${r.failed} مورد پشتیبانی نمی‌شود)" else "")
                else "${r.added} config(s) added" + (if (r.failed > 0) " (${r.failed} unsupported)" else "")
                reload()
            } else {
                messageError = true
                message = when {
                    r.error.startsWith("subscription") -> (if (fa) "لینک اشتراک باز نشد: " else "Could not open the subscription: ") + r.error.substringAfter(": ")
                    r.failed > 0 -> if (fa) "این نوع کانفیگ پشتیبانی نمی‌شود" else "This config type is not supported"
                    else -> if (fa) "لینک معتبری پیدا نشد" else "No valid link found"
                }
            }
        }
    }

    ShadowSheet(visible, onDismiss, if (fa) "کانفیگ‌های V2Ray" else "V2Ray configs") {
        val a1 = ShadowStyle.accent1
        val a2 = ShadowStyle.accent2
        Text(
            if (fa) "لینک vless، vmess، trojan، ss، hy2 یا tuic، چند لینک با هم، یا لینک اشتراک (https://…) را بچسبانید."
            else "Paste a vless, vmess, trojan, ss, hy2 or tuic link, several links, or a subscription URL (https://…).",
            color = ShadowStyle.TextSecondary, fontSize = 11.5.sp,
        )
        Spacer(Modifier.height(8.dp))
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp, max = 120.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(ShadowStyle.CardFill.copy(alpha = 0.85f))
                    .border(1.dp, ShadowStyle.CardBorder, RoundedCornerShape(12.dp))
                    .padding(10.dp),
            ) {
                if (input.isEmpty()) Text("vless://…  vmess://…  https://sub…", color = ShadowStyle.TextMuted, fontSize = 12.sp)
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    textStyle = TextStyle(color = ShadowStyle.TextPrimary, fontSize = 12.sp),
                    cursorBrush = SolidColor(a1),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionPill(if (fa) "از کلیپ‌بورد" else "From clipboard", a2, Modifier.weight(1f), enabled = !busy) {
                val clip = runCatching {
                    Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as? String
                }.getOrNull().orEmpty()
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
            if (list.isNotEmpty()) {
                ActionPill(
                    label = if (testing) (if (fa) "در حال تست…" else "Testing…") else (if (fa) "به‌روزرسانی و تست همه" else "Update & test all"),
                    color = a1,
                    enabled = !testing,
                ) {
                    testing = true
                    scope.launch {
                        V2RayCore.refreshSubscriptions()
                        list = V2RayCore.profiles()
                        pings.clear()
                        V2RayCore.measure(list) { id, ms -> pings[id] = ms }
                        testing = false
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        if (list.isEmpty()) {
            Text(if (fa) "هنوز کانفیگی اضافه نشده." else "No configs yet.", color = ShadowStyle.TextMuted, fontSize = 12.sp)
        }
        // Fastest first once measured; untested keep their order.
        val ordered = list.sortedWith(compareBy<V2RayProfile>({
            val p = pings[it.id]
            when {
                p == null -> 1
                p > 0 -> 0
                else -> 2
            }
        }, { pings[it.id]?.takeIf { p -> p > 0 } ?: Int.MAX_VALUE }))
        ordered.forEach { p ->
            V2RayRow(p, p.id == selected, pings[p.id], fa,
                onClick = {
                    selected = p.id
                    onPick(p.id)
                },
                onDelete = {
                    V2RayCore.delete(p.id)
                    reload()
                },
            )
        }
        Text(
            if (fa) "روی ویندوز، V2Ray به‌صورت «پراکسی سیستم» وصل می‌شود (مرورگرها و برنامه‌هایی که پراکسی ویندوز را می‌پذیرند)."
            else "On Windows, V2Ray connects as the system proxy (browsers and apps that follow the Windows proxy).",
            color = ShadowStyle.TextMuted, fontSize = 10.5.sp, modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun V2RayRow(p: V2RayProfile, selected: Boolean, ping: Int?, fa: Boolean, onClick: () -> Unit, onDelete: () -> Unit) {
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
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            p.protocolLabel,
            color = a1, fontSize = 9.5.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(a1.copy(alpha = 0.14f))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(p.name, color = ShadowStyle.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${p.host}:${p.port}", color = ShadowStyle.TextMuted, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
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
            Text(
                "✕",
                color = ShadowStyle.TextMuted, fontSize = 12.sp,
                modifier = Modifier.clip(CircleShape).clickable { confirm = true }.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.width(6.dp))
        SelectDot(selected)
    }
}

// ---------------------------------------------------------------------------------- Lantern

/** Lantern's servers (`lantern servers list`), each with its flag and last latency. */
@Composable
fun LanternServersSheet(
    visible: Boolean,
    fa: Boolean,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var items by remember { mutableStateOf<List<LanternService.Server>?>(null) }
    var selected by remember { mutableStateOf(AppSettings.get("lantern_server", "auto")) }
    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        selected = AppSettings.get("lantern_server", "auto")
        items = if (LanternService.available()) LanternService.servers() else emptyList()
    }
    ShadowSheet(visible, onDismiss, if (fa) "سرورهای لنترن" else "Lantern servers") {
        val a1 = ShadowStyle.accent1
        @Composable
        fun Item(tag: String, cc: String, title: String, sub: String, ping: Long) {
            val isSel = selected == tag
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(ShadowStyle.CardFill.copy(alpha = 0.8f))
                    .border(1.dp, if (isSel) a1.copy(alpha = 0.7f) else ShadowStyle.CardBorder, RoundedCornerShape(13.dp))
                    .clickable { selected = tag; onPick(tag); onDismiss() }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (cc.length == 2) CountryFlag(cc, Modifier.width(30.dp))
                else Text("★", color = a1, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(30.dp))
                Spacer(Modifier.width(6.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, color = ShadowStyle.TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (sub.isNotBlank()) Text(sub, color = ShadowStyle.TextMuted, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (ping > 0) Text("$ping ms", color = ShadowStyle.Online, fontSize = 11.sp)
                Spacer(Modifier.width(8.dp))
                SelectDot(isSel)
            }
        }
        Item("auto", "", if (fa) "خودکار (پیشنهادی)" else "Auto (recommended)", if (fa) "لنترن بهترین سرور را انتخاب می‌کند" else "Lantern picks the best server", 0)
        val list = items
        when {
            list == null -> Text(if (fa) "در حال دریافت فهرست…" else "Loading…", color = ShadowStyle.TextSecondary, fontSize = 12.sp)
            list.isEmpty() -> Text(
                if (fa) "فهرست سرورها هنوز آماده نیست؛ یک بار با حالت خودکار وصل شوید." else "The server list is not ready yet; connect once with Auto.",
                color = ShadowStyle.TextMuted, fontSize = 12.sp,
            )
            else -> list.forEach { s ->
                val cc = s.countryCode.ifBlank { countryCodeFor(s.country) }
                val place = listOf(s.city, if (cc.length == 2) ShadowStyle.countryName(cc, s.country, fa) else s.country)
                    .filter { it.isNotBlank() }.joinToString("، ".takeIf { fa } ?: ", ")
                Item(s.tag, cc, place.ifBlank { s.tag }, listOf(s.type, s.tag).filter { it.isNotBlank() }.joinToString(" · "), s.latencyMs)
            }
        }
        Text(
            if (fa) "اگر وصل باشید، با انتخاب سرور اتصال به همان سرور منتقل می‌شود." else "When connected, picking a server switches the connection to it.",
            color = ShadowStyle.TextMuted, fontSize = 10.5.sp, modifier = Modifier.padding(top = 8.dp),
        )
    }
}
