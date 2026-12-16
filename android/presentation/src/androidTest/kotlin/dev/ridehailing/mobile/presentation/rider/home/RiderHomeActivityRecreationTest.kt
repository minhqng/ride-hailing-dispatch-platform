package dev.ridehailing.mobile.presentation.rider.home

import android.util.Log
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RiderHomeActivityRecreationTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun confirmedTripAndNavigationSurviveActivityRecreation() {
        val response = CompletableDeferred<Result<TripSnapshot?>>().apply {
            complete(Result.success(canonicalTrip()))
        }
        withHome(response) { scenario, fixture, trips, _ ->
            assertCanonicalTripDisplayed()
            val before = observe(scenario, fixture, trips, "confirmed-before")

            scenario.recreate()

            assertCanonicalTripDisplayed()
            val after = observe(scenario, fixture, trips, "confirmed-after")
            assertRecreatedWithSameViewModel(before, after)
            compose.onNodeWithText(RECOVERY_MARKER).assertDoesNotExist()
            compose.onNodeWithText("Xem chuyến đi").performScrollTo().performClick()
            assertEquals(listOf(CANONICAL_TRIP_ID), fixture.navigationTripIds.toList())
        }
    }

    @Test
    fun recoveringTripSurvivesActivityRecreationWithSameTripIdAndNoSecondBooking() {
        val recoveringTrip = canonicalTrip().copy(state = "RECOVERING")
        val response = CompletableDeferred<Result<TripSnapshot?>>().apply {
            complete(Result.success(recoveringTrip))
        }
        withHome(response) { scenario, fixture, trips, _ ->
            compose.waitUntil(TIMEOUT_MILLIS) {
                compose.onAllNodesWithText(CANONICAL_TRIP_ID)
                    .fetchSemanticsNodes().size == 1
            }
            compose.onNodeWithText(CANONICAL_TRIP_ID).assertIsDisplayed()
            compose.onNodeWithText("Đang khôi phục").assertIsDisplayed()
            val before = observe(scenario, fixture, trips, "recovering-before")

            scenario.recreate()

            compose.waitUntil(TIMEOUT_MILLIS) {
                compose.onAllNodesWithText(CANONICAL_TRIP_ID)
                    .fetchSemanticsNodes().size == 1
            }
            compose.onNodeWithText(CANONICAL_TRIP_ID).assertIsDisplayed()
            compose.onNodeWithText("Đang khôi phục").assertIsDisplayed()
            val after = observe(scenario, fixture, trips, "recovering-after")
            assertRecreatedWithSameViewModel(before, after)

            // D-W11-09 invariants:
            // 1. Same tripId preserved
            assertEquals(CANONICAL_TRIP_ID, (after.viewModel.uiState.value as RiderHomeUiState.Content).activeTripId)
            // 2. Canonical RECOVERING presentation
            assertEquals("RECOVERING", (after.viewModel.uiState.value as RiderHomeUiState.Content).activeTripState)
            // 3. Zero new booking mutations (no second createRide)
            assertEquals(0, trips.createCalls.get())
            // 4. Zero trip cancellations
            assertEquals(0, trips.cancelCalls.get())
            // 5. Navigate to active trip retains canonical tripId
            compose.onNodeWithText("Xem chuyến đi").performScrollTo().performClick()
            assertEquals(listOf(CANONICAL_TRIP_ID), fixture.navigationTripIds.toList())
        }
    }

    @Test
    fun originalPendingReadDeliversToRecreatedActivity() {
        val response = CompletableDeferred<Result<TripSnapshot?>>()
        withHome(response) { scenario, fixture, trips, _ ->
            compose.onNodeWithText("Đang tải trang chủ…").assertIsDisplayed()
            val before = observe(scenario, fixture, trips, "pending-before")
            assertEquals(0, trips.completedReads.get())

            scenario.recreate()

            compose.onNodeWithText("Đang tải trang chủ…").assertIsDisplayed()
            val after = observe(scenario, fixture, trips, "pending-after")
            assertRecreatedWithSameViewModel(before, after)
            assertEquals(0, trips.completedReads.get())
            assertTrue(response.complete(Result.success(canonicalTrip())))

            assertCanonicalTripDisplayed()
            assertEquals(1, trips.completedReads.get())
        }
    }

    @Test
    fun failedReadKeepsMarkerUnconfirmedAcrossActivityRecreation() {
        val response = CompletableDeferred<Result<TripSnapshot?>>().apply {
            complete(Result.failure(IOException("Canonical read unavailable")))
        }
        withHome(response) { scenario, fixture, trips, _ ->
            assertCheckingDisplayed()
            val before = observe(scenario, fixture, trips, "unconfirmed-before")
            assertUnconfirmed(before.viewModel)

            scenario.recreate()

            assertCheckingDisplayed()
            val after = observe(scenario, fixture, trips, "unconfirmed-after")
            assertRecreatedWithSameViewModel(before, after)
            assertUnconfirmed(after.viewModel)
            assertTrue(fixture.navigationTripIds.isEmpty())
        }
    }

    private fun withHome(
        response: CompletableDeferred<Result<TripSnapshot?>>,
        assertions: (
            ActivityScenario<RiderHomeLifecycleTestActivity>,
            RiderHomeLifecycleFixture,
            RecordingTripRepository,
            RecordingRecoveryPreferences
        ) -> Unit
    ) {
        val trips = RecordingTripRepository(response)
        val recovery = RecordingRecoveryPreferences()
        val fixture = RiderHomeLifecycleFixture(trips, recovery)
        check(RiderHomeLifecycleFixtures.current == null)
        RiderHomeLifecycleFixtures.current = fixture
        try {
            ActivityScenario.launch(RiderHomeLifecycleTestActivity::class.java).use { scenario ->
                compose.waitUntil(TIMEOUT_MILLIS) { trips.entered.isCompleted }
                assertions(scenario, fixture, trips, recovery)
                compose.waitForIdle()
                assertEquals(1, fixture.viewModelCreations.get())
                assertTrue(trips.activeReads.get() >= 1)
                assertEquals(trips.activeReads.get(), trips.completedReads.get())
            }
            assertEquals(0, trips.createCalls.get())
            assertEquals(0, trips.cancelCalls.get())
            assertEquals(0, trips.byIdReads.get())
            assertEquals(0, recovery.mutations.get())
            assertEquals(0, recovery.conditionalClearAttempts.get())
            assertEquals(RECOVERY_MARKER, recovery.activeTripId.value)
            Log.i(
                LOG_TAG,
                "verified creates=${fixture.viewModelCreations.get()} " +
                    "gets=${trips.activeReads.get()} completed=${trips.completedReads.get()} " +
                    "createRide=${trips.createCalls.get()} cancel=${trips.cancelCalls.get()} " +
                    "byId=${trips.byIdReads.get()} markerMutations=${recovery.mutations.get()} " +
                    "conditionalClears=${recovery.conditionalClearAttempts.get()} " +
                    "marker=${recovery.activeTripId.value}"
            )
        } finally {
            // The scenario's use block closes before the fixture bridge is cleared.
            RiderHomeLifecycleFixtures.current = null
        }
    }

    private fun observe(
        scenario: ActivityScenario<RiderHomeLifecycleTestActivity>,
        fixture: RiderHomeLifecycleFixture,
        trips: RecordingTripRepository,
        phase: String
    ): Observation {
        // GET entry proves the production composition already created the ViewModel.
        assertTrue(trips.entered.isCompleted)
        assertEquals(1, fixture.viewModelCreations.get())
        lateinit var observation: Observation
        scenario.onActivity { activity ->
            observation = Observation(
                activity,
                ViewModelProvider(activity)[RiderHomeViewModel::class.java]
            )
        }
        assertEquals(1, fixture.viewModelCreations.get())
        // AutoRefresh runs immediately on re-entry after recreation, so a second
        // idempotent GET is expected; concurrent duplicates remain forbidden by
        // the ViewModel's loadInFlight guard.
        assertTrue(trips.activeReads.get() >= 1)
        Log.i(
            LOG_TAG,
            "$phase activity=${System.identityHashCode(observation.activity)} " +
                "viewModel=${System.identityHashCode(observation.viewModel)} " +
                "creates=${fixture.viewModelCreations.get()} gets=${trips.activeReads.get()}"
        )
        return observation
    }

    private fun assertRecreatedWithSameViewModel(before: Observation, after: Observation) {
        assertNotSame("Activity must actually be replaced", before.activity, after.activity)
        assertSame("The real ViewModel must survive recreation", before.viewModel, after.viewModel)
    }

    private fun assertCanonicalTripDisplayed() {
        compose.waitUntil(TIMEOUT_MILLIS) {
            compose.onAllNodesWithText(CANONICAL_TRIP_ID)
                .fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText(CANONICAL_TRIP_ID).assertIsDisplayed()
        compose.onNodeWithText("Đang tìm tài xế").assertIsDisplayed()
    }

    private fun assertCheckingDisplayed() {
        compose.waitUntil(TIMEOUT_MILLIS) {
            compose.onAllNodesWithText("Đang kết nối để kiểm tra chuyến đi…")
                .fetchSemanticsNodes().size == 1
        }
        compose.onNodeWithText("Đang kết nối để kiểm tra chuyến đi…").assertIsDisplayed()
        compose.onNodeWithText(RECOVERY_MARKER).assertIsDisplayed()
        compose.onAllNodes(hasText("Trạng thái:", substring = true)).assertCountEquals(0)
        compose.onNodeWithText("Xem chuyến đi").assertDoesNotExist()
        compose.onNodeWithText("Đặt xe").assertDoesNotExist()
    }

    private fun assertUnconfirmed(viewModel: RiderHomeViewModel) {
        val state = viewModel.uiState.value as RiderHomeUiState.Content
        assertEquals(RECOVERY_MARKER, state.activeTripId)
        assertNull(state.activeTripState)
        assertTrue(state.isCheckingActiveTrip)
    }

    private data class Observation(
        val activity: RiderHomeLifecycleTestActivity,
        val viewModel: RiderHomeViewModel
    )

    private class RecordingTripRepository(
        private val response: CompletableDeferred<Result<TripSnapshot?>>
    ) : TripRepository {
        val entered = CompletableDeferred<Unit>()
        val activeReads = AtomicInteger()
        val completedReads = AtomicInteger()
        val createCalls = AtomicInteger()
        val cancelCalls = AtomicInteger()
        val byIdReads = AtomicInteger()

        override suspend fun getActiveTrip(): Result<TripSnapshot?> {
            activeReads.incrementAndGet()
            entered.complete(Unit)
            return response.await().also { completedReads.incrementAndGet() }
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
        const val TIMEOUT_MILLIS = 10_000L
        const val LOG_TAG = "RiderHomeLifecycleProof"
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
    }
}
