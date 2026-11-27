package dev.ridehailing.mobile.presentation.navigation

import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.navigation
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.presentation.auth.AuthViewModel
import dev.ridehailing.mobile.presentation.auth.LoginScreen
import dev.ridehailing.mobile.presentation.auth.RegisterScreen
import kotlinx.serialization.Serializable

/**
 * Registration destination. Declared next to the Auth graph because it is an
 * auth-only screen; it is never reachable from Rider/Driver graphs.
 */
@Serializable
data object Register

/**
 * Type-safe Auth navigation graph (D-W02-01, D-W02-07).
 * Hosts Login and Register. The pending-Driver waiting state is rendered by
 * the Auth screens, so it never navigates into the Driver graph.
 */
fun NavGraphBuilder.authNavGraph(
    authRepository: AuthRepository? = null,
    onLoginSuccess: (UserRole) -> Unit = {},
    onNavigateToRegister: () -> Unit = {},
    onNavigateToLogin: () -> Unit = {}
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
                onLoginSuccess = onLoginSuccess,
                onNavigateToRegister = onNavigateToRegister
            )
        }
        composable<Register> {
            val viewModel: AuthViewModel = viewModel(
                factory = AuthViewModel.factory(authRepository, startInRegisterMode = true)
            )
            RegisterScreen(
                viewModel = viewModel,
                onRegistered = onLoginSuccess,
                onNavigateToLogin = onNavigateToLogin
            )
        }
    }
}
