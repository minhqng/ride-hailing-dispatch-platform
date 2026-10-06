package dev.ridehailing.mobile.data.driver

import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FixtureDriverRepositoryTest {

    @Test
    fun `initial state defaults to OFFLINE with version 1`() = runTest {
        val repo = FixtureDriverRepository()
        val result = repo.getDriverState()
        assertTrue(result.isSuccess)
        val state = result.getOrNull()
        assertNotNull(state)
        assertEquals(DriverStatus.OFFLINE, state?.status)
        assertEquals(1, state?.version)
    }

    @Test
    fun `goOnline transitions from OFFLINE to AVAILABLE and increments version`() = runTest {
        val repo = FixtureDriverRepository()
        val onlineResult = repo.goOnline()
        assertTrue(onlineResult.isSuccess)
        val onlineState = onlineResult.getOrNull()
        assertEquals(DriverStatus.AVAILABLE, onlineState?.status)
        assertEquals(2, onlineState?.version)

        // Idempotent call remains AVAILABLE
        val secondOnline = repo.goOnline()
        assertTrue(secondOnline.isSuccess)
        assertEquals(DriverStatus.AVAILABLE, secondOnline.getOrNull()?.status)
    }

    @Test
    fun `goOffline transitions from AVAILABLE to OFFLINE and increments version`() = runTest {
        val repo = FixtureDriverRepository()
        repo.goOnline()

        val offlineResult = repo.goOffline()
        assertTrue(offlineResult.isSuccess)
        val offlineState = offlineResult.getOrNull()
        assertEquals(DriverStatus.OFFLINE, offlineState?.status)
        assertEquals(3, offlineState?.version)

        // Idempotent call remains OFFLINE
        val secondOffline = repo.goOffline()
        assertTrue(secondOffline.isSuccess)
        assertEquals(DriverStatus.OFFLINE, secondOffline.getOrNull()?.status)
    }

    @Test
    fun `illegal transitions reject mutation`() = runTest {
        val repo = FixtureDriverRepository()
        // Simulate driver is on trip
        repo.setSimulatedState(
            DriverState(
                driverId = "driver-fixture-01",
                status = DriverStatus.ON_TRIP,
                version = 5,
                currentTripId = "trip-101"
            )
        )

        val onlineAttempt = repo.goOnline()
        assertTrue("Cannot go online while ON_TRIP", onlineAttempt.isFailure)

        val offlineAttempt = repo.goOffline()
        assertTrue("Cannot go offline while ON_TRIP", offlineAttempt.isFailure)
    }

    @Test
    fun `simulateFailure forces error response`() = runTest {
        val repo = FixtureDriverRepository()
        repo.simulateFailure(true)

        assertTrue(repo.getDriverState().isFailure)
        assertTrue(repo.goOnline().isFailure)
        assertTrue(repo.goOffline().isFailure)

        repo.simulateFailure(false)
        assertTrue(repo.getDriverState().isSuccess)
    }
}
