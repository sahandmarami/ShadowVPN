package io.shadowvpn.desktop.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.shadowvpn.desktop.engine.AppUpdater
import io.shadowvpn.desktop.theme.ShadowStyle
import kotlinx.coroutines.launch

private fun mb(b: Long) = if (b > 0) "%.0f MB".format(b / 1_048_576.0) else ""

private fun failText(m: String, fa: Boolean) = when (m) {
    "checksum" -> if (fa) "فایل دانلودشده سالم نبود؛ دوباره امتحان کنید." else "The download was corrupted; try again."
    "no_setup" -> if (fa) "فایل ویندوز در نسخهٔ جدید پیدا نشد." else "No Windows installer in the new release."
    else -> if (fa) "به گیت‌هاب وصل نشد. اول VPN را وصل کنید و دوباره بزنید." else "Couldn't reach GitHub. Connect the VPN first and try again."
}

/** The update block: shared by Settings and the sheet the launch check opens. */
@Composable
fun UpdateBlock(fa: Boolean, onQuitForUpdate: () -> Unit, showNotes: Boolean = false) {
    val scope = rememberCoroutineScope()
    val s = AppUpdater.state
    Text((if (fa) "نسخهٔ نصب‌شده: " else "Installed: ") + APP_VERSION, color = ShadowStyle.TextSecondary, fontSize = 12.sp)
    val (status, color) = when (s) {
        AppUpdater.State.Idle, AppUpdater.State.Checking -> (if (fa) "در حال بررسی به‌روزرسانی…" else "Checking for updates…") to ShadowStyle.TextMuted
        AppUpdater.State.UpToDate -> (if (fa) "آخرین نسخه را دارید ✓" else "You have the latest version ✓") to ShadowStyle.Online
        is AppUpdater.State.Available -> (if (fa) "نسخهٔ جدید ${s.version} آمده ${mb(s.size)}" else "New version ${s.version} is out ${mb(s.size)}").trim() to ShadowStyle.accent1
        is AppUpdater.State.Downloading -> (if (fa) "در حال دانلود ${s.version}… ${s.percent}٪" else "Downloading ${s.version}… ${s.percent}%") to ShadowStyle.accent1
        is AppUpdater.State.Ready -> (if (fa) "نسخهٔ ${s.version} دانلود شد" else "Version ${s.version} is downloaded") to ShadowStyle.Online
        is AppUpdater.State.Failed -> failText(s.message, fa) to ShadowStyle.Error
    }
    Text(status, color = color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
    if (showNotes && s is AppUpdater.State.Available && s.notes.isNotBlank()) {
        Text(
            s.notes, color = ShadowStyle.TextSecondary, fontSize = 11.5.sp,
            modifier = Modifier.padding(top = 6.dp).heightIn(max = 200.dp).verticalScroll(rememberScrollState()),
        )
    }
    if (s is AppUpdater.State.Downloading) {
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(progress = { s.percent / 100f }, modifier = Modifier.fillMaxWidth(), color = ShadowStyle.accent1, trackColor = Color.White.copy(alpha = 0.1f))
    }
    Spacer(Modifier.height(8.dp))
    when (s) {
        AppUpdater.State.UpToDate, is AppUpdater.State.Failed ->
            ActionPill(if (fa) "بررسی دوباره" else "Check again", ShadowStyle.accent2, Modifier.fillMaxWidth()) { scope.launch { AppUpdater.check() } }
        is AppUpdater.State.Available ->
            ActionPill(if (fa) "دانلود و نصب" else "Download & install", ShadowStyle.Online, Modifier.fillMaxWidth()) {
                scope.launch {
                    if (AppUpdater.download() is AppUpdater.State.Ready && AppUpdater.launchInstaller()) onQuitForUpdate()
                }
            }
        is AppUpdater.State.Ready ->
            ActionPill(if (fa) "نصب و بستن برنامه" else "Install and close the app", ShadowStyle.Online, Modifier.fillMaxWidth()) {
                if (AppUpdater.launchInstaller()) onQuitForUpdate()
            }
        else -> Unit
    }
    if (s is AppUpdater.State.Available || s is AppUpdater.State.Ready) {
        Text(
            if (fa) "برنامه بسته می‌شود و نصب‌کننده نسخهٔ جدید را جایگزین می‌کند؛ تنظیمات و حساب‌ها می‌مانند."
            else "The app closes and the installer replaces it; your settings and accounts stay.",
            color = ShadowStyle.TextMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** Opened once per run when the launch check finds a newer version. */
@Composable
fun UpdateSheet(visible: Boolean, fa: Boolean, onDismiss: () -> Unit, onQuitForUpdate: () -> Unit) {
    ShadowSheet(visible, onDismiss, if (fa) "نسخهٔ جدید آمده" else "A new version is out") {
        UpdateBlock(fa, onQuitForUpdate, showNotes = true)
    }
}
