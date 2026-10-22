package dev.ridehailing.mobile.presentation.platform.notification

import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.navigation.RiderTrip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-W08-05/D-W08-06 behavioral tests for the signal-only routing foundation.
 *
 * Every case asserts the same safety properties: no business command, no
 * fabricated assignment/state, no false authorization and no cross-account
 * reuse of a previous decision.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationRouteCoordinatorTest {

    private fun coordinator(
        sessionProvider: FakeSessionProvider,
        repository: RecordingTripRepository
    ) = NotificationRouteCoordinator(
        sessionProvider = sessionProvider,
        tripRepository = repository,
        contract = TEST_CONTRACT
    )

    @Test
    fun `valid rider trip hint routes only after canonical read`() = runTest {
        val repo = RecordingTripRepository().apply {
            byIdHandler = { Result.success(tripSnapshot(it)) }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))

        val decision = coordinator(sessions, repo).resolve(validPayload())

        assertEquals(NotificationRouteDecision.Navigate(RiderTrip("trip-1")), decision)
        assertEquals(listOf("trip-1"), repo.byIdCalls)
        assertEquals(0, repo.activeCalls)
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T4 duplicate identical signal repeats only the safe GET`() = runTest {
        val repo = RecordingTripRepository().apply {
            byIdHandler = { Result.success(tripSnapshot(it)) }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))
        val router = coordinator(sessions, repo)

        val first = router.resolve(validPayload())
        val second = router.resolve(validPayload())

        assertEquals(first, second)
        assertEquals(NotificationRouteDecision.Navigate(RiderTrip("trip-1")), first)
        assertEquals(listOf("trip-1", "trip-1"), repo.byIdCalls)
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T5 out of order signals for one resource resolve to one destination`() = runTest {
        val repo = RecordingTripRepository()
        var call = 0
        repo.byIdHandler = {
            call++
            if (call == 1) {
                Result.success(tripSnapshot(state = "COMPLETED", statusVersion = 9L))
            } else {
                Result.success(tripSnapshot(state = "MATCHING", statusVersion = 2L))
            }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))
        val router = coordinator(sessions, repo)

        val newerEventFirst = router.resolve(validPayload())
        val olderEventSecond = router.resolve(validPayload())

        assertEquals(newerEventFirst, olderEventSecond)
        assertEquals(NotificationRouteDecision.Navigate(RiderTrip("trip-1")), newerEventFirst)
        assertFalse(newerEventFirst.toString().contains("COMPLETED"))
        assertFalse(newerEventFirst.toString().contains("MATCHING"))
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T6 old signal after account switch never reuses a previous decision`() = runTest {
        val repo = RecordingTripRepository().apply {
            byIdHandler = { Result.success(tripSnapshot(it)) }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))
        val router = coordinator(sessions, repo)

        assertEquals(
            NotificationRouteDecision.Navigate(RiderTrip("trip-1")),
            router.resolve(validPayload())
        )
        assertEquals(1, repo.byIdCalls.size)

        // Same stale payload after switching account role.
        sessions.state = SessionState.Authenticated(UserRole.DRIVER)
        val afterSwitch = router.resolve(validPayload())
        assertEquals(
            NotificationRouteDecision.Ignored(NotificationRouteIgnoredReason.DRIVER_ROUTING_DEFERRED),
            afterSwitch
        )
        assertEquals(1, repo.byIdCalls.size)

        // Same stale payload after logout.
        sessions.state = SessionState.Unauthenticated
        assertEquals(NotificationRouteDecision.RequiresAuthentication, router.resolve(validPayload()))
        assertEquals(1, repo.byIdCalls.size)
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T6 stale signal after same-role account switch is denied by canonical scope`() = runTest {
        // SessionState carries no account identity; the Rider-scoped canonical
        // GET is the authorization boundary. A previous account's Trip reads as
        // null and must never produce a route or leak its identity.
        val repo = RecordingTripRepository().apply {
            byIdHandler = { Result.success(null) }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))

        val decision = coordinator(sessions, repo).resolve(validPayload(resourceId = "old-account-trip"))

        assertEquals(
            NotificationRouteDecision.Unavailable(
                NotificationRouteUnavailableReason.CANONICAL_RESOURCE_UNAUTHORIZED
            ),
            decision
        )
        assertEquals(listOf("old-account-trip"), repo.byIdCalls)
        assertFalse(decision.toString().contains("old-account-trip"))
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T7 unauthorized or missing canonical resource never navigates`() = runTest {
        val repo = RecordingTripRepository()
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))
        val router = coordinator(sessions, repo)

        repo.byIdHandler = { Result.success(null) }
        assertEquals(
            NotificationRouteDecision.Unavailable(
                NotificationRouteUnavailableReason.CANONICAL_RESOURCE_UNAUTHORIZED
            ),
            router.resolve(validPayload())
        )

        repo.byIdHandler = {
            Result.failure(AppErrorException(AppError.Permission("not this rider")))
        }
        assertEquals(
            NotificationRouteDecision.Unavailable(
                NotificationRouteUnavailableReason.CANONICAL_RESOURCE_UNAUTHORIZED
            ),
            router.resolve(validPayload())
        )

        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T8 already completed trip is only read and routed to canonical readback`() = runTest {
        val repo = RecordingTripRepository().apply {
            byIdHandler = { Result.success(tripSnapshot(it, state = "COMPLETED", statusVersion = 12L)) }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))

        val decision = coordinator(sessions, repo).resolve(
            validPayload(extras = mapOf("tripState" to "IN_PROGRESS", "timestamp" to "1"))
        )

        assertEquals(NotificationRouteDecision.Navigate(RiderTrip("trip-1")), decision)
        assertFalse(decision.toString().contains("IN_PROGRESS"))
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T9 cold launch without auth reads no private resource`() = runTest {
        val repo = RecordingTripRepository()
        val sessions = FakeSessionProvider(SessionState.Unauthenticated)
        val router = coordinator(sessions, repo)

        assertEquals(NotificationRouteDecision.RequiresAuthentication, router.resolve(validPayload()))

        assertEquals(1, sessions.calls)
        assertTrue(repo.byIdCalls.isEmpty())
        assertEquals(0, repo.activeCalls)
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `malformed signal is rejected before session or resource access`() = runTest {
        val repo = RecordingTripRepository()
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))
        val router = coordinator(sessions, repo)

        val decision = router.resolve(
            validPayload(resourceId = "../private-trip", extras = mapOf("paymentSuccess" to "true"))
        )

        assertTrue(decision is NotificationRouteDecision.Invalid)
        assertEquals(0, sessions.calls)
        assertTrue(repo.byIdCalls.isEmpty())
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T3 malicious extras cannot change routing destination`() = runTest {
        val repo = RecordingTripRepository().apply {
            byIdHandler = { Result.success(tripSnapshot(it)) }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))
        val router = coordinator(sessions, repo)

        val clean = router.resolve(validPayload())
        val withExtras = router.resolve(
            validPayload(
                extras = mapOf(
                    "assignedDriverId" to "attacker-driver",
                    "reservationId" to "attacker-reservation",
                    "paymentSuccess" to "true",
                    "tripState" to "COMPLETED",
                    "pickupPin" to "9999",
                    "timestamp" to "9999999999999"
                )
            )
        )

        assertEquals(clean, withExtras)
        assertFalse(withExtras.toString().contains("attacker"))
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `driver role never navigates into the rider graph`() = runTest {
        val repo = RecordingTripRepository()
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.DRIVER))

        val decision = coordinator(sessions, repo).resolve(validPayload())

        assertEquals(
            NotificationRouteDecision.Ignored(NotificationRouteIgnoredReason.DRIVER_ROUTING_DEFERRED),
            decision
        )
        assertTrue(repo.byIdCalls.isEmpty())
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `unsupported signal vocabulary is ignored without resource access`() = runTest {
        val repo = RecordingTripRepository()
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))

        val decision = coordinator(sessions, repo).resolve(
            validPayload(eventType = "UNVERIFIED_EVENT", resourceType = "UNVERIFIED_RESOURCE")
        )

        assertEquals(
            NotificationRouteDecision.Ignored(NotificationRouteIgnoredReason.UNSUPPORTED_SIGNAL),
            decision
        )
        assertTrue(repo.byIdCalls.isEmpty())
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `canonical id mismatch never redirects to the returned resource`() = runTest {
        val repo = RecordingTripRepository().apply {
            byIdHandler = { Result.success(tripSnapshot("another-rider-trip")) }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))

        val decision = coordinator(sessions, repo).resolve(validPayload())

        assertEquals(
            NotificationRouteDecision.Unavailable(
                NotificationRouteUnavailableReason.CANONICAL_RESOURCE_MISMATCH
            ),
            decision
        )
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `session failure fails closed without resource access`() = runTest {
        val repo = RecordingTripRepository()
        val sessions = FakeSessionProvider(
            state = SessionState.Authenticated(UserRole.RIDER),
            failure = IllegalStateException("raw-auth-secret")
        )

        val decision = coordinator(sessions, repo).resolve(validPayload())

        assertEquals(
            NotificationRouteDecision.Unavailable(NotificationRouteUnavailableReason.SESSION_UNAVAILABLE),
            decision
        )
        assertFalse(decision.toString().contains("raw-auth-secret"))
        assertTrue(repo.byIdCalls.isEmpty())
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `network failure after auth yields safe unavailable state`() = runTest {
        val repo = RecordingTripRepository().apply {
            byIdHandler = { Result.failure(AppErrorException(AppError.NetworkUnavailable())) }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))

        val decision = coordinator(sessions, repo).resolve(validPayload())

        assertEquals(
            NotificationRouteDecision.Unavailable(
                NotificationRouteUnavailableReason.CANONICAL_RESOURCE_UNAVAILABLE
            ),
            decision
        )
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `assignment bearing snapshot contributes identity only`() = runTest {
        val repo = RecordingTripRepository().apply {
            byIdHandler = {
                Result.success(
                    tripSnapshot(it, state = "DRIVER_ACCEPTED", statusVersion = 4L).copy(
                        assignedDriverId = "driver-x",
                        reservationId = "reservation-x"
                    )
                )
            }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))

        val decision = coordinator(sessions, repo).resolve(validPayload())

        assertEquals(NotificationRouteDecision.Navigate(RiderTrip("trip-1")), decision)
        assertFalse(decision.toString().contains("driver-x"))
        assertFalse(decision.toString().contains("reservation-x"))
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T1 logout while canonical GET is suspended fails closed`() = runTest {
        val gate = CompletableDeferred<Result<TripSnapshot?>>()
        val repo = RecordingTripRepository().apply {
            byIdHandler = { gate.await() }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))
        val router = coordinator(sessions, repo)

        val pending = async { router.resolve(validPayload()) }
        runCurrent()
        assertEquals(listOf("trip-1"), repo.byIdCalls)

        sessions.state = SessionState.Unauthenticated
        gate.complete(Result.success(tripSnapshot("trip-1")))

        val decision = pending.await()
        assertEquals(NotificationRouteDecision.RequiresAuthentication, decision)
        assertEquals(2, sessions.calls)
        assertEquals(1, repo.byIdCalls.size)
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T2 rider to driver switch while canonical GET is suspended never navigates rider graph`() = runTest {
        val gate = CompletableDeferred<Result<TripSnapshot?>>()
        val repo = RecordingTripRepository().apply {
            byIdHandler = { gate.await() }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))
        val router = coordinator(sessions, repo)

        val pending = async { router.resolve(validPayload()) }
        runCurrent()
        assertEquals(listOf("trip-1"), repo.byIdCalls)

        sessions.state = SessionState.Authenticated(UserRole.DRIVER)
        gate.complete(Result.success(tripSnapshot("trip-1")))

        val decision = pending.await()
        assertEquals(
            NotificationRouteDecision.Ignored(NotificationRouteIgnoredReason.DRIVER_ROUTING_DEFERRED),
            decision
        )
        assertEquals(2, sessions.calls)
        assertEquals(1, repo.byIdCalls.size)
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T3 session failure after canonical GET completion fails closed`() = runTest {
        val gate = CompletableDeferred<Result<TripSnapshot?>>()
        val repo = RecordingTripRepository().apply {
            byIdHandler = { gate.await() }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))
        val router = coordinator(sessions, repo)

        val pending = async { router.resolve(validPayload()) }
        runCurrent()
        assertEquals(listOf("trip-1"), repo.byIdCalls)

        sessions.failure = IllegalStateException("raw-auth-secret")
        gate.complete(Result.success(tripSnapshot("trip-1")))

        val decision = pending.await()
        assertEquals(
            NotificationRouteDecision.Unavailable(NotificationRouteUnavailableReason.SESSION_UNAVAILABLE),
            decision
        )
        assertFalse(decision.toString().contains("raw-auth-secret"))
        assertEquals(2, sessions.calls)
        assertEquals(1, repo.byIdCalls.size)
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T4 cancellation while canonical GET is suspended propagates`() = runTest {
        val gate = CompletableDeferred<Result<TripSnapshot?>>()
        val repo = RecordingTripRepository().apply {
            byIdHandler = { gate.await() }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))
        val router = coordinator(sessions, repo)
        var decision: NotificationRouteDecision? = null

        val job = launch { decision = router.resolve(validPayload()) }
        runCurrent()
        assertEquals(listOf("trip-1"), repo.byIdCalls)

        job.cancelAndJoin()
        gate.complete(Result.success(tripSnapshot("trip-1")))
        runCurrent()

        assertTrue(job.isCancelled)
        assertNull(decision)
        assertEquals(1, sessions.calls)
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T4b cancellation carried by canonical result propagates`() = runTest {
        val repo = RecordingTripRepository().apply {
            byIdHandler = { Result.failure(CancellationException("cancelled")) }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))

        val thrown = runCatching {
            coordinator(sessions, repo).resolve(validPayload())
        }.exceptionOrNull()

        assertTrue(thrown is CancellationException)
        assertEquals(1, sessions.calls)
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T5 overlapping signals keep independent canonical resource identity`() = runTest {
        val gateA = CompletableDeferred<Result<TripSnapshot?>>()
        val gateB = CompletableDeferred<Result<TripSnapshot?>>()
        val repo = RecordingTripRepository().apply {
            byIdHandler = { id ->
                when (id) {
                    "trip-a" -> gateA.await()
                    "trip-b" -> gateB.await()
                    else -> error("unexpected resourceId=$id")
                }
            }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))
        val router = coordinator(sessions, repo)

        val first = async { router.resolve(validPayload(resourceId = "trip-a")) }
        val second = async { router.resolve(validPayload(resourceId = "trip-b")) }
        runCurrent()
        assertEquals(setOf("trip-a", "trip-b"), repo.byIdCalls.toSet())

        gateB.complete(Result.success(tripSnapshot("trip-b")))
        runCurrent()
        gateA.complete(Result.success(tripSnapshot("trip-a")))

        assertEquals(
            NotificationRouteDecision.Navigate(RiderTrip("trip-a")),
            first.await()
        )
        assertEquals(
            NotificationRouteDecision.Navigate(RiderTrip("trip-b")),
            second.await()
        )
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T6 late older canonical read stays bound to its own resource`() = runTest {
        val olderGate = CompletableDeferred<Result<TripSnapshot?>>()
        val newerGate = CompletableDeferred<Result<TripSnapshot?>>()
        val repo = RecordingTripRepository().apply {
            byIdHandler = { id ->
                when (id) {
                    "trip-old" -> olderGate.await()
                    "trip-new" -> newerGate.await()
                    else -> error("unexpected resourceId=$id")
                }
            }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))
        val router = coordinator(sessions, repo)

        val older = async { router.resolve(validPayload(resourceId = "trip-old")) }
        val newer = async { router.resolve(validPayload(resourceId = "trip-new")) }
        runCurrent()

        newerGate.complete(
            Result.success(tripSnapshot("trip-new", state = "MATCHING", statusVersion = 2L))
        )
        runCurrent()
        olderGate.complete(
            Result.success(tripSnapshot("trip-old", state = "COMPLETED", statusVersion = 9L))
        )

        val olderDecision = older.await()
        val newerDecision = newer.await()
        assertEquals(
            NotificationRouteDecision.Navigate(RiderTrip("trip-old")),
            olderDecision
        )
        assertEquals(
            NotificationRouteDecision.Navigate(RiderTrip("trip-new")),
            newerDecision
        )
        assertFalse(olderDecision.toString().contains("COMPLETED"))
        assertFalse(newerDecision.toString().contains("MATCHING"))
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T7 default empty contract ignores valid rider hint before repository access`() = runTest {
        val repo = RecordingTripRepository()
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))
        val router = NotificationRouteCoordinator(
            sessionProvider = sessions,
            tripRepository = repo
        )

        val decision = router.resolve(validPayload())

        assertEquals(
            NotificationRouteDecision.Ignored(NotificationRouteIgnoredReason.UNSUPPORTED_SIGNAL),
            decision
        )
        assertEquals(1, sessions.calls)
        assertTrue(repo.byIdCalls.isEmpty())
        assertEquals(0, repo.commandCalls)
    }

    @Test
    fun `T8 typed canonical failures never navigate or expose raw errors`() = runTest {
        val cases = listOf(
            AppError.Auth("auth-secret") to
                NotificationRouteUnavailableReason.CANONICAL_RESOURCE_UNAUTHORIZED,
            AppError.Permission("permission-secret") to
                NotificationRouteUnavailableReason.CANONICAL_RESOURCE_UNAUTHORIZED,
            AppError.UnknownOutcome("unknown-secret") to
                NotificationRouteUnavailableReason.CANONICAL_RESOURCE_UNAVAILABLE,
            AppError.Transient("transient-secret") to
                NotificationRouteUnavailableReason.CANONICAL_RESOURCE_UNAVAILABLE,
            AppError.Conflict("conflict-secret") to
                NotificationRouteUnavailableReason.CANONICAL_RESOURCE_UNAVAILABLE,
            AppError.NetworkUnavailable() to
                NotificationRouteUnavailableReason.CANONICAL_RESOURCE_UNAVAILABLE
        )

        for ((error, expectedReason) in cases) {
            val repo = RecordingTripRepository().apply {
                byIdHandler = { Result.failure(AppErrorException(error)) }
            }
            val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))

            val decision = coordinator(sessions, repo).resolve(validPayload())

            assertEquals(
                "error=$error",
                NotificationRouteDecision.Unavailable(expectedReason),
                decision
            )
            assertFalse(decision.toString().contains(error.message))
            assertEquals(1, sessions.calls)
            assertEquals(0, repo.commandCalls)
        }

        val repo = RecordingTripRepository().apply {
            byIdHandler = { throw IllegalStateException("raw-untyped-secret") }
        }
        val sessions = FakeSessionProvider(SessionState.Authenticated(UserRole.RIDER))

        val decision = coordinator(sessions, repo).resolve(validPayload())

        assertEquals(
            NotificationRouteDecision.Unavailable(
                NotificationRouteUnavailableReason.CANONICAL_RESOURCE_UNAVAILABLE
            ),
            decision
        )
        assertFalse(decision.toString().contains("raw-untyped-secret"))
        assertEquals(1, sessions.calls)
        assertEquals(0, repo.commandCalls)
    }
}
