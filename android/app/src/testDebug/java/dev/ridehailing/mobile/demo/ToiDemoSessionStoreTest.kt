package dev.ridehailing.mobile.demo

import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Debug-only policy tests for restoring the TỚI backend session from the
 * launcher after USB/adb reverse is gone. No Android framework is required.
 */
class ToiDemoSessionStoreTest {
    private val persisted = ToiBackendSession(
        gateway = "http://192.168.1.10:8080",
        riderToken = "rider-old",
        driverToken = "driver-old",
        driverId = "driver-a",
        driverSessionEpoch = 7L,
        driverSessionId = "session-old",
    )

    @Test
    fun `explicit extras replace and persist the session`() {
        val resolution = resolveToiDemoLaunch(
            persisted = persisted,
            overrides = ToiDemoLaunchOverrides(
                gateway = "http://192.168.1.20:8080",
                riderToken = "rider-new",
                driverToken = "driver-new",
                driverId = "driver-b",
                driverSessionEpoch = 9L,
                driverSessionId = "session-new",
            ),
            defaultGateway = DEFAULT_GATEWAY,
        )

        assertEquals(
            ToiBackendSession(
                gateway = "http://192.168.1.20:8080",
                riderToken = "rider-new",
                driverToken = "driver-new",
                driverId = "driver-b",
                driverSessionEpoch = 9L,
                driverSessionId = "session-new",
            ),
            resolution.session,
        )
        assertTrue(resolution.persistSession)
        assertFalse(resolution.clearPersistedSession)
    }

    @Test
    fun `launch without extras restores the persisted session`() {
        val resolution = resolveToiDemoLaunch(
            persisted = persisted,
            overrides = ToiDemoLaunchOverrides(),
            defaultGateway = DEFAULT_GATEWAY,
        )

        assertEquals(persisted, resolution.session)
        assertFalse(resolution.persistSession)
        assertFalse(resolution.clearPersistedSession)
    }

    @Test
    fun `explicit gateway and driver fields override the stored session`() {
        val resolution = resolveToiDemoLaunch(
            persisted = persisted,
            overrides = ToiDemoLaunchOverrides(
                gateway = "http://10.0.2.2:8080",
                driverSessionEpoch = 11L,
            ),
            defaultGateway = DEFAULT_GATEWAY,
        )

        val restored = resolution.session
        assertEquals("http://10.0.2.2:8080", restored?.gateway)
        assertEquals("rider-old", restored?.riderToken)
        assertEquals("driver-old", restored?.driverToken)
        assertEquals(11L, restored?.driverSessionEpoch)
        assertTrue(resolution.persistSession)
    }

    @Test
    fun `explicit tokens without gateway reuse the stored gateway`() {
        val resolution = resolveToiDemoLaunch(
            persisted = persisted,
            overrides = ToiDemoLaunchOverrides(
                riderToken = "rider-new",
                driverToken = "driver-new",
            ),
            defaultGateway = DEFAULT_GATEWAY,
        )

        assertEquals("http://192.168.1.10:8080", resolution.session?.gateway)
        assertEquals("rider-new", resolution.session?.riderToken)
        assertEquals("driver-new", resolution.session?.driverToken)
    }

    @Test
    fun `no existing session and no extras stays on the local demo`() {
        val resolution = resolveToiDemoLaunch(
            persisted = null,
            overrides = ToiDemoLaunchOverrides(),
            defaultGateway = DEFAULT_GATEWAY,
        )

        assertNull(resolution.session)
        assertFalse(resolution.persistSession)
        assertFalse(resolution.clearPersistedSession)
    }

    @Test
    fun `clearSession wins over stored data and other extras`() {
        val resolution = resolveToiDemoLaunch(
            persisted = persisted,
            overrides = ToiDemoLaunchOverrides(
                riderToken = "rider-new",
                driverToken = "driver-new",
                clearSession = true,
            ),
            defaultGateway = DEFAULT_GATEWAY,
        )

        assertNull(resolution.session)
        assertTrue(resolution.clearPersistedSession)
        assertFalse(resolution.persistSession)
    }

    @Test
    fun `partial token pair keeps the legacy local behavior`() {
        val resolution = resolveToiDemoLaunch(
            persisted = persisted,
            overrides = ToiDemoLaunchOverrides(riderToken = "rider-new"),
            defaultGateway = DEFAULT_GATEWAY,
        )

        assertNull(resolution.session)
        assertFalse(resolution.persistSession)
    }

    @Test
    fun `snapshot requires a gateway and both tokens`() {
        val valid = ToiDemoSessionSnapshot(
            gateway = DEFAULT_GATEWAY,
            riderToken = "rider",
            driverToken = "driver",
            driverId = "driver-a",
            driverSessionEpoch = 1L,
            driverSessionId = "session",
        )

        assertEquals("rider", valid.toSession()?.riderToken)
        assertNull(valid.copy(riderToken = "").toSession())
        assertNull(valid.copy(driverToken = "").toSession())
        assertNull(valid.copy(gateway = " ").toSession())
    }

    private companion object {
        const val DEFAULT_GATEWAY = "http://10.0.2.2:8080"
    }
}
