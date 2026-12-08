package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.DailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverDailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverEarningsRepository
import dev.ridehailing.mobile.domain.driver.DriverEarningsSummary
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverEarningsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun summary(
        total: Long = 480000L,
        trips: Int = 3,
        gross: Long = 450000L,
        tips: Long = 30000L
    ) = DriverEarningsSummary(
        driverId = "driver-a",
        currency = "VND",
        from = "2026-10-29T00:00:00Z",
        to = "2026-11-28T00:00:00Z",
        completedTrips = trips,
        paymentAuthorizedTrips = 2,
        capturedTrips = 1,
        grossFareMinor = gross,
        tipsMinor = tips,
        totalMinor = total
    )

    private fun daily() = DriverDailyEarnings(
        driverId = "driver-a",
        currency = "VND",
        from = "2026-10-29T00:00:00Z",
        to = "2026-11-28T00:00:00Z",
        days = listOf(
            DailyEarnings("2026-11-27", 2, 1, 1, 300000L, 20000L, 320000L)
        )
    )

    private class EarningDriverRepository : DriverRepository, DriverEarningsRepository {
        var summaryResult: Result<DriverEarningsSummary> = Result.failure(IllegalStateException("unset"))
        var dailyResult: Result<DriverDailyEarnings> = Result.failure(IllegalStateException("unset"))
        var ratingResult: Result<dev.ridehailing.mobile.domain.driver.DriverRatingSummary> =
            Result.failure(UnsupportedOperationException("rating unavailable"))
        val requestedDays = mutableListOf<Int>()

        /**
         * When non-null, the next summary read suspends until this completes.
         * Models an in-flight projection request so coalescing is observable.
         */
        var summaryGate: CompletableDeferred<Unit>? = null
        var dailyGate: CompletableDeferred<Unit>? = null

        override suspend fun getDriverState(): Result<DriverState> =
            Result.success(DriverState("driver-a", DriverStatus.OFFLINE, 1, null, null))

        override suspend fun goOnline(): Result<DriverState> = getDriverState()
        override suspend fun goOffline(): Result<DriverState> = getDriverState()

        override suspend fun getEarningsSummary(days: Int): Result<DriverEarningsSummary> {
            requestedDays += days
            summaryGate?.await()
            return summaryResult
        }

        override suspend fun getDailyEarnings(days: Int): Result<DriverDailyEarnings> {
            dailyGate?.await()
            return dailyResult
        }

        override suspend fun getRatingSummary(): Result<dev.ridehailing.mobile.domain.driver.DriverRatingSummary> =
            ratingResult
    }

    private class Uploader : DriverLocationUploader {
        private val state = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
        override val uploadState: StateFlow<LocationUploadState> = state.asStateFlow()
        override fun enqueueSample(sample: LocationSample): Boolean = true
        override fun clearSamples() {}
    }

    private class Source : DriverLocationSource {
        override fun updates(config: LocationCaptureConfig): Flow<LocationSample> = emptyFlow()
    }

    private fun viewModel(repo: EarningDriverRepository): DriverHomeViewModel = DriverHomeViewModel(
        driverRepository = repo,
        driverLocationUploader = Uploader(),
        trackingCoordinator = DriverTrackingCoordinator(Source())
    )

    @Test
    fun `driver home exposes trip-owned gross earnings from the production repository`() = runTest {
        val repo = EarningDriverRepository()
        repo.summaryResult = Result.success(summary())
        repo.dailyResult = Result.success(daily())

        val vm = viewModel(repo)
        advanceUntilIdle()

        val state = vm.uiState.value as DriverHomeUiState.Content
        val earnings = state.earnings as DriverEarningsUiState.Loaded
        assertEquals(480000L, earnings.summary.totalMinor)
        assertEquals(450000L, earnings.summary.grossFareMinor)
        assertEquals(30000L, earnings.summary.tipsMinor)
        assertEquals("2026-11-27", earnings.daily.days.single().date)
        assertEquals(30, earnings.periodDays)
    }

    @Test
    fun `earnings refresh uses the selected period and surfaces server errors`() = runTest {
        val repo = EarningDriverRepository()
        repo.summaryResult = Result.success(summary())
        repo.dailyResult = Result.success(daily())
        val vm = viewModel(repo)
        advanceUntilIdle()

        repo.summaryResult = Result.failure(AppErrorException(AppError.Transient("Earnings unavailable.")))
        vm.onAction(DriverHomeUiAction.RefreshEarnings(days = 7))
        advanceUntilIdle()

        val state = vm.uiState.value as DriverHomeUiState.Content
        val earnings = state.earnings as DriverEarningsUiState.Error
        assertEquals("Earnings unavailable.", earnings.message)
        assertTrue(7 in repo.requestedDays)
    }

    @Test
    fun `legacy repository without earnings keeps income unavailable`() = runTest {
        val legacy = object : DriverRepository {
            override suspend fun getDriverState(): Result<DriverState> =
                Result.success(DriverState("driver-a", DriverStatus.OFFLINE, 1, null, null))
            override suspend fun goOnline(): Result<DriverState> = getDriverState()
            override suspend fun goOffline(): Result<DriverState> = getDriverState()
        }
        val vm = DriverHomeViewModel(
            driverRepository = legacy,
            driverLocationUploader = Uploader(),
            trackingCoordinator = DriverTrackingCoordinator(Source())
        )
        advanceUntilIdle()

        val state = vm.uiState.value as DriverHomeUiState.Content
        assertTrue(state.earnings is DriverEarningsUiState.Unavailable)
    }

    /*
     * Foreground earnings refresh (Driver Overview staleness repair, register #21).
     *
     * The Driver completes the ride — and, for cash, collects and confirms it — on the
     * trip destination, which owns a different ViewModel instance. Home's only automatic
     * re-read boundary is the foreground RESUME it already uses to reconcile Driver state;
     * these tests pin that boundary and its honesty rules.
     */

    private fun loadedEarnings(vm: DriverHomeViewModel): DriverEarningsUiState.Loaded =
        (vm.uiState.value as DriverHomeUiState.Content).earnings as DriverEarningsUiState.Loaded

    @Test
    fun `foreground resume re-reads the projection so a completed trip appears without a restart`() = runTest {
        val repo = EarningDriverRepository()
        repo.summaryResult = Result.success(summary(total = 40000L, trips = 2, gross = 38000L, tips = 2000L))
        repo.dailyResult = Result.success(daily())
        val vm = viewModel(repo)
        advanceUntilIdle()
        assertEquals(40000L, loadedEarnings(vm).summary.totalMinor)
        assertEquals(2, loadedEarnings(vm).summary.completedTrips)

        // Server projection moves after the ride is completed and cash is confirmed.
        repo.summaryResult = Result.success(summary(total = 60000L, trips = 3, gross = 58000L, tips = 2000L))
        vm.onForegroundResumed()
        advanceUntilIdle()

        val earnings = loadedEarnings(vm)
        assertEquals(60000L, earnings.summary.totalMinor)
        assertEquals(3, earnings.summary.completedTrips)
        assertEquals(listOf(30, 30), repo.requestedDays)
    }

    @Test
    fun `foreground resume re-reads the period the Driver selected`() = runTest {
        val repo = EarningDriverRepository()
        repo.summaryResult = Result.success(summary())
        repo.dailyResult = Result.success(daily())
        val vm = viewModel(repo)
        advanceUntilIdle()

        vm.onAction(DriverHomeUiAction.RefreshEarnings(days = 7))
        advanceUntilIdle()
        assertEquals(7, loadedEarnings(vm).periodDays)

        vm.onForegroundResumed()
        advanceUntilIdle()

        assertEquals(7, loadedEarnings(vm).periodDays)
        assertEquals(7, repo.requestedDays.last())
    }

    @Test
    fun `foreground resume coalesces an in-flight projection read instead of stacking another`() = runTest {
        val repo = EarningDriverRepository()
        repo.summaryResult = Result.success(summary())
        repo.dailyResult = Result.success(daily())
        val gate = CompletableDeferred<Unit>()
        repo.summaryGate = gate
        val vm = viewModel(repo)
        advanceUntilIdle()
        assertEquals(listOf(30), repo.requestedDays)

        vm.onForegroundResumed()
        vm.onForegroundResumed()
        advanceUntilIdle()
        assertEquals(
            "a resume during the in-flight read adds no second read",
            listOf(30),
            repo.requestedDays
        )

        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue((vm.uiState.value as DriverHomeUiState.Content).earnings is DriverEarningsUiState.Loaded)

        assertEquals(
            "each settled foreground entry reads exactly once",
            listOf(30, 30),
            repo.requestedDays
        )
    }

    @Test
    fun `resume after an old summary was read refreshes again when the daily read finishes`() = runTest {
        val repo = EarningDriverRepository()
        repo.summaryResult = Result.success(summary())
        repo.dailyResult = Result.success(daily())
        val dailyGate = CompletableDeferred<Unit>()
        repo.dailyGate = dailyGate
        val vm = viewModel(repo)
        advanceUntilIdle()

        repo.summaryResult = Result.success(summary(total = 510000L, gross = 480000L))
        vm.onForegroundResumed()
        advanceUntilIdle()
        assertEquals(listOf(30), repo.requestedDays)

        dailyGate.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(30, 30), repo.requestedDays)
        assertEquals(510000L, loadedEarnings(vm).summary.totalMinor)
    }

    @Test
    fun `foreground refresh keeps the served amount on screen while it is in flight`() = runTest {
        val repo = EarningDriverRepository()
        repo.summaryResult = Result.success(summary())
        repo.dailyResult = Result.success(daily())
        val vm = viewModel(repo)
        advanceUntilIdle()

        val gate = CompletableDeferred<Unit>()
        repo.summaryGate = gate
        repo.summaryResult = Result.success(summary(total = 60000L, trips = 3, gross = 58000L, tips = 2000L))
        vm.onForegroundResumed()
        advanceUntilIdle()

        val during = (vm.uiState.value as DriverHomeUiState.Content).earnings
        assertTrue(
            "a served amount is kept, not replaced by a spinner",
            during is DriverEarningsUiState.Loaded
        )
        assertEquals(480000L, (during as DriverEarningsUiState.Loaded).summary.totalMinor)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(60000L, loadedEarnings(vm).summary.totalMinor)
    }

    @Test
    fun `a failed foreground refresh reports the failure instead of keeping a stale amount`() = runTest {
        val repo = EarningDriverRepository()
        repo.summaryResult = Result.success(summary())
        repo.dailyResult = Result.success(daily())
        val vm = viewModel(repo)
        advanceUntilIdle()

        repo.summaryResult =
            Result.failure(AppErrorException(AppError.Transient("Earnings unavailable.")))
        repo.dailyResult =
            Result.failure(AppErrorException(AppError.Transient("Earnings unavailable.")))
        vm.onForegroundResumed()
        advanceUntilIdle()

        val earnings = (vm.uiState.value as DriverHomeUiState.Content).earnings
        assertTrue(earnings is DriverEarningsUiState.Error)
        assertEquals("Earnings unavailable.", (earnings as DriverEarningsUiState.Error).message)
    }

    @Test
    fun `foreground refresh does not retry a projection the backend does not expose`() = runTest {
        val repo = EarningDriverRepository()
        repo.summaryResult = Result.failure(UnsupportedOperationException("no earnings"))
        repo.dailyResult = Result.failure(UnsupportedOperationException("no earnings"))
        val vm = viewModel(repo)
        advanceUntilIdle()
        assertTrue((vm.uiState.value as DriverHomeUiState.Content).earnings is DriverEarningsUiState.Unavailable)

        vm.onForegroundResumed()
        advanceUntilIdle()

        assertTrue((vm.uiState.value as DriverHomeUiState.Content).earnings is DriverEarningsUiState.Unavailable)
        assertEquals(listOf(30), repo.requestedDays)
    }

    @Test
    fun `a failed foreground refresh releases the read guard for the next one`() = runTest {
        val repo = EarningDriverRepository()
        repo.summaryResult = Result.success(summary())
        repo.dailyResult = Result.success(daily())
        val vm = viewModel(repo)
        advanceUntilIdle()

        repo.summaryResult =
            Result.failure(AppErrorException(AppError.Transient("Earnings unavailable.")))
        repo.dailyResult =
            Result.failure(AppErrorException(AppError.Transient("Earnings unavailable.")))
        vm.onForegroundResumed()
        advanceUntilIdle()
        assertTrue((vm.uiState.value as DriverHomeUiState.Content).earnings is DriverEarningsUiState.Error)

        // If the failed read had wedged the single-flight guard, this resume would be
        // dropped and the card would stay on the Error forever.
        repo.summaryResult = Result.success(summary(total = 60000L, trips = 3, gross = 58000L, tips = 2000L))
        repo.dailyResult = Result.success(daily())
        vm.onForegroundResumed()
        advanceUntilIdle()
        assertEquals(60000L, loadedEarnings(vm).summary.totalMinor)
    }

    @Test
    fun `a foreground refresh replaces the daily series, not just the summary`() = runTest {
        val repo = EarningDriverRepository()
        repo.summaryResult = Result.success(summary())
        repo.dailyResult = Result.success(daily())
        val vm = viewModel(repo)
        advanceUntilIdle()
        assertEquals("2026-11-27", loadedEarnings(vm).daily.days.single().date)

        val nextDay = daily().copy(
            days = listOf(DailyEarnings("2026-11-28", 3, 2, 2, 50000L, 0L, 50000L))
        )
        repo.dailyResult = Result.success(nextDay)
        vm.onForegroundResumed()
        advanceUntilIdle()

        assertEquals("2026-11-28", loadedEarnings(vm).daily.days.single().date)
        assertEquals(3, loadedEarnings(vm).daily.days.single().trips)
    }

    @Test
    fun `status-only resume does not read the projection`() = runTest {
        val repo = EarningDriverRepository()
        repo.summaryResult = Result.success(summary())
        repo.dailyResult = Result.success(daily())
        val vm = viewModel(repo)
        advanceUntilIdle()
        val reads = repo.requestedDays.size

        // The Account tab polls this entry for status only; it renders no earnings.
        repeat(3) { vm.onForegroundResumed(refreshEarnings = false) }
        advanceUntilIdle()

        assertEquals(reads, repo.requestedDays.size)
    }

    @Test
    fun `driver rating chip loads the real Trip-owned aggregate`() = runTest {
        val repo = EarningDriverRepository()
        repo.summaryResult = Result.success(summary())
        repo.dailyResult = Result.success(daily())
        repo.ratingResult = Result.success(
            dev.ridehailing.mobile.domain.driver.DriverRatingSummary(average = 4.5, count = 2)
        )
        val vm = viewModel(repo)
        advanceUntilIdle()

        val rating = (vm.uiState.value as DriverHomeUiState.Content).rating
        assertTrue(rating is DriverRatingUiState.Loaded)
        assertEquals(4.5, (rating as DriverRatingUiState.Loaded).summary.average!!, 0.0)
        assertEquals(2, rating.summary.count)
    }

    @Test
    fun `zero-count rating stays a loaded no-rating fact`() = runTest {
        val repo = EarningDriverRepository()
        repo.summaryResult = Result.success(summary())
        repo.dailyResult = Result.success(daily())
        repo.ratingResult = Result.success(
            dev.ridehailing.mobile.domain.driver.DriverRatingSummary(average = null, count = 0)
        )
        val vm = viewModel(repo)
        advanceUntilIdle()

        val rating = (vm.uiState.value as DriverHomeUiState.Content).rating
        assertTrue(rating is DriverRatingUiState.Loaded)
        assertEquals(0, (rating as DriverRatingUiState.Loaded).summary.count)
    }

    @Test
    fun `unsupported rating read stays unavailable instead of fabricating stars`() = runTest {
        val vm = viewModel(EarningDriverRepository())
        advanceUntilIdle()

        val rating = (vm.uiState.value as DriverHomeUiState.Content).rating
        assertTrue(rating is DriverRatingUiState.Unavailable)
    }
}
