package dev.ridehailing.mobile.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.navigation
import dev.ridehailing.mobile.presentation.foundation.FoundationScreen

/**
 * Rider navigation graph boundary.
 *
 * Technical skeleton for Rider feature destinations (co-owned with Member A,
 * deferred to later milestones). Currently hosts a structural foundation destination
 * without business semantics.
 */
fun NavGraphBuilder.riderGraph() {
    navigation(
        startDestination = RiderNavRoutes.ROOT,
        route = RiderNavRoutes.GRAPH
    ) {
        composable(RiderNavRoutes.ROOT) {
            FoundationScreen()
        }
    }
}
