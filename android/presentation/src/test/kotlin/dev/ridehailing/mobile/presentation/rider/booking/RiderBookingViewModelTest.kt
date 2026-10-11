package dev.ridehailing.mobile.presentation.rider.booking

import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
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
 * State-holder proofs for the A-W04 Rider booking state machine (A-W04-M02, §48).
 * Scripted fake ports stand in for Retrofit/DataStore; key lifecycle, gating and
 * state transitions under test live in [RiderBookingViewModel] + [dev.ridehailing.mobile.domain.trip.CreateRideUseCase].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RiderBookingViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val pickup = GeoPoint(10.772, 106.698)
    private val dropoff = GeoPoint(10.818, 106.652)

    private fun snapshot(
        tripId: String = "trip-vm-1",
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

        override suspend fun getActiveTrip(): Result<TripSnapshot?> {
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

    private class FakeRecoveryPreferencesRepository : RecoveryPreferencesRepository {
        val tripIdFlow = MutableStateFlow<String?>(null)
        val writtenTripIds = mutableListOf<String?>()

        override val activeTripId: Flow<String?> = tripIdFlow
        override val lastRole: Flow<String?> = MutableStateFlow(null)
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)

        override suspend fun setActiveTripId(tripId: String?) {
            writtenTripIds.add(tripId)
            tripIdFlow.value = tripId
        }

        override suspend fun setLastRole(role: String?) {}
        override suspend fun setSafeUiPreference(preference: String?) {}
        override suspend fun clearActiveTripId() {
            tripIdFlow.value = null
        }

        override suspend fun clearAll() {
            tripIdFlow.value = null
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

    private fun fillValidInput(viewModel: RiderBookingViewModel) {
        viewModel.onAction(RiderBookingUiAction.PickupLatitudeChanged("10.772"))
        viewModel.onAction(RiderBookingUiAction.PickupLongitudeChanged("106.698"))
        viewModel.onAction(RiderBookingUiAction.DropoffLatitudeChanged("10.818"))
        viewModel.onAction(RiderBookingUiAction.DropoffLongitudeChanged("106.652"))
    }

    private fun viewModel(
        repo: FakeTripRepository,
        recovery: FakeRecoveryPreferencesRepository = FakeRecoveryPreferencesRepository(),
        keys: MutableList<String> = mutableListOf()
    ): RiderBookingViewModel {
        var generated = 0
        return RiderBookingViewModel(repo, recovery) { "vm-key-${++generated}".also { keys.add(it) } }
    }

    @Test
    fun `valid submit transitions to Created with canonical snapshot and persists marker`() = runTest {
        val repo = FakeTripRepository(createOutcomes = ArrayDeque(listOf(Result.success(snapshot()))))
        val recovery = FakeRecoveryPreferencesRepository()
        val vm = viewModel(repo, recovery)
        fillValidInput(vm)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is RiderBookingUiState.Created)
        val created = state as RiderBookingUiState.Created
        assertEquals("trip-vm-1", created.tripId)
        assertEquals("MATCHING", created.tripState)
        assertEquals(1L, created.statusVersion)
        assertEquals(185000L, created.fareAmountMinor)
        assertEquals("VND", created.fareCurrency)
        assertEquals(listOf("trip-vm-1"), recovery.writtenTripIds)
    }

    @Test
    fun `double tap while submitting sends a single logical operation`() = runTest {
        val repo = FakeTripRepository(createOutcomes = ArrayDeque(listOf(Result.success(snapshot()))))
        val keys = mutableListOf<String>()
        val vm = viewModel(repo, keys = keys)
        fillValidInput(vm)

        // Two taps before the dispatcher runs: the synchronous gate drops the second.
        vm.onAction(RiderBookingUiAction.SubmitRide)
        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, repo.createCalls)
        assertEquals(1, keys.size)
        assertTrue(vm.uiState.value is RiderBookingUiState.Created)
    }

    @Test
    fun `ambiguous timeout reconciling to an active trip shows Created without a new key`() = runTest {
        val canonical = snapshot(tripId = "trip-committed", fareAmountMinor = 190000L)
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(listOf(timeoutFailure())),
            activeOutcomes = ArrayDeque(listOf(Result.success(canonical)))
        )
        val recovery = FakeRecoveryPreferencesRepository()
        val keys = mutableListOf<String>()
        val vm = viewModel(repo, recovery, keys)
        fillValidInput(vm)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is RiderBookingUiState.Created)
        assertEquals("trip-committed", (state as RiderBookingUiState.Created).tripId)
        assertEquals(190000L, state.fareAmountMinor)
        assertEquals(1, keys.size)
        assertEquals(listOf("trip-committed"), recovery.writtenTripIds)
    }

    @Test
    fun `ambiguous timeout with no active trip retries the same key automatically once`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(
                listOf(timeoutFailure(), Result.success(snapshot(tripId = "trip-retry")))
            ),
            activeOutcomes = ArrayDeque(listOf(Result.success(null)))
        )
        val keys = mutableListOf<String>()
        val vm = viewModel(repo, keys = keys)
        fillValidInput(vm)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value is RiderBookingUiState.Created)
        assertEquals(listOf("vm-key-1", "vm-key-1"), repo.createKeys)
        assertEquals(1, keys.size)
    }

    @Test
    fun `unreachable server on both legs retains pending and offers same-key retry`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(listOf(timeoutFailure())),
            activeOutcomes = ArrayDeque(
                listOf(Result.failure<TripSnapshot?>(AppErrorException(AppError.NetworkUnavailable())))
            )
        )
        val recovery = FakeRecoveryPreferencesRepository()
        val keys = mutableListOf<String>()
        val vm = viewModel(repo, recovery, keys)
        fillValidInput(vm)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is RiderBookingUiState.NetworkUnavailable)
        // No authoritative success: the recovery marker must stay untouched.
        assertTrue(recovery.writtenTripIds.isEmpty())
        assertNull(recovery.tripIdFlow.value)

        // Explicit retry resumes under the identical logical-submit identity.
        repo.createOutcomes.add(Result.success(snapshot(tripId = "trip-late")))
        vm.onAction(RiderBookingUiAction.RetryPending)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value is RiderBookingUiState.Created)
        assertEquals(1, keys.size)
        assertEquals(listOf("vm-key-1", "vm-key-1"), repo.createKeys)
        assertEquals(listOf("trip-late"), recovery.writtenTripIds)
    }

    @Test
    fun `retry while pending is dropped and configuration-equivalent retention holds one key`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(listOf(timeoutFailure())),
            activeOutcomes = ArrayDeque(
                listOf(Result.failure<TripSnapshot?>(AppErrorException(AppError.NetworkUnavailable())))
            )
        )
        val keys = mutableListOf<String>()
        val vm = viewModel(repo, keys = keys)
        fillValidInput(vm)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value is RiderBookingUiState.NetworkUnavailable)

        // The pending submit lives in the ViewModel-held use case (not a composable):
        // a repeated submit intent cannot fork a second key.
        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, keys.size)
        assertEquals(1, repo.createCalls)
        assertTrue(vm.uiState.value is RiderBookingUiState.NetworkUnavailable)
    }

    @Test
    fun `non-numeric input fails validation without minting a key`() = runTest {
        val repo = FakeTripRepository()
        val keys = mutableListOf<String>()
        val vm = viewModel(repo, keys = keys)
        vm.onAction(RiderBookingUiAction.PickupLatitudeChanged("not-a-number"))
        vm.onAction(RiderBookingUiAction.PickupLongitudeChanged("106.698"))
        vm.onAction(RiderBookingUiAction.DropoffLatitudeChanged("10.818"))
        vm.onAction(RiderBookingUiAction.DropoffLongitudeChanged("106.652"))

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value is RiderBookingUiState.ValidationError)
        assertTrue(keys.isEmpty())
        assertEquals(0, repo.createCalls)
    }

    @Test
    fun `out-of-range coordinates fail validation without network traffic`() = runTest {
        val repo = FakeTripRepository()
        val vm = viewModel(repo)
        vm.onAction(RiderBookingUiAction.PickupLatitudeChanged("91.0"))
        vm.onAction(RiderBookingUiAction.PickupLongitudeChanged("106.698"))
        vm.onAction(RiderBookingUiAction.DropoffLatitudeChanged("10.818"))
        vm.onAction(RiderBookingUiAction.DropoffLongitudeChanged("106.652"))

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value is RiderBookingUiState.ValidationError)
        assertEquals(0, repo.createCalls)
    }

    @Test
    fun `server validation error returns to editable form with inputs retained`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(
                listOf(
                    Result.failure(
                        AppErrorException(AppError.Validation("Pickup and dropoff are required."))
                    )
                )
            )
        )
        val recovery = FakeRecoveryPreferencesRepository()
        val vm = viewModel(repo, recovery)
        fillValidInput(vm)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is RiderBookingUiState.ValidationError)
        assertEquals("10.772", (state as RiderBookingUiState.ValidationError).input.pickupLatitude)
        assertTrue(recovery.writtenTripIds.isEmpty())

        vm.onAction(RiderBookingUiAction.DismissError)
        val editing = vm.uiState.value
        assertTrue(editing is RiderBookingUiState.Editing)
        assertEquals("10.772", (editing as RiderBookingUiState.Editing).input.pickupLatitude)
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
        val recovery = FakeRecoveryPreferencesRepository()
        val vm = viewModel(repo, recovery)
        fillValidInput(vm)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is RiderBookingUiState.Created)
        assertEquals("trip-existing", (state as RiderBookingUiState.Created).tripId)
        assertEquals(listOf("trip-existing"), recovery.writtenTripIds)
    }

    @Test
    fun `idempotency conflict fails closed with no retry and no marker write`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(
                listOf(
                    Result.failure(
                        AppErrorException(
                            AppError.Conflict(
                                message = "The Idempotency-Key was already used with a different request.",
                                retryDirective = RetryDirective.DO_NOT_RETRY
                            )
                        )
                    )
                )
            )
        )
        val recovery = FakeRecoveryPreferencesRepository()
        val keys = mutableListOf<String>()
        val vm = viewModel(repo, recovery, keys)
        fillValidInput(vm)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value is RiderBookingUiState.Failed)
        assertEquals(1, keys.size)
        assertEquals(1, repo.createCalls)
        assertTrue(recovery.writtenTripIds.isEmpty())
    }

    @Test
    fun `auth failure surfaces fail-closed without fabricating a session`() = runTest {
        val repo = FakeTripRepository(
            createOutcomes = ArrayDeque(
                listOf(Result.failure(AppErrorException(AppError.Auth("Authentication is required."))))
            )
        )
        val recovery = FakeRecoveryPreferencesRepository()
        val vm = viewModel(repo, recovery)
        fillValidInput(vm)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.uiState.value is RiderBookingUiState.Failed)
        assertTrue(recovery.writtenTripIds.isEmpty())
    }

    @Test
    fun `replayed canonical trip preserves fare version and state`() = runTest {
        val replayed = snapshot(tripId = "trip-replay", state = "MATCHING", fareAmountMinor = 185000L)
        val repo = FakeTripRepository(createOutcomes = ArrayDeque(listOf(Result.success(replayed))))
        val vm = viewModel(repo)
        fillValidInput(vm)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is RiderBookingUiState.Created)
        val created = state as RiderBookingUiState.Created
        assertEquals("trip-replay", created.tripId)
        assertEquals("MATCHING", created.tripState)
        assertEquals(185000L, created.fareAmountMinor)
    }

    @Test
    fun `field edits from error states return to editing with submit enabled`() = runTest {
        val repo = FakeTripRepository()
        val vm = viewModel(repo)
        vm.onAction(RiderBookingUiAction.PickupLatitudeChanged("bad"))

        vm.onAction(RiderBookingUiAction.PickupLongitudeChanged("106.698"))
        vm.onAction(RiderBookingUiAction.DropoffLatitudeChanged("10.818"))
        vm.onAction(RiderBookingUiAction.DropoffLongitudeChanged("106.652"))
        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value is RiderBookingUiState.ValidationError)

        vm.onAction(RiderBookingUiAction.PickupLatitudeChanged("10.772"))
        val editing = vm.uiState.value
        assertTrue(editing is RiderBookingUiState.Editing)
        assertTrue((editing as RiderBookingUiState.Editing).canSubmit)
    }

    @Test
    fun `standalone shell without repository renders editing with submit disabled`() = runTest {
        val vm = RiderBookingViewModel(null, null)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = vm.uiState.value
        assertTrue(state is RiderBookingUiState.Editing)
        assertFalse((state as RiderBookingUiState.Editing).canSubmit)

        vm.onAction(RiderBookingUiAction.SubmitRide)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.uiState.value is RiderBookingUiState.Editing)
    }
}
