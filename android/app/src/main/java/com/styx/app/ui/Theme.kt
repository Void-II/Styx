package com.styx.app.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.styx.app.model.AppSettings

// Seed palette used when dynamic color is off or unavailable (pre-Android 12).
private val SeedPrimary = Color(0xFF2F6BFF)
private val SeedSecondary = Color(0xFF5B6ABF)
private val SeedTertiary = Color(0xFF00897B)

private val LightScheme = lightColorScheme(
    primary = SeedPrimary,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE6FF),
    onPrimaryContainer = Color(0xFF0A1F52),
    secondary = SeedSecondary,
    tertiary = SeedTertiary,
    background = Color(0xFFF6F7FB),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE4E7F0),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFAEC2FF),
    onPrimary = Color(0xFF0A2A6B),
    primaryContainer = Color(0xFF24479E),
    onPrimaryContainer = Color(0xFFDCE6FF),
    secondary = Color(0xFFBCC4EA),
    tertiary = Color(0xFF7FD8CC),
    background = Color(0xFF101218),
    surface = Color(0xFF171A22),
    surfaceVariant = Color(0xFF262B38),
)

private fun ColorScheme.amoled(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceVariant = Color(0xFF101010),
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF050505),
    surfaceContainer = Color(0xFF0A0A0A),
    surfaceContainerHigh = Color(0xFF121212),
    surfaceContainerHighest = Color(0xFF1A1A1A),
)

private val FlShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun StyxTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val dark = when (settings.themeMode) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val context = LocalContext.current
    var scheme = if (settings.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (dark) DarkScheme else LightScheme
    }
    if (dark && settings.amoled) scheme = scheme.amoled()

    MaterialTheme(
        colorScheme = scheme,
        shapes = FlShapes,
        typography = Typography(),
        content = content,
    )
}
