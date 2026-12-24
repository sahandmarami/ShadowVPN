package io.aimobix.vpn.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import io.aimobix.vpn.engine.MethodRegistry
import io.aimobix.vpn.model.AppLanguage
import io.aimobix.vpn.model.LogCategory
import io.aimobix.vpn.mozilla.MozillaEngine
import io.aimobix.vpn.service.AppLog
import io.aimobix.vpn.ui.theme.AimobixColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import org.json.JSONObject

/**
 * Browser sign-in for the Mozilla method, exactly like the reference:
 * Mozilla's own page inside the app's WebView (a Firefox user agent, so the
 * page speaks its WebChannel), the session the page signs in with captured
 * from the `fxaccounts:login` message and handed to the core — the result is
 * a real device session in the account, not an unknown client, so the
 * account does not get flagged. The WebView reaches Mozilla through the
 * core's sign-in proxy when the direct path is blocked; the page stays open
 * for any code the sign-in asks for.
 */
@Composable
fun MozillaBrowserSignIn(
    visible: Boolean,
    language: AppLanguage,
    onSignedIn: () -> Unit,
    onDismiss: () -> Unit,
    onUseForm: () -> Unit,
) {
    if (!visible) return
    val isFa = language == AppLanguage.FA
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val engine = remember { MethodRegistry.engineFor(MozillaEngine.ID) as? MozillaEngine }

    var status by remember { mutableStateOf(if (isFa) "در حال آماده‌سازی…" else "Preparing…") }
    var errorText by remember { mutableStateOf("") }
    var signInId by remember { mutableStateOf("") }
    var finished by remember { mutableStateOf(false) }
    var proxyOpen by remember { mutableStateOf(false) }
    var proxySet by remember { mutableStateOf(false) }
    var lastToken by remember { mutableStateOf("") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var reloadTick by remember { mutableStateOf(0) }
    // Page load state, so the area is never just a dark empty box.
    var progress by remember { mutableStateOf(0) }
    var pageVisible by remember { mutableStateOf(false) }
    // Load Mozilla's page directly instead of through the core's proxy
    // (after the proxied load failed or stalled).
    var useDirect by remember { mutableStateOf(false) }
    var triedDirectAuto by remember { mutableStateOf(false) }
    // Bumped to recreate the WebView (after its renderer died).
    var webViewGen by remember { mutableStateOf(0) }

    val loginUrl = remember {
        "https://accounts.firefox.com/?context=fx_desktop_v3&service=sync&action=email"
    }
    // A Firefox user agent: accounts.firefox.com only speaks its WebChannel
    // to what looks like Firefox.
    val firefoxUa = "Mozilla/5.0 (Android 14; Mobile; rv:145.0) Gecko/145.0 Firefox/145.0"

    // The hook installs itself once per page and forwards the page's
    // WebChannel messages to the app; __aimobixReply answers them the way
    // Firefox's chrome would.
    val hookJs = remember {
        """
        (function () {
          if (window.__aimobixHooked) return;
          window.__aimobixHooked = true;
          var send = function (o) { try { AimobixFxa.postMessage(JSON.stringify(o)); } catch (e) {} };
          var onChannel = function (e) {
            var d = e.detail;
            if (typeof d === 'string') { try { d = JSON.parse(d); } catch (e) { return; } }
            if (d && d.message) send({ kind: 'webchannel', detail: d });
          };
          window.addEventListener('WebChannelMessageToChrome', onChannel);
          document.addEventListener('WebChannelMessageToChrome', onChannel);
          window.__aimobixReply = function (id, messageId, command, data) {
            var detail = { id: id, message: { messageId: messageId, command: command, data: data } };
            window.dispatchEvent(new CustomEvent('WebChannelMessageToContent', { detail: detail }));
            document.dispatchEvent(new CustomEvent('WebChannelMessageToContent', { detail: detail }));
          };
        })();
        """.trimIndent()
    }

    fun clearViewProxy() {
        if (proxySet && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            ProxyController.getInstance().clearProxyOverride(
                ContextCompat.getMainExecutor(ctx),
            ) { proxySet = false }
        }
        proxySet = false
    }

    fun cleanup(cancelSignIn: Boolean) {
        val id = signInId
        signInId = ""
        scope.launch {
            if (cancelSignIn && id.isNotEmpty()) {
                runCatching { engine?.signInCancel(ctx, id) }
            }
            if (proxyOpen) {
                proxyOpen = false
                runCatching { engine?.closeSignInProxy(ctx) }
            }
        }
        clearViewProxy()
    }

    // The core's sign-in proxy first — the override must be APPLIED before
    // the first page request starts (the reference awaits the callback too):
    // loading early races the proxy and the request goes out direct, where
    // Mozilla's page is unreachable.
    LaunchedEffect(reloadTick) {
        errorText = ""
        lastToken = ""
        finished = false
        progress = 0
        pageVisible = false
        status = if (isFa) "در حال آماده‌سازی…" else "Preparing…"
        if (useDirect) {
            // Direct path: drop the override so the WebView uses the network.
            if (proxySet && WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                suspendCoroutine { cont ->
                    ProxyController.getInstance().clearProxyOverride(ContextCompat.getMainExecutor(ctx)) {
                        cont.resume(Unit)
                    }
                }
            }
            proxySet = false
        } else if (!proxyOpen || !proxySet) {
            val address = withTimeoutOrNull(12_000) { engine?.openSignInProxy(ctx)?.getOrNull() }
            if (address == null) {
                // No proxy from the core: the page can still load directly.
                AppLog.warn(LogCategory.MOZILLA, "sign-in proxy unavailable; loading Mozilla's page directly")
                useDirect = true
            } else {
                proxyOpen = true
                if (WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
                    suspendCoroutine { cont ->
                        ProxyController.getInstance().setProxyOverride(
                            ProxyConfig.Builder().addProxyRule(address).build(),
                            ContextCompat.getMainExecutor(ctx),
                        ) {
                            proxySet = true
                            cont.resume(Unit)
                        }
                    }
                }
            }
        }
        status = if (isFa) {
            "در صفحهٔ موزیلا وارد شوید — صفحه را باز نگه دارید"
        } else {
            "Sign in on Mozilla's page — keep it open"
        }
        // The WebView may not exist yet on the very first frame.
        val view = withTimeoutOrNull(5_000) { snapshotFlow { webViewRef }.filterNotNull().first() }
        if (view == null) {
            errorText = if (isFa) "نمایشگر وب آماده نشد — دوباره تلاش کنید" else "The web view did not start — retry"
            return@LaunchedEffect
        }
        view.stopLoading()
        view.loadUrl(loginUrl)
        // Watchdog: nothing visible after ~15 s means a stalled path.
        delay(15_000)
        if (!pageVisible && errorText.isEmpty() && !finished) {
            AppLog.warn(LogCategory.MOZILLA, "sign-in page not visible after 15s (direct=$useDirect, progress=$progress)")
            if (!useDirect && !triedDirectAuto) {
                triedDirectAuto = true
                useDirect = true
                reloadTick++
            } else {
                errorText = if (isFa) {
                    "صفحهٔ موزیلا بعد از ۱۵ ثانیه باز نشد — دوباره تلاش کنید یا ورود دستی را بزنید"
                } else {
                    "Mozilla's page did not load within 15 s — retry or use manual sign-in"
                }
            }
        }
    }

    // The page signed in with a session: the core follows it from here and
    // waits until Mozilla confirms it while the page stays open for codes.
    fun gotSession(email: String, sessionToken: String) {
        val address = email.trim()
        if (address.isEmpty()) {
            errorText = if (isFa) {
                "ایمیل حساب در پیام صفحه نبود — با ورود دستی ادامه دهید"
            } else {
                "The account email was missing — use the manual form"
            }
            return
        }
        scope.launch {
            val old = signInId
            if (old.isNotEmpty()) runCatching { engine?.signInCancel(ctx, old) }
            signInId = ""
            val started = engine?.startBrowserSignIn(ctx, address, sessionToken)
                ?: return@launch
            started.onSuccess {
                signInId = it.id
                status = if (isFa) {
                    "موزیلا تأیید می‌کند… اگر کد خواست همان‌جا وارد کنید"
                } else {
                    "Mozilla is confirming… enter any code it asks for on the page"
                }
            }.onFailure {
                errorText = it.message.orEmpty()
            }
        }
    }

    fun handleChannelMessage(raw: String) {
        runCatching {
            val obj = JSONObject(raw)
            if (obj.optString("kind") != "webchannel") return
            val detail = obj.optJSONObject("detail") ?: return
            val id = detail.optString("id")
            val message = detail.optJSONObject("message") ?: return
            val command = message.optString("command")
            val messageId = message.optString("messageId")
            when (command) {
                // What the page asks its browser before the sign-in: no
                // user is signed in, and linking this account is fine.
                "fxaccounts:fxa_status" -> {
                    val data = JSONObject()
                        .put("capabilities", JSONObject())
                        .put("signedInUser", JSONObject.NULL)
                    webViewRef?.evaluateJavascript(
                        "window.__aimobixReply(${JSONObject.quote(id)}, " +
                            "${JSONObject.quote(messageId)}, " +
                            "${JSONObject.quote(command)}, $data)",
                        null,
                    )
                }
                "fxaccounts:can_link_account" -> {
                    webViewRef?.evaluateJavascript(
                        "window.__aimobixReply(${JSONObject.quote(id)}, " +
                            "${JSONObject.quote(messageId)}, " +
                            "${JSONObject.quote(command)}, {\"ok\": true})",
                        null,
                    )
                }
                "fxaccounts:login", "fxaccounts:oauth_login" -> {
                    val data = message.optJSONObject("data") ?: return
                    val token = data.optString("sessionToken").ifBlank { data.optString("token") }
                    if (!Regex("^[0-9a-f]{64}$").matches(token)) return
                    if (token == lastToken) return
                    lastToken = token
                    gotSession(data.optString("email"), token)
                }
            }
        }
    }

    // Poll the core's sign-in while the page stays open for codes.
    LaunchedEffect(signInId) {
        val id = signInId
        if (id.isEmpty()) return@LaunchedEffect
        var fails = 0
        while (true) {
            delay(1000)
            val st = engine?.signInPoll(ctx, id)?.getOrNull()
            if (st == null) {
                fails++
                if (fails >= 6) {
                    errorText = if (isFa) "ارتباط با هسته قطع شد" else "Core unreachable"
                    break
                }
                continue
            }
            fails = 0
            if (st.isDone) {
                finished = true
                cleanup(false)
                onSignedIn()
                break
            }
            if (st.isFailed) {
                errorText = if (isFa) {
                    "ورود وب ناموفق بود: " + st.error.ifBlank { st.step }
                } else {
                    "Browser sign-in failed: " + st.error.ifBlank { st.step }
                }
                break
            }
        }
    }

    // Closed: the proxy stops and an unfinished sign-in ends with it.
    // Mid-flow exit: the system back gesture leaves the web page cleanly
    // (cancels the sign-in, closes the proxy, drops the WebView). No buttons
    // sit under the page in the normal state — only the top bar's ✕.
    BackHandler(enabled = visible) {
        cleanup(true)
        onDismiss()
    }

    DisposableEffect(Unit) {
        onDispose { cleanup(cancelSignIn = !finished) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun createWebView(context: Context): WebView = WebView(context).apply {
        layoutParams = android.view.ViewGroup.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
        )
        // White, like Mozilla's page: a dark WebView background is what showed
        // as a "black page" whenever nothing had painted yet.
        setBackgroundColor(AndroidColor.WHITE)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        settings.cacheMode = WebSettings.LOAD_DEFAULT
        // Never auto-darken Mozilla's page (Samsung dark mode can turn it
        // into near-black on black).
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            runCatching { WebSettingsCompat.setAlgorithmicDarkeningAllowed(settings, false) }
        }
        runCatching {
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        }
        settings.userAgentString = firefoxUa
        settings.javaScriptCanOpenWindowsAutomatically = true
        settings.setSupportMultipleWindows(false)
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        addJavascriptInterface(
            object {
                @JavascriptInterface
                fun postMessage(message: String) {
                    mainHandler.post { handleChannelMessage(message) }
                }
            },
            "AimobixFxa",
        )
        webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progress = newProgress
            }
        }
        webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                view?.evaluateJavascript(hookJs, null)
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                pageVisible = true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                // Injected again for pages whose start was missed; the hook
                // installs itself only once.
                view?.evaluateJavascript(hookJs, null)
                if (url != null && url.startsWith("https://")) pageVisible = true
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: android.webkit.SslErrorHandler?,
                error: android.net.http.SslError?,
            ) {
                // Never proceed past a bad certificate; say so instead of a blank page.
                handler?.cancel()
                AppLog.warn(LogCategory.MOZILLA, "sign-in WebView SSL error ${error?.primaryError} on ${error?.url}")
                if (errorText.isEmpty()) {
                    errorText = if (isFa) {
                        "اتصال امن به موزیلا برقرار نشد (گواهی SSL) — دوباره تلاش کنید"
                    } else {
                        "Secure connection to Mozilla failed (SSL certificate) — retry"
                    }
                }
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detail: android.webkit.RenderProcessGoneDetail?,
            ): Boolean {
                // The page's renderer died (often under memory pressure): drop
                // this WebView instead of crashing the app or staying black.
                AppLog.warn(LogCategory.MOZILLA, "sign-in WebView renderer gone (crash=${detail?.didCrash()})")
                if (webViewRef === view) webViewRef = null
                runCatching { view?.destroy() }
                errorText = if (isFa) {
                    "نمایشگر صفحه بسته شد — «تلاش دوباره» را بزنید"
                } else {
                    "The page renderer stopped — tap Retry"
                }
                webViewGen++
                return true
            }

            override fun onReceivedError(
                view: WebView?,
                request: android.webkit.WebResourceRequest?,
                error: android.webkit.WebResourceError?,
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true && errorText.isEmpty()) {
                    val desc = error?.description?.toString().orEmpty()
                    AppLog.warn(LogCategory.MOZILLA, "sign-in WebView main-frame error: $desc (direct=$useDirect)")
                    if (!useDirect && !triedDirectAuto) {
                        // The core's proxy path failed: try Mozilla directly once.
                        triedDirectAuto = true
                        useDirect = true
                        reloadTick++
                        return
                    }
                    errorText = if (isFa) {
                        "صفحه موزیلا باز نشد — اینترنت/پروکسی ($desc)"
                    } else {
                        "Mozilla's page failed to load — network/proxy ($desc)"
                    }
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: android.webkit.WebResourceRequest?,
                errorResponse: android.webkit.WebResourceResponse?,
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                val code = errorResponse?.statusCode ?: 0
                if (request?.isForMainFrame == true && code >= 400 && errorText.isEmpty()) {
                    AppLog.warn(LogCategory.MOZILLA, "sign-in WebView HTTP $code on ${request.url}")
                    errorText = if (isFa) {
                        "پاسخ خطا از مسیر ورود (HTTP $code) — ورود دستی را بزنید"
                    } else {
                        "Sign-in path returned HTTP $code — use manual sign-in"
                    }
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0D1020)),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top bar: close only — two sign-in offers at once mislead; the
            // form appears on the error screen below.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (isFa) "ورود وب موزیلا" else "Mozilla web sign-in",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AimobixColors.AmberGold,
                )
                Text(
                    text = "✕",
                    fontSize = 17.sp,
                    color = AimobixColors.TextSecondary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White.copy(alpha = 0.07f))
                        .clickable { cleanup(true); onDismiss() }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Text(
                text = if (errorText.isEmpty()) status else errorText,
                fontSize = 11.5.sp,
                color = if (errorText.isEmpty()) AimobixColors.TextSecondary else AimobixColors.ErrorRed,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 8.dp),
            )

            if (!pageVisible && errorText.isEmpty()) {
                LinearProgressIndicator(
                    progress = { (progress.coerceIn(0, 100) / 100f).coerceAtLeast(0.03f) },
                    color = AimobixColors.AmberGold,
                    trackColor = Color.White.copy(alpha = 0.1f),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 6.dp),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 10.dp)
                    // No clip() here: clipping an AndroidView WebView into a
                    // rounded graphics layer renders it black on some devices.
                    .border(0.8.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp)),
            ) {
                key(webViewGen) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { context -> createWebView(context).also { webViewRef = it } },
                        onRelease = { view ->
                            if (webViewRef === view) webViewRef = null
                            runCatching { view.stopLoading(); view.destroy() }
                        },
                    )
                }
                if (!pageVisible) {
                    // Cover the empty WebView with a clear state instead of a blank page.
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF141826)),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (errorText.isEmpty()) {
                            CircularProgressIndicator(color = AimobixColors.AmberGold)
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = if (isFa) "در حال بارگذاری صفحهٔ موزیلا… ${progress}٪" else "Loading Mozilla's page… $progress%",
                                fontSize = 12.sp,
                                color = AimobixColors.TextSecondary,
                                textAlign = TextAlign.Center,
                            )
                        } else {
                            Text(
                                text = errorText,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = AimobixColors.ErrorRed,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 20.dp),
                            )
                        }
                    }
                }
            }

            if (errorText.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ActionPill(
                        label = if (isFa) "ورود دستی" else "Manual sign-in",
                        color = AimobixColors.ConnectedGreen,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            cleanup(true)
                            onUseForm()
                        },
                    )
                    ActionPill(
                        label = if (isFa) "تلاش دوباره" else "Retry",
                        color = AimobixColors.AmberGold,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            triedDirectAuto = false
                            reloadTick++
                        },
                    )
                    ActionPill(
                        label = if (isFa) "بستن" else "Close",
                        color = AimobixColors.ErrorRed,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            cleanup(true)
                            onDismiss()
                        },
                    )
                }
            } else {
                Spacer(modifier = Modifier.height(10.dp))
            }
        }
    }
}
