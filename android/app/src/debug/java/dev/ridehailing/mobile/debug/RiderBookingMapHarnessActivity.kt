package dev.ridehailing.mobile.debug

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingScreen
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingViewModel
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Debug-only harness for exercising the W14 map-first Rider Booking experience
 * on a real device/emulator WITHOUT any backend: the real
 * [RiderBookingViewModel] and the real map-first UI run against a local fixture
 * repository whose CreateRide returns a canned snapshot.
 *
 * Excluded from release builds (app/src/debug), same precedent as
 * [DriverPlatformHarnessActivity] and [ProcessKillRecoveryProbeActivity].
 * This harness never ships and never represents backend authority.
 */
class RiderBookingMapHarnessActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RideHailingTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    HarnessBookingScreen()
                }
            }
        }
    }

    @Composable
    private fun HarnessBookingScreen() {
        val factory = remember {
            RiderBookingViewModel.Factory(
                tripRepository = FixtureTripRepository(),
                recoveryPreferencesRepository = FixtureRecoveryRepository()
            )
        }
        RiderBookingScreen(viewModelFactory = factory)
    }

    /** Fixture CreateRide: always succeeds with a deterministic local snapshot. */
    private class FixtureTripRepository : TripRepository {
        val createCalls = AtomicInteger()

        override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.success(null)

        override suspend fun getTripById(tripId: String): Result<TripSnapshot?> =
            Result.success(null)

        override suspend fun createRide(
            pickup: GeoPoint,
            dropoff: GeoPoint,
            idempotencyKey: String
        ): Result<TripSnapshot> {
            createCalls.incrementAndGet()
            return Result.success(
                TripSnapshot(
                    tripId = "fixture-map-trip",
                    state = "MATCHING",
                    statusVersion = 1L,
                    pickup = pickup,
                    dropoff = dropoff,
                    fareAmountMinor = 185_000L,
                    fareCurrency = "VND",
                    matchingRound = 0,
                    createdAt = "2026-11-20T09:00:00Z",
                    lastUpdatedAt = "2026-11-20T09:00:00Z"
                )
            )
        }

        override suspend fun cancelTrip(
            tripId: String,
            expectedVersion: Long
        ): Result<TripSnapshot> =
            Result.failure(UnsupportedOperationException("Harness never cancels"))
    }

    /** In-memory recovery store; the harness never claims backend authority. */
    private class FixtureRecoveryRepository : RecoveryPreferencesRepository {
        private val activeTripIdFlow = MutableStateFlow<String?>(null)

        override val activeTripId: Flow<String?> = activeTripIdFlow
        override val lastRole: Flow<String?> = MutableStateFlow(null)
        override val safeUiPreference: Flow<String?> = MutableStateFlow(null)

        override suspend fun setActiveTripId(tripId: String?) {
            activeTripIdFlow.value = tripId
        }

        override suspend fun setLastRole(role: String?) = Unit

        override suspend fun setSafeUiPreference(preference: String?) = Unit

        override suspend fun clearActiveTripId() {
            activeTripIdFlow.value = null
        }

        override suspend fun clearActiveTripIdIfMatches(expectedTripId: String): Boolean {
            if (activeTripIdFlow.value == expectedTripId) {
                activeTripIdFlow.value = null
                return true
            }
            return false
        }

        override suspend fun clearAll() {
            activeTripIdFlow.value = null
        }
    }
}
