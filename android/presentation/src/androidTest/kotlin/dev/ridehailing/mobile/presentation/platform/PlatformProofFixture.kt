package dev.ridehailing.mobile.presentation.platform

import dev.ridehailing.mobile.domain.driver.*
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.location.*
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.platform.PlatformNavigationTestActivity.Companion.DRIVER_ID
import dev.ridehailing.mobile.presentation.platform.PlatformNavigationTestActivity.Companion.RESERVATION_ID
import dev.ridehailing.mobile.presentation.platform.PlatformNavigationTestActivity.Companion.TRIP_ID
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow

/** Recording domain collaborators, not backend acceptance or sensor/FGS substitutes. */
internal class PlatformProofFixture(entry: PlatformEntry, state: String = "DRIVER_ACCEPTED", holdReads: Boolean = false) {
    val commands = ConcurrentHashMap<String, AtomicInteger>()
    val trip = TripSnapshot(
        TRIP_ID, state, 7, GeoPoint(0.0, 0.0), GeoPoint(0.01, 0.01), 50_000, "VND", 1,
        DRIVER_ID, RESERVATION_ID, true, "2026-11-18T00:00:00Z", "2026-11-18T00:00:00Z"
    )
    val activeReads = AtomicInteger()
    val byIdReads = AtomicInteger()
    val locationCollectors = AtomicInteger()
    val locationStops = AtomicInteger()
    val readGate = if (holdReads) CompletableDeferred<Unit>() else null
    val pending = CompletableDeferred<TripSnapshot>()
    private fun record(command: String) { commands.getOrPut(command) { AtomicInteger() }.incrementAndGet() }
    fun snapshot(): Map<String, Int> = commands.mapValues { it.value.get() }.filterValues { it != 0 }

    val trips = object : TripRepository {
        override suspend fun getActiveTrip(): Result<TripSnapshot?> {
            activeReads.incrementAndGet()
            return Result.success(trip)
        }
        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
            check(tripId == TRIP_ID)
            byIdReads.incrementAndGet()
            readGate?.await()
            return Result.success(trip)
        }
        override suspend fun createRide(pickup: GeoPoint, dropoff: GeoPoint, idempotencyKey: String): Result<TripSnapshot> {
            record("create")
            return Result.success(pending.await())
        }
        override suspend fun cancelTrip(tripId: String, expectedVersion: Long): Result<TripSnapshot> {
            check(tripId == TRIP_ID && expectedVersion == trip.statusVersion)
            record("cancel")
            return Result.success(pending.await())
        }
        override suspend fun startTrip(tripId: String, expectedVersion: Long, driverId: String, reservationId: String, pickupChallengeId: String?): Result<TripSnapshot> {
            check(tripId == TRIP_ID && driverId == DRIVER_ID && reservationId == RESERVATION_ID)
            record("start")
            return Result.success(pending.await())
        }
        override suspend fun completeTrip(tripId: String, expectedVersion: Long, driverId: String, reservationId: String): Result<TripSnapshot> {
            check(tripId == TRIP_ID && driverId == DRIVER_ID && reservationId == RESERVATION_ID)
            record("complete")
            return Result.success(pending.await())
        }
        override suspend fun reportUnableToPickup(tripId: String, expectedVersion: Long, driverId: String, reservationId: String, matchingRound: Int): Result<TripSnapshot> {
            check(tripId == TRIP_ID && driverId == DRIVER_ID && reservationId == RESERVATION_ID)
            record("unable")
            return Result.success(pending.await())
        }
    }
    val recoveryMarker = MutableStateFlow<String?>(TRIP_ID)
    val recovery = object : RecoveryPreferencesRepository {
        override val activeTripId = recoveryMarker
        override val lastRole = MutableStateFlow<String?>(null)
        override val safeUiPreference = MutableStateFlow<String?>(null)
        override suspend fun setActiveTripId(tripId: String?) { activeTripId.value = tripId }
        override suspend fun setLastRole(role: String?) { lastRole.value = role }
        override suspend fun setSafeUiPreference(preference: String?) { safeUiPreference.value = preference }
        override suspend fun clearActiveTripId() { activeTripId.value = null }
        override suspend fun clearAll() { activeTripId.value = null }
    }
    val drivers = object : DriverRepository {
        override suspend fun getDriverState() = Result.success(
            // Home-entry proofs must stay on the dashboard: a RESERVED state makes
            // DriverHome auto-open the active trip (production resume behaviour),
            // so dashboard assertions would race a navigation they cannot observe.
            if (entry == PlatformEntry.DRIVER_HOME || entry == PlatformEntry.DRIVER_TRIP || entry == PlatformEntry.DRIVER_OFFER) {
                DriverState(DRIVER_ID, DriverStatus.AVAILABLE, 7)
            } else {
                DriverState(DRIVER_ID, DriverStatus.RESERVED, 7, TRIP_ID, RESERVATION_ID)
            }
        )
        override suspend fun goOnline(): Result<DriverState> {
            record("online")
            error("Navigation and configuration changes must not go online")
        }
        override suspend fun goOffline(): Result<DriverState> {
            record("offline")
            error("Navigation and configuration changes must not go offline")
        }
        override suspend fun recoverSession(): Result<DriverState> {
            record("recover-session")
            error("Navigation and configuration changes must not take over a session")
        }
    }
    val source = object : DriverLocationSource {
        override fun updates(config: LocationCaptureConfig) = flow<LocationSample> {
            locationCollectors.incrementAndGet()
            try { awaitCancellation() } finally { locationStops.incrementAndGet() }
        }
    }
    val tracking = DriverTrackingCoordinator(source)
    val uploader = object : DriverLocationUploader {
        override val uploadState = MutableStateFlow<LocationUploadState>(LocationUploadState.Unavailable())
        override fun enqueueSample(sample: LocationSample) = false
        override fun clearSamples() = Unit
    }
    val offers = object : DriverOfferRepository {
        // A live offer keeps the Offer destination composed until the test pops
        // it; a null offer makes the production screen exit immediately.
        override suspend fun getCurrentOffer(): Result<DriverOfferRef?> = Result.success(DriverOfferRef(TRIP_ID))
    }
    val host = PlatformNavigationFixture(entry, trips, recovery, drivers, uploader, tracking, offers)
}
