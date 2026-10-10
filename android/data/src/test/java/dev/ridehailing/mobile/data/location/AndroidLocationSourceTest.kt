package dev.ridehailing.mobile.data.location

import android.Manifest
import android.content.ContextWrapper
import android.location.LocationListener
import android.location.LocationManager
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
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
        onRegister: ((provider: String, listener: LocationListener) -> Unit)? = null
    ): AndroidLocationSource {
        return AndroidLocationSource(
            context = TestContext(),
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
}
