package dev.ridehailing.mobile.data.driver.offer

import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FixtureDriverOfferRepositoryTest {

    @Test
    fun `default initial state returns null for no current offer`() = runTest {
        val repository = FixtureDriverOfferRepository()
        val result = repository.getCurrentOffer()

        assertTrue("Query should succeed", result.isSuccess)
        assertNull("Default should have no current offer", result.getOrNull())
    }

    @Test
    fun `setting simulated offer returns current offer`() = runTest {
        val repository = FixtureDriverOfferRepository()
        val expectedOffer = DriverOfferRef(tripId = "trip-test-456")
        repository.setSimulatedOffer(expectedOffer)

        val result = repository.getCurrentOffer()

        assertTrue(result.isSuccess)
        assertEquals(expectedOffer, result.getOrNull())
    }

    @Test
    fun `clearing simulated offer returns null`() = runTest {
        val repository = FixtureDriverOfferRepository(initialOffer = DriverOfferRef("trip-initial"))
        repository.setSimulatedOffer(null)

        val result = repository.getCurrentOffer()

        assertTrue(result.isSuccess)
        assertNull(result.getOrNull())
    }

    @Test
    fun `simulated failure returns failure result`() = runTest {
        val repository = FixtureDriverOfferRepository(initialOffer = DriverOfferRef("trip-123"))
        repository.simulateFailure(true)

        val result = repository.getCurrentOffer()

        assertTrue("Should return failure when simulatedFailure is true", result.isFailure)
        assertEquals("Simulated fixture failure.", result.exceptionOrNull()?.message)
    }
}
