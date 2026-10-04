package dev.ridehailing.mobile

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.di.DataModule
import dev.ridehailing.mobile.data.trip.FixtureTripRepository
import dev.ridehailing.mobile.data.trip.RealTripRepository
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.SessionProvider
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppContainerWiringTest {

    @Test
    fun `debug build with useFixtures true binds FixtureTripRepository`() {
        val config = TransportConfig(
            isDebug = true,
            useFixtures = true
        )
        val repository = DataModule.createTripRepository(config)
        assertTrue(
            "Debug build with useFixtures=true should bind FixtureTripRepository",
            repository is FixtureTripRepository
        )
    }

    @Test
    fun `debug build with useFixtures false binds RealTripRepository`() {
        val config = TransportConfig(
            gatewayBaseUrl = "http://10.0.2.2:8080/",
            isDebug = true,
            useFixtures = false
        )
        val repository = DataModule.createTripRepository(config)
        assertTrue(
            "Debug build with useFixtures=false should bind RealTripRepository",
            repository is RealTripRepository
        )
    }

    @Test
    fun `release build NEVER binds FixtureTripRepository even if useFixtures is true`() {
        // Enforces ARCH-RH-004 / D-W03-06: release builds must never accidentally ship with fixtures
        val config = TransportConfig(
            gatewayBaseUrl = "http://10.0.2.2:8080/",
            isDebug = false,
            useFixtures = true
        )
        val repository = DataModule.createTripRepository(config)
        assertTrue(
            "Release builds must strictly bind RealTripRepository and ignore useFixtures=true",
            repository is RealTripRepository
        )
    }

    @Test
    fun `auth repository provides fail-closed session contract`() = kotlinx.coroutines.test.runTest {
        val authRepo = DataModule.createAuthRepository()
        assertNotNull(authRepo)
        val sessionState = authRepo.getSessionState()
        assertTrue(
            "Auth repository must fail closed to Unauthenticated",
            sessionState is dev.ridehailing.mobile.domain.auth.SessionState.Unauthenticated
        )
    }
}
