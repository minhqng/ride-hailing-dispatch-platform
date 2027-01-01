package dev.ridehailing.mobile.presentation.driver.trips

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.LocalTaxi
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.domain.driver.DriverDailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.theme.CardShape
import dev.ridehailing.mobile.presentation.designsystem.theme.PillShape
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.designsystem.components.isLegacyFareVersion
import dev.ridehailing.mobile.presentation.driver.income.EarningsProjectionRows
import dev.ridehailing.mobile.presentation.driver.home.DriverEarningsUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiAction
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.driver.offer.shortTripReference
import dev.ridehailing.mobile.presentation.navigation.production.ProductionToiColorScheme
import dev.ridehailing.mobile.presentation.navigation.production.formatGrossAmount
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiLogoMark
import dev.ridehailing.mobile.presentation.toi.ToiStatusPill
import java.time.LocalDate
import java.time.format.DateTimeFormatter

private val TripDayFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM")
private val TripDayYearFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/yyyy")

internal enum class DriverTripsFilter(val label: String) {
    ALL("Tất cả"),
    TODAY("Hôm nay"),
    COMPLETED("Hoàn thành")
}

/** A server-aggregated day of completed trips. */
internal data class DriverTripDay(
    val dateIso: String,
    val label: String,
    val trips: Int,
    val paymentAuthorizedTrips: Int,
    val capturedTrips: Int,
    val grossFareMinor: Long,
    val tipsMinor: Long,
    val totalMinor: Long,
    val currency: String,
    val commissionMinor: Long? = null,
    val taxMinor: Long? = null,
    val driverNetMinor: Long? = null,
    val netTotalMinor: Long? = null,
    val legacyTrips: Int? = null
)

internal fun buildDriverTripDays(
    daily: DriverDailyEarnings,
    today: LocalDate = LocalDate.now()
): List<DriverTripDay> = daily.days
    .filter { it.trips > 0 }
    .sortedByDescending { it.date }
    .map { day ->
        DriverTripDay(
            dateIso = day.date,
            label = driverTripDayLabel(day.date, today),
            trips = day.trips,
            paymentAuthorizedTrips = day.paymentAuthorizedTrips,
            capturedTrips = day.capturedTrips,
            grossFareMinor = day.grossFareMinor,
            tipsMinor = day.tipsMinor,
            totalMinor = day.totalMinor,
            currency = daily.currency,
            commissionMinor = day.commissionMinor,
            taxMinor = day.taxMinor,
            driverNetMinor = day.driverNetMinor,
            netTotalMinor = day.netTotalMinor,
            legacyTrips = day.legacyTrips
        )
    }

internal fun driverTripDayLabel(
    dateIso: String,
    today: LocalDate = LocalDate.now()
): String {
    val date = runCatching { LocalDate.parse(dateIso) }.getOrNull() ?: return dateIso
    return when (date) {
        today -> "Hôm nay"
        today.minusDays(1) -> "Hôm qua"
        else -> if (date.year == today.year) {
            date.format(TripDayFormatter)
        } else {
            date.format(TripDayYearFormatter)
        }
    }
}

internal fun filterDriverTripDays(
    days: List<DriverTripDay>,
    filter: DriverTripsFilter,
    today: LocalDate = LocalDate.now()
): List<DriverTripDay> = when (filter) {
    DriverTripsFilter.ALL,
    DriverTripsFilter.COMPLETED -> days
    DriverTripsFilter.TODAY -> days.filter { it.dateIso == today.toString() }
}

internal fun driverTripsCountLabel(
    earnings: DriverEarningsUiState,
    hasActiveTrip: Boolean
): String? = when (earnings) {
    is DriverEarningsUiState.Loaded -> "${earnings.summary.completedTrips} chuyến"
    else -> if (hasActiveTrip) "Đang phục vụ" else null
}

internal fun driverTripStatusLabel(status: DriverStatus?): String = when (status) {
    DriverStatus.OFFLINE -> "Đang ngoại tuyến"
    DriverStatus.AVAILABLE -> "Đang trực tuyến"
    DriverStatus.RESERVED -> "Đã giữ chuyến"
    DriverStatus.ON_TRIP -> "Đang phục vụ"
    null -> "Chưa xác định"
}

internal fun driverTripStatusStyle(status: DriverStatus?): StatusStyle = when (status) {
    DriverStatus.ON_TRIP -> StatusStyle.SUCCESS
    DriverStatus.RESERVED -> StatusStyle.WARNING
    DriverStatus.AVAILABLE -> StatusStyle.NEUTRAL
    DriverStatus.OFFLINE -> StatusStyle.NEUTRAL
    null -> StatusStyle.NEUTRAL
}

/** Shows the current assignment, daily aggregates and paginated completed trips. */
@Composable
fun DriverTripsScreen(
    viewModel: DriverHomeViewModel,
    modifier: Modifier = Modifier,
    onNavigateToTrip: (String) -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val earningsTrips by viewModel.earningsTrips.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.onAction(DriverHomeUiAction.RefreshEarningsTrips)
        onPauseOrDispose {}
    }

    DriverTripsScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        onNavigateToTrip = onNavigateToTrip,
        earningsTrips = earningsTrips,
        modifier = modifier
    )
}

@Composable
fun DriverTripsScreenContent(
    uiState: DriverHomeUiState,
    onAction: (DriverHomeUiAction) -> Unit,
    modifier: Modifier = Modifier,
    onNavigateToTrip: (String) -> Unit = {},
    earningsTrips: DriverEarningsTripsUiState = DriverEarningsTripsUiState.Unavailable
) {
    MaterialTheme(colorScheme = ProductionToiColorScheme) {
        AppScaffold(modifier = modifier) { contentPadding ->
            when (uiState) {
                is DriverHomeUiState.Loading -> {
                    LoadingState(
                        message = "Đang tải chuyến…",
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
                is DriverHomeUiState.Error -> {
                    ErrorState(
                        title = "Không thể tải chuyến",
                        message = uiState.message,
                        retryText = "Thử lại",
                        onRetryClick = { onAction(DriverHomeUiAction.Refresh) },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(contentPadding)
                    )
                }
                is DriverHomeUiState.Content -> {
                    DriverTripsContent(
                        uiState = uiState,
                        onAction = onAction,
                        onNavigateToTrip = onNavigateToTrip,
                        earningsTrips = earningsTrips,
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
private fun DriverTripsContent(
    uiState: DriverHomeUiState.Content,
    onAction: (DriverHomeUiAction) -> Unit,
    onNavigateToTrip: (String) -> Unit,
    earningsTrips: DriverEarningsTripsUiState,
    modifier: Modifier = Modifier
) {
    var filterName by rememberSaveable { mutableStateOf(DriverTripsFilter.ALL.name) }
    val filter = DriverTripsFilter.entries
        .firstOrNull { it.name == filterName }
        ?: DriverTripsFilter.ALL
    var selectedDayIso by rememberSaveable { mutableStateOf<String?>(null) }

    val earnings = uiState.earnings
    val loaded = earnings as? DriverEarningsUiState.Loaded
    val today = remember { LocalDate.now() }
    val allDays = remember(loaded?.daily, today) {
        loaded?.let { buildDriverTripDays(it.daily, today) }.orEmpty()
    }
    val visibleDays = remember(allDays, filter, today) {
        filterDriverTripDays(allDays, filter, today)
    }
    val activeTripId = uiState.driverState?.currentTripId
    val selectedDay = selectedDayIso?.let { iso -> allDays.firstOrNull { it.dateIso == iso } }
    val hasCompletedHistory = loaded != null &&
        (loaded.summary.completedTrips > 0 || allDays.isNotEmpty())
    val globalEmpty = loaded != null && !hasCompletedHistory && activeTripId == null

    Column(modifier = modifier.fillMaxSize()) {
        TripsHeader(
            countLabel = driverTripsCountLabel(earnings, activeTripId != null),
            filter = filter,
            onFilterChange = { filterName = it.name },
            onRefresh = { onAction(DriverHomeUiAction.Refresh) }
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.screenHorizontal)
                .padding(top = Spacing.medium, bottom = Spacing.extraLarge),
            verticalArrangement = Arrangement.spacedBy(Spacing.medium - Spacing.extraSmall)
        ) {
            if (activeTripId != null && filter != DriverTripsFilter.COMPLETED) {
                ActiveTripCard(
                    tripId = activeTripId,
                    driverStatus = uiState.driverState.status,
                    onClick = { onNavigateToTrip(activeTripId) }
                )
            }

            when (earnings) {
                is DriverEarningsUiState.Loaded -> {
                    if (hasCompletedHistory) {
                        TripSummaryHero(earnings)
                    }
                    if (globalEmpty) {
                        TripsEmptyCard(
                            title = "Chưa có chuyến nào",
                            message = "Khi bạn hoàn thành chuyến đầu tiên, tổng kết chuyến " +
                                "sẽ xuất hiện tại đây.",
                            actionText = "Làm mới",
                            onActionClick = { onAction(DriverHomeUiAction.Refresh) }
                        )
                    } else {
                        TripsListHeading(
                            periodDays = earnings.periodDays,
                            dayCount = visibleDays.size,
                            filter = filter
                        )
                        if (visibleDays.isEmpty()) {
                            TripsEmptyCard(
                                title = filterEmptyTitle(filter),
                                message = filterEmptyMessage(filter),
                                actionText = if (filter == DriverTripsFilter.ALL) {
                                    "Làm mới"
                                } else {
                                    "Xem tất cả"
                                },
                                onActionClick = {
                                    if (filter == DriverTripsFilter.ALL) {
                                        onAction(DriverHomeUiAction.Refresh)
                                    } else {
                                        filterName = DriverTripsFilter.ALL.name
                                    }
                                }
                            )
                        } else {
                            visibleDays.forEach { day ->
                                TripDayCard(
                                    day = day,
                                    onClick = { selectedDayIso = day.dateIso }
                                )
                            }
                        }
                    }
                }
                is DriverEarningsUiState.Loading -> {
                    TripsListHeading(
                        periodDays = null,
                        dayCount = null,
                        filter = filter
                    )
                    TripsLoadingCard()
                }
                is DriverEarningsUiState.Error -> {
                    TripsListHeading(
                        periodDays = null,
                        dayCount = null,
                        filter = filter
                    )
                    TripsMessageCard(
                        title = "Không thể tải tổng hợp chuyến",
                        message = earnings.message,
                        actionText = "Thử lại",
                        onActionClick = {
                            onAction(DriverHomeUiAction.RefreshEarnings(30))
                        }
                    )
                }
                DriverEarningsUiState.Unavailable -> {
                    TripsListHeading(
                        periodDays = null,
                        dayCount = null,
                        filter = filter
                    )
                    TripsMessageCard(
                        title = "Chưa có dữ liệu chuyến",
                        message = "Máy chủ chưa cung cấp tổng hợp chuyến cho tài khoản này. " +
                            "Không có chuyến hoặc cước phí nào được tạo thay thế.",
                        actionText = "Thử tải lại",
                        onActionClick = {
                            onAction(DriverHomeUiAction.RefreshEarnings(30))
                        }
                    )
                }
            }

            EarningsTripsSection(
                state = earningsTrips,
                onRefresh = { onAction(DriverHomeUiAction.RefreshEarningsTrips) },
                onRetry = { onAction(DriverHomeUiAction.RetryEarningsTrips) },
                onLoadMore = { onAction(DriverHomeUiAction.LoadMoreEarningsTrips) },
                onRetryLoadMore = { onAction(DriverHomeUiAction.RetryLoadMoreEarningsTrips) },
                onOpenTrip = onNavigateToTrip
            )

            Text(
                text = "Tổng hợp từ các chuyến đã hoàn thành do máy chủ ghi nhận. " +
                    "Lịch sử theo chuyến do máy chủ cung cấp; các con số là ước tính, " +
                    "chưa phải thanh toán thật.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Spacing.extraSmall)
            )
        }
    }

    selectedDay?.let { day ->
        TripDayDetailDialog(
            day = day,
            onDismiss = { selectedDayIso = null }
        )
    }
}

@Composable
private fun TripsHeader(
    countLabel: String?,
    filter: DriverTripsFilter,
    onFilterChange: (DriverTripsFilter) -> Unit,
    onRefresh: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Color.White,
        shadowElevation = 2.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.screenHorizontal, vertical = 14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ToiLogoMark(size = 36.dp)
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp)
                ) {
                    Text(
                        text = "Chuyến đi",
                        style = MaterialTheme.typography.titleLarge,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Chuyến đang phục vụ và tổng hợp từ máy chủ.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (countLabel != null) {
                    Spacer(modifier = Modifier.width(8.dp))
                    ToiStatusPill(
                        text = countLabel,
                        icon = Icons.Rounded.LocalTaxi,
                        tint = ToiBrand.Teal
                    )
                }
            }

            Spacer(modifier = Modifier.height(Spacing.medium))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.small)
                ) {
                    DriverTripsFilter.entries.forEach { entry ->
                        TripFilterChip(
                            label = entry.label,
                            selected = filter == entry,
                            onClick = { onFilterChange(entry) }
                        )
                    }
                }
                Spacer(modifier = Modifier.width(Spacing.small))
                RefreshButton(onClick = onRefresh)
            }
        }
    }
}

@Composable
private fun TripFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .clip(PillShape)
            .selectable(
                selected = selected,
                role = Role.Tab,
                onClick = onClick
            ),
        shape = PillShape,
        color = if (selected) ToiBrand.Navy else Color.White,
        contentColor = if (selected) Color.White else ToiBrand.Navy,
        border = if (selected) null else BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun RefreshButton(onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .size(38.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        shape = CircleShape,
        color = ToiBrand.Sand,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = "Làm mới chuyến",
                tint = ToiBrand.Navy,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun ActiveTripCard(
    tripId: String,
    driverStatus: DriverStatus?,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(22.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Teal.copy(alpha = 0.45f)),
        shadowElevation = 2.dp
    ) {
        Column(modifier = Modifier.padding(Spacing.medium)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .background(ToiBrand.Teal, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocalTaxi,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp)
                ) {
                    Text(
                        text = "CHUYẾN ĐANG PHỤ TRÁCH",
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.8.sp),
                        color = ToiBrand.Teal,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Chuyến đang phục vụ",
                        style = MaterialTheme.typography.titleMedium,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Mã chuyến · ${shortTripReference(tripId)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = ToiBrand.Muted,
                    modifier = Modifier.size(20.dp)
                )
            }

            Spacer(modifier = Modifier.height(Spacing.medium - Spacing.extraSmall))

            HorizontalDivider(color = ToiBrand.Line)

            Row(
                modifier = Modifier.padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusChip(
                    label = driverTripStatusLabel(driverStatus),
                    style = driverTripStatusStyle(driverStatus)
                )
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "Mở chuyến",
                    style = MaterialTheme.typography.labelMedium,
                    color = ToiBrand.Teal,
                    fontWeight = FontWeight.Bold
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier
                        .padding(start = 2.dp)
                        .size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun TripSummaryHero(earnings: DriverEarningsUiState.Loaded) {
    val summary = earnings.summary
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(ToiBrand.NavySoft, ToiBrand.Navy)
                )
            )
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "TỔNG KẾT ${earnings.periodDays} NGÀY",
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.9.sp),
                        color = Color.White.copy(alpha = 0.66f),
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = formatGrossAmount(summary.totalMinor, summary.currency),
                        style = MaterialTheme.typography.headlineSmall,
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                    Text(
                        text = "${summary.completedTrips} chuyến hoàn thành · " +
                            "cước gộp và tip đã ghi nhận",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.72f)
                    )
                }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(ToiBrand.Teal, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocalTaxi,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(23.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.small)) {
                HeroMetric(
                    value = summary.completedTrips.toString(),
                    label = "chuyến",
                    modifier = Modifier.weight(1f)
                )
                HeroMetric(
                    value = summary.capturedTrips.toString(),
                    label = "thu / mô phỏng",
                    modifier = Modifier.weight(1f)
                )
                HeroMetric(
                    value = summary.paymentAuthorizedTrips.toString(),
                    label = "uỷ quyền",
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun HeroMetric(
    value: String,
    label: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .background(Color.White.copy(alpha = 0.10f), RoundedCornerShape(14.dp))
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleSmall,
            color = Color.White,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.68f)
        )
    }
}

@Composable
private fun TripsListHeading(
    periodDays: Int?,
    dayCount: Int?,
    filter: DriverTripsFilter
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.extraSmall, vertical = Spacing.extraSmall),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = when (filter) {
                    DriverTripsFilter.TODAY -> "Chuyến hôm nay"
                    else -> "Chuyến hoàn thành"
                },
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = when {
                    filter == DriverTripsFilter.TODAY ->
                        "Chuyến hoàn thành trong ngày, theo máy chủ."
                    periodDays != null -> "Số liệu máy chủ trong $periodDays ngày."
                    else -> "Số liệu được đọc từ máy chủ."
                },
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted
            )
        }
        if (dayCount != null && dayCount > 0) {
            Text(
                text = "$dayCount ngày",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Muted
            )
        }
    }
}

@Composable
private fun TripDayCard(
    day: DriverTripDay,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line),
        shadowElevation = 1.dp
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .background(ToiBrand.Mint, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocalTaxi,
                        contentDescription = null,
                        tint = ToiBrand.Teal,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 10.dp)
                ) {
                    Text(
                        text = day.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${day.trips} chuyến · ${day.capturedTrips} thu / mô phỏng",
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    StatusChip(
                        label = "Hoàn thành",
                        style = StatusStyle.SUCCESS,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = formatGrossAmount(day.totalMinor, day.currency),
                        style = MaterialTheme.typography.titleMedium,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                    Text(
                        text = "Tổng cộng",
                        style = MaterialTheme.typography.labelSmall,
                        color = ToiBrand.Muted
                    )
                }
            }

            HorizontalDivider(
                color = ToiBrand.Line,
                modifier = Modifier.padding(top = 11.dp, bottom = 9.dp)
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Cước phí ${formatGrossAmount(day.grossFareMinor, day.currency)}" +
                        " · Tip ghi nhận ${formatGrossAmount(day.tipsMinor, day.currency)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "Chi tiết",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Teal,
                    fontWeight = FontWeight.Bold
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier
                        .padding(start = 1.dp)
                        .size(17.dp)
                )
            }
        }
    }
}

@Composable
private fun TripsLoadingCard() {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Row(
            modifier = Modifier.padding(Spacing.cardPadding),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                color = ToiBrand.Teal,
                trackColor = ToiBrand.Mint,
                strokeWidth = 2.5.dp
            )
            Column(modifier = Modifier.padding(start = Spacing.medium)) {
                Text(
                    text = "Đang tải tổng hợp chuyến…",
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Dữ liệu được đọc từ máy chủ.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
        }
    }
}

@Composable
private fun TripsMessageCard(
    title: String,
    message: String,
    actionText: String,
    onActionClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(
            modifier = Modifier.padding(Spacing.cardPadding),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .background(ToiBrand.Mint, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.LocalTaxi,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(24.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = Spacing.small)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = Spacing.extraSmall)
            )
            TextButton(
                onClick = onActionClick,
                colors = ButtonDefaults.textButtonColors(contentColor = ToiBrand.Teal)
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

@Composable
private fun TripsEmptyCard(
    title: String,
    message: String,
    actionText: String,
    onActionClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CardShape,
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.large, vertical = Spacing.extraLarge),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .background(ToiBrand.Mint, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.LocalTaxi,
                    contentDescription = null,
                    tint = ToiBrand.Teal,
                    modifier = Modifier.size(26.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = Spacing.medium)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = Spacing.extraSmall)
            )
            TextButton(
                onClick = onActionClick,
                colors = ButtonDefaults.textButtonColors(contentColor = ToiBrand.Teal)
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

@Composable
private fun TripDayDetailDialog(
    day: DriverTripDay,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(26.dp),
        containerColor = Color.White,
        title = {
            Column {
                Text(
                    text = "Chi tiết ngày",
                    style = MaterialTheme.typography.titleLarge,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = day.label,
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.small)) {
                StatusChip(
                    label = "Hoàn thành",
                    style = StatusStyle.SUCCESS
                )
                InfoRow(label = "Ngày", value = day.dateIso)
                InfoRow(label = "Số chuyến", value = day.trips.toString())
                InfoRow(
                    label = "Đã uỷ quyền",
                    value = day.paymentAuthorizedTrips.toString()
                )
                InfoRow(label = "Có xác nhận thu hoặc mô phỏng", value = day.capturedTrips.toString())
                EarningsProjectionRows(
                    currency = day.currency,
                    grossFareMinor = day.grossFareMinor,
                    commissionMinor = day.commissionMinor,
                    taxMinor = day.taxMinor,
                    driverNetMinor = day.driverNetMinor,
                    tipsMinor = day.tipsMinor,
                    netTotalMinor = day.netTotalMinor,
                    legacyTrips = day.legacyTrips
                )
                Text(
                    text = "Số liệu gộp từ các chuyến đã hoàn thành do máy chủ ghi nhận.",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = ToiBrand.Teal)
            ) {
                Text(
                    text = "Đóng",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    )
}

private fun filterEmptyTitle(filter: DriverTripsFilter): String = when (filter) {
    DriverTripsFilter.TODAY -> "Hôm nay chưa có chuyến"
    DriverTripsFilter.COMPLETED -> "Chưa có chuyến hoàn thành"
    DriverTripsFilter.ALL -> "Chưa có chuyến hoàn thành"
}

private fun filterEmptyMessage(filter: DriverTripsFilter): String = when (filter) {
    DriverTripsFilter.TODAY ->
        "Hôm nay chưa có chuyến nào hoàn thành. Chuyến mới sẽ xuất hiện khi máy chủ ghi nhận."
    DriverTripsFilter.COMPLETED ->
        "Chưa có chuyến hoàn thành trong khoảng thời gian máy chủ cung cấp."
    DriverTripsFilter.ALL ->
        "Chuyến đã hoàn thành sẽ xuất hiện khi máy chủ ghi nhận. Bạn có thể làm mới để kiểm tra."
}

// ---------------------------------------------------------------------------
// Per-trip earnings history
// ---------------------------------------------------------------------------

/**
 * A sandbox online payment outranks every cash state, as on the server: a trip
 * booked as CASH and then paid online keeps `paymentMethod = CASH` and an
 * unconfirmed cash collection, but its money is settled.
 */
private fun isEarningsTripOnlinePaid(trip: dev.ridehailing.mobile.domain.driver.DriverEarningsTrip): Boolean =
    trip.paymentStatus.equals("ONLINE_PAID", ignoreCase = true)

/** Truthful money-state chip copy; never claims more than the server reported. */
internal fun earningsTripMoneyStatusLabel(trip: dev.ridehailing.mobile.domain.driver.DriverEarningsTrip): String {
    if (isEarningsTripOnlinePaid(trip)) return "Đã thanh toán online"
    if (trip.paymentMethod.equals("CASH", ignoreCase = true)) {
        return when (trip.cashConfirmed) {
            true -> "Đã thu (tài xế xác nhận)"
            false -> "Chờ thu tiền mặt"
            null -> "Chưa xác nhận thu"
        }
    }
    return when {
        trip.paymentStatus?.equals("CAPTURED", ignoreCase = true) == true ->
            "Đã thanh toán (mô phỏng)"
        trip.paymentStatus?.equals("AUTHORIZED", ignoreCase = true) == true -> "Đã uỷ quyền"
        trip.paymentStatus?.equals("NOT_CHARGED", ignoreCase = true) == true -> "Chưa thu tiền"
        trip.paymentStatus?.equals("CAPTURE_PENDING", ignoreCase = true) == true ->
            "Đang xác nhận thu tiền"
        trip.paymentStatus?.equals("NOT_AUTHORIZED", ignoreCase = true) == true -> "Chưa uỷ quyền"
        // The capture outcome is unresolved; same copy as the trip detail screen.
        trip.paymentStatus?.equals("REQUIRES_REVIEW", ignoreCase = true) == true -> "Đang chờ duyệt"
        else -> "Không rõ trạng thái"
    }
}

/** Success only for money the server reports as settled. */
internal fun earningsTripMoneyStatusStyle(trip: dev.ridehailing.mobile.domain.driver.DriverEarningsTrip): StatusStyle =
    when {
        isEarningsTripOnlinePaid(trip) -> StatusStyle.SUCCESS
        trip.paymentMethod.equals("CASH", ignoreCase = true) ->
            if (trip.cashConfirmed == true) StatusStyle.SUCCESS else StatusStyle.NEUTRAL
        trip.paymentStatus.equals("CAPTURED", ignoreCase = true) -> StatusStyle.SUCCESS
        trip.paymentStatus.equals("REQUIRES_REVIEW", ignoreCase = true) -> StatusStyle.WARNING
        else -> StatusStyle.NEUTRAL
    }

/** Truthful tip caption; recorded is never rendered as earned. */
internal fun earningsTripTipLabel(trip: dev.ridehailing.mobile.domain.driver.DriverEarningsTrip): String =
    when (trip.tipStatus) {
        dev.ridehailing.mobile.domain.trip.TipStatus.RECORDED_NOT_COLLECTED -> "Tip (chưa thu)"
        dev.ridehailing.mobile.domain.trip.TipStatus.OUT_OF_BAND -> "Tip ghi nhận (ngoài ứng dụng)"
        else -> "Tip đã ghi nhận"
    }

/** p0-v1 rows carry no breakdown; flag them instead of showing fake zeros. */
internal fun earningsTripLegacyNote(trip: dev.ridehailing.mobile.domain.driver.DriverEarningsTrip): String? =
    if (isLegacyFareVersion(trip.priceVersion)) {
        "Bảng giá cũ (${trip.priceVersion}). Thu nhập cước ước tính bằng cước gộp. Hoa hồng và VAT chưa được tách riêng."
    } else {
        null
    }

internal fun earningsTripCompletedLabel(completedAt: String): String =
    runCatching {
        java.time.OffsetDateTime.parse(completedAt)
            .atZoneSameInstant(java.time.ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm · dd/MM/yyyy"))
    }.getOrElse { completedAt }

@Composable
private fun EarningsTripsSection(
    state: DriverEarningsTripsUiState,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onRetryLoadMore: () -> Unit,
    onOpenTrip: (String) -> Unit
) {
    Text(
        text = "LỊCH SỬ THU NHẬP THEO CHUYẾN",
        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.8.sp),
        color = ToiBrand.Teal,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(horizontal = Spacing.extraSmall)
    )
    when (state) {
        DriverEarningsTripsUiState.Loading -> {
            TripsLoadingCard()
        }
        DriverEarningsTripsUiState.Unavailable -> {
            TripsMessageCard(
                title = "Chưa có lịch sử theo chuyến",
                message = "Máy chủ chưa cung cấp lịch sử thu nhập theo từng chuyến " +
                    "cho tài khoản này. Không có chuyến nào được tạo thay thế.",
                actionText = "Thử tải lại",
                onActionClick = onRefresh
            )
        }
        is DriverEarningsTripsUiState.Error -> {
            TripsMessageCard(
                title = "Không thể tải lịch sử theo chuyến",
                message = state.message,
                actionText = "Thử lại",
                onActionClick = onRetry
            )
        }
        is DriverEarningsTripsUiState.Loaded -> {
            if (state.items.isEmpty()) {
                TripsEmptyCard(
                    title = "Chưa có chuyến trong lịch sử",
                    message = "Khi bạn hoàn thành chuyến, lịch sử thu nhập theo " +
                        "chuyến sẽ xuất hiện tại đây.",
                    actionText = "Làm mới",
                    onActionClick = onRefresh
                )
            } else {
                state.items.forEach { trip ->
                    EarningsTripCard(trip) { onOpenTrip(trip.tripId) }
                }
                when {
                    state.isLoadingMore -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = Spacing.small),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = ToiBrand.Teal,
                                trackColor = ToiBrand.Mint,
                                strokeWidth = 2.dp
                            )
                            Text(
                                text = "Đang tải thêm…",
                                style = MaterialTheme.typography.bodySmall,
                                color = ToiBrand.Muted,
                                modifier = Modifier.padding(start = Spacing.small)
                            )
                        }
                    }
                    state.loadMoreError != null -> {
                        Text(
                            text = state.loadMoreError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                        TextButton(
                            onClick = onRetryLoadMore,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("earnings_trips_retry_load_more"),
                            colors = ButtonDefaults.textButtonColors(contentColor = ToiBrand.Teal)
                        ) {
                            Text("Thử lại", fontWeight = FontWeight.Bold)
                        }
                    }
                    canLoadMoreEarningsTrips(state) -> {
                        TextButton(
                            onClick = onLoadMore,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("earnings_trips_load_more"),
                            colors = ButtonDefaults.textButtonColors(contentColor = ToiBrand.Teal)
                        ) {
                            Text("Tải thêm chuyến", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            if (hasLegacyEarningsTripRows(state)) {
                Text(
                    text = "Các chuyến dùng bảng giá cũ có cách hiển thị hoa hồng và VAT riêng.",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(horizontal = Spacing.extraSmall)
                )
            }
        }
    }
}

/**
 * One per-trip earnings row: gross → commission → tax → net visible per
 * row, with truthful cash/tip statuses. Missing breakdown fields render as
 * "—" — never as a fake zero (missing-vs-zero rule).
 */
@Composable
private fun EarningsTripCard(
    trip: dev.ridehailing.mobile.domain.driver.DriverEarningsTrip,
    onOpenTrip: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line),
        shadowElevation = 1.dp
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.small)
            ) {
                Text(
                    text = earningsTripCompletedLabel(trip.completedAt),
                    style = MaterialTheme.typography.titleSmall,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                StatusChip(
                    label = earningsTripMoneyStatusLabel(trip),
                    style = earningsTripMoneyStatusStyle(trip),
                    modifier = Modifier.testTag("earnings_trip_${trip.tripId}_status")
                )
            }
            Text(
                text = "${serviceTierLabelForEarnings(trip.serviceTier)} · Mã chuyến ${shortTripReference(trip.tripId)}",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(Spacing.small))
            InfoRow(
                label = "Cước gộp",
                value = formatGrossAmount(trip.fareMinor, trip.currency)
            )
            InfoRow(
                label = "Hoa hồng nền tảng",
                value = trip.commissionMinor?.let {
                    "-${formatGrossAmount(it, trip.currency)}"
                } ?: "—"
            )
            InfoRow(
                label = "VAT (đã bao gồm trong cước)",
                value = trip.taxMinor?.let {
                    formatGrossAmount(it, trip.currency)
                } ?: "—"
            )
            InfoRow(
                label = "Thu nhập cước (ước tính)",
                value = trip.driverNetMinor?.let {
                    formatGrossAmount(it, trip.currency)
                } ?: "—",
                valueColor = ToiBrand.Navy
            )
            if (trip.tipMinor > 0L) {
                InfoRow(
                    label = earningsTripTipLabel(trip),
                    value = formatGrossAmount(trip.tipMinor, trip.currency)
                )
            }
            if (trip.paymentMethod.equals("CASH", ignoreCase = true) && trip.cashConfirmed != null) {
                TextButton(
                    onClick = onOpenTrip,
                    modifier = Modifier.testTag("earnings_trip_${trip.tripId}_cash_details")
                ) {
                    Text("Xem thu tiền mặt")
                }
            }
            earningsTripLegacyNote(trip)?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(top = Spacing.extraSmall)
                )
            }
        }
    }
}

private fun serviceTierLabelForEarnings(serviceTier: String): String = when (serviceTier.uppercase()) {
    "MOTORBIKE", "BIKE" -> "Xe máy"
    "CAR" -> "Ô tô"
    "LARGE_CAR" -> "Ô tô lớn"
    else -> serviceTier
}
