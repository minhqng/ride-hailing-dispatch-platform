package dev.ridehailing.mobile.presentation.driver.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.driver.income.earningsLegacyNote
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.toi.ToiBrand

/**
 * Driver "Tổng quan" panel: an operational summary of the same authoritative
 * Driver state the dispatch workspace uses.
 *
 * It renders only values the backend already supplies ([DriverHomeUiState.Content]
 * driver state, backend reachability, tracking/permission readiness and the
 * Trip-owned earnings projection). A value the server has not supplied is stated
 * as unavailable — no demand level, nearby-Rider count, rating or fare is
 * invented here.
 */
@Composable
internal fun DriverOverviewPanel(
    uiState: DriverHomeUiState.Content,
    status: DriverHomeStatusCopy,
    onOpenFindRider: () -> Unit,
    onOpenTrip: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        DriverSheetHeader(status = status)

        DriverOverviewStatusCard(uiState = uiState)

        DriverOverviewEarningsCard(earnings = uiState.earnings)

        uiState.activeTripId?.let { tripId ->
            DriverCurrentTripCard(tripId = tripId, onOpenTrip = { onOpenTrip(tripId) })
        }

        val warnings = buildList {
            uiState.errorMessage?.let(::add)
            uiState.backendNotice?.takeIf { !uiState.isBackendAvailable }?.let(::add)
            if (uiState.isSessionActionRequired) {
                add("Phiên đăng nhập cần được làm mới trước khi nhận chuyến.")
            }
            if (uiState.isAccountPermissionRequired) {
                add("Tài khoản chưa được cấp quyền nhận chuyến.")
            }
        }
        if (warnings.isNotEmpty()) {
            DriverOverviewWarningCard(warnings = warnings)
        }

        PrimaryButton(
            text = "Mở màn hình tìm khách",
            onClick = onOpenFindRider,
            modifier = Modifier.testTag("driver-open-find-rider")
        )
    }
}

@Composable
private fun DriverOverviewStatusCard(uiState: DriverHomeUiState.Content) {
    val driverState = uiState.driverState
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "TRẠNG THÁI LÀM VIỆC",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                fontWeight = FontWeight.Bold
            )
            Row(
                modifier = Modifier.padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val (label, tint) = when {
                    uiState.isOpeningTrip -> "Đang mở chuyến…" to ToiBrand.Amber
                    driverState?.status == DriverStatus.AVAILABLE -> "Đang nhận chuyến" to ToiBrand.Online
                    driverState?.status == DriverStatus.RESERVED -> "Đang giữ chuyến" to ToiBrand.Amber
                    driverState?.status == DriverStatus.ON_TRIP -> "Đang phục vụ chuyến" to ToiBrand.Teal
                    driverState?.status == DriverStatus.OFFLINE -> "Đang tắt nhận chuyến" to ToiBrand.Muted
                    else -> "Chưa xác định" to ToiBrand.Muted
                }
                Surface(
                    modifier = Modifier.size(10.dp),
                    shape = CircleShape,
                    color = tint
                ) {}
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleMedium,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider(color = ToiBrand.Line)
            Spacer(modifier = Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InfoRow(
                    label = "Kết nối điều phối",
                    value = if (uiState.isBackendAvailable) "Đã kết nối" else "Chưa kết nối",
                    valueColor = if (uiState.isBackendAvailable) {
                        ToiBrand.Online
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
                InfoRow(
                    label = "Chuyến hiện tại",
                    value = driverState?.currentTripId ?: "Không có"
                )
                InfoRow(
                    label = "Chia sẻ vị trí",
                    value = when (uiState.trackingState) {
                        is dev.ridehailing.mobile.domain.driver.TrackingState.Running ->
                            "Đang chia sẻ"
                        dev.ridehailing.mobile.domain.driver.TrackingState.Starting,
                        dev.ridehailing.mobile.domain.driver.TrackingState.Stopping ->
                            "Đang chuyển"
                        is dev.ridehailing.mobile.domain.driver.TrackingState.Error,
                        is dev.ridehailing.mobile.domain.driver.TrackingState.RecoveryRequired ->
                            "Cần khôi phục"
                        dev.ridehailing.mobile.domain.driver.TrackingState.Stopped -> "Đang tắt"
                    }
                )
                InfoRow(
                    label = "Quyền vị trí",
                    value = when (uiState.permissionState) {
                        dev.ridehailing.mobile.domain.driver.PermissionState.NotDetermined ->
                            "Chưa cấp"
                        dev.ridehailing.mobile.domain.driver.PermissionState.Denied ->
                            "Bị từ chối"
                        dev.ridehailing.mobile.domain.driver.PermissionState.PermanentlyDenied ->
                            "Bị từ chối vĩnh viễn"
                        is dev.ridehailing.mobile.domain.driver.PermissionState.Granted ->
                            "Đã cấp"
                    }
                )
            }
        }
    }
}

@Composable
private fun DriverOverviewEarningsCard(earnings: DriverEarningsUiState) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "THU NHẬP CƯỚC (ƯỚC TÍNH)",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                fontWeight = FontWeight.Bold
            )
            when (earnings) {
                is DriverEarningsUiState.Loaded -> {
                    val summary = earnings.summary
                    val headline = DriverOverviewEarnings.netHeadline(summary)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        Text(
                            text = headline ?: DriverOverviewEarnings.MISSING,
                            style = MaterialTheme.typography.headlineSmall,
                            color = ToiBrand.Navy,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(
                        text = if (headline == null) {
                            "Máy chủ chưa cung cấp thu nhập cước cho kỳ này."
                        } else {
                            DriverOverviewEarnings.caption(earnings.periodDays, summary)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    HorizontalDivider(color = ToiBrand.Line)
                    Spacer(modifier = Modifier.height(10.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        InfoRow(label = "Chuyến hoàn thành", value = "${summary.completedTrips}")
                        DriverOverviewEarnings.rows(summary).forEach { row ->
                            InfoRow(label = row.label, value = row.value)
                        }
                        earningsLegacyNote(summary.legacyTrips)?.let { note ->
                            Text(
                                text = note,
                                style = MaterialTheme.typography.bodySmall,
                                color = ToiBrand.Muted
                            )
                        }
                    }
                }
                is DriverEarningsUiState.Loading -> Text(
                    text = "Đang tải thu nhập…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(top = 6.dp)
                )
                is DriverEarningsUiState.Error -> Text(
                    text = "Chưa tải được thu nhập. Xem tab Thu nhập để thử lại.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(top = 6.dp)
                )
                DriverEarningsUiState.Unavailable -> Text(
                    text = "Máy chủ chưa cung cấp thu nhập cho tài khoản này.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun DriverOverviewWarningCard(warnings: List<String>) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.error.copy(alpha = 0.06f)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "CẦN LƯU Ý",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                fontWeight = FontWeight.Bold
            )
            warnings.forEach { warning ->
                Text(
                    text = warning,
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Navy
                )
            }
        }
    }
}

@Composable
internal fun DriverFindRiderHeader(onOpenOverview: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 0.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "TÌM KHÁCH",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Bật nhận chuyến để nhận lời mời",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
        }
        androidx.compose.material3.TextButton(
            onClick = onOpenOverview,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("driver-open-overview")
        ) {
            Text(text = "Tổng quan")
        }
    }
}
