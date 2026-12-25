package io.aimobix.vpn.ui.components

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import io.aimobix.vpn.engine.MethodRegistry
import io.aimobix.vpn.engine.v2ray.V2RayEngine
import io.aimobix.vpn.model.AppLanguage
import io.aimobix.vpn.ui.theme.ShadowStyle
import kotlinx.coroutines.launch

/** Add V2Ray configs: paste links / a subscription URL, or take them from the clipboard. */
@Composable
fun V2RayAddDialog(
    visible: Boolean,
    language: AppLanguage,
    onAdded: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isFa = language == AppLanguage.FA
    val engine = remember { MethodRegistry.engineFor(V2RayEngine.ID) as? V2RayEngine }
    var text by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var messageIsError by remember { mutableStateOf(false) }

    fun submit(input: String) {
        if (input.isBlank() || busy || engine == null) return
        busy = true
        message = if (isFa) "در حال افزودن…" else "Adding…"
        messageIsError = false
        scope.launch {
            val r = engine.addFromText(context.applicationContext, input)
            busy = false
            if (r.added > 0) {
                message = if (isFa) {
                    "${r.added} کانفیگ اضافه شد" + if (r.failed > 0) " (${r.failed} مورد پشتیبانی نمی‌شود)" else ""
                } else {
                    "${r.added} config(s) added" + if (r.failed > 0) " (${r.failed} unsupported)" else ""
                }
                messageIsError = false
                onAdded()
            } else {
                messageIsError = true
                message = when {
                    r.error.startsWith("subscription") ->
                        if (isFa) "لینک اشتراک باز نشد (${r.error.substringAfter(": ")})" else "Could not open the subscription (${r.error.substringAfter(": ")})"
                    r.failed > 0 -> if (isFa) "این نوع کانفیگ پشتیبانی نمی‌شود" else "This config type is not supported"
                    else -> if (isFa) "لینک معتبری پیدا نشد" else "No valid link found"
                }
            }
        }
    }

    Dialog(onDismissRequest = { if (!busy) onDismiss() }) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xFF141826))
                .border(1.dp, ShadowStyle.accent1.copy(alpha = 0.35f), RoundedCornerShape(22.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                V2RayGlassBadge(size = 34.dp)
                Text(
                    if (isFa) "افزودن کانفیگ V2Ray" else "Add V2Ray config",
                    color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold,
                )
            }
            Text(
                if (isFa) "لینک vless، vmess، trojan، ss، hy2 یا tuic، چند لینک با هم، یا لینک اشتراک (https://…) را بچسبانید."
                else "Paste a vless, vmess, trojan, ss, hy2 or tuic link, several links, or a subscription URL (https://…).",
                color = Color.LightGray, fontSize = 12.sp,
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 96.dp, max = 180.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.06f))
                    .border(0.8.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(14.dp))
                    .padding(10.dp),
            ) {
                if (text.isEmpty()) {
                    Text("vless://…", color = Color.Gray, fontSize = 12.sp)
                }
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    textStyle = TextStyle(color = Color.White, fontSize = 12.sp, textDirection = TextDirection.Ltr),
                    cursorBrush = SolidColor(ShadowStyle.accent1),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (message.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (busy) CircularProgressIndicator(color = ShadowStyle.accent1, strokeWidth = 1.6.dp, modifier = Modifier.size(14.dp))
                    Text(message, color = if (messageIsError) Color(0xFFFF8A8A) else Color(0xFF83D4B2), fontSize = 12.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                DialogPill(
                    label = if (isFa) "از کلیپ‌بورد" else "From clipboard",
                    accent = ShadowStyle.accent2,
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                        ?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    if (clip.isBlank()) {
                        message = if (isFa) "کلیپ‌بورد خالی است" else "Clipboard is empty"
                        messageIsError = true
                    } else {
                        text = clip
                        submit(clip)
                    }
                }
                DialogPill(
                    label = if (isFa) "افزودن" else "Add",
                    accent = Color(0xFF34D399),
                    enabled = !busy && text.isNotBlank(),
                    modifier = Modifier.weight(1f),
                ) { submit(text) }
            }
            Text(
                if (isFa) "بستن" else "Close",
                color = Color.LightGray,
                fontSize = 13.sp,
                modifier = Modifier.align(Alignment.End).clickable(enabled = !busy, onClick = onDismiss).padding(6.dp),
            )
        }
    }
}

/** Confirm deleting one config (long-press in the configs sheet). */
@Composable
fun V2RayDeleteDialog(
    name: String?,
    language: AppLanguage,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (name == null) return
    val isFa = language == AppLanguage.FA
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0xFF141826))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(if (isFa) "حذف کانفیگ؟" else "Delete config?", color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(name, color = Color.LightGray, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                DialogPill(if (isFa) "انصراف" else "Cancel", Color(0xFF94A3B8), true, Modifier.weight(1f), onDismiss)
                DialogPill(if (isFa) "حذف" else "Delete", Color(0xFFFF6B6B), true, Modifier.weight(1f), onConfirm)
            }
        }
    }
}

@Composable
internal fun DialogPill(label: String, accent: Color, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(accent.copy(alpha = if (enabled) 0.20f else 0.08f))
            .border(0.8.dp, accent.copy(alpha = if (enabled) 0.6f else 0.2f), RoundedCornerShape(50))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (enabled) accent else accent.copy(alpha = 0.5f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}
