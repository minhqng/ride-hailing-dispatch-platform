package dev.ridehailing.mobile.presentation.rider.booking

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationException
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationFailure
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationFix
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationProvider
import dev.ridehailing.mobile.presentation.rider.booking.search.RiderPlaceSearch
import dev.ridehailing.mobile.presentation.rider.booking.search.RiderPlaceSuggestion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Production rider flow proofs with fake location and geocoder seams:
 * real GPS coordinates reach CreateRide, permission/provider failures are
 * explicit, and destination search renders results/empty/error/retry without
 * any curated fallback.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderBookingRealLocationTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeLocationProvider(
        var result: Result<RiderDeviceLocationFix>
    ) : RiderDeviceLocationProvider {
        var calls = 0

        override suspend fun currentLocation(timeoutMillis: Long): Result<RiderDeviceLocationFix> {
            calls++
            return result
        }
    }

    private class FakePlaceSearch(
        var searchResults: ArrayDeque<Result<List<RiderPlaceSuggestion>>> = ArrayDeque(),
        var reverseResult: Result<String> = Result.success("Vị trí hiện tại")
    ) : RiderPlaceSearch {
        val queries = mutableListOf<String>()

        override suspend fun search(
            query: String,
            limit: Int,
        ): Result<List<RiderPlaceSuggestion>> {
            queries.add(query)
            return searchResults.removeFirstOrNull() ?: Result.success(emptyList())
        }

        override suspend fun reverse(latitude: Double, longitude: Double): Result<String> =
            reverseResult
    }

    private class RecordingTripRepository : TripRepository {
        var pickup: GeoPoint? = null
        var dropoff: GeoPoint? = null

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(null)

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = createRide(pickup, dropoff, idempotencyKey, null, null)

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String,
            serviceTier: String?,
            paymentMethod: String?,
            quoteId: String?,
            promoCode: String?
        ): Result<TripSnapshot> {
            this.pickup = pickup
            this.dropoff = dropoff
            return Result.success(
                TripSnapshot(
                    tripId = "trip-real-1",
                    state = "MATCHING",
                    statusVersion = 1L,
                    pickup = pickup,
                    dropoff = dropoff,
                    fareAmountMinor = 50000L,
                    fareCurrency = "VND",
                    matchingRound = 0,
                    createdAt = "2026-11-27T00:00:00Z",
                    lastUpdatedAt = "2026-11-27T00:00:00Z"
                )
            )
        }
    }

    private val fix = RiderDeviceLocationFix(
        latitude = 10.776889,
        longitude = 106.700806,
        accuracyMeters = 8.0
    )

    private val benThanh = RiderPlaceSuggestion(
        displayName = "Chợ Bến Thành, Lê Lợi, Phường Bến Thành, Quận 1, Thành phố Hồ Chí Minh, Việt Nam",
        latitude = 10.7725,
        longitude = 106.6980
    )

    private fun viewModel(
        repository: TripRepository? = RecordingTripRepository(),
        location: RiderDeviceLocationProvider? = null,
        search: RiderPlaceSearch? = null,
    ): RiderBookingViewModel = RiderBookingViewModel(repository).also { vm ->
        location?.let(vm::attachDeviceLocationProvider)
        search?.let(vm::attachPlaceSearch)
    }

    private fun RiderBookingViewModel.editing(): RiderBookingUiState.Editing =
        uiState.value as RiderBookingUiState.Editing

    @Test
    fun `GPS success fills pickup with real coordinates and reverse label`() = runTest {
        val search = FakePlaceSearch(reverseResult = Result.success("Chợ Bến Thành, Quận 1"))
        val vm = viewModel(location = FakeLocationProvider(Result.success(fix)), search = search)

        vm.onAction(RiderBookingUiAction.StartPickupLocation)
        testDispatcher.scheduler.advanceUntilIdle()

        val editing = vm.editing()
        assertEquals("10.776889", editing.input.pickupLatitude)
        assertEquals("106.700806", editing.input.pickupLongitude)
        assertEquals("Chợ Bến Thành, Quận 1", editing.input.pickupLabel)
        assertEquals(RiderPickupLocationStatus.READY, editing.pickupLocation.status)
        assertFalse(editing.canSubmit) // destination is still empty
    }

    @Test
    fun `permission denied shows explicit GPS state and keeps submit disabled`() = runTest {
        val vm = viewModel(
            location = FakeLocationProvider(
                Result.failure(
                    RiderDeviceLocationException(
                        RiderDeviceLocationFailure.PermissionDenied,
                        "denied"
                    )
                )
            )
        )

        vm.onAction(RiderBookingUiAction.StartPickupLocation)
        testDispatcher.scheduler.advanceUntilIdle()

        val editing = vm.editing()
        assertEquals(RiderPickupLocationStatus.PERMISSION_REQUIRED, editing.pickupLocation.status)
        assertEquals("", editing.input.pickupLatitude)
        assertFalse(editing.canSubmit)
    }

    @Test
    fun `GPS timeout shows unavailable and never invents a point`() = runTest {
        val vm = viewModel(
            location = FakeLocationProvider(
                Result.failure(
                    RiderDeviceLocationException(
                        RiderDeviceLocationFailure.Timeout,
                        "timeout"
                    )
                )
            )
        )

        vm.onAction(RiderBookingUiAction.RefreshPickupLocation)
        testDispatcher.scheduler.advanceUntilIdle()

        val editing = vm.editing()
        assertEquals(RiderPickupLocationStatus.UNAVAILABLE, editing.pickupLocation.status)
        assertEquals("", editing.input.pickupLatitude)
        assertFalse(editing.canSubmit)
    }

    @Test
    fun `OSM search is debounced and selection sets the canonical dropoff`() = runTest {
        val search = FakePlaceSearch(
            searchResults = ArrayDeque(listOf(Result.success(listOf(benThanh))))
        )
        val vm = viewModel(location = FakeLocationProvider(Result.success(fix)), search = search)
        vm.onAction(RiderBookingUiAction.StartPickupLocation)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.onAction(RiderBookingUiAction.DestinationQueryChanged("Ben"))
        vm.onAction(RiderBookingUiAction.DestinationQueryChanged("Ben Thanh"))
        testDispatcher.scheduler.advanceTimeBy(200)
        testDispatcher.scheduler.runCurrent()
        assertTrue(search.queries.isEmpty())

        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf("Ben Thanh"), search.queries)
        val results = vm.editing().destinationSearch as RiderDestinationSearchUiState.Results
        assertEquals(1, results.places.size)

        vm.onAction(RiderBookingUiAction.DestinationSelected(benThanh))
        val editing = vm.editing()
        assertEquals("10.772500", editing.input.dropoffLatitude)
        assertEquals("106.698000", editing.input.dropoffLongitude)
        assertEquals(benThanh.label, editing.input.dropoffLabel)
        assertTrue(editing.canSubmit)
        assertEquals(RiderDestinationSearchUiState.Idle, editing.destinationSearch)
    }

    @Test
    fun `empty OSM result is explicit and retry re-runs the query`() = runTest {
        val search = FakePlaceSearch(
            searchResults = ArrayDeque(
                listOf(
                    Result.success(emptyList()),
                    Result.success(listOf(benThanh))
                )
            )
        )
        val vm = viewModel(search = search)

        vm.onAction(RiderBookingUiAction.DestinationQueryChanged("Nowhere"))
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(RiderDestinationSearchUiState.Empty, vm.editing().destinationSearch)

        vm.onAction(RiderBookingUiAction.RetryDestinationSearch)
        testDispatcher.scheduler.advanceUntilIdle()
        val results = vm.editing().destinationSearch as RiderDestinationSearchUiState.Results
        assertEquals(listOf("Nowhere", "Nowhere"), search.queries)
        assertEquals(benThanh, results.places.single())
    }

    @Test
    fun `OSM error is retryable and never falls back to curated places`() = runTest {
        val search = FakePlaceSearch(
            searchResults = ArrayDeque(
                listOf(
                    Result.failure(IllegalStateException("offline")),
                    Result.success(listOf(benThanh))
                )
            )
        )
        val vm = viewModel(search = search)

        vm.onAction(RiderBookingUiAction.DestinationQueryChanged("Cho Lon"))
        testDispatcher.scheduler.advanceUntilIdle()
        val failed = vm.editing().destinationSearch as RiderDestinationSearchUiState.Failed
        assertTrue(failed.message.contains("thử lại", ignoreCase = true))
        assertNull(vm.editing().input.dropoffLatitude.takeIf { it.isNotBlank() })

        vm.onAction(RiderBookingUiAction.RetryDestinationSearch)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.editing().destinationSearch is RiderDestinationSearchUiState.Results)
    }

    @Test
    fun `CreateRide receives the real GPS pickup and OSM dropoff points`() = runTest {
        val repository = RecordingTripRepository()
        val search = FakePlaceSearch(
            searchResults = ArrayDeque(listOf(Result.success(listOf(benThanh))))
        )
        val vm = viewModel(
            repository = repository,
            location = FakeLocationProvider(Result.success(fix)),
            search = search
        )

        vm.onAction(RiderBookingUiAction.StartPickupLocation)
        testDispatcher.scheduler.advanceUntilIdle()
        vm.onAction(RiderBookingUiAction.DestinationQueryChanged("Ben Thanh"))
        testDispatcher.scheduler.advanceUntilIdle()
        vm.onAction(RiderBookingUiAction.DestinationSelected(benThanh))
        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value is RiderBookingUiState.Created)
        assertEquals(GeoPoint(fix.latitude, fix.longitude), repository.pickup)
        assertEquals(GeoPoint(benThanh.latitude, benThanh.longitude), repository.dropoff)
    }
}
