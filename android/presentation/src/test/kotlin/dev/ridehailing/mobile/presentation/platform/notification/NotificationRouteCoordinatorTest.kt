package dev.ridehailing.mobile.presentation.platform.notification

import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.presentation.navigation.RiderTrip
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-W08-05/D-W08-06 behavioral tests for the signal-only routing foundation.
 *
 * Every case asserts the same safety properties: no business command, no
 * fabricated assignment/state, no false authorization and no cross-account
 * reuse of a previous decision.
 */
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
}
