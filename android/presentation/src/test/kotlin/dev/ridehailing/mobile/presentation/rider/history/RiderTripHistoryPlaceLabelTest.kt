package dev.ridehailing.mobile.presentation.rider.history

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.RideHistoryItem
import dev.ridehailing.mobile.domain.trip.RideHistoryPage
import dev.ridehailing.mobile.domain.trip.RideProductRepository
import dev.ridehailing.mobile.domain.trip.RideRating
import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.geocode.PlaceLabel
import dev.ridehailing.mobile.presentation.geocode.PlaceLabelUiState
import dev.ridehailing.mobile.presentation.geocode.ReverseGeocoder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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

/**
 * History address-label proofs: the server list renders first, labels stream in
 * sequentially with coordinate de-duplication, and failures fall back instead
 * of exposing raw coordinates. Every reverse call uses a fake; no socket opens.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderTripHistoryPlaceLabelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun item(
        tripId: String,
        pickup: GeoPoint,
        dropoff: GeoPoint
    ) = RideHistoryItem(
        tripId = tripId,
        state = "COMPLETED",
        statusVersion = 3L,
        serviceTier = "CAR",
        paymentMethod = "CASH",
        pickup = pickup,
        dropoff = dropoff,
        fareAmountMinor = 150_000L,
        fareCurrency = "VND",
        createdAt = "2026-11-27T08:00:00Z",
        lastUpdatedAt = "2026-11-27T08:10:00Z",
        completedAt = "2026-11-27T08:10:00Z"
    )

    private class FakeHistoryRepository(
        private val items: List<RideHistoryItem>
    ) : TripRepository, RideProductRepository {
        override suspend fun getRideHistory(
            limit: Int,
            cursor: String?
        ): Result<RideHistoryPage> = Result.success(RideHistoryPage(items))

        override suspend fun getRideReceipt(tripId: String): Result<RideReceipt> =
            Result.failure(UnsupportedOperationException())

        override suspend fun rateRide(
            tripId: String,
            stars: Int,
            tipMinor: Long
        ): Result<RideRating> = Result.failure(UnsupportedOperationException())

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(null)

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException())
    }

    private class FakeReverseGeocoder(
        private val gated: Boolean = false,
        private val result: (GeoPoint) -> Result<PlaceLabel> = { point ->
            Result.success(PlaceLabel("Địa chỉ ${point.latitude}"))
        }
    ) : ReverseGeocoder {
        val calls = mutableListOf<GeoPoint>()
        val gates = mutableListOf<CompletableDeferred<Result<PlaceLabel>>>()

        override suspend fun reverse(point: GeoPoint): Result<PlaceLabel> {
            calls += point
            if (!gated) return result(point)
            val gate = CompletableDeferred<Result<PlaceLabel>>()
            gates += gate
            return gate.await()
        }
    }

    private class NoopRecovery : RecoveryPreferencesRepository {
        override val activeTripId: Flow<String?> = MutableStateFlow(null)
        override val lastRole: Flow<String?> = MutableStateFlow(null)
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)
        override suspend fun setActiveTripId(tripId: String?) = Unit
        override suspend fun setLastRole(role: String?) = Unit
        override suspend fun setSafeUiPreference(preference: String?) = Unit
        override suspend fun clearActiveTripId() = Unit
        override suspend fun clearAll() = Unit
    }

    @Test
    fun `list renders before labels and each side resolves independently`() = runTest(dispatcher) {
        val geocoder = FakeReverseGeocoder(gated = true)
        val viewModel = RiderTripHistoryViewModel(
            FakeHistoryRepository(
                listOf(
                    item("trip-1", GeoPoint(10.772, 106.698), GeoPoint(10.818, 106.652))
                )
            ),
            NoopRecovery()
        )
        viewModel.attachReverseGeocoder(geocoder)

        dispatcher.scheduler.runCurrent()

        val loading = viewModel.uiState.value as RiderTripHistoryUiState.Content
        assertEquals("The server list is never blocked by geocoding", 1, loading.trips.size)
        assertEquals(PlaceLabelUiState.Loading, loading.placeLabels["trip-1"]?.pickup)
        assertEquals(PlaceLabelUiState.Loading, loading.placeLabels["trip-1"]?.dropoff)
        assertEquals("Reads are sequential and bounded", 1, geocoder.gates.size)

        geocoder.gates[0].complete(Result.success(PlaceLabel("12 Nguyễn Huệ")))
        dispatcher.scheduler.runCurrent()
        assertEquals(2, geocoder.gates.size)
        geocoder.gates[1].complete(Result.success(PlaceLabel("Chợ Bến Thành")))
        advanceUntilIdle()

        val resolved = viewModel.uiState.value as RiderTripHistoryUiState.Content
        val labels = resolved.placeLabels.getValue("trip-1")
        assertEquals(
            "12 Nguyễn Huệ",
            (labels.pickup as PlaceLabelUiState.Resolved).place.text
        )
        assertEquals(
            "Chợ Bến Thành",
            (labels.dropoff as PlaceLabelUiState.Resolved).place.text
        )
    }

    @Test
    fun `duplicate coordinates across trips are requested once`() = runTest(dispatcher) {
        val pickup = GeoPoint(10.772, 106.698)
        val firstDropoff = GeoPoint(10.818, 106.652)
        val secondDropoff = GeoPoint(10.790, 106.700)
        val geocoder = FakeReverseGeocoder()
        val viewModel = RiderTripHistoryViewModel(
            FakeHistoryRepository(
                listOf(
                    item("trip-1", pickup, firstDropoff),
                    item("trip-2", pickup, secondDropoff)
                )
            ),
            NoopRecovery()
        )
        viewModel.attachReverseGeocoder(geocoder)

        advanceUntilIdle()

        assertEquals(
            "Shared pickup is fetched once; each distinct dropoff once",
            3,
            geocoder.calls.size
        )
        val content = viewModel.uiState.value as RiderTripHistoryUiState.Content
        assertTrue(content.placeLabels.getValue("trip-1").pickup is PlaceLabelUiState.Resolved)
        assertTrue(content.placeLabels.getValue("trip-2").pickup is PlaceLabelUiState.Resolved)
    }

    @Test
    fun `failure and numeric-only labels become the neutral fallback state`() =
        runTest(dispatcher) {
            val geocoder = FakeReverseGeocoder { point ->
                if (point.latitude == 10.772) {
                    Result.failure(IllegalStateException("offline"))
                } else {
                    Result.success(PlaceLabel("12123"))
                }
            }
            val viewModel = RiderTripHistoryViewModel(
                FakeHistoryRepository(
                    listOf(
                        item("trip-1", GeoPoint(10.772, 106.698), GeoPoint(10.818, 106.652))
                    )
                ),
                NoopRecovery()
            )
            viewModel.attachReverseGeocoder(geocoder)

            advanceUntilIdle()

            val labels = (viewModel.uiState.value as RiderTripHistoryUiState.Content)
                .placeLabels
                .getValue("trip-1")
            assertEquals(PlaceLabelUiState.Unavailable, labels.pickup)
            assertEquals(PlaceLabelUiState.Unavailable, labels.dropoff)
            assertEquals(
                "Điểm đón",
                historyRouteValue(GeoPoint(10.772, 106.698), labels.pickup, "Điểm đón")
            )
        }

    @Test
    fun `no geocoder attached leaves an explicit fallback not raw coordinates`() =
        runTest(dispatcher) {
            val viewModel = RiderTripHistoryViewModel(
                FakeHistoryRepository(
                    listOf(
                        item("trip-1", GeoPoint(10.772, 106.698), GeoPoint(10.818, 106.652))
                    )
                ),
                NoopRecovery()
            )

            advanceUntilIdle()

            val content = viewModel.uiState.value as RiderTripHistoryUiState.Content
            val labels = content.placeLabels.getValue("trip-1")
            assertEquals(PlaceLabelUiState.Loading, labels.pickup)
            assertEquals(
                "Đang xác định địa chỉ",
                historyRouteValue(GeoPoint(10.772, 106.698), labels.pickup, "Điểm đón")
            )
        }
}
