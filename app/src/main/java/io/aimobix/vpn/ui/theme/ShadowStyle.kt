package io.aimobix.vpn.ui.theme

import androidx.compose.ui.graphics.Color
import io.aimobix.vpn.R

/**
 * Shadow VPN v1.1 presentation tokens: navy surfaces, the dragon artwork for each accent,
 * and a coarse world map used by the location card. Pure UI data — no engine state.
 */
object ShadowStyle {
    // Deep navy / indigo backdrop (never flat black).
    val BgTop = Color(0xFF0B0E1A)
    val BgMid = Color(0xFF141A33)
    val BgBottom = Color(0xFF0E1222)

    val CardFill = Color(0xFF151B34)
    val CardBorder = Color(0xFF2A3352)
    val CardBorderSoft = Color(0x662A3352)

    val TextPrimary = Color(0xFFEEF2FB)
    val TextSecondary = Color(0xFFA3AECB)
    val TextMuted = Color(0xFF6E7899)

    val Online = Color(0xFF34D399)
    val Busy = Color(0xFFFBBF24)
    val Offline = Color(0xFF7E89A8)
    val Error = Color(0xFFFF6B6B)

    /** Primary accent of the active palette (cyan for Neon). */
    val accent1: Color get() = AimobixColors.ActivePalette.mid

    /** Secondary accent of the active palette (violet for Neon). */
    val accent2: Color get() = AimobixColors.ActivePalette.deep

    enum class Art { NEON, CRIMSON, EMERALD, CLASSIC }

    fun artFor(palette: AimobixThemePalette): Art = when (palette.id) {
        "rose", "sunset" -> Art.CRIMSON
        "emerald" -> Art.EMERALD
        "mono" -> Art.CLASSIC
        else -> Art.NEON
    }

    fun powerArt(art: Art): Int = when (art) {
        Art.NEON -> R.drawable.shadow_power_neon
        Art.CRIMSON -> R.drawable.shadow_power_crimson
        Art.EMERALD -> R.drawable.shadow_power_emerald
        Art.CLASSIC -> R.drawable.shadow_power_classic
    }

    fun logoArt(art: Art): Int = when (art) {
        Art.NEON -> R.drawable.shadow_logo_neon
        Art.CRIMSON -> R.drawable.shadow_logo_crimson
        Art.EMERALD -> R.drawable.shadow_logo_emerald
        Art.CLASSIC -> R.drawable.shadow_logo_classic
    }

    /** Animated logo sprite sheet (6 x 5 frames, 400 x 316 px each, 100 ms per frame). Null = static logo. */
    fun splashSheet(art: Art): Int? = when (art) {
        Art.NEON -> R.drawable.shadow_splash_neon_sheet
        Art.CRIMSON -> R.drawable.shadow_splash_crimson_sheet
        Art.EMERALD -> R.drawable.shadow_splash_emerald_sheet
        Art.CLASSIC -> null
    }

    const val SHEET_COLS = 6
    const val SHEET_ROWS = 5
    const val SHEET_FRAMES = 30
    const val SHEET_FRAME_MS = 100L

    /**
     * Equirectangular land mask, 72 x 26 cells: longitude -180..180, latitude 80..-60.
     * Rasterized from public-domain country outlines.
     */
    val WorldRows: List<String> = listOf(
        ".............#.######.##########......##...............###..............",
        "....#......###########...#######..................#################.....",
        "##.#################.##..#####..#.....##################################",
        "...###############..###...##.........##################################.",
        ".........##########.####..........##..##########################...##...",
        "..........###############..........##############################.......",
        "...........#############...........##############################.......",
        "...........###########............##..########################..........",
        "............#########.............#####....#################..##........",
        ".............#######..............##########################............",
        "..............###................###############.###########............",
        "...............####..............###############..###..###..............",
        "..................##.............#############.....#...###..#...........",
        "....................#####........#############..........................",
        "....................######............#######..........##.##............",
        "....................########..........######............#.###.###.......",
        "....................#########.........######....................##......",
        ".....................########.........######.#...............##.#.......",
        "......................######..........#####..#..............######......",
        "......................#####............####................########.....",
        "......................####.............###.................########.....",
        ".....................####..................................#...###......",
        ".....................###.........................................#......",
        ".....................##.................................................",
        ".....................##.................................................",
        "........................................................................",
    )
    const val MAP_LAT_TOP = 80f
    const val MAP_LAT_BOTTOM = -60f

    /** Approximate (lat, lon) of a country's main population centre, for the map dot. */
    private val CountryPoints: Map<String, Pair<Float, Float>> = mapOf(
        "DE" to (50.1f to 8.7f), "NL" to (52.4f to 4.9f), "GB" to (51.5f to -0.1f),
        "FR" to (48.9f to 2.4f), "BE" to (50.8f to 4.4f), "CH" to (47.4f to 8.5f),
        "AT" to (48.2f to 16.4f), "SE" to (59.3f to 18.1f), "NO" to (59.9f to 10.8f),
        "FI" to (60.2f to 24.9f), "DK" to (55.7f to 12.6f), "PL" to (52.2f to 21.0f),
        "CZ" to (50.1f to 14.4f), "IT" to (45.5f to 9.2f), "ES" to (40.4f to -3.7f),
        "PT" to (38.7f to -9.1f), "IE" to (53.3f to -6.3f), "RO" to (44.4f to 26.1f),
        "BG" to (42.7f to 23.3f), "HU" to (47.5f to 19.0f), "UA" to (50.5f to 30.5f),
        "RU" to (55.8f to 37.6f), "TR" to (41.0f to 29.0f), "IR" to (35.7f to 51.4f),
        "AE" to (25.2f to 55.3f), "IL" to (32.1f to 34.8f), "IN" to (19.1f to 72.9f),
        "SG" to (1.35f to 103.8f), "HK" to (22.3f to 114.2f), "JP" to (35.7f to 139.7f),
        "KR" to (37.6f to 127.0f), "TW" to (25.0f to 121.5f), "AU" to (-33.9f to 151.2f),
        "NZ" to (-36.8f to 174.8f), "US" to (39.0f to -95.0f), "CA" to (43.7f to -79.4f),
        "MX" to (19.4f to -99.1f), "BR" to (-23.5f to -46.6f), "AR" to (-34.6f to -58.4f),
        "ZA" to (-26.2f to 28.0f), "EG" to (30.0f to 31.2f), "LU" to (49.6f to 6.1f),
        "LT" to (54.7f to 25.3f), "LV" to (56.9f to 24.1f), "EE" to (59.4f to 24.7f),
        "MD" to (47.0f to 28.9f), "RS" to (44.8f to 20.5f), "GR" to (37.98f to 23.7f),
        "CY" to (35.2f to 33.4f), "IS" to (64.1f to -21.9f), "AM" to (40.2f to 44.5f),
        "GE" to (41.7f to 44.8f), "KZ" to (43.2f to 76.9f), "MY" to (3.1f to 101.7f),
        "TH" to (13.8f to 100.5f), "VN" to (10.8f to 106.7f), "ID" to (-6.2f to 106.8f),
        "PH" to (14.6f to 121.0f), "CL" to (-33.4f to -70.6f), "CO" to (4.7f to -74.1f),
    )

    /** Returns (x, y) in 0..1 map space, or null when the country is unknown. */
    fun mapPointFor(countryCode: String): Pair<Float, Float>? {
        val p = CountryPoints[countryCode.trim().uppercase(java.util.Locale.ROOT)] ?: return null
        val x = (p.second + 180f) / 360f
        val y = (MAP_LAT_TOP - p.first) / (MAP_LAT_TOP - MAP_LAT_BOTTOM)
        return x.coerceIn(0f, 1f) to y.coerceIn(0f, 1f)
    }

    /** Country display name from its ISO code, in the app language (real data, no guessing). */
    fun countryName(countryCode: String, fallback: String, persian: Boolean): String {
        val cc = countryCode.trim()
        if (cc.length != 2) return fallback
        val name = runCatching {
            java.util.Locale("", cc.uppercase(java.util.Locale.ROOT))
                .getDisplayCountry(if (persian) java.util.Locale("fa") else java.util.Locale.ENGLISH)
        }.getOrNull().orEmpty()
        return if (name.isBlank() || name.equals(cc, ignoreCase = true)) fallback.ifBlank { cc.uppercase() } else name
    }
}
