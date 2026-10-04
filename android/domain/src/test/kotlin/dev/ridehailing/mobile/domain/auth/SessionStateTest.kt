package dev.ridehailing.mobile.domain.auth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionStateTest {

    @Test
    fun `unauthenticated session state has no role`() {
        val state: SessionState = SessionState.Unauthenticated
        assertTrue(state is SessionState.Unauthenticated)
    }

    @Test
    fun `authenticated session preserves authoritative role`() {
        val riderSession: SessionState = SessionState.Authenticated(UserRole.RIDER)
        val driverSession: SessionState = SessionState.Authenticated(UserRole.DRIVER)

        assertEquals(UserRole.RIDER, (riderSession as SessionState.Authenticated).role)
        assertEquals(UserRole.DRIVER, (driverSession as SessionState.Authenticated).role)
    }
}
