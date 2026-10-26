package dev.ridehailing.mobile.presentation.rider.home

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/** Debug-only host; each Activity instance installs the unchanged production screen. */
open class RiderHomeLifecycleTestActivity : ComponentActivity() {
    override val defaultViewModelProviderFactory: ViewModelProvider.Factory
        get() = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val fixture = checkNotNull(RiderHomeLifecycleFixtures.current)
                fixture.viewModelCreations.incrementAndGet()
                return RiderHomeViewModel.Factory(
                    fixture.tripRepository,
                    fixture.recoveryPreferencesRepository
                ).create(modelClass)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fixture = checkNotNull(RiderHomeLifecycleFixtures.current)
        fixture.activityCreations.incrementAndGet()
        setContent {
            RideHailingTheme {
                RiderHomeScreen(onNavigateToTrip = { fixture.navigationTripIds.add(it) })
            }
        }
    }
}

/** Holds dependencies and counters only; Activity and ViewModel references stay in tests. */
class RiderHomeLifecycleFixture(
    val tripRepository: TripRepository,
    val recoveryPreferencesRepository: RecoveryPreferencesRepository
) {
    val viewModelCreations = AtomicInteger()
    val activityCreations = AtomicInteger()
    val navigationTripIds = ConcurrentLinkedQueue<String>()
}

/**
 * Same production screen and fixture bridge, but the manifest declares the
 * window-size configuration changes it handles. A `wm size` change therefore
 * delivers `onConfigurationChanged` instead of recreating the Activity: this
 * is the in-place resize proof (distinct from recreation).
 */
class RiderHomeInPlaceResizeTestActivity : RiderHomeLifecycleTestActivity()

object RiderHomeLifecycleFixtures {
    @Volatile
    var current: RiderHomeLifecycleFixture? = null
}
