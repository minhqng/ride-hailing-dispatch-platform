package dev.ridehailing.mobile.presentation.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Auth screen shell for Member D mobile platform (D-W02-07).
 *
 * Rules:
 * - Collects [AuthUiState] using lifecycle-aware [collectAsStateWithLifecycle] (D-W02-05).
 * - Emits [AuthUiAction] on user interactions (D-W02-04).
 * - Structurally neutral account input field; zero invented credential wire schemas.
 * - Respects system window insets from [AppScaffold] and accommodates IME keyboard (D-W02-10).
 * - Prefers text and accessibility semantics; minimal testTag usage (D-W02-08).
 *
 * The submit action is a fixed bottom bar so it remains reachable when the
 * landscape keyboard reduces the form viewport; the form itself stays scrollable.
 */
@Composable
fun LoginScreen(
    modifier: Modifier = Modifier,
    viewModel: AuthViewModel = viewModel(),
    onLoginSuccess: (UserRole) -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val authenticatedRole by viewModel.authenticatedRole.collectAsStateWithLifecycle()

    LaunchedEffect(authenticatedRole) {
        authenticatedRole?.let(onLoginSuccess)
    }

    LoginScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        modifier = modifier
    )
}

@Composable
fun LoginScreenContent(
    uiState: AuthUiState,
    onAction: (AuthUiAction) -> Unit,
    modifier: Modifier = Modifier
) {
    val contentState = uiState as? AuthUiState.Content
    val accountId = contentState?.accountIdentifier ?: ""
    val isSubmitEnabled = contentState?.isSubmitEnabled ?: false
    val showForm = uiState is AuthUiState.Initial ||
        uiState is AuthUiState.Recovering ||
        uiState is AuthUiState.Content

    AppScaffold(
        modifier = modifier,
        bottomBar = {
            if (showForm) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .imePadding()
                        .padding(horizontal = Spacing.large, vertical = Spacing.medium)
                ) {
                    PrimaryButton(
                        text = "Sign In",
                        onClick = { onAction(AuthUiAction.SubmitLogin) },
                        enabled = isSubmitEnabled,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    ) { contentPadding ->
        when (uiState) {
            is AuthUiState.Loading -> {
                LoadingState(
                    message = "Verifying session…",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is AuthUiState.Error -> {
                ErrorState(
                    title = "Authentication Unavailable",
                    message = uiState.message,
                    retryText = if (uiState.canRetry) "Retry" else null,
                    onRetryClick = { onAction(AuthUiAction.Retry) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is AuthUiState.Initial,
            is AuthUiState.Recovering,
            is AuthUiState.Content -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(Spacing.large),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Top
                    ) {
                        Text(
                            text = "Ride-Hailing Mobile",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                            modifier = Modifier.semantics { heading() }
                        )

                        StatusChip(
                            label = "Auth Shell",
                            style = StatusStyle.NEUTRAL,
                            modifier = Modifier.padding(top = Spacing.medium, bottom = Spacing.medium)
                        )

                        Text(
                            text = "Single APK · Role-governed navigation entry",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = Spacing.large)
                        )

                        OutlinedTextField(
                            value = accountId,
                            onValueChange = { onAction(AuthUiAction.IdentifierChanged(it)) },
                            label = { Text("Account Identifier") },
                            placeholder = { Text("Enter account ID") },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = Spacing.medium)
                        )

                        Text(
                            text = "Single APK · Role-governed authentication",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(top = Spacing.large)
                        )
                    }
                }
            }
        }
    }
}
