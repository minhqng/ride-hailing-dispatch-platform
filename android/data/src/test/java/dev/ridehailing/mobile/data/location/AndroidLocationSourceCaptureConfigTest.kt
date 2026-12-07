package dev.ridehailing.mobile.data.location

import android.Manifest
import android.content.ContextWrapper
import android.location.LocationManager
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins what the production adapter actually asks the platform for.
 *
 * `requestLocationUpdates(provider, minTimeMs, minDistanceM, ...)` withholds
 * delivery until the device has moved `minDistanceM`, so a stationary Driver
 * receives nothing, `capturedAt` freezes and matching silently ages them out.
 * The adapter must therefore register a **time-driven** request with no
 * displacement gate, and it must keep using the existing platform provider
 * selection (no Play Services, no second collector).
 */
class AndroidLocationSourceCaptureConfigTest {

    private class TestContext : ContextWrapper(null)

    private companion object {
        fun createDummyLocationManager(): LocationManager {
            val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
            unsafeField.isAccessible = true
            val unsafe = unsafeField.get(null) as sun.misc.Unsafe
            return unsafe.allocateInstance(LocationManager::class.java) as LocationManager
        }
    }

    @Test
    fun `default capture request is time driven with no displacement gate`() = runTest {
        var registeredProvider: String? = null
        var registeredConfig: LocationCaptureConfig? = null
        val source = AndroidLocationSource(
            context = TestContext(),
            timeProvider = { 1_000_000L },
            lastKnownFixReader = { _, _ -> null },
            hasPermission = { permission ->
                permission == Manifest.permission.ACCESS_FINE_LOCATION ||
                    permission == Manifest.permission.ACCESS_COARSE_LOCATION
            },
            locationManagerProvider = { createDummyLocationManager() },
            enabledProvidersProvider = { listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER) },
            locationUpdateRegistrar = { _, provider, config, _ ->
                registeredProvider = provider
                registeredConfig = config
            },
            locationUpdateRemover = { _, _ -> }
        )

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            source.updates(LocationCaptureConfig()).collect { }
        }
        testScheduler.runCurrent()

        assertEquals(
            "the adapter must keep the existing platform provider selection",
            LocationManager.GPS_PROVIDER,
            registeredProvider
        )
        val config = requireNotNull(registeredConfig) { "no platform update request was registered" }
        assertEquals(
            "a positive minDistance silences a stationary device completely",
            0f,
            config.minDistanceMeters,
            0f
        )
        assertTrue(
            "a ${config.intervalMillis} ms request cannot keep several fixes inside the 60 s window",
            config.intervalMillis in 1..15_000L
        )
    }
}
