package dev.ridehailing.mobile.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.navigation
import dev.ridehailing.mobile.presentation.foundation.FoundationScreen

/**
 * Driver navigation graph boundary.
 *
 * Technical skeleton for Driver feature destinations (Member D, deferred to
 * later milestones). Currently hosts a structural foundation destination without
 * business semantics.
 */
fun NavGraphBuilder.driverGraph() {
    navigation(
        startDestination = DriverNavRoutes.ROOT,
        route = DriverNavRoutes.GRAPH
    ) {
        composable(DriverNavRoutes.ROOT) {
            FoundationScreen()
        }
    }
}
