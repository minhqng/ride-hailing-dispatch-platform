package dev.ridehailing.mobile.navigation

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dev.ridehailing.mobile.presentation.foundation.FoundationScreen

/**
 * Root navigation host for Ride-Hailing Mobile.
 *
 * Mounts the three canonical subgraphs:
 * - [authGraph] (AuthGraph)
 * - [riderGraph] (RiderGraph)
 * - [driverGraph] (DriverGraph)
 *
 * Uses [startDestination] defaulting to [FoundationRoute] to preserve a neutral
 * entry strategy without fabricating unauthenticated/authenticated role decisions prior
 * to authoritative session resolution (deferred to D-W02-02).
 */
@Composable
fun RideHailingNavHost(
    modifier: Modifier = Modifier,
    startDestination: Any = FoundationRoute
) {
    val navController = rememberNavController()
    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier
    ) {
        composable<FoundationRoute> {
            FoundationScreen()
        }
        authGraph()
        riderGraph()
        driverGraph()
    }
}
