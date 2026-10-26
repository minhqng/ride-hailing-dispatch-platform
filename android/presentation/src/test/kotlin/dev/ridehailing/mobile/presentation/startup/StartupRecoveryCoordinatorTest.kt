package dev.ridehailing.mobile.presentation.startup

import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlinx.coroutines.CancellationException

/**
 * D-W09-S5 startup recovery coordinator oracle.
 *
 * Pipeline under test: trusted session → authoritative role → recovery
 * pointer → canonical resource refetch → validated navigation destination.
 *
 * Non-negotiable invariants asserted on every path:
 * - Session state is the ONLY role authority; lastRole and activeTripId never
 *   authorize (RHI-019).
 * - Unauthenticated startup fails closed to RequireAuthentication with zero
 *   repository interaction.
 * - UNKNOWN canonical outcomes never navigate into a resource and never clear
 *   the recovery pointer.
 * - The coordinator never performs a Driver mutation (goOnline/goOffline/
 *   recoverSession) and never adopts or rotates session grants.
 * - No duplicate business mutation is possible from repeated startup events.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StartupRecoveryCoordinatorTest {

    private class FakeSessionProvider(
        var state: SessionState
    ) : SessionProvider {
        var calls = 0
        override suspend fun getSessionState(): SessionState {
            calls++
            return state
        }
    }

    private class FakeRecoveryPreferencesRepository(
        initialTripId: String? = null,
        initialLastRole: String? = null
    ) : RecoveryPreferencesRepository {
        val tripIdFlow = MutableStateFlow(initialTripId)
        val lastRoleFlow = MutableStateFlow(initialLastRole)
        var clearCalls = 0
        var setTripIdCalls = 0
        var clearFailure: Exception? = null

        override val activeTripId: Flow<String?> = tripIdFlow
        override val lastRole: Flow<String?> = lastRoleFlow
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)

        override suspend fun setActiveTripId(tripId: String?) {
            setTripIdCalls++
            tripIdFlow.value = tripId
        }

        override suspend fun setLastRole(role: String?) {
            lastRoleFlow.value = role
        }

        override suspend fun setSafeUiPreference(preference: String?) {}

        override suspend fun clearActiveTripId() {
            clearCalls++
            tripIdFlow.value = null
        }

        override suspend fun clearActiveTripIdIfMatches(expectedTripId: String): Boolean {
            clearFailure?.let { throw it }
            if (tripIdFlow.value != expectedTripId) return false
            clearCalls++
            tripIdFlow.value = null
            return true
        }

        override suspend fun clearAll() {
            clearCalls++
            tripIdFlow.value = null
        }
    }

    private class GatedTripRepository : TripRepository {
        val activeGates = mutableListOf<CompletableDeferred<Result<TripSnapshot?>>>()
        var createRideCalls = 0

        override suspend fun getActiveTrip(): Result<TripSnapshot?> {
            val gate = CompletableDeferred<Result<TripSnapshot?>>()
            activeGates.add(gate)
            return gate.await()
        }

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(null)

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> {
            createRideCalls++
            throw UnsupportedOperationException("Startup recovery never creates a Ride")
        }
    }

    private class SpyDriverRepository(
        var nextState: Result<DriverState>
    ) : DriverRepository {
        var getStateCalls = 0
        var goOnlineCalls = 0
        var goOfflineCalls = 0
        var recoverSessionCalls = 0

        override suspend fun getDriverState(): Result<DriverState> {
            getStateCalls++
            return nextState
        }

        override suspend fun goOnline(): Result<DriverState> {
            goOnlineCalls++
            throw UnsupportedOperationException("Startup recovery never mutates Driver state")
        }

        override suspend fun goOffline(): Result<DriverState> {
            goOfflineCalls++
            throw UnsupportedOperationException("Startup recovery never mutates Driver state")
        }

        override suspend fun recoverSession(): Result<DriverState> {
            recoverSessionCalls++
            throw UnsupportedOperationException("Startup recovery never adopts or rotates grants")
        }
    }

    private fun riderSession(): SessionState = SessionState.Authenticated(UserRole.RIDER)
    private fun driverSession(): SessionState = SessionState.Authenticated(UserRole.DRIVER)

    private fun snapshot(tripId: String) = TripSnapshot(
        tripId = tripId,
        state = "MATCHING",
        statusVersion = 1L,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 150000L,
        fareCurrency = "VND",
        matchingRound = 0,
        createdAt = "2026-10-25T09:00:00Z",
        lastUpdatedAt = "2026-10-25T09:01:00Z"
    )

    private fun driverState(
        status: DriverStatus,
        tripId: String? = null,
        epoch: Long = 5
    ) = DriverState(
        driverId = "driver-1",
        status = status,
        version = 3,
        currentTripId = tripId,
        sessionEpoch = epoch
    )

    // T-S5-01 Unauthenticated startup fails closed with zero repository interaction.
    @Test
    fun `S5-01 unauthenticated startup requires authentication and touches nothing`() = runTest {
        val session = FakeSessionProvider(SessionState.Unauthenticated)
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-marker")
        val trips = GatedTripRepository()
        val drivers = SpyDriverRepository(Result.success(driverState(DriverStatus.AVAILABLE)))

        val plan = StartupRecoveryCoordinator(session, recovery, trips, drivers)
            .resolveStartupDestination()

        assertEquals(StartupRecoveryPlan.RequireAuthentication, plan)
        assertEquals(1, session.calls)
        assertEquals(0, trips.activeGates.size)
        assertEquals(0, drivers.getStateCalls)
        assertEquals("trip-marker", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, trips.createRideCalls)
    }

    // T-S5-02 Trusted Rider startup with a marker validated by the canonical refetch.
    @Test
    fun `S5-02 trusted rider with validated marker navigates to the canonical active trip`() = runTest {
        val session = FakeSessionProvider(riderSession())
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-live")
        val trips = GatedTripRepository()
        val coordinator = StartupRecoveryCoordinator(session, recovery, trips, null)

        val resolver = async(StandardTestDispatcher(testScheduler)) {
            coordinator.resolveStartupDestination()
        }
        testScheduler.runCurrent()
        assertEquals(1, trips.activeGates.size)
        trips.activeGates[0].complete(Result.success(snapshot("trip-live")))
        testScheduler.runCurrent()

        assertEquals(StartupRecoveryPlan.RiderActiveTrip("trip-live"), resolver.await())
        assertEquals("trip-live", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, recovery.setTripIdCalls)
        assertEquals(0, trips.createRideCalls)
    }

    // T-S5-03 A stale marker pointing at a different live Trip navigates to the
    // canonical Trip only; the coordinator never rewrites the marker.
    @Test
    fun `S5-03 canonical active trip wins over a stale marker without rewriting it`() = runTest {
        val session = FakeSessionProvider(riderSession())
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-stale")
        val trips = GatedTripRepository()
        val coordinator = StartupRecoveryCoordinator(session, recovery, trips, null)

        val resolver = async(StandardTestDispatcher(testScheduler)) {
            coordinator.resolveStartupDestination()
        }
        testScheduler.runCurrent()
        trips.activeGates[0].complete(Result.success(snapshot("trip-canonical")))
        testScheduler.runCurrent()

        assertEquals(StartupRecoveryPlan.RiderActiveTrip("trip-canonical"), resolver.await())
        assertEquals("trip-stale", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, recovery.setTripIdCalls)
        assertEquals(0, trips.createRideCalls)
    }

    // T-S5-04 Canonical no-active outcome clears the exact observed marker and
    // lands on the Rider default destination.
    @Test
    fun `S5-04 canonical no-active clears the observed marker and lands on Rider default`() = runTest {
        val session = FakeSessionProvider(riderSession())
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-old")
        val trips = GatedTripRepository()
        val coordinator = StartupRecoveryCoordinator(session, recovery, trips, null)

        val resolver = async(StandardTestDispatcher(testScheduler)) {
            coordinator.resolveStartupDestination()
        }
        testScheduler.runCurrent()
        trips.activeGates[0].complete(Result.success(null))
        testScheduler.runCurrent()

        assertEquals(StartupRecoveryPlan.RiderDefault, resolver.await())
        assertNull(recovery.tripIdFlow.value)
        assertEquals(1, recovery.clearCalls)
        assertEquals(0, trips.createRideCalls)
    }

    // T-S5-05 A CAS-refused stale clear (marker replaced mid-GET) preserves the
    // newer marker and still lands on the Rider default.
    @Test
    fun `S5-05 CAS refusal during startup recovery preserves the newer marker`() = runTest {
        val session = FakeSessionProvider(riderSession())
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-v1")
        val trips = GatedTripRepository()
        val coordinator = StartupRecoveryCoordinator(session, recovery, trips, null)

        val resolver = async(StandardTestDispatcher(testScheduler)) {
            coordinator.resolveStartupDestination()
        }
        testScheduler.runCurrent()
        recovery.setActiveTripId("trip-v2")
        trips.activeGates[0].complete(Result.success(null))
        testScheduler.runCurrent()

        assertEquals(StartupRecoveryPlan.RiderDefault, resolver.await())
        assertEquals("trip-v2", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, trips.createRideCalls)
    }

    // T-S5-06 Absent marker: default destination without any canonical call.
    @Test
    fun `S5-06 absent marker lands on Rider default without a canonical GET`() = runTest {
        val session = FakeSessionProvider(riderSession())
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = null)
        val trips = GatedTripRepository()
        val drivers = SpyDriverRepository(Result.success(driverState(DriverStatus.AVAILABLE)))

        val plan = StartupRecoveryCoordinator(session, recovery, trips, drivers)
            .resolveStartupDestination()

        assertEquals(StartupRecoveryPlan.RiderDefault, plan)
        assertEquals(0, trips.activeGates.size)
        assertEquals(0, drivers.getStateCalls)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, trips.createRideCalls)
    }

    // T-S5-07 Canonical GET failure is UNKNOWN: fail closed to the default,
    // keep the marker, never navigate into a resource.
    @Test
    fun `S5-07 canonical GET failure stays on Rider default and keeps the marker`() = runTest {
        val session = FakeSessionProvider(riderSession())
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-keep")
        val trips = GatedTripRepository()
        val coordinator = StartupRecoveryCoordinator(session, recovery, trips, null)

        val resolver = async(StandardTestDispatcher(testScheduler)) {
            coordinator.resolveStartupDestination()
        }
        testScheduler.runCurrent()
        trips.activeGates[0].complete(
            Result.failure(AppErrorException(AppError.NetworkUnavailable("Network unavailable")))
        )
        testScheduler.runCurrent()

        assertEquals(StartupRecoveryPlan.RiderDefault, resolver.await())
        assertEquals("trip-keep", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, trips.createRideCalls)
    }

    // T-S5-08 Wrong-role marker: a DRIVER hint never authorizes a Driver
    // destination for a trusted Rider session.
    @Test
    fun `S5-08 rider session with driver lastRole hint never resolves to Driver`() = runTest {
        val session = FakeSessionProvider(riderSession())
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = null, initialLastRole = "DRIVER")
        val trips = GatedTripRepository()
        val drivers = SpyDriverRepository(Result.success(driverState(DriverStatus.AVAILABLE)))

        val plan = StartupRecoveryCoordinator(session, recovery, trips, drivers)
            .resolveStartupDestination()

        assertTrue("Expected a Rider plan but was $plan", plan is StartupRecoveryPlan.RiderDefault)
        assertEquals(0, drivers.getStateCalls)
        assertEquals(0, drivers.goOnlineCalls)
        assertEquals(0, drivers.goOfflineCalls)
        assertEquals(0, drivers.recoverSessionCalls)
        assertEquals(0, trips.createRideCalls)
    }

    // T-S5-09 Trusted Driver startup: canonical state is validated, no Driver
    // mutation is issued, tracking is never touched by the coordinator.
    @Test
    fun `S5-09 trusted driver startup validates state without any mutation`() = runTest {
        val session = FakeSessionProvider(driverSession())
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = null, initialLastRole = "DRIVER")
        val drivers = SpyDriverRepository(Result.success(driverState(DriverStatus.AVAILABLE)))

        val plan = StartupRecoveryCoordinator(session, recovery, null, drivers)
            .resolveStartupDestination()

        assertEquals(
            StartupRecoveryPlan.DriverDefault(driverStateValidated = true, assignedTripId = null),
            plan
        )
        assertEquals(1, drivers.getStateCalls)
        assertEquals(0, drivers.goOnlineCalls)
        assertEquals(0, drivers.goOfflineCalls)
        assertEquals(0, drivers.recoverSessionCalls)
        assertEquals(0, recovery.clearCalls)
    }

    // T-S5-10 An assigned Trip identity is surfaced only when the canonical
    // Driver state actually provides it; a local marker is never a source.
    @Test
    fun `S5-10 driver assignment comes only from canonical state`() = runTest {
        val session = FakeSessionProvider(driverSession())
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-from-marker", initialLastRole = "DRIVER")
        val drivers = SpyDriverRepository(
            Result.success(driverState(DriverStatus.RESERVED, tripId = "trip-from-state"))
        )

        val plan = StartupRecoveryCoordinator(session, recovery, null, drivers)
            .resolveStartupDestination()

        assertEquals(
            StartupRecoveryPlan.DriverDefault(driverStateValidated = true, assignedTripId = "trip-from-state"),
            plan
        )
        assertEquals("trip-from-marker", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, drivers.recoverSessionCalls)
    }

    // T-S5-11 Canonical Driver query failure: honest unvalidated default, no
    // mutation, no fabricated authority.
    @Test
    fun `S5-11 driver state failure yields an unvalidated Driver default`() = runTest {
        val session = FakeSessionProvider(driverSession())
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = null, initialLastRole = "DRIVER")
        val drivers = SpyDriverRepository(
            Result.failure(AppErrorException(AppError.NetworkUnavailable("Network unavailable")))
        )

        val plan = StartupRecoveryCoordinator(session, recovery, null, drivers)
            .resolveStartupDestination()

        assertEquals(
            StartupRecoveryPlan.DriverDefault(driverStateValidated = false, assignedTripId = null),
            plan
        )
        assertEquals(0, drivers.goOnlineCalls)
        assertEquals(0, drivers.goOfflineCalls)
        assertEquals(0, drivers.recoverSessionCalls)
        assertEquals(0, recovery.clearCalls)
    }

    // T-S5-12 Repeated startup events resolve independently with no duplicate
    // mutation and no cross-contamination.
    @Test
    fun `S5-12 repeated startup events stay independent and free of duplicate mutation`() = runTest {
        val session = FakeSessionProvider(riderSession())
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-live")
        val trips = GatedTripRepository()
        val coordinator = StartupRecoveryCoordinator(session, recovery, trips, null)

        val first = async(StandardTestDispatcher(testScheduler)) {
            coordinator.resolveStartupDestination()
        }
        testScheduler.runCurrent()
        trips.activeGates[0].complete(Result.success(snapshot("trip-live")))
        testScheduler.runCurrent()
        assertEquals(StartupRecoveryPlan.RiderActiveTrip("trip-live"), first.await())

        val second = async(StandardTestDispatcher(testScheduler)) {
            coordinator.resolveStartupDestination()
        }
        testScheduler.runCurrent()
        trips.activeGates[1].complete(Result.success(snapshot("trip-live")))
        testScheduler.runCurrent()
        assertEquals(StartupRecoveryPlan.RiderActiveTrip("trip-live"), second.await())

        assertEquals(0, recovery.clearCalls)
        assertEquals(0, recovery.setTripIdCalls)
        assertEquals(0, trips.createRideCalls)
    }

    // T-S5-13 Logout/cancellation during a pending canonical GET: the
    // resolution never completes, never mutates, never navigates.
    @Test
    fun `S5-13 cancellation during pending GET leaves state untouched`() = runTest {
        val session = FakeSessionProvider(riderSession())
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-pending")
        val trips = GatedTripRepository()
        val coordinator = StartupRecoveryCoordinator(session, recovery, trips, null)

        val resolver = async(StandardTestDispatcher(testScheduler)) {
            coordinator.resolveStartupDestination()
        }
        testScheduler.runCurrent()
        assertEquals(1, trips.activeGates.size)

        resolver.cancelAndJoin()

        assertEquals("trip-pending", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
        assertEquals(0, recovery.setTripIdCalls)
        assertEquals(0, trips.createRideCalls)
        assertTrue(resolver.isCancelled)
    }

    // T-S5-14 Session-generation replacement on the server: the coordinator
    // re-reads canonical state on the next startup event and still never
    // adopts, rotates, or recovers grants itself.
    @Test
    fun `S5-14 server session rotation is re-observed without grant mutation`() = runTest {
        val session = FakeSessionProvider(driverSession())
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = null, initialLastRole = "DRIVER")
        val drivers = SpyDriverRepository(Result.success(driverState(DriverStatus.AVAILABLE, epoch = 5)))
        val coordinator = StartupRecoveryCoordinator(session, recovery, null, drivers)

        val first = coordinator.resolveStartupDestination()
        assertEquals(
            StartupRecoveryPlan.DriverDefault(driverStateValidated = true, assignedTripId = null),
            first
        )

        // Server rotates the grant epoch and the next startup observes it.
        drivers.nextState = Result.success(driverState(DriverStatus.AVAILABLE, epoch = 6))
        val second = coordinator.resolveStartupDestination()
        assertEquals(
            StartupRecoveryPlan.DriverDefault(driverStateValidated = true, assignedTripId = null),
            second
        )

        assertEquals(2, drivers.getStateCalls)
        assertEquals(0, drivers.recoverSessionCalls)
        assertEquals(0, drivers.goOnlineCalls)
        assertEquals(0, drivers.goOfflineCalls)
        assertEquals(0, recovery.clearCalls)
    }

    // T-S5-15 Standalone shell (no repositories wired): trusted session still
    // resolves an honest default without crashing or fabricating a resource.
    @Test
    fun `S5-15 standalone shell with trusted rider session lands on Rider default`() = runTest {
        val session = FakeSessionProvider(riderSession())
        val recovery = FakeRecoveryPreferencesRepository(initialTripId = "trip-marker")

        val plan = StartupRecoveryCoordinator(session, recovery, tripRepository = null, driverRepository = null)
            .resolveStartupDestination()

        assertEquals(StartupRecoveryPlan.RiderDefault, plan)
        assertEquals("trip-marker", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
    }

    @Test
    fun `logout during active lookup rejects stale trip and does not clear marker`() = runTest {
        val session = FakeSessionProvider(riderSession())
        val recovery = FakeRecoveryPreferencesRepository("trip-old")
        val trips = GatedTripRepository()
        val coordinator = StartupRecoveryCoordinator(session, recovery, trips)
        val resolution = async { coordinator.resolveStartupDestination() }
        testScheduler.runCurrent()
        session.state = SessionState.Unauthenticated
        trips.activeGates.single().complete(Result.success(null))
        assertEquals(StartupRecoveryPlan.RequireAuthentication, resolution.await())
        assertEquals("trip-old", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
    }

    @Test
    fun `role change during active lookup cannot navigate into stale rider trip`() = runTest {
        val session = FakeSessionProvider(riderSession())
        val recovery = FakeRecoveryPreferencesRepository("trip-old")
        val trips = GatedTripRepository()
        val resolution = async {
            StartupRecoveryCoordinator(session, recovery, trips).resolveStartupDestination()
        }
        testScheduler.runCurrent()
        session.state = driverSession()
        trips.activeGates.single().complete(Result.success(snapshot("trip-from-old-session")))
        assertEquals(StartupRecoveryPlan.RequireAuthentication, resolution.await())
        assertEquals("trip-old", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
    }

    @Test
    fun `logout during driver lookup cannot return a driver destination`() = runTest {
        val session = FakeSessionProvider(driverSession())
        val gate = CompletableDeferred<Result<DriverState>>()
        val spy = SpyDriverRepository(Result.success(driverState(DriverStatus.AVAILABLE)))
        val drivers = object : DriverRepository by spy {
            override suspend fun getDriverState() = gate.await()
        }
        val resolution = async {
            StartupRecoveryCoordinator(session, FakeRecoveryPreferencesRepository(), driverRepository = drivers)
                .resolveStartupDestination()
        }
        testScheduler.runCurrent()
        session.state = SessionState.Unauthenticated
        gate.complete(Result.success(driverState(DriverStatus.RESERVED, "old-assignment")))
        assertEquals(StartupRecoveryPlan.RequireAuthentication, resolution.await())
        assertEquals(0, spy.recoverSessionCalls)
    }

    @Test
    fun `recovery clear IO failure keeps marker and returns honest rider default`() = runTest {
        val recovery = FakeRecoveryPreferencesRepository("trip-old")
        recovery.clearFailure = IOException("disk unavailable")
        val trips = GatedTripRepository()
        val resolution = async {
            StartupRecoveryCoordinator(FakeSessionProvider(riderSession()), recovery, trips)
                .resolveStartupDestination()
        }
        testScheduler.runCurrent()
        trips.activeGates.single().complete(Result.success(null))
        assertEquals(StartupRecoveryPlan.RiderDefault, resolution.await())
        assertEquals("trip-old", recovery.tripIdFlow.value)
        assertEquals(0, recovery.clearCalls)
    }

    @Test
    fun `recovery clear cancellation propagates rather than resolving a destination`() = runTest {
        val recovery = FakeRecoveryPreferencesRepository("trip-old")
        recovery.clearFailure = CancellationException("activity closed")
        val trips = GatedTripRepository()
        val resolution = async {
            StartupRecoveryCoordinator(FakeSessionProvider(riderSession()), recovery, trips)
                .resolveStartupDestination()
        }
        testScheduler.runCurrent()
        trips.activeGates.single().complete(Result.success(null))
        testScheduler.runCurrent()
        assertTrue(resolution.isCancelled)
        assertEquals("trip-old", recovery.tripIdFlow.value)
    }

    @Test
    fun `session lookup failure cannot authorize recovery`() = runTest {
        val provider = object : SessionProvider {
            override suspend fun getSessionState(): SessionState = throw IOException("identity unavailable")
        }
        val trips = GatedTripRepository()
        assertEquals(
            StartupRecoveryPlan.RequireAuthentication,
            StartupRecoveryCoordinator(provider, FakeRecoveryPreferencesRepository("marker"), trips)
                .resolveStartupDestination()
        )
        assertEquals(0, trips.activeGates.size)
    }
}
