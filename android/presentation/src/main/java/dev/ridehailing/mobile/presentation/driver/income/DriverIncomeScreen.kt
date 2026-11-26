package dev.ridehailing.mobile.presentation.driver.income

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.driver.home.DriverEarningsUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiAction
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.navigation.production.ProductionGreen
import dev.ridehailing.mobile.presentation.navigation.production.ProductionInk
import dev.ridehailing.mobile.presentation.navigation.production.ProductionToiColorScheme
import dev.ridehailing.mobile.presentation.navigation.production.formatGrossAmount

private val IncomePeriods = listOf(
    1 to "Hôm nay",
    7 to "7 ngày",
    30 to "30 ngày"
)

/**
 * Driver Income tab. It reads the existing Trip-owned gross earnings
 * projection exposed by DriverHomeUiState; an unavailable backend renders an
 * honest empty state and never invents income or a payout.
 */
@Composable
fun DriverIncomeScreen(
    viewModel: DriverHomeViewModel,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    DriverIncomeScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        modifier = modifier
    )
}

@Composable
fun DriverIncomeScreenContent(
    uiState: DriverHomeUiState,
    onAction: (DriverHomeUiAction) -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedDays by rememberSaveable { mutableIntStateOf(30) }

    MaterialTheme(colorScheme = ProductionToiColorScheme) {
        AppScaffold(modifier = modifier) { contentPadding ->
            when (uiState) {
                is DriverHomeUiState.Loading -> {
                    LoadingState(
                        message = "Đang tải thu nhập…",
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
                is DriverHomeUiState.Error -> {
                    ErrorState(
                        title = "Không thể tải thu nhập",
                        message = uiState.message,
                        retryText = "Thử lại",
                        onRetryClick = { onAction(DriverHomeUiAction.Refresh) },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
                is DriverHomeUiState.Content -> {
                    DriverIncomeContent(
                        uiState = uiState,
                        selectedDays = selectedDays,
                        onSelectDays = { days ->
                            selectedDays = days
                            onAction(DriverHomeUiAction.RefreshEarnings(days))
                        },
                        onAction = onAction,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
            }
        }
    }
}

@Composable
private fun DriverIncomeContent(
    uiState: DriverHomeUiState.Content,
    selectedDays: Int,
    onSelectDays: (Int) -> Unit,
    onAction: (DriverHomeUiAction) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.screenHorizontal)
            .padding(top = Spacing.large, bottom = Spacing.extraLarge),
        verticalArrangement = Arrangement.spacedBy(Spacing.medium)
    ) {
        ScreenHeader(
            eyebrow = "Tài xế",
            title = "Thu nhập",
            subtitle = "Tổng hợp từ chuyến đi do máy chủ ghi nhận."
        )

        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.small)) {
            IncomePeriods.forEach { (days, label) ->
                IncomePeriodChip(
                    label = label,
                    selected = selectedDays == days,
                    onClick = { onSelectDays(days) }
                )
            }
        }

        when (val earnings = uiState.earnings) {
            is DriverEarningsUiState.Unavailable -> {
                SectionCard(
                    title = "Chưa có dữ liệu thu nhập",
                    subtitle = "Máy chủ chưa cung cấp tổng hợp thu nhập."
                ) {
                    Text(
                        text = "Tài khoản này chưa có dữ liệu thu nhập từ máy chủ. " +
                            "Không có số tiền nào được tạo thay thế.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SecondaryButton(
                        text = "Thử tải lại",
                        onClick = { onAction(DriverHomeUiAction.RefreshEarnings(selectedDays)) }
                    )
                }
            }
            is DriverEarningsUiState.Loading -> {
                CheckingStatusIndicator(
                    statusText = "Đang tải thu nhập từ máy chủ…",
                    modifier = Modifier.fillMaxWidth()
                )
            }
            is DriverEarningsUiState.Error -> {
                SectionCard(
                    title = "Không thể tải thu nhập",
                    subtitle = "Dữ liệu được đọc từ máy chủ."
                ) {
                    Text(
                        text = earnings.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                    SecondaryButton(
                        text = "Thử lại",
                        onClick = { onAction(DriverHomeUiAction.RefreshEarnings(selectedDays)) }
                    )
                }
            }
            is DriverEarningsUiState.Loaded -> {
                IncomeHero(earnings)
                SectionCard(
                    title = "Chi tiết thu nhập",
                    subtitle = if (earnings.summary.from.isNotBlank() &&
                        earnings.summary.to.isNotBlank()
                    ) {
                        "Khoảng ${earnings.summary.from} → ${earnings.summary.to}."
                    } else {
                        "Số liệu do máy chủ cung cấp."
                    }
                ) {
                    InfoRow(
                        label = "Cước phí gộp",
                        value = formatGrossAmount(
                            earnings.summary.grossFareMinor,
                            earnings.summary.currency
                        )
                    )
                    InfoRow(
                        label = "Tip",
                        value = formatGrossAmount(
                            earnings.summary.tipsMinor,
                            earnings.summary.currency
                        )
                    )
                    InfoRow(
                        label = "Tổng cộng",
                        value = formatGrossAmount(
                            earnings.summary.totalMinor,
                            earnings.summary.currency
                        )
                    )
                    InfoRow(
                        label = "Chuyến hoàn thành",
                        value = earnings.summary.completedTrips.toString()
                    )
                    InfoRow(
                        label = "Đã uỷ quyền thanh toán",
                        value = earnings.summary.paymentAuthorizedTrips.toString()
                    )
                    InfoRow(
                        label = "Đã thu tiền",
                        value = earnings.summary.capturedTrips.toString()
                    )
                }

                if (earnings.summary.byServiceTier.isNotEmpty()) {
                    SectionCard(title = "Theo dịch vụ") {
                        earnings.summary.byServiceTier.forEach { tier ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = serviceTierLabel(tier.serviceTier),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "${tier.trips} chuyến · ${
                                        formatGrossAmount(
                                            tier.totalMinor,
                                            earnings.summary.currency
                                        )
                                    }",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                SectionCard(
                    title = "Theo ngày",
                    subtitle = "Số liệu máy chủ trong ${earnings.periodDays} ngày."
                ) {
                    if (earnings.daily.days.isEmpty()) {
                        Text(
                            text = "Chưa có dữ liệu theo ngày.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        earnings.daily.days.take(14).forEach { day ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = day.date,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "${day.trips} chuyến · ${
                                        formatGrossAmount(day.totalMinor, earnings.daily.currency)
                                    }",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }

        Text(
            text = "Thu nhập gộp từ chuyến đi (cước phí + tip). Đây không phải " +
                "số tiền chi trả, hoa hồng hay quyết toán thuế.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(Spacing.large))
    }
}

@Composable
private fun IncomeHero(earnings: DriverEarningsUiState.Loaded) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(ProductionInk, ProductionGreen)
                )
            )
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Thu nhập ${earnings.periodDays} ngày",
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                    Text(
                        text = formatGrossAmount(
                            earnings.summary.totalMinor,
                            earnings.summary.currency
                        ),
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        text = "${earnings.summary.completedTrips} chuyến đã hoàn thành",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.78f)
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.12f))
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.TrendingUp,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.padding(9.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun IncomePeriodChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick),
        shape = CircleShape,
        color = if (selected) ProductionInk else Color.White,
        contentColor = if (selected) Color.White else MaterialTheme.colorScheme.onSurface
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        )
    }
}

private fun serviceTierLabel(serviceTier: String): String = when (serviceTier.uppercase()) {
    "MOTORBIKE", "BIKE" -> "Xe máy"
    "CAR" -> "Ô tô"
    "LARGE_CAR" -> "Ô tô lớn"
    else -> serviceTier
}
