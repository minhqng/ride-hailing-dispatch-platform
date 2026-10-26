package dev.ridehailing.mobile.presentation.platform.notification

import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot

internal fun tripSnapshot(
    tripId: String = "trip-1",
    state: String = "MATCHING",
    statusVersion: Long = 1L
): TripSnapshot = TripSnapshot(
    tripId = tripId,
    state = state,
    statusVersion = statusVersion,
    pickup = GeoPoint(10.772, 106.698),
    dropoff = GeoPoint(10.818, 106.652),
    fareAmountMinor = 185000L,
    fareCurrency = "VND",
    matchingRound = 0,
    createdAt = "2026-10-11T00:00:00Z",
    lastUpdatedAt = "2026-10-11T00:01:00Z"
)

internal class FakeSessionProvider(
    var state: SessionState = SessionState.Unauthenticated,
    var failure: Throwable? = null
) : SessionProvider {
    var calls: Int = 0
        private set

    override suspend fun getSessionState(): SessionState {
        calls++
        failure?.let { throw it }
        return state
    }
}

/**
 * Records every repository call so each safety test can prove that no command
 * or second logical ride operation occurred. Read-only Trip GETs are allowed
 * to repeat; Accept/Reject/Start/Complete/Cancel/Create are not part of this
 * routing path at all.
 */
internal class RecordingTripRepository : TripRepository {
    var byIdHandler: suspend (String) -> Result<TripSnapshot?> = { Result.success(null) }
    val byIdCalls: MutableList<String> = mutableListOf()
    var activeCalls: Int = 0
    var createCalls: Int = 0
    var cancelCalls: Int = 0

    override suspend fun getActiveTrip(): Result<TripSnapshot?> {
        activeCalls++
        return Result.success(null)
    }

    override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
        byIdCalls.add(tripId)
        return byIdHandler(tripId)
    }

    override suspend fun createRide(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        idempotencyKey: String
    ): Result<TripSnapshot> {
        createCalls++
        throw UnsupportedOperationException("Notification routing never issues CreateRide")
    }

    override suspend fun cancelTrip(tripId: String, expectedVersion: Long): Result<TripSnapshot> {
        cancelCalls++
        throw UnsupportedOperationException("Notification routing never issues cancellation")
    }

    val commandCalls: Int
        get() = createCalls + cancelCalls
}

/**
 * Fixture-only vocabulary. Deliberately not a production canonical enum.
 */
internal val TEST_CONTRACT = NotificationRoutingContract(
    riderTripEventTypes = setOf("TEST_TRIP_UPDATED"),
    riderTripResourceTypes = setOf("TEST_TRIP")
)

internal fun validPayload(
    eventType: String = "TEST_TRIP_UPDATED",
    resourceType: String = "TEST_TRIP",
    resourceId: String = "trip-1",
    notificationId: String? = "notification-1",
    extras: Map<String, String> = emptyMap()
): Map<String, String> = buildMap {
    put("eventType", eventType)
    put("resourceType", resourceType)
    put("resourceId", resourceId)
    if (notificationId != null) put("notificationId", notificationId)
    putAll(extras)
}
