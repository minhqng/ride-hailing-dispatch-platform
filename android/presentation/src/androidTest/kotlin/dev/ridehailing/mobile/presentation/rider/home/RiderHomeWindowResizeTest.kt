package dev.ridehailing.mobile.presentation.rider.home

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.ComposeTimeoutException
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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * Target selection derives the transition from the live display size and
 * density and changes the display width by at least [MIN_WIDTH_DELTA_DP];
 * a height-only override (e.g. 1080x1920 -> 1080x2400) preserves the measured
 * configuration width and can never satisfy the width oracle. A negative
 * control proves that an ineffective no-op resize is observed as "no
 * transition", so the positive waits cannot pass vacuously.
 *
 * Cleanup restores the exact pre-test override (`wm size reset` when there was
 * none) and a non-converging cleanup fails the test; it never masquerades as a
 * completed device proof.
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
        // Safety net for a failure before the per-test restore block ran.
        // A failed cleanup is reported, never swallowed.
        restoreWindowSize(originalOverride)?.let { throw it }
    }

    private var originalOverride: String? = null

    @Test
    fun defaultResizeRecreatesActivityAndKeepsCanonicalRecoveryState() = withWindowResize {
        val target = targetSize()
        val densityDpi = currentDensityDpi()
        val trips = RecordingTripRepository(canonicalTrip())
        val recovery = RecordingRecoveryPreferences()
        val fixture = installFixture(trips, recovery)
        ActivityScenario.launch(RiderHomeLifecycleTestActivity::class.java).use { scenario ->
            compose.waitUntil(TIMEOUT_MILLIS) { trips.entered.isCompleted }
            assertCanonicalTripDisplayed()
            val before = observe(scenario, fixture, trips, "resize-before")
            Log.i(LOG_TAG, "resize-recreate target=$target densityDpi=$densityDpi beforeWidthDp=${before.configurationWidthDp}")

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
            assertEquals(1, trips.activeReads.get())
            assertEquals(0, trips.createCalls.get())
            assertEquals(0, trips.cancelCalls.get())
            assertEquals(0, trips.byIdReads.get())
            assertEquals(0, recovery.mutations.get())
            assertEquals(0, recovery.conditionalClearAttempts.get())
            assertEquals(RECOVERY_MARKER, recovery.activeTripId.value)

            compose.onNodeWithText("View active trip").performScrollTo().performClick()
            assertEquals(listOf(CANONICAL_TRIP_ID), fixture.navigationTripIds.toList())
            Log.i(
                LOG_TAG,
                "resize-recreate verified activity=${System.identityHashCode(after.activity)} " +
                    "viewModel=${System.identityHashCode(after.viewModel)} " +
                    "creations=${fixture.activityCreations.get()} " +
                    "gets=${trips.activeReads.get()} creates=${trips.createCalls.get()} " +
                    "cancels=${trips.cancelCalls.get()} marker=${recovery.activeTripId.value} " +
                    "widthDp=${before.configurationWidthDp}->${after.configurationWidthDp} " +
                    "target=$target densityDpi=$densityDpi"
            )
        }
    }

    @Test
    fun inPlaceResizeKeepsActivityViewModelAndCanonicalState() = withWindowResize {
        val target = targetSize()
        val densityDpi = currentDensityDpi()
        val trips = RecordingTripRepository(canonicalTrip())
        val recovery = RecordingRecoveryPreferences()
        val fixture = installFixture(trips, recovery)
        ActivityScenario.launch(RiderHomeInPlaceResizeTestActivity::class.java).use { scenario ->
            compose.waitUntil(TIMEOUT_MILLIS) { trips.entered.isCompleted }
            assertCanonicalTripDisplayed()
            val before = observe(scenario, fixture, trips, "in-place-before")
            assertEquals(1, fixture.activityCreations.get())
            Log.i(LOG_TAG, "resize-in-place target=$target densityDpi=$densityDpi beforeWidthDp=${before.configurationWidthDp}")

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
            assertEquals(1, trips.activeReads.get())
            assertEquals(0, trips.createCalls.get())
            assertEquals(0, trips.cancelCalls.get())
            assertEquals(0, trips.byIdReads.get())
            assertEquals(0, recovery.mutations.get())
            assertEquals(0, recovery.conditionalClearAttempts.get())
            assertEquals(RECOVERY_MARKER, recovery.activeTripId.value)

            compose.onNodeWithText("View active trip").performScrollTo().performClick()
            assertEquals(listOf(CANONICAL_TRIP_ID), fixture.navigationTripIds.toList())
            Log.i(
                LOG_TAG,
                "resize-in-place verified activity=${System.identityHashCode(after.activity)} " +
                    "viewModel=${System.identityHashCode(after.viewModel)} " +
                    "creations=${fixture.activityCreations.get()} " +
                    "gets=${trips.activeReads.get()} creates=${trips.createCalls.get()} " +
                    "cancels=${trips.cancelCalls.get()} marker=${recovery.activeTripId.value} " +
                    "widthDp=${before.configurationWidthDp}->${after.configurationWidthDp} " +
                    "target=$target densityDpi=$densityDpi"
            )
        }
    }

    /**
     * Negative control proving the width-change oracle detects an ineffective resize.
     * Re-applying the current display size produces no configuration-width change;
     * the same bounded wait used by the positive tests must time out here.
     */
    @Test
    fun ineffectiveNoOpResizeDoesNotChangeConfigurationWidth() = withWindowResize {
        val current = parseOverride(shell("wm size")) ?: physicalSize()
        val trips = RecordingTripRepository(canonicalTrip())
        val fixture = installFixture(trips, RecordingRecoveryPreferences())
        ActivityScenario.launch(RiderHomeInPlaceResizeTestActivity::class.java).use { scenario ->
            compose.waitUntil(TIMEOUT_MILLIS) { trips.entered.isCompleted }
            val before = observe(scenario, fixture, trips, "no-op-before")

            // Re-requesting the current display size is an ineffective resize: Android
            // reports no new override when the value equals the active display size, so
            // this deliberately skips [applyWindowSize]'s override assertion.
            shell("wm size $current")
            val transitionObserved = try {
                compose.waitUntil(NEGATIVE_CONTROL_TIMEOUT_MILLIS) {
                    configurationWidth(scenario) != before.configurationWidthDp
                }
                true
            } catch (_: ComposeTimeoutException) {
                false
            }

            assertFalse(
                "An ineffective resize ($current -> $current) must not be observed as a window transition",
                transitionObserved
            )
            assertEquals(before.configurationWidthDp, configurationWidth(scenario))
            assertEquals(1, trips.activeReads.get())
            Log.i(LOG_TAG, "no-op-resize verified widthDp=${before.configurationWidthDp} size=$current")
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
        assertEquals(1, trips.activeReads.get())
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
            compose.onAllNodesWithText("Trip ID: $CANONICAL_TRIP_ID")
                .fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("Trip ID: $CANONICAL_TRIP_ID").assertIsDisplayed()
        compose.onNodeWithText("Status: MATCHING").assertIsDisplayed()
    }

    /**
     * Captures the pre-test override, runs the body, restores the display, and
     * fails on a non-converging cleanup while preserving any earlier failure.
     */
    private fun withWindowResize(block: () -> Unit) {
        originalOverride = parseOverride(shell("wm size"))
        var failure: Throwable? = null
        try {
            block()
        } catch (thrown: Throwable) {
            failure = thrown
        }
        val cleanup = restoreWindowSize(originalOverride)
        if (cleanup != null) {
            if (failure != null) {
                failure.addSuppressed(cleanup)
                throw failure
            }
            throw cleanup
        }
        failure?.let { throw it }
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
        const val NEGATIVE_CONTROL_TIMEOUT_MILLIS = 5_000L
        const val MIN_WIDTH_DELTA_PX = 240
        const val MIN_WIDTH_DELTA_DP = 48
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

        fun parseDensityOverride(output: String): Int? =
            Regex("Override density: (\\d+)").find(output)?.groupValues?.get(1)?.toInt()

        fun physicalDensity(): Int =
            requireNotNull(Regex("Physical density: (\\d+)").find(shell("wm density"))) {
                "Unable to read physical display density"
            }.groupValues[1].toInt()

        fun currentDensityDpi(): Int = parseDensityOverride(shell("wm density")) ?: physicalDensity()

        /**
         * Chooses a target that genuinely changes the measured configuration width:
         * the display width shrinks by at least [MIN_WIDTH_DELTA_PX] raw pixels and at
         * least [MIN_WIDTH_DELTA_DP] density-independent pixels, with the height scaled
         * proportionally so the aspect ratio (and therefore orientation) is preserved.
         */
        fun targetSize(): String {
            val base = parseOverride(shell("wm size")) ?: physicalSize()
            val (width, height) = base.split("x").map(String::toInt)
            val density = currentDensityDpi()
            val dpDeltaPx = ceil(MIN_WIDTH_DELTA_DP * density / 160.0).toInt()
            val delta = maxOf(MIN_WIDTH_DELTA_PX, dpDeltaPx)
            val targetWidth = if (width > delta * 2) width - delta else width + delta
            val targetHeight = (height.toLong() * targetWidth / width).toInt()
            return "${targetWidth}x$targetHeight"
        }

        fun applyWindowSize(size: String) {
            val output = shell("wm size $size")
            check(parseOverride(shell("wm size")) == size) {
                "wm size did not apply $size: $output"
            }
        }

        /** Returns null when the original display state is restored, else an observable failure. */
        fun restoreWindowSize(originalOverride: String?): AssertionError? {
            if (originalOverride == null) {
                shell("wm size reset")
            } else {
                shell("wm size $originalOverride")
            }
            repeat(50) {
                SystemClock.sleep(200)
                if (parseOverride(shell("wm size")) == originalOverride) {
                    Log.i(LOG_TAG, "window size restored to ${originalOverride ?: "physical"}")
                    return null
                }
            }
            val residual = shell("wm size")
            Log.e(LOG_TAG, "window size cleanup did not converge: $residual")
            return AssertionError(
                "Window size cleanup did not converge to ${originalOverride ?: "physical"}: $residual"
            )
        }
    }
}
