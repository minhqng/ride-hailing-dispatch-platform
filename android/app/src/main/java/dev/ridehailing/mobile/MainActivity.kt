package dev.ridehailing.mobile

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.navigation.RideHailingNavHost
import dev.ridehailing.mobile.navigation.StartupRecoveryViewModel
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripViewModel
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingViewModel
import dev.ridehailing.mobile.presentation.rider.history.RiderTripHistoryViewModel
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1001)
        }
        // Production RiderBooking composition (F1 repair): build the narrow
        // screen-level factory once from the application container and supply it
        // downward. No container object travels through composables, and no
        // presentation code reaches upward into :app.
        val container = (application as RideHailingApp).container
        val startupViewModel = ViewModelProvider(
            this,
            StartupRecoveryViewModel.Factory(
                container.sessionProvider,
                container.recoveryPreferencesRepository,
                container.tripRepository,
                container.driverRepository
            )
        )[StartupRecoveryViewModel::class.java]
        val riderHomeViewModelFactory = RiderHomeViewModel.Factory(
            tripRepository = container.tripRepository,
            recoveryPreferencesRepository = container.recoveryPreferencesRepository,
            authRepository = container.authRepository
        )
        val riderBookingViewModelFactory = RiderBookingViewModel.Factory(
            tripRepository = container.tripRepository,
            recoveryPreferencesRepository = container.recoveryPreferencesRepository,
            quoteRepository = container.quoteRepository
        )
        // A-W05 active-trip composition: one narrow per-trip factory bound at
        // navigation time to the canonical RiderTrip(tripId) route. No
        // container object travels through composables.
        val activeTripViewModelFactoryProvider: (String) -> RiderActiveTripViewModel.Factory =
            { tripId ->
                RiderActiveTripViewModel.Factory(
                    tripId = tripId,
                    tripRepository = container.tripRepository,
                    recoveryPreferencesRepository = container.recoveryPreferencesRepository,
                    chatRepository = container.chatRepository,
                    routeRepository = container.routeRepository
                )
            }
        // D-W09-06: read-only trip-activity/history shell composition, same
        // narrow per-screen factory pattern; repositories arrive downward.
        val riderTripHistoryViewModelFactory = RiderTripHistoryViewModel.Factory(
            tripRepository = container.tripRepository,
            recoveryPreferencesRepository = container.recoveryPreferencesRepository
        )
        setContent {
            RideHailingTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val startupPlan by startupViewModel.plan.collectAsStateWithLifecycle()
                    val startupAlreadyApplied by startupViewModel.navigationApplied.collectAsStateWithLifecycle()
                    if (startupPlan == null) {
                        CircularProgressIndicator()
                    } else {
                        RideHailingNavHost(
                            startupPlan = startupPlan,
                            validateStartupPlan = startupViewModel::validateForNavigation,
                            startupAlreadyApplied = startupAlreadyApplied,
                            onStartupApplied = startupViewModel::markNavigationApplied,
                            riderHomeViewModelFactory = riderHomeViewModelFactory,
                            riderBookingViewModelFactory = riderBookingViewModelFactory,
                            activeTripViewModelFactoryProvider = activeTripViewModelFactoryProvider,
                            riderTripHistoryViewModelFactory = riderTripHistoryViewModelFactory
                        )
                    }
                }
            }
        }
    }
}
