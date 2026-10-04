package dev.ridehailing.mobile.data.auth

import dev.ridehailing.mobile.domain.auth.SessionState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultSessionProviderTest {

    @Test
    fun `default session provider fails closed to unauthenticated`() = runBlocking {
        val provider = DefaultSessionProvider()
        val state = provider.getSessionState()
        assertTrue("W2 baseline must remain unauthenticated until real auth is delivered", state is SessionState.Unauthenticated)
    }
}
