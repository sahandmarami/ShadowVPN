package io.aimobix.vpn.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.aimobix.vpn.R
import io.aimobix.vpn.model.AppLanguage
import io.aimobix.vpn.model.EngineManifest
import io.aimobix.vpn.model.VpnMethodDescriptor
import io.aimobix.vpn.ui.strings.AimobixCopy
import io.aimobix.vpn.ui.theme.AimobixColors
import io.aimobix.vpn.ui.theme.ShadowStyle
import kotlinx.coroutines.launch

/**
 * Interactive liquid-glass bottom sheet for selecting connection methods.
 * Strictly renders ONLY the method name in the active language:
 *  - Persian -> "لنترن"
 *  - English -> "Lantern"
 * Zero subtitles, zero protocol tags, zero mixed-language strings.
 */
@Composable
fun MethodsRibbon(
    visible: Boolean,
    methods: List<VpnMethodDescriptor>,
    selectedMethodId: String,
    @Suppress("UNUSED_PARAMETER") manifest: EngineManifest,
    @Suppress("UNUSED_PARAMETER") coreBundled: Boolean,
    language: AppLanguage,
    copy: AimobixCopy,
    onSelectMethod: (String) -> Unit,
    onDismiss: () -> Unit,
    // Shadow VPN: tools for the selected method (moved here from Settings).
    showConfigs: Boolean = false,
    configCount: Int = 0,
    onOpenConfigs: () -> Unit = {},
    showMethodSettings: Boolean = false,
    onOpenMethodSettings: () -> Unit = {},
    showMozillaAccounts: Boolean = false,
    mozillaAccountCount: Int? = null,
    onOpenMozillaAccounts: () -> Unit = {},
    showProtonAccount: Boolean = false,
    protonLoggedIn: Boolean = false,
    onOpenProtonAuth: () -> Unit = {},
    onOpenProtonAccount: () -> Unit = {},
    showWindscribeAccount: Boolean = false,
    windscribeUser: String = "",
    onOpenWindscribeAccount: () -> Unit = {},
    showGoogleTools: Boolean = false,
    googleConfigured: Boolean = false,
    onOpenGoogleSetup: () -> Unit = {},
    onOpenGoogleBrowser: () -> Unit = {},
) {
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dragOffsetY = remember { Animatable(0f) }
    val dismissThresholdPx = with(density) { 100.dp.toPx() }

    LaunchedEffect(visible) {
        if (visible) dragOffsetY.snapTo(0f)
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(220)),
        exit = fadeOut(tween(180)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF060816).copy(alpha = 0.72f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        )
    }

    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(
            initialOffsetY = { it / 2 },
            animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMediumLow),
        ) + androidx.compose.animation.scaleIn(
            initialScale = 0.80f,
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1.0f),
            animationSpec = spring(dampingRatio = 0.66f, stiffness = Spring.StiffnessMediumLow),
        ) + fadeIn(tween(220)),
        exit = slideOutVertically(
            targetOffsetY = { it / 2 },
            animationSpec = tween(190),
        ) + androidx.compose.animation.scaleOut(
            targetScale = 0.84f,
            transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1.0f),
            animationSpec = tween(170),
        ) + fadeOut(tween(150)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 14.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        translationY = dragOffsetY.value.coerceAtLeast(0f)
                    }
                    .glassSurface(
                        shape = RoundedCornerShape(30.dp),
                        topAlpha = 0.14f,
                        bottomAlpha = 0.05f,
                        borderTopAlpha = 0.40f,
                        borderBottomAlpha = 0.12f,
                        accentTint = AimobixColors.AmberMid,
                        borderWidth = 1.dp,
                        tintColor = Color(0xFF0D0F1B),
                        tintAlpha = 0.94f,
                    )
                    .pointerInput(Unit) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                scope.launch {
                                    if (dragOffsetY.value > dismissThresholdPx) {
                                        onDismiss()
                                    } else {
                                        dragOffsetY.animateTo(
                                            0f,
                                            animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMedium),
                                        )
                                    }
                                }
                            },
                            onDragCancel = {
                                scope.launch { dragOffsetY.animateTo(0f, spring(dampingRatio = 0.7f)) }
                            },
                            onVerticalDrag = { change, dragAmount ->
                                val next = (dragOffsetY.value + dragAmount).coerceAtLeast(0f)
                                change.consume()
                                scope.launch { dragOffsetY.snapTo(next) }
                            },
                        )
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(bottom = 14.dp)
                        .width(42.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.White.copy(alpha = 0.34f)),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = copy.methodsTitle,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = AimobixColors.TextPrimary,
                    )
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.09f))
                            .border(0.8.dp, Color.White.copy(alpha = 0.20f), CircleShape)
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_ui_close),
                            contentDescription = copy.close,
                            tint = AimobixColors.TextPrimary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        // Six methods plus tools can outgrow a small phone: the list scrolls.
                        .heightIn(max = 430.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    methods.forEach { method ->
                        val isSelected = method.id == selectedMethodId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .glassSurface(
                                    shape = RoundedCornerShape(22.dp),
                                    topAlpha = if (isSelected) 0.20f else 0.11f,
                                    bottomAlpha = if (isSelected) 0.09f else 0.04f,
                                    borderTopAlpha = if (isSelected) 0.50f else 0.22f,
                                    borderBottomAlpha = 0.10f,
                                    accentTint = if (isSelected) ShadowStyle.accent1 else Color(0xFF9AC5FF),
                                    borderWidth = if (isSelected) 1.2.dp else 0.9.dp,
                                    tintColor = if (isSelected) Color(0xFF161A3A) else Color(0xFF141726),
                                    tintAlpha = 0.62f,
                                )
                                .then(
                                    if (isSelected) {
                                        Modifier
                                            .border(
                                                4.dp,
                                                Brush.linearGradient(
                                                    listOf(
                                                        ShadowStyle.accent1.copy(alpha = 0.20f),
                                                        ShadowStyle.accent2.copy(alpha = 0.20f),
                                                    ),
                                                ),
                                                RoundedCornerShape(22.dp),
                                            )
                                            .border(
                                                1.4.dp,
                                                Brush.linearGradient(listOf(ShadowStyle.accent1, ShadowStyle.accent2)),
                                                RoundedCornerShape(22.dp),
                                            )
                                    } else {
                                        Modifier
                                    },
                                )
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onSelectMethod(method.id)
                                }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                MethodBadge(method.id, size = 34.dp)
                                // STRICT single-language method name ONLY (zero subtitles/tags/badges)
                                Text(
                                    text = method.localizedName(language),
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = AimobixColors.TextPrimary,
                                )
                            }

                            if (isSelected) {
                                Box(
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(Brush.linearGradient(listOf(ShadowStyle.accent1, ShadowStyle.accent2))),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_ui_check),
                                        contentDescription = copy.active,
                                        tint = Color.White,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                val fa = language == AppLanguage.FA
                val hasTools = showMozillaAccounts || showProtonAccount || showConfigs || showMethodSettings || showWindscribeAccount || showGoogleTools
                if (hasTools) {
                    Spacer(modifier = Modifier.height(14.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xFF151B34).copy(alpha = 0.72f))
                            .border(0.8.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(20.dp))
                            .padding(vertical = 4.dp),
                    ) {
                        if (showMozillaAccounts) {
                            MethodToolRow(
                                title = if (fa) "حساب‌های موزیلا" else "Mozilla accounts",
                                value = mozillaAccountCount?.toString() ?: "",
                                onClick = onOpenMozillaAccounts,
                            )
                        }
                        if (showProtonAccount) {
                            MethodToolRow(
                                title = if (protonLoggedIn) copy.protonConnectedAccount else copy.protonAuthButton,
                                value = "",
                                onClick = if (protonLoggedIn) onOpenProtonAccount else onOpenProtonAuth,
                            )
                        }
                        if (showWindscribeAccount) {
                            MethodToolRow(
                                title = if (fa) "حساب Windscribe" else "Windscribe account",
                                value = windscribeUser.ifBlank { if (fa) "ورود / ثبت‌نام" else "Sign in / Sign up" },
                                onClick = onOpenWindscribeAccount,
                            )
                        }
                        if (showGoogleTools) {
                            MethodToolRow(
                                title = if (fa) "راه‌اندازی Apps Script" else "Apps Script setup",
                                value = if (googleConfigured) (if (fa) "آماده ✓" else "Ready ✓") else (if (fa) "یک‌بار، رایگان" else "Once, free"),
                                onClick = onOpenGoogleSetup,
                            )
                            if (googleConfigured) MethodToolRow(
                                title = if (fa) "مرورگر گوگل" else "Google browser",
                                value = if (fa) "باز کردن" else "Open",
                                onClick = onOpenGoogleBrowser,
                            )
                        }
                        if (showConfigs) {
                            MethodToolRow(
                                title = if (fa) "سرورها و کانفیگ‌ها" else "Servers & configs",
                                value = if (configCount > 0) configCount.toString() else "",
                                onClick = onOpenConfigs,
                            )
                        }
                        if (showMethodSettings) {
                            MethodToolRow(
                                title = if (fa) "تنظیمات روش" else "Method settings",
                                value = "",
                                onClick = onOpenMethodSettings,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MethodToolRow(
    title: String,
    value: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = AimobixColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (value.isNotBlank()) {
                Text(
                    text = value,
                    fontSize = 12.5.sp,
                    color = AimobixColors.TextSecondary,
                    maxLines = 1,
                )
            }
            Text(
                text = if (LocalLayoutDirection.current == LayoutDirection.Rtl) "‹" else "›",
                fontSize = 18.sp,
                color = AimobixColors.TextSecondary,
            )
        }
    }
}
