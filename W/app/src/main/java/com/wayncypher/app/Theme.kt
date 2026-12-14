package com.wayncypher.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.delay

class Palette(val name: String, val primary: Color, val secondary: Color, val bg: Color)

val Palettes = listOf(
    Palette("Neon Cyan", Color(0xFF00E5FF), Color(0xFF7C4DFF), Color(0xFF05070D)),
    Palette("Crimson Night", Color(0xFFFF2D55), Color(0xFFFF9500), Color(0xFF0D0507)),
    Palette("Violet Haze", Color(0xFFB388FF), Color(0xFFFF4081), Color(0xFF0A0614)),
    Palette("Gold AMOLED", Color(0xFFFFD54F), Color(0xFFFF6F00), Color(0xFF000000)),
    Palette("Emerald", Color(0xFF1DE9B6), Color(0xFF00B0FF), Color(0xFF020B09)),
    Palette("Hot Pink", Color(0xFFFF4DB8), Color(0xFF536DFE), Color(0xFF0C0510))
)

val Fonts = listOf(
    "Default" to FontFamily.Default, "Sans" to FontFamily.SansSerif, "Serif" to FontFamily.Serif,
    "Mono" to FontFamily.Monospace, "Cursive" to FontFamily.Cursive
)

@Composable
fun WayTheme(pal: Int, font: Int, content: @Composable () -> Unit) {
    val p = Palettes[pal.coerceIn(0, Palettes.lastIndex)]
    val ff = Fonts[font.coerceIn(0, Fonts.lastIndex)].second
    val b = Typography()
    val typo = Typography(
        displayLarge = b.displayLarge.copy(fontFamily = ff), headlineMedium = b.headlineMedium.copy(fontFamily = ff),
        headlineSmall = b.headlineSmall.copy(fontFamily = ff), titleLarge = b.titleLarge.copy(fontFamily = ff),
        titleMedium = b.titleMedium.copy(fontFamily = ff), titleSmall = b.titleSmall.copy(fontFamily = ff),
        bodyLarge = b.bodyLarge.copy(fontFamily = ff), bodyMedium = b.bodyMedium.copy(fontFamily = ff),
        bodySmall = b.bodySmall.copy(fontFamily = ff), labelLarge = b.labelLarge.copy(fontFamily = ff),
        labelMedium = b.labelMedium.copy(fontFamily = ff), labelSmall = b.labelSmall.copy(fontFamily = ff)
    )
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = p.primary, secondary = p.secondary, tertiary = p.secondary, background = p.bg, surface = p.bg,
            onBackground = Color.White, onSurface = Color.White, onPrimary = Color.Black,
            surfaceVariant = Color(0xFF1E1E26), primaryContainer = p.primary.copy(alpha = .25f)
        ),
        typography = typo, content = content
    )
}

/** Subtle smooth entrance that avoids aggressive layout jumps during fast scrolling. */
fun Modifier.entrance(index: Int): Modifier = composed {
    val a = remember { Animatable(0.75f) }
    LaunchedEffect(Unit) {
        if (index < 12) delay((index % 6) * 20L)
        a.animateTo(1f, tween(180))
    }
    graphicsLayer {
        alpha = a.value
        translationY = (1f - a.value) * 24f
    }
}

class WallPreset(val name: String, val colors: List<Color>, val stars: Boolean)

val WallPresets = listOf(
    WallPreset("Night Sky", listOf(Color(0xFF0B1030), Color(0xFF2A1B5E), Color(0xFF0A0A1A)), true),
    WallPreset("Aurora", listOf(Color(0xFF021A1A), Color(0xFF0B5D5A), Color(0xFF0A1F3A)), true),
    WallPreset("Sunset", listOf(Color(0xFF1B1035), Color(0xFFB23A5E), Color(0xFFFF9A5C)), false),
    WallPreset("Ocean", listOf(Color(0xFF021B33), Color(0xFF0B4F8A), Color(0xFF021024)), true),
    WallPreset("Crimson", listOf(Color(0xFF1A0508), Color(0xFF7A1230), Color(0xFF0D0507)), false),
    WallPreset("Midnight", listOf(Color(0xFF000000), Color(0xFF12121C), Color(0xFF000000)), true)
)

val AnimThemes = listOf("Cosmic Drift", "Pulse Rings", "Spectrum Wave", "Vinyl Glow", "Calm Fade")
