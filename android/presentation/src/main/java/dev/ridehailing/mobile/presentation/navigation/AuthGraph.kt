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
 * Technical shell for Auth navigation graph.
 * Concrete auth flows and token lifecycle are deferred to later weeks.
 */
fun NavGraphBuilder.authNavGraph() {
    navigation(
        route = NavDestinations.ROUTE_AUTH_GRAPH,
        startDestination = NavDestinations.ROUTE_AUTH_ROOT
    ) {
        composable(NavDestinations.ROUTE_AUTH_ROOT) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(text = "Auth Graph (Foundation Shell)")
            }
        }
    }
}
