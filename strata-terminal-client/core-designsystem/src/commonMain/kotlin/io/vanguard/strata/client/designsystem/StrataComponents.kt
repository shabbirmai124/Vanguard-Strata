package io.vanguard.strata.client.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.vanguard.strata.client.model.SyncBannerStatus

@Composable
fun StrataPanel(
    modifier: Modifier = Modifier,
    borderColor: Color = StrataColors.HairlineBorder,
    backgroundColor: Color = StrataColors.SlateSurface,
    padding: PaddingValues = PaddingValues(14.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .clip(StrataTokens.CardShape)
            .background(backgroundColor)
            .border(BorderStroke(1.dp, borderColor), StrataTokens.CardShape)
            .padding(padding),
        content = content
    )
}

@Composable
fun StrataPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = StrataColors.SafetyAmber,
    contentColor: Color = StrataColors.SlateSurface
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = StrataTokens.ControlShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = StrataColors.SlateElevated,
            disabledContentColor = StrataColors.TextMuted
        ),
        modifier = modifier.defaultMinSize(minWidth = StrataTokens.TouchTargetMin, minHeight = StrataTokens.PrimaryButtonHeight)
    ) {
        Text(
            text = text.uppercase(),
            style = StrataTypography.MonoData.copy(
                fontWeight = FontWeight.Bold,
                color = if (enabled) contentColor else StrataColors.TextMuted,
                letterSpacing = 0.8.sp
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun StrataSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    borderColor: Color = StrataColors.HairlineBorder,
    contentColor: Color = StrataColors.TextPrimary,
    containerColor: Color = StrataColors.SlateSurface
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = StrataTokens.ControlShape,
        border = BorderStroke(1.dp, borderColor),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = containerColor,
            contentColor = contentColor
        ),
        modifier = modifier.defaultMinSize(minWidth = StrataTokens.TouchTargetMin, minHeight = StrataTokens.TouchTargetMin)
    ) {
        Text(
            text = text.uppercase(),
            style = StrataTypography.MonoData.copy(
                fontWeight = FontWeight.SemiBold,
                color = if (enabled) contentColor else StrataColors.TextMuted
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun StrataStatusBadge(
    label: String,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(StrataTokens.ControlShape)
            .background(StrataColors.SlateElevated)
            .border(1.dp, accentColor.copy(alpha = 0.35f), StrataTokens.ControlShape)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = label.uppercase(),
            style = StrataTypography.MonoLabelSmall.copy(color = accentColor),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun SyncTelemetryTopBar(
    bannerStatus: SyncBannerStatus,
    conflictCount: Int,
    onSyncClicked: () -> Unit,
    onConflictClicked: () -> Unit,
    modifier: Modifier = Modifier
) {
    val effectiveStatus = if (conflictCount > 0) {
        SyncBannerStatus.ConflictRequired(conflictCount)
    } else {
        bannerStatus
    }
    val (accent, label) = when (effectiveStatus) {
        is SyncBannerStatus.OnlineVerified ->
            StrataColors.TextPrimary to "Online · Verified on Server"
        is SyncBannerStatus.OfflineQueued ->
            StrataColors.TextPrimary to "Offline · ${effectiveStatus.queuedBlocks} Blocks Queued"
        is SyncBannerStatus.SyncingDelta ->
            StrataColors.TextSecondary to "Syncing · ${effectiveStatus.activeCount} Active"
        is SyncBannerStatus.ConflictRequired ->
            StrataColors.TextPrimary to "Conflict · ${effectiveStatus.conflictCount} Requires Merge"
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(StrataColors.SlateSurface)
            .border(BorderStroke(1.dp, StrataColors.HairlineBorder))
            .clickable {
                if (effectiveStatus is SyncBannerStatus.ConflictRequired) {
                    onConflictClicked()
                } else {
                    onSyncClicked()
                }
            }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(accent)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = label,
                style = StrataTypography.MonoLabelSmall.copy(color = accent),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Text(
            text = if (effectiveStatus is SyncBannerStatus.ConflictRequired) "RESOLVE" else "SYNC NOW",
            style = StrataTypography.MonoLabelSmall.copy(
                color = StrataColors.TextPrimary,
                fontWeight = FontWeight.SemiBold
            )
        )
    }
}
