package app.orbit

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Calm, minimal palette from the website mockups (design/mockups/DESIGN-SPEC.md):
 * one teal accent, white (light) or near-black (dark) screens, red only for SOS.
 */
object OrbitColors {
    val Accent = Color(0xFF0F9D8A)
    val AccentDark = Color(0xFF3CC7B0)
    val Sos = Color(0xFFE5484D)
    val Amber = Color(0xFFF59E0B)
    val Indigo = Color(0xFF5B6CFF)
    val Paused = Color(0xFF8A8F98)
    val Avatar = listOf(
        Color(0xFF0F9D8A), Color(0xFF5B6CFF), Color(0xFFF59E0B), Color(0xFFEC4899),
        Color(0xFF8B5CF6), Color(0xFF10B981), Color(0xFF3B82F6), Color(0xFFEF6C4D),
    )
    fun forId(id: String) = Avatar[(id.hashCode() and 0x7fffffff) % Avatar.size]
}

/** The spec's colour tokens for the current light/dark mode. Read with [Orbit.c]. */
@Immutable
data class OrbitPalette(
    val dark: Boolean,
    /** Screen and sheet background. */
    val screen: Color,
    /** Tiles, tags, segmented track, round icon buttons. */
    val screen2: Color,
    /** Titles, primary text. */
    val ink: Color,
    /** Body text, battery %, tag text. */
    val ink2: Color,
    /** Subtitles, timestamps, captions. */
    val ink3: Color,
    /** Row dividers, hairline borders. */
    val line: Color,
    /** Sheet grabber, ring tracks. */
    val line2: Color,
    val accent: Color,
    /** Accent text and place icons. */
    val accentInk: Color,
    /** Place icon tile background. */
    val accentSoft: Color,
    /** Floating chips over the map (see-through). */
    val glass: Color,
)

private val LightPalette = OrbitPalette(
    dark = false,
    screen = Color(0xFFFFFFFF), screen2 = Color(0xFFF3F5F7),
    ink = Color(0xFF0D1015), ink2 = Color(0xFF4A5260), ink3 = Color(0xFF8A93A0),
    line = Color(0xFF0D1015).copy(alpha = 0.08f), line2 = Color(0xFF0D1015).copy(alpha = 0.14f),
    accent = OrbitColors.Accent, accentInk = Color(0xFF0B7C6D), accentSoft = Color(0xFFD7F3EE),
    glass = Color.White.copy(alpha = 0.66f),
)

private val DarkPalette = OrbitPalette(
    dark = true,
    screen = Color(0xFF0E1013), screen2 = Color(0xFF181B20),
    ink = Color(0xFFEEF0F3), ink2 = Color(0xFFA4ABB6), ink3 = Color(0xFF6A7280),
    line = Color.White.copy(alpha = 0.08f), line2 = Color.White.copy(alpha = 0.14f),
    accent = OrbitColors.AccentDark, accentInk = Color(0xFF7BE3D1), accentSoft = OrbitColors.AccentDark.copy(alpha = 0.14f),
    glass = Color(0xFF121519).copy(alpha = 0.62f),
)

val LocalOrbitPalette = staticCompositionLocalOf { LightPalette }

object Orbit {
    val c: OrbitPalette
        @Composable @ReadOnlyComposable get() = LocalOrbitPalette.current
}

private fun scheme(p: OrbitPalette) = if (p.dark) darkColorScheme(
    primary = p.accent, onPrimary = Color.White,
    primaryContainer = p.accentSoft, onPrimaryContainer = p.accentInk,
    secondaryContainer = p.screen2, onSecondaryContainer = p.ink,
    background = p.screen, onBackground = p.ink, surface = p.screen, onSurface = p.ink,
    surfaceContainerLow = p.screen, surfaceContainer = p.screen, surfaceContainerHigh = p.screen,
    surfaceVariant = p.screen2, onSurfaceVariant = p.ink2,
    outline = p.line2, outlineVariant = p.line, error = OrbitColors.Sos,
) else lightColorScheme(
    primary = p.accent, onPrimary = Color.White,
    primaryContainer = p.accentSoft, onPrimaryContainer = p.accentInk,
    secondaryContainer = p.screen2, onSecondaryContainer = p.ink,
    background = p.screen, onBackground = p.ink, surface = p.screen, onSurface = p.ink,
    surfaceContainerLow = p.screen, surfaceContainer = p.screen, surfaceContainerHigh = p.screen,
    surfaceVariant = p.screen2, onSurfaceVariant = p.ink2,
    outline = p.line2, outlineVariant = p.line, error = OrbitColors.Sos,
)

private val OrbitShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(19.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** Inter, bundled (Latin subset), as in the mockups: Roboto is wider and rounder. */
val Inter = androidx.compose.ui.text.font.FontFamily(
    androidx.compose.ui.text.font.Font(R.font.inter_regular, androidx.compose.ui.text.font.FontWeight.Normal),
    androidx.compose.ui.text.font.Font(R.font.inter_medium, androidx.compose.ui.text.font.FontWeight.Medium),
    androidx.compose.ui.text.font.Font(R.font.inter_semibold, androidx.compose.ui.text.font.FontWeight.SemiBold),
    androidx.compose.ui.text.font.Font(R.font.inter_bold, androidx.compose.ui.text.font.FontWeight.Bold),
    androidx.compose.ui.text.font.Font(R.font.inter_extrabold, androidx.compose.ui.text.font.FontWeight.ExtraBold),
)

private val OrbitTypography = androidx.compose.material3.Typography().let { t ->
    androidx.compose.material3.Typography(
        displayLarge = t.displayLarge.copy(fontFamily = Inter), displayMedium = t.displayMedium.copy(fontFamily = Inter),
        displaySmall = t.displaySmall.copy(fontFamily = Inter), headlineLarge = t.headlineLarge.copy(fontFamily = Inter),
        headlineMedium = t.headlineMedium.copy(fontFamily = Inter), headlineSmall = t.headlineSmall.copy(fontFamily = Inter),
        titleLarge = t.titleLarge.copy(fontFamily = Inter), titleMedium = t.titleMedium.copy(fontFamily = Inter),
        titleSmall = t.titleSmall.copy(fontFamily = Inter), bodyLarge = t.bodyLarge.copy(fontFamily = Inter),
        bodyMedium = t.bodyMedium.copy(fontFamily = Inter), bodySmall = t.bodySmall.copy(fontFamily = Inter),
        labelLarge = t.labelLarge.copy(fontFamily = Inter), labelMedium = t.labelMedium.copy(fontFamily = Inter),
        labelSmall = t.labelSmall.copy(fontFamily = Inter),
    )
}

/** Sheets: 24 dp top corners (spec: bottom sheet). */
val SheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)

/** Light, dark or follow the phone (Settings → Appearance). Saved in the "orbit" prefs. */
object Appearance {
    const val SYSTEM = "system"; const val LIGHT = "light"; const val DARK = "dark"
    val mode = kotlinx.coroutines.flow.MutableStateFlow(SYSTEM)
    fun load(ctx: android.content.Context) {
        mode.value = ctx.getSharedPreferences("orbit", android.content.Context.MODE_PRIVATE).getString("appearance", SYSTEM) ?: SYSTEM
    }
    fun set(ctx: android.content.Context, m: String) {
        ctx.getSharedPreferences("orbit", android.content.Context.MODE_PRIVATE).edit().putString("appearance", m).apply()
        mode.value = m
    }
}

/** Whether Orbit is drawn dark right now (the Appearance choice, or the phone's setting). */
@Composable
fun orbitIsDark(): Boolean {
    val m by Appearance.mode.collectAsState()
    return when (m) { Appearance.LIGHT -> false; Appearance.DARK -> true; else -> isSystemInDarkTheme() }
}

@Composable
fun OrbitTheme(content: @Composable () -> Unit) {
    val p = if (orbitIsDark()) DarkPalette else LightPalette
    CompositionLocalProvider(LocalOrbitPalette provides p) {
        MaterialTheme(colorScheme = scheme(p), shapes = OrbitShapes, typography = OrbitTypography, content = content)
    }
}
