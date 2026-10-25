package dev.ridehailing.mobile.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import dev.ridehailing.mobile.RideHailingApp
import dev.ridehailing.mobile.di.AppContainer
import dev.ridehailing.mobile.di.DefaultAppContainer
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.navigation.AuthGraph
import dev.ridehailing.mobile.presentation.navigation.DriverGraph
import dev.ridehailing.mobile.presentation.navigation.RiderGraph
import dev.ridehailing.mobile.presentation.navigation.RootDestinationResolver
import dev.ridehailing.mobile.presentation.navigation.authNavGraph
import dev.ridehailing.mobile.presentation.navigation.driverNavGraph
import dev.ridehailing.mobile.presentation.navigation.riderNavGraph
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripViewModel
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingViewModel
import dev.ridehailing.mobile.service.LocationForegroundService

/**
 * Root navigation host in the application composition root (:app).
 * Registers type-safe AuthGraph, RiderGraph, and DriverGraph (D-W02-01).
 * Resolves start destination from authoritative [SessionState] via [RootDestinationResolver] (D-W02-02).
 */
@Composable
fun RideHailingNavHost(
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController(),
    sessionState: SessionState = SessionState.Unauthenticated,
    startDestination: Any = RootDestinationResolver.resolve(sessionState),
    riderHomeViewModelFactory: dev.ridehailing.mobile.presentation.rider.home.RiderHomeViewModel.Factory? = null,
    riderBookingViewModelFactory: RiderBookingViewModel.Factory? = null,
    activeTripViewModelFactoryProvider: ((String) -> RiderActiveTripViewModel.Factory)? = null,
    riderTripHistoryViewModelFactory: dev.ridehailing.mobile.presentation.rider.history.RiderTripHistoryViewModel.Factory? = null,
    appContainer: AppContainer? = null
) {
    val context = LocalContext.current
    val container = remember(appContainer, context) {
        appContainer ?: (context.applicationContext as? RideHailingApp)?.container ?: DefaultAppContainer(context)
    }

    val trackingCoordinator = remember(container) {
        DriverTrackingCoordinator(
            locationSource = container.driverLocationSource,
            uploader = container.driverLocationUploader
        )
    }

    // Production FGS lifecycle (F-05): foreground-only, tied to authorized
    // tracking. Tracking starts only after backend GoOnline success with
    // permission/service prerequisites (ViewModel gates); FGS starts when
    // tracking is Running (foreground, eligible) and stops when tracking
    // leaves Running. No background start, no unrestricted background location.
    val trackingState by trackingCoordinator.trackingState.collectAsStateWithLifecycle()
    val serviceFailure by LocationForegroundService.startFailure.collectAsStateWithLifecycle()
    LaunchedEffect(serviceFailure) {
        serviceFailure?.let { failure ->
            val running = trackingCoordinator.trackingState.value as? TrackingState.Running
            if (running?.sessionId == failure.sessionId) trackingCoordinator.foregroundServiceFailed(failure.message)
        }
    }
    LaunchedEffect(trackingState) {
        when (val s = trackingState) {
            is TrackingState.Running -> {
                try {
                    LocationForegroundService.start(context, s.sessionId)
                } catch (error: Exception) {
                    trackingCoordinator.foregroundServiceFailed(
                        "Location foreground service could not start: ${error.message ?: "platform restriction"}")
                }
            }
            is TrackingState.Stopped,
            is TrackingState.Stopping,
            is TrackingState.Error,
            is TrackingState.RecoveryRequired -> {
                try {
                    if (LocationForegroundService.isServiceRunning.value) {
                        LocationForegroundService.stop(context)
                    }
                } catch (_: Exception) {
                }
            }
            is TrackingState.Starting -> Unit
        }
    }

    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier
    ) {
        authNavGraph(
            onLoginSuccess = { role ->
                when (role) {
                    UserRole.RIDER -> navController.navigate(RiderGraph) {
                        popUpTo(AuthGraph) { inclusive = true }
                    }
                    UserRole.DRIVER -> navController.navigate(DriverGraph) {
                        popUpTo(AuthGraph) { inclusive = true }
                    }
                }
            }
        )
        riderNavGraph(
            riderHomeViewModelFactory = riderHomeViewModelFactory
                ?: dev.ridehailing.mobile.presentation.rider.home.RiderHomeViewModel.Factory(
                    tripRepository = container.tripRepository,
                    recoveryPreferencesRepository = container.recoveryPreferencesRepository
                ),
            riderBookingViewModelFactory = riderBookingViewModelFactory,
            activeTripViewModelFactoryProvider = activeTripViewModelFactoryProvider,
            onNavigateToBooking = {
                navController.navigate(dev.ridehailing.mobile.presentation.navigation.RiderBooking)
            },
            onNavigateToTrip = { tripId ->
                navController.navigate(dev.ridehailing.mobile.presentation.navigation.RiderTrip(tripId))
            },
            onNavigateToHistory = {
                navController.navigate(dev.ridehailing.mobile.presentation.navigation.RiderTripHistory)
            },
            riderTripHistoryViewModelFactory = riderTripHistoryViewModelFactory
        )
        driverNavGraph(
            driverHomeViewModelFactory = {
                viewModel(
                    factory = DriverHomeViewModel.provideFactory(
                        driverRepository = container.driverRepository,
                        driverLocationUploader = container.driverLocationUploader,
                        trackingCoordinator = trackingCoordinator,
                        sessionGrants = container.driverSessionGrants,
                        authRepository = container.authRepository
                    )
                )
            },
            onSessionEnded = {
                navController.navigate(AuthGraph) {
                    popUpTo(DriverGraph) { inclusive = true }
                }
            },
            // P1: production Location Services observation. Without this,
            // DriverHome can never learn the real OS toggle state and
            // canGoOnline stays unreachable on production builds.
            locationServicesChecker = container.locationServicesChecker,
            // D-W06-03: production Offer destination uses the real repository-bound
            // ViewModel. While the backend offer wire is unmapped, the repository
            // fails closed (Unavailable) and the screen surfaces honest Error state.
            driverOfferViewModelFactory = { _ ->
                viewModel(
                    factory = dev.ridehailing.mobile.presentation.driver.offer.DriverOfferViewModel.provideFactory(
                        driverOfferRepository = container.driverOfferRepository
                    )
                )
            },
            driverTripViewModelFactory = { tripId ->
                viewModel(
                    factory = dev.ridehailing.mobile.presentation.driver.trip.DriverTripViewModel.provideFactory(
                        tripId = tripId,
                        driverId = "driver-1",
                        reservationId = "res-1",
                        tripRepository = container.tripRepository,
                        driverRepository = container.driverRepository,
                        trackingCoordinator = trackingCoordinator
                    )
                )
            },
            onNavigateToTrip = { tripId ->
                navController.navigate(dev.ridehailing.mobile.presentation.navigation.DriverTrip(tripId))
            }
        )
    }
}
