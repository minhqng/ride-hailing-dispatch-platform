package dev.ridehailing.mobile.presentation.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.navigation
import androidx.navigation.toRoute
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingScreen
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingViewModel

/**
 * Type-safe Rider navigation graph (D-W02-01).
 * Registers RiderHome, RiderBooking, and RiderTrip destinations.
 * Invariant: Routes pass stable IDs only, never mutable domain aggregates (ARCH-RH-006).
 *
 * The RiderBooking destination receives its ViewModel factory downward from the
 * application composition root (F1 repair): the graph never reaches upward into
 * the container itself, it only accepts the narrow screen-level factory.
 *
 * Leader W4 glue: reuses D's RiderHome "Book a Ride" navigation seam
 * (onNavigateToBooking) without changing A's booking ownership, factory,
 * idempotency or reconciliation semantics.
 */
fun NavGraphBuilder.riderNavGraph(
    riderBookingViewModelFactory: RiderBookingViewModel.Factory? = null,
    onNavigateToBooking: () -> Unit = {}
) {
    navigation<RiderGraph>(
        startDestination = RiderHome
    ) {
        composable<RiderHome> {
            dev.ridehailing.mobile.presentation.rider.home.RiderHomeScreen(
                onNavigateToBooking = onNavigateToBooking
            )
        }
        composable<RiderBooking> {
            RiderBookingScreen(viewModelFactory = riderBookingViewModelFactory)
        }
        composable<RiderTrip> { backStackEntry ->
            val route = backStackEntry.toRoute<RiderTrip>()
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(text = "Rider Trip: ${route.tripId}")
            }
        }
    }
}
