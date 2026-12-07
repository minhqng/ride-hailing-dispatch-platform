package dev.ridehailing.mobile.presentation.rider.account

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandCoralInk
import dev.ridehailing.mobile.presentation.rider.membership.RiderMembershipFormatting
import dev.ridehailing.mobile.presentation.rider.membership.RiderMembershipUiState
import dev.ridehailing.mobile.presentation.toi.ToiBrand

/**
 * Account-local membership card. It formats only the canonical
 * `GET /membership/me` projection; tier, discount, stats and progress are
 * never inferred from local counts. Failure and unauthenticated states stay
 * explicit and retryable exactly as the membership owner reports them.
 */
@Composable
internal fun AccountMembershipCard(
    uiState: RiderMembershipUiState,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ToiAccountIconBadge(icon = Icons.Rounded.Star, tint = BrandCoralInk)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 10.dp)
                ) {
                    Text(
                        text = "HẠNG THÀNH VIÊN",
                        style = MaterialTheme.typography.labelSmall,
                        color = BrandCoralInk,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Quyền lợi và tiến độ do máy chủ xác nhận.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted
                    )
                }
            }

            when (uiState) {
                RiderMembershipUiState.Loading -> MembershipSkeleton()
                RiderMembershipUiState.Unauthenticated -> MembershipUnauthenticated()
                is RiderMembershipUiState.Error -> MembershipError(
                    state = uiState,
                    onRetry = onRetry
                )
                is RiderMembershipUiState.Content -> MembershipContent(uiState.data)
            }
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
        verticalArrangement = Arrangement.spacedBy(8.dp)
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
            .background(ToiBrand.Line.copy(alpha = 0.6f))
    )
}

@Composable
private fun MembershipUnauthenticated() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = "Phiên đăng nhập đã kết thúc",
            style = MaterialTheme.typography.titleSmall,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Đăng nhập lại để xem hạng thành viên của bạn.",
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted
        )
    }
}

@Composable
private fun MembershipError(
    state: RiderMembershipUiState.Error,
    onRetry: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Assertive },
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "Không thể tải hạng thành viên",
            style = MaterialTheme.typography.titleSmall,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = state.message,
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted
        )
        if (state.retryable) {
            Button(
                onClick = onRetry,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    // White label text needs the 5.54:1 action coral.
                    containerColor = BrandCoralInk,
                    contentColor = Color.White
                )
            ) {
                Text(
                    text = "Thử lại",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun MembershipContent(membership: RiderMembership) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = RiderMembershipFormatting.tierTitle(membership.tier),
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
                if (membership.isOverride) {
                    Text(
                        text = RiderMembershipFormatting.OVERRIDE_LABEL,
                        style = MaterialTheme.typography.labelSmall,
                        color = BrandCoralInk,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
            Surface(
                shape = CircleShape,
                color = ToiBrand.Mint
            ) {
                Text(
                    text = RiderMembershipFormatting.tierName(membership.tier),
                    style = MaterialTheme.typography.labelMedium,
                    // Vivid coral on the mint pill is 2.66:1; the deep coral 4.75:1.
                    color = BrandCoralInk,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        HorizontalDivider(
            modifier = Modifier.padding(vertical = 2.dp),
            color = ToiBrand.Line
        )

        InfoRow(
            label = "Ưu đãi",
            value = RiderMembershipFormatting.discountLabel(membership.benefits.discountPercent)
        )
        InfoRow(
            label = "Giảm tối đa",
            value = RiderMembershipFormatting.maxDiscountLabel(membership.benefits.maxDiscountMinor)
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
                modifier = Modifier.padding(vertical = 2.dp),
                color = ToiBrand.Line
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
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text(
            text = RiderMembershipFormatting.nextTierLabel(progress.nextTier),
            style = MaterialTheme.typography.titleSmall,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Bold
        )
        InfoRow(
            label = "Tiến độ tổng",
            value = RiderMembershipFormatting.percentLabel(progress.overallProgressPercent)
        )
        MembershipProgressLine(
            label = "Chuyến đi",
            percent = progress.tripsProgressPercent
        )
        MembershipProgressLine(
            label = "Chi tiêu",
            percent = progress.spendProgressPercent
        )
        Text(
            text = RiderMembershipFormatting.remainingLabel(
                progress.tripsRemaining,
                progress.spendRemainingMinor
            ),
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted
        )
    }
}

@Composable
private fun MembershipProgressLine(
    label: String,
    percent: Double
) {
    val fraction = (percent / 100.0).toFloat().coerceIn(0f, 1f)
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
            Text(
                text = RiderMembershipFormatting.percentLabel(percent),
                style = MaterialTheme.typography.labelMedium,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
        }
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(CircleShape),
            color = ToiBrand.Teal,
            trackColor = ToiBrand.Line.copy(alpha = 0.55f)
        )
    }
}
