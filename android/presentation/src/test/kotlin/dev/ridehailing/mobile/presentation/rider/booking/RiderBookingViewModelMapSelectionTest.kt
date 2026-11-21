package dev.ridehailing.mobile.presentation.rider.booking

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.map.MapPointTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Map-selection integration proofs for the Rider booking state machine
 * (W14 map slice). The map is an input device only: these tests pin that a
 * map selection lands in the SAME canonical string input the manual path
 * uses, that either endpoint can be re-selected, and that the map can never
 * add a second CreateRide submit path.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderBookingViewModelMapSelectionTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** Records every CreateRide attempt behind a controllable gate. */
    private class GatedTripRepository : TripRepository {
        val gate = CompletableDeferred<Unit>()
        var createCalls = 0
        val receivedPickups = mutableListOf<GeoPoint>()
        val receivedDropoffs = mutableListOf<GeoPoint>()

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(null)

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> {
            createCalls++
            receivedPickups.add(pickup)
            receivedDropoffs.add(dropoff)
            gate.await()
            return Result.failure(AppErrorException(AppError.Validation("gated")))
        }
    }

    private fun viewModel(): RiderBookingViewModel =
        RiderBookingViewModel(
            tripRepository = GatedTripRepository(),
            recoveryPreferencesRepository = null
        )

    @Test
    fun `map selection fills the canonical pickup field pair`() = runTest {
        val vm = viewModel()
        vm.onAction(
            RiderBookingUiAction.MapPointSelected(
                MapPointTarget.PICKUP,
                GeoPoint(10.772, 106.698)
            )
        )

        val state = vm.uiState.value as RiderBookingUiState.Editing
        assertEquals("10.772000", state.input.pickupLatitude)
        assertEquals("106.698000", state.input.pickupLongitude)
        assertEquals("", state.input.dropoffLatitude)
        assertEquals("", state.input.dropoffLongitude)
        assertFalse(state.input.isComplete)
    }

    @Test
    fun `selecting both endpoints enables submit through the canonical input`() = runTest {
        val vm = viewModel()
        vm.onAction(
            RiderBookingUiAction.MapPointSelected(MapPointTarget.PICKUP, GeoPoint(10.772, 106.698))
        )
        vm.onAction(
            RiderBookingUiAction.MapPointSelected(MapPointTarget.DROPOFF, GeoPoint(10.818, 106.652))
        )

        val state = vm.uiState.value as RiderBookingUiState.Editing
        assertTrue(state.canSubmit)
        assertTrue(state.input.isComplete)
        assertEquals("10.772000", state.input.pickupLatitude)
        assertEquals("10.818000", state.input.dropoffLatitude)
    }

    @Test
    fun `dropoff selection keeps latitude and longitude in canonical order`() = runTest {
        val vm = viewModel()
        vm.onAction(
            RiderBookingUiAction.MapPointSelected(
                MapPointTarget.DROPOFF,
                GeoPoint(-23.550520, -46.633308)
            )
        )

        val state = vm.uiState.value as RiderBookingUiState.Editing
        assertEquals("-23.550520", state.input.dropoffLatitude)
        assertEquals("-46.633308", state.input.dropoffLongitude)
    }

    @Test
    fun `reselecting pickup replaces it and keeps the dropoff`() = runTest {
        val vm = viewModel()
        vm.onAction(RiderBookingUiAction.MapPointSelected(MapPointTarget.PICKUP, GeoPoint(10.772, 106.698)))
        vm.onAction(RiderBookingUiAction.MapPointSelected(MapPointTarget.DROPOFF, GeoPoint(10.818, 106.652)))

        vm.onAction(RiderBookingUiAction.MapPointSelected(MapPointTarget.PICKUP, GeoPoint(21.027764, 105.834160)))

        val state = vm.uiState.value as RiderBookingUiState.Editing
        assertEquals("21.027764", state.input.pickupLatitude)
        assertEquals("105.834160", state.input.pickupLongitude)
        assertEquals("10.818000", state.input.dropoffLatitude)
        assertEquals("106.652000", state.input.dropoffLongitude)
    }

    @Test
    fun `manual edits and map selection share one input path`() = runTest {
        val vm = viewModel()
        vm.onAction(RiderBookingUiAction.MapPointSelected(MapPointTarget.PICKUP, GeoPoint(10.772, 106.698)))
        vm.onAction(RiderBookingUiAction.MapPointSelected(MapPointTarget.DROPOFF, GeoPoint(10.818, 106.652)))

        // A manual correction of the pickup latitude must land in the same
        // input the map wrote; the map-set longitude survives untouched.
        vm.onAction(RiderBookingUiAction.PickupLatitudeChanged("10.6000"))

        val state = vm.uiState.value as RiderBookingUiState.Editing
        assertEquals("10.6000", state.input.pickupLatitude)
        assertEquals("106.698000", state.input.pickupLongitude)
        assertEquals("10.818000", state.input.dropoffLatitude)
        assertTrue(state.canSubmit)
    }

    @Test
    fun `map-driven submit goes through the unchanged single-flight CreateRide gate`() = runTest {
        val repo = GatedTripRepository()
        var generatedKeys = 0
        val vm = RiderBookingViewModel(tripRepository = repo) { "key-${++generatedKeys}" }

        vm.onAction(RiderBookingUiAction.MapPointSelected(MapPointTarget.PICKUP, GeoPoint(10.772, 106.698)))
        vm.onAction(RiderBookingUiAction.MapPointSelected(MapPointTarget.DROPOFF, GeoPoint(10.818, 106.652)))

        // First submit enters flight (repository blocked on the gate); the
        // second is dropped by the synchronous gate: exactly one CreateRide.
        vm.onAction(RiderBookingUiAction.SubmitRide)
        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, repo.createCalls)
        assertEquals(1, generatedKeys)

        repo.gate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, repo.createCalls)

        // The scripted validation failure must surface through the unchanged
        // canonical decision mapping (Rejected -> ValidationError), then rest
        // back in Editing with the map selections retained for editing.
        val submitted = vm.uiState.value
        assertTrue(submitted is RiderBookingUiState.ValidationError)
        assertEquals(GeoPoint(10.772, 106.698), repo.receivedPickups.single())
        assertEquals(GeoPoint(10.818, 106.652), repo.receivedDropoffs.single())
    }
}
