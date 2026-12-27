package io.aimobix.vpn.ui.components

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.aimobix.vpn.engine.windscribe.WindscribeAccount
import io.aimobix.vpn.engine.windscribe.WindscribeApi
import io.aimobix.vpn.model.AppLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val WsGreen = Color(0xFF34D399)
private val WsBlue = Color(0xFF60A5FA)
private val WsGrey = Color(0xFF94A3B8)
private val WsRed = Color(0xFFFF6B6B)

private fun gb(bytes: Long): String = "%.1f".format(bytes / 1_073_741_824.0)

/**
 * Windscribe account: sign in (with the slider puzzle and 2FA when Windscribe asks), create an
 * account on windscribe.com, see the plan and this month's data, sign out.
 */
@Composable
fun WindscribeAccountDialog(
    visible: Boolean,
    language: AppLanguage,
    onSignedIn: () -> Unit,
    onSignedOut: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val fa = language == AppLanguage.FA
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val info by WindscribeAccount.info.collectAsState()
    val signedIn = remember(info) { info != null || WindscribeAccount.isSignedIn(context) }
    val account = info ?: WindscribeAccount.current(context)

    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var askCode by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var puzzle by remember { mutableStateOf<WindscribeApi.Puzzle?>(null) }
    var token by remember { mutableStateOf<String?>(null) }

    fun explain(e: Throwable): String {
        val m = e.message.orEmpty()
        return when {
            e is WindscribeApi.ApiException && e.code == -1 ->
                if (fa) "به Windscribe وصل نشد. اینترنت را چک کنید یا اول با روش دیگری (مثلاً موزیلا) وصل شوید."
                else "Couldn't reach Windscribe. Check the internet, or connect with another method first."
            e is WindscribeApi.ApiException && e.code == 707 ->
                if (fa) "Windscribe چند دقیقه صبر می‌خواهد (تلاش زیاد). کمی بعد دوباره امتحان کنید." else "Windscribe asks you to wait a few minutes (too many tries). Try again shortly."
            m.contains("password", true) || m.contains("username", true) || m.contains("credentials", true) ->
                if (fa) "نام کاربری یا رمز درست نیست." else "Wrong username or password."
            else -> (if (fa) "Windscribe: " else "Windscribe: ") + m.take(160)
        }
    }

    fun finish(a: WindscribeApi.Account) {
        WindscribeAccount.save(context.applicationContext, a)
        pass = ""
        code = ""
        askCode = false
        puzzle = null
        token = null
        onSignedIn()
    }

    fun submit(px: Int? = null, tx: List<Int> = emptyList(), ty: List<Int> = emptyList()) {
        if (user.isBlank() || pass.isBlank()) {
            error = if (fa) "نام کاربری و رمز را وارد کنید." else "Enter your username and password."
            return
        }
        busy = true
        error = ""
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching<Any> {
                    // A puzzle answer goes with the token it came with; otherwise ask for a token first.
                    if (px == null) {
                        val step = WindscribeAccount.api.startLogin(user.trim(), pass)
                        token = step.token
                        if (step.puzzle != null) return@runCatching step.puzzle
                    }
                    WindscribeAccount.api.signIn(user.trim(), pass, token, code.takeIf { askCode }, px, tx, ty)
                }
            }
            busy = false
            result.onSuccess { r ->
                when (r) {
                    is WindscribeApi.Puzzle -> puzzle = r
                    is WindscribeApi.Account -> finish(r)
                }
            }.onFailure { e ->
                when {
                    WindscribeApi.needsTwoFactor(e) -> {
                        askCode = true
                        error = if (fa) "کد دومرحله‌ای (2FA) را وارد کنید و دوباره «ورود» را بزنید." else "Enter your 2FA code and tap Sign in again."
                    }
                    WindscribeApi.needsPuzzle(e) && px != null -> error = if (fa) "پازل درست جا نیفتاد؛ دوباره امتحان کنید." else "The puzzle didn't fit; try again."
                    else -> error = explain(e)
                }
            }
        }
    }

    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF111827))
                .border(0.8.dp, WsBlue.copy(alpha = 0.35f), RoundedCornerShape(22.dp))
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MethodBadge("windscribe", size = 34.dp)
                Text(if (fa) "حساب Windscribe" else "Windscribe account", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }

            val pz = puzzle
            if (signedIn && account != null && pz == null) {
                Text(account.username.ifBlank { "—" }, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    if (account.premium) (if (fa) "اشتراک Pro: حجم نامحدود" else "Pro: unlimited data")
                    else (if (fa) "رایگان" else "Free"),
                    color = if (account.premium) WsGreen else WsGrey, fontSize = 12.sp,
                )
                if (!account.premium && account.maxBytes > 0) {
                    val frac = (account.usedBytes.toFloat() / account.maxBytes).coerceIn(0f, 1f)
                    LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth(), color = if (frac > 0.9f) WsRed else WsBlue, trackColor = Color.White.copy(alpha = 0.1f))
                    Text(
                        if (fa) "مصرف این ماه: ${gb(account.usedBytes)} از ${gb(account.maxBytes)} گیگ" else "This month: ${gb(account.usedBytes)} of ${gb(account.maxBytes)} GB",
                        color = WsGrey, fontSize = 12.sp,
                    )
                }
                if (error.isNotBlank()) Text(error, color = WsRed, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    DialogPill(if (fa) "خروج از حساب" else "Sign out", WsRed, !busy, Modifier.weight(1f)) {
                        busy = true
                        scope.launch {
                            withContext(Dispatchers.IO) { runCatching { WindscribeAccount.signOut(context.applicationContext) } }
                            busy = false
                            onSignedOut()
                        }
                    }
                    DialogPill(if (fa) "بستن" else "Close", WsGrey, !busy, Modifier.weight(1f), onDismiss)
                }
            } else if (pz != null) {
                Text(if (fa) "تکهٔ پازل را بکشید و در جای خالی بگذارید." else "Drag the piece into the gap.", color = WsGrey, fontSize = 12.5.sp)
                PuzzleBoard(pz, enabled = !busy) { x, tx, ty -> submit(x, tx, ty) }
                if (busy) CircularProgressIndicator(color = WsBlue, strokeWidth = 2.dp, modifier = Modifier.size(22.dp).align(Alignment.CenterHorizontally))
                if (error.isNotBlank()) Text(error, color = WsRed, fontSize = 12.sp)
                DialogPill(if (fa) "انصراف" else "Cancel", WsGrey, !busy, Modifier.fillMaxWidth()) { puzzle = null; token = null }
            } else {
                Text(
                    if (fa) "با حساب Windscribe خودتان وارد شوید. حساب رایگان ماهی ۱۰ گیگ (با ایمیل تأییدشده) در ۱۰ کشور دارد. رمز شما ذخیره نمی‌شود."
                    else "Sign in with your own Windscribe account. Free accounts get 10 GB a month (with a confirmed email) in 10 countries. Your password isn't stored.",
                    color = WsGrey, fontSize = 12.sp,
                )
                WsField(user, if (fa) "نام کاربری" else "Username", enabled = !busy) { user = it; error = "" }
                WsField(pass, if (fa) "رمز عبور" else "Password", enabled = !busy, password = true) { pass = it; error = "" }
                if (askCode) WsField(code, if (fa) "کد 2FA" else "2FA code", enabled = !busy, number = true) { code = it.filter(Char::isDigit).take(8) }
                if (error.isNotBlank()) Text(error, color = WsRed, fontSize = 12.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    DialogPill(if (fa) "انصراف" else "Cancel", WsGrey, !busy, Modifier.weight(1f), onDismiss)
                    if (busy) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = WsBlue, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                        }
                    } else {
                        DialogPill(if (fa) "ورود" else "Sign in", WsGreen, true, Modifier.weight(1f)) { submit() }
                    }
                }
                DialogPill(if (fa) "حساب ندارید؟ ثبت‌نام در Windscribe" else "No account? Sign up at Windscribe", WsBlue, !busy, Modifier.fillMaxWidth()) {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(WindscribeApi.SIGNUP_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                Text(
                    if (fa) "ثبت‌نام در سایت Windscribe باز می‌شود؛ اگر باز نشد اول با موزیلا یا روش دیگری وصل شوید. بعد از ثبت‌نام، ایمیل را تأیید کنید تا ۱۰ گیگ بگیرید."
                    else "Opens windscribe.com; if it doesn't load, connect with another method first. Confirm your email afterwards to get 10 GB.",
                    color = WsGrey.copy(alpha = 0.8f), fontSize = 11.sp,
                )
            }
        }
    }
}

@Composable
private fun WsField(value: String, hint: String, enabled: Boolean, password: Boolean = false, number: Boolean = false, onChange: (String) -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .border(0.8.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 11.dp),
    ) {
        if (value.isEmpty()) Text(hint, color = WsGrey.copy(alpha = 0.7f), fontSize = 13.sp)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            enabled = enabled,
            singleLine = true,
            textStyle = TextStyle(color = Color.White, fontSize = 13.sp, textDirection = TextDirection.Ltr),
            cursorBrush = SolidColor(WsBlue),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = when {
                    password -> KeyboardType.Password
                    number -> KeyboardType.Number
                    else -> KeyboardType.Email
                },
                autoCorrectEnabled = false,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Windscribe's slider puzzle, drawn in its own 221-unit-wide space. The person drags; nothing
 * is solved automatically. On release: the drop point in the picture's pixels and the drag
 * trail in board units, as Windscribe's extension sends them.
 */
@Composable
private fun PuzzleBoard(p: WindscribeApi.Puzzle, enabled: Boolean, onDrop: (Int, List<Int>, List<Int>) -> Unit) {
    val bg: ImageBitmap? = remember(p) { decode(p.backgroundB64) }
    val piece: ImageBitmap? = remember(p) { decode(p.pieceB64) }
    if (bg == null || piece == null) {
        Text("Puzzle image error", color = WsRed, fontSize = 12.sp)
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
        val top = p.top * scale
        drawImage(
            piece,
            dstOffset = IntOffset((x * u).roundToInt(), (top * u).roundToInt()),
            dstSize = IntSize((pieceW * u).roundToInt(), (pieceH * u).roundToInt()),
        )
        val trackTop = (boardH + 8f) * u
        drawRoundRect(Color.White.copy(alpha = 0.10f), topLeft = Offset(0f, trackTop), size = Size(size.width, trackH * u), cornerRadius = androidx.compose.ui.geometry.CornerRadius(trackH * u / 2))
        drawCircle(WsBlue, radius = trackH * u / 2, center = Offset((x + pieceW / 2) * u, trackTop + trackH * u / 2))
    }
}

private const val UNITS = 221f

private fun decode(b64: String): ImageBitmap? = runCatching {
    val clean = b64.substringAfter("base64,")
    val bytes = android.util.Base64.decode(clean, android.util.Base64.DEFAULT)
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()
