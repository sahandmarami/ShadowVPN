package io.aimobix.vpn.ui.components

import android.graphics.BitmapFactory
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.aimobix.vpn.ui.theme.AimobixColors
import io.aimobix.vpn.ui.theme.ShadowStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Deep navy gradient + faint cyber grid + two slow floating colour orbs.
 * Radial gradients are used instead of RenderEffect blur so it stays smooth on every GPU.
 */
@Composable
fun ShadowBackdrop(modifier: Modifier = Modifier) {
    val a1 = ShadowStyle.accent1
    val a2 = ShadowStyle.accent2
    val t = rememberInfiniteTransition(label = "shadowOrbs")
    val drift by t.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(8000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "orbDrift",
    )
    val drift2 by t.animateFloat(
        initialValue = 1f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(11000, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "orbDrift2",
    )
    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(
            Brush.linearGradient(
                colors = listOf(ShadowStyle.BgTop, ShadowStyle.BgMid, ShadowStyle.BgBottom),
                start = Offset(size.width * 0.15f, 0f),
                end = Offset(size.width * 0.85f, size.height),
            )
        )
        // Soft top light.
        drawRect(
            Brush.radialGradient(
                colors = listOf(Color(0xFF94A3B8).copy(alpha = 0.08f), Color.Transparent),
                center = Offset(size.width / 2f, 0f),
                radius = size.width * 0.9f,
            )
        )
        // Cyber grid.
        val step = 36.dp.toPx()
        val gridColor = Color.White.copy(alpha = 0.028f)
        var x = 0f
        while (x < size.width) {
            drawLine(gridColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
            x += step
        }
        var y = 0f
        while (y < size.height) {
            drawLine(gridColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
            y += step
        }
        // Floating orbs.
        val r1 = size.width * (0.62f + 0.06f * drift)
        val c1 = Offset(size.width * 0.5f + 14.dp.toPx() * drift, -40.dp.toPx() - 18.dp.toPx() * drift + size.height * 0.08f)
        drawCircle(
            Brush.radialGradient(listOf(a1.copy(alpha = 0.16f), Color.Transparent), center = c1, radius = r1),
            radius = r1,
            center = c1,
        )
        val r2 = size.width * (0.55f + 0.05f * drift2)
        val c2 = Offset(size.width * 1.0f - 10.dp.toPx() * drift2, size.height * 0.82f - 18.dp.toPx() * drift2)
        drawCircle(
            Brush.radialGradient(listOf(a2.copy(alpha = 0.13f), Color.Transparent), center = c2, radius = r2),
            radius = r2,
            center = c2,
        )
    }
}

/** Glass card surface used across the Shadow VPN home. */
fun Modifier.shadowCard(
    shape: Shape = RoundedCornerShape(20.dp),
    borderColor: Color = ShadowStyle.CardBorder.copy(alpha = 0.75f),
    fillAlpha: Float = 0.70f,
): Modifier = this
    .clip(shape)
    .background(ShadowStyle.CardFill.copy(alpha = fillAlpha))
    .background(
        Brush.verticalGradient(
            listOf(Color.White.copy(alpha = 0.045f), Color.Transparent)
        )
    )
    .border(1.dp, borderColor, shape)

/** Round glass header button. */
fun Modifier.shadowRoundButton(): Modifier = this
    .clip(CircleShape)
    .background(ShadowStyle.CardFill.copy(alpha = 0.75f))
    .border(1.dp, ShadowStyle.CardBorder.copy(alpha = 0.7f), CircleShape)

/**
 * Plays the background-free animated Shadow VPN logo from a 6 x 5 sprite sheet
 * (works on every API level; the sheet is decoded off the main thread).
 * Falls back to the static palette logo with a gentle breathe when no sheet exists.
 */
@Composable
fun AnimatedShadowLogo(
    art: ShadowStyle.Art,
    modifier: Modifier = Modifier,
    loop: Boolean = true,
    onPlayedOnce: () -> Unit = {},
) {
    val sheetRes = ShadowStyle.splashSheet(art)
    val context = LocalContext.current
    if (sheetRes == null) {
        val t = rememberInfiniteTransition(label = "staticLogo")
        val s by t.animateFloat(
            initialValue = 0.96f,
            targetValue = 1.03f,
            animationSpec = infiniteRepeatable(tween(1700, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "staticLogoScale",
        )
        LaunchedEffect(art) {
            delay(ShadowStyle.SHEET_FRAMES * ShadowStyle.SHEET_FRAME_MS)
            onPlayedOnce()
        }
        Image(
            painter = painterResource(ShadowStyle.logoArt(art)),
            contentDescription = "Shadow VPN",
            contentScale = ContentScale.Fit,
            modifier = modifier.graphicsLayer { scaleX = s; scaleY = s },
        )
        return
    }
    val sheet by produceState<ImageBitmap?>(initialValue = null, sheetRes) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val opts = BitmapFactory.Options().apply { inScaled = false }
                BitmapFactory.decodeResource(context.resources, sheetRes, opts)?.asImageBitmap()
            }.getOrNull()
        }
    }
    var frame by remember(sheetRes) { mutableIntStateOf(0) }
    LaunchedEffect(sheet, loop) {
        if (sheet == null) return@LaunchedEffect
        var played = false
        while (true) {
            delay(ShadowStyle.SHEET_FRAME_MS)
            val next = frame + 1
            if (next >= ShadowStyle.SHEET_FRAMES) {
                if (!played) {
                    played = true
                    onPlayedOnce()
                }
                if (!loop) {
                    frame = ShadowStyle.SHEET_FRAMES - 1
                    break
                }
                // Loop from the lit part of the animation so it never flashes back to dark.
                frame = 14
            } else {
                frame = next
            }
        }
    }
    Canvas(modifier = modifier) {
        val img = sheet ?: return@Canvas
        val fw = img.width / ShadowStyle.SHEET_COLS
        val fh = img.height / ShadowStyle.SHEET_ROWS
        val f = frame.coerceIn(0, ShadowStyle.SHEET_FRAMES - 1)
        val col = f % ShadowStyle.SHEET_COLS
        val row = f / ShadowStyle.SHEET_COLS
        val scale = minOf(size.width / fw, size.height / fh)
        val dw = (fw * scale).toInt()
        val dh = (fh * scale).toInt()
        drawImage(
            image = img,
            srcOffset = IntOffset(col * fw, row * fh),
            srcSize = IntSize(fw, fh),
            dstOffset = IntOffset(((size.width - dw) / 2f).toInt(), ((size.height - dh) / 2f).toInt()),
            dstSize = IntSize(dw, dh),
        )
    }
}

enum class PowerVisualState { CONNECTED, CONNECTING, DISCONNECTED, ERROR }

/**
 * The dragon power control: palette art, gentle breathe, soft state-coloured aura,
 * rising sparks and a tap ripple. It is purely visual: [onTap] is the existing toggle.
 */
@Composable
fun DragonPowerButton(
    state: PowerVisualState,
    art: ShadowStyle.Art,
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 256.dp,
) {
    val a1 = ShadowStyle.accent1
    val a2 = ShadowStyle.accent2
    val t = rememberInfiniteTransition(label = "dragon")
    val breathe by t.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1700, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "breathe",
    )
    val pulse by t.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse",
    )
    val clock by t.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(6000, easing = LinearEasing), RepeatMode.Restart),
        label = "sparkClock",
    )
    val ripple = remember { Animatable(1f) }
    var rippleKey by remember { mutableIntStateOf(0) }
    LaunchedEffect(rippleKey) {
        if (rippleKey > 0) {
            ripple.snapTo(0f)
            ripple.animateTo(1f, tween(650, easing = FastOutSlowInEasing))
        }
    }

    val dim = state == PowerVisualState.DISCONNECTED
    val auraColor = when (state) {
        PowerVisualState.CONNECTED -> a1
        PowerVisualState.CONNECTING -> a1
        PowerVisualState.ERROR -> ShadowStyle.Error
        PowerVisualState.DISCONNECTED -> Color(0xFF64748B)
    }
    val auraAlpha = when (state) {
        PowerVisualState.CONNECTED -> 0.55f
        PowerVisualState.CONNECTING -> 0.25f + 0.40f * pulse
        PowerVisualState.ERROR -> 0.40f
        PowerVisualState.DISCONNECTED -> 0.16f
    }
    val desat = remember(dim) {
        if (dim) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0.25f) }) else null
    }
    val sparkColors = listOf(a1, a2, AimobixColors.ActivePalette.bright, a1, a2, a1)

    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {
                rippleKey++
                onTap()
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val c = center
            val r = this.size.minDimension / 2f
            // Soft neon aura (layered radial gradient, no blur API needed).
            drawCircle(
                Brush.radialGradient(
                    0f to auraColor.copy(alpha = auraAlpha),
                    0.45f to auraColor.copy(alpha = auraAlpha * 0.45f),
                    1f to Color.Transparent,
                    center = c,
                    radius = r,
                ),
                radius = r,
                center = c,
            )
            if (state == PowerVisualState.CONNECTED) {
                drawCircle(
                    Brush.radialGradient(
                        listOf(a2.copy(alpha = 0.22f), Color.Transparent),
                        center = Offset(c.x + r * 0.25f, c.y + r * 0.1f),
                        radius = r * 0.8f,
                    ),
                    radius = r * 0.8f,
                    center = Offset(c.x + r * 0.25f, c.y + r * 0.1f),
                )
            }
            // Rising sparks.
            val sparkAlphaScale = if (dim) 0.25f else 1f
            for (i in 0 until 6) {
                val phase = (clock * (1.6f + i * 0.13f) + i * 0.173f) % 1f
                val angle = (i * 57f + 20f) * (PI.toFloat() / 180f)
                val baseX = c.x + cos(angle) * r * 0.55f
                val baseY = c.y + r * 0.35f + sin(angle) * r * 0.2f
                val yy = baseY - phase * r * 0.75f
                val alpha = when {
                    phase < 0.4f -> phase / 0.4f
                    else -> (1f - phase) / 0.6f
                } * 0.9f * sparkAlphaScale
                val rad = (1.6f + 1.4f * phase) * density
                drawCircle(sparkColors[i].copy(alpha = alpha.coerceIn(0f, 1f) * 0.35f), radius = rad * 2.6f, center = Offset(baseX, yy))
                drawCircle(sparkColors[i].copy(alpha = alpha.coerceIn(0f, 1f)), radius = rad, center = Offset(baseX, yy))
            }
            // Tap ripple.
            val rp = ripple.value
            if (rp < 1f) {
                val rr = r * (0.5f + 0.95f * rp) * 0.8f
                drawCircle(
                    a1.copy(alpha = 0.75f * (1f - rp)),
                    radius = rr,
                    center = c,
                    style = Stroke(width = 3.dp.toPx() * (1f - rp) + 1f),
                )
            }
        }
        Image(
            painter = painterResource(ShadowStyle.powerArt(art)),
            contentDescription = "Shadow VPN",
            contentScale = ContentScale.Fit,
            colorFilter = desat,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val b = breathe
                    translationY = -5.dp.toPx() * b
                    val s = 1f + 0.025f * b
                    scaleX = s
                    scaleY = s
                    alpha = if (dim) 0.82f else 1f
                },
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Small line icons drawn in Canvas (no icon-font dependency).
// ---------------------------------------------------------------------------------------------

enum class ShadowGlyph { PALETTE, SETTINGS, SWAP, CLOCK, DATA, LOGIN, REFRESH, DOWN, UP }

@Composable
fun ShadowIcon(glyph: ShadowGlyph, tint: Color, modifier: Modifier = Modifier, size: Dp = 20.dp) {
    Canvas(modifier = modifier.size(size)) {
        val s = this.size.minDimension
        val sw = s * 0.09f
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (glyph) {
            ShadowGlyph.PALETTE -> {
                drawCircle(tint, radius = s * 0.40f, center = center, style = stroke)
                val dots = listOf(Offset(0.36f, 0.36f), Offset(0.58f, 0.30f), Offset(0.70f, 0.48f), Offset(0.34f, 0.58f))
                dots.forEach { drawCircle(tint, radius = s * 0.065f, center = Offset(it.x * s, it.y * s)) }
                drawCircle(tint, radius = s * 0.09f, center = Offset(0.58f * s, 0.68f * s), style = Stroke(width = sw * 0.8f))
            }
            ShadowGlyph.SETTINGS -> {
                drawCircle(tint, radius = s * 0.14f, center = center, style = stroke)
                for (i in 0 until 8) {
                    val a = i * (PI.toFloat() / 4f)
                    drawLine(
                        tint,
                        Offset(center.x + cos(a) * s * 0.27f, center.y + sin(a) * s * 0.27f),
                        Offset(center.x + cos(a) * s * 0.40f, center.y + sin(a) * s * 0.40f),
                        strokeWidth = sw * 1.3f,
                        cap = StrokeCap.Round,
                    )
                }
                drawCircle(tint, radius = s * 0.28f, center = center, style = stroke)
            }
            ShadowGlyph.SWAP -> {
                arrow(tint, Offset(0.18f * s, 0.36f * s), Offset(0.82f * s, 0.36f * s), sw)
                arrow(tint, Offset(0.82f * s, 0.66f * s), Offset(0.18f * s, 0.66f * s), sw)
            }
            ShadowGlyph.CLOCK -> {
                drawCircle(tint, radius = s * 0.40f, center = center, style = stroke)
                drawLine(tint, center, Offset(center.x, center.y - s * 0.22f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, center, Offset(center.x + s * 0.16f, center.y + s * 0.08f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            ShadowGlyph.DATA -> {
                drawArc(
                    tint, startAngle = -90f, sweepAngle = 270f, useCenter = false,
                    topLeft = Offset(s * 0.12f, s * 0.12f), size = Size(s * 0.76f, s * 0.76f), style = stroke,
                )
                drawArc(
                    tint.copy(alpha = 0.45f), startAngle = 180f, sweepAngle = 90f, useCenter = false,
                    topLeft = Offset(s * 0.12f, s * 0.12f), size = Size(s * 0.76f, s * 0.76f), style = stroke,
                )
            }
            ShadowGlyph.LOGIN -> {
                val p = Path().apply {
                    moveTo(s * 0.55f, s * 0.16f)
                    lineTo(s * 0.80f, s * 0.16f)
                    lineTo(s * 0.80f, s * 0.84f)
                    lineTo(s * 0.55f, s * 0.84f)
                }
                drawPath(p, tint, style = stroke)
                arrow(tint, Offset(0.16f * s, 0.5f * s), Offset(0.62f * s, 0.5f * s), sw)
            }
            ShadowGlyph.REFRESH -> {
                drawArc(
                    tint, startAngle = -60f, sweepAngle = 290f, useCenter = false,
                    topLeft = Offset(s * 0.18f, s * 0.18f), size = Size(s * 0.64f, s * 0.64f), style = stroke,
                )
                val tip = Offset(center.x + cos(-60f * PI.toFloat() / 180f) * s * 0.32f, center.y + sin(-60f * PI.toFloat() / 180f) * s * 0.32f)
                drawLine(tint, tip, Offset(tip.x - s * 0.16f, tip.y - s * 0.02f), strokeWidth = sw, cap = StrokeCap.Round)
                drawLine(tint, tip, Offset(tip.x + s * 0.02f, tip.y + s * 0.16f), strokeWidth = sw, cap = StrokeCap.Round)
            }
            ShadowGlyph.DOWN -> arrow(tint, Offset(0.5f * s, 0.15f * s), Offset(0.5f * s, 0.85f * s), sw)
            ShadowGlyph.UP -> arrow(tint, Offset(0.5f * s, 0.85f * s), Offset(0.5f * s, 0.15f * s), sw)
        }
    }
}

private fun DrawScope.arrow(color: Color, from: Offset, to: Offset, sw: Float) {
    drawLine(color, from, to, strokeWidth = sw, cap = StrokeCap.Round)
    val dx = to.x - from.x
    val dy = to.y - from.y
    val len = kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(0.001f)
    val ux = dx / len
    val uy = dy / len
    val head = len * 0.32f
    val left = Offset(to.x - ux * head - uy * head * 0.75f, to.y - uy * head + ux * head * 0.75f)
    val right = Offset(to.x - ux * head + uy * head * 0.75f, to.y - uy * head - ux * head * 0.75f)
    drawLine(color, to, left, strokeWidth = sw, cap = StrokeCap.Round)
    drawLine(color, to, right, strokeWidth = sw, cap = StrokeCap.Round)
}

