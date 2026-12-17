package dev.ridehailing.mobile.data.location

import android.Manifest
import android.content.ContextWrapper
import android.location.LocationListener
import android.location.LocationManager
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AndroidLocationSourceTest {

    private class TestContext : ContextWrapper(null)

    companion object {
        private fun createDummyLocationManager(): LocationManager {
            val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
            unsafeField.isAccessible = true
            val unsafe = unsafeField.get(null) as sun.misc.Unsafe
            return unsafe.allocateInstance(LocationManager::class.java) as LocationManager
        }
    }

    private fun createSource(
        hasFine: Boolean = true,
        hasCoarse: Boolean = true,
        enabledProviders: List<String> = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER),
        locationManager: LocationManager? = createDummyLocationManager(),
        nowMillis: Long = 1_000_000L,
        lastKnownMaxAgeMillis: Long = AndroidLocationSource.DEFAULT_LAST_KNOWN_MAX_AGE_MILLIS,
        lastKnownFixReader: (LocationManager, String) -> LastKnownLocationFix? = { _, _ -> null },
        onRegister: ((provider: String, listener: LocationListener) -> Unit)? = null
    ): AndroidLocationSource {
        return AndroidLocationSource(
            context = TestContext(),
            timeProvider = { nowMillis },
            lastKnownMaxAgeMillis = lastKnownMaxAgeMillis,
            lastKnownFixReader = lastKnownFixReader,
            hasPermission = { permission ->
                when (permission) {
                    Manifest.permission.ACCESS_FINE_LOCATION -> hasFine
                    Manifest.permission.ACCESS_COARSE_LOCATION -> hasCoarse
                    else -> false
                }
            },
            locationManagerProvider = { locationManager },
            enabledProvidersProvider = { enabledProviders },
            locationUpdateRegistrar = { _, provider, _, listener ->
                onRegister?.invoke(provider, listener)
            },
            locationUpdateRemover = { _, _ -> }
        )
    }

    @Test
    fun updates_listensForNetworkFixesWhileGpsIsEnabledButSilent() = runTest {
        val requests = mutableMapOf<String, LocationListener>()
        val source = createSource(onRegister = { name, listener -> requests[name] = listener })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            source.updates(LocationCaptureConfig()).collect { }
        }
        testScheduler.runCurrent()
        assertEquals(setOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER), requests.keys)
        assertTrue(requests[LocationManager.GPS_PROVIDER] === requests[LocationManager.NETWORK_PROVIDER])
    }

    // 1. Fine permission, GPS + network enabled -> expected provider = GPS
    @Test
    fun selectBestProvider_finePermission_gpsAndNetworkEnabled_selectsGps() {
        val source = createSource(hasFine = true, hasCoarse = true)
        val selected = source.selectBestProvider(
            enabledProviders = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER),
            hasFineLocation = true,
            hasCoarseLocation = true
        )
        assertEquals(LocationManager.GPS_PROVIDER, selected)
    }

    // 1b. Fine permission, GPS disabled, network enabled -> expected provider = NETWORK
    @Test
    fun selectBestProvider_finePermission_gpsDisabled_networkEnabled_selectsNetwork() {
        val source = createSource(hasFine = true, hasCoarse = true)
        val selected = source.selectBestProvider(
            enabledProviders = listOf(LocationManager.NETWORK_PROVIDER),
            hasFineLocation = true,
            hasCoarseLocation = true
        )
        assertEquals(LocationManager.NETWORK_PROVIDER, selected)
    }

    // 2. Coarse only, GPS + network enabled -> expected provider = NETWORK
    @Test
    fun selectBestProvider_coarseOnly_gpsAndNetworkEnabled_selectsNetwork() {
        val source = createSource(hasFine = false, hasCoarse = true)
        val selected = source.selectBestProvider(
            enabledProviders = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER),
            hasFineLocation = false,
            hasCoarseLocation = true
        )
        assertEquals(LocationManager.NETWORK_PROVIDER, selected)
    }

    // 3. Coarse only, GPS enabled, NETWORK unavailable, PASSIVE available -> expected compatible fallback
    @Test
    fun selectBestProvider_coarseOnly_gpsEnabled_networkUnavailable_passiveAvailable_selectsPassive() {
        val source = createSource(hasFine = false, hasCoarse = true)
        val selected = source.selectBestProvider(
            enabledProviders = listOf(LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER),
            hasFineLocation = false,
            hasCoarseLocation = true
        )
        assertEquals(LocationManager.PASSIVE_PROVIDER, selected)
    }

    // 4. Coarse only, GPS only -> expected GPS NOT selected
    @Test
    fun selectBestProvider_coarseOnly_gpsOnly_returnsNull() {
        val source = createSource(hasFine = false, hasCoarse = true)
        val selected = source.selectBestProvider(
            enabledProviders = listOf(LocationManager.GPS_PROVIDER),
            hasFineLocation = false,
            hasCoarseLocation = true
        )
        assertNull("GPS provider must never be selected under coarse-only permission", selected)
    }

    // 5. No compatible provider -> expected deterministic no-provider result
    @Test
    fun selectBestProvider_noCompatibleProvider_returnsNull() {
        val source = createSource(hasFine = false, hasCoarse = true)
        val selected = source.selectBestProvider(
            enabledProviders = emptyList(),
            hasFineLocation = false,
            hasCoarseLocation = true
        )
        assertNull(selected)
    }

    @Test
    fun selectBestProvider_noPermissionGranted_returnsNull() {
        val source = createSource(hasFine = false, hasCoarse = false)
        val selected = source.selectBestProvider(
            enabledProviders = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER),
            hasFineLocation = false,
            hasCoarseLocation = false
        )
        assertNull(selected)
    }

    // 6. Location flow under coarse-only does not immediately terminate with SecurityException due to GPS selection
    @Test
    fun updates_coarseOnly_selectsNetworkAndRegistersWithoutSecurityException() = runTest {
        var registeredProvider: String? = null
        val source = createSource(
            hasFine = false,
            hasCoarse = true,
            enabledProviders = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER),
            onRegister = { provider, _ ->
                registeredProvider = provider
                if (provider == LocationManager.GPS_PROVIDER) {
                    throw SecurityException("gps provider requires ACCESS_FINE_LOCATION")
                }
            }
        )

        val flow = source.updates(LocationCaptureConfig())
        backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            flow.collect { }
        }

        assertEquals("NETWORK provider must be selected under coarse-only permission", LocationManager.NETWORK_PROVIDER, registeredProvider)
    }

    @Test
    fun updates_coarseOnly_gpsOnly_closesDeterministicallyWithoutRegistering() = runTest {
        var registerAttempted = false
        val source = createSource(
            hasFine = false,
            hasCoarse = true,
            enabledProviders = listOf(LocationManager.GPS_PROVIDER),
            onRegister = { _, _ ->
                registerAttempted = true
            }
        )

        val samples = source.updates(LocationCaptureConfig()).toList()
        assertTrue("No samples emitted when no compatible provider exists", samples.isEmpty())
        assertTrue("Must not attempt registration when only GPS is enabled under coarse-only", !registerAttempted)
    }

    @Test
    fun updates_noPermissions_closesImmediately() = runTest {
        var registerAttempted = false
        val source = createSource(
            hasFine = false,
            hasCoarse = false,
            enabledProviders = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER),
            onRegister = { _, _ ->
                registerAttempted = true
            }
        )

        val samples = source.updates(LocationCaptureConfig()).toList()
        assertTrue(samples.isEmpty())
        assertTrue("Must not attempt registration when no location permission is granted", !registerAttempted)
    }

    @Test
    fun updates_nullLocationManager_closesImmediately() = runTest {
        val source = createSource(
            hasFine = true,
            hasCoarse = true,
            locationManager = null
        )

        val samples = source.updates(LocationCaptureConfig()).toList()
        assertTrue(samples.isEmpty())
    }

    // 7. Last-known fallback: a fresh network fix is accepted immediately even
    // when no fresh update arrives, with its original timestamp and accuracy.
    @Test
    fun updates_emitsFreshestFreshLastKnownImmediatelyWithAgeAndAccuracy() = runTest {
        val now = 1_000_000L
        val networkCapturedAt = now - 5_000L
        val source = createSource(
            nowMillis = now,
            lastKnownFixReader = { _, provider ->
                when (provider) {
                    LocationManager.GPS_PROVIDER ->
                        LastKnownLocationFix(10.0, 106.0, now - 80_000L, 25f)
                    LocationManager.NETWORK_PROVIDER ->
                        LastKnownLocationFix(20.980438, 105.787170, networkCapturedAt, 12f)
                    LocationManager.PASSIVE_PROVIDER ->
                        LastKnownLocationFix(10.5, 106.5, now - 30_000L, 200f)
                    else -> null
                }
            }
        )

        val sample: LocationSample = withTimeoutOrNull(500L) {
            source.updates(LocationCaptureConfig()).first()
        } ?: error("A fresh last-known fix must be emitted before a fresh update arrives")

        assertEquals(20.980438, sample.latitude, 0.000001)
        assertEquals(105.787170, sample.longitude, 0.000001)
        assertEquals(networkCapturedAt, sample.capturedAt)
        assertEquals("Age metadata must travel via the platform timestamp", 5_000L, now - sample.capturedAt)
        assertEquals(12f, sample.accuracyMeters)
        assertEquals(0L, sample.sequenceNo)
        assertTrue(sample.deviceSessionId.isNotBlank())
    }

    // 8. Stale last-known fixes are rejected: they never become a GoOnline
    // fix that the backend would reject as stale anyway.
    @Test
    fun updates_staleLastKnownIsNotEmitted() = runTest {
        val now = 1_000_000L
        val source = createSource(
            nowMillis = now,
            lastKnownMaxAgeMillis = 30_000L,
            lastKnownFixReader = { _, provider ->
                LastKnownLocationFix(
                    latitude = 20.98,
                    longitude = 105.78,
                    capturedAtMillis = now - 45_000L,
                    accuracyMeters = 10f
                ).takeIf { provider == LocationManager.NETWORK_PROVIDER }
            }
        )

        val sample = withTimeoutOrNull(200L) {
            source.updates(LocationCaptureConfig()).firstOrNull()
        }

        assertNull("A last-known fix older than the freshness window must not be emitted", sample)
    }

    @Test
    fun updates_implausibleLastKnownCoordinatesAreRejected() = runTest {
        val now = 1_000_000L
        val source = createSource(
            nowMillis = now,
            lastKnownFixReader = { _, provider ->
                LastKnownLocationFix(999.0, 105.78, now - 1_000L, 10f)
                    .takeIf { provider == LocationManager.NETWORK_PROVIDER }
            }
        )

        val sample = withTimeoutOrNull(200L) {
            source.updates(LocationCaptureConfig()).firstOrNull()
        }

        assertNull(sample)
    }

    // 9. Coarse-only permission must never read or accept GPS last-known data.
    @Test
    fun updates_coarseOnlyNeverReadsGpsLastKnown() = runTest {
        val now = 1_000_000L
        val readProviders = mutableListOf<String>()
        val source = createSource(
            hasFine = false,
            hasCoarse = true,
            enabledProviders = listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            ),
            nowMillis = now,
            lastKnownFixReader = { _, provider ->
                readProviders += provider
                null
            }
        )

        withTimeoutOrNull(100L) {
            source.updates(LocationCaptureConfig()).firstOrNull()
        }

        assertEquals(
            listOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER),
            readProviders
        )
    }

    // 10. The seed is emitted immediately AND a fresh update subscription is
    // still registered, so tracking continues to receive live fixes.
    @Test
    fun updates_freshUpdateRequestStillStartsAfterLastKnownSeed() = runTest {
        val now = 1_000_000L
        var registeredProvider: String? = null
        val received = mutableListOf<LocationSample>()
        val source = createSource(
            nowMillis = now,
            lastKnownFixReader = { _, provider ->
                LastKnownLocationFix(20.980438, 105.787170, now - 1_000L, 12f)
                    .takeIf { provider == LocationManager.NETWORK_PROVIDER }
            },
            onRegister = { provider, _ -> registeredProvider = provider }
        )

        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            source.updates(LocationCaptureConfig()).collect { received += it }
        }
        testScheduler.runCurrent()

        assertEquals(1, received.size)
        assertEquals(20.980438, received.first().latitude, 0.000001)
        assertEquals(
            "A fresh update request must still be registered after the seed",
            LocationManager.GPS_PROVIDER,
            registeredProvider
        )
    }
}
