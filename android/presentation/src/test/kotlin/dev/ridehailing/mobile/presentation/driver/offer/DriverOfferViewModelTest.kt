package dev.ridehailing.mobile.presentation.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverOfferViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private class FakeDriverOfferRepository : DriverOfferRepository {
        var queryResult: Result<DriverOfferRef?> = Result.failure(IllegalStateException("No query result configured"))
        val callLog = mutableListOf<String>()
        var delayFlow: CompletableDeferred<Unit>? = null

        override suspend fun getCurrentOffer(): Result<DriverOfferRef?> {
            callLog.add("getCurrentOffer")
            delayFlow?.await()
            return queryResult
        }
    }

    private lateinit var fakeRepository: FakeDriverOfferRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        fakeRepository = FakeDriverOfferRepository()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `initial query with DriverOfferRef transitions to OfferReady`() = runTest {
        val testOffer = DriverOfferRef(tripId = "trip-101")
        fakeRepository.queryResult = Result.success(testOffer)

        val viewModel = DriverOfferViewModel(fakeRepository)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is DriverOfferUiState.OfferReady)
        assertEquals(testOffer, (state as DriverOfferUiState.OfferReady).offer)
        assertEquals("trip-101", state.offer.tripId)
    }

    @Test
    fun `initial query with null transitions to NoCurrentOffer`() = runTest {
        fakeRepository.queryResult = Result.success(null)

        val viewModel = DriverOfferViewModel(fakeRepository)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(DriverOfferUiState.NoCurrentOffer, viewModel.uiState.value)
    }

    @Test
    fun `initial query failure transitions to Error and preserves message`() = runTest {
        fakeRepository.queryResult = Result.failure(Exception("Offer dispatch service unavailable"))

        val viewModel = DriverOfferViewModel(fakeRepository)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is DriverOfferUiState.Error)
        val error = state as DriverOfferUiState.Error
        // The Driver sees a stable category, never the transport's own text; the
        // failure itself is retained for diagnosis without being rendered.
        assertEquals("Không thể tải ưu đãi ngay bây giờ. Kiểm tra kết nối và thử lại.", error.message)
        assertEquals("Offer dispatch service unavailable", error.cause?.message)
        assertTrue(state.canRetry)
    }

    @Test
    fun `repository failure strictly never maps to NoCurrentOffer`() = runTest {
        fakeRepository.queryResult = Result.failure(IllegalStateException("Dispatch connection lost"))

        val viewModel = DriverOfferViewModel(fakeRepository)
        testDispatcher.scheduler.advanceUntilIdle()

        assertNotEquals(DriverOfferUiState.NoCurrentOffer, viewModel.uiState.value)
        assertTrue(viewModel.uiState.value is DriverOfferUiState.Error)
    }

    @Test
    fun `initial failure with null message uses default fallback message`() = runTest {
        fakeRepository.queryResult = Result.failure(Exception())

        val viewModel = DriverOfferViewModel(fakeRepository)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value as DriverOfferUiState.Error
        assertEquals("Không thể tải ưu đãi ngay bây giờ. Kiểm tra kết nối và thử lại.", state.message)
        assertTrue(state.canRetry)
    }

    @Test
    fun `refresh from OfferReady exposes Refreshing preserving previous offer while in flight`() = runTest {
        val initialOffer = DriverOfferRef(tripId = "trip-initial")
        fakeRepository.queryResult = Result.success(initialOffer)

        val viewModel = DriverOfferViewModel(fakeRepository)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(DriverOfferUiState.OfferReady(initialOffer), viewModel.uiState.value)

        val inFlightGate = CompletableDeferred<Unit>()
        fakeRepository.delayFlow = inFlightGate
        val updatedOffer = DriverOfferRef(tripId = "trip-updated")
        fakeRepository.queryResult = Result.success(updatedOffer)

        viewModel.refresh()
        testDispatcher.scheduler.runCurrent()

        val inFlightState = viewModel.uiState.value
        assertTrue(inFlightState is DriverOfferUiState.Refreshing)
        assertEquals(initialOffer, (inFlightState as DriverOfferUiState.Refreshing).previousOffer)

        inFlightGate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        val finalState = viewModel.uiState.value
        assertTrue(finalState is DriverOfferUiState.OfferReady)
        assertEquals(updatedOffer, (finalState as DriverOfferUiState.OfferReady).offer)
    }

    @Test
    fun `refresh from NoCurrentOffer exposes Refreshing with null previous offer while in flight`() = runTest {
        fakeRepository.queryResult = Result.success(null)

        val viewModel = DriverOfferViewModel(fakeRepository)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(DriverOfferUiState.NoCurrentOffer, viewModel.uiState.value)

        val inFlightGate = CompletableDeferred<Unit>()
        fakeRepository.delayFlow = inFlightGate
        fakeRepository.queryResult = Result.success(DriverOfferRef(tripId = "trip-new"))

        viewModel.refresh()
        testDispatcher.scheduler.runCurrent()

        val inFlightState = viewModel.uiState.value
        assertTrue(inFlightState is DriverOfferUiState.Refreshing)
        assertNull((inFlightState as DriverOfferUiState.Refreshing).previousOffer)

        inFlightGate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        val finalState = viewModel.uiState.value
        assertTrue(finalState is DriverOfferUiState.OfferReady)
        assertEquals("trip-new", (finalState as DriverOfferUiState.OfferReady).offer.tripId)
    }

    @Test
    fun `refresh from Error state exposes Refreshing with null previous offer`() = runTest {
        fakeRepository.queryResult = Result.failure(Exception("Initial failure"))

        val viewModel = DriverOfferViewModel(fakeRepository)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value is DriverOfferUiState.Error)

        val inFlightGate = CompletableDeferred<Unit>()
        fakeRepository.delayFlow = inFlightGate
        fakeRepository.queryResult = Result.success(DriverOfferRef(tripId = "trip-recovered"))

        viewModel.refresh()
        testDispatcher.scheduler.runCurrent()

        val inFlightState = viewModel.uiState.value
        assertTrue(inFlightState is DriverOfferUiState.Refreshing)
        assertNull((inFlightState as DriverOfferUiState.Refreshing).previousOffer)

        inFlightGate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        val finalState = viewModel.uiState.value
        assertTrue(finalState is DriverOfferUiState.OfferReady)
        assertEquals("trip-recovered", (finalState as DriverOfferUiState.OfferReady).offer.tripId)
    }

    @Test
    fun `refresh success with null updates state to NoCurrentOffer`() = runTest {
        fakeRepository.queryResult = Result.success(DriverOfferRef(tripId = "trip-active"))

        val viewModel = DriverOfferViewModel(fakeRepository)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value is DriverOfferUiState.OfferReady)

        fakeRepository.queryResult = Result.success(null)
        viewModel.refresh()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(DriverOfferUiState.NoCurrentOffer, viewModel.uiState.value)
    }

    @Test
    fun `refresh failure updates state to Error and preserves canRetry`() = runTest {
        fakeRepository.queryResult = Result.success(DriverOfferRef(tripId = "trip-active"))

        val viewModel = DriverOfferViewModel(fakeRepository)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value is DriverOfferUiState.OfferReady)

        fakeRepository.queryResult = Result.failure(Exception("Network timeout during refresh"))
        viewModel.refresh()
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is DriverOfferUiState.Error)
        val refreshError = state as DriverOfferUiState.Error
        assertEquals("Không thể tải ưu đãi ngay bây giờ. Kiểm tra kết nối và thử lại.", refreshError.message)
        assertEquals("Network timeout during refresh", refreshError.cause?.message)
        assertTrue(state.canRetry)
    }

    @Test
    fun `concurrent refresh calls while query is in flight are ignored`() = runTest {
        fakeRepository.queryResult = Result.success(DriverOfferRef(tripId = "trip-1"))

        val viewModel = DriverOfferViewModel(fakeRepository)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, fakeRepository.callLog.size)

        val inFlightGate = CompletableDeferred<Unit>()
        fakeRepository.delayFlow = inFlightGate

        viewModel.refresh()
        testDispatcher.scheduler.runCurrent()
        assertEquals(2, fakeRepository.callLog.size)

        // Concurrent refresh invocation while query is still in flight
        viewModel.refresh()
        testDispatcher.scheduler.runCurrent()
        // Second call was ignored deterministically
        assertEquals(2, fakeRepository.callLog.size)

        inFlightGate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `retry delegates to refresh and re-queries after failure`() = runTest {
        fakeRepository.queryResult = Result.failure(Exception("Service error"))

        val viewModel = DriverOfferViewModel(fakeRepository)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, fakeRepository.callLog.size)
        assertTrue(viewModel.uiState.value is DriverOfferUiState.Error)

        fakeRepository.queryResult = Result.success(DriverOfferRef(tripId = "trip-retried"))
        viewModel.retry()
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(2, fakeRepository.callLog.size)
        val state = viewModel.uiState.value
        assertTrue(state is DriverOfferUiState.OfferReady)
        assertEquals("trip-retried", (state as DriverOfferUiState.OfferReady).offer.tripId)
    }
}
