package io.shadowvpn.desktop.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.shadowvpn.desktop.engine.IpView
import io.shadowvpn.desktop.engine.MethodId
import io.shadowvpn.desktop.engine.Phase
import io.shadowvpn.desktop.engine.TrafficSample
import io.shadowvpn.desktop.engine.VpnUi
import io.shadowvpn.desktop.engine.methodInfo
import io.shadowvpn.desktop.theme.ShadowStyle
import kotlinx.coroutines.delay
import java.util.Locale

const val SHADOW_VPN_GITHUB_URL = "https://github.com/sahandmarami/ShadowVPN"

@Composable
fun HomeScreen(
    ui: VpnUi,
    fa: Boolean,
    onToggle: () -> Unit,
    onRefreshIp: () -> Unit,
    onOpenServers: () -> Unit,
    onOpenMethods: () -> Unit,
    onOpenSettings: () -> Unit,
    onCyclePalette: () -> Unit,
    onOpenSignIn: () -> Unit,
    onDismissError: () -> Unit,
    onGitHub: () -> Unit,
    header: @Composable (content: @Composable () -> Unit) -> Unit,
) {
    val art = ShadowStyle.palette.art
    val a1 = ShadowStyle.accent1
    val a2 = ShadowStyle.accent2
    val phase = ui.phase
    val isConnected = phase == Phase.CONNECTED
    val isBusy = phase == Phase.CONNECTING || phase == Phase.DISCONNECTING
    val method = methodInfo(ui.method)

    val powerState = when {
        isConnected -> PowerVisualState.CONNECTED
        isBusy -> PowerVisualState.CONNECTING
        phase == Phase.ERROR -> PowerVisualState.ERROR
        else -> PowerVisualState.DISCONNECTED
    }
    val statusText = when (phase) {
        Phase.CONNECTED -> if (fa) "متصل" else "Connected"
        Phase.CONNECTING -> if (fa) "در حال اتصال…" else "Connecting…"
        Phase.DISCONNECTING -> if (fa) "در حال قطع…" else "Disconnecting…"
        Phase.ERROR -> if (fa) "خطا در اتصال" else "Connection error"
        Phase.DISCONNECTED -> if (fa) "آمادهٔ اتصال" else "Ready to connect"
    }
    val statusColor by animateColorAsState(
        targetValue = when (powerState) {
            PowerVisualState.CONNECTED -> ShadowStyle.Online
            PowerVisualState.CONNECTING -> ShadowStyle.Busy
            PowerVisualState.ERROR -> ShadowStyle.Error
            PowerVisualState.DISCONNECTED -> ShadowStyle.Offline
        },
        animationSpec = tween(320),
        label = "statusColor",
    )
    val pulseT = rememberInfiniteTransition(label = "homePulse")
    val pulse by pulseT.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(820, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "homePulseAlpha",
    )
    val mozillaNeedsSignIn = ui.method == MethodId.MOZILLA && ui.mozillaAccounts == 0

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val minH = maxHeight
        Column(modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(min = minH).padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(6.dp))
                // 1. Header (also the window's drag area)
                header {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier.size(44.dp).shadowCard(RoundedCornerShape(14.dp), fillAlpha = 0.75f),
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    bitmap = rememberBitmap(ShadowStyle.logoArt(art)),
                                    contentDescription = null,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.size(36.dp),
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "Shadow VPN",
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = ShadowStyle.TextPrimary,
                                letterSpacing = 0.2.sp,
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .shadowRoundButton()
                                    .border(1.dp, Brush.linearGradient(listOf(a1.copy(alpha = 0.55f), a2.copy(alpha = 0.55f))), CircleShape)
                                    .clickable { onGitHub() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    painter = rememberVectorPainter(Res.GitHubMark),
                                    contentDescription = "GitHub",
                                    colorFilter = ColorFilter.tint(a1.copy(alpha = 0.9f)),
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Box(
                                modifier = Modifier.size(40.dp).shadowRoundButton().clickable { onCyclePalette() },
                                contentAlignment = Alignment.Center,
                            ) { ShadowIcon(ShadowGlyph.PALETTE, tint = a1, size = 20.dp) }
                            Spacer(Modifier.width(8.dp))
                            Box(
                                modifier = Modifier.size(40.dp).shadowRoundButton().clickable { onOpenSettings() },
                                contentAlignment = Alignment.Center,
                            ) { ShadowIcon(ShadowGlyph.SETTINGS, tint = ShadowStyle.TextPrimary, size = 20.dp) }
                        }
                    }
                }

                Spacer(Modifier.weight(0.35f))
                Spacer(Modifier.height(4.dp))

                // 2. Dragon power control
                DragonPowerButton(state = powerState, art = art, onTap = onToggle, size = 240.dp)

                // 3. Status pill
                Row(
                    modifier = Modifier
                        .shadowCard(RoundedCornerShape(50), fillAlpha = 0.55f)
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .graphicsLayer { alpha = if (isBusy) 0.35f + 0.65f * pulse else 1f }
                            .clip(CircleShape)
                            .background(statusColor),
                    )
                    Spacer(Modifier.width(9.dp))
                    Text(text = statusText, fontSize = 19.sp, fontWeight = FontWeight.Bold, color = ShadowStyle.TextPrimary)
                }
                if (isBusy && ui.detail.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = ui.detail,
                        fontSize = 11.sp,
                        color = ShadowStyle.TextMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (ui.notice.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = ui.notice,
                        fontSize = 11.sp,
                        color = ShadowStyle.Busy,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (phase == Phase.ERROR && ui.error.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    ErrorBanner(message = ui.error, onDismiss = onDismissError)
                }

                Spacer(Modifier.height(14.dp))

                // 4. Location card
                LocationCard(
                    ip = ui.ip,
                    refreshing = ui.ipRefreshing,
                    methodName = method.name(fa),
                    pingMs = if (isConnected && ui.ip.latencyMs > 0) ui.ip.latencyMs else null,
                    fa = fa,
                    accent = a1,
                    onOpen = onOpenServers,
                    onRefreshIp = onRefreshIp,
                )
                Spacer(Modifier.height(12.dp))

                if (mozillaNeedsSignIn) {
                    MozillaSignInCard(fa = fa, onSignIn = onOpenSignIn)
                } else {
                    SpeedCard(
                        samples = if (isConnected) ui.samples else emptyList(),
                        downText = if (isConnected) formatBitrate(ui.downRate) else "—",
                        upText = if (isConnected) formatBitrate(ui.upRate) else "—",
                        fa = fa,
                        accent1 = a1,
                        accent2 = a2,
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val uptime = rememberUptime(if (isConnected) ui.connectedAt else null)
                        StatCard(ShadowGlyph.CLOCK, a1, if (fa) "زمان اتصال" else "Connected for", uptime ?: "—", Modifier.weight(1f))
                        StatCard(
                            ShadowGlyph.DATA, a2, if (fa) "حجم مصرفی" else "Data used",
                            if (isConnected && ui.totalBytes > 0) formatBytes(ui.totalBytes) else "—",
                            Modifier.weight(1f),
                        )
                    }
                }

                Spacer(Modifier.weight(0.65f))
                Spacer(Modifier.height(16.dp))

                // 7. Footer: active method chip
                Row(
                    modifier = Modifier
                        .shadowCard(RoundedCornerShape(50), fillAlpha = 0.75f)
                        .clickable { onOpenMethods() }
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier.size(8.dp).clip(CircleShape)
                            .background(if (isConnected) ShadowStyle.Online else ShadowStyle.Offline),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(text = if (fa) "روش اتصال:" else "Method:", fontSize = 12.5.sp, color = ShadowStyle.TextSecondary)
                    Spacer(Modifier.width(5.dp))
                    Text(text = method.name(fa), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ShadowStyle.TextPrimary)
                    Spacer(Modifier.width(10.dp))
                    ShadowIcon(ShadowGlyph.SWAP, tint = ShadowStyle.TextSecondary, size = 18.dp)
                }
                Spacer(Modifier.height(14.dp))
            }
        }
    }
}

@Composable
private fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF2A1220).copy(alpha = 0.85f))
            .border(1.dp, ShadowStyle.Error.copy(alpha = 0.45f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = message,
            fontSize = 11.sp,
            color = Color(0xFFFFC2C2),
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
        )
        Text(
            text = "×",
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = ShadowStyle.TextSecondary,
            modifier = Modifier
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.08f))
                .clickable { onDismiss() }
                .padding(horizontal = 7.dp, vertical = 1.dp),
        )
    }
}

@Composable
private fun LocationCard(
    ip: IpView,
    refreshing: Boolean,
    methodName: String,
    pingMs: Long?,
    fa: Boolean,
    accent: Color,
    onOpen: () -> Unit,
    onRefreshIp: () -> Unit,
) {
    val ipText = when {
        ip.ip.isNotBlank() -> ip.ip
        refreshing -> "…"
        else -> "—"
    }
    val hasIp = ipText.length > 1
    val cc = ip.countryCode
    val country = when {
        hasIp && cc.isNotBlank() -> ShadowStyle.countryName(cc, ip.countryName, fa)
        hasIp && ip.countryName.isNotBlank() -> ip.countryName
        refreshing -> if (fa) "در حال بررسی…" else "Checking…"
        else -> if (fa) "موقعیت نامشخص" else "Unknown location"
    }
    val subLine = listOf(ip.city.takeIf { hasIp && it.isNotBlank() }, methodName.takeIf { it.isNotBlank() })
        .filterNotNull().joinToString(" · ")
    val mapPoint = if (hasIp && cc.isNotBlank()) ShadowStyle.mapPointFor(cc) else null

    val t = rememberInfiniteTransition(label = "mapDot")
    val ring by t.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart),
        label = "mapRing",
    )

    Box(modifier = Modifier.fillMaxWidth().shadowCard().clickable(onClick = onOpen)) {
        Canvas(modifier = Modifier.matchParentSize()) {
            val rows = ShadowStyle.WorldRows
            val nRows = rows.size
            val nCols = rows[0].length
            val cw = size.width / nCols
            val ch = size.height / nRows
            val dotR = (minOf(cw, ch) * 0.26f).coerceAtLeast(1f)
            val dotColor = Color(0xFF9BA6C4).copy(alpha = 0.20f)
            for (r in 0 until nRows) {
                val line = rows[r]
                for (c in 0 until nCols) {
                    if (line[c] == '#') drawCircle(dotColor, radius = dotR, center = Offset((c + 0.5f) * cw, (r + 0.5f) * ch))
                }
            }
            if (mapPoint != null) {
                val p = Offset(mapPoint.first * size.width, mapPoint.second * size.height)
                val base = 3.5.dp.toPx()
                drawCircle(accent.copy(alpha = 0.35f * (1f - ring)), radius = base + 12.dp.toPx() * ring, center = p)
                drawCircle(accent.copy(alpha = 0.30f), radius = base * 2f, center = p)
                drawCircle(ShadowStyle.Online, radius = base, center = p)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f, fill = false)) {
                // Windows has no flag emoji: a bundled flag image (or the code when none).
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(accent.copy(alpha = 0.14f))
                        .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (hasIp && cc.length == 2 && flagBitmap(cc) != null) {
                        CountryFlag(cc)
                    } else {
                        Text(
                            text = if (hasIp && cc.isNotBlank()) cc.uppercase(Locale.ROOT) else "🌐",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = accent,
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = country,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ShadowStyle.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (pingMs != null) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "$pingMs ms",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = ShadowStyle.Online,
                                style = TextStyle(textDirection = TextDirection.Ltr),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(ShadowStyle.Online.copy(alpha = 0.14f))
                                    .padding(horizontal = 7.dp, vertical = 1.dp),
                            )
                        }
                    }
                    if (subLine.isNotBlank()) {
                        Text(text = subLine, fontSize = 12.sp, color = ShadowStyle.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(
                horizontalAlignment = Alignment.End,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onRefreshIp).padding(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(text = if (fa) "آی‌پی شما" else "Your IP", fontSize = 12.sp, color = ShadowStyle.TextSecondary)
                    Spacer(Modifier.width(4.dp))
                    ShadowIcon(ShadowGlyph.REFRESH, tint = ShadowStyle.TextMuted, size = 12.dp)
                }
                Text(
                    text = ipText,
                    fontSize = if (ipText.length > 18) 11.sp else 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(textDirection = TextDirection.Ltr),
                )
            }
        }
    }
}

@Composable
private fun SpeedCard(samples: List<TrafficSample>, downText: String, upText: String, fa: Boolean, accent1: Color, accent2: Color) {
    Column(modifier = Modifier.fillMaxWidth().shadowCard().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SpeedLabel(accent1, if (fa) "سرعت دانلود" else "Download", downText)
            SpeedLabel(accent2, if (fa) "سرعت آپلود" else "Upload", upText)
        }
        Spacer(Modifier.height(12.dp))
        SpeedChart(samples, accent1, accent2, Modifier.fillMaxWidth().height(64.dp))
    }
}

@Composable
private fun SpeedLabel(dotColor: Color, label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(dotColor))
        Spacer(Modifier.width(6.dp))
        Text(text = label, fontSize = 12.sp, color = ShadowStyle.TextSecondary)
        Spacer(Modifier.width(6.dp))
        Text(
            text = value,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = ShadowStyle.TextPrimary,
            style = TextStyle(textDirection = TextDirection.Ltr),
        )
    }
}

@Composable
private fun SpeedChart(samples: List<TrafficSample>, downColor: Color, upColor: Color, modifier: Modifier = Modifier) {
    val peak = remember(samples) { samples.maxOfOrNull { maxOf(it.rx, it.tx) }?.toFloat() ?: 0f }
    val scaleMax by animateFloatAsState(targetValue = maxOf(peak * 1.15f, 16_384f), animationSpec = tween(600), label = "chartScale")
    val t = rememberInfiniteTransition(label = "chartDash")
    val dashPhase by t.animateFloat(
        initialValue = 0f,
        targetValue = -48f,
        animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart),
        label = "dashPhase",
    )
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val pad = 3.dp.toPx()
        if (samples.size < 2) {
            drawLine(
                color = Color.White.copy(alpha = 0.10f),
                start = Offset(0f, h - pad),
                end = Offset(w, h - pad),
                strokeWidth = 1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()), 0f),
            )
            return@Canvas
        }
        val maxPoints = 36
        val stepX = w / (maxPoints - 1).toFloat()
        val startX = w - stepX * (samples.size - 1)
        fun yOf(v: Long): Float = h - pad - (v.toFloat() / scaleMax).coerceIn(0f, 1f) * (h - pad * 2)
        fun smoothPath(values: List<Long>): Path {
            val p = Path()
            var px = startX
            var py = yOf(values[0])
            p.moveTo(px, py)
            for (i in 1 until values.size) {
                val x = startX + stepX * i
                val y = yOf(values[i])
                val mx = (px + x) / 2f
                p.cubicTo(mx, py, mx, y, x, y)
                px = x
                py = y
            }
            return p
        }
        val down = smoothPath(samples.map { it.rx })
        val fill = Path().apply {
            addPath(down)
            lineTo(w, h)
            lineTo(startX, h)
            close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(downColor.copy(alpha = 0.32f), downColor.copy(alpha = 0f))))
        drawPath(down, downColor, style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round))
        val up = smoothPath(samples.map { it.tx })
        drawPath(
            up, upColor,
            style = Stroke(
                width = 1.8.dp.toPx(),
                cap = StrokeCap.Round,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()), dashPhase.dp.toPx()),
            ),
        )
    }
}

@Composable
private fun StatCard(glyph: ShadowGlyph, glyphTint: Color, label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier.shadowCard().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ShadowIcon(glyph, tint = glyphTint, size = 18.dp)
            Spacer(Modifier.width(6.dp))
            Text(text = label, fontSize = 12.sp, color = ShadowStyle.TextSecondary)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = value,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = ShadowStyle.TextPrimary,
            style = TextStyle(textDirection = TextDirection.Ltr),
        )
    }
}

@Composable
private fun MozillaSignInCard(fa: Boolean, onSignIn: () -> Unit) {
    val a2 = ShadowStyle.accent2
    Column(
        modifier = Modifier.fillMaxWidth().shadowCard(borderColor = a2.copy(alpha = 0.45f)).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AnimatedShadowLogo(art = ShadowStyle.palette.art, modifier = Modifier.fillMaxWidth().height(100.dp))
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (fa) "برای وصل شدن با روش موزیلا، یک بار وارد حساب فایرفاکس خود شوید."
            else "Sign in to your Firefox account once to connect with the Mozilla method.",
            fontSize = 13.5.sp,
            color = ShadowStyle.TextSecondary,
            textAlign = TextAlign.Center,
            lineHeight = 21.sp,
        )
        Spacer(Modifier.height(12.dp))
        GradientButton(text = if (fa) "ورود با حساب فایرفاکس" else "Sign in with Firefox", onClick = onSignIn, glyph = ShadowGlyph.LOGIN)
    }
}

@Composable
fun GradientButton(text: String, onClick: () -> Unit, glyph: ShadowGlyph? = null, enabled: Boolean = true, modifier: Modifier = Modifier.fillMaxWidth()) {
    val a1 = ShadowStyle.accent1
    val a2 = ShadowStyle.accent2
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(Brush.horizontalGradient(listOf(a2, a1)))
            .graphicsLayer { alpha = if (enabled) 1f else 0.5f }
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (glyph != null) {
            ShadowIcon(glyph, tint = Color.White, size = 18.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(text = text, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun rememberUptime(connectedAtEpochMs: Long?): String? {
    if (connectedAtEpochMs == null || connectedAtEpochMs <= 0L) return null
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(connectedAtEpochMs) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000L)
        }
    }
    val total = ((now - connectedAtEpochMs) / 1000L).coerceAtLeast(0L)
    return String.format(Locale.US, "%02d:%02d:%02d", total / 3600L, (total % 3600L) / 60L, total % 60L)
}

fun formatBitrate(bytesPerSec: Long): String {
    val bits = bytesPerSec.coerceAtLeast(0L) * 8.0
    return if (bits >= 1_000_000.0) String.format(Locale.US, "%.1f Mbps", bits / 1_000_000.0)
    else String.format(Locale.US, "%.0f Kbps", bits / 1_000.0)
}

fun formatBytes(bytes: Long): String {
    val b = bytes.coerceAtLeast(0L).toDouble()
    return when {
        b >= 1_073_741_824.0 -> String.format(Locale.US, "%.2f GB", b / 1_073_741_824.0)
        b >= 1_048_576.0 -> String.format(Locale.US, "%.1f MB", b / 1_048_576.0)
        else -> String.format(Locale.US, "%.0f KB", b / 1_024.0)
    }
}
