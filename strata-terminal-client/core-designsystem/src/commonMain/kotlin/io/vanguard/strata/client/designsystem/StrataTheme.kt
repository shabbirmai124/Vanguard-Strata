package io.vanguard.strata.client.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object StrataColors {
    val ObsidianBg = Color(0xFFF5F5F7)
    val SlateSurface = Color(0xFFFFFFFF)
    val SlateElevated = Color(0xFFECECEF)
    val HairlineBorder = Color(0xFFD4D4D8)
    val BlueprintGridLine = Color(0xFFE4E4E7)

    val SafetyAmber = Color(0xFF0A0A0A)
    val SafetyAmberDim = Color(0xFF52525B)
    val VerifiedEmerald = Color(0xFF18181B)
    val SyncingCyan = Color(0xFF3F3F46)
    val ConflictOrange = Color(0xFF52525B)
    val HazardCrimson = Color(0xFF111111)

    val TextPrimary = Color(0xFF0A0A0A)
    val TextSecondary = Color(0xFF52525B)
    val TextMuted = Color(0xFF71717A)
}

object StrataTokens {
    val SharpRadius = 4.dp
    val CardRadius = 6.dp
    val CardShape = RoundedCornerShape(CardRadius)
    val ControlShape = RoundedCornerShape(SharpRadius)
    val HairlineStroke = BorderStroke(1.dp, StrataColors.HairlineBorder)

    val TouchTargetMin = 48.dp
    val PrimaryButtonHeight = 52.dp
    val ControlSpacing = 12.dp
    val SectionSpacing = 16.dp
}

object StrataTypography {
    val MonoData = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        color = StrataColors.TextPrimary,
        fontSize = 12.5.sp,
        lineHeight = 18.sp
    )

    val MonoReadoutLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.SemiBold,
        color = StrataColors.TextPrimary,
        fontSize = 24.sp,
        lineHeight = 28.sp
    )

    val MonoLabelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.Medium,
        color = StrataColors.TextSecondary,
        fontSize = 11.sp,
        letterSpacing = 0.5.sp
    )

    val AppTypography = Typography(
        headlineMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = 20.sp,
            lineHeight = 26.sp,
            letterSpacing = (-0.3).sp,
            color = StrataColors.TextPrimary
        ),
        titleMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
            fontSize = 15.sp,
            lineHeight = 21.sp,
            color = StrataColors.TextPrimary
        ),
        bodyMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontSize = 13.5.sp,
            lineHeight = 19.sp,
            color = StrataColors.TextSecondary
        ),
        labelMedium = MonoLabelSmall
    )
}

private val StrataLightColorScheme = lightColorScheme(
    primary = StrataColors.SafetyAmber,
    onPrimary = StrataColors.SlateSurface,
    secondary = StrataColors.SyncingCyan,
    onSecondary = StrataColors.SlateSurface,
    background = StrataColors.ObsidianBg,
    onBackground = StrataColors.TextPrimary,
    surface = StrataColors.SlateSurface,
    onSurface = StrataColors.TextPrimary,
    surfaceVariant = StrataColors.SlateElevated,
    onSurfaceVariant = StrataColors.TextSecondary,
    error = StrataColors.HazardCrimson,
    onError = StrataColors.SlateSurface,
    outline = StrataColors.HairlineBorder
)

@Composable
fun VanguardStrataTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = StrataLightColorScheme,
        typography = StrataTypography.AppTypography,
        content = content
    )
}
