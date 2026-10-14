package dev.ridehailing.mobile.presentation.driver.offer

import androidx.lifecycle.ViewModelProvider
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverOfferViewModelFactoryTest {

    private val testDispatcher = StandardTestDispatcher()

    private class FakeOfferRepository(
        var result: Result<DriverOfferRef?> = Result.success(null)
    ) : DriverOfferRepository {
        override suspend fun getCurrentOffer(): Result<DriverOfferRef?> = result
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `provideFactory creates ViewModel bound to supplied repository`() = runTest {
        val expected = DriverOfferRef(tripId = "trip-factory-1")
        val repo = FakeOfferRepository(Result.success(expected))
        val factory: ViewModelProvider.Factory = DriverOfferViewModel.provideFactory(repo)

        val viewModel = factory.create(DriverOfferViewModel::class.java)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is DriverOfferUiState.OfferReady)
        assertTrue((state as DriverOfferUiState.OfferReady).offer.tripId == "trip-factory-1")
    }

    @Test
    fun `provideFactory preserves fail-closed Error when backend unmapped`() = runTest {
        val repo = FakeOfferRepository(
            Result.failure(Exception("Driver offer service is unavailable. Dispatch offers cannot be queried."))
        )
        val factory = DriverOfferViewModel.provideFactory(repo)

        val viewModel = factory.create(DriverOfferViewModel::class.java)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is DriverOfferUiState.Error)
    }
}
