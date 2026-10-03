package dev.ridehailing.mobile.data.auth

import dev.ridehailing.mobile.domain.auth.SessionState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultAuthRepositoryTest {

    @Test
    fun `default auth repository fails closed to unauthenticated session state`() = runTest {
        val repository = DefaultAuthRepository()
        val sessionState = repository.getSessionState()

        assertTrue(
            "Session state must be Unauthenticated while wire contract is pending",
            sessionState is SessionState.Unauthenticated
        )
    }

    @Test
    fun `login returns failure result with truthful service unavailable message`() = runTest {
        val repository = DefaultAuthRepository()
        val result = repository.login("user-123")

        assertTrue(result.isFailure)
        val exception = result.exceptionOrNull()
        assertTrue(exception?.message?.contains("unavailable") == true)
    }

    @Test
    fun `logout clears session in storage`() = runTest {
        var clearCalled = false
        val mockStorage = object : SessionStorage {
            override suspend fun hasSession(): Boolean = false
            override suspend fun clearSession() {
                clearCalled = true
            }
        }

        val repository = DefaultAuthRepository(mockStorage)
        repository.logout()

        assertTrue("logout must call clearSession", clearCalled)
    }
}
