package io.aimobix.vpn.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import io.aimobix.vpn.ui.theme.AimobixColors
import io.aimobix.vpn.ui.theme.ShadowStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Shadow VPN splash: the palette's animated dragon logo (background removed) plays once
 * on the navy backdrop, then fades into Home. Tap anywhere to skip. Purely visual —
 * the engine warm-up timing is driven separately by the root.
 */
@Composable
fun SplashOverlay(
    onFinished: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val exitAlpha = remember { Animatable(1f) }
    val enter = remember { Animatable(0f) }
    var isExiting by remember { mutableStateOf(false) }
    val art = ShadowStyle.artFor(AimobixColors.ActivePalette)

    fun finishGracefully(fast: Boolean) {
        if (isExiting) return
        isExiting = true
        scope.launch {
            runCatching {
                exitAlpha.animateTo(0f, animationSpec = tween(if (fast) 160 else 380, easing = FastOutSlowInEasing))
            }
            onFinished()
        }
    }

    LaunchedEffect(Unit) {
        enter.animateTo(1f, animationSpec = tween(260, easing = FastOutSlowInEasing))
    }
    // Safety net: never keep the user waiting longer than ~3.4 s.
    LaunchedEffect(Unit) {
        delay(3_400L)
        finishGracefully(fast = false)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = exitAlpha.value }
            .pointerInput(Unit) {
                detectTapGestures { finishGracefully(fast = true) }
            },
        contentAlignment = Alignment.Center,
    ) {
        ShadowBackdrop()
        AnimatedShadowLogo(
            art = art,
            loop = false,
            onPlayedOnce = {
                scope.launch {
                    delay(250L)
                    finishGracefully(fast = false)
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .height(320.dp)
                .graphicsLayer {
                    alpha = enter.value
                    val s = 0.94f + 0.06f * enter.value + (1f - exitAlpha.value) * 0.08f
                    scaleX = s
                    scaleY = s
                },
        )
    }
}
