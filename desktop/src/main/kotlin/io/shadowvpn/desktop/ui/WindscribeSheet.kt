package io.shadowvpn.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.shadowvpn.desktop.engine.WindscribeApi
import io.shadowvpn.desktop.engine.WindscribeCore
import io.shadowvpn.desktop.openUrl
import io.shadowvpn.desktop.theme.ShadowStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private fun gb(b: Long) = "%.1f".format(b / 1_073_741_824.0)

/**
 * Windscribe: sign in (slider puzzle and 2FA when Windscribe asks) or sign up on windscribe.com,
 * the plan and this month's data, then the account's locations with flags and ping.
 */
@Composable
fun WindscribeSheet(
    visible: Boolean,
    fa: Boolean,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf(WindscribeCore.info()) }
    var cities by remember { mutableStateOf(WindscribeCore.usable()) }
    var selected by remember { mutableStateOf(WindscribeCore.selectedId.ifBlank { "auto" }) }
    val pings = remember { mutableStateMapOf<String, Int>() }
    var testing by remember { mutableStateOf(false) }

    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var askCode by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var puzzle by remember { mutableStateOf<WindscribeApi.Puzzle?>(null) }
    var token by remember { mutableStateOf<String?>(null) }

    fun reload() {
        info = WindscribeCore.info()
        cities = WindscribeCore.usable()
        selected = WindscribeCore.selectedId.ifBlank { "auto" }
        pings.clear()
        pings.putAll(WindscribeCore.delays)
    }

    fun updateAndTest() {
        if (testing) return
        testing = true
        message = ""
        scope.launch {
            val r = WindscribeCore.reloadServers()
            reload()
            if (r.isFailure) message = if (fa) "فهرست سرورها دریافت نشد؛ اینترنت را چک کنید." else "Couldn't get the locations; check the internet."
            pings.clear()
            WindscribeCore.measure(cities) { id, ms -> pings[id] = ms }
            testing = false
        }
    }

    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        reload()
        if (info != null) {
            withContext(Dispatchers.IO) { runCatching { WindscribeCore.refresh() } }
            reload()
            if (cities.isEmpty()) updateAndTest()
        }
    }

    fun explain(e: Throwable): String {
        val m = e.message.orEmpty()
        return when {
            e is WindscribeApi.ApiException && e.code == -1 ->
                if (fa) "به Windscribe وصل نشد. اینترنت را چک کنید یا اول با روش دیگری وصل شوید." else "Couldn't reach Windscribe. Check the internet, or connect with another method first."
            e is WindscribeApi.ApiException && e.code == 707 ->
                if (fa) "Windscribe چند دقیقه صبر می‌خواهد (تلاش زیاد). کمی بعد دوباره امتحان کنید." else "Windscribe asks you to wait a few minutes (too many tries). Try again shortly."
            m.contains("password", true) || m.contains("username", true) || m.contains("credentials", true) ->
                if (fa) "نام کاربری یا رمز درست نیست." else "Wrong username or password."
            else -> "Windscribe: " + m.take(160)
        }
    }

    fun submit(px: Int? = null, tx: List<Int> = emptyList(), ty: List<Int> = emptyList()) {
        if (user.isBlank() || pass.isBlank()) {
            message = if (fa) "نام کاربری و رمز را وارد کنید." else "Enter your username and password."
            return
        }
        busy = true
        message = ""
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching<Any> {
                    if (px == null) {
                        val step = WindscribeCore.api.startLogin(user.trim(), pass)
                        token = step.token
                        if (step.puzzle != null) return@runCatching step.puzzle
                    }
                    WindscribeCore.api.signIn(user.trim(), pass, token, code.takeIf { askCode }, px, tx, ty)
                }
            }
            busy = false
            r.onSuccess { v ->
                when (v) {
                    is WindscribeApi.Puzzle -> puzzle = v
                    is WindscribeApi.Account -> {
                        WindscribeCore.saveAccount(v)
                        pass = ""; code = ""; askCode = false; puzzle = null; token = null
                        reload()
                        updateAndTest()
                    }
                }
            }.onFailure { e ->
                message = when {
                    WindscribeApi.needsTwoFactor(e) -> {
                        askCode = true
                        if (fa) "کد دومرحله‌ای (2FA) را وارد کنید و دوباره «ورود» را بزنید." else "Enter your 2FA code and sign in again."
                    }
                    WindscribeApi.needsPuzzle(e) && px != null -> if (fa) "پازل درست جا نیفتاد؛ دوباره امتحان کنید." else "The puzzle didn't fit; try again."
                    else -> explain(e)
                }
            }
        }
    }

    ShadowSheet(visible, onDismiss, "Windscribe") {
        val a1 = ShadowStyle.accent1
        val a2 = ShadowStyle.accent2
        val acc = info
        val pz = puzzle
        when {
            pz != null -> {
                Text(if (fa) "تکهٔ پازل را بکشید و در جای خالی بگذارید." else "Drag the piece into the gap.", color = ShadowStyle.TextSecondary, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                PuzzleBoard(pz, enabled = !busy) { x, tx, ty -> submit(x, tx, ty) }
                if (message.isNotBlank()) Text(message, color = ShadowStyle.Error, fontSize = 11.5.sp, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(8.dp))
                ActionPill(if (fa) "انصراف" else "Cancel", ShadowStyle.TextMuted, Modifier.fillMaxWidth(), enabled = !busy) { puzzle = null; token = null }
            }
            acc == null -> {
                Text(
                    if (fa) "با حساب Windscribe خودتان وارد شوید. حساب رایگان ماهی ۱۰ گیگ (با ایمیل تأییدشده) در ۱۰ کشور دارد. رمز شما ذخیره نمی‌شود."
                    else "Sign in with your own Windscribe account. Free accounts get 10 GB a month (with a confirmed email) in 10 countries. Your password isn't stored.",
                    color = ShadowStyle.TextSecondary, fontSize = 11.5.sp,
                )
                Spacer(Modifier.height(8.dp))
                Field(user, if (fa) "نام کاربری" else "Username", !busy) { user = it; message = "" }
                Spacer(Modifier.height(6.dp))
                Field(pass, if (fa) "رمز عبور" else "Password", !busy, password = true) { pass = it; message = "" }
                if (askCode) {
                    Spacer(Modifier.height(6.dp))
                    Field(code, if (fa) "کد 2FA" else "2FA code", !busy) { code = it.filter(Char::isDigit).take(8) }
                }
                if (message.isNotBlank()) Text(message, color = ShadowStyle.Error, fontSize = 11.5.sp, modifier = Modifier.padding(top = 6.dp))
                Spacer(Modifier.height(8.dp))
                ActionPill(
                    if (busy) (if (fa) "در حال ورود…" else "Signing in…") else (if (fa) "ورود" else "Sign in"),
                    ShadowStyle.Online, Modifier.fillMaxWidth(), enabled = !busy,
                ) { submit() }
                Spacer(Modifier.height(6.dp))
                ActionPill(if (fa) "حساب ندارید؟ ثبت‌نام در Windscribe" else "No account? Sign up at Windscribe", a2, Modifier.fillMaxWidth()) {
                    openUrl(WindscribeApi.SIGNUP_URL)
                }
                Text(
                    if (fa) "ثبت‌نام در مرورگر باز می‌شود؛ اگر باز نشد اول با موزیلا یا روش دیگری وصل شوید. بعد ایمیل را تأیید کنید تا ۱۰ گیگ بگیرید."
                    else "Opens windscribe.com in your browser; if it doesn't load, connect with another method first. Confirm your email to get 10 GB.",
                    color = ShadowStyle.TextMuted, fontSize = 10.5.sp, modifier = Modifier.padding(top = 6.dp),
                )
            }
            else -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(acc.username.ifBlank { "—" }, color = ShadowStyle.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            if (acc.premium) (if (fa) "اشتراک Pro: حجم نامحدود" else "Pro: unlimited data") else (if (fa) "رایگان" else "Free"),
                            color = if (acc.premium) ShadowStyle.Online else ShadowStyle.TextSecondary, fontSize = 11.5.sp,
                        )
                    }
                    Text(
                        if (fa) "خروج" else "Sign out",
                        color = ShadowStyle.Error, fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(ShadowStyle.Error.copy(alpha = 0.14f))
                            .clickable(enabled = !busy) {
                                busy = true
                                scope.launch {
                                    withContext(Dispatchers.IO) { runCatching { WindscribeCore.signOut() } }
                                    busy = false
                                    reload()
                                }
                            }.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                if (!acc.premium && acc.maxBytes > 0) {
                    val frac = (acc.usedBytes.toFloat() / acc.maxBytes).coerceIn(0f, 1f)
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth(), color = if (frac > 0.9f) ShadowStyle.Error else a1, trackColor = Color.White.copy(alpha = 0.1f))
                    Text(
                        if (fa) "مصرف این ماه: ${gb(acc.usedBytes)} از ${gb(acc.maxBytes)} گیگ" else "This month: ${gb(acc.usedBytes)} of ${gb(acc.maxBytes)} GB",
                        color = ShadowStyle.TextMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text((if (fa) "موقعیت‌ها" else "Locations") + " (${cities.size})", color = ShadowStyle.TextSecondary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    ActionPill(
                        if (testing) (if (fa) "در حال تست…" else "Testing…") else (if (fa) "به‌روزرسانی و پینگ" else "Update & ping"),
                        a1, enabled = !testing,
                    ) { updateAndTest() }
                }
                if (message.isNotBlank()) Text(message, color = ShadowStyle.Error, fontSize = 11.5.sp, modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(6.dp))
                CityRow("auto", "", if (fa) "خودکار (سریع‌ترین)" else "Auto (fastest)", if (fa) "بر اساس پینگ" else "By ping", null, selected == "auto", fa) {
                    selected = "auto"; onPick("auto")
                }
                val ordered = cities.sortedWith(compareBy({ val p = pings[it.id]; if (p == null) 1 else if (p > 0) 0 else 2 }, { pings[it.id]?.takeIf { p -> p > 0 } ?: Int.MAX_VALUE }))
                val names = remember(cities) { WindscribeApi.shortNames(cities) }
                val fastest = pings.filterValues { it > 0 }.minByOrNull { it.value }?.key
                ordered.forEach { c ->
                    val name = (if (c.id == fastest) "⭐ " else "") + (names[c.id] ?: c.country)
                    CityRow(c.id, c.countryCode, name, "", pings[c.id], selected == c.id, fa) {
                        selected = c.id; onPick(c.id)
                    }
                }
                Text(
                    if (fa) "روی ویندوز به‌صورت «پراکسی سیستم» وصل می‌شود. تماس صوتی و بازی (UDP) کار نمی‌کند."
                    else "On Windows it connects as the system proxy. Calls and games (UDP) don't work.",
                    color = ShadowStyle.TextMuted, fontSize = 10.5.sp, modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun CityRow(id: String, cc: String, title: String, sub: String, ping: Int?, selected: Boolean, fa: Boolean, onClick: () -> Unit) {
    val a1 = ShadowStyle.accent1
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(if (selected) Color(0xFF1E2A4A) else Color(0xFF18203A))
            .border(if (selected) 1.2.dp else 0.dp, if (selected) ShadowStyle.Online.copy(alpha = 0.75f) else Color.Transparent, RoundedCornerShape(13.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (cc.length == 2) CountryFlag(cc, Modifier.width(30.dp))
        else Text("★", color = a1, fontSize = 12.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(30.dp))
        Spacer(Modifier.width(6.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = ShadowStyle.TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub.isNotBlank()) Text(sub, color = ShadowStyle.TextMuted, fontSize = 10.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when {
            ping == null -> Unit
            ping > 0 -> Text("$ping ms", color = if (ping < 150) ShadowStyle.Online else if (ping < 350) ShadowStyle.Busy else ShadowStyle.Error, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            else -> Text(if (fa) "بدون پاسخ" else "no reply", color = ShadowStyle.TextMuted, fontSize = 11.sp)
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier.size(20.dp).clip(CircleShape).then(
                if (selected) Modifier.background(Brush.linearGradient(listOf(ShadowStyle.accent2, a1)))
                else Modifier.border(1.5.dp, ShadowStyle.TextMuted, CircleShape),
            ),
            contentAlignment = Alignment.Center,
        ) { if (selected) Text("✓", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold) }
    }
}

@Composable
private fun Field(value: String, hint: String, enabled: Boolean, password: Boolean = false, onChange: (String) -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(ShadowStyle.CardFill.copy(alpha = 0.85f))
                .border(1.dp, ShadowStyle.CardBorder, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (value.isEmpty()) Text(hint, color = ShadowStyle.TextMuted, fontSize = 12.5.sp)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                enabled = enabled,
                singleLine = true,
                textStyle = TextStyle(color = ShadowStyle.TextPrimary, fontSize = 12.5.sp),
                cursorBrush = SolidColor(ShadowStyle.accent1),
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private const val UNITS = 221f

/** Windscribe's slider puzzle in its 221-unit space; the person drags, nothing is automated. */
@Composable
private fun PuzzleBoard(p: WindscribeApi.Puzzle, enabled: Boolean, onDrop: (Int, List<Int>, List<Int>) -> Unit) {
    val bg: ImageBitmap? = remember(p) { decodeB64(p.backgroundB64) }
    val piece: ImageBitmap? = remember(p) { decodeB64(p.pieceB64) }
    if (bg == null || piece == null) {
        Text("Puzzle image error", color = ShadowStyle.Error, fontSize = 12.sp)
        return
    }
    val scale = UNITS / bg.width
    val boardH = bg.height * scale
    val pieceW = piece.width * scale
    val pieceH = piece.height * scale
    val trackH = 30f
    var x by remember(p) { mutableFloatStateOf(0f) }
    val xs = remember(p) { mutableStateListOf<Int>() }
    val ys = remember(p) { mutableStateListOf<Int>() }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .aspectRatio(UNITS / (boardH + trackH + 8f))
                .clip(RoundedCornerShape(10.dp))
                .pointerInput(p, enabled) {
                    if (!enabled) return@pointerInput
                    var grab = 0f
                    var dragging = false
                    detectDragGestures(
                        onDragStart = { o ->
                            val u = size.width / UNITS
                            val ux = o.x / u
                            dragging = ux in (x - 10f)..(x + pieceW + 10f)
                            grab = ux - x
                            xs.clear(); ys.clear()
                        },
                        onDrag = { change, _ ->
                            if (!dragging) return@detectDragGestures
                            change.consume()
                            val u = size.width / UNITS
                            x = (change.position.x / u - grab).coerceIn(0f, UNITS - pieceW)
                            xs.add(x.roundToInt()); ys.add((change.position.y / u).roundToInt())
                            if (xs.size > 50) { xs.removeAt(0); ys.removeAt(0) }
                        },
                        onDragEnd = {
                            if (dragging) {
                                dragging = false
                                onDrop((x / scale).roundToInt(), xs.toList(), ys.toList())
                            }
                        },
                        onDragCancel = { dragging = false },
                    )
                },
        ) {
            val u = size.width / UNITS
            drawImage(bg, dstSize = IntSize((UNITS * u).roundToInt(), (boardH * u).roundToInt()))
            drawImage(
                piece,
                dstOffset = IntOffset((x * u).roundToInt(), (p.top * scale * u).roundToInt()),
                dstSize = IntSize((pieceW * u).roundToInt(), (pieceH * u).roundToInt()),
            )
            val trackTop = (boardH + 8f) * u
            drawRoundRect(Color.White.copy(alpha = 0.10f), topLeft = Offset(0f, trackTop), size = Size(size.width, trackH * u), cornerRadius = CornerRadius(trackH * u / 2))
            drawCircle(ShadowStyle.accent1, radius = trackH * u / 2, center = Offset((x + pieceW / 2) * u, trackTop + trackH * u / 2))
        }
    }
}

private fun decodeB64(b64: String): ImageBitmap? = runCatching {
    Res.decode(java.util.Base64.getMimeDecoder().decode(b64.substringAfter("base64,")))
}.getOrNull()
