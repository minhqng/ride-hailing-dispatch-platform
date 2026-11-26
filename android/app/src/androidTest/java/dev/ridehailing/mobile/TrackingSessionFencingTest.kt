package dev.ridehailing.mobile

import android.content.Intent
import android.content.res.Configuration
import android.os.ParcelFileDescriptor
import android.util.Log
import android.app.UiAutomation
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.ridehailing.mobile.debug.*
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.service.LocationForegroundService
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.UUID

/** Real grant invalidation + production tracking owner/NavHost + actual OS FGS. No live auth claim. */
class TrackingSessionFencingTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as RideHailingApp

    @Test fun productionLogoutStopsForegroundServiceAndRejectsOldGrant() = fence(false)
    @Test fun principalReplacementStopsForegroundServiceAndRejectsOldGrant() = fence(true)

    private fun fence(replace: Boolean) {
        check(!LocationForegroundService.isServiceRunning.value)
        check(TrackingResizeFixtures.current == null)
        val base = app.container
        val store = base.driverLifecycleSessionStore
        val sessionId = UUID.randomUUID().toString()
        runBlocking {
            store.invalidate()
            val generation = store.bindAuthenticatedDriver("platform-driver")
            val pending = store.pendingRecovery(0, 7, generation)
            store.adoptGrant(pending.requestId, sessionId, 1, generation)
        }
        val fixture = TrackingResizeFixture(base, base.driverSessionGrants)
        TrackingResizeFixtures.current = fixture
        var scenario: ActivityScenario<TrackingResizeProofActivity>? = null
        try {
            scenario = ActivityScenario.launch(TrackingResizeProofActivity::class.java)
            compose.waitUntil(20_000) { fixture.trackingSession.coordinator.trackingState.value is TrackingState.Running && LocationForegroundService.isServiceRunning.value }
            val running = shell("dumpsys activity services dev.ridehailing.mobile/.service.LocationForegroundService")
            assertTrue(running.contains("isForeground=true"))
            assertTrue(shell("dumpsys notification --noredact").contains("driver_location_tracking"))
            val sample = LocationSample("synthetic-session-proof", sessionId, 1, 0.0, 0.0, System.currentTimeMillis(), 1f, 1)
            runBlocking {
                assertTrue(base.driverSessionGrants.canUpload(sample))
                if (replace) store.bindAuthenticatedDriver("platform-driver-b") else base.authRepository.logout()
            }
            compose.waitUntil(20_000) {
                fixture.trackingSession.coordinator.trackingState.value is TrackingState.Stopped &&
                    !LocationForegroundService.isServiceRunning.value &&
                    !shell("dumpsys activity services dev.ridehailing.mobile/.service.LocationForegroundService").contains("ServiceRecord{")
            }
            runBlocking {
                assertFalse(base.driverSessionGrants.canUpload(sample))
                if (!replace) store.bindAuthenticatedDriver("platform-driver-b")
                assertFalse(base.driverSessionGrants.canUpload(sample))
            }
            assertNull(fixture.trackingSession.coordinator.lastSample.value)
            assertEquals(1, fixture.collectors.get())
            assertEquals(0, fixture.mutations.get())
            Log.i("SessionFgsProof", "replacement=$replace beforeForeground=true notification=true afterForeground=false oldSampleAuthorized=false collectors=1 businessMutations=0")
        } finally {
            instrumentation.runOnMainSync { fixture.trackingSession.close() }
            app.stopService(Intent(app, LocationForegroundService::class.java))
            scenario?.close()
            TrackingResizeFixtures.current = null
            runBlocking { store.invalidate() }
        }
    }

    @Test fun explicitDisplayRotationKeepsTrackingAndCurrentResource() = window(false)
    @Test fun trueTabletSmallestWidthKeepsCriticalActionReachable() = window(true)

    private fun window(tablet: Boolean) {
        check(shell("getprop ro.kernel.qemu").trim() == "1")
        check(!LocationForegroundService.isServiceRunning.value)
        val size = Regex("Override size: (\\d+x\\d+)").find(shell("wm size"))?.groupValues?.get(1)
        val density = Regex("Override density: (\\d+)").find(shell("wm density"))?.groupValues?.get(1)
        val fixture = TrackingResizeFixture(app.container)
        TrackingResizeFixtures.current = fixture
        var scenario: ActivityScenario<TrackingResizeProofActivity>? = null
        try {
            if (tablet) {
                shell("wm size 1600x2560")
                shell("wm density 240")
                awaitCondition("tablet window override") { override("size") == "1600x2560" && override("density") == "240" }
            } else {
                instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
                awaitCondition("portrait display") { displayPortrait() }
            }
            scenario = ActivityScenario.launch(TrackingResizeProofActivity::class.java)
            compose.waitUntil(20_000) { LocationForegroundService.isServiceRunning.value }
            val initial = if (tablet) awaitConfiguration(scenario, "sw600 activity") { it[3] >= 600 }
                else initialPortrait(scenario)
            val service = shell("dumpsys activity services dev.ridehailing.mobile/.service.LocationForegroundService")
            val identity = requireNotNull(Regex("ServiceRecord\\{(\\S+)").find(service)).groupValues[1]
            if (tablet) {
                assertTrue("True sw600 required; actual $initial", initial[3] >= 600)
            } else {
                assertEquals(Configuration.ORIENTATION_PORTRAIT, initial[0])
                instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90)
                awaitConfiguration(scenario, "landscape activity") { it[0] == Configuration.ORIENTATION_LANDSCAPE }
            }
            val final = configuration(scenario)
            compose.waitForIdle()
            compose.waitUntil(20_000) { compose.onAllNodesWithText("Active Trip").fetchSemanticsNodes().isNotEmpty() }
            assertTrue("Current canonical resource remains visible",
                compose.onAllNodesWithText("Trip: platform-trip").fetchSemanticsNodes().isNotEmpty())
            assertTrue("Critical trip action remains reachable",
                compose.onAllNodesWithText("View Trip Details").fetchSemanticsNodes().isNotEmpty())
            assertTrue(shell("dumpsys activity services dev.ridehailing.mobile/.service.LocationForegroundService").contains(identity))
            assertEquals(1, fixture.collectors.get())
            assertEquals(0, fixture.mutations.get())
            Log.i("RotationTabletProof", "tablet=$tablet before=$initial after=$final activityCreations=${fixture.activityCreations.get()} collectors=1 businessMutations=0")
        } finally {
            instrumentation.runOnMainSync { fixture.trackingSession.close() }
            app.stopService(Intent(app, LocationForegroundService::class.java))
            scenario?.close(); TrackingResizeFixtures.current = null
            shell("wm size ${size ?: "reset"}"); shell("wm density ${density ?: "reset"}")
            if (!tablet) instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
        }
    }
    private fun configuration(scenario: ActivityScenario<TrackingResizeProofActivity>): List<Int> {
        var result = emptyList<Int>()
        scenario.onActivity { with(it.resources.configuration) { result = listOf(orientation, screenWidthDp, screenHeightDp, smallestScreenWidthDp) } }
        return result
    }
    private fun override(kind: String): String? =
        Regex("Override $kind: (\\d+(?:x\\d+)?)").find(shell("wm $kind"))?.groupValues?.get(1)
    private fun displayPortrait(): Boolean {
        val current = Regex("cur=(\\d+)x(\\d+)").find(shell("dumpsys window displays"))?.groupValues
        return current != null && current[1].toInt() < current[2].toInt()
    }
    /** A previous suite may still be applying a display restore; re-freeze once before failing. */
    private fun initialPortrait(scenario: ActivityScenario<TrackingResizeProofActivity>): List<Int> {
        val current = configuration(scenario)
        if (current[0] == Configuration.ORIENTATION_PORTRAIT) return current
        instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0)
        return awaitConfiguration(scenario, "portrait activity") { it[0] == Configuration.ORIENTATION_PORTRAIT }
    }
    private fun awaitCondition(label: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(250)
        }
        throw AssertionError("$label not reached; size=${override("size")} density=${override("density")} display=${displaySummary()}")
    }
    private fun awaitConfiguration(
        scenario: ActivityScenario<TrackingResizeProofActivity>,
        label: String,
        predicate: (List<Int>) -> Boolean
    ): List<Int> {
        val deadline = System.currentTimeMillis() + 20_000
        while (System.currentTimeMillis() < deadline) {
            val current = configuration(scenario)
            if (predicate(current)) return current
            Thread.sleep(250)
        }
        throw AssertionError("$label not reached; last=${configuration(scenario)} display=${displaySummary()}")
    }
    private fun displaySummary(): String = shell("dumpsys window displays").lineSequence()
        .firstOrNull { it.contains("cur=") }?.trim()?.take(300) ?: "no display data"
    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }
}
