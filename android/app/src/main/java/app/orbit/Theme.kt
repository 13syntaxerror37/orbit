package app.orbit

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Calm, minimal palette: one teal accent, soft neutral surfaces, red only for SOS. */
object OrbitColors {
    val Accent = Color(0xFF0F9D8A)
    val AccentDark = Color(0xFF4FD1BC)
    val Sos = Color(0xFFE5484D)
    val Paused = Color(0xFF8A8F98)
    val Avatar = listOf(
        Color(0xFF0F9D8A), Color(0xFF5B6CFF), Color(0xFFF59E0B), Color(0xFFEC4899),
        Color(0xFF8B5CF6), Color(0xFF10B981), Color(0xFF3B82F6), Color(0xFFEF6C4D),
    )
    fun forId(id: String) = Avatar[(id.hashCode() and 0x7fffffff) % Avatar.size]
}

private val Light = lightColorScheme(
    primary = OrbitColors.Accent, onPrimary = Color.White,
    primaryContainer = Color(0xFFD7F3EE), onPrimaryContainer = Color(0xFF00382F),
    secondaryContainer = Color(0xFFF1F3F5), onSecondaryContainer = Color(0xFF1C1F23),
    background = Color(0xFFF7F8FA), surface = Color.White, onSurface = Color(0xFF15181C),
    surfaceVariant = Color(0xFFF1F3F5), onSurfaceVariant = Color(0xFF6B7280),
    outline = Color(0xFFE3E6EA), error = OrbitColors.Sos,
)

private val Dark = darkColorScheme(
    primary = OrbitColors.AccentDark, onPrimary = Color(0xFF00201A),
    primaryContainer = Color(0xFF0B3F37), onPrimaryContainer = Color(0xFFB8F0E5),
    secondaryContainer = Color(0xFF23272D), onSecondaryContainer = Color(0xFFE6E8EB),
    background = Color(0xFF0E1013), surface = Color(0xFF16191D), onSurface = Color(0xFFECEEF1),
    surfaceVariant = Color(0xFF1E2227), onSurfaceVariant = Color(0xFF9AA1AB),
    outline = Color(0xFF2A2F36), error = OrbitColors.Sos,
)

private val OrbitShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun OrbitTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        shapes = OrbitShapes,
        content = content,
    )
}
