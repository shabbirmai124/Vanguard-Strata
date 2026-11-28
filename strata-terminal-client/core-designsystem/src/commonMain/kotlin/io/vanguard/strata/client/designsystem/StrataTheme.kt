package io.vanguard.strata.client.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object StrataColors {
    val ObsidianBg = Color(0xFF0B0F19)
    val SlateSurface = Color(0xFF111827)
    val SlateElevated = Color(0xFF161E2E)
    val HairlineBorder = Color(0xFF262C36)
    val BlueprintGridLine = Color(0xFF1E293B)

    val SafetyAmber = Color(0xFFF59E0B)
    val SafetyAmberDim = Color(0xFF78350F)
    val VerifiedEmerald = Color(0xFF10B981)
    val SyncingCyan = Color(0xFF06B6D4)
    val ConflictOrange = Color(0xFFF97316)
    val HazardCrimson = Color(0xFFEF4444)

    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFFCBD5E1)
    val TextMuted = Color(0xFF94A3B8)
}

object StrataTokens {
    val SharpRadius = 4.dp
    val CardRadius = 6.dp
    val CardShape = RoundedCornerShape(CardRadius)
    val ControlShape = RoundedCornerShape(SharpRadius)
    val HairlineStroke = BorderStroke(1.dp, StrataColors.HairlineBorder)

    val TouchTargetMin = 48.dp
    val PrimaryButtonHeight = 56.dp
    val ControlSpacing = 12.dp
    val SectionSpacing = 16.dp
}

object StrataTypography {
    val MonoData = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        color = StrataColors.TextPrimary,
        fontSize = 13.sp,
        lineHeight = 18.sp
    )

    val MonoReadoutLarge = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.Bold,
        color = StrataColors.TextPrimary,
        fontSize = 26.sp,
        lineHeight = 30.sp
    )

    val MonoLabelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontFeatureSettings = "tnum",
        fontWeight = FontWeight.SemiBold,
        color = StrataColors.TextSecondary,
        fontSize = 11.sp,
        letterSpacing = 0.6.sp
    )

    val AppTypography = Typography(
        headlineMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Bold,
            fontSize = 22.sp,
            color = StrataColors.TextPrimary
        ),
        titleMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold,
            fontSize = 16.sp,
            color = StrataColors.TextPrimary
        ),
        bodyMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontSize = 14.sp,
            color = StrataColors.TextSecondary
        ),
        labelMedium = MonoLabelSmall
    )
}

private val StrataDarkColorScheme = darkColorScheme(
    primary = StrataColors.SafetyAmber,
    onPrimary = StrataColors.ObsidianBg,
    secondary = StrataColors.SyncingCyan,
    onSecondary = StrataColors.ObsidianBg,
    background = StrataColors.ObsidianBg,
    onBackground = StrataColors.TextPrimary,
    surface = StrataColors.SlateSurface,
    onSurface = StrataColors.TextPrimary,
    surfaceVariant = StrataColors.SlateElevated,
    onSurfaceVariant = StrataColors.TextSecondary,
    error = StrataColors.HazardCrimson,
    onError = StrataColors.TextPrimary,
    outline = StrataColors.HairlineBorder
)

@Composable
fun VanguardStrataTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = StrataDarkColorScheme,
        typography = StrataTypography.AppTypography,
        content = content
    )
}
