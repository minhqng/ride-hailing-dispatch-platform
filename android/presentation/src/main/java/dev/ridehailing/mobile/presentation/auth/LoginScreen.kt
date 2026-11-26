package dev.ridehailing.mobile.presentation.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.presentation.designsystem.components.ActionBar
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandNavy
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandNavyDeep
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandTealBright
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
                ) {
                    ActionBar {
                        PrimaryButton(
                            text = "Đăng nhập",
                            onClick = { onAction(AuthUiAction.SubmitLogin) },
                            enabled = isSubmitEnabled,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    ) { contentPadding ->
        when (uiState) {
            is AuthUiState.Loading -> {
                LoadingState(
                    message = "Đang xác thực phiên…",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is AuthUiState.Error -> {
                ErrorState(
                    title = "Không thể đăng nhập",
                    message = uiState.message,
                    retryText = if (uiState.canRetry) "Thử lại" else null,
                    onRetryClick = { onAction(AuthUiAction.Retry) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is AuthUiState.Initial,
            is AuthUiState.Recovering,
            is AuthUiState.Content -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .verticalScroll(rememberScrollState())
                ) {
                    BrandHero()
                    Column(
                        modifier = Modifier.padding(
                            horizontal = Spacing.screenHorizontal,
                            vertical = Spacing.large
                        )
                    ) {
                        SectionCard(
                            title = "Chào mừng trở lại",
                            subtitle = "Nhập mã tài khoản để tiếp tục."
                        ) {
                            OutlinedTextField(
                                value = accountId,
                                onValueChange = { onAction(AuthUiAction.IdentifierChanged(it)) },
                                label = { Text("Tài khoản") },
                                placeholder = { Text("Nhập mã tài khoản") },
                                singleLine = true,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = "Dùng cùng một ứng dụng cho hành khách và tài xế.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = "Thông tin đăng nhập chỉ được dùng để xác thực phiên trên thiết bị này.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.outline,
                            modifier = Modifier.padding(top = Spacing.medium)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BrandHero() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(
                RoundedCornerShape(
                    bottomStart = 32.dp,
                    bottomEnd = 32.dp
                )
            )
            .background(
                Brush.linearGradient(
                    colors = listOf(BrandNavyDeep, BrandNavy)
                )
            )
            .padding(horizontal = Spacing.screenHorizontal, vertical = 32.dp)
    ) {
        Column {
            Surface(
                shape = CircleShape,
                color = Color.White.copy(alpha = 0.10f)
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "R",
                        style = MaterialTheme.typography.headlineMedium,
                        color = BrandTealBright
                    )
                }
            }
            Text(
                text = "Ride Hailing",
                style = MaterialTheme.typography.headlineLarge,
                color = Color.White,
                modifier = Modifier
                    .padding(top = Spacing.medium)
                    .semantics { heading() }
            )
            Text(
                text = "Đặt xe nhanh, an toàn, minh bạch.",
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.78f),
                modifier = Modifier.padding(top = Spacing.small)
            )
            Spacer(modifier = Modifier.height(Spacing.small))
        }
    }
}
