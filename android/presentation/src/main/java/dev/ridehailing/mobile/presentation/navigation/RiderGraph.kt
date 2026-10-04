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
 * Technical shell for Rider navigation graph.
 * Concrete booking, matching, and active trip flows arrive in subsequent weeks.
 */
fun NavGraphBuilder.riderNavGraph() {
    navigation(
        route = NavDestinations.ROUTE_RIDER_GRAPH,
        startDestination = NavDestinations.ROUTE_RIDER_ROOT
    ) {
        composable(NavDestinations.ROUTE_RIDER_ROOT) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(text = "Rider Graph (Foundation Shell)")
            }
        }
    }
}
