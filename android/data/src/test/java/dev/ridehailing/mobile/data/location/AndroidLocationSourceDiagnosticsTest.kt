package dev.ridehailing.mobile.data.location

import android.Manifest
import android.content.ContextWrapper
import android.location.LocationManager
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One distinct reason per capture-stop cause.
 *
 * The recorded dispatch failure could not be attributed because every one of
 * these paths closed the flow without saying why, and the platform's own
 * "locations=N" statistic says nothing about delivery to this process. These
 * tests pin the exact sentences so several different causes can never collapse
 * into one generic message again.
 */
class AndroidLocationSourceDiagnosticsTest {

    private class TestContext : ContextWrapper(null)

    private companion object {
        fun createDummyLocationManager(): LocationManager {
            val unsafeField = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
            unsafeField.isAccessible = true
            val unsafe = unsafeField.get(null) as sun.misc.Unsafe
            return unsafe.allocateInstance(LocationManager::class.java) as LocationManager
        }
    }

    private fun source(
        diagnostics: MutableList<String>,
        hasFine: Boolean = true,
        hasCoarse: Boolean = true,
        enabledProviders: List<String> = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER),
        locationManager: LocationManager? = createDummyLocationManager(),
        onRegister: (() -> Unit)? = null
    ) = AndroidLocationSource(
        context = TestContext(),
        timeProvider = { 1_000_000L },
        lastKnownFixReader = { _, _ -> null },
        hasPermission = { permission ->
            when (permission) {
                Manifest.permission.ACCESS_FINE_LOCATION -> hasFine
                Manifest.permission.ACCESS_COARSE_LOCATION -> hasCoarse
                else -> false
            }
        },
        locationManagerProvider = { locationManager },
        enabledProvidersProvider = { enabledProviders },
        locationUpdateRegistrar = { _, _, _, _ -> onRegister?.invoke() },
        locationUpdateRemover = { _, _ -> },
        onCaptureDiagnostic = { reason -> diagnostics += reason }
    )

    @Test
    fun `no permission is reported as its own reason`() = runTest {
        val diagnostics = mutableListOf<String>()
        val samples = source(diagnostics, hasFine = false, hasCoarse = false)
            .updates(LocationCaptureConfig()).toList()

        assertTrue(samples.isEmpty())
        val reason = diagnostics.single()
        assertTrue("expected a permission reason, got: $reason", reason.contains("no location permission granted"))
    }

    @Test
    fun `no enabled provider is reported as its own reason`() = runTest {
        val diagnostics = mutableListOf<String>()
        val samples = source(diagnostics, enabledProviders = emptyList())
            .updates(LocationCaptureConfig()).toList()

        assertTrue(samples.isEmpty())
        val reason = diagnostics.single()
        assertTrue("expected a disabled-provider reason, got: $reason", reason.contains("no enabled location provider"))
    }

    @Test
    fun `an incompatible provider is reported distinctly from a disabled one`() = runTest {
        val diagnostics = mutableListOf<String>()
        val samples = source(
            diagnostics,
            hasFine = false,
            hasCoarse = true,
            enabledProviders = listOf(LocationManager.GPS_PROVIDER)
        ).updates(LocationCaptureConfig()).toList()

        assertTrue(samples.isEmpty())
        val reason = diagnostics.single()
        assertTrue("expected an incompatibility reason, got: $reason", reason.contains("no enabled provider is compatible"))
    }

    @Test
    fun `a missing LocationManager is reported as its own reason`() = runTest {
        val diagnostics = mutableListOf<String>()
        val samples = source(diagnostics, locationManager = null)
            .updates(LocationCaptureConfig()).toList()

        assertTrue(samples.isEmpty())
        assertTrue(diagnostics.single().contains("LocationManager is unavailable"))
    }

    @Test
    fun `a platform rejection of the update request is reported as its own reason`() = runTest {
        val diagnostics = mutableListOf<String>()
        val samples = source(diagnostics, onRegister = { throw SecurityException("gps provider requires ACCESS_FINE_LOCATION") })
            .updates(LocationCaptureConfig()).toList()

        assertTrue(samples.isEmpty())
        // The collector reports that it started and that the platform then
        // refused the registration. Each cause must remain its own distinct
        // reason: collapsing them is what made the dispatch failure
        // unattributable in the first place.
        val started = diagnostics.filter { it.startsWith("Location capture started") }
        assertEquals(1, started.size)
        val stopped = diagnostics.filter { it.startsWith("Location capture stopped") }
        assertEquals(1, stopped.size)
        assertTrue(
            "expected a platform rejection reason, got: ${stopped.single()}",
            stopped.single().contains("SecurityException")
        )
    }
}
