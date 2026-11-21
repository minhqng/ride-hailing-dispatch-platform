package dev.ridehailing.mobile.presentation.rider.booking

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.map.RideMapReadiness
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** Debug-only host with normal Activity destruction, production state holder and failing port. */
class BookingRecreationTestActivity : ComponentActivity() {
    override val defaultViewModelProviderFactory: ViewModelProvider.Factory
        get() = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                RiderBookingViewModel(checkNotNull(BookingRecreationFixtures.current)) as T
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val booking: RiderBookingViewModel = viewModel()
            RideHailingTheme {
                RiderBookingScreenContent(
                    booking.uiState.collectAsStateWithLifecycle().value,
                    booking::onAction,
                    mapReadinessOverride = RideMapReadiness.UNAVAILABLE,
                )
            }
        }
    }
}

/** No successful Trip response or authentication is fabricated by this fixture. */
class BookingRecreationRepository : TripRepository {
    val createCalls = AtomicInteger()
    override suspend fun getActiveTrip(): Result<TripSnapshot?> = Result.failure(IOException("Fixture offline"))
    override suspend fun getTripById(tripId: String): Result<TripSnapshot?> = Result.failure(IOException("Fixture offline"))
    override suspend fun createRide(pickup: GeoPoint, dropoff: GeoPoint, idempotencyKey: String): Result<TripSnapshot> {
        createCalls.incrementAndGet()
        return Result.failure(IOException("Fixture offline"))
    }
}

object BookingRecreationFixtures {
    @Volatile var current: BookingRecreationRepository? = null
}
