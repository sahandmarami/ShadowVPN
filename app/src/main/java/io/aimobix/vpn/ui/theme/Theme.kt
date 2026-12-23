package io.aimobix.vpn.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.aimobix.vpn.model.AppSettings

/**
 * Curated & custom dynamic theme palette applied globally across:
 *  - Splash screen & canonical vector "A" logo
 *  - Home wordmark, connect medallion, ripples, telemetry chart & active pills
 *  - Bottom dock liquid-glass lens, center "A" orb & iris opening animation
 *  - Settings accordions, switches, chips, borders & ambient background orbs
 *  - Android launcher icon (`<activity-alias>`) outside the app!
 */
data class AimobixThemePalette(
    val id: String,
    val nameFa: String,
    val nameEn: String,
    val bright: Color,
    val mid: Color,
    val primary: Color,
    val deep: Color,
    val ambientGlow: Color,
    val wordmarkHighlight: Color,
    val iconKey: String,
    val isMono: Boolean = false,
)

object AimobixThemePalettes {
    // Default "Neon" palette (Shadow VPN v1.1): cyan + violet, matching the dragon
    // power-button art. Keeps id "amber" so saved preferences and the default launcher
    // activity-alias (LauncherAmber) still match.
    val Amber = AimobixThemePalette(
        id = "amber",
        nameFa = "نئون",
        nameEn = "Neon",
        bright = Color(0xFF9BEBFF),
        mid = Color(0xFF4CD7F6),
        primary = Color(0xFF22B8E6),
        deep = Color(0xFF8B5CF6),
        ambientGlow = Color(0xFF0B1636),
        wordmarkHighlight = Color(0xFFE3F8FF),
        iconKey = "amber",
    )

    val Emerald = AimobixThemePalette(
        id = "emerald",
        nameFa = "زمرد",
        nameEn = "Emerald",
        bright = Color(0xFF86EFC4),
        mid = Color(0xFF34D399),
        primary = Color(0xFF10B981),
        deep = Color(0xFF22D3EE),
        ambientGlow = Color(0xFF05231C),
        wordmarkHighlight = Color(0xFFD1FAE5),
        iconKey = "emerald",
    )

    val Ocean = AimobixThemePalette(
        id = "ocean",
        nameFa = "اقیانوسی",
        nameEn = "Ocean Cyan",
        bright = Color(0xFF7DD3FC),
        mid = Color(0xFF38BDF8),
        primary = Color(0xFF0EA5E9),
        deep = Color(0xFF2563EB),
        ambientGlow = Color(0xFF05182B),
        wordmarkHighlight = Color(0xFFE0F2FE),
        iconKey = "ocean",
    )

    val Violet = AimobixThemePalette(
        id = "violet",
        nameFa = "بنفش سلطنتی",
        nameEn = "Royal Violet",
        bright = Color(0xFFE9D5FF),
        mid = Color(0xFFC084FC),
        primary = Color(0xFF8B5CF6),
        deep = Color(0xFF6D28D9),
        ambientGlow = Color(0xFF1B0C33),
        wordmarkHighlight = Color(0xFFF3E8FF),
        iconKey = "violet",
    )

    val Rose = AimobixThemePalette(
        id = "rose",
        nameFa = "سرخ و طلایی",
        nameEn = "Crimson",
        bright = Color(0xFFFFB4B4),
        mid = Color(0xFFF87171),
        primary = Color(0xFFEF4444),
        deep = Color(0xFFF5B83D),
        ambientGlow = Color(0xFF2A0C12),
        wordmarkHighlight = Color(0xFFFFE4E6),
        iconKey = "rose",
    )

    val Sunset = AimobixThemePalette(
        id = "sunset",
        nameFa = "غروب نئون",
        nameEn = "Sunset Coral",
        bright = Color(0xFFFDE047),
        mid = Color(0xFFFB923C),
        primary = Color(0xFFF43F5E),
        deep = Color(0xFFDB2777),
        ambientGlow = Color(0xFF2B0E1D),
        wordmarkHighlight = Color(0xFFFFE4E6),
        iconKey = "sunset",
    )

    // "Classic": steel / silver with a soft violet edge. Keeps id "mono" (launcher alias).
    val Mono = AimobixThemePalette(
        id = "mono",
        nameFa = "کلاسیک",
        nameEn = "Classic",
        bright = Color(0xFFE6ECF5),
        mid = Color(0xFFA9B8D4),
        primary = Color(0xFF8FA3C4),
        deep = Color(0xFFA78BFA),
        ambientGlow = Color(0xFF141A2B),
        wordmarkHighlight = Color(0xFFF1F5F9),
        iconKey = "mono",
    )

    val Presets: List<AimobixThemePalette> = listOf(Amber, Rose, Emerald, Mono, Ocean, Violet, Sunset)

    /** The four accents the Home header palette button cycles through (Neon is the default). */
    val QuickCycle: List<AimobixThemePalette> = listOf(Amber, Rose, Emerald, Mono)

    fun buildCustom(isMono: Boolean, primaryColor: Color, secondaryColor: Color): AimobixThemePalette {
        // Exact user-selected colors — zero unwanted shifting, tinting, or washing out!
        val c1 = primaryColor
        val c2 = if (isMono) primaryColor else secondaryColor
        val mid = if (isMono) c1 else lerpColor(c1, c2, 0.50f)
        val ambient = darken(mid, 0.16f)
        val iconKey = nearestIconKey(c1)
        return AimobixThemePalette(
            id = "custom",
            nameFa = "سفارشی",
            nameEn = "Custom",
            bright = c1,
            mid = mid,
            primary = c1,
            deep = c2,
            ambientGlow = ambient,
            wordmarkHighlight = c1,
            iconKey = iconKey,
            isMono = isMono,
        )
    }

    fun resolve(settings: AppSettings): AimobixThemePalette {
        if (settings.themeId == "custom") {
            return buildCustom(
                isMono = settings.customThemeMono,
                primaryColor = Color(settings.customThemePrimaryArgb),
                secondaryColor = Color(settings.customThemeSecondaryArgb),
            )
        }
        return Presets.firstOrNull { it.id == settings.themeId } ?: Amber
    }

    /**
     * Picks the closest matching launcher icon alias for any custom HSV color.
     *
     * Custom colors resolve against the dense 15° hue grid (`hue000`..`hue345`) so the
     * launcher icon always lands within 7.5° of the user's exact chosen hue — never a
     * jarringly different color family (the old 6-anchor map sent e.g. yellow-green to
     * the orange icon, which felt random). Desaturated picks use `mono`.
     */
    fun nearestIconKey(color: Color): String {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(color.toArgb(), hsv)
        val hue = hsv[0]
        val sat = hsv[1]
        if (sat < 0.08f) return "mono"
        // Round to the nearest 15° grid step (circular: 357° -> 000°, 352° -> 345°).
        // Locale.ROOT is CRITICAL: on Persian/Arabic system locales the default format()
        // would emit localized digits ("hue۲۴۰") which never matches the manifest
        // component names (ASCII) — silently falling back to the amber alias.
        val grid = (Math.round(hue / 15f) * 15) % 360
        return "hue%03d".format(java.util.Locale.ROOT, grid)
    }

    fun lighten(color: Color, amount: Float): Color {
        val t = amount.coerceIn(0f, 1f)
        return Color(
            red = color.red + (1f - color.red) * t,
            green = color.green + (1f - color.green) * t,
            blue = color.blue + (1f - color.blue) * t,
            alpha = 1f,
        )
    }

    fun darken(color: Color, factor: Float): Color {
        val f = factor.coerceIn(0f, 1f)
        return Color(
            red = color.red * f,
            green = color.green * f,
            blue = color.blue * f,
            alpha = 1f,
        )
    }

    fun lerpColor(a: Color, b: Color, t: Float): Color {
        val f = t.coerceIn(0f, 1f)
        return Color(
            red = a.red + (b.red - a.red) * f,
            green = a.green + (b.green - a.green) * f,
            blue = a.blue + (b.blue - a.blue) * f,
            alpha = 1f,
        )
    }
}

/**
 * Live Compose-observable color palette. Changing [applyPalette] instantly recolors
 * every component, logo, splash, animation, button, border, chart, and glass highlight.
 */
object AimobixColors {
    // Shadow VPN v1.1: deep navy / indigo surfaces instead of flat black.
    val Obsidian = Color(0xFF0B0E1A)
    val DeepSurface = Color(0xFF0E1222)
    val CardSurface = Color(0xFF141A31)
    val GlassSurface = Color(0xCC161C36)
    val BorderSubtle = Color(0xFF2A3352)

    var AmberGold by mutableStateOf(AimobixThemePalettes.Amber.bright)
        private set
    var AmberMid by mutableStateOf(AimobixThemePalettes.Amber.mid)
        private set
    var FlameOrange by mutableStateOf(AimobixThemePalettes.Amber.primary)
        private set
    var EmberRed by mutableStateOf(AimobixThemePalettes.Amber.deep)
        private set
    var AmbientGlow by mutableStateOf(AimobixThemePalettes.Amber.ambientGlow)
        private set
    var WordmarkHighlight by mutableStateOf(AimobixThemePalettes.Amber.wordmarkHighlight)
        private set
    var BorderGlow by mutableStateOf(AimobixThemePalettes.Amber.primary.copy(alpha = 0.34f))
        private set
    var OnPrimary by mutableStateOf(Color(0xFF07080C))
        private set
    var ActivePalette by mutableStateOf(AimobixThemePalettes.Amber)
        private set

    val ConnectedGreen = Color(0xFF34D399)
    val ErrorRed = Color(0xFFFF5A5F)

    val TextPrimary = Color(0xFFEEF2FB)
    val TextSecondary = Color(0xFFA3AECB)
    val TextMuted = Color(0xFF6E7899)

    fun applyPalette(palette: AimobixThemePalette) {
        ActivePalette = palette
        AmberGold = palette.bright
        AmberMid = palette.mid
        FlameOrange = palette.primary
        EmberRed = palette.deep
        AmbientGlow = palette.ambientGlow
        WordmarkHighlight = palette.wordmarkHighlight
        BorderGlow = palette.primary.copy(alpha = 0.34f)
        OnPrimary = contrastOn(palette.primary)
    }

    fun contrastOn(background: Color): Color =
        if (background.luminance() > 0.45f) Color(0xFF07080C) else Color.White
}

/** Vazirmatn (SIL OFL 1.1, bundled in res/font) — clean Persian + Latin UI face. */
val ShadowFontFamily: FontFamily = FontFamily(
    Font(io.aimobix.vpn.R.font.vazirmatn_regular, FontWeight.Normal),
    Font(io.aimobix.vpn.R.font.vazirmatn_medium, FontWeight.Medium),
    Font(io.aimobix.vpn.R.font.vazirmatn_semibold, FontWeight.SemiBold),
    Font(io.aimobix.vpn.R.font.vazirmatn_bold, FontWeight.Bold),
    Font(io.aimobix.vpn.R.font.vazirmatn_bold, FontWeight.ExtraBold),
)

private fun Typography.withFamily(family: FontFamily): Typography = Typography(
    displayLarge = displayLarge.copy(fontFamily = family),
    displayMedium = displayMedium.copy(fontFamily = family),
    displaySmall = displaySmall.copy(fontFamily = family),
    headlineLarge = headlineLarge.copy(fontFamily = family),
    headlineMedium = headlineMedium.copy(fontFamily = family),
    headlineSmall = headlineSmall.copy(fontFamily = family),
    titleLarge = titleLarge.copy(fontFamily = family),
    titleMedium = titleMedium.copy(fontFamily = family),
    titleSmall = titleSmall.copy(fontFamily = family),
    bodyLarge = bodyLarge.copy(fontFamily = family),
    bodyMedium = bodyMedium.copy(fontFamily = family),
    bodySmall = bodySmall.copy(fontFamily = family),
    labelLarge = labelLarge.copy(fontFamily = family),
    labelMedium = labelMedium.copy(fontFamily = family),
    labelSmall = labelSmall.copy(fontFamily = family),
)

private val AimobixTypographyBase = Typography(
    headlineLarge = TextStyle(
        fontSize = 30.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.6).sp,
        color = AimobixColors.TextPrimary,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.sp,
        color = AimobixColors.TextPrimary,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 20.sp,
        color = AimobixColors.TextSecondary,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.4.sp,
        color = AimobixColors.TextSecondary,
    ),
    labelSmall = TextStyle(
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
        color = AimobixColors.TextMuted,
    ),
)

private val AimobixTypography = AimobixTypographyBase.withFamily(ShadowFontFamily)

@Composable
fun AimobixTheme(
    palette: AimobixThemePalette = AimobixColors.ActivePalette,
    content: @Composable () -> Unit,
) {
    AimobixColors.applyPalette(palette)
    val onPrimary = if (palette.primary.luminance() > 0.5f) Color(0xFF0A0A0E) else Color(0xFFFFFFFF)
    val scheme = darkColorScheme(
        primary = palette.primary,
        onPrimary = onPrimary,
        secondary = palette.mid,
        background = AimobixColors.Obsidian,
        onBackground = AimobixColors.TextPrimary,
        surface = AimobixColors.CardSurface,
        onSurface = AimobixColors.TextPrimary,
        surfaceVariant = AimobixColors.DeepSurface,
        onSurfaceVariant = AimobixColors.TextSecondary,
        outline = AimobixColors.BorderSubtle,
        error = AimobixColors.ErrorRed,
    )
    MaterialTheme(
        colorScheme = scheme,
        typography = AimobixTypography,
        content = content,
    )
}
