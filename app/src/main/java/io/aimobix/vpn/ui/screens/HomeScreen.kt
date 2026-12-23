package io.aimobix.vpn.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.navigationBarsPadding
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
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.aimobix.vpn.R
import io.aimobix.vpn.engine.core.SpeedConfigProfile
import io.aimobix.vpn.engine.proton.ProtonUiState
import io.aimobix.vpn.model.AppLanguage
import io.aimobix.vpn.model.ConnectionPhase
import io.aimobix.vpn.model.IpInfo
import io.aimobix.vpn.model.VpnMethodDescriptor
import io.aimobix.vpn.model.VpnRuntimeState
import io.aimobix.vpn.mozilla.MozillaEngine
import io.aimobix.vpn.service.TelemetrySample
import io.aimobix.vpn.service.TelemetrySnapshot
import io.aimobix.vpn.service.VpnStateBus
import io.aimobix.vpn.ui.components.AnimatedShadowLogo
import io.aimobix.vpn.ui.components.DragonPowerButton
import io.aimobix.vpn.ui.components.PowerVisualState
import io.aimobix.vpn.ui.components.ShadowGlyph
import io.aimobix.vpn.ui.components.ShadowIcon
import io.aimobix.vpn.ui.components.shadowCard
import io.aimobix.vpn.ui.components.shadowRoundButton
import io.aimobix.vpn.ui.strings.AimobixCopy
import io.aimobix.vpn.ui.theme.AimobixColors
import io.aimobix.vpn.ui.theme.ShadowStyle
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Shadow VPN v1.1 home (Stitch design): header, dragon power control, status pill,
 * location card, live speed card, connection-time / data-used cards and the method chip.
 *
 * Every number shown comes from real app state (IpInfo, LiveTelemetryTracker snapshot,
 * VpnRuntimeState). When a value is not available the card shows "—".
 * The signature keeps every callback wired exactly as before.
 */
@Composable
fun HomeScreen(
    vpnState: VpnRuntimeState,
    ipInfo: IpInfo,
    ipMethodName: String,
    otherActiveMethodName: String? = null,
    activeMethod: VpnMethodDescriptor,
    configCount: Int,
    isTestingConfigs: Boolean,
    protonState: ProtonUiState,
    telemetry: TelemetrySnapshot,
    copy: AimobixCopy,
    language: AppLanguage,
    onConnectToggle: () -> Unit,
    onRefreshIp: () -> Unit,
    onOpenConfigs: () -> Unit,
    onOpenMethodSettings: () -> Unit,
    mozillaAccountReady: Boolean = true,
    mozillaAccountCount: Int? = null,
    onOpenMozillaAccounts: () -> Unit = {},
    onOpenProtonAuth: () -> Unit,
    onOpenProtonAccount: () -> Unit,
    onOpenMethods: () -> Unit,
    onGitHubClick: () -> Unit,
    onTelegramClick: () -> Unit,
    onYouTubeClick: () -> Unit,
    onOpenSettings: () -> Unit = {},
    onCyclePalette: () -> Unit = {},
    onOpenMozillaSignIn: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val haptic = LocalHapticFeedback.current
    val hapticView = LocalView.current
    val context = LocalContext.current
    val rtl = language.isRtl
    val art = ShadowStyle.artFor(AimobixColors.ActivePalette)
    val a1 = ShadowStyle.accent1
    val a2 = ShadowStyle.accent2
    val hasError = vpnState.phase == ConnectionPhase.ERROR && !vpnState.errorMessage.isNullOrBlank()

    // While another method is still up, the control reads as "disconnected" for the
    // newly selected method (tapping it switches methods), exactly as before.
    val displayPhase = if (otherActiveMethodName != null) ConnectionPhase.DISCONNECTED else vpnState.phase
    val isConnected = displayPhase == ConnectionPhase.CONNECTED
    val isBusy = displayPhase == ConnectionPhase.CONNECTING || displayPhase == ConnectionPhase.DISCONNECTING
    val tunnelUp = vpnState.phase == ConnectionPhase.CONNECTED

    // Haptics: a firmer confirm pulse the moment the tunnel becomes Connected (not on app open).
    var lastHapticPhase by remember { mutableStateOf(vpnState.phase) }
    LaunchedEffect(vpnState.phase) {
        if (vpnState.phase == ConnectionPhase.CONNECTED && lastHapticPhase != ConnectionPhase.CONNECTED) {
            hapticView.performHapticFeedback(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM
                else HapticFeedbackConstants.LONG_PRESS,
            )
        }
        lastHapticPhase = vpnState.phase
    }

    val powerState = when {
        isConnected -> PowerVisualState.CONNECTED
        isBusy -> PowerVisualState.CONNECTING
        displayPhase == ConnectionPhase.ERROR -> PowerVisualState.ERROR
        else -> PowerVisualState.DISCONNECTED
    }

    val statusText = when (displayPhase) {
        ConnectionPhase.CONNECTED -> copy.statusConnected
        ConnectionPhase.CONNECTING -> copy.statusConnecting
        ConnectionPhase.DISCONNECTING -> copy.statusDisconnecting
        ConnectionPhase.ERROR -> copy.statusError
        else -> copy.statusReady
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

    val mozillaNeedsSignIn = activeMethod.id == MozillaEngine.ID && !mozillaAccountReady
    val openServers: () -> Unit = {
        if (activeMethod.supportsConfigs && (activeMethod.id != MozillaEngine.ID || mozillaAccountReady)) {
            onOpenConfigs()
        } else {
            onOpenMethods()
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val minH = maxHeight
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = minH)
                    .padding(horizontal = 16.dp)
                    .navigationBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(10.dp))

                // 1. Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .shadowCard(RoundedCornerShape(14.dp), fillAlpha = 0.75f),
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = painterResource(ShadowStyle.logoArt(art)),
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
                                .border(
                                    1.dp,
                                    Brush.linearGradient(listOf(a1.copy(alpha = 0.55f), a2.copy(alpha = 0.55f))),
                                    CircleShape,
                                )
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    try {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(SHADOW_VPN_GITHUB_URL))
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    } catch (e: ActivityNotFoundException) {
                                        // No browser installed; nothing to open.
                                    }
                                }
                                .semantics { contentDescription = "GitHub" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Image(
                                painter = painterResource(R.drawable.ic_github_mark),
                                contentDescription = null,
                                colorFilter = ColorFilter.tint(a1.copy(alpha = 0.9f)),
                                modifier = Modifier.size(17.dp),
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .shadowRoundButton()
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onCyclePalette()
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            ShadowIcon(ShadowGlyph.PALETTE, tint = a1, size = 20.dp)
                        }
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .shadowRoundButton()
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onOpenSettings()
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            ShadowIcon(ShadowGlyph.SETTINGS, tint = ShadowStyle.TextPrimary, size = 20.dp)
                        }
                    }
                }

                Spacer(Modifier.weight(0.35f))
                Spacer(Modifier.height(6.dp))

                // 2. Dragon power control
                DragonPowerButton(
                    state = powerState,
                    art = art,
                    onTap = {
                        // Short, light tick on tap.
                        hapticView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onConnectToggle()
                    },
                    size = 256.dp,
                )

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
                    Text(
                        text = statusText,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        color = ShadowStyle.TextPrimary,
                    )
                }

                if (otherActiveMethodName != null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (rtl) "الان با $otherActiveMethodName وصل هستید؛ برای تعویض روش، دکمه را بزنید"
                        else "Connected via $otherActiveMethodName — tap to switch",
                        color = ShadowStyle.TextSecondary,
                        fontSize = 11.5.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (otherActiveMethodName == null && vpnState.phase == ConnectionPhase.CONNECTING && vpnState.statusDetail.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = vpnState.statusDetail,
                        fontSize = 11.sp,
                        color = ShadowStyle.TextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (hasError) {
                    Spacer(Modifier.height(10.dp))
                    ErrorBanner(message = vpnState.errorMessage.orEmpty())
                }

                Spacer(Modifier.height(14.dp))

                // 4. Location card
                LocationCard(
                    ipInfo = ipInfo,
                    ipMethodName = ipMethodName,
                    pingMs = if (tunnelUp && telemetry.isActive && telemetry.currentPingMs > 0L) telemetry.currentPingMs else null,
                    rtl = rtl,
                    accent = a1,
                    onOpen = openServers,
                    onRefreshIp = onRefreshIp,
                )

                Spacer(Modifier.height(12.dp))

                if (mozillaNeedsSignIn) {
                    // 8. Firefox account sign-in prompt
                    MozillaSignInCard(
                        rtl = rtl,
                        art = art,
                        onSignIn = {
                            val count = mozillaAccountCount ?: 0
                            val direct = onOpenMozillaSignIn
                            if (count == 0 && direct != null) direct() else onOpenMozillaAccounts()
                        },
                    )
                } else {
                    val live = tunnelUp && telemetry.isActive
                    // 5. Speed card
                    SpeedCard(
                        samples = if (live) telemetry.samples else emptyList(),
                        downText = if (live) formatBitrate(telemetry.currentRxBps) else "—",
                        upText = if (live) formatBitrate(telemetry.currentTxBps) else "—",
                        rtl = rtl,
                        accent1 = a1,
                        accent2 = a2,
                    )
                    Spacer(Modifier.height(12.dp))
                    // 6. Stat cards
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val uptime = rememberUptime(if (tunnelUp) vpnState.connectedAtEpochMs else null)
                        StatCard(
                            glyph = ShadowGlyph.CLOCK,
                            glyphTint = a1,
                            label = if (rtl) "زمان اتصال" else "Connected for",
                            value = uptime ?: "—",
                            modifier = Modifier.weight(1f),
                        )
                        StatCard(
                            glyph = ShadowGlyph.DATA,
                            glyphTint = a2,
                            label = if (rtl) "حجم مصرفی" else "Data used",
                            value = if (live) formatBytes(telemetry.totalRxBytes + telemetry.totalTxBytes) else "—",
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                // Proton needs its own sign-in before it can connect (unchanged behaviour).
                if (activeMethod.supportsAuthWebView && !protonState.isLoggedIn) {
                    Spacer(Modifier.height(12.dp))
                    GradientButton(
                        text = if (protonState.isSyncing) copy.protonAuthSyncing else copy.protonAuthButton,
                        accent1 = a1,
                        accent2 = a2,
                        onClick = { if (!protonState.isSyncing) onOpenProtonAuth() },
                    )
                }

                Spacer(Modifier.weight(0.65f))
                Spacer(Modifier.height(16.dp))

                // 7. Footer: active method chip
                Row(
                    modifier = Modifier
                        .shadowCard(RoundedCornerShape(50), fillAlpha = 0.75f)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onOpenMethods()
                        }
                        .padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (tunnelUp) ShadowStyle.Online else ShadowStyle.Offline),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (rtl) "روش اتصال:" else "Method:",
                        fontSize = 12.5.sp,
                        color = ShadowStyle.TextSecondary,
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = activeMethod.localizedName(language),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ShadowStyle.TextPrimary,
                    )
                    Spacer(Modifier.width(10.dp))
                    ShadowIcon(ShadowGlyph.SWAP, tint = ShadowStyle.TextSecondary, size = 18.dp)
                }
                Spacer(Modifier.height(14.dp))
            }
        }
    }
}

@Composable
private fun ErrorBanner(message: String) {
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
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
        )
        Text(
            text = "×",
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            color = ShadowStyle.TextSecondary,
            modifier = Modifier
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.08f))
                .clickable { VpnStateBus.setDisconnected() }
                .padding(horizontal = 7.dp, vertical = 1.dp),
        )
    }
}

@Composable
private fun LocationCard(
    ipInfo: IpInfo,
    ipMethodName: String,
    pingMs: Long?,
    rtl: Boolean,
    accent: Color,
    onOpen: () -> Unit,
    onRefreshIp: () -> Unit,
) {
    val ipText = when {
        ipInfo.ip.isNotBlank() -> ipInfo.ip
        ipInfo.ipV4.isNotBlank() -> ipInfo.ipV4
        ipInfo.ipV6.isNotBlank() -> ipInfo.ipV6
        ipInfo.isRefreshing -> "…"
        else -> "—"
    }
    val hasIp = ipText.length > 1
    val cc = ipInfo.countryCode.ifBlank { ipInfo.v4CountryCode }
    val country = if (hasIp && cc.isNotBlank()) {
        ShadowStyle.countryName(cc, ipInfo.countryName.ifBlank { ipInfo.v4CountryName }, rtl)
    } else if (ipInfo.isRefreshing) {
        if (rtl) "در حال بررسی…" else "Checking…"
    } else {
        if (rtl) "موقعیت نامشخص" else "Unknown location"
    }
    val flag = if (hasIp && cc.isNotBlank()) SpeedConfigProfile.countryFlagEmoji(cc) else "🌐"
    val subLine = listOf(ipInfo.city.takeIf { hasIp && it.isNotBlank() }, ipMethodName.takeIf { it.isNotBlank() })
        .filterNotNull()
        .joinToString(" · ")
    val mapPoint = if (hasIp && cc.isNotBlank()) ShadowStyle.mapPointFor(cc) else null

    val t = rememberInfiniteTransition(label = "mapDot")
    val ring by t.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart),
        label = "mapRing",
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .shadowCard()
            .clickable(onClick = onOpen),
    ) {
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
                    if (line[c] == '#') {
                        drawCircle(dotColor, radius = dotR, center = Offset((c + 0.5f) * cw, (r + 0.5f) * ch))
                    }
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
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f, fill = false),
            ) {
                Text(text = flag, fontSize = 26.sp)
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
                                style = androidx.compose.ui.text.TextStyle(textDirection = TextDirection.Ltr),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(ShadowStyle.Online.copy(alpha = 0.14f))
                                    .padding(horizontal = 7.dp, vertical = 1.dp),
                            )
                        }
                    }
                    if (subLine.isNotBlank()) {
                        Text(
                            text = subLine,
                            fontSize = 12.sp,
                            color = ShadowStyle.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(
                horizontalAlignment = Alignment.End,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onRefreshIp)
                    .padding(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = if (rtl) "آی‌پی شما" else "Your IP",
                        fontSize = 12.sp,
                        color = ShadowStyle.TextSecondary,
                    )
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
                    style = androidx.compose.ui.text.TextStyle(textDirection = TextDirection.Ltr),
                )
            }
        }
    }
}

@Composable
private fun SpeedCard(
    samples: List<TelemetrySample>,
    downText: String,
    upText: String,
    rtl: Boolean,
    accent1: Color,
    accent2: Color,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadowCard()
            .padding(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SpeedLabel(
                dotColor = accent1,
                label = if (rtl) "سرعت دانلود" else "Download",
                value = downText,
            )
            SpeedLabel(
                dotColor = accent2,
                label = if (rtl) "سرعت آپلود" else "Upload",
                value = upText,
            )
        }
        Spacer(Modifier.height(12.dp))
        SpeedChart(
            samples = samples,
            downColor = accent1,
            upColor = accent2,
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp),
        )
    }
}

@Composable
private fun SpeedLabel(dotColor: Color, label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Spacer(Modifier.width(6.dp))
        Text(text = label, fontSize = 12.sp, color = ShadowStyle.TextSecondary)
        Spacer(Modifier.width(6.dp))
        Text(
            text = value,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = ShadowStyle.TextPrimary,
            style = androidx.compose.ui.text.TextStyle(textDirection = TextDirection.Ltr),
        )
    }
}

/** Live download (solid, gradient fill) and upload (dashed, flowing) lines from real samples. */
@Composable
private fun SpeedChart(
    samples: List<TelemetrySample>,
    downColor: Color,
    upColor: Color,
    modifier: Modifier = Modifier,
) {
    val peak = remember(samples) {
        samples.maxOfOrNull { maxOf(it.rxBytesPerSec, it.txBytesPerSec) }?.toFloat() ?: 0f
    }
    val scaleMax by animateFloatAsState(
        targetValue = maxOf(peak * 1.15f, 16_384f),
        animationSpec = tween(600),
        label = "chartScale",
    )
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
            // No live data: a calm dim baseline, never invented numbers.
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

        val down = smoothPath(samples.map { it.rxBytesPerSec })
        val fill = Path().apply {
            addPath(down)
            lineTo(w, h)
            lineTo(startX, h)
            close()
        }
        drawPath(
            fill,
            Brush.verticalGradient(listOf(downColor.copy(alpha = 0.32f), downColor.copy(alpha = 0f))),
        )
        drawPath(down, downColor, style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round))
        val up = smoothPath(samples.map { it.txBytesPerSec })
        drawPath(
            up,
            upColor,
            style = Stroke(
                width = 1.8.dp.toPx(),
                cap = StrokeCap.Round,
                pathEffect = PathEffect.dashPathEffect(
                    floatArrayOf(6.dp.toPx(), 4.dp.toPx()),
                    dashPhase.dp.toPx(),
                ),
            ),
        )
    }
}

@Composable
private fun StatCard(
    glyph: ShadowGlyph,
    glyphTint: Color,
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .shadowCard()
            .padding(16.dp),
    ) {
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
            style = androidx.compose.ui.text.TextStyle(textDirection = TextDirection.Ltr),
        )
    }
}

@Composable
private fun MozillaSignInCard(rtl: Boolean, art: ShadowStyle.Art, onSignIn: () -> Unit) {
    val a1 = ShadowStyle.accent1
    val a2 = ShadowStyle.accent2
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadowCard(borderColor = a2.copy(alpha = 0.45f))
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AnimatedShadowLogo(
            art = art,
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (rtl) "برای وصل شدن با روش موزیلا، یک بار وارد حساب فایرفاکس خود شوید."
            else "Sign in to your Firefox account once to connect with the Mozilla method.",
            fontSize = 13.5.sp,
            color = ShadowStyle.TextSecondary,
            textAlign = TextAlign.Center,
            lineHeight = 21.sp,
        )
        Spacer(Modifier.height(12.dp))
        GradientButton(
            text = if (rtl) "ورود با حساب فایرفاکس" else "Sign in with Firefox",
            accent1 = a1,
            accent2 = a2,
            onClick = onSignIn,
            glyph = ShadowGlyph.LOGIN,
        )
    }
}

@Composable
private fun GradientButton(
    text: String,
    accent1: Color,
    accent2: Color,
    onClick: () -> Unit,
    glyph: ShadowGlyph? = null,
) {
    val onColor = Color.White
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(50))
            .background(Brush.horizontalGradient(listOf(accent2, accent1)))
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (glyph != null) {
            ShadowIcon(glyph, tint = onColor, size = 18.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Bold,
            color = onColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Ticks once per second from the real connection start time; null when not connected. */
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
    val h = total / 3600L
    val m = (total % 3600L) / 60L
    val s = total % 60L
    return String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
}

private fun formatBitrate(bytesPerSec: Long): String {
    val bits = bytesPerSec.coerceAtLeast(0L) * 8.0
    return when {
        bits >= 1_000_000.0 -> String.format(Locale.US, "%.1f Mbps", bits / 1_000_000.0)
        else -> String.format(Locale.US, "%.0f Kbps", bits / 1_000.0)
    }
}

private fun formatBytes(bytes: Long): String {
    val b = bytes.coerceAtLeast(0L).toDouble()
    return when {
        b >= 1_073_741_824.0 -> String.format(Locale.US, "%.2f GB", b / 1_073_741_824.0)
        b >= 1_048_576.0 -> String.format(Locale.US, "%.1f MB", b / 1_048_576.0)
        else -> String.format(Locale.US, "%.0f KB", b / 1_024.0)
    }
}

private const val SHADOW_VPN_GITHUB_URL = "https://github.com/sahandmarami/ShadowVPN"
