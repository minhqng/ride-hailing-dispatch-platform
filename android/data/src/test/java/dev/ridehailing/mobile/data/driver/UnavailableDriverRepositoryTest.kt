package dev.ridehailing.mobile.data.driver

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnavailableDriverRepositoryTest {

    private val repository = UnavailableDriverRepository()

    @Test
    fun `getDriverState fails closed without fabricating server states`() = runTest {
        val result = repository.getDriverState()
        assertTrue("getDriverState must fail closed", result.isFailure)
        val exception = result.exceptionOrNull()
        assertNotNull(exception)
        assertTrue(
            "Message must indicate disconnected dispatch service",
            exception?.message?.contains("Driver dispatch service is disconnected") == true
        )
    }

    @Test
    fun `goOnline fails closed without simulating server transition`() = runTest {
        val result = repository.goOnline()
        assertTrue("goOnline must fail closed", result.isFailure)
        val exception = result.exceptionOrNull()
        assertNotNull(exception)
        assertTrue(
            "Message must indicate service unavailable",
            exception?.message?.contains("Driver service is currently unavailable") == true
        )
    }

    @Test
    fun `goOffline fails closed without simulating server transition`() = runTest {
        val result = repository.goOffline()
        assertTrue("goOffline must fail closed", result.isFailure)
        val exception = result.exceptionOrNull()
        assertNotNull(exception)
        assertTrue(
            "Message must indicate service unavailable",
            exception?.message?.contains("Driver service is currently unavailable") == true
        )
    }
}
