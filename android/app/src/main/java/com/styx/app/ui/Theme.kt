package com.styx.app.ui

import android.os.Build
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.styx.app.model.AppSettings

/**
 * FlClash/prism_ui design language, recreated originally:
 * structure from tone levels (page -> card -> block), near-gray surfaces,
 * color only for state and the one primary action, continuous corners,
 * iOS type scale, no ripple. Styx identity stays monochrome (black/white S);
 * dynamic color, when on, seeds only the primary.
 */

// No M3 ripple: press feedback is a tone step / elastic scale instead.
private object NoIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        object : Modifier.Node(), DrawModifierNode {
            override fun ContentDrawScope.draw() {
                drawContent()
            }
        }

    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = System.identityHashCode(this)
}

private fun lightScheme(primary: Color, onPrimary: Color): ColorScheme = lightColorScheme(
    primary = primary,
    onPrimary = onPrimary,
    primaryContainer = Color(0xFFE8E8EC),
    onPrimaryContainer = Color(0xFF111114),
    secondary = Color(0xFF5A5A62),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE8E8EC),
    onSecondaryContainer = Color(0xFF111114),
    tertiary = Color(0xFF5A5A62),
    background = Color(0xFFF2F2F4),          // page, tone ~94
    onBackground = Color(0xFF111114),
    surface = Color(0xFFFCFCFD),             // card, tone ~98
    onSurface = Color(0xFF111114),
    surfaceVariant = Color(0xFFF2F2F4),      // block
    onSurfaceVariant = Color(0xFF6E6E76),
    surfaceContainerLowest = Color(0xFFFCFCFD),
    surfaceContainerLow = Color(0xFFFCFCFD),
    surfaceContainer = Color(0xFFF6F6F8),
    surfaceContainerHigh = Color(0xFFF2F2F4),
    surfaceContainerHighest = Color(0xFFECECF0),
    outline = Color(0xFFC6C6CC),
    outlineVariant = Color(0xFFDCDCE2),
    error = Color(0xFFFF3B30),
    onError = Color.White,
    errorContainer = Color(0xFFFFE3E0),
    onErrorContainer = Color(0xFF7A0C06),
)

private fun darkScheme(primary: Color, onPrimary: Color, amoled: Boolean): ColorScheme =
    darkColorScheme(
        primary = primary,
        onPrimary = onPrimary,
        primaryContainer = Color(0xFF2A2A30),
        onPrimaryContainer = Color(0xFFF5F5F7),
        secondary = Color(0xFFAEAEB8),
        onSecondary = Color(0xFF111114),
        secondaryContainer = Color(0xFF2A2A30),
        onSecondaryContainer = Color(0xFFF5F5F7),
        tertiary = Color(0xFFAEAEB8),
        background = if (amoled) Color.Black else Color(0xFF0B0B0D),
        onBackground = Color(0xFFF5F5F7),
        surface = if (amoled) Color(0xFF0A0A0C) else Color(0xFF17171A),
        onSurface = Color(0xFFF5F5F7),
        surfaceVariant = if (amoled) Color(0xFF141417) else Color(0xFF202024),
        onSurfaceVariant = Color(0xFF9C9CA6),
        surfaceContainerLowest = if (amoled) Color.Black else Color(0xFF101013),
        surfaceContainerLow = if (amoled) Color(0xFF0A0A0C) else Color(0xFF17171A),
        surfaceContainer = if (amoled) Color(0xFF111114) else Color(0xFF1C1C20),
        surfaceContainerHigh = if (amoled) Color(0xFF17171A) else Color(0xFF232328),
        surfaceContainerHighest = if (amoled) Color(0xFF1E1E22) else Color(0xFF2A2A30),
        outline = Color(0xFF48484F),
        outlineVariant = Color(0xFF2E2E34),
        error = Color(0xFFFF453A),
        onError = Color.White,
        errorContainer = Color(0xFF4A120E),
        onErrorContainer = Color(0xFFFFD9D6),
    )

private val FlShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

// iOS Dynamic Type scale (prism_ui tokens), tabular figures where it matters.
private val FlTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal,
        fontSize = 40.sp, lineHeight = 44.sp, fontFeatureSettings = "tnum",
    ),
    displayMedium = TextStyle(
        fontWeight = FontWeight.Normal, fontSize = 34.sp, lineHeight = 41.sp,
        fontFeatureSettings = "tnum",
    ),
    headlineLarge = TextStyle(
        fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 34.sp,
    ),
    headlineMedium = TextStyle(
        fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 30.sp,
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.Normal, fontSize = 20.sp, lineHeight = 25.sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp,
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp,
        fontFeatureSettings = "tnum",
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 13.sp,
    ),
)

@Composable
fun StyxTheme(settings: AppSettings, content: @Composable () -> Unit) {
    val dark = when (settings.themeMode) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val context = LocalContext.current
    // Dynamic color seeds the primary only; surfaces stay near-gray.
    val dynamic = if (settings.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        null
    }
    val scheme = if (dark) {
        darkScheme(
            primary = dynamic?.primary ?: Color(0xFFF5F5F7),
            onPrimary = dynamic?.onPrimary ?: Color(0xFF111114),
            amoled = settings.amoled,
        )
    } else {
        lightScheme(
            primary = dynamic?.primary ?: Color(0xFF111114),
            onPrimary = dynamic?.onPrimary ?: Color.White,
        )
    }

    CompositionLocalProvider(LocalIndication provides NoIndication) {
        MaterialTheme(
            colorScheme = scheme,
            shapes = FlShapes,
            typography = FlTypography,
            content = content,
        )
    }
}
