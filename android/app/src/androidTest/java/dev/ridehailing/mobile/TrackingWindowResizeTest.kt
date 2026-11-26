package dev.ridehailing.mobile

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.ridehailing.mobile.debug.TrackingResizeFixture
import dev.ridehailing.mobile.debug.TrackingResizeFixtures
import dev.ridehailing.mobile.debug.TrackingResizeProofActivity
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.service.LocationForegroundService
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual app NavHost -> actual OS location FGS; no physical telemetry or backend acceptance claim. */
@RunWith(AndroidJUnit4::class)
class TrackingWindowResizeTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun realInPlaceResizeKeepsSingleForegroundServiceStart() = verify(false)
    @Test fun recreationAfterResizeKeepsSingleForegroundServiceStart() = verify(true)

    private fun verify(recreate: Boolean) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as RideHailingApp
        // The proof runs on the API 36 emulator baseline and on the API 35
        // physical tablet; targetSdk behavior is asserted separately.
        assertTrue(Build.VERSION.SDK_INT >= 35)
        assertEquals(36, app.applicationInfo.targetSdkVersion)
        for (permission in listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.POST_NOTIFICATIONS)) {
            assertEquals("Test runner must grant and later restore $permission", PackageManager.PERMISSION_GRANTED, ContextCompat.checkSelfPermission(app, permission))
        }
        check(!LocationForegroundService.isServiceRunning.value) { "Refusing to disturb an existing foreground service" }
        check(!shell("dumpsys activity services dev.ridehailing.mobile/.service.LocationForegroundService").contains("ServiceRecord{")) {
            "Refusing to disturb an existing service record"
        }
        check(TrackingResizeFixtures.current == null)
        val fixture = TrackingResizeFixture(app.container)
        TrackingResizeFixtures.current = fixture
        val originalSize = override(shell("wm size"), "size", "\\d+x\\d+")
        val originalDensity = override(shell("wm density"), "density", "\\d+")
        var scenario: ActivityScenario<TrackingResizeProofActivity>? = null
        try {
            scenario = ActivityScenario.launch(TrackingResizeProofActivity::class.java)
            compose.waitUntil(TIMEOUT) {
                fixture.trackingSession.coordinator.trackingState.value is TrackingState.Running &&
                    fixture.collectors.get() == 1 && LocationForegroundService.isServiceRunning.value
            }
            compose.waitForIdle()
            compose.onNodeWithText("platform-trip").performScrollTo().assertIsDisplayed()
            val before = observe(scenario)
            val running = fixture.trackingSession.coordinator.trackingState.value as TrackingState.Running
            val service = observeService()
            assertTrue(service.lastStartId > 0)
            assertEquals(running.sessionId, LocationForegroundService.lastCapturedSampleSession.value)

            val size = originalSize ?: requireNotNull(Regex("Physical size: (\\d+x\\d+)").find(shell("wm size"))).groupValues[1]
            val dimensions = size.split('x').map(String::toInt)
            val target = "${dimensions[0] * 4 / 5}x${dimensions[1] * 9 / 10}"
            shell("wm size $target")
            assertEquals(target, override(shell("wm size"), "size", "\\d+x\\d+"))
            compose.waitUntil(TIMEOUT) { observe(scenario).width != before.width }
            val resized = observe(scenario)
            assertSame("Real configuration resize keeps the Activity", before.activity, resized.activity)
            assertSame(before.vm, resized.vm)
            compose.waitForIdle()
            assertEquals(service, observeService())
            if (recreate) {
                scenario.recreate()
                compose.waitUntil(TIMEOUT) { fixture.activityCreations.get() == 2 }
                compose.waitForIdle()
            }
            val after = observe(scenario)
            if (recreate) assertNotSame(before.activity, after.activity) else assertSame(before.activity, after.activity)
            assertSame(before.vm, after.vm)
            assertNotEquals(before.width, after.width)
            assertEquals(service, observeService())
            assertEquals(running, fixture.trackingSession.coordinator.trackingState.value)
            assertEquals(running.sessionId, LocationForegroundService.lastCapturedSampleSession.value)
            assertEquals(1, fixture.collectors.get())
            assertEquals(0, fixture.mutations.get())
            compose.onNodeWithText("platform-trip").performScrollTo().assertIsDisplayed()
            Log.i("TrackingResizeProof", "recreated=$recreate serviceIdentity=${service.identity} lastStartId=${service.lastStartId} " +
                "width=${before.width}->${after.width} sw=${after.smallest} collectors=1 mutations=0 " +
                "activitySame=${before.activity === after.activity} vmSame=${before.vm === after.vm}")
        } finally {
            try {
                // This fixture owns the service: the precondition rejected any pre-existing instance.
                InstrumentationRegistry.getInstrumentation().runOnMainSync { fixture.trackingSession.close() }
                app.stopService(Intent(app, LocationForegroundService::class.java))
                compose.waitUntil(TIMEOUT) {
                    !LocationForegroundService.isServiceRunning.value &&
                        !shell("dumpsys activity services dev.ridehailing.mobile/.service.LocationForegroundService").contains("ServiceRecord{")
                }
            } finally {
                try {
                    scenario?.close()
                } finally {
                    TrackingResizeFixtures.current = null
                    try {
                        shell("wm size ${originalSize ?: "reset"}")
                    } finally {
                        shell("wm density ${originalDensity ?: "reset"}")
                    }
                    assertEquals(originalSize, override(shell("wm size"), "size", "\\d+x\\d+"))
                    assertEquals(originalDensity, override(shell("wm density"), "density", "\\d+"))
                }
            }
            Log.i("TrackingResizeProof", "restored size=${originalSize ?: "physical"} density=${originalDensity ?: "physical"} serviceRunning=false")
        }
    }

    private data class Observation(val activity: TrackingResizeProofActivity, val vm: DriverHomeViewModel, val width: Int, val smallest: Int)
    private fun observe(scenario: ActivityScenario<TrackingResizeProofActivity>): Observation {
        lateinit var result: Observation
        scenario.onActivity {
            result = Observation(it, ViewModelProvider(checkNotNull(it.navController.currentBackStackEntry))[DriverHomeViewModel::class.java],
                it.resources.configuration.screenWidthDp, it.resources.configuration.smallestScreenWidthDp)
        }
        return result
    }
    private data class ServiceObservation(val identity: String, val lastStartId: Int)
    private fun observeService(): ServiceObservation {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        val output = shell("dumpsys activity services dev.ridehailing.mobile/.service.LocationForegroundService")
        val identity = requireNotNull(Regex("ServiceRecord\\{([^\\s}]+)[^\\r\\n]*LocationForegroundService").find(output)) {
            "Actual LocationForegroundService record is missing"
        }.groupValues[1]
        val startId = requireNotNull(Regex("lastStartId=(\\d+)").find(output)) { "Service startId is not observable" }.groupValues[1].toInt()
        assertTrue("Service must really be foreground", output.contains("isForeground=true"))
        return ServiceObservation(identity, startId)
    }
    private fun override(text: String, kind: String, pattern: String): String? = Regex("Override $kind: ($pattern)").find(text)?.groupValues?.get(1)
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    ).bufferedReader().use { it.readText() }
    private companion object { const val TIMEOUT = 20_000L }
}
