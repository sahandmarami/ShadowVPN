package io.aimobix.vpn.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.aimobix.vpn.data.AppUpdater
import io.aimobix.vpn.model.AppLanguage
import kotlinx.coroutines.launch

private val UpdateGreen = Color(0xFF34D399)
private val UpdateBlue = Color(0xFF60A5FA)
private val UpdateGrey = Color(0xFF94A3B8)
private val UpdateRed = Color(0xFFFF6B6B)

private fun mb(bytes: Long) = if (bytes > 0) "%.0f MB".format(bytes / 1_048_576.0) else ""

private fun failText(msg: String, fa: Boolean): String = when (msg) {
    "checksum" -> if (fa) "فایل دانلودشده سالم نبود؛ دوباره امتحان کنید." else "The download was corrupted; try again."
    "no_apk" -> if (fa) "فایل اندروید در نسخهٔ جدید پیدا نشد." else "No Android file in the new release."
    else -> if (fa) "به گیت‌هاب وصل نشد. اول VPN را وصل کنید و دوباره بزنید." else "Couldn't reach GitHub. Connect the VPN first and try again."
}

/** Settings card: current version, whether an update exists, and one button that does the rest. */
@Composable
fun AppUpdateCard(language: AppLanguage, modifier: Modifier = Modifier) {
    val fa = language == AppLanguage.FA
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by AppUpdater.state.collectAsState()
    LaunchedEffect(Unit) { if (state is AppUpdater.State.Idle) AppUpdater.check() }

    val (status, color) = when (val s = state) {
        AppUpdater.State.Idle, AppUpdater.State.Checking -> (if (fa) "در حال بررسی به‌روزرسانی…" else "Checking for updates…") to UpdateGrey
        AppUpdater.State.UpToDate -> (if (fa) "آخرین نسخه را دارید ✓" else "You have the latest version ✓") to UpdateGreen
        is AppUpdater.State.Available -> (if (fa) "نسخهٔ جدید ${s.version} آمده ${mb(s.sizeBytes)}" else "New version ${s.version} is out ${mb(s.sizeBytes)}").trim() to UpdateBlue
        is AppUpdater.State.Downloading -> (if (fa) "در حال دانلود ${s.version}… ${s.percent}٪" else "Downloading ${s.version}… ${s.percent}%") to UpdateBlue
        is AppUpdater.State.Ready -> (if (fa) "نسخهٔ ${s.version} آماده نصب است" else "Version ${s.version} is ready to install") to UpdateGreen
        is AppUpdater.State.Failed -> failText(s.message, fa) to UpdateRed
    }
    val button: Pair<String, () -> Unit>? = when (state) {
        AppUpdater.State.Idle, AppUpdater.State.Checking, is AppUpdater.State.Downloading -> null
        AppUpdater.State.UpToDate, is AppUpdater.State.Failed ->
            (if (fa) "بررسی دوباره" else "Check again") to { scope.launch { AppUpdater.check() }; Unit }
        is AppUpdater.State.Available ->
            (if (fa) "دانلود و نصب" else "Download & install") to {
                scope.launch { if (AppUpdater.download(context) is AppUpdater.State.Ready) AppUpdater.install(context) }; Unit
            }
        is AppUpdater.State.Ready -> (if (fa) "نصب" else "Install") to { AppUpdater.install(context); Unit }
    }

    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .border(0.9.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(24.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(if (fa) "به‌روزرسانی" else "Updates", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(
            (if (fa) "نسخهٔ نصب‌شده: " else "Installed: ") + AppUpdater.currentVersion,
            color = UpdateGrey, fontSize = 12.sp,
        )
        Text(status, color = color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        val s = state
        if (s is AppUpdater.State.Downloading) {
            LinearProgressIndicator(progress = { s.percent / 100f }, modifier = Modifier.fillMaxWidth(), color = UpdateBlue)
        }
        if (s is AppUpdater.State.Ready && !AppUpdater.canInstall(context)) {
            Text(
                if (fa) "اندروید یک بار اجازهٔ «نصب برنامه‌های ناشناس» برای Shadow VPN می‌خواهد؛ روشنش کنید و برگردید و «نصب» را بزنید."
                else "Android asks once to allow “Install unknown apps” for Shadow VPN; turn it on, come back and tap Install.",
                color = UpdateGrey, fontSize = 11.sp,
            )
        }
        if (button != null) {
            DialogPill(button.first, if (state is AppUpdater.State.Failed || state == AppUpdater.State.UpToDate) UpdateGrey else UpdateGreen, true, Modifier.fillMaxWidth(), button.second)
        }
    }
}

/** Shown once per app run when the launch check finds a newer version. */
@Composable
fun AppUpdateDialog(language: AppLanguage) {
    val fa = language == AppLanguage.FA
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by AppUpdater.state.collectAsState()
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (AppUpdater.state.value is AppUpdater.State.Idle) AppUpdater.check()
    }
    LaunchedEffect(state) {
        if (state is AppUpdater.State.Available && !AppUpdater.promptShown) {
            AppUpdater.promptShown = true
            open = true
        }
    }
    if (!open) return
    val s = state
    Dialog(onDismissRequest = { if (s !is AppUpdater.State.Downloading) open = false }) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xFF141826))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val version = when (s) {
                is AppUpdater.State.Available -> s.version
                is AppUpdater.State.Downloading -> s.version
                is AppUpdater.State.Ready -> s.version
                else -> ""
            }
            Text(if (fa) "نسخهٔ جدید $version آمده" else "Version $version is out", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text((if (fa) "نسخهٔ شما: " else "You have: ") + AppUpdater.currentVersion, color = UpdateGrey, fontSize = 12.sp)
            if (s is AppUpdater.State.Available && s.notes.isNotBlank()) {
                Text(
                    s.notes,
                    color = Color.LightGray, fontSize = 12.sp,
                    modifier = Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()),
                )
            }
            when (s) {
                is AppUpdater.State.Downloading -> {
                    Text((if (fa) "در حال دانلود… " else "Downloading… ") + "${s.percent}" + (if (fa) "٪" else "%"), color = UpdateBlue, fontSize = 13.sp)
                    LinearProgressIndicator(progress = { s.percent / 100f }, modifier = Modifier.fillMaxWidth(), color = UpdateBlue)
                }
                is AppUpdater.State.Failed -> Text(failText(s.message, fa), color = UpdateRed, fontSize = 12.sp)
                else -> Unit
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                if (s !is AppUpdater.State.Downloading) {
                    DialogPill(if (fa) "بعداً" else "Later", UpdateGrey, true, Modifier.weight(1f)) { open = false }
                }
                when (s) {
                    is AppUpdater.State.Available -> DialogPill(if (fa) "آپدیت" else "Update", UpdateGreen, true, Modifier.weight(1f)) {
                        scope.launch { if (AppUpdater.download(context) is AppUpdater.State.Ready) { AppUpdater.install(context); open = false } }
                    }
                    is AppUpdater.State.Ready -> DialogPill(if (fa) "نصب" else "Install", UpdateGreen, true, Modifier.weight(1f)) {
                        if (AppUpdater.install(context)) open = false
                    }
                    is AppUpdater.State.Failed -> DialogPill(if (fa) "دوباره" else "Retry", UpdateGreen, true, Modifier.weight(1f)) {
                        scope.launch { AppUpdater.check() }
                    }
                    else -> Unit
                }
            }
        }
    }
}
