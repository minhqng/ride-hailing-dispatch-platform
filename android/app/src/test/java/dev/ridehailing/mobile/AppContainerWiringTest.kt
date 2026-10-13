package dev.ridehailing.mobile

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.di.DataModule
import dev.ridehailing.mobile.data.driver.FixtureDriverRepository
import dev.ridehailing.mobile.data.driver.RealDriverRepository
import dev.ridehailing.mobile.data.location.FixtureDriverLocationUploader
import dev.ridehailing.mobile.data.location.RealDriverLocationUploader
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

    @Test
    fun `transportConfig constructor defaults to isDebug false for fail-closed security`() {
        val config = TransportConfig()
        org.junit.Assert.assertFalse(
            "TransportConfig must fail closed with isDebug == false by default",
            config.isDebug
        )
    }

    @Test
    fun `default TransportConfig binds RealTripRepository by default`() {
        val defaultConfig = TransportConfig()
        val repository = DataModule.createTripRepository(defaultConfig)
        assertTrue(
            "Default TransportConfig must strictly bind RealTripRepository without fixtures",
            repository is RealTripRepository
        )
    }

    @Test
    fun `custom TransportConfig preserves explicit isDebug setting`() {
        val debugConfig = TransportConfig(isDebug = true)
        assertTrue("Explicit isDebug=true must be preserved", debugConfig.isDebug)

        val releaseConfig = TransportConfig(isDebug = false)
        org.junit.Assert.assertFalse("Explicit isDebug=false must be preserved", releaseConfig.isDebug)
    }

    @Test
    fun `debug build with useFixtures true binds FixtureDriverRepository and FixtureDriverLocationUploader`() {
        val config = TransportConfig(
            isDebug = true,
            useFixtures = true
        )
        val driverRepo = DataModule.createDriverRepository(config)
        val uploader = DataModule.createDriverLocationUploader(config)
        assertTrue(
            "Debug build with useFixtures=true should bind FixtureDriverRepository",
            driverRepo is FixtureDriverRepository
        )
        assertTrue(
            "Debug build with useFixtures=true should bind FixtureDriverLocationUploader",
            uploader is FixtureDriverLocationUploader
        )
    }

    @Test
    fun `debug build with useFixtures false binds RealDriverRepository and RealDriverLocationUploader`() {
        val config = TransportConfig(
            isDebug = true,
            useFixtures = false
        )
        val driverRepo = DataModule.createDriverRepository(config)
        val uploader = DataModule.createDriverLocationUploader(config)
        assertTrue(
            "Debug build with useFixtures=false should bind RealDriverRepository now that the W05 Driver HTTP seam is mapped",
            driverRepo is RealDriverRepository
        )
        assertTrue(
            "Debug build with useFixtures=false should bind RealDriverLocationUploader now that the W05 telemetry route is mapped",
            uploader is RealDriverLocationUploader
        )
    }

    @Test
    fun `release build NEVER binds fixtures even if useFixtures is true`() {
        // Enforces ARCH-RH-004: release builds must never accidentally ship with fixtures
        val config = TransportConfig(
            isDebug = false,
            useFixtures = true
        )
        val driverRepo = DataModule.createDriverRepository(config)
        val uploader = DataModule.createDriverLocationUploader(config)
        assertTrue(
            "Release builds must strictly bind RealDriverRepository and ignore useFixtures=true",
            driverRepo is RealDriverRepository
        )
        assertTrue(
            "Release builds must strictly bind RealDriverLocationUploader and ignore useFixtures=true",
            uploader is RealDriverLocationUploader
        )
    }

    @Test
    fun `default TransportConfig binds real driver repository and uploader by default`() {
        val defaultConfig = TransportConfig()
        val driverRepo = DataModule.createDriverRepository(defaultConfig)
        val uploader = DataModule.createDriverLocationUploader(defaultConfig)
        assertTrue(
            "Default TransportConfig must bind RealDriverRepository now that the W05 Driver HTTP seam is mapped",
            driverRepo is RealDriverRepository
        )
        assertTrue(
            "Default TransportConfig must bind RealDriverLocationUploader now that the W05 telemetry route is mapped",
            uploader is RealDriverLocationUploader
        )
    }
}
