package io.atlas.forwarder.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object AtlasRadius {
    val sm = 6.dp
    val md = 10.dp
    val lg = 14.dp
}

object AtlasSpacing {
    val xs = 4.dp
    val sm = 8.dp
    val md = 12.dp
    val lg = 16.dp
    val xl = 20.dp
    val xxl = 24.dp
}

data class AtlasTokens(
    val bgBase: Color,
    val bgSurface: Color,
    val bgElevated: Color,
    val bgOverlay: Color,
    val bgHover: Color,
    val accent: Color,
    val accentHover: Color,
    val accentAlt: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val success: Color,
    val warning: Color,
    val danger: Color,
    val info: Color,
    val border: Color,
    val borderStrong: Color,
)

val AtlasDarkTokens = AtlasTokens(
    bgBase = Color(0xFF111315),
    bgSurface = Color(0xFF1D2125),
    bgElevated = Color(0xFF282C31),
    bgOverlay = Color(0xFF1A1D21),
    bgHover = Color(0xFF2A2E33),
    accent = Color(0xFF8FFF00),
    accentHover = Color(0xFF7AE000),
    accentAlt = Color(0xFFFD7557),
    textPrimary = Color(0xFFFFFFFF),
    textSecondary = Color(0xFF8A8F98),
    textMuted = Color(0xFF5A5F66),
    success = Color(0xFF34D399),
    warning = Color(0xFFFBBF24),
    danger = Color(0xFFF87171),
    info = Color(0xFF60A5FA),
    border = Color(0x14FFFFFF),
    borderStrong = Color(0x1FFFFFFF),
)

val LocalAtlasTokens = staticCompositionLocalOf { AtlasDarkTokens }

private val AtlasDarkColorScheme = darkColorScheme(
    primary = AtlasDarkTokens.accent,
    onPrimary = Color(0xFF111315),
    secondary = AtlasDarkTokens.accentAlt,
    onSecondary = Color(0xFF111315),
    background = AtlasDarkTokens.bgBase,
    onBackground = AtlasDarkTokens.textPrimary,
    surface = AtlasDarkTokens.bgSurface,
    onSurface = AtlasDarkTokens.textPrimary,
    surfaceVariant = AtlasDarkTokens.bgElevated,
    onSurfaceVariant = AtlasDarkTokens.textSecondary,
    error = AtlasDarkTokens.danger,
    onError = Color(0xFF111315),
    outline = AtlasDarkTokens.borderStrong,
)

val AtlasTypography = Typography(
    displayLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 48.sp, lineHeight = 52.sp, letterSpacing = (-1.4).sp),
    displayMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 36.sp, lineHeight = 40.sp, letterSpacing = (-1.0).sp),
    displaySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-0.6).sp),
    headlineLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.3).sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 26.sp, letterSpacing = (-0.3).sp),
    headlineSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
    titleLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
    bodyLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
    bodyMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.sp),
    bodySmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.sp),
    labelLarge = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp, letterSpacing = 0.1.sp),
    labelMedium = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.2.sp),
    labelSmall = TextStyle(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.4.sp),
)

@Composable
fun AtlasTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalAtlasTokens provides AtlasDarkTokens) {
        MaterialTheme(
            colorScheme = AtlasDarkColorScheme,
            typography = AtlasTypography,
            content = content,
        )
    }
}
