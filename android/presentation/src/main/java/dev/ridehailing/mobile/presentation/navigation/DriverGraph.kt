package dev.ridehailing.mobile.presentation.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.Composable
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.navigation
import androidx.navigation.toRoute
import dev.ridehailing.mobile.domain.location.LocationServicesChecker
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeScreen
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.driver.offer.DriverOfferScreen
import dev.ridehailing.mobile.presentation.driver.offer.DriverOfferViewModel
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripScreen
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripViewModel

/**
 * Type-safe Driver navigation graph (D-W02-01, D-W10-01).
 * Registers DriverHome, DriverOffer, DriverTrip, and TripDetail destinations.
 * Invariant: Routes pass stable IDs only, never mutable domain aggregates (ARCH-RH-006).
 *
 * P1: the production [LocationServicesChecker] is supplied by `:app` so
 * DriverHome re-observes the real OS Location Services state on resume.
 * Null (tests/previews) preserves the previous behavior: no auto-observation.
 *
 * D-W06-03: production DriverOffer destination constructs the real
 * [DriverOfferViewModel] via [driverOfferViewModelFactory].
 *
 * D-W10-01 / D-W10-05: production DriverTrip destination constructs real
 * [DriverTripViewModel] via [driverTripViewModelFactory].
 */
fun NavGraphBuilder.driverNavGraph(
    driverHomeViewModelFactory: @Composable () -> DriverHomeViewModel,
    locationServicesChecker: LocationServicesChecker? = null,
    driverOfferViewModelFactory: (@Composable (String) -> DriverOfferViewModel)? = null,
    driverTripViewModelFactory: (@Composable (String) -> DriverTripViewModel)? = null,
    onNavigateToTrip: (String) -> Unit = {},
    onNavigateToOffer: () -> Unit = {},
    onSessionEnded: () -> Unit = {},
    onNavigateBack: () -> Unit = {}
) {
    navigation<DriverGraph>(
        startDestination = DriverHome
    ) {
        composable<DriverHome> {
            DriverHomeScreen(
                viewModel = driverHomeViewModelFactory(),
                locationServicesChecker = locationServicesChecker,
                onSessionEnded = onSessionEnded,
                onNavigateToTrip = onNavigateToTrip,
                onNavigateToOffer = onNavigateToOffer
            )
        }
        composable<DriverOffer> { backStackEntry ->
            val route = backStackEntry.toRoute<DriverOffer>()
            val factory = driverOfferViewModelFactory
            if (factory != null) {
                DriverOfferScreen(viewModel = factory(route.tripId))
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(text = "Driver Offer: ${route.tripId}")
                }
            }
        }
        composable<DriverTrip> { backStackEntry ->
            val route = backStackEntry.toRoute<DriverTrip>()
            val factory = driverTripViewModelFactory
            if (factory != null) {
                DriverTripScreen(
                    viewModel = factory(route.tripId),
                    onNavigateBack = onNavigateBack
                )
            } else {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(text = "Driver Trip: ${route.tripId}")
                }
            }
        }
        composable<TripDetail> { backStackEntry ->
            val route = backStackEntry.toRoute<TripDetail>()
            TripDetailContent(route.tripId)
        }
    }
}

/** Existing detail destination content; no Trip authority is inferred from the route. */
@androidx.compose.runtime.Composable
internal fun TripDetailContent(tripId: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text = "Trip Detail: $tripId")
    }
}
