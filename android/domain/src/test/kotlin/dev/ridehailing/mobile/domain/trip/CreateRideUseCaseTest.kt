package dev.ridehailing.mobile.domain.trip

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.domain.map.GeoPoint
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Use-case proofs for the A-W04 CreateRide scenario matrix (docs/05A §8.3, A-W04-M01/M02).
 * A scripted fake repository stands in for Retrofit/HTTP; the key lifecycle, reconciliation
 * decisions and fail-closed behavior under test live entirely in [CreateRideUseCase].
 */
class CreateRideUseCaseTest {

    private val pickup = GeoPoint(10.772, 106.698)
    private val dropoff = GeoPoint(10.818, 106.652)

    private fun snapshot(
        tripId: String = "trip-1",
        state: String = "MATCHING",
        fareAmountMinor: Long = 185000L
    ) = TripSnapshot(
        tripId = tripId,
        state = state,
        statusVersion = 1L,
        pickup = pickup,
        dropoff = dropoff,
        fareAmountMinor = fareAmountMinor,
        fareCurrency = "VND",
        matchingRound = 0,
        createdAt = "2026-10-05T09:00:00Z",
        lastUpdatedAt = "2026-10-05T09:00:00Z"
    )

    private class FakeTripRepository(
        val createOutcomes: ArrayDeque<Result<TripSnapshot>> = ArrayDeque(),
        val activeOutcomes: ArrayDeque<Result<TripSnapshot?>> = ArrayDeque()
    ) : TripRepository {
        val createKeys = mutableListOf<String>()
        var createCalls = 0
        var activeCalls = 0

        override suspend fun getActiveTrip(): Result<TripSnapshot?> {
            activeCalls++
            return activeOutcomes.removeFirstOrNull() ?: Result.success(null)
        }

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.success(null)

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> {
            createCalls++
            createKeys.add(idempotencyKey)
            return createOutcomes.removeFirstOrNull()
                ?: Result.failure(AppErrorException(AppError.Validation("No scripted outcome.")))
        }
    }

    private fun timeoutFailure() = Result.failure<TripSnapshot>(
        AppErrorException(
            AppError.UnknownOutcome(
                message = "Command timed out while executing.",
                retryDirective = RetryDirective.RECONCILE_EXISTING
            )
        )
    )

    private fun networkFailure() = Result.failure<TripSnapshot>(
        AppErrorException(AppError.NetworkUnavailable())
    )

    @Test
    fun `valid submit posts once and resolves Created`() = runTest {
        val repo = FakeTripRepository(createOutcomes = ArrayDeque(listOf(Result.success(snapshot()))))
        val useCase = CreateRideUseCase(repo, keyGenerator = { "key-1" })

        val decision = useCase.submit(pickup, dropoff)

        assertTrue(decision is CreateRideDecision.Created)
        assertEquals("trip-1", (decision as CreateRideDecision.Created).snapshot.tripId)
        assertEquals(listOf("key-1"), repo.createKeys)
        assertFalse(useCase.hasPendingSubmit())
    }

    @Test
    fun `key is generated exactly once per logical submit including internal re-attempt`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(
                listOf(timeoutFailure(), Result.success(snapshot(tripId = "trip-reattempted")))
            ),
            activeOutcomes = ArrayDeque(listOf(Result.success(null)))
        )
        var generated = 0
        val useCase = CreateRideUseCase(repo, keyGenerator = { "key-${++generated}" })

        // One logical submit internally performs POST, reconcile-GET, same-key re-POST.
        val decision = useCase.submit(pickup, dropoff)

        assertTrue(decision is CreateRideDecision.Created)
        assertEquals(1, generated)
        assertEquals(listOf("key-1", "key-1"), repo.createKeys)
        assertEquals(1, repo.activeCalls)
    }

    @Test
    fun `submit while unresolved returns AlreadyInProgress without new key`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(listOf(networkFailure()))
        )
        var generated = 0
        val useCase = CreateRideUseCase(repo, keyGenerator = { "key-${++generated}" })

        val first = useCase.submit(pickup, dropoff)
        assertTrue(first is CreateRideDecision.ReconciliationUnavailable)
        assertTrue(useCase.hasPendingSubmit())

        val second = useCase.submit(pickup, dropoff)
        assertTrue(second is CreateRideDecision.AlreadyInProgress)
        assertEquals(1, generated)
        assertEquals(1, repo.createCalls)
    }

    @Test
    fun `ambiguous POST with active found resolves Created with canonical snapshot`() = runTest {
        val canonical = snapshot(tripId = "trip-committed", fareAmountMinor = 190000L)
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(listOf(timeoutFailure())),
            activeOutcomes = ArrayDeque(listOf(Result.success(canonical)))
        )
        val useCase = CreateRideUseCase(repo, keyGenerator = { "key-ambiguous" })

        val decision = useCase.submit(pickup, dropoff)

        assertTrue(decision is CreateRideDecision.Created)
        val created = decision as CreateRideDecision.Created
        assertEquals("trip-committed", created.snapshot.tripId)
        assertEquals(190000L, created.snapshot.fareAmountMinor)
        assertEquals(1, repo.createCalls)
        assertEquals(1, repo.activeCalls)
        assertEquals(listOf("key-ambiguous"), repo.createKeys)
        assertFalse(useCase.hasPendingSubmit())
    }

    @Test
    fun `ambiguous POST with no active trip auto-retries once with the same key`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(
                listOf(timeoutFailure(), Result.success(snapshot(tripId = "trip-retry")))
            ),
            activeOutcomes = ArrayDeque(listOf(Result.success(null)))
        )
        val useCase = CreateRideUseCase(repo, keyGenerator = { "key-stable" })

        val decision = useCase.submit(pickup, dropoff)

        assertTrue(decision is CreateRideDecision.Created)
        assertEquals("trip-retry", (decision as CreateRideDecision.Created).snapshot.tripId)
        // Both POSTs carry the identical logical-submit identity.
        assertEquals(listOf("key-stable", "key-stable"), repo.createKeys)
        assertFalse(useCase.hasPendingSubmit())
    }

    @Test
    fun `repeat ambiguous outcome with no active trip retains pending for explicit retry`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(listOf(timeoutFailure(), timeoutFailure())),
            activeOutcomes = ArrayDeque(listOf(Result.success(null), Result.success(null)))
        )
        var generated = 0
        val useCase = CreateRideUseCase(repo, keyGenerator = { "key-${++generated}" })

        val decision = useCase.submit(pickup, dropoff)

        // Bounded: one automatic same-key re-POST, then stop and wait for the user.
        assertTrue(decision is CreateRideDecision.AwaitingConfirm)
        assertEquals(1, generated)
        assertEquals(listOf("key-1", "key-1"), repo.createKeys)
        assertTrue(useCase.hasPendingSubmit())

        // Explicit user retry resumes under the same key; no automatic re-POST this time.
        repo.createOutcomes.add(Result.success(snapshot(tripId = "trip-explicit")))
        repo.activeOutcomes.add(Result.success(null))
        val retry = useCase.retryPending()
        assertTrue(retry is CreateRideDecision.Created)
        assertEquals("trip-explicit", (retry as CreateRideDecision.Created).snapshot.tripId)
        assertEquals(1, generated)
        assertEquals(listOf("key-1", "key-1", "key-1"), repo.createKeys)
    }

    @Test
    fun `transient same-command failure on POST reconciles before reusing the key`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(
                listOf(
                    Result.failure(
                        AppErrorException(
                            AppError.Transient(
                                message = "Server temporarily unavailable (503).",
                                retryDirective = RetryDirective.RETRY_SAME_COMMAND
                            )
                        )
                    ),
                    Result.success(snapshot(tripId = "trip-after-503"))
                )
            ),
            activeOutcomes = ArrayDeque(listOf(Result.success(null)))
        )
        val useCase = CreateRideUseCase(repo, keyGenerator = { "key-503" })

        val decision = useCase.submit(pickup, dropoff)

        assertTrue(decision is CreateRideDecision.Created)
        assertEquals("trip-after-503", (decision as CreateRideDecision.Created).snapshot.tripId)
        assertEquals(listOf("key-503", "key-503"), repo.createKeys)
    }

    @Test
    fun `active lookup unavailable retains pending without fabricating a trip`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(listOf(timeoutFailure())),
            activeOutcomes = ArrayDeque(listOf(networkFailure()))
        )
        val useCase = CreateRideUseCase(repo, keyGenerator = { "key-offline" })

        val decision = useCase.submit(pickup, dropoff)

        assertTrue(decision is CreateRideDecision.ReconciliationUnavailable)
        assertTrue(useCase.hasPendingSubmit())
        assertEquals(1, repo.createCalls)
    }

    @Test
    fun `validation failure rejects without retry and releases pending`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(
                listOf(
                    Result.failure(
                        AppErrorException(AppError.Validation("Pickup and dropoff are required."))
                    )
                )
            )
        )
        var generated = 0
        val useCase = CreateRideUseCase(repo, keyGenerator = { "key-${++generated}" })

        val decision = useCase.submit(pickup, dropoff)

        assertTrue(decision is CreateRideDecision.Rejected)
        assertTrue((decision as CreateRideDecision.Rejected).error is AppError.Validation)
        assertFalse(useCase.hasPendingSubmit())
        // A genuinely new intent afterwards mints a fresh key.
        repo.createOutcomes.add(Result.success(snapshot()))
        useCase.submit(pickup, dropoff)
        assertEquals(2, generated)
        assertEquals(listOf("key-1", "key-2"), repo.createKeys)
    }

    @Test
    fun `new key is minted only for a genuinely new submit after resolution`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(
                listOf(Result.success(snapshot(tripId = "t1")), Result.success(snapshot(tripId = "t2")))
            )
        )
        var generated = 0
        val useCase = CreateRideUseCase(repo, keyGenerator = { "key-${++generated}" })

        useCase.submit(pickup, dropoff)
        useCase.submit(pickup, dropoff)

        assertEquals(listOf("key-1", "key-2"), repo.createKeys)
    }

    @Test
    fun `active-trip conflict reconciles to the canonical existing trip`() = runTest {
        val existing = snapshot(tripId = "trip-existing")
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(
                listOf(
                    Result.failure(
                        AppErrorException(
                            AppError.Conflict(
                                message = "The Rider already has an active Trip.",
                                resourceId = "trip-existing",
                                retryDirective = RetryDirective.REFRESH_RESOURCE
                            )
                        )
                    )
                )
            ),
            activeOutcomes = ArrayDeque(listOf(Result.success(existing)))
        )
        val useCase = CreateRideUseCase(repo, keyGenerator = { "key-conflict" })

        val decision = useCase.submit(pickup, dropoff)

        assertTrue(decision is CreateRideDecision.Created)
        assertEquals("trip-existing", (decision as CreateRideDecision.Created).snapshot.tripId)
        assertFalse(useCase.hasPendingSubmit())
    }

    @Test
    fun `idempotency conflict fails closed without a new key`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(
                listOf(
                    Result.failure(
                        AppErrorException(
                            AppError.Conflict(
                                message = "The Idempotency-Key was already used with a different request.",
                                resourceId = "trip-other",
                                retryDirective = RetryDirective.DO_NOT_RETRY
                            )
                        )
                    )
                )
            )
        )
        var generated = 0
        val useCase = CreateRideUseCase(repo, keyGenerator = { "key-${++generated}" })

        val decision = useCase.submit(pickup, dropoff)

        assertTrue(decision is CreateRideDecision.Rejected)
        assertEquals(1, generated)
        assertEquals(1, repo.createCalls)
        assertEquals(0, repo.activeCalls)
        assertFalse(useCase.hasPendingSubmit())
    }

    @Test
    fun `auth failure rejects and delegates without fabricating credentials`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(
                listOf(Result.failure(AppErrorException(AppError.Auth("Authentication is required."))))
            )
        )
        val useCase = CreateRideUseCase(repo, keyGenerator = { "key-auth" })

        val decision = useCase.submit(pickup, dropoff)

        assertTrue(decision is CreateRideDecision.Rejected)
        assertTrue((decision as CreateRideDecision.Rejected).error is AppError.Auth)
        assertFalse(useCase.hasPendingSubmit())
    }

    @Test
    fun `retry with no pending operation sends nothing`() = runTest {
        val repo = FakeTripRepository()
        val useCase = CreateRideUseCase(repo)

        assertTrue(useCase.retryPending() is CreateRideDecision.NoPendingOperation)
        assertEquals(0, repo.createCalls)
    }

    @Test
    fun `fresh instance holds no pending submit after process restart`() = runTest {
        val repo = FakeTripRepository()
        // A recreated use case (cold start) must not resume an unproven local command.
        val restarted = CreateRideUseCase(repo)

        assertFalse(restarted.hasPendingSubmit())
        assertTrue(restarted.retryPending() is CreateRideDecision.NoPendingOperation)
        assertEquals(0, repo.createCalls)
    }
}
