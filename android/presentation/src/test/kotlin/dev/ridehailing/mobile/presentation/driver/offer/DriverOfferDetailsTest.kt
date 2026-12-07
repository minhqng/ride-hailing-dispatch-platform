package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.CurrentDriverOffer
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContext
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptSession
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferActionResult
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferAuthority
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferQuery
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Failing-first coverage for the offer card's commercial values.
 *
 * On device the sheet rendered `Giá cước —` and `Máy chủ chưa gửi giá cước`
 * while the server had already published the fare on the Driver-authorized
 * `GET /driver/rides/{tripId}` snapshot. The presentation slots
 * ([DriverOfferTripDetails]) and the formatters
 * ([formatOfferFare], [formatOfferDistance], [formatOfferEta]) already existed;
 * the ViewModel simply never filled them. These tests pin that published values
 * reach the card and that everything the contract does NOT publish stays absent
 * rather than being invented.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverOfferDetailsTest {

    private val dispatcher = StandardTestDispatcher()
    private val session = DriverAcceptSession("driver-details", UUID.randomUUID().toString(), 1, 0)
    private val tripId = UUID.randomUUID().toString()
    private val context = DriverAcceptContext(
        tripId = tripId,
        reservationId = UUID.randomUUID().toString(),
        matchingRound = 0,
        driverVersion = 2,
        correlationId = "offer-correlation",
        session = session
    )

    private fun snapshot(
        id: String = tripId,
        fareMinor: Long = 85_000L,
        currency: String = "VND"
    ) = TripSnapshot(
        tripId = id,
        state = "DRIVER_RESERVED",
        statusVersion = 3,
        pickup = GeoPoint(10.7769, 106.7009),
        dropoff = GeoPoint(10.8023, 106.7141),
        fareAmountMinor = fareMinor,
        fareCurrency = currency,
        matchingRound = 0,
        assignedDriverId = session.driverId,
        reservationId = context.reservationId,
        createdAt = "2026-11-26T10:00:00Z",
        lastUpdatedAt = "2026-11-26T10:00:05Z"
    )

    private class FakeTripRepository : TripRepository {
        var result: Result<TripSnapshot?> = Result.success(null)
        var driverReads = 0
        override suspend fun getActiveTrip(): Result<TripSnapshot?> = result
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = result
        override suspend fun getDriverTripById(tripId: String): Result<TripSnapshot?> {
            driverReads++
            return result
        }

        // Rider-side creation is outside this test's interest; the Driver offer
        // boundaries above are the only members exercised here.
        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> = Result.failure(UnsupportedOperationException("not used"))
    }

    private class FakeAuthority(private val offer: CurrentDriverOffer) : DriverOfferAuthority {
        override suspend fun currentOffer(): Result<DriverOfferQuery> =
            Result.success(DriverOfferQuery.Current(offer))
        override suspend fun reject(offer: CurrentDriverOffer) =
            Result.success(DriverOfferActionResult.Rejected)
        override suspend fun expire(offer: CurrentDriverOffer) =
            Result.success(DriverOfferActionResult.Expired)
    }

    private fun currentOffer(): CurrentDriverOffer {
        val observed = Instant.now()
        return CurrentDriverOffer(
            context,
            expiresAt = observed.plusSeconds(30),
            serverTime = observed,
            observedAt = observed
        )
    }

    private fun newViewModel(trips: FakeTripRepository?, offer: CurrentDriverOffer = currentOffer()) =
        DriverOfferViewModel(
            driverOfferRepository = object : DriverOfferRepository {
                override suspend fun getCurrentOffer() = Result.success(DriverOfferRef(tripId))
            },
            acceptCommands = null,
            acceptContextRepository = null,
            offerAuthority = FakeAuthority(offer),
            tripRepository = trips
        )

    @Before fun setUp() { Dispatchers.setMain(dispatcher) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test
    fun `the published fare and coordinates reach the card`() = runTest {
        val trips = FakeTripRepository().apply { result = Result.success(snapshot()) }
        val model = newViewModel(trips)
        advanceUntilIdle()

        val state = model.uiState.value as DriverOfferUiState.OfferReady
        val details = state.details
        assertTrue("the card must carry the canonical projection", details != null)
        assertEquals(85_000L, details!!.fareAmountMinor)
        assertEquals("VND", details.fareCurrency)
        assertEquals(GeoPoint(10.7769, 106.7009), details.pickup)
        assertEquals(GeoPoint(10.8023, 106.7141), details.dropoff)
    }

    @Test
    fun `values the contract does not publish stay absent instead of being invented`() = runTest {
        val trips = FakeTripRepository().apply { result = Result.success(snapshot()) }
        val model = newViewModel(trips)
        advanceUntilIdle()

        val details = (model.uiState.value as DriverOfferUiState.OfferReady).details!!
        assertNull("no endpoint publishes a pickup address", details.pickupLabel)
        assertNull("no endpoint publishes a dropoff address", details.dropoffLabel)
        assertNull("no endpoint publishes a driver pickup ETA", details.etaSeconds)
        assertNull("Trip snapshot carries no distance on this contract", details.distanceMeters)
        assertTrue("no route geometry is fetched here", details.route.isEmpty())
    }

    @Test
    fun `a trip that is not the offered trip contributes nothing`() = runTest {
        val trips = FakeTripRepository().apply {
            result = Result.success(snapshot(id = UUID.randomUUID().toString()))
        }
        val model = newViewModel(trips)
        advanceUntilIdle()

        assertNull((model.uiState.value as DriverOfferUiState.OfferReady).details)
    }

    @Test
    fun `a failed trip read leaves the offer intact with absent values`() = runTest {
        val trips = FakeTripRepository().apply { result = Result.failure(IllegalStateException("trip down")) }
        val model = newViewModel(trips)
        advanceUntilIdle()

        val state = model.uiState.value
        assertTrue("a detail read must never fail the offer itself", state is DriverOfferUiState.OfferReady)
        assertNull((state as DriverOfferUiState.OfferReady).details)
    }

    @Test
    fun `the trip is read once per offer identity, not once per projection`() = runTest {
        val trips = FakeTripRepository().apply { result = Result.success(snapshot()) }
        val model = newViewModel(trips)
        advanceUntilIdle()
        val afterLoad = trips.driverReads

        repeat(3) {
            model.refresh()
            advanceUntilIdle()
        }

        assertEquals("an unchanged offer must not re-read its trip", afterLoad, trips.driverReads)
    }

    @Test
    fun `without a trip projection the card reports absent values`() = runTest {
        val model = newViewModel(trips = null)
        advanceUntilIdle()

        val state = model.uiState.value as DriverOfferUiState.OfferReady
        assertEquals(tripId, state.offer.tripId)
        assertNull(state.details)
    }
}
