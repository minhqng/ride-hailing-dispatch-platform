package dev.ridehailing.mobile.presentation.driver.income

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.Payments
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.domain.driver.DriverDailyEarnings
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.driver.home.DriverEarningsUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiAction
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.navigation.production.ProductionInk
import dev.ridehailing.mobile.presentation.navigation.production.ProductionLine
import dev.ridehailing.mobile.presentation.navigation.production.ProductionMuted
import dev.ridehailing.mobile.presentation.navigation.production.ProductionSand
import dev.ridehailing.mobile.presentation.navigation.production.ProductionToiColorScheme
import dev.ridehailing.mobile.presentation.navigation.production.formatGrossAmount
import dev.ridehailing.mobile.presentation.platform.auto.AutoRefreshEffect
import kotlin.math.max
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first

/**
 * Income palette. The production shell owns navy/sand/ink; the income tab
 * keeps the old TỚI teal accent locally so the hero action and chart read as
 * the reference screen without changing shared navigation or theme tokens.
 */
private val IncomeTeal = Color(0xFF0E8F82)
private val IncomeTealBright = Color(0xFF5EEAD4)
private val IncomeMint = Color(0xFFE3F4EF)
private val IncomeWhite = Color.White

private data class IncomePeriod(
    val days: Int,
    val label: String
)

private val IncomePeriods = listOf(
    IncomePeriod(days = 1, label = "Hôm nay"),
    IncomePeriod(days = 7, label = "Tuần này"),
    IncomePeriod(days = 30, label = "Tháng này")
)

/**
 * The earnings projection is server-owned and low-churn, so 15s keeps today's
 * gross total current without the old manual-refresh requirement.
 */
internal val DriverIncomeRefreshInterval: Duration = 15.seconds

/**
 * Driver Income tab. It reads the existing Trip-owned gross earnings
 * projection exposed by [DriverHomeUiState]; an unavailable backend renders an
 * honest empty state and never invents income, chart bars, a rating or a
 * payout.
 */
@Composable
fun DriverIncomeScreen(
    viewModel: DriverHomeViewModel,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    var selectedDays by rememberSaveable { mutableIntStateOf(1) }

    // Poll the selected window while this tab is STARTED. The immediate run is
    // also the initial read; a period change restarts the loop through the key,
    // so the ViewModel never opens with an unrequested 30-day window. The
    // earnings loader publishes Loading synchronously, so waiting for it to
    // settle keeps a slow response from overlapping the next 15s tick.
    AutoRefreshEffect(
        interval = DriverIncomeRefreshInterval,
        key = selectedDays
    ) {
        viewModel.onAction(DriverHomeUiAction.RefreshEarnings(selectedDays))
        val settled = viewModel.uiState.first { state ->
            (state as? DriverHomeUiState.Content)?.earnings !is DriverEarningsUiState.Loading
        }
        if ((settled as? DriverHomeUiState.Content)?.earnings is DriverEarningsUiState.Error) {
            // Let AutoRefreshBackoff space out retries while the error card
            // keeps its manual "Thử lại" action.
            error("Driver earnings refresh failed")
        }
    }

    DriverIncomeScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        modifier = modifier,
        onBack = onBack,
        selectedDays = selectedDays,
        onSelectDays = { selectedDays = it }
    )
}

@Composable
fun DriverIncomeScreenContent(
    uiState: DriverHomeUiState,
    onAction: (DriverHomeUiAction) -> Unit,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    selectedDays: Int = 1,
    onSelectDays: (Int) -> Unit = {}
) {
    val backHandler: (() -> Unit)? = onBack ?: LocalOnBackPressedDispatcherOwner.current?.let { owner ->
        { owner.onBackPressedDispatcher.onBackPressed() }
    }
    val content = uiState as? DriverHomeUiState.Content
    val displayedEarnings = rememberRetainedEarnings(
        earnings = content?.earnings,
        periodDays = selectedDays
    )

    MaterialTheme(colorScheme = ProductionToiColorScheme) {
        AppScaffold(
            modifier = modifier,
            topBar = { IncomeHeader(onBack = backHandler) }
        ) { contentPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
            ) {
                IncomePeriodTabs(
                    selectedDays = selectedDays,
                    onSelectDays = onSelectDays
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                ) {
                    when (uiState) {
                        is DriverHomeUiState.Loading -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                IncomeLoadingCard(
                                    message = "Đang tải thu nhập…",
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                        is DriverHomeUiState.Error -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                IncomeMessageCard(
                                    icon = Icons.Rounded.ErrorOutline,
                                    title = "Không thể tải thu nhập",
                                    message = uiState.message,
                                    actionText = "Thử lại",
                                    onAction = {
                                        onAction(DriverHomeUiAction.Refresh)
                                        onAction(
                                            DriverHomeUiAction.RefreshEarnings(selectedDays)
                                        )
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                        is DriverHomeUiState.Content -> {
                            IncomePeriodContent(
                                periodDays = selectedDays,
                                earnings = displayedEarnings ?: uiState.earnings,
                                onAction = onAction
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Keeps the last settled earnings on screen while an automatic 15s poll is
 * in flight, so the tab never flashes the loading card. Initial reads and
 * period changes still show Loading because no settled value matches them.
 */
@Composable
private fun rememberRetainedEarnings(
    earnings: DriverEarningsUiState?,
    periodDays: Int
): DriverEarningsUiState? {
    var lastSettled by remember { mutableStateOf<DriverEarningsUiState?>(null) }
    LaunchedEffect(earnings) {
        if (earnings != null && earnings !is DriverEarningsUiState.Loading) {
            lastSettled = earnings
        }
    }
    return retainedEarningsState(
        current = earnings,
        lastSettled = lastSettled,
        periodDays = periodDays
    )
}

@Composable
private fun IncomeHeader(
    onBack: (() -> Unit)?
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = IncomeWhite,
        shadowElevation = 2.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (onBack != null) {
                Surface(
                    onClick = onBack,
                    modifier = Modifier
                        .size(42.dp)
                        .semantics { role = Role.Button },
                    shape = CircleShape,
                    color = ProductionSand
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Quay lại",
                            tint = ProductionInk,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Thu nhập",
                    style = MaterialTheme.typography.titleLarge,
                    color = ProductionInk,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Theo dõi thu nhập và rút tiền",
                    style = MaterialTheme.typography.bodySmall,
                    color = ProductionMuted
                )
            }
            IncomeRatingChip()
        }
    }
}

@Composable
private fun IncomeRatingChip() {
    Surface(
        shape = CircleShape,
        color = ProductionSand
    ) {
        Row(
            modifier = Modifier
                .semantics(mergeDescendants = true) {
                    contentDescription = "Chưa có đánh giá"
                }
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.StarBorder,
                contentDescription = null,
                tint = ProductionMuted,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = "—",
                style = MaterialTheme.typography.labelMedium,
                color = ProductionMuted,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 4.dp)
            )
        }
    }
}

@Composable
private fun IncomePeriodTabs(
    selectedDays: Int,
    onSelectDays: (Int) -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        shape = CircleShape,
        color = IncomeWhite,
        border = BorderStroke(1.dp, ProductionLine)
    ) {
        Row(
            modifier = Modifier
                .padding(4.dp)
                .selectableGroup()
        ) {
            IncomePeriods.forEach { period ->
                val selected = period.days == selectedDays
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(if (selected) ProductionInk else Color.Transparent)
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            onClick = { onSelectDays(period.days) }
                        )
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = period.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (selected) IncomeWhite else ProductionInk,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }
    }
}

@Composable
private fun IncomePeriodContent(
    periodDays: Int,
    earnings: DriverEarningsUiState,
    onAction: (DriverHomeUiAction) -> Unit
) {
    val periodPhrase = incomePeriodTitle(periodDays).removePrefix("Thu nhập ")
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        when (earnings) {
            is DriverEarningsUiState.Loading -> {
                IncomeLoadingCard(
                    message = "Đang tải thu nhập $periodPhrase…",
                    modifier = Modifier.fillMaxWidth()
                )
            }
            is DriverEarningsUiState.Unavailable -> {
                IncomeHero(
                    periodTitle = incomePeriodTitle(periodDays),
                    totalText = "—",
                    tripsText = "Máy chủ chưa cung cấp dữ liệu thu nhập"
                )
                IncomeMessageCard(
                    icon = Icons.Rounded.Schedule,
                    title = "Chưa có dữ liệu thu nhập",
                    message = "Tài khoản này chưa có dữ liệu thu nhập từ máy chủ. " +
                        "Không có số tiền nào được tạo thay thế.",
                    actionText = "Thử tải lại",
                    onAction = {
                        onAction(DriverHomeUiAction.RefreshEarnings(periodDays))
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            is DriverEarningsUiState.Error -> {
                IncomeHero(
                    periodTitle = incomePeriodTitle(periodDays),
                    totalText = "—",
                    tripsText = "Chưa tải được dữ liệu thu nhập"
                )
                IncomeMessageCard(
                    icon = Icons.Rounded.ErrorOutline,
                    title = "Không thể tải thu nhập",
                    message = earnings.message,
                    actionText = "Thử lại",
                    onAction = {
                        onAction(DriverHomeUiAction.RefreshEarnings(periodDays))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    isError = true
                )
            }
            is DriverEarningsUiState.Loaded -> {
                if (earnings.periodDays != periodDays) {
                    // Never label a previous window's total as the selected period.
                    IncomeLoadingCard(
                        message = "Đang tải thu nhập $periodPhrase…",
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    IncomeLoadedSections(
                        periodDays = periodDays,
                        earnings = earnings
                    )
                }
            }
        }

        if (earnings !is DriverEarningsUiState.Loading) {
            Text(
                text = "Thu nhập gộp từ chuyến đi (cước phí + tip). Đây không phải " +
                    "số tiền chi trả, hoa hồng hay quyết toán thuế.",
                style = MaterialTheme.typography.labelSmall,
                color = ProductionMuted,
                modifier = Modifier.padding(top = 2.dp, start = 4.dp, end = 4.dp)
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
    }
}

@Composable
private fun ColumnScope.IncomeLoadedSections(
    periodDays: Int,
    earnings: DriverEarningsUiState.Loaded
) {
    val summary = earnings.summary
    val averageMinor = incomeAveragePerTripMinor(
        totalMinor = summary.totalMinor,
        completedTrips = summary.completedTrips
    )

    IncomeHero(
        periodTitle = incomePeriodTitle(periodDays),
        totalText = formatGrossAmount(summary.totalMinor, summary.currency),
        tripsText = "${summary.completedTrips} chuyến đã hoàn thành"
    )

    IncomeChartCard(
        periodDays = periodDays,
        daily = earnings.daily
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        IncomeStatTile(
            icon = Icons.Rounded.LocalTaxi,
            value = summary.completedTrips.toString(),
            label = "Số chuyến",
            modifier = Modifier.weight(1f)
        )
        IncomeStatTile(
            icon = Icons.Rounded.Payments,
            value = averageMinor?.let {
                formatGrossAmount(it, summary.currency)
            } ?: "—",
            label = "Trung bình/chuyến",
            modifier = Modifier.weight(1f)
        )
    }

    SectionCard(
        title = "Chi tiết thu nhập",
        subtitle = if (summary.from.isNotBlank() && summary.to.isNotBlank()) {
            "Khoảng ${incomeFullDateLabel(summary.from)} → ${incomeFullDateLabel(summary.to)}."
        } else {
            "Số liệu do máy chủ cung cấp."
        }
    ) {
        InfoRow(
            label = "Cước phí gộp",
            value = formatGrossAmount(summary.grossFareMinor, summary.currency)
        )
        InfoRow(
            label = "Tip",
            value = formatGrossAmount(summary.tipsMinor, summary.currency)
        )
        InfoRow(
            label = "Tổng cộng",
            value = formatGrossAmount(summary.totalMinor, summary.currency),
            valueColor = ProductionInk
        )
        InfoRow(
            label = "Chuyến hoàn thành",
            value = summary.completedTrips.toString()
        )
        InfoRow(
            label = "Đã uỷ quyền thanh toán",
            value = summary.paymentAuthorizedTrips.toString()
        )
        InfoRow(
            label = "Đã thu tiền",
            value = summary.capturedTrips.toString()
        )
    }

    if (summary.byServiceTier.isNotEmpty()) {
        SectionCard(title = "Theo dịch vụ") {
            summary.byServiceTier.forEach { tier ->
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
                            formatGrossAmount(tier.totalMinor, summary.currency)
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
            earnings.daily.days.forEach { day ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = incomeFullDateLabel(day.date),
                        style = MaterialTheme.typography.bodySmall,
                        color = ProductionMuted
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

@Composable
private fun IncomeHero(
    periodTitle: String,
    totalText: String,
    tripsText: String
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(ProductionInk, Color(0xFF1B2136))
                )
            )
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = periodTitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White.copy(alpha = 0.7f)
                    )
                    Text(
                        text = totalText,
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                    Text(
                        text = tripsText,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.75f),
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .background(Color.White.copy(alpha = 0.12f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.TrendingUp,
                        contentDescription = null,
                        tint = IncomeTealBright,
                        modifier = Modifier.size(23.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = {},
                enabled = false,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .semantics { stateDescription = "Sắp hỗ trợ" },
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = IncomeTeal,
                    contentColor = IncomeWhite,
                    disabledContainerColor = IncomeTeal.copy(alpha = 0.38f),
                    disabledContentColor = IncomeWhite.copy(alpha = 0.86f)
                )
            ) {
                Icon(
                    imageVector = Icons.Rounded.AccountBalanceWallet,
                    contentDescription = null,
                    modifier = Modifier.size(19.dp)
                )
                Spacer(modifier = Modifier.width(7.dp))
                Text(text = "Rút tiền", fontWeight = FontWeight.Bold)
            }
            Text(
                text = "Tính năng rút tiền sắp hỗ trợ.",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.58f),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
            )
        }
    }
}

@Composable
private fun IncomeChartCard(
    periodDays: Int,
    daily: DriverDailyEarnings
) {
    val isHourly = periodDays == 1
    val bars = if (isHourly) {
        emptyList()
    } else {
        incomeDailyBars(
            daily = daily,
            useWeekdayLabels = periodDays <= 7
        )
    }
    val subtitle = when {
        isHourly -> "Máy chủ chưa cung cấp dữ liệu theo giờ."
        daily.days.isEmpty() -> "Máy chủ chưa trả về số liệu theo ngày."
        bars.size < daily.days.size -> "Số liệu máy chủ · ${bars.size} ngày gần nhất."
        else -> "Số liệu máy chủ theo ngày. Không nội suy."
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = IncomeWhite,
        border = BorderStroke(1.dp, ProductionLine)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = incomeChartTitle(periodDays),
                        style = MaterialTheme.typography.titleSmall,
                        color = ProductionInk,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = ProductionMuted
                    )
                }
                if (bars.isNotEmpty()) {
                    IncomeCountChip(text = "${bars.size} ngày")
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            when {
                isHourly -> IncomeChartEmpty(
                    icon = Icons.Rounded.Schedule,
                    title = "Chưa có dữ liệu theo khung giờ",
                    message = "Máy chủ hiện chỉ trả tổng theo ngày, chưa có số liệu " +
                        "theo giờ. Không có cột nào được tạo thay thế."
                )
                bars.isEmpty() -> IncomeChartEmpty(
                    icon = Icons.Rounded.BarChart,
                    title = "Chưa có dữ liệu theo ngày",
                    message = "Máy chủ chưa trả về số liệu thu nhập theo ngày."
                )
                bars.none { it.amountMinor > 0L } -> IncomeChartEmpty(
                    icon = Icons.Rounded.BarChart,
                    title = "Chưa phát sinh thu nhập",
                    message = "Các ngày trong kỳ đều ghi nhận 0đ từ máy chủ."
                )
                else -> IncomeBarChart(bars = bars)
            }
        }
    }
}

@Composable
private fun IncomeCountChip(text: String) {
    Surface(
        shape = CircleShape,
        color = IncomeMint
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = IncomeTeal,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

@Composable
private fun IncomeChartEmpty(
    icon: ImageVector,
    title: String,
    message: String
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 136.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(ProductionSand.copy(alpha = 0.72f)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = IncomeTeal,
                modifier = Modifier.size(26.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = ProductionInk,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.labelSmall,
                color = ProductionMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 3.dp)
            )
        }
    }
}

@Composable
private fun IncomeBarChart(bars: List<IncomeBar>) {
    val peak = bars.maxOf { it.amountMinor }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(152.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        bars.forEach { bar ->
            val isPeak = bar.amountMinor == peak
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(if (bars.size > 10) 0.72f else 0.52f)
                            .height(
                                if (bar.amountMinor > 0L) {
                                    max(4f, 96f * bar.fraction).dp
                                } else {
                                    2.dp
                                }
                            )
                            .clip(
                                RoundedCornerShape(
                                    topStart = 7.dp,
                                    topEnd = 7.dp
                                )
                            )
                            .background(
                                if (isPeak) {
                                    IncomeTeal
                                } else {
                                    IncomeTeal.copy(alpha = 0.28f)
                                }
                            )
                            .semantics {
                                contentDescription = bar.contentDescription
                            }
                    )
                }
                Text(
                    text = bar.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isPeak) IncomeTeal else ProductionMuted,
                    fontWeight = if (isPeak) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    modifier = Modifier.padding(top = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun IncomeStatTile(
    icon: ImageVector,
    value: String,
    label: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = IncomeWhite,
        border = BorderStroke(1.dp, ProductionLine)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = IncomeTeal,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleSmall,
                color = ProductionInk,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 6.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = ProductionMuted
            )
        }
    }
}

@Composable
private fun IncomeLoadingCard(
    message: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = IncomeWhite,
        border = BorderStroke(1.dp, ProductionLine)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp)
                .semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                },
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                color = IncomeTeal,
                trackColor = IncomeTeal.copy(alpha = 0.18f),
                strokeWidth = 2.dp
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = ProductionMuted,
                modifier = Modifier.padding(start = 10.dp)
            )
        }
    }
}

@Composable
private fun IncomeMessageCard(
    icon: ImageVector,
    title: String,
    message: String,
    actionText: String?,
    onAction: (() -> Unit)?,
    modifier: Modifier = Modifier,
    isError: Boolean = false
) {
    val iconContainer = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        IncomeMint
    }
    val iconTint = if (isError) {
        MaterialTheme.colorScheme.error
    } else {
        IncomeTeal
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = IncomeWhite,
        border = BorderStroke(1.dp, ProductionLine)
    ) {
        Column(
            modifier = Modifier.padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .background(iconContainer, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(24.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = ProductionInk,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 14.dp)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = ProductionMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp)
            )
            if (actionText != null && onAction != null) {
                Spacer(modifier = Modifier.height(16.dp))
                OutlinedButton(
                    onClick = onAction,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(1.dp, IncomeTeal.copy(alpha = 0.42f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = Color.Transparent,
                        contentColor = IncomeTeal
                    )
                ) {
                    Text(
                        text = actionText,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

private fun serviceTierLabel(serviceTier: String): String = when (serviceTier.uppercase()) {
    "MOTORBIKE", "BIKE" -> "Xe máy"
    "CAR" -> "Ô tô"
    "LARGE_CAR" -> "Ô tô lớn"
    else -> serviceTier
}
