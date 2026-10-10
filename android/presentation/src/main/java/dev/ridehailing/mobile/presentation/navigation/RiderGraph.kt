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
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingScreen
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeScreen

/**
 * Type-safe Rider navigation graph (D-W02-01, docs/04 §W4).
 * Registers RiderHome, RiderBooking, and RiderTrip destinations.
 * Invariant: Routes pass stable IDs only, never mutable domain aggregates (ARCH-RH-006).
 */
fun NavGraphBuilder.riderNavGraph(
    onNavigateToBooking: () -> Unit = {},
    onBookRideClick: ((GeoPoint, GeoPoint) -> Unit)? = null
) {
    navigation<RiderGraph>(
        startDestination = RiderHome
    ) {
        composable<RiderHome> {
            RiderHomeScreen(
                onNavigateToBooking = onNavigateToBooking
            )
        }
        composable<RiderBooking> {
            RiderBookingScreen(
                onBookRideClick = onBookRideClick
            )
        }
        composable<RiderTrip> { backStackEntry ->
            val route = backStackEntry.toRoute<RiderTrip>()
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(text = "Rider Trip: ${route.tripId}")
            }
        }
    }
}
