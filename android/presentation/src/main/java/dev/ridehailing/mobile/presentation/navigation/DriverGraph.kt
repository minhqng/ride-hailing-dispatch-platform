package dev.ridehailing.mobile.presentation.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.navigation

/**
 * Technical shell for Driver navigation graph.
 * Concrete Go Online, offer dispatch, and trip execution flows arrive in subsequent weeks.
 */
fun NavGraphBuilder.driverNavGraph() {
    navigation(
        route = NavDestinations.ROUTE_DRIVER_GRAPH,
        startDestination = NavDestinations.ROUTE_DRIVER_ROOT
    ) {
        composable(NavDestinations.ROUTE_DRIVER_ROOT) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(text = "Driver Graph (Foundation Shell)")
            }
        }
    }
}
