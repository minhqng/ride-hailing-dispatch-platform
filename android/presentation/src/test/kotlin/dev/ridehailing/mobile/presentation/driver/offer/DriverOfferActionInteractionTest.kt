package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.CurrentDriverOffer
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptAttempt
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptCommands
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContext
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContextRepository
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptResult
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptSession
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferActionResult
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferAuthority
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferQuery
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * Explicit Reject/Expire interaction coverage. Every action outcome comes from
 * the fake authority; the ViewModel must never infer expiry from its clock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DriverOfferActionInteractionTest {
    private val dispatcher = StandardTestDispatcher()
    private val session = DriverAcceptSession("driver", UUID.randomUUID().toString(), 1, 1)
    private val context = DriverAcceptContext(
        UUID.randomUUID().toString(), UUID.randomUUID().toString(), 2, 6, "flow", session
    )
    // Anchored to the moment the reply is observed so the offer window is
    // genuinely open: an Accept decision is now refused once the server's own
    // window has provably closed, and this fixture must not model a
    // long-expired reservation while asserting that Accept stays available.
    private val observedAt = Instant.now()
    private val deadline = observedAt.plusSeconds(30)
    private val serverOffer = CurrentDriverOffer(
        context,
        deadline,
        serverTime = observedAt,
        observedAt = observedAt
    )
    private var repositoryOffer: DriverOfferRef? = DriverOfferRef(context.tripId)
    private var authorityQuery: DriverOfferQuery = DriverOfferQuery.Current(serverOffer)
    private var rejectResult: Result<DriverOfferActionResult> =
        Result.success(DriverOfferActionResult.Rejected)
    private var expireResult: Result<DriverOfferActionResult> =
        Result.success(DriverOfferActionResult.Expired)
    private var rejectCalls = 0
    private var expireCalls = 0
    private var acceptSubmits = 0

    private val authority = object : DriverOfferAuthority {
        override suspend fun currentOffer(): Result<DriverOfferQuery> =
            Result.success(authorityQuery)

        override suspend fun reject(offer: CurrentDriverOffer): Result<DriverOfferActionResult> {
            rejectCalls++
            assertEquals(serverOffer, offer)
            return rejectResult
        }

        override suspend fun expire(offer: CurrentDriverOffer): Result<DriverOfferActionResult> {
            expireCalls++
            assertEquals(serverOffer, offer)
            return expireResult
        }
    }

    private val commands = object : DriverAcceptCommands {
        override val dispatchCount = MutableStateFlow(0)
        override suspend fun submit(context: DriverAcceptContext): DriverAcceptResult {
            acceptSubmits++
            dispatchCount.value = acceptSubmits
            return DriverAcceptResult.Confirmed(DriverAcceptAttempt(UUID.randomUUID().toString(), context))
        }
        override suspend fun reconcile() = DriverAcceptResult.NoPendingOperation
        override suspend fun reconcileFor(context: DriverAcceptContext) = DriverAcceptResult.NoPendingOperation
        override suspend fun retryPending(context: DriverAcceptContext) = DriverAcceptResult.NoPendingOperation
        override fun addSessionInvalidationListener(listener: () -> Unit): () -> Unit = {}
    }

    private fun viewModel(authority: DriverOfferAuthority? = this.authority) =
        DriverOfferViewModel(
            driverOfferRepository = object : DriverOfferRepository {
                override suspend fun getCurrentOffer() = Result.success(repositoryOffer)
            },
            acceptCommands = commands,
            acceptContextRepository = DriverAcceptContextRepository { context },
            offerAuthority = authority
        )

    @Before fun setup() { Dispatchers.setMain(dispatcher) }
    @After fun teardown() { Dispatchers.resetMain() }

    @Test fun confirmedOfferEnablesRejectAndExpire() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(DriverOfferActionUiState.Available(serverOffer), vm.actionState.value)
        assertEquals(DriverAcceptUiState.Ready(context), vm.acceptState.value)
    }

    @Test fun rejectSuccessIsDistinctAndDoesNotSubmitAccept() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        vm.reject()
        advanceUntilIdle()

        assertEquals(DriverOfferActionUiState.Rejected, vm.actionState.value)
        assertEquals(1, rejectCalls)
        assertEquals(0, expireCalls)
        assertEquals(0, commands.dispatchCount.value)

        // Existing Accept remains user-owned and usable after a reject outcome.
        vm.accept()
        advanceUntilIdle()
        assertEquals(1, commands.dispatchCount.value)
        assertEquals(DriverOfferActionUiState.Rejected, vm.actionState.value)
    }

    @Test fun expireNotExpiredMapsToDistinctState() = runTest {
        expireResult = Result.success(DriverOfferActionResult.NotExpired)
        val vm = viewModel()
        advanceUntilIdle()

        vm.expire()
        advanceUntilIdle()

        assertEquals(DriverOfferActionUiState.NotExpired, vm.actionState.value)
        assertEquals(1, expireCalls)
        assertEquals(0, rejectCalls)
        assertEquals(0, commands.dispatchCount.value)
    }

    @Test fun expireSuccessMapsToExpired() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        vm.expire()
        advanceUntilIdle()

        assertEquals(DriverOfferActionUiState.Expired, vm.actionState.value)
        assertEquals(1, expireCalls)
    }

    @Test fun duplicateRejectAlreadyResolvedIsExplicit() = runTest {
        rejectResult = Result.success(DriverOfferActionResult.AlreadyResolved)
        val vm = viewModel()
        advanceUntilIdle()

        vm.reject()
        advanceUntilIdle()

        assertEquals(DriverOfferActionUiState.AlreadyResolved, vm.actionState.value)
    }

    @Test fun staleOfferMapsToStale() = runTest {
        rejectResult = Result.success(DriverOfferActionResult.Stale)
        val vm = viewModel()
        advanceUntilIdle()

        vm.reject()
        advanceUntilIdle()

        assertEquals(DriverOfferActionUiState.Stale, vm.actionState.value)
    }

    @Test fun sessionChangedMapsToSessionChanged() = runTest {
        expireResult = Result.success(DriverOfferActionResult.SessionChanged)
        val vm = viewModel()
        advanceUntilIdle()

        vm.expire()
        advanceUntilIdle()

        assertEquals(DriverOfferActionUiState.SessionChanged, vm.actionState.value)
    }

    @Test fun explicitUnavailableMapsToServerUnavailable() = runTest {
        rejectResult = Result.success(DriverOfferActionResult.Unavailable)
        val vm = viewModel()
        advanceUntilIdle()

        vm.reject()
        advanceUntilIdle()

        assertEquals(DriverOfferActionUiState.ServerUnavailable, vm.actionState.value)
        assertEquals(0, commands.dispatchCount.value)
    }

    @Test fun transportFailureMapsToServerUnavailable() = runTest {
        expireResult = Result.failure(IllegalStateException("network down"))
        val vm = viewModel()
        advanceUntilIdle()

        vm.expire()
        advanceUntilIdle()

        assertEquals(DriverOfferActionUiState.ServerUnavailable, vm.actionState.value)
    }

    @Test fun noAuthorityKeepsActionsUnavailableAndNoOps() = runTest {
        val vm = viewModel(authority = null)
        advanceUntilIdle()

        assertEquals(DriverOfferActionUiState.Unavailable, vm.actionState.value)

        vm.reject()
        vm.expire()
        advanceUntilIdle()

        assertEquals(DriverOfferActionUiState.Unavailable, vm.actionState.value)
        assertEquals(0, rejectCalls)
        assertEquals(0, expireCalls)
        assertEquals(0, commands.dispatchCount.value)
    }

    @Test fun authorityWithoutCurrentOfferDisablesActions() = runTest {
        authorityQuery = DriverOfferQuery.Expired
        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(DriverOfferActionUiState.Unavailable, vm.actionState.value)

        vm.expire()
        advanceUntilIdle()

        assertEquals(0, expireCalls)
        assertEquals(DriverOfferActionUiState.Unavailable, vm.actionState.value)
    }

    /**
     * The authority is now the single source of the offer identity, the
     * acceptance context AND the deadline, so the two ports can no longer
     * disagree about which trip is offered. This replaces the previous
     * `mismatchedServerTripDisablesActions`, which exercised the failure mode
     * that the one-reply projection makes structurally impossible.
     */
    @Test fun everySurfaceIsProjectedFromTheSameAuthoritativeReply() = runTest {
        val vm = viewModel()
        advanceUntilIdle()

        assertEquals(DriverOfferActionUiState.Available(serverOffer), vm.actionState.value)
        assertEquals(serverOffer.context.tripId, (vm.uiState.value as DriverOfferUiState.OfferReady).offer.tripId)
        assertEquals(DriverAcceptUiState.Ready(serverOffer.context), vm.acceptState.value)
    }

    @Test fun factoryPassesAuthorityToViewModel() = runTest {
        val factory = DriverOfferViewModel.provideFactory(
            driverOfferRepository = object : DriverOfferRepository {
                override suspend fun getCurrentOffer() = Result.success(DriverOfferRef(context.tripId))
            },
            offerAuthority = authority
        )
        val vm = factory.create(DriverOfferViewModel::class.java)
        advanceUntilIdle()

        assertEquals(DriverOfferActionUiState.Available(serverOffer), vm.actionState.value)
    }
}
