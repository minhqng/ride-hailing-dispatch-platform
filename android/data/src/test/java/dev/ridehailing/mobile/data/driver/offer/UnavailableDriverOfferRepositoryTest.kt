package dev.ridehailing.mobile.data.driver.offer

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnavailableDriverOfferRepositoryTest {

    @Test
    fun `getCurrentOffer fails closed with descriptive exception`() = runTest {
        val repository = UnavailableDriverOfferRepository()
        val result = repository.getCurrentOffer()

        assertTrue("getCurrentOffer must fail closed", result.isFailure)
        assertFalse("getCurrentOffer must not return success", result.isSuccess)
        assertEquals(
            "Driver offer service is unavailable. Dispatch offers cannot be queried.",
            result.exceptionOrNull()?.message
        )
    }

    @Test
    fun `custom message is preserved in failure result`() = runTest {
        val customMsg = "Custom unavailable reason"
        val repository = UnavailableDriverOfferRepository(customMsg)
        val result = repository.getCurrentOffer()

        assertTrue(result.isFailure)
        assertEquals(customMsg, result.exceptionOrNull()?.message)
    }
}
