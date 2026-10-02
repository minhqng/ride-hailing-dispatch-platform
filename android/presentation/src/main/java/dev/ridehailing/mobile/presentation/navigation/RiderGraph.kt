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

/**
 * Type-safe Rider navigation graph (D-W02-01).
 * Registers RiderHome, RiderBooking, and RiderTrip destinations.
 * Invariant: Routes pass stable IDs only, never mutable domain aggregates (ARCH-RH-006).
 */
fun NavGraphBuilder.riderNavGraph() {
    navigation<RiderGraph>(
        startDestination = RiderHome
    ) {
        composable<RiderHome> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(text = "Rider Home (Shell)")
            }
        }
        composable<RiderBooking> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(text = "Rider Booking (Shell)")
            }
        }
        composable<RiderTrip> { backStackEntry ->
            val route = backStackEntry.toRoute<RiderTrip>()
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(text = "Rider Trip: ${route.tripId}")
            }
        }
    }
}
