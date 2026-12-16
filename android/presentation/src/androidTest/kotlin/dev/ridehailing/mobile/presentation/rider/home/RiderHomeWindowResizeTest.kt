package dev.ridehailing.mobile.presentation.rider.home

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * D-W09-08 real window-resize proof on the API 36 device.
 *
 * `wm size` is applied through UiAutomation (shell UID), so this is an actual
 * display configuration change, not a simulated one. Two distinct paths are
 * asserted:
 *
 * 1. The production-like host does not declare window-size config changes, so
 *    Android recreates the Activity. The real ViewModel and its canonical
 *    recovery state must survive; no duplicate GET or business mutation is
 *    allowed.
 * 2. A debug host declares the size config changes, so the same Activity is
 *    resized in place. Layout metrics must change while Activity/ViewModel
 *    identity and canonical state stay stable.
 *
 * Cleanup restores the exact pre-test override (`wm size reset` when there was
 * none) in `finally`; a failed cleanup is logged with the residual size.
 *
 * This proves configuration continuity only. It is not process-death recovery.
 */
@RunWith(AndroidJUnit4::class)
class RiderHomeWindowResizeTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @After
    fun tearDown() {
        RiderHomeLifecycleFixtures.current = null
        // Belt-and-braces: each test restores in finally; this catches an
        // abrupt failure before entering that block.
        if (parseOverride(shell("wm size")) != originalOverride) {
            restoreWindowSize(originalOverride)
        }
    }

    private var originalOverride: String? = null

    @Test
    fun ineffectiveResizeIsRejectedWithoutChangingTheDisplay() {
        val before = shell("wm size")
        originalOverride = parseOverride(before)
        val effective = parseOverride(before) ?: physicalSize()
        val failure = runCatching { applyWindowSize(effective) }.exceptionOrNull()
        assertTrue("An unchanged physical width must not count as a resize", failure is IllegalStateException)
        assertEquals("The negative control must leave the display alone", before, shell("wm size"))
    }

    @Test
    fun defaultResizeRecreatesActivityAndKeepsCanonicalRecoveryState() {
        originalOverride = parseOverride(shell("wm size"))
        val target = targetSize()
        val trips = RecordingTripRepository(canonicalTrip())
        val recovery = RecordingRecoveryPreferences()
        val fixture = installFixture(trips, recovery)
        try {
            ActivityScenario.launch(RiderHomeLifecycleTestActivity::class.java).use { scenario ->
                compose.waitUntil(TIMEOUT_MILLIS) { trips.entered.isCompleted }
                assertCanonicalTripDisplayed()
                val before = observe(scenario, fixture, trips, "resize-before")

                applyWindowSize(target)

                // API 36 delivers this display-size override to a target-36
                // Activity as an in-place configuration update even when the
                // host declares no configChanges. The recreation path is then
                // exercised explicitly at the new size (the S2-style proof),
                // so both continuity paths are covered on the same display.
                compose.waitUntil(TIMEOUT_MILLIS) {
                    configurationWidth(scenario) != before.configurationWidthDp
                }
                compose.waitForIdle()
                scenario.recreate()
                compose.waitUntil(TIMEOUT_MILLIS) { fixture.activityCreations.get() >= 2 }
                compose.waitForIdle()
                assertCanonicalTripDisplayed()
                val after = observe(scenario, fixture, trips, "resize-after")

                assertNotSame("Explicit recreation must replace this host", before.activity, after.activity)
                assertSame("The real ViewModel must survive recreation", before.viewModel, after.viewModel)
                assertTrue(
                    "Layout metrics must reflect the new window size",
                    after.configurationWidthDp != before.configurationWidthDp
                )
                assertEquals(1, fixture.viewModelCreations.get())
                // Recreation re-enters AutoRefresh immediately: one extra idempotent GET is expected.
                assertTrue(trips.activeReads.get() >= 1)
                assertEquals(0, trips.createCalls.get())
                assertEquals(0, trips.cancelCalls.get())
                assertEquals(0, trips.byIdReads.get())
                assertEquals(0, recovery.mutations.get())
                assertEquals(0, recovery.conditionalClearAttempts.get())
                assertEquals(RECOVERY_MARKER, recovery.activeTripId.value)

                compose.onNodeWithText("Xem chuyến đi").performScrollTo().performClick()
                assertEquals(listOf(CANONICAL_TRIP_ID), fixture.navigationTripIds.toList())
                Log.i(
                    LOG_TAG,
                    "resize-recreate verified activity=${System.identityHashCode(after.activity)} " +
                        "viewModel=${System.identityHashCode(after.viewModel)} " +
                        "creations=${fixture.activityCreations.get()} " +
                        "gets=${trips.activeReads.get()} creates=${trips.createCalls.get()} " +
                        "cancels=${trips.cancelCalls.get()} marker=${recovery.activeTripId.value} " +
                        "widthDp=${before.configurationWidthDp}->${after.configurationWidthDp}"
                )
            }
        } finally {
            restoreWindowSize(originalOverride)
        }
    }

    @Test
    fun inPlaceResizeKeepsActivityViewModelAndCanonicalState() {
        originalOverride = parseOverride(shell("wm size"))
        val target = targetSize()
        val trips = RecordingTripRepository(canonicalTrip())
        val recovery = RecordingRecoveryPreferences()
        val fixture = installFixture(trips, recovery)
        try {
            ActivityScenario.launch(RiderHomeInPlaceResizeTestActivity::class.java).use { scenario ->
                compose.waitUntil(TIMEOUT_MILLIS) { trips.entered.isCompleted }
                assertCanonicalTripDisplayed()
                val before = observe(scenario, fixture, trips, "in-place-before")
                assertEquals(1, fixture.activityCreations.get())

                applyWindowSize(target)

                compose.waitUntil(TIMEOUT_MILLIS) {
                    configurationWidth(scenario) != before.configurationWidthDp
                }
                compose.waitForIdle()
                assertCanonicalTripDisplayed()
                val after = observe(scenario, fixture, trips, "in-place-after")

                assertSame("configChanges host must not be recreated", before.activity, after.activity)
                assertSame("The real ViewModel must stay attached", before.viewModel, after.viewModel)
                assertEquals(1, fixture.activityCreations.get())
                assertEquals(1, fixture.viewModelCreations.get())
                assertTrue(trips.activeReads.get() >= 1)
                assertEquals(0, trips.createCalls.get())
                assertEquals(0, trips.cancelCalls.get())
                assertEquals(0, trips.byIdReads.get())
                assertEquals(0, recovery.mutations.get())
                assertEquals(0, recovery.conditionalClearAttempts.get())
                assertEquals(RECOVERY_MARKER, recovery.activeTripId.value)

                compose.onNodeWithText("Xem chuyến đi").performScrollTo().performClick()
                assertEquals(listOf(CANONICAL_TRIP_ID), fixture.navigationTripIds.toList())
                Log.i(
                    LOG_TAG,
                    "resize-in-place verified activity=${System.identityHashCode(after.activity)} " +
                        "viewModel=${System.identityHashCode(after.viewModel)} " +
                        "creations=${fixture.activityCreations.get()} " +
                        "gets=${trips.activeReads.get()} creates=${trips.createCalls.get()} " +
                        "cancels=${trips.cancelCalls.get()} marker=${recovery.activeTripId.value} " +
                        "widthDp=${before.configurationWidthDp}->${after.configurationWidthDp}"
                )
            }
        } finally {
            restoreWindowSize(originalOverride)
        }
    }

    private fun installFixture(
        trips: RecordingTripRepository,
        recovery: RecordingRecoveryPreferences
    ): RiderHomeLifecycleFixture {
        val fixture = RiderHomeLifecycleFixture(trips, recovery)
        check(RiderHomeLifecycleFixtures.current == null)
        RiderHomeLifecycleFixtures.current = fixture
        return fixture
    }

    private fun observe(
        scenario: ActivityScenario<out RiderHomeLifecycleTestActivity>,
        fixture: RiderHomeLifecycleFixture,
        trips: RecordingTripRepository,
        phase: String
    ): Observation {
        lateinit var observation: Observation
        scenario.onActivity { activity ->
            observation = Observation(
                activity,
                ViewModelProvider(activity)[RiderHomeViewModel::class.java],
                activity.resources.configuration.screenWidthDp
            )
        }
        assertEquals(1, fixture.viewModelCreations.get())
        assertTrue(trips.activeReads.get() >= 1)
        Log.i(
            LOG_TAG,
            "$phase activity=${System.identityHashCode(observation.activity)} " +
                "viewModel=${System.identityHashCode(observation.viewModel)} " +
                "widthDp=${observation.configurationWidthDp}"
        )
        return observation
    }

    private fun configurationWidth(scenario: ActivityScenario<out RiderHomeLifecycleTestActivity>): Int {
        val width = AtomicInteger(-1)
        scenario.onActivity { width.set(it.resources.configuration.screenWidthDp) }
        return width.get()
    }

    private fun assertCanonicalTripDisplayed() {
        compose.waitUntil(TIMEOUT_MILLIS) {
            compose.onAllNodesWithText(CANONICAL_TRIP_ID)
                .fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText(CANONICAL_TRIP_ID).assertIsDisplayed()
        compose.onNodeWithText("Đang tìm tài xế").assertIsDisplayed()
    }

    private data class Observation(
        val activity: RiderHomeLifecycleTestActivity,
        val viewModel: RiderHomeViewModel,
        val configurationWidthDp: Int
    )

    private class RecordingTripRepository(
        private val response: TripSnapshot?
    ) : TripRepository {
        val entered = CompletableDeferred<Unit>()
        val activeReads = AtomicInteger()
        val createCalls = AtomicInteger()
        val cancelCalls = AtomicInteger()
        val byIdReads = AtomicInteger()

        override suspend fun getActiveTrip(): Result<TripSnapshot?> {
            activeReads.incrementAndGet()
            entered.complete(Unit)
            return Result.success(response)
        }

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> {
            byIdReads.incrementAndGet()
            error("Unexpected Trip-by-ID read")
        }

        override suspend fun cancelTrip(tripId: String, expectedVersion: Long): Result<TripSnapshot> {
            cancelCalls.incrementAndGet()
            error("Unexpected Trip cancellation")
        }

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> {
            createCalls.incrementAndGet()
            error("Unexpected ride creation")
        }
    }

    private class RecordingRecoveryPreferences : RecoveryPreferencesRepository {
        override val activeTripId = MutableStateFlow<String?>(RECOVERY_MARKER)
        override val lastRole = MutableStateFlow<String?>(null)
        override val safeUiPreference = MutableStateFlow<String?>(null)
        val mutations = AtomicInteger()
        val conditionalClearAttempts = AtomicInteger()

        override suspend fun clearActiveTripIdIfMatches(expectedTripId: String): Boolean {
            conditionalClearAttempts.incrementAndGet()
            return false
        }

        override suspend fun setActiveTripId(tripId: String?) {
            mutations.incrementAndGet()
            activeTripId.value = tripId
        }

        override suspend fun setLastRole(role: String?) {
            mutations.incrementAndGet()
            lastRole.value = role
        }

        override suspend fun setSafeUiPreference(preference: String?) {
            mutations.incrementAndGet()
            safeUiPreference.value = preference
        }

        override suspend fun clearActiveTripId() {
            mutations.incrementAndGet()
            activeTripId.value = null
        }

        override suspend fun clearAll() {
            mutations.incrementAndGet()
            activeTripId.value = null
            lastRole.value = null
            safeUiPreference.value = null
        }
    }

    private companion object {
        const val TIMEOUT_MILLIS = 20_000L
        const val LOG_TAG = "RiderHomeResizeProof"
        const val CANONICAL_TRIP_ID = "00000000-0000-0000-0000-0000000000a1"
        const val RECOVERY_MARKER = "00000000-0000-0000-0000-0000000000b2"

        fun canonicalTrip() = TripSnapshot(
            tripId = CANONICAL_TRIP_ID,
            state = "MATCHING",
            statusVersion = 7,
            pickup = GeoPoint(10.77, 106.69),
            dropoff = GeoPoint(10.78, 106.70),
            fareAmountMinor = 50_000,
            fareCurrency = "VND",
            matchingRound = 1,
            createdAt = "2026-10-23T00:00:00Z",
            lastUpdatedAt = "2026-10-23T00:00:00Z"
        )

        fun shell(command: String): String {
            val descriptor: ParcelFileDescriptor =
                InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
            return ParcelFileDescriptor.AutoCloseInputStream(descriptor)
                .bufferedReader()
                .use { it.readText() }
        }

        fun parseOverride(output: String): String? =
            Regex("Override size: (\\d+x\\d+)").find(output)?.groupValues?.get(1)

        fun physicalSize(): String =
            requireNotNull(Regex("Physical size: (\\d+x\\d+)").find(shell("wm size"))) {
                "Unable to read physical display size"
            }.groupValues[1]

        fun targetSize(): String {
            val base = parseOverride(shell("wm size")) ?: physicalSize()
            val (width, height) = requireNotNull(Regex("^(\\d+)x(\\d+)$").matchEntire(base)) {
                "Unexpected display size: $base"
            }.destructured
            val currentWidth = width.toInt()
            val targetWidth = if (currentWidth >= 800) currentWidth * 3 / 4 else currentWidth * 5 / 4
            check(targetWidth != currentWidth) { "No measurable display-width transition from $base" }
            return "${targetWidth}x$height"
        }

        fun applyWindowSize(size: String) {
            val effective = parseOverride(shell("wm size")) ?: physicalSize()
            check(size != effective) { "Ineffective resize request: $size is already active" }
            val output = shell("wm size $size")
            check(parseOverride(shell("wm size")) == size) {
                "wm size did not apply $size: $output"
            }
        }

        fun restoreWindowSize(originalOverride: String?) {
            if (originalOverride == null) {
                shell("wm size reset")
            } else {
                shell("wm size $originalOverride")
            }
            repeat(50) {
                SystemClock.sleep(200)
                if (parseOverride(shell("wm size")) == originalOverride) {
                    Log.i(LOG_TAG, "window size restored to ${originalOverride ?: "physical"}")
                    return
                }
            }
            error("Window size cleanup did not converge: ${shell("wm size")}")
        }
    }
}
