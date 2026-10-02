package dev.ridehailing.mobile.presentation.navigation

import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import org.junit.Assert.assertEquals
import org.junit.Test

class RootDestinationResolverTest {

    @Test
    fun `unauthenticated session resolves to AuthGraph`() {
        val destination = RootDestinationResolver.resolve(SessionState.Unauthenticated)
        assertEquals(AuthGraph, destination)
    }

    @Test
    fun `authenticated rider session resolves to RiderGraph`() {
        val destination = RootDestinationResolver.resolve(SessionState.Authenticated(UserRole.RIDER))
        assertEquals(RiderGraph, destination)
    }

    @Test
    fun `authenticated driver session resolves to DriverGraph`() {
        val destination = RootDestinationResolver.resolve(SessionState.Authenticated(UserRole.DRIVER))
        assertEquals(DriverGraph, destination)
    }
}
