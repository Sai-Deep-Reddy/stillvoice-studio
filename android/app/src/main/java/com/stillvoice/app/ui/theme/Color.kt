package com.stillvoice.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

// Dark sanctuary palette (DESIGN.md aligned)
val SlateBackground = Color(0xFF121416)
val SlateSurfaceDim = Color(0xFF0C0E10)
val SlateSurfaceCard = Color(0xFF1A1D21)
val SlateSurfaceElevated = Color(0xFF22262C)
val SlateSurfaceHigh = Color(0xFF282C33)
val SlateBorder = Color(0xFF46505C)
val SlateBorderSubtle = Color(0xFF353D47)

val IvoryText = Color(0xFFF2EFE9)
val MutedSlateText = Color(0xFFB2BAC4)

val BrassAccent = Color(0xFFE6C275)
val BrassDark = Color(0xFFC4A259)
val OnBrassDark = Color(0xFF332400)
val BrassContainerDark = Color(0xFF332915)
val OnBrassContainerDark = Color(0xFFF6DFAB)

val PatinaTeal = Color(0xFFA0CFCD)
val OnTealDark = Color(0xFF003736)
val TealContainerDark = Color(0xFF1E4E4C)
val OnTealContainerDark = Color(0xFFBBECE9)

val EmberAccent = Color(0xFFB84A24)
val OnEmber = Color(0xFFFFFFFF)
val EmberContainerDark = Color(0xFF4A1D0D)
val OnEmberContainerDark = Color(0xFFFFDAD0)

val SuccessDark = Color(0xFF6B9E78)
val ErrorDark = Color(0xFFFFB4AB)
val ErrorContainerDark = Color(0xFF93000A)

// Light warm-paper palette
val PaperBackground = Color(0xFFF7F5F0)
val PaperSurfaceDim = Color(0xFFEFECE5)
val PaperSurfaceCard = Color(0xFFFFFFFF)
val PaperSurfaceElevated = Color(0xFFF2EFE8)
val PaperSurfaceHigh = Color(0xFFE7E2D8)
val PaperBorder = Color(0xFFB5ADA0)
val PaperBorderSubtle = Color(0xFFCDC6B8)

val CharcoalText = Color(0xFF1B1E22)
val MutedCharcoalText = Color(0xFF464D56)

val BrassLight = Color(0xFF9A7222)
val OnBrassLight = Color(0xFFFFFFFF)
val BrassContainerLight = Color(0xFFF5EBD2)
val OnBrassContainerLight = Color(0xFF3A2900)

val TealLight = Color(0xFF246A67)
val OnTealLight = Color(0xFFFFFFFF)
val TealContainerLight = Color(0xFFDCF0EF)
val OnTealContainerLight = Color(0xFF0A3230)

val EmberLight = Color(0xFFA83E1B)
val EmberContainerLight = Color(0xFFFADFD6)
val OnEmberContainerLight = Color(0xFF421506)

val SuccessLight = Color(0xFF3B734B)
val ErrorLight = Color(0xFFBA1A1A)
val ErrorContainerLight = Color(0xFFFFDAD6)

@Immutable
data class StillVoiceColors(
    val isDark: Boolean,
    val background: Color,
    val surfaceDim: Color,
    val surfaceCard: Color,
    val surfaceElevated: Color,
    val surfaceHigh: Color,
    val border: Color,
    val borderSubtle: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val brass: Color,
    val onBrass: Color,
    val brassContainer: Color,
    val onBrassContainer: Color,
    val teal: Color,
    val onTeal: Color,
    val tealContainer: Color,
    val onTealContainer: Color,
    val ember: Color,
    val onEmber: Color,
    val emberContainer: Color,
    val onEmberContainer: Color,
    val success: Color,
    val error: Color,
)

val DarkStillVoiceColors = StillVoiceColors(
    isDark = true,
    background = SlateBackground,
    surfaceDim = SlateSurfaceDim,
    surfaceCard = SlateSurfaceCard,
    surfaceElevated = SlateSurfaceElevated,
    surfaceHigh = SlateSurfaceHigh,
    border = SlateBorder,
    borderSubtle = SlateBorderSubtle,
    textPrimary = IvoryText,
    textMuted = MutedSlateText,
    brass = BrassAccent,
    onBrass = OnBrassDark,
    brassContainer = BrassContainerDark,
    onBrassContainer = OnBrassContainerDark,
    teal = PatinaTeal,
    onTeal = OnTealDark,
    tealContainer = TealContainerDark,
    onTealContainer = OnTealContainerDark,
    ember = EmberAccent,
    onEmber = OnEmber,
    emberContainer = EmberContainerDark,
    onEmberContainer = OnEmberContainerDark,
    success = SuccessDark,
    error = ErrorDark,
)

val LightStillVoiceColors = StillVoiceColors(
    isDark = false,
    background = PaperBackground,
    surfaceDim = PaperSurfaceDim,
    surfaceCard = PaperSurfaceCard,
    surfaceElevated = PaperSurfaceElevated,
    surfaceHigh = PaperSurfaceHigh,
    border = PaperBorder,
    borderSubtle = PaperBorderSubtle,
    textPrimary = CharcoalText,
    textMuted = MutedCharcoalText,
    brass = BrassLight,
    onBrass = OnBrassLight,
    brassContainer = BrassContainerLight,
    onBrassContainer = OnBrassContainerLight,
    teal = TealLight,
    onTeal = OnTealLight,
    tealContainer = TealContainerLight,
    onTealContainer = OnTealContainerLight,
    ember = EmberLight,
    onEmber = OnEmber,
    emberContainer = EmberContainerLight,
    onEmberContainer = OnEmberContainerLight,
    success = SuccessLight,
    error = ErrorLight,
)
