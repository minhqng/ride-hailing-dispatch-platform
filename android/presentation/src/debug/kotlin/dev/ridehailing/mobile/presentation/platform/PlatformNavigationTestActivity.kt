package dev.ridehailing.mobile.presentation.platform

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.driver.trip.PickupPinEntry
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.driver.offer.DriverOfferViewModel
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripViewModel
import dev.ridehailing.mobile.presentation.navigation.*
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripViewModel
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingViewModel
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeViewModel
import java.util.concurrent.atomic.AtomicInteger

/** Runs production role graphs and screens with domain ports supplied by instrumentation. */
open class PlatformNavigationTestActivity : ComponentActivity() {
    lateinit var navController: NavHostController
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val fixture = checkNotNull(PlatformNavigationFixtures.current)
        fixture.activityCreations.incrementAndGet()
        setContent {
            RideHailingTheme {
                val nav = rememberNavController()
                SideEffect { navController = nav }
                var opened by rememberSaveable { mutableStateOf(false) }
                NavHost(navController = nav, startDestination = if (fixture.driverRole) DriverGraph else RiderGraph) {
                    riderNavGraph(
                        riderHomeViewModelFactory = RiderHomeViewModel.Factory(fixture.trips, fixture.recovery),
                        riderBookingViewModelFactory = RiderBookingViewModel.Factory(fixture.trips, fixture.recovery),
                        activeTripViewModelFactoryProvider = {
                            RiderActiveTripViewModel.Factory(it, fixture.trips, fixture.recovery)
                        },
                        onNavigateToBooking = { nav.navigate(RiderBooking) },
                        onNavigateToTrip = { nav.navigate(RiderTrip(it)) }
                    )
                    driverNavGraph(
                        driverHomeViewModelFactory = {
                            viewModel(factory = DriverHomeViewModel.provideFactory(
                                fixture.drivers, fixture.uploader, fixture.tracking
                            ))
                        },
                        driverOfferViewModelFactory = {
                            viewModel(factory = DriverOfferViewModel.provideFactory(fixture.offers))
                        },
                        driverTripViewModelFactory = { id ->
                            viewModel(factory = object : ViewModelProvider.Factory {
                                @Suppress("UNCHECKED_CAST")
                                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                                    DriverTripViewModel(
                                        id, DRIVER_ID, RESERVATION_ID, fixture.trips,
                                        fixture.drivers, fixture.tracking
                                    ) as T
                            })
                        },
                        onNavigateToTrip = { nav.navigate(DriverTrip(it)) },
                        onNavigateBack = { nav.popBackStack() }
                    )
                }
                LaunchedEffect(Unit) {
                    if (!opened) {
                        opened = true
                        when (fixture.entry) {
                            PlatformEntry.RIDER_TRIP -> nav.navigate(RiderTrip(TRIP_ID))
                            PlatformEntry.DRIVER_TRIP -> nav.navigate(DriverTrip(TRIP_ID))
                            PlatformEntry.DRIVER_OFFER -> nav.navigate(DriverOffer(TRIP_ID))
                            else -> Unit
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val TRIP_ID = "platform-trip"
        const val DRIVER_ID = "platform-driver"
        const val RESERVATION_ID = "platform-reservation"
    }
}

/** Explicit configChanges host distinguishes real in-place resize from recreation. */
class PlatformInPlaceResizeTestActivity : PlatformNavigationTestActivity()

enum class PlatformEntry { RIDER_HOME, RIDER_TRIP, DRIVER_HOME, DRIVER_TRIP, DRIVER_OFFER }

class PlatformNavigationFixture(
    val entry: PlatformEntry,
    val trips: TripRepository,
    val recovery: RecoveryPreferencesRepository,
    val drivers: DriverRepository,
    val uploader: DriverLocationUploader,
    val tracking: DriverTrackingCoordinator,
    val offers: DriverOfferRepository
) {
    val driverRole = entry in setOf(PlatformEntry.DRIVER_HOME, PlatformEntry.DRIVER_TRIP, PlatformEntry.DRIVER_OFFER)
    val activityCreations = AtomicInteger()
}

object PlatformNavigationFixtures {
    @Volatile var current: PlatformNavigationFixture? = null
}

/** Component regression host: system-bar padding belongs to the scaffold, IME to the PIN entry. */
class PlatformPinInsetsTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RideHailingTheme {
                AppScaffold { padding ->
                    Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
                        PickupPinEntry(expectedLength = 6, onSubmit = { PlatformPinInsetsFixture.submissions.incrementAndGet() })
                    }
                }
            }
        }
    }
}

object PlatformPinInsetsFixture { val submissions = AtomicInteger() }
