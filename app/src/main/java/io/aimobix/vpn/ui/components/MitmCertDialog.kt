package io.aimobix.vpn.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.aimobix.vpn.engine.mitm.MitmCa
import io.aimobix.vpn.model.AppLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * MITM certificate: explains why the method needs it, saves it to Downloads and opens the
 * Security settings, and shows when Android reports it installed.
 */
@Composable
fun MitmCertDialog(
    visible: Boolean,
    language: AppLanguage,
    onInstalledChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val isFa = language == AppLanguage.FA
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var installed by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    // Re-checked while the dialog is open, so it turns green after the user comes back.
    LaunchedEffect(Unit) {
        while (true) {
            val now = withContext(Dispatchers.IO) { MitmCa.isInstalled(context.applicationContext) }
            if (now != installed) {
                installed = now
                onInstalledChange(now)
            }
            delay(1500)
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xFF141826))
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                if (isFa) "گواهی MITM" else "MITM certificate",
                color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold,
            )
            Text(
                if (installed) {
                    if (isFa) "✓ گواهی روی گوشی نصب است." else "✓ The certificate is installed."
                } else {
                    if (isFa) "هنوز نصب نشده." else "Not installed yet."
                },
                color = if (installed) Color(0xFF5EE6A8) else Color(0xFFFFC56B),
                fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            )
            Text(
                if (isFa) {
                    "روش MITM بدون سرور، سایت‌های بزرگ (گوگل، یوتیوب، اینستاگرام، X و…) را از راه CDN خودشان باز می‌کند. برای این کار گوشی باید یک گواهی را که همین برنامه روی همین گوشی ساخته قبول کند؛ کلید آن از گوشی بیرون نمی‌رود.\n\n" +
                        "۱. «ذخیره و باز کردن تنظیمات» را بزنید؛ فایل ShadowVPN-MITM-CA.crt در پوشهٔ Download ذخیره می‌شود.\n" +
                        "۲. در تنظیمات: امنیت ← تنظیمات بیشتر ← رمزگذاری و اعتبارنامه‌ها ← نصب گواهی ← «گواهی CA» (اسم منو در گوشی‌ها کمی فرق دارد؛ در جستجوی تنظیمات «CA» را بزنید).\n" +
                        "۳. فایل را از Download انتخاب کنید و به این صفحه برگردید.\n\n" +
                        "در کروم کار می‌کند. برنامه‌هایی مثل یوتیوب و اینستاگرام گواهی کاربر را قبول نمی‌کنند؛ آن‌ها را در مرورگر باز کنید."
                } else {
                    "MITM opens the big sites (Google, YouTube, Instagram, X…) through their own CDNs, with no server. For that your phone must trust a certificate this app made on this phone; its key never leaves the phone.\n\n" +
                        "1. Tap “Save & open settings”; ShadowVPN-MITM-CA.crt is saved to Downloads.\n" +
                        "2. In Settings: Security → More security settings → Encryption & credentials → Install a certificate → “CA certificate” (names vary; search Settings for “CA”).\n" +
                        "3. Pick the file from Downloads and come back here.\n\n" +
                        "Works in Chrome. Apps like YouTube and Instagram don't accept user certificates; use them in the browser."
                },
                color = Color(0xFFD6DAE6), fontSize = 12.5.sp, lineHeight = 19.sp,
            )
            if (status.isNotBlank()) Text(status, color = Color(0xFFFF8A8A), fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                DialogPill(if (isFa) "بستن" else "Close", Color(0xFF94A3B8), true, Modifier.weight(1f), onDismiss)
                DialogPill(
                    if (isFa) "ذخیره و باز کردن تنظیمات" else "Save & open settings",
                    Color(0xFF7CC8FF), !installed, Modifier.weight(1.6f),
                ) {
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            runCatching { MitmCa.startInstall(context.applicationContext) }.getOrElse {
                                status = it.message ?: "error"
                                false
                            }
                        }
                        if (!ok && status.isBlank()) {
                            status = if (isFa) "تنظیمات باز نشد؛ فایل در Download است." else "Couldn't open Settings; the file is in Downloads."
                        }
                    }
                }
            }
        }
    }
}
