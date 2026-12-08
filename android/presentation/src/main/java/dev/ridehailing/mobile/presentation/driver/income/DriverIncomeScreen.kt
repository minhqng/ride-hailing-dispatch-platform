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
import androidx.compose.material.icons.rounded.Star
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
import androidx.compose.ui.platform.testTag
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
import dev.ridehailing.mobile.presentation.driver.home.DriverRatingUiState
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
private val IncomeRatingAmber = Color(0xFFB7791F)

private data class IncomePeriod(
    val days: Int,
    val label: String
)

private val IncomePeriods = listOf(1, 7, 30).map { days ->
    IncomePeriod(days = days, label = incomePeriodLabel(days))
}

/** Plain Vietnamese period label; the server window stays the same UTC window. */
internal fun incomePeriodLabel(days: Int): String = when (days) {
    1 -> "Hôm nay"
    7 -> "7 ngày"
    30 -> "30 ngày"
    else -> "$days ngày"
}

/**
 * The earnings projection is server-owned and low-churn, so 15s keeps today's
 * gross total current without the old manual-refresh requirement.
 */
internal val DriverIncomeRefreshInterval: Duration = 15.seconds

/**
 * Driver Income tab. It reads the existing Trip-owned gross earnings
 * projection exposed by [DriverHomeUiState] plus the Trip-owned rating
 * aggregate; an unavailable backend renders an honest empty state and never
 * invents income, chart bars, a rating or a payout.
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
            topBar = {
                IncomeHeader(
                    onBack = backHandler,
                    rating = content?.rating ?: DriverRatingUiState.Loading
                )
            }
        ) { contentPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
            ) {
                IncomeRatingCard(
                    rating = content?.rating ?: DriverRatingUiState.Loading,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .padding(top = 10.dp)
                )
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
    onBack: (() -> Unit)?,
    rating: DriverRatingUiState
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
                    text = "Theo dõi thu nhập chuyến và tip",
                    style = MaterialTheme.typography.bodySmall,
                    color = ProductionMuted
                )
            }
            IncomeRatingChip(rating = rating)
        }
    }
}

@Composable
private fun IncomeRatingChip(rating: DriverRatingUiState) {
    val summary = (rating as? DriverRatingUiState.Loaded)?.summary
    val loaded = summary != null
    val label = if (loaded) {
        incomeRatingLabel(summary?.average, summary?.count) ?: "Chưa có"
    } else {
        null
    }
    val description = when {
        summary != null -> incomeRatingDescription(summary.average, summary.count)
        rating is DriverRatingUiState.Loading -> "Đang tải đánh giá"
        else -> "Chưa tải được đánh giá"
    }
    Surface(
        shape = CircleShape,
        color = ProductionSand
    ) {
        Row(
            modifier = Modifier
                .semantics(mergeDescendants = true) {
                    contentDescription = description
                }
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (label != null) {
                    Icons.Rounded.Star
                } else {
                    Icons.Rounded.StarBorder
                },
                contentDescription = null,
                tint = if (label != null) IncomeRatingAmber else ProductionMuted,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = label ?: "—",
                style = MaterialTheme.typography.labelMedium,
                color = if (label != null) ProductionInk else ProductionMuted,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 4.dp)
            )
        }
    }
}

/**
 * Real Trip-owned rating aggregate. Only a loaded, positive count draws filled
 * stars; loading and unavailable are neutral text with no star, and a zero
 * count says "Chưa có đánh giá" with outline stars only.
 */
@Composable
private fun IncomeRatingCard(
    rating: DriverRatingUiState,
    modifier: Modifier = Modifier
) {
    val summary = (rating as? DriverRatingUiState.Loaded)?.summary
    Surface(
        modifier = modifier.testTag("driver_income_rating_card"),
        shape = RoundedCornerShape(20.dp),
        color = IncomeWhite,
        border = BorderStroke(1.dp, ProductionLine)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Đánh giá của bạn",
                    style = MaterialTheme.typography.labelMedium,
                    color = ProductionMuted,
                    fontWeight = FontWeight.Medium
                )
                when {
                    summary == null && rating is DriverRatingUiState.Loading -> Text(
                        text = "Đang tải đánh giá…",
                        style = MaterialTheme.typography.bodySmall,
                        color = ProductionMuted,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                    summary == null -> Text(
                        text = "Chưa tải được đánh giá",
                        style = MaterialTheme.typography.bodySmall,
                        color = ProductionMuted,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                    summary.hasRatings -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(top = 2.dp)
                    ) {
                        IncomeRatingStars(
                            average = summary.average,
                            count = summary.count
                        )
                        Text(
                            text = "${incomeRatingLabel(summary.average, summary.count)}/5 · " +
                                incomeRatingCountLabel(summary.count),
                            style = MaterialTheme.typography.bodySmall,
                            color = ProductionInk,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                    else -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(top = 2.dp)
                    ) {
                        IncomeRatingStars(average = null, count = 0)
                        Text(
                            text = "Chưa có đánh giá",
                            style = MaterialTheme.typography.bodySmall,
                            color = ProductionMuted,
                            modifier = Modifier.padding(start = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IncomeRatingStars(
    average: Double?,
    count: Int
) {
    val filled = incomeFilledStarCount(average, count)
    Row(modifier = Modifier.testTag("driver_income_rating_stars")) {
        repeat(5) { index ->
            Icon(
                imageVector = if (index < filled) {
                    Icons.Rounded.Star
                } else {
                    Icons.Rounded.StarBorder
                },
                contentDescription = null,
                tint = if (index < filled) IncomeRatingAmber else ProductionMuted.copy(alpha = 0.5f),
                modifier = Modifier.size(16.dp)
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
                text = "Số liệu thu nhập là ước tính. Cột tổng có tip chỉ tính số tiền đã ghi nhận.",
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
        totalMinor = summary.grossFareMinor,
        completedTrips = summary.completedTrips
    )
    val netHeadline = incomeNetHeadline(summary)
    IncomeHero(
        periodTitle = incomePeriodTitle(periodDays),
        totalText = netHeadline ?: "—",
        tripsText = "${summary.completedTrips} chuyến đã hoàn thành",
        estimateNote = if (netHeadline != null) {
            "Thu nhập cước (ước tính) · chưa gồm tip"
        } else {
            "Máy chủ chưa cung cấp thu nhập cước cho kỳ này."
        }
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
            label = "Cước gộp/chuyến",
            modifier = Modifier.weight(1f)
        )
    }

    SectionCard(
        title = "Chi tiết thu nhập",
        subtitle = if (summary.from.isNotBlank() && summary.to.isNotBlank()) {
            "Khoảng ${incomeFullDateLabel(summary.from)} → ${incomeFullDateLabel(incomeWindowLastDay(summary.to))}."
        } else {
            "Số liệu do máy chủ cung cấp."
        }
    ) {
        EarningsProjectionRows(
            currency = summary.currency,
            grossFareMinor = summary.grossFareMinor,
            commissionMinor = summary.commissionMinor,
            taxMinor = summary.taxMinor,
            driverNetMinor = summary.driverNetMinor,
            tipsMinor = summary.tipsMinor,
            netTotalMinor = summary.netTotalMinor,
            legacyTrips = summary.legacyTrips
        )
        InfoRow(
            label = "Chuyến hoàn thành",
            value = summary.completedTrips.toString()
        )
        InfoRow(
            label = "Chuyến đã xác nhận thanh toán",
            value = summary.paymentAuthorizedTrips.toString()
        )
        InfoRow(
            label = "Chuyến đã thu tiền hoặc đã xác nhận",
            value = summary.capturedTrips.toString()
        )
    }

    summary.byServiceTier.forEach { tier ->
        SectionCard(title = serviceTierLabel(tier.serviceTier), subtitle = "${tier.trips} chuyến") {
            EarningsProjectionRows(
                currency = summary.currency,
                grossFareMinor = tier.grossFareMinor,
                commissionMinor = tier.commissionMinor,
                taxMinor = tier.taxMinor,
                driverNetMinor = tier.driverNetMinor,
                tipsMinor = tier.tipsMinor,
                netTotalMinor = tier.netTotalMinor,
                legacyTrips = tier.legacyTrips
            )
        }
    }
}

@Composable
private fun IncomeHero(
    periodTitle: String,
    totalText: String,
    tripsText: String,
    estimateNote: String? = null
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
                    estimateNote?.let { note ->
                        Text(
                            text = note,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White.copy(alpha = 0.62f),
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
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
            // Payout is roadmap P2-5 and out of scope (docs/07 §3.5: earnings are a
            // gross Trip-side projection, not a bank transfer). A permanently
            // disabled button is an unusable affordance, so the card states the
            // limitation as information instead of offering a control that can
            // never run. No cash-out contract exists, so nothing is lost.
            Text(
                text = "Số tiền trên là ước tính từ chuyến đi, chưa phải số tiền chi trả. " +
                    "TỚI chưa hỗ trợ rút tiền.",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.82f),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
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
        bars.size < daily.days.size -> "Cước gộp và tip đã ghi nhận · ${bars.size} ngày gần nhất."
        else -> "Cước gộp và tip đã ghi nhận theo ngày."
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
