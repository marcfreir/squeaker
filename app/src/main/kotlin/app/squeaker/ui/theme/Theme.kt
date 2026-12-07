package app.squeaker.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squeaker.core.model.Presence

/**
 * Accent palettes the user can pick in Settings. The default comes straight from the
 * Squeaker logo: the bat's purple wings (#BE76F4 → #7338C0 → #452078) fading into its navy body (#121651).
 */
enum class Accent(val label: String, val c300: Color, val c500: Color, val c600: Color, val c700: Color, val c900: Color) {
    SQUEAKER("Squeaker", Color(0xFFD3A9F9), Color(0xFF9B5CE0), Color(0xFF7338C0), Color(0xFF5A2BA3), Color(0xFF1C1858)),
    ORCHID("Orchid", Color(0xFFF0ABFC), Color(0xFFD946EF), Color(0xFFC026D3), Color(0xFFA21CAF), Color(0xFF4A044E)),
    INDIGO("Indigo", Color(0xFFA5B4FC), Color(0xFF6366F1), Color(0xFF4F46E5), Color(0xFF4338CA), Color(0xFF1E1B4B)),
    PLUM("Plum", Color(0xFFD8B4FE), Color(0xFFA855F7), Color(0xFF9333EA), Color(0xFF7E22CE), Color(0xFF3B0764)),
}

@Immutable
data class SqueakerPalette(
    val accent: Accent,
    val dark: Boolean,
    val background: Color,
    val surface: Color,
    val surfaceAlt: Color,
    val border: Color,
    val text: Color,
    val textMuted: Color,
    val bubbleTheirs: Color,
    val tint: Color,
) {
    val primary get() = accent.c600
    val railBrush get() = Brush.verticalGradient(listOf(accent.c700, accent.c900))
    val heroBrush get() = Brush.linearGradient(listOf(accent.c500, accent.c700))
    val bubbleMine get() = Brush.linearGradient(listOf(accent.c500, accent.c700))
}

fun palette(accent: Accent, dark: Boolean) = if (dark) {
    SqueakerPalette(
        accent, true,
        background = Color(0xFF120D1F), surface = Color(0xFF1B1430), surfaceAlt = Color(0xFF251C3F),
        border = Color(0xFF332852), text = Color(0xFFEDE7FB), textMuted = Color(0xFFA89BC8),
        bubbleTheirs = Color(0xFF2A2145), tint = accent.c500.copy(alpha = 0.18f),
    )
} else {
    SqueakerPalette(
        accent, false,
        background = Color(0xFFF6F3FC), surface = Color.White, surfaceAlt = Color(0xFFF1ECFB),
        border = Color(0xFFE6DEF7), text = Color(0xFF1E1433), textMuted = Color(0xFF6E6487),
        bubbleTheirs = Color.White, tint = accent.c300.copy(alpha = 0.28f),
    )
}

val LocalPalette = staticCompositionLocalOf { palette(Accent.SQUEAKER, false) }

object SqueakerTheme {
    val colors: SqueakerPalette @Composable get() = LocalPalette.current
}

fun presenceColor(p: Presence): Color = when (p) {
    Presence.ONLINE -> Color(0xFF22C55E)
    Presence.BUSY -> Color(0xFFEF4444)
    Presence.AWAY, Presence.BE_RIGHT_BACK -> Color(0xFFF59E0B)
    Presence.APPEAR_OFFLINE, Presence.OFFLINE -> Color(0xFF9CA3AF)
}

@Composable
fun SqueakerTheme(accent: Accent = Accent.SQUEAKER, dark: Boolean = false, content: @Composable () -> Unit) {
    val p = palette(accent, dark)
    val scheme = if (dark) {
        darkColorScheme(
            primary = accent.c500, onPrimary = Color.White, primaryContainer = accent.c700,
            secondary = accent.c300, background = p.background, surface = p.surface,
            surfaceVariant = p.surfaceAlt, onSurface = p.text, onBackground = p.text,
            onSurfaceVariant = p.textMuted, outline = p.border,
        )
    } else {
        lightColorScheme(
            primary = accent.c600, onPrimary = Color.White, primaryContainer = accent.c300,
            secondary = accent.c500, background = p.background, surface = p.surface,
            surfaceVariant = p.surfaceAlt, onSurface = p.text, onBackground = p.text,
            onSurfaceVariant = p.textMuted, outline = p.border,
        )
    }
    val type = Typography(
        headlineMedium = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        titleLarge = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.SemiBold),
        titleMedium = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
        bodyLarge = TextStyle(fontSize = 14.5.sp, lineHeight = 21.sp),
        bodyMedium = TextStyle(fontSize = 13.5.sp, lineHeight = 19.sp),
        bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
        labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
        labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp),
    )
    val shapes = Shapes(
        small = RoundedCornerShape(10.dp), medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(20.dp),
    )
    CompositionLocalProvider(LocalPalette provides p) {
        MaterialTheme(colorScheme = scheme, typography = type, shapes = shapes, content = content)
    }
}
