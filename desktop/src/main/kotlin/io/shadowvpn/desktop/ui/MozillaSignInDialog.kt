package io.shadowvpn.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.shadowvpn.desktop.engine.MozillaCore
import io.shadowvpn.desktop.theme.ShadowStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Base64

private val Gold = Color(0xFFF5C451)
private val Green = Color(0xFF34D399)
private val Red = Color(0xFFFF6B6B)
private val Blue = Color(0xFF60A5FA)

/**
 * Firefox Account sign-in through the core's interactive /api/signin flow. Ported from the
 * Android MozillaSignInDialog including its v1.0.1 fixes: poll for the whole sign-in, ignore the
 * stale snapshot the POST reply can carry, show "checking" until the real next step, and treat a
 * new account appearing in /api/accounts as success. The password is never stored.
 */
@Composable
fun MozillaSignInDialog(
    visible: Boolean,
    fa: Boolean,
    onSignedIn: () -> Unit,
    onDismiss: () -> Unit,
    openUrl: (String) -> Unit,
) {
    if (!visible) return
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var signIn by remember { mutableStateOf<MozillaCore.SignInState?>(null) }
    var answerText by remember { mutableStateOf("") }
    var lastError by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var submittedStep by remember { mutableStateOf("") }
    var submittedCaptcha by remember { mutableStateOf("") }
    var submittedError by remember { mutableStateOf("") }
    var submittedAt by remember { mutableStateOf(0L) }
    var baselineIds by remember { mutableStateOf<Set<String>?>(null) }
    var finished by remember { mutableStateOf(false) }

    val rateLimited = if (fa) "موزیلا موقتاً تلاش‌ها را محدود کرده؛ کمی بعد دوباره امتحان کنید" else "Mozilla is temporarily limiting attempts; try again a bit later"

    fun succeed() {
        if (finished) return
        finished = true
        busy = false
        onSignedIn()
    }

    suspend fun accountAppeared(s: MozillaCore.SignInState?): Boolean {
        val rows = runCatching { MozillaCore.accounts() }.getOrNull() ?: return false
        val base = baselineIds ?: return false
        if (s != null && s.accountId.isNotBlank() && rows.any { it.id == s.accountId }) return true
        val wanted = email.trim()
        return rows.any { row -> row.id !in base && (wanted.isEmpty() || row.email.equals(wanted, ignoreCase = true) || row.email.isBlank()) }
    }

    LaunchedEffect(signIn?.id) {
        val id = signIn?.id ?: return@LaunchedEffect
        if (id.isEmpty()) return@LaunchedEffect
        var fails = 0
        var tick = 0
        while (!finished) {
            delay(1200)
            tick++
            val cur = signIn ?: break
            if (cur.id != id) break
            val r = runCatching { MozillaCore.signInPoll(id) }.getOrNull()
            if (r == null) {
                fails++
                if (fails >= 3) {
                    if (accountAppeared(cur)) { succeed(); break }
                    lastError = if (fa) "ارتباط با هسته قطع شد؛ دوباره تلاش کنید" else "Core unreachable — try again"
                    busy = false
                    break
                }
                continue
            }
            fails = 0
            val stale = submittedAt > 0 && System.currentTimeMillis() - submittedAt < 4000 &&
                r.step == submittedStep && r.captcha == submittedCaptcha && r.error == submittedError
            if (stale) continue
            if (r.isDone) { signIn = r; succeed(); break }
            if (r.isFailed) {
                if (accountAppeared(r)) { succeed(); break }
                signIn = r
                busy = false
                break
            }
            if (r.needsAnswer && submittedAt > 0) {
                notice = if (r.step == "need_captcha" && submittedStep == "need_captcha" && r.captcha != submittedCaptcha) {
                    if (fa) "پاسخ پذیرفته نشد؛ تصویر جدید را وارد کنید" else "Answer not accepted — type the new image"
                } else ""
                submittedAt = 0L
                answerText = ""
            }
            if (r != cur) signIn = r
            if (!r.isRunning || r.needsAnswer) busy = false
            if (tick % 3 == 0 && accountAppeared(r)) { succeed(); break }
        }
    }

    fun stepText(s: MozillaCore.SignInState): String = when (s.step) {
        "working" -> if (fa) "در حال تماس با موزیلا…" else "Contacting Mozilla…"
        "need_email_code" -> if (fa) "کد تأیید ارسال‌شده به ایمیل را وارد کنید" else "Enter the code sent to your email"
        "need_totp" -> if (fa) "کد دو مرحله‌ای از اپلیکیشن Authenticator را وارد کنید" else "Enter the two-factor code from your authenticator app"
        "need_unblock_code" -> if (fa) "کد رفع انسداد (unblock) ارسال‌شده به ایمیل را وارد کنید" else "Enter the unblock code from your email"
        "need_captcha" -> if (fa) "چالش امنیتی موزیلا را حل کنید" else "Solve Mozilla's security challenge"
        "need_email_link" -> if (fa) "لینک تأیید ارسال‌شده به ایمیل را باز کنید" else "Open the confirmation link in your email"
        else -> s.message
    }

    fun mappedError(s: MozillaCore.SignInState): String = when (s.errorCode) {
        "wrong_password" -> if (fa) "رمز عبور اشتباه است — دوباره وارد کنید" else "Wrong password — try again"
        "no_account" -> if (fa) "چنین ایمیلی در موزیلا ثبت‌نام نیست" else "No Mozilla account has this email"
        "no_password" -> if (fa) "این حساب رمز ندارد (ورود با گوگل/اپل) — در سایت موزیلا برایش رمز بگذارید" else "This account has no password (Google/Apple sign-in) — set one on Mozilla's site"
        "too_many_attempts", "blocked" -> rateLimited
        "unblock_code_rejected" -> if (fa) "کد رفع انسداد اشتباه بود" else "The unblock code was wrong"
        "wrong_code" -> if (fa) "کد تأیید اشتباه است" else "The verification code is wrong"
        "wrong_totp" -> if (fa) "کد دو مرحله‌ای اشتباه است" else "The two-factor code is wrong"
        "too_many_codes" -> if (fa) "کدهای اشتباه زیاد شد — ورود را دوباره شروع کنید" else "Too many wrong codes — start the sign-in again"
        "timed_out" -> if (fa) "مهلت ورود تمام شد — دوباره تلاش کنید" else "The sign-in timed out — try again"
        "network" -> if (fa) "دسترسی به موزیلا ممکن نشد" else "Mozilla could not be reached"
        "dns" -> if (fa) "DNS جواب نداد" else "DNS failed"
        "token_blocked" -> if (fa) "موزیلا درخواست نهایی را رد کرد" else "Mozilla refused the final request"
        else -> {
            val e = s.error.lowercase()
            when {
                "rounds" in e || "429" in e || "too many" in e || "rate limit" in e -> rateLimited
                "deadline exceeded" in e -> if (fa) "مهلت حل چالش تمام شد — دوباره شروع کنید و سریع‌تر (کمتر از یک دقیقه) وارد کنید"
                else "The challenge timed out — start again and answer within a minute"
                else -> s.error.ifBlank { s.step }
            }
        }
    }

    @Composable
    fun Field(value: String, onChange: (String) -> Unit, hint: String, secret: Boolean = false, ltr: Boolean = true) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color.White.copy(alpha = 0.07f))
                .border(0.7.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (value.isEmpty()) Text(hint, color = ShadowStyle.TextMuted, fontSize = 13.sp)
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                textStyle = TextStyle(
                    color = ShadowStyle.TextPrimary,
                    fontSize = 14.sp,
                    fontFamily = Res.Vazirmatn,
                    textDirection = if (ltr) TextDirection.Ltr else TextDirection.Content,
                ),
                cursorBrush = SolidColor(Gold),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.6f))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .padding(18.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xFF141826))
                .border(0.9.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(20.dp))
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (fa) "ورود / ثبت‌نام موزیلا" else "Mozilla sign in / sign up",
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = Gold,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            val st = signIn
            if (st == null) {
                Text(
                    text = if (fa) "با ایمیل و رمز حساب فایرفاکس وارد شوید. رمز هرگز ذخیره نمی‌شود؛ اگر کد یا چالش امنیتی خواست، همین‌جا می‌پرسیم."
                    else "Sign in with your Firefox Account email and password. The password is never stored; codes and challenges are asked right here.",
                    fontSize = 11.5.sp,
                    color = ShadowStyle.TextSecondary,
                )
                Field(email, { email = it }, if (fa) "ایمیل" else "Email")
                Field(password, { password = it }, if (fa) "رمز عبور" else "Password", secret = true)
                ActionPill(
                    label = if (busy) (if (fa) "در حال تماس با موزیلا…" else "Contacting Mozilla…") else (if (fa) "ورود" else "Sign in"),
                    color = Green,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (busy) return@ActionPill
                    if (email.isBlank() || password.isEmpty()) {
                        lastError = if (fa) "ایمیل و رمز را وارد کنید" else "Enter the email and password"
                        return@ActionPill
                    }
                    busy = true
                    scope.launch {
                        lastError = ""
                        notice = ""
                        submittedAt = 0L
                        finished = false
                        if (!MozillaCore.ensureStarted()) {
                            lastError = (if (fa) "هستهٔ موزیلا اجرا نشد: " else "The Mozilla core did not start: ") + MozillaCore.lastStartError
                            busy = false
                            return@launch
                        }
                        baselineIds = runCatching { MozillaCore.accounts().map { it.id }.toSet() }.getOrNull()
                        runCatching { MozillaCore.signInStart(email.trim(), password) }
                            .onSuccess { signIn = it; answerText = "" }
                            .onFailure { lastError = it.message.orEmpty() }
                        busy = false
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionPill(if (fa) "ساخت حساب جدید" else "Create account", Blue, Modifier.weight(1f)) {
                        openUrl("https://accounts.firefox.com/signup")
                    }
                    ActionPill(if (fa) "انصراف" else "Cancel", Red, Modifier.weight(1f), onClick = onDismiss)
                }
            } else {
                if (st.message.isNotBlank() || st.step.isNotBlank()) {
                    Text(text = stepText(st), fontSize = 11.5.sp, color = ShadowStyle.TextSecondary, maxLines = 4)
                }
                if (st.step == "working" && busy) {
                    Text(if (fa) "در حال بررسی پاسخ… لطفاً صبر کنید" else "Checking… please wait", fontSize = 11.sp, color = Gold)
                }
                if (st.needsAnswer && (st.errorCode.isNotBlank() || st.error.isNotBlank())) {
                    Text(mappedError(st), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Red, maxLines = 4)
                }
                if (st.needsAnswer && notice.isNotBlank()) {
                    Text(notice, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Red)
                }
                if (st.needsAnswer) {
                    if (st.step == "need_captcha") {
                        Text(
                            if (fa) "حروف تصویر را دقیقاً همان‌طور که می‌بینید (کمتر از یک دقیقه) وارد کنید" else "Type the characters exactly as shown (within a minute)",
                            fontSize = 10.5.sp, color = ShadowStyle.TextSecondary,
                        )
                        val captchaBitmap = remember(st.captcha) {
                            runCatching {
                                val parts = st.captcha.split(',', limit = 2)
                                require(parts.size == 2 && parts[0].startsWith("data:image/") && parts[0].endsWith(";base64"))
                                require(parts[1].length <= 1_400_000)
                                Res.decode(Base64.getMimeDecoder().decode(parts[1]))
                            }.getOrNull()
                        }
                        if (captchaBitmap != null) {
                            Image(
                                bitmap = captchaBitmap,
                                contentDescription = if (fa) "تصویر امنیتی موزیلا" else "Mozilla CAPTCHA image",
                                modifier = Modifier.fillMaxWidth().height(110.dp).background(Color.White),
                            )
                        } else {
                            Text(if (fa) "تصویر قابل نمایش نیست؛ ورود را دوباره شروع کنید" else "Image unavailable; start the sign-in again", color = Red, fontSize = 11.sp)
                        }
                    }
                    if (st.step != "need_email_link") {
                        Text(if (fa) "کد / چالش موزیلا:" else "Mozilla challenge:", fontSize = 11.5.sp, color = Gold)
                        Field(answerText, { answerText = it }, if (fa) "پاسخ" else "Answer")
                    }
                    ActionPill(
                        label = when {
                            busy -> if (fa) "در حال ارسال…" else "Submitting…"
                            st.step == "need_email_link" -> if (fa) "لینک را باز کردم، ادامه" else "I opened the link — continue"
                            else -> if (fa) "ارسال پاسخ" else "Submit"
                        },
                        color = if (busy) ShadowStyle.TextSecondary else Gold,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (busy) return@ActionPill
                        val value = answerText.trim()
                        if (value.isEmpty() && st.step != "need_email_link") {
                            notice = if (fa) "پاسخ را وارد کنید" else "Enter the answer"
                            return@ActionPill
                        }
                        busy = true
                        notice = ""
                        lastError = ""
                        scope.launch {
                            val id = st.id
                            submittedStep = st.step
                            submittedCaptcha = st.captcha
                            submittedError = st.error
                            submittedAt = System.currentTimeMillis()
                            val res = runCatching { MozillaCore.signInAnswer(id, value) }
                            if (res.isFailure) {
                                submittedAt = 0L
                                if (accountAppeared(st)) { succeed(); return@launch }
                                val fresh = runCatching { MozillaCore.signInPoll(id) }.getOrNull()
                                when {
                                    fresh == null -> { lastError = res.exceptionOrNull()?.message.orEmpty(); busy = false }
                                    fresh.isDone -> { signIn = fresh; succeed() }
                                    else -> { signIn = fresh; busy = fresh.step == "working" }
                                }
                                return@launch
                            }
                            signIn = st.copy(step = "working", message = "", captcha = "", error = "", errorCode = "")
                        }
                    }
                }
                if (st.isDone) {
                    Text(if (fa) "حساب اضافه شد ✓" else "Account added ✓", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = Green,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                }
                if (st.isFailed) {
                    Text(mappedError(st), fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Red, maxLines = 4)
                    if (st.error.isNotBlank() && mappedError(st) != st.error) {
                        Text(st.error, fontSize = 10.sp, color = ShadowStyle.TextSecondary, maxLines = 2)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when {
                        st.isDone -> ActionPill(if (fa) "ادامه" else "Continue", Green, Modifier.weight(1f), onClick = onSignedIn)
                        st.isFailed -> {
                            ActionPill(if (fa) "تلاش دوباره" else "Try again", Gold, Modifier.weight(1f)) {
                                signIn = null; lastError = ""; notice = ""; submittedAt = 0L; busy = false
                            }
                            ActionPill(if (fa) "انصراف" else "Cancel", Red, Modifier.weight(1f), onClick = onDismiss)
                        }
                        else -> ActionPill(if (fa) "انصراف" else "Cancel", Red, Modifier.fillMaxWidth()) {
                            val id = st.id
                            scope.launch {
                                if (id.isNotEmpty()) MozillaCore.signInCancel(id)
                                signIn = null
                                onDismiss()
                            }
                        }
                    }
                }
            }
            if (lastError.isNotBlank()) Text(lastError, fontSize = 11.sp, color = Red, maxLines = 4)
            Spacer(Modifier.height(2.dp))
        }
    }
}
