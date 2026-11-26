package dev.ridehailing.mobile.presentation.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.navigation
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.presentation.auth.AuthViewModel
import dev.ridehailing.mobile.presentation.auth.LoginScreen

/**
 * Type-safe Auth navigation graph (D-W02-01, D-W02-07).
 * Hosts the Login screen shell.
 */
fun NavGraphBuilder.authNavGraph(
    authRepository: AuthRepository? = null,
    onLoginSuccess: (UserRole) -> Unit = {}
) {
    navigation<AuthGraph>(
        startDestination = Login
    ) {
        composable<Login> {
            val viewModel: AuthViewModel = viewModel(
                factory = AuthViewModel.factory(authRepository)
            )
            LoginScreen(
                viewModel = viewModel,
                onLoginSuccess = onLoginSuccess
            )
        }
    }
}
