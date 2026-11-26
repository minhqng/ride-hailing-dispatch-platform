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

    private fun summary(total: Long = 480000L) = DriverEarningsSummary(
        driverId = "driver-a",
        currency = "VND",
        from = "2026-10-29T00:00:00Z",
        to = "2026-11-28T00:00:00Z",
        completedTrips = 3,
        paymentAuthorizedTrips = 2,
        capturedTrips = 1,
        grossFareMinor = 450000L,
        tipsMinor = 30000L,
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
        val requestedDays = mutableListOf<Int>()

        override suspend fun getDriverState(): Result<DriverState> =
            Result.success(DriverState("driver-a", DriverStatus.OFFLINE, 1, null, null))

        override suspend fun goOnline(): Result<DriverState> = getDriverState()
        override suspend fun goOffline(): Result<DriverState> = getDriverState()

        override suspend fun getEarningsSummary(days: Int): Result<DriverEarningsSummary> {
            requestedDays += days
            return summaryResult
        }

        override suspend fun getDailyEarnings(days: Int): Result<DriverDailyEarnings> = dailyResult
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
}
