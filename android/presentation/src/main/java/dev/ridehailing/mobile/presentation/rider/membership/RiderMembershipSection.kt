package dev.ridehailing.mobile.presentation.rider.membership

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.domain.membership.MembershipProgress
import dev.ridehailing.mobile.domain.membership.RiderMembership
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Rider membership card. Tier, benefits, stats and progress are rendered only
 * from [RiderMembershipUiState.Content]; loading uses a neutral skeleton and
 * failures show an honest message with a server-backed retry.
 */
@Composable
fun RiderMembershipSection(
    uiState: RiderMembershipUiState,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    SectionCard(
        modifier = modifier,
        title = "Hạng thành viên",
        subtitle = "Quyền lợi và tiến độ do máy chủ xác nhận."
    ) {
        when (uiState) {
            RiderMembershipUiState.Loading -> MembershipSkeleton()
            RiderMembershipUiState.Unauthenticated -> MembershipUnauthenticated()
            is RiderMembershipUiState.Error -> MembershipError(uiState, onRetry)
            is RiderMembershipUiState.Content -> MembershipContent(uiState.data)
        }
    }
}

@Composable
private fun MembershipSkeleton() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {
                liveRegion = LiveRegionMode.Polite
                contentDescription = "Đang tải hạng thành viên"
            },
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SkeletonBar(fraction = 0.46f, height = 20.dp)
        SkeletonBar(fraction = 0.72f)
        SkeletonBar(fraction = 0.60f)
        SkeletonBar(fraction = 0.38f)
    }
}

@Composable
private fun SkeletonBar(fraction: Float, height: Dp = 14.dp) {
    Box(
        modifier = Modifier
            .fillMaxWidth(fraction)
            .height(height)
            .clip(RoundedCornerShape(7.dp))
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
    )
}

@Composable
private fun MembershipUnauthenticated() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(Spacing.small)
    ) {
        Text(
            text = "Phiên đăng nhập đã kết thúc",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = "Đăng nhập lại để xem hạng thành viên của bạn.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun MembershipError(state: RiderMembershipUiState.Error, onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Assertive },
        verticalArrangement = Arrangement.spacedBy(Spacing.small)
    ) {
        Text(
            text = "Không thể tải hạng thành viên",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = state.message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = Spacing.extraSmall)
        )
        if (state.retryable) {
            SecondaryButton(text = "Thử lại", onClick = onRetry)
        }
    }
}

@Composable
private fun MembershipContent(membership: RiderMembership) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.small)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.small)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = RiderMembershipFormatting.tierTitle(membership.tier),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                if (membership.isOverride) {
                    Text(
                        text = RiderMembershipFormatting.OVERRIDE_LABEL,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer
            ) {
                Text(
                    text = RiderMembershipFormatting.tierName(membership.tier),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            modifier = Modifier.padding(vertical = Spacing.extraSmall)
        )

        InfoRow(
            label = "Ưu đãi",
            value = RiderMembershipFormatting.discountLabel(
                membership.benefits.discountPercent
            )
        )
        InfoRow(
            label = "Giảm tối đa",
            value = RiderMembershipFormatting.maxDiscountLabel(
                membership.benefits.maxDiscountMinor
            )
        )
        InfoRow(
            label = "Chuyến hoàn thành",
            value = RiderMembershipFormatting.tripsInWindowLabel(
                membership.stats.completedTrips,
                membership.stats.windowDays
            )
        )
        InfoRow(
            label = "Chi tiêu",
            value = RiderMembershipFormatting.spendInWindowLabel(
                membership.stats.spendMinor,
                membership.stats.windowDays
            )
        )

        val progress = membership.progress
        if (progress != null) {
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                modifier = Modifier.padding(vertical = Spacing.extraSmall)
            )
            MembershipProgressBlock(progress)
        } else {
            membership.nextTier?.let { nextTier ->
                InfoRow(
                    label = "Hạng tiếp theo",
                    value = RiderMembershipFormatting.tierName(nextTier)
                )
            }
        }
    }
}

@Composable
private fun MembershipProgressBlock(progress: MembershipProgress) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.small)
    ) {
        Text(
            text = RiderMembershipFormatting.nextTierLabel(progress.nextTier),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        InfoRow(
            label = "Tiến độ tổng",
            value = RiderMembershipFormatting.percentLabel(progress.overallProgressPercent)
        )
        ProgressLine(
            label = "Chuyến đi",
            percent = progress.tripsProgressPercent
        )
        ProgressLine(
            label = "Chi tiêu",
            percent = progress.spendProgressPercent
        )
        Text(
            text = RiderMembershipFormatting.remainingLabel(
                progress.tripsRemaining,
                progress.spendRemainingMinor
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ProgressLine(label: String, percent: Double) {
    val fraction = (percent / 100.0).toFloat().coerceIn(0f, 1f)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Spacing.extraSmall)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = RiderMembershipFormatting.percentLabel(percent),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(CircleShape),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )
    }
}
