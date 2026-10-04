package dev.ridehailing.mobile.navigation

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import dev.ridehailing.mobile.presentation.foundation.FoundationScreen
import dev.ridehailing.mobile.presentation.navigation.NavDestinations
import dev.ridehailing.mobile.presentation.navigation.authNavGraph
import dev.ridehailing.mobile.presentation.navigation.driverNavGraph
import dev.ridehailing.mobile.presentation.navigation.riderNavGraph

/**
 * Root navigation host in the application composition root (:app).
 * Registers AuthGraph, RiderGraph, and DriverGraph technical shells with a neutral
 * Foundation start destination.
 */
@Composable
fun RideHailingNavHost(
    modifier: Modifier = Modifier,
    navController: NavHostController = rememberNavController()
) {
    NavHost(
        navController = navController,
        startDestination = NavDestinations.ROUTE_FOUNDATION,
        modifier = modifier
    ) {
        composable(NavDestinations.ROUTE_FOUNDATION) {
            FoundationScreen()
        }
        authNavGraph()
        riderNavGraph()
        driverNavGraph()
    }
}
