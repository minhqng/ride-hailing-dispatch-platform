package dev.ridehailing.mobile.presentation.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.navigation
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.presentation.auth.LoginScreen

/**
 * Type-safe Auth navigation graph (D-W02-01, D-W02-07).
 * Hosts the Login screen shell.
 */
fun NavGraphBuilder.authNavGraph(
    onLoginSuccess: (UserRole) -> Unit = {}
) {
    navigation<AuthGraph>(
        startDestination = Login
    ) {
        composable<Login> {
            LoginScreen(
                onLoginSuccess = onLoginSuccess
            )
        }
    }
}
