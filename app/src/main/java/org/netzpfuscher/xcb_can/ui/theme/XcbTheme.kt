package org.netzpfuscher.xcb_can.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object XcbColors {
    val Background = Color(0xFF071013)
    val BackgroundElevated = Color(0xFF0A171C)
    val Card = Color(0xFF0D1B20)
    val CardAlt = Color(0xFF11242A)
    val Border = Color(0xFF20363E)
    val Primary = Color(0xFF53D4E8)
    val PrimaryDim = Color(0xFF1D6F7D)
    val OnPrimary = Color(0xFF001F24)
    val Secondary = Color(0xFFF4C76A)
    val Tertiary = Color(0xFF9AD4B4)
    val Good = Color(0xFF47D18C)
    val Warn = Color(0xFFF0B45A)
    val Danger = Color(0xFFF17676)
    val Purple = Color(0xFFC6A6FF)
    val Text = Color(0xFFE6F2F4)
    val TextDim = Color(0xFF9BB0B5)
    val TextMuted = Color(0xFF6C858B)
    val Marker = Color(0xFFF0B45A)

    val Series = listOf(
        Color(0xFF53D4E8),
        Color(0xFFF4C76A),
        Color(0xFFF17676),
        Color(0xFF9AD4B4),
        Color(0xFFC6A6FF),
        Color(0xFFFF9F6E),
        Color(0xFF8CC8FF),
        Color(0xFFE68DB8),
    )

    fun cellColor(ratio: Float): Color {
        val start = Color(0xFF19516B)
        val mid = Color(0xFF2B7C70)
        val end = Color(0xFFD18B35)
        return when {
            ratio <= 0.5f -> lerpColor(start, mid, ratio * 2f)
            else -> lerpColor(mid, end, (ratio - 0.5f) * 2f)
        }
    }

    private fun lerpColor(a: Color, b: Color, t: Float): Color {
        val v = t.coerceIn(0f, 1f)
        return Color(
            red = a.red + (b.red - a.red) * v,
            green = a.green + (b.green - a.green) * v,
            blue = a.blue + (b.blue - a.blue) * v,
            alpha = 1f,
        )
    }
}

private val XcbColorScheme = darkColorScheme(
    primary = XcbColors.Primary,
    onPrimary = XcbColors.OnPrimary,
    primaryContainer = Color(0xFF0B4651),
    onPrimaryContainer = Color(0xFFC4F7FF),
    secondary = XcbColors.Secondary,
    onSecondary = Color(0xFF3D2B00),
    secondaryContainer = Color(0xFF4B390F),
    onSecondaryContainer = Color(0xFFFFE5A9),
    tertiary = XcbColors.Tertiary,
    background = XcbColors.Background,
    onBackground = XcbColors.Text,
    surface = XcbColors.Card,
    onSurface = XcbColors.Text,
    surfaceVariant = XcbColors.CardAlt,
    onSurfaceVariant = XcbColors.TextDim,
    outline = XcbColors.Border,
    outlineVariant = XcbColors.Border,
    error = XcbColors.Danger,
    onError = Color(0xFF3A0000),
    errorContainer = Color(0xFF5B1A1A),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val XcbTypography = Typography(
    headlineLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 30.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.3).sp,
    ),
    headlineMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 31.sp,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.2.sp,
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.3.sp,
    ),
)

val MonoStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 13.sp,
    lineHeight = 19.sp,
)

private val XcbShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

@Composable
fun XcbTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalContentColor provides XcbColors.Text) {
        MaterialTheme(
            colorScheme = XcbColorScheme,
            typography = XcbTypography,
            shapes = XcbShapes,
            content = content,
        )
    }
}
