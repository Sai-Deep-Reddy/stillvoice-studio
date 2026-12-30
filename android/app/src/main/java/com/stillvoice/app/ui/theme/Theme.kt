package com.stillvoice.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = BrassAccent,
    onPrimary = OnBrassDark,
    primaryContainer = BrassContainerDark,
    onPrimaryContainer = OnBrassContainerDark,
    secondary = PatinaTeal,
    onSecondary = OnTealDark,
    secondaryContainer = TealContainerDark,
    onSecondaryContainer = OnTealContainerDark,
    tertiary = EmberAccent,
    onTertiary = OnEmber,
    tertiaryContainer = EmberContainerDark,
    onTertiaryContainer = OnEmberContainerDark,
    background = SlateBackground,
    onBackground = IvoryText,
    surface = SlateBackground,
    onSurface = IvoryText,
    surfaceVariant = SlateSurfaceElevated,
    onSurfaceVariant = MutedSlateText,
    surfaceContainerLowest = SlateSurfaceDim,
    surfaceContainerLow = SlateSurfaceCard,
    surfaceContainer = SlateSurfaceElevated,
    surfaceContainerHigh = SlateSurfaceHigh,
    surfaceContainerHighest = SlateSurfaceHigh,
    outline = MutedSlateText,
    outlineVariant = SlateBorder,
    error = ErrorDark,
    onError = EmberContainerDark,
    errorContainer = ErrorContainerDark,
    onErrorContainer = OnEmberContainerDark,
)

private val LightColorScheme = lightColorScheme(
    primary = BrassLight,
    onPrimary = OnBrassLight,
    primaryContainer = BrassContainerLight,
    onPrimaryContainer = OnBrassContainerLight,
    secondary = TealLight,
    onSecondary = OnTealLight,
    secondaryContainer = TealContainerLight,
    onSecondaryContainer = OnTealContainerLight,
    tertiary = EmberLight,
    onTertiary = OnEmber,
    tertiaryContainer = EmberContainerLight,
    onTertiaryContainer = OnEmberContainerLight,
    background = PaperBackground,
    onBackground = CharcoalText,
    surface = PaperBackground,
    onSurface = CharcoalText,
    surfaceVariant = PaperSurfaceElevated,
    onSurfaceVariant = MutedCharcoalText,
    surfaceContainerLowest = PaperSurfaceCard,
    surfaceContainerLow = PaperSurfaceCard,
    surfaceContainer = PaperSurfaceElevated,
    surfaceContainerHigh = PaperSurfaceHigh,
    surfaceContainerHighest = PaperSurfaceHigh,
    outline = MutedCharcoalText,
    outlineVariant = PaperBorder,
    error = ErrorLight,
    onError = OnEmber,
    errorContainer = ErrorContainerLight,
    onErrorContainer = OnEmberContainerLight,
)

val StillVoiceShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

val LocalStillVoiceColors = staticCompositionLocalOf { DarkStillVoiceColors }

object StillVoiceTheme {
    val colors: StillVoiceColors
        @Composable
        @ReadOnlyComposable
        get() = LocalStillVoiceColors.current
}

@Composable
fun StillVoiceTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val svColors = if (darkTheme) DarkStillVoiceColors else LightStillVoiceColors
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    CompositionLocalProvider(LocalStillVoiceColors provides svColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = StillVoiceTypography,
            shapes = StillVoiceShapes,
            content = content,
        )
    }
}
