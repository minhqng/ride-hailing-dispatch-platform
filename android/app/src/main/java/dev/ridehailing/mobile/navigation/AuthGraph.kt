package dev.ridehailing.mobile.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.navigation
import dev.ridehailing.mobile.presentation.foundation.FoundationScreen

/**
 * Authentication navigation graph boundary.
 *
 * Technical skeleton for auth and onboarding destinations (deferred to D-W02-07).
 * Currently hosts a structural foundation destination without business semantics.
 */
fun NavGraphBuilder.authGraph() {
    navigation(
        startDestination = AuthNavRoutes.ROOT,
        route = AuthNavRoutes.GRAPH
    ) {
        composable(AuthNavRoutes.ROOT) {
            FoundationScreen()
        }
    }
}
