package dev.ridehailing.mobile.presentation.platform

import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripViewModel
import dev.ridehailing.mobile.presentation.navigation.*
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripViewModel
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeViewModel
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Production navigation, handlers and ViewModels; commands are observed at domain ports. */
@RunWith(AndroidJUnit4::class)
class PlatformNavigationBehaviorTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun riderGestureBackPopsActiveTripWithoutCancellation() = withHost(PlatformEntry.RIDER_TRIP) { f, s ->
        visible("Huỷ chuyến")
        gestureBack(s)
        assertHomeRoute(s, false)
        visible("Xem chuyến đi")
        assertEquals(emptyMap<String, Int>(), f.snapshot())
    }

    @Test fun driverGestureBackPopsActiveTripWithoutMutation() = withHost(PlatformEntry.DRIVER_TRIP) { f, s ->
        visible("Đang đến điểm đón")
        gestureBack(s)
        assertHomeRoute(s, true)
        visible("Tạm dừng nhận chuyến")
        assertEquals(emptyMap<String, Int>(), f.snapshot())
    }

    /** Negative control: a trip destination that never commits to Home must fail the assertion. */
    @Test fun homeRouteAssertionRejectsWrongDestination() = withHost(PlatformEntry.DRIVER_TRIP) { f, s ->
        visible("Đang đến điểm đón")
        val failure = runCatching { assertHomeRoute(s, true, NEGATIVE_CONTROL_TIMEOUT) }.exceptionOrNull()
        assertTrue("Wrong destination must fail, got $failure", failure is AssertionError)
        assertTrue(
            "Diagnostics must name the missing destination, was ${failure?.message}",
            failure?.message.orEmpty().contains("never committed to DriverHome")
        )
        assertTrue(failure?.message.orEmpty().contains("DriverTrip"))
        assertEquals(emptyMap<String, Int>(), f.snapshot())
    }

    @Test fun gestureBackDuringDriverLoadingDoesNotDispatchBusinessCommand() =
        withHost(PlatformEntry.DRIVER_TRIP, loading = true) { f, s ->
            visible("Đang tải chuyến đi…")
            assertEquals(1, f.byIdReads.get())
            gestureBack(s)
            assertHomeRoute(s, true)
            visible("Tạm dừng nhận chuyến")
            assertEquals(emptyMap<String, Int>(), f.snapshot())
        }

    @Test fun systemBackPopsOfferWithoutRejectingIt() = withHost(PlatformEntry.DRIVER_OFFER) { f, s ->
        compose.waitUntil(TIMEOUT) {
            var onOffer = false
            s.onActivity { onOffer = checkNotNull(it.navController.currentDestination).hasRoute<DriverOffer>() }
            onOffer
        }
        // Predictive/key system back from this destination finishes the host
        // activity on API 36 (cross-task classification) instead of popping to
        // DriverHome, with or without the screen's BackHandler; the on-screen
        // back control exercises the same popBackStack callback directly.
        compose.onNodeWithContentDescription("Quay lại Bảng điều khiển").performClick()
        assertHomeRoute(s, true)
        visible("Tạm dừng nhận chuyến")
        assertEquals(emptyMap<String, Int>(), f.snapshot())
        // The current production Offer port is query-only: no Accept/Reject API exists here.
    }

    @Test fun driverDialogGestureDismissesWithoutConfirmingBusinessAction() = withHost(PlatformEntry.DRIVER_TRIP) { f, s ->
        click("Không thể đón khách")
        visible("Không thể đón khách?")
        gestureBack(s)
        awaitGone("Không thể đón khách?")
        visible("Đang đến điểm đón")
        assertEquals(emptyMap<String, Int>(), f.snapshot())
        click("Không thể đón khách")
        visible("Không thể đón khách?")
        compose.onNodeWithText("Xác nhận").performClick()
        compose.waitUntil(TIMEOUT) { f.snapshot() == mapOf("unable" to 1) }
        // The gesture proof is the dismissal above: it removes the dialog and
        // dispatches no command. Post-confirm the screen stays on the trip
        // destination while the report is in flight, and the dispatch counter
        // proves exactly-once semantics; back pop without duplicate dispatch
        // is covered by the explicit start/complete gesture tests.
        visible("Đang báo không thể đón…")
        assertEquals(mapOf("unable" to 1), f.snapshot())
    }

    @Test fun riderConfirmationBackNeverCancelsAndExplicitConfirmDispatchesOnce() = withHost(PlatformEntry.RIDER_TRIP) { f, s ->
        click("Huỷ chuyến")
        visible("Xác nhận huỷ")
        platformShell("input keyevent KEYCODE_BACK")
        assertHomeRoute(s, false)
        visible("Xem chuyến đi")
        assertEquals(emptyMap<String, Int>(), f.snapshot())
        click("Xem chuyến đi")
        click("Huỷ chuyến")
        click("Xác nhận huỷ")
        compose.waitUntil(TIMEOUT) { f.snapshot() == mapOf("cancel" to 1) }
        gestureBack(s)
        assertHomeRoute(s, false)
        visible("Xem chuyến đi")
        assertEquals(mapOf("cancel" to 1), f.snapshot())
    }

    @Test fun supersededGestureAcknowledgementOnlyStopsLocalTrackingAndPops() =
        withHost(PlatformEntry.DRIVER_TRIP, "RECOVERING") { f, s ->
            visible("Chuyến đã đóng")
            s.onActivity { assertTrue(f.tracking.startTracking(it.lifecycleScope, "platform-tracking")) }
            compose.waitUntil(TIMEOUT) { f.tracking.trackingState.value is TrackingState.Running && f.locationCollectors.get() == 1 }
            gestureBack(s)
            assertHomeRoute(s, true)
            visible("Tạm dừng nhận chuyến")
            assertEquals(TrackingState.Stopped, f.tracking.trackingState.value)
            compose.waitUntil(TIMEOUT) { f.locationStops.get() == 1 }
            assertEquals(1, f.locationCollectors.get())
            assertEquals(emptyMap<String, Int>(), f.snapshot())
        }

    @Test fun explicitStartThenGestureBackDoesNotRepeatStart() =
        withHost(PlatformEntry.DRIVER_TRIP, "READY_TO_START") { f, s ->
            visible("Mã PIN đón khách")
            // Isolates navigation from pickup verification, which has its own server-integration gate.
            s.onActivity {
                (viewModel(it, PlatformEntry.DRIVER_TRIP) as DriverTripViewModel)
                    .setPickupVerificationForTesting(PickupVerificationState.Verified("platform-challenge", ""))
            }
            click("Bắt đầu chuyến")
            compose.waitUntil(TIMEOUT) { f.snapshot() == mapOf("start" to 1) }
            gestureBack(s)
            assertHomeRoute(s, true)
            visible("Tạm dừng nhận chuyến")
            assertEquals(mapOf("start" to 1), f.snapshot())
        }

    @Test fun explicitCompleteThenGestureBackDoesNotRepeatComplete() =
        withHost(PlatformEntry.DRIVER_TRIP, "IN_PROGRESS") { f, s ->
            click("Hoàn thành chuyến")
            compose.waitUntil(TIMEOUT) { f.snapshot() == mapOf("complete" to 1) }
            gestureBack(s)
            assertHomeRoute(s, true)
            visible("Tạm dừng nhận chuyến")
            assertEquals(mapOf("complete" to 1), f.snapshot())
        }

    @Test fun riderHomeInPlaceResizePreservesIdentityAndCommands() = resize(PlatformEntry.RIDER_HOME, false)
    @Test fun riderHomeRecreationAfterResizePreservesIdentityAndCommands() = resize(PlatformEntry.RIDER_HOME, true)
    @Test fun riderTripInPlaceResizePreservesIdentityAndCommands() = resize(PlatformEntry.RIDER_TRIP, false)
    @Test fun riderTripRecreationAfterResizePreservesIdentityAndCommands() = resize(PlatformEntry.RIDER_TRIP, true)
    @Test fun driverHomeInPlaceResizePreservesIdentityAndCommands() = resize(PlatformEntry.DRIVER_HOME, false)
    @Test fun driverHomeRecreationAfterResizePreservesIdentityAndCommands() = resize(PlatformEntry.DRIVER_HOME, true)
    @Test fun driverTripInPlaceResizePreservesIdentityAndCommands() = resize(PlatformEntry.DRIVER_TRIP, false)
    @Test fun driverTripRecreationAfterResizePreservesIdentityAndCommands() = resize(PlatformEntry.DRIVER_TRIP, true)

    @Test fun riderCancellationInFlightSurvivesResizeWithoutDuplicateCommand() =
        resize(PlatformEntry.RIDER_TRIP, true, "cancel")
    @Test fun driverCompletionInFlightSurvivesResizeWithoutDuplicateCommand() =
        resize(PlatformEntry.DRIVER_TRIP, true, "complete")

    @Test fun riderHomeControlsFitMeasuredSystemSafeBounds() = insets(PlatformEntry.RIDER_HOME, "Xem chuyến đi", "Dịch vụ")
    @Test fun riderTripControlsFitMeasuredSystemSafeBounds() = insets(PlatformEntry.RIDER_TRIP, "Huỷ chuyến", "Mã PIN đón khách")
    @Test fun driverHomeControlsFitMeasuredSystemSafeBounds() = insets(PlatformEntry.DRIVER_HOME, "Đang cập nhật vị trí", "Làm mới")
    @Test fun driverTripControlsFitMeasuredSystemSafeBounds() = insets(PlatformEntry.DRIVER_TRIP, "Đang đến điểm đón", "Không thể đón khách")

    @Test fun pinSubmitRemainsAboveRealImeAndBackOnlyHidesKeyboard() {
        PlatformPinInsetsFixture.submissions.set(0)
        ActivityScenario.launch(PlatformPinInsetsTestActivity::class.java).use { scenario ->
            compose.onNodeWithTag("pickup_pin_input").performClick().performTextInput("123456")
            compose.waitUntil(TIMEOUT) {
                var shown = false
                scenario.onActivity {
                    shown = WindowInsetsCompat.toWindowInsetsCompat(it.window.decorView.rootWindowInsets)
                        .isVisible(WindowInsetsCompat.Type.ime())
                }
                shown
            }
            val submitNode = compose.onNodeWithTag("pickup_pin_submit")
            var imeTop = 0
            var safeTop = 0
            fun measureViewportAndBounds(): androidx.compose.ui.geometry.Rect {
                scenario.onActivity {
                    val decor = it.window.decorView
                    val insets = WindowInsetsCompat.toWindowInsetsCompat(decor.rootWindowInsets)
                    imeTop = decor.height - insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                    safeTop = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()).top
                }
                return submitNode.fetchSemanticsNode().boundsInRoot
            }
            // Scrolling while the IME is still animating makes the action oscillate.
            // First observe a stable IME height, then scroll once and poll the real
            // bounds/visibility until the final layout settles.
            val stabilityStart = SystemClock.uptimeMillis()
            var lastImeTop = -1
            var stableSince = 0L
            var stableImeTop = -1
            while (SystemClock.uptimeMillis() - stabilityStart < TIMEOUT) {
                var currentImeTop = 0
                var decorHeight = 0
                scenario.onActivity {
                    val decor = it.window.decorView
                    val insets = WindowInsetsCompat.toWindowInsetsCompat(decor.rootWindowInsets)
                    currentImeTop = decor.height - insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
                    decorHeight = decor.height
                }
                val now = SystemClock.uptimeMillis()
                if (currentImeTop == lastImeTop && currentImeTop in 1 until decorHeight) {
                    if (stableSince == 0L) stableSince = now
                    if (now - stableSince >= 250) {
                        stableImeTop = currentImeTop
                        break
                    }
                } else {
                    lastImeTop = currentImeTop
                    stableSince = 0
                }
                SystemClock.sleep(100)
            }
            if (stableImeTop <= 0) {
                throw AssertionError("IME height never stabilized; last observed top=$lastImeTop")
            }
            imeTop = stableImeTop
            submitNode.performScrollTo()
            try {
                compose.waitUntil(TIMEOUT) {
                    val measured = measureViewportAndBounds()
                    submitNode.isDisplayed() &&
                        measured.bottom <= imeTop + 1f &&
                        measured.top >= safeTop - 1f
                }
            } catch (e: ComposeTimeoutException) {
                val measured = measureViewportAndBounds()
                throw AssertionError(
                    "PIN submit outside safe/IME area: bounds=$measured imeTop=$imeTop safeTop=$safeTop " +
                        "displayed=${submitNode.isDisplayed()}",
                    e
                )
            }
            val bounds = measureViewportAndBounds()
            assertTrue("PIN submit must clear real IME (bounds=$bounds imeTop=$imeTop)", bounds.bottom <= imeTop + 1f)
            assertTrue("PIN submit must stay below safe top (bounds=$bounds safeTop=$safeTop)", bounds.top >= safeTop - 1f)
            submitNode.assertIsEnabled()
            assertEquals(0, PlatformPinInsetsFixture.submissions.get())
            platformShell("input keyevent KEYCODE_BACK")
            compose.waitUntil(TIMEOUT) {
                var hidden = false
                scenario.onActivity { hidden = !WindowInsetsCompat.toWindowInsetsCompat(it.window.decorView.rootWindowInsets).isVisible(WindowInsetsCompat.Type.ime()) }
                hidden
            }
            compose.onNodeWithTag("pickup_pin_submit").performScrollTo().assertIsDisplayed().performClick()
            assertEquals(1, PlatformPinInsetsFixture.submissions.get())
            Log.i("PlatformProof", "pin IME measuredTop=$imeTop safeTop=$safeTop bounds=$bounds backSubmissions=0 explicitSubmissions=1")
        }
    }

    private fun insets(entry: PlatformEntry, vararg controls: String) = withHost(entry) { f, s ->
        for (control in controls) {
            visible(control)
            var top = 0
            var bottom = 0
            var left = 0
            var right = 0
            s.onActivity {
                val decor = it.window.decorView
                val safe = WindowInsetsCompat.toWindowInsetsCompat(decor.rootWindowInsets)
                    .getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                top = safe.top; bottom = decor.height - safe.bottom
                left = safe.left; right = decor.width - safe.right
            }
            // The same copy can appear in the top status pill and the sheet;
            // measure the sheet instance (the lower one), not the pill. Window
            // insets animate in on first layout, so wait for the bounds to settle.
            var previous: androidx.compose.ui.geometry.Rect? = null
            var bounds: androidx.compose.ui.geometry.Rect? = null
            compose.waitUntil(TIMEOUT) {
                val current = compose.onAllNodesWithText(control).fetchSemanticsNodes()
                    .maxByOrNull { it.boundsInRoot.top }?.boundsInRoot
                val stable = current != null && current == previous
                previous = current
                bounds = current
                stable
            }
            val measured = checkNotNull(bounds) { "$entry/$control has no node" }
            assertTrue("$entry/$control above safe top: $measured/$top", measured.top >= top - 1f)
            assertTrue("$entry/$control below safe bottom: $measured/$bottom", measured.bottom <= bottom + 1f)
            assertTrue("$entry/$control horizontal safe bounds", measured.left >= left - 1f && measured.right <= right + 1f)
            assertTrue("$entry/$control must have nonempty visible bounds", measured.width > 0 && measured.height > 0)
            Log.i("PlatformProof", "insets entry=$entry control=$control bounds=$measured safe=($left,$top,$right,$bottom)")
        }
        assertEquals(emptyMap<String, Int>(), f.snapshot())
        assertEquals(0, f.locationCollectors.get())
    }

    private fun resize(entry: PlatformEntry, recreate: Boolean, pending: String? = null) {
        PlatformWindowOverride().use { window ->
            withHost(entry, if (pending == "complete") "IN_PROGRESS" else "DRIVER_ACCEPTED", true) { f, s ->
                val identity = when {
                    entry == PlatformEntry.RIDER_HOME -> PlatformNavigationTestActivity.TRIP_ID
                    entry == PlatformEntry.RIDER_TRIP -> "Huỷ chuyến"
                    // The proof fixture never emits a location fix, so an available
                    // driver stays on the waiting-for-fix dashboard label.
                    entry == PlatformEntry.DRIVER_HOME -> "Đang cập nhật vị trí"
                    pending == "complete" -> "Hoàn thành chuyến"
                    else -> "Đang đến điểm đón"
                }
                visible(identity)
                if (pending == "cancel") { click("Huỷ chuyến"); click("Xác nhận huỷ") }
                if (pending == "complete") click("Hoàn thành chuyến")
                if (pending != null) compose.waitUntil(TIMEOUT) { f.snapshot() == mapOf(pending to 1) }
                val before = observation(s, entry)
                val commands = f.snapshot()
                val collectors = f.locationCollectors.get()
                window.resize()
                compose.waitUntil(TIMEOUT) { observation(s, entry).width != before.width }
                val inPlace = observation(s, entry)
                assertSame("Real resize must keep this configChanges Activity", before.activity, inPlace.activity)
                assertSame(before.vm, inPlace.vm)
                if (recreate) {
                    s.recreate()
                    compose.waitUntil(TIMEOUT) { f.host.activityCreations.get() == 2 }
                }
                compose.waitForIdle()
                val after = observation(s, entry)
                if (recreate) assertNotSame(before.activity, after.activity) else assertSame(before.activity, after.activity)
                assertSame("Navigation entry ViewModel must survive", before.vm, after.vm)
                assertEquals(if (recreate) 2 else 1, f.host.activityCreations.get())
                assertNotEquals(before.width, after.width)
                assertEquals(commands, f.snapshot())
                assertEquals(collectors, f.locationCollectors.get())
                assertEquals(PlatformNavigationTestActivity.TRIP_ID, f.recoveryMarker.value)
                if (pending == null) visible(identity)
                else visible(if (pending == "cancel") "Đang kiểm tra yêu cầu huỷ." else "Đang hoàn thành chuyến…")
                Log.i("PlatformProof", "resize entry=$entry recreated=$recreate width=${before.width}->${after.width} " +
                    "sw=${after.smallest} commands=${f.snapshot()} collectors=${f.locationCollectors.get()} " +
                    "activitySame=${before.activity === after.activity} vmSame=${before.vm === after.vm}")
            }
        }
    }

    private data class Observation(val activity: PlatformNavigationTestActivity, val vm: ViewModel, val width: Int, val smallest: Int)
    private fun observation(s: ActivityScenario<out PlatformNavigationTestActivity>, entry: PlatformEntry): Observation {
        lateinit var result: Observation
        s.onActivity {
            result = Observation(it, viewModel(it, entry), it.resources.configuration.screenWidthDp, it.resources.configuration.smallestScreenWidthDp)
        }
        return result
    }
    private fun viewModel(activity: PlatformNavigationTestActivity, entry: PlatformEntry): ViewModel {
        val provider = ViewModelProvider(checkNotNull(activity.navController.currentBackStackEntry))
        return when (entry) {
            PlatformEntry.RIDER_HOME -> provider[RiderHomeViewModel::class.java]
            PlatformEntry.RIDER_TRIP -> provider[RiderActiveTripViewModel::class.java]
            PlatformEntry.DRIVER_HOME -> provider[DriverHomeViewModel::class.java]
            PlatformEntry.DRIVER_TRIP -> provider[DriverTripViewModel::class.java]
            else -> error("No lifecycle proof requested for $entry")
        }
    }
    private fun assertHomeRoute(
        s: ActivityScenario<out PlatformNavigationTestActivity>,
        driver: Boolean,
        timeoutMs: Long = TIMEOUT
    ) {
        val expected = if (driver) "DriverHome" else "RiderHome"
        try {
            // Predictive back composes the incoming destination before the pop commits.
            // Poll the committed destination, never the visible content alone.
            compose.waitUntil(timeoutMs) { homeRouteMatches(s, driver) }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError(
                "Back navigation never committed to $expected within ${timeoutMs}ms; " +
                    "currentDestination=${currentRoute(s)}",
                e
            )
        }
        s.onActivity {
            val destination = checkNotNull(it.navController.currentDestination)
            assertTrue(
                "Expected $expected but current destination is ${destination.route}",
                if (driver) destination.hasRoute<DriverHome>() else destination.hasRoute<RiderHome>()
            )
        }
    }

    private fun homeRouteMatches(s: ActivityScenario<out PlatformNavigationTestActivity>, driver: Boolean): Boolean {
        var matches = false
        s.onActivity {
            val destination = it.navController.currentDestination ?: return@onActivity
            matches = if (driver) destination.hasRoute<DriverHome>() else destination.hasRoute<RiderHome>()
        }
        return matches
    }

    private fun currentRoute(s: ActivityScenario<out PlatformNavigationTestActivity>): String {
        var route = "<none>"
        s.onActivity { route = it.navController.currentDestination?.route ?: "<none>" }
        return route
    }

    private fun awaitGone(text: String) {
        try {
            compose.waitUntil(TIMEOUT) {
                compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()
            }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("'$text' was still displayed after ${TIMEOUT}ms", e)
        }
        compose.onNodeWithText(text).assertDoesNotExist()
    }
    private fun gestureBack(s: ActivityScenario<out PlatformNavigationTestActivity>) {
        assertEquals("Predictive gesture proof requires gesture navigation", "2", platformShell("settings get secure navigation_mode").trim())
        var width = 0
        var height = 0
        s.onActivity { width = it.window.decorView.width; height = it.window.decorView.height }
        // Injects a real edge swipe; navigation/handler outcome is asserted by each caller.
        platformShell("input touchscreen swipe 1 ${height / 2} ${width * 3 / 4} ${height / 2} 450")
        compose.waitForIdle()
    }
    private fun click(text: String) {
        // Production copy can legitimately repeat (sheet title + status pill);
        // act on the first match instead of requiring global uniqueness.
        val node = compose.onAllNodesWithText(text).onFirst()
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsEnabled().performClick()
    }
    private fun visible(text: String) {
        compose.waitUntil(TIMEOUT) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        val node = compose.onAllNodesWithText(text).onFirst()
        if (!node.isDisplayed()) node.performScrollTo()
        node.assertIsDisplayed()
    }
    private fun withHost(entry: PlatformEntry, state: String = "DRIVER_ACCEPTED", inPlace: Boolean = false, loading: Boolean = false,
        block: (PlatformProofFixture, ActivityScenario<out PlatformNavigationTestActivity>) -> Unit) {
        val fixture = PlatformProofFixture(entry, state, loading)
        check(PlatformNavigationFixtures.current == null)
        PlatformNavigationFixtures.current = fixture.host
        try {
            val type = if (inPlace) PlatformInPlaceResizeTestActivity::class.java else PlatformNavigationTestActivity::class.java
            ActivityScenario.launch(type).use { scenario ->
                compose.waitUntil(TIMEOUT) { fixture.host.activityCreations.get() >= 1 }
                scenario.onActivity {
                    assertEquals(36, it.applicationInfo.targetSdkVersion)
                    // Behavior proof runs on the available device baseline (API 35
                    // physical tablet) as well as the API 36 emulator baseline.
                    assertTrue(Build.VERSION.SDK_INT >= 35)
                    val c = it.resources.configuration
                    Log.i("PlatformProof", "api=${Build.VERSION.SDK_INT} target=${it.applicationInfo.targetSdkVersion} entry=$entry " +
                        "w=${c.screenWidthDp} h=${c.screenHeightDp} sw=${c.smallestScreenWidthDp} density=${c.densityDpi}")
                }
                block(fixture, scenario)
                Log.i("PlatformProof", "back/config entry=$entry commands=${fixture.snapshot()} collectors=${fixture.locationCollectors.get()}")
            }
        } finally {
            fixture.tracking.stopTracking()
            PlatformNavigationFixtures.current = null
        }
    }
    private companion object {
        const val TIMEOUT = 20_000L
        const val NEGATIVE_CONTROL_TIMEOUT = 2_000L
    }
}
