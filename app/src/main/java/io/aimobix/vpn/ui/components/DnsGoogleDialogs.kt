package io.aimobix.vpn.ui.components

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Build
import android.view.ViewGroup
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import io.aimobix.vpn.R
import io.aimobix.vpn.engine.MethodRegistry
import io.aimobix.vpn.engine.dnstunnel.DnsTunnelEngine
import io.aimobix.vpn.engine.google.GoogleRelay
import io.aimobix.vpn.engine.google.GoogleRelayHolder
import io.aimobix.vpn.model.AppLanguage
import io.aimobix.vpn.ui.theme.ShadowStyle
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@Composable
private fun MethodIcon(res: Int, size: Int = 34) {
    Image(
        painter = painterResource(res),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(size.dp).clip(RoundedCornerShape(percent = 22)),
    )
}

@Composable
private fun DialogCard(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(Color(0xFF141826))
            .border(1.dp, ShadowStyle.accent1.copy(alpha = 0.35f), RoundedCornerShape(22.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) { content() }
}

@Composable
private fun InputBox(text: String, hint: String, minH: Int, maxH: Int, onChange: (String) -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = minH.dp, max = maxH.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .border(0.8.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(14.dp))
            .padding(10.dp),
    ) {
        if (text.isEmpty()) Text(hint, color = Color.Gray, fontSize = 12.sp)
        BasicTextField(
            value = text,
            onValueChange = onChange,
            textStyle = TextStyle(color = Color.White, fontSize = 12.sp, textDirection = TextDirection.Ltr),
            cursorBrush = SolidColor(ShadowStyle.accent1),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun clipboardText(context: Context): String =
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
        ?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()

// ====================================================================== DNS

/** Add DNS-tunnel configs: paste, clipboard, or a list URL. */
@Composable
fun DnsAddDialog(
    visible: Boolean,
    language: AppLanguage,
    onAdded: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isFa = language == AppLanguage.FA
    val engine = remember { MethodRegistry.engineFor(DnsTunnelEngine.ID) as? DnsTunnelEngine }
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }

    fun submit(input: String) {
        if (input.isBlank() || busy || engine == null) return
        busy = true
        isError = false
        message = if (isFa) "در حال افزودن…" else "Adding…"
        scope.launch {
            val r = engine.addFromText(context.applicationContext, input)
            busy = false
            if (r.added > 0) {
                isError = false
                message = if (isFa) "${r.added} کانفیگ اضافه شد" else "${r.added} config(s) added"
                onAdded()
            } else {
                isError = true
                message = when {
                    r.error.startsWith("list") -> if (isFa) "لینک فهرست باز نشد (${r.error.substringAfter(": ")})" else "Could not open the list (${r.error.substringAfter(": ")})"
                    r.encrypted > 0 -> if (isFa) "کانفیگ قفل‌شده (slipnet-enc) فقط در برنامهٔ سازنده‌اش باز می‌شود" else "Locked configs (slipnet-enc) open only in their own app"
                    r.unsupported > 0 -> if (isFa) "این نوع تونل پشتیبانی نمی‌شود (فقط DNSTT و Slipstream)" else "Unsupported tunnel type (DNSTT and Slipstream only)"
                    else -> if (isFa) "کانفیگ DNS معتبری پیدا نشد" else "No valid DNS config found"
                }
            }
        }
    }

    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        DialogCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MethodIcon(R.drawable.ic_method_dns)
                Text(if (isFa) "افزودن کانفیگ DNS" else "Add DNS config", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            Text(
                if (isFa) "برای قطعی اینترنت بین‌الملل. لینک slipnet:// یا dnst://، یا متن کانفیگ DNSTT (دامنه + کلید عمومی) یا Slipstream (دامنه) را از کانال‌ها بچسبانید. لینک فهرست (https://…) هم قبول است. ریزالور خودکار پیدا می‌شود."
                else "For international-internet cuts. Paste a slipnet:// or dnst:// link, or a DNSTT (domain + public key) or Slipstream (domain) config. A list URL (https://…) works too. Resolvers are found automatically.",
                color = Color.LightGray, fontSize = 12.sp,
            )
            InputBox(text, "slipnet://…  /  dnst://…  /  Domain + PubKey", 96, 180) { text = it }
            if (message.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (busy) CircularProgressIndicator(color = ShadowStyle.accent1, strokeWidth = 1.6.dp, modifier = Modifier.size(14.dp))
                    Text(message, color = if (isError) Color(0xFFFF8A8A) else Color(0xFF83D4B2), fontSize = 12.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                DialogPill(if (isFa) "از کلیپ‌بورد" else "From clipboard", ShadowStyle.accent2, !busy, Modifier.weight(1f)) {
                    val clip = clipboardText(context)
                    if (clip.isBlank()) {
                        message = if (isFa) "کلیپ‌بورد خالی است" else "Clipboard is empty"
                        isError = true
                    } else {
                        text = clip
                        submit(clip)
                    }
                }
                DialogPill(if (isFa) "افزودن" else "Add", Color(0xFF34D399), !busy && text.isNotBlank(), Modifier.weight(1f)) { submit(text) }
            }
            Text(
                if (isFa) "بستن" else "Close",
                color = Color.LightGray, fontSize = 13.sp,
                modifier = Modifier.align(Alignment.End).clickable(enabled = !busy, onClick = onDismiss).padding(6.dp),
            )
        }
    }
}

// ====================================================================== Google setup

/** Semi-automatic setup of the person's own Apps Script relays (one per Google account). */
@Composable
fun GoogleSetupDialog(
    visible: Boolean,
    language: AppLanguage,
    onReady: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isFa = language == AppLanguage.FA
    val app = context.applicationContext
    var urls by remember { mutableStateOf(GoogleRelayHolder.links(app).joinToString("\n") { it.url() }) }
    var frontIp by remember { mutableStateOf(GoogleRelayHolder.frontIp(app)) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var isError by remember { mutableStateOf(false) }
    var editorOpen by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(GoogleRelayHolder.links(app)) }
    var tick by remember { mutableIntStateOf(0) }
    val results = remember { mutableStateMapOf<String, String>() }

    fun copyCode() {
        val code = GoogleRelay.appsScript(GoogleRelayHolder.authKey(app))
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.setPrimaryClip(ClipData.newPlainText("Shadow VPN Apps Script", code))
        Toast.makeText(context, if (isFa) "کد کپی شد" else "Code copied", Toast.LENGTH_SHORT).show()
    }

    fun saveAndTest() {
        val list = GoogleRelay.parseLinks(urls)
        if (list.isEmpty()) {
            isError = true
            message = if (isFa) "لینک Web app درست نیست (باید …/macros/s/…/exec باشد)" else "Not a web app URL (…/macros/s/…/exec)"
            return
        }
        GoogleRelayHolder.setLinks(app, list)
        GoogleRelayHolder.setFrontIp(app, frontIp)
        saved = list
        urls = list.joinToString("\n") { it.url() }
        results.clear()
        busy = true
        isError = false
        message = if (isFa) "در حال تست ${list.size} لینک از طریق گوگل…" else "Testing ${list.size} link(s) through Google…"
        scope.launch {
            val relay = GoogleRelayHolder.get(app)
            var ok = 0
            for (link in list) {
                val r = withContext(Dispatchers.IO) { runCatching { relay.testLink(link) } }
                results[link.id] = r.fold(
                    { code -> if (code in 200..399) { ok++; "✓" } else "HTTP $code" },
                    { e -> e.message ?: "error" },
                )
                tick++
            }
            busy = false
            isError = ok == 0
            message = if (isFa) "$ok از ${list.size} لینک کار می‌کند" + (if (ok > 0) " ✓" else "")
            else "$ok of ${list.size} link(s) work" + (if (ok > 0) " ✓" else "")
            if (ok > 0) onReady()
        }
    }

    if (editorOpen) {
        AppsScriptEditorDialog(isFa = isFa, onCopyCode = { copyCode() }, onDismiss = { editorOpen = false })
        return
    }

    Dialog(onDismissRequest = { if (!busy) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxWidth().padding(14.dp).imePadding()) {
            DialogCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MethodIcon(R.drawable.ic_method_google)
                    Text(if (isFa) "راه‌اندازی روش گوگل" else "Set up the Google method", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
                Column(
                    Modifier.heightIn(max = 250.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val steps = if (isFa) listOf(
                        "با حساب گوگل رایگان خودتان. برای سهمیهٔ بیشتر، همین کار را با چند حساب گوگل انجام دهید و همهٔ لینک‌ها را زیر هم بچسبانید؛ وقتی سهمیهٔ یکی تمام شود، برنامه خودش سراغ بعدی می‌رود.",
                        "۱. «کپی کد» را بزنید.",
                        "۲. «باز کردن Apps Script» را بزنید (داخل برنامه، نمای کامپیوتری) و با حساب گوگل وارد شوید.",
                        "۳. همهٔ کد پیش‌فرض را پاک کنید، کد کپی‌شده را بچسبانید و ذخیره کنید (آیکون دیسک).",
                        "۴. Deploy ← New deployment ← چرخ‌دنده ← Web app را انتخاب کنید. Execute as: Me و Who has access: Anyone بگذارید و Deploy را بزنید.",
                        "۵. اجازه‌ها را تأیید کنید: Authorize access ← حساب خودتان ← Advanced ← Go to … (unsafe) ← Allow.",
                        "۶. لینک Web app (که با /exec تمام می‌شود) را کپی کنید، پایین بچسبانید و «ذخیره و تست» را بزنید. لینکی که ‎#k=…‎ دارد کلید خودش را همراه دارد.",
                        "بعد از آن، «اتصال» مرورگر داخلی Shadow VPN را باز می‌کند. این روش فقط داخل همین مرورگر کار می‌کند (نه برای برنامه‌های دیگر).",
                    ) else listOf(
                        "With your own free Google account. For more quota, do the same with several Google accounts and paste all links, one per line; when one runs out, the app moves to the next.",
                        "1. Tap Copy code.",
                        "2. Tap Open Apps Script (inside the app, desktop view) and sign in with your Google account.",
                        "3. Delete the default code, paste the copied code and save (disk icon).",
                        "4. Deploy → New deployment → gear → Web app. Execute as: Me, Who has access: Anyone → Deploy.",
                        "5. Authorize: Authorize access → your account → Advanced → Go to … (unsafe) → Allow.",
                        "6. Copy the Web app URL (ends in /exec), paste it below and tap Save & test. A link ending in #k=… carries its own key.",
                        "Then Connect opens Shadow VPN's own browser. It works only inside that browser (not for other apps).",
                    )
                    steps.forEach { Text(it, color = Color(0xFFD6DAE6), fontSize = 12.sp) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    DialogPill(if (isFa) "کپی کد" else "Copy code", ShadowStyle.accent2, !busy, Modifier.weight(1f)) { copyCode() }
                    DialogPill(if (isFa) "باز کردن Apps Script" else "Open Apps Script", Color(0xFF60A5FA), !busy, Modifier.weight(1f)) {
                        editorOpen = true
                    }
                }
                InputBox(urls, if (isFa) "لینک‌های …/macros/s/…/exec (هر خط یکی)" else "…/macros/s/…/exec links (one per line)", 56, 130) { urls = it }
                InputBox(frontIp, if (isFa) "IP گوگل (اختیاری، خالی = خودکار)" else "Google IP (optional, empty = auto)", 40, 60) { frontIp = it }
                if (message.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (busy) CircularProgressIndicator(color = ShadowStyle.accent1, strokeWidth = 1.6.dp, modifier = Modifier.size(14.dp))
                        Text(message, color = if (isError) Color(0xFFFF8A8A) else Color(0xFF83D4B2), fontSize = 12.sp)
                    }
                }
                if (saved.isNotEmpty()) {
                    GoogleQuotaList(saved, isFa, results, tick)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    DialogPill(if (isFa) "از کلیپ‌بورد" else "Paste", Color(0xFF94A3B8), !busy, Modifier.weight(1f)) {
                        clipboardText(context).trim().takeIf { it.isNotBlank() }?.let { clip ->
                            urls = if (urls.isBlank()) clip else urls.trimEnd() + "\n" + clip
                        }
                    }
                    DialogPill(if (isFa) "ذخیره و تست" else "Save & test", Color(0xFF34D399), !busy && urls.isNotBlank(), Modifier.weight(1f)) { saveAndTest() }
                }
                Text(
                    if (isFa) "بستن" else "Close",
                    color = Color.LightGray, fontSize = 13.sp,
                    modifier = Modifier.align(Alignment.End).clickable(enabled = !busy, onClick = onDismiss).padding(6.dp),
                )
            }
        }
    }
}

/** One row per relay link: estimated quota left today (bar + number) and the last test result. */
@Composable
private fun GoogleQuotaList(links: List<io.aimobix.vpn.engine.google.RelayLink>, isFa: Boolean, results: Map<String, String>, tick: Int) {
    val app = LocalContext.current.applicationContext
    val relay = remember { GoogleRelayHolder.get(app) }
    var now by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) { kotlinx.coroutines.delay(3000); now++ }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            if (isFa) "سهمیهٔ باقی‌ماندهٔ امروز (تخمینی؛ گوگل عدد واقعی را نمی‌دهد)" else "Quota left today (estimate; Google does not report the real number)",
            color = Color(0xFF9AA3B8), fontSize = 10.5.sp,
        )
        // Reading tick/now here re-reads the counters after each test and every few seconds.
        val active = if (tick + now >= 0) relay.activeLinkId else ""
        links.forEachIndexed { i, link ->
            val q = relay.quotaOf(link.id)
            val color = when {
                q.exhausted -> Color(0xFFFF6B6B)
                q.fraction < 0.2f -> Color(0xFFFFB020)
                else -> Color(0xFF34D399)
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${i + 1}. ${link.label()}" + (if (link.key.isNotBlank()) " 🔑" else "") + (if (link.id == active && links.size > 1) (if (isFa) " · فعال" else " · in use") else ""),
                        color = Color.White, fontSize = 11.5.sp, modifier = Modifier.weight(1f),
                        style = TextStyle(textDirection = TextDirection.Ltr),
                    )
                    results[link.id]?.let { r ->
                        Text(r.take(40), color = if (r == "✓") Color(0xFF83D4B2) else Color(0xFFFF8A8A), fontSize = 10.5.sp)
                    }
                }
                LinearProgressIndicator(
                    progress = { q.fraction },
                    color = color,
                    trackColor = Color.White.copy(alpha = 0.10f),
                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)),
                )
                Text(
                    if (q.exhausted) (if (isFa) "تمام شده — بعد از ۲۴ ساعت دوباره" else "Used up — back within 24 h")
                    else "≈ %,d / %,d".format(q.remaining, q.limit),
                    color = Color(0xFFB8C0D4), fontSize = 10.5.sp,
                )
            }
        }
    }
}

/**
 * script.google.com inside the app with a desktop user agent and a wide, zoomed-out page, so the
 * Apps Script editor is usable on a phone (the mobile page is not).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun AppsScriptEditorDialog(isFa: Boolean, onCopyCode: () -> Unit, onDismiss: () -> Unit) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) { onDispose { runCatching { webView?.destroy() } } }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BackHandler { if (webView?.canGoBack() == true) webView?.goBack() else onDismiss() }
        Column(Modifier.fillMaxSize().background(Color(0xFF0B0E1A)).statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MethodIcon(R.drawable.ic_method_google, 28)
                Text("Apps Script", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                DialogPill(if (isFa) "کپی کد" else "Copy code", ShadowStyle.accent2, true, Modifier.width(110.dp)) { onCopyCode() }
                Text(
                    "✕", color = Color.White, fontSize = 18.sp,
                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onDismiss).padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Text(
                if (isFa) "صفحه در نمای کامپیوتری باز است؛ برای بزرگ‌نمایی دو انگشت را باز کنید. برای چسباندن کد، داخل ویرایشگر انگشت را نگه دارید ← Paste."
                else "Desktop view; pinch to zoom. To paste the code, long-press inside the editor → Paste.",
                color = Color(0xFFFFD27A), fontSize = 10.5.sp, modifier = Modifier.padding(horizontal = 14.dp),
            )
            if (progress in 1..99) {
                LinearProgressIndicator(progress = { progress / 100f }, color = ShadowStyle.accent1, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            } else Spacer(Modifier.padding(top = 4.dp))
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.userAgentString = DESKTOP_UA
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.setSupportZoom(true)
                        settings.javaScriptCanOpenWindowsAutomatically = true
                        android.webkit.CookieManager.getInstance().setAcceptCookie(true)
                        android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        setInitialScale(1)
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) { progress = newProgress }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val scheme = request?.url?.scheme.orEmpty()
                                return scheme != "http" && scheme != "https"
                            }
                            override fun onPageFinished(view: WebView?, url: String?) {
                                // Desktop layout: a fixed wide viewport, zoomed out to fit the phone.
                                view?.evaluateJavascript(
                                    "(function(){var m=document.querySelector('meta[name=viewport]');" +
                                        "if(!m){m=document.createElement('meta');m.name='viewport';(document.head||document.documentElement).appendChild(m);}" +
                                        "m.setAttribute('content','width=1280, initial-scale=0.3, minimum-scale=0.1, maximum-scale=5, user-scalable=yes');})();",
                                    null,
                                )
                            }
                        }
                        webView = this
                        loadUrl("https://script.google.com/create")
                    }
                },
            )
        }
    }
}

private const val DESKTOP_UA =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

// ====================================================================== Google browser

/** Shadow VPN's own browser: every page goes through the Google relay; trusts only this device's CA. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GoogleBrowserDialog(
    visible: Boolean,
    language: AppLanguage,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val context = LocalContext.current
    val app = context.applicationContext
    val isFa = language == AppLanguage.FA
    val relay = remember { GoogleRelayHolder.get(app) }
    var address by remember { mutableStateOf("https://www.google.com/") }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var ready by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf("") }

    fun clearProxy() {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            runCatching { ProxyController.getInstance().clearProxyOverride(ContextCompat.getMainExecutor(app)) {} }
        }
    }

    LaunchedEffect(Unit) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            error = if (isFa) "WebView این گوشی از پراکسی پشتیبانی نمی‌کند؛ Android System WebView را به‌روز کنید." else "This phone's WebView has no proxy support; update Android System WebView."
            return@LaunchedEffect
        }
        val port = withContext(Dispatchers.IO) { runCatching { relay.start() }.getOrDefault(0) }
        if (port <= 0) {
            error = if (isFa) "پراکسی محلی شروع نشد" else "Local proxy did not start"
            return@LaunchedEffect
        }
        suspendCoroutine { cont ->
            ProxyController.getInstance().setProxyOverride(
                ProxyConfig.Builder().addProxyRule("127.0.0.1:$port").build(),
                ContextCompat.getMainExecutor(app),
            ) { cont.resume(Unit) }
        }
        ready = true
    }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { webView?.destroy() }
            clearProxy()
            relay.stop()
        }
    }

    fun go(raw: String) {
        val t = raw.trim()
        if (t.isEmpty()) return
        val url = when {
            t.startsWith("http://", true) || t.startsWith("https://", true) -> t
            t.contains('.') && !t.contains(' ') -> "https://$t"
            else -> "https://www.google.com/search?q=" + Uri.encode(t)
        }
        address = url
        webView?.loadUrl(url)
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BackHandler {
            if (webView?.canGoBack() == true) webView?.goBack() else onDismiss()
        }
        Column(Modifier.fillMaxSize().background(Color(0xFF0B0E1A)).statusBarsPadding().navigationBarsPadding().imePadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MethodIcon(R.drawable.ic_method_google, 28)
                Box(
                    Modifier.weight(1f).clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.08f))
                        .border(0.8.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    BasicTextField(
                        value = address,
                        onValueChange = { address = it },
                        singleLine = true,
                        textStyle = TextStyle(color = Color.White, fontSize = 13.sp, textDirection = TextDirection.Ltr),
                        cursorBrush = SolidColor(ShadowStyle.accent1),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { go(address) }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text(
                    "✕", color = Color.White, fontSize = 18.sp,
                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onDismiss).padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Text(
                if (isFa) "فقط صفحه‌های همین مرورگر از طریق گوگل (Apps Script شما) باز می‌شوند؛ برنامه‌های دیگر نه."
                else "Only pages in this browser go through Google (your Apps Script); other apps do not.",
                color = Color(0xFFFFD27A), fontSize = 10.5.sp,
                modifier = Modifier.padding(horizontal = 14.dp),
            )
            if (progress in 1..99) {
                LinearProgressIndicator(progress = { progress / 100f }, color = ShadowStyle.accent1, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            } else Spacer(Modifier.padding(top = 4.dp))
            if (error.isNotEmpty()) {
                Text(error, color = Color(0xFFFF8A8A), fontSize = 13.sp, modifier = Modifier.padding(16.dp))
            }
            if (ready) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.loadWithOverviewMode = true
                            settings.useWideViewPort = true
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) { progress = newProgress }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                    if (url != null) address = url
                                }
                                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                    val scheme = request?.url?.scheme.orEmpty()
                                    return scheme != "http" && scheme != "https"
                                }
                                override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, err: SslError?) {
                                    // Trust exactly the certificates this device's relay issued; nothing else.
                                    val x509 = err?.certificate?.let { toX509(it) }
                                    if (x509 != null && relay.isOurs(x509)) handler?.proceed() else handler?.cancel()
                                }
                            }
                            webView = this
                            loadUrl(address)
                        }
                    },
                )
            } else if (error.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = ShadowStyle.accent1)
                }
            }
        }
    }
}

private fun toX509(cert: android.net.http.SslCertificate): X509Certificate? = runCatching {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return cert.x509Certificate
    val bytes = android.net.http.SslCertificate.saveState(cert).getByteArray("x509-certificate") ?: return null
    CertificateFactory.getInstance("X.509").generateCertificate(bytes.inputStream()) as X509Certificate
}.getOrNull()
