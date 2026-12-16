package dev.ridehailing.mobile.presentation.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.toi.ToiBrand

/**
 * Auth screen shell for Member D mobile platform (D-W02-07).
 *
 * Rules:
 * - Collects [AuthUiState] using lifecycle-aware [collectAsStateWithLifecycle] (D-W02-05).
 * - Emits [AuthUiAction] on user interactions (D-W02-04).
 * - Structurally neutral account input field; zero invented credential wire schemas.
 * - Respects the IME (D-W02-10): the form scrolls and the CTA stays with it.
 * - Keeps text semantics for tests/accessibility; no testTag-only selectors.
 */

@Composable
fun LoginScreen(
    modifier: Modifier = Modifier,
    viewModel: AuthViewModel = viewModel(),
    onLoginSuccess: (UserRole) -> Unit = {},
    onNavigateToRegister: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val authenticatedRole by viewModel.authenticatedRole.collectAsStateWithLifecycle()

    LaunchedEffect(authenticatedRole) {
        authenticatedRole?.let(onLoginSuccess)
    }

    LoginScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        onNavigateToRegister = onNavigateToRegister,
        modifier = modifier
    )
}

@Composable
fun LoginScreenContent(
    uiState: AuthUiState,
    onAction: (AuthUiAction) -> Unit,
    onNavigateToRegister: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val contentState = uiState as? AuthUiState.Content
    val accountId = contentState?.accountIdentifier ?: ""
    val password = contentState?.password ?: ""
    val isSubmitEnabled = contentState?.isSubmitEnabled ?: false

    AuthPage(modifier = modifier) {
        AuthBrandHeader()

        when (uiState) {
            is AuthUiState.Loading -> {
                AuthHero(
                    title = "Chào mừng trở lại",
                    subtitle = "Đăng nhập để tiếp tục hành trình cùng TỚI."
                )
                AuthCard(modifier = Modifier.padding(top = 18.dp)) {
                    // The card is always white, even under a dark system theme,
                    // so the nested state copy must use the light color scheme.
                    MaterialTheme(colorScheme = LightColorScheme) {
                        LoadingState(
                            message = "Đang xác thực phiên.",
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                        )
                    }
                }
                AuthLegalFooter()
            }

            is AuthUiState.Error -> {
                AuthHero(
                    title = "Chào mừng trở lại",
                    subtitle = "Đăng nhập để tiếp tục hành trình cùng TỚI."
                )
                AuthCard(modifier = Modifier.padding(top = 18.dp)) {
                    MaterialTheme(colorScheme = LightColorScheme) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            ErrorState(
                                title = "Không thể đăng nhập",
                                message = uiState.message,
                                retryText = if (uiState.canRetry) "Thử lại" else null,
                                onRetryClick = { onAction(AuthUiAction.Retry) },
                                modifier = Modifier.fillMaxWidth()
                            )
                            HorizontalDivider(
                                color = ToiBrand.Line,
                                modifier = Modifier.padding(vertical = 6.dp)
                            )
                            TextButton(
                                onClick = { onAction(AuthUiAction.DismissError) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            ) {
                                Text(
                                    text = "Nhập lại thông tin",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = ToiBrand.Navy,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
                AuthLegalFooter()
            }

            is AuthUiState.DriverPendingApproval -> {
                AuthHero(
                    title = "Hồ sơ tài xế đang chờ duyệt",
                    subtitle = "TỚI sẽ thông báo khi tài khoản tài xế được duyệt."
                )
                DriverPendingCard(
                    displayName = uiState.displayName,
                    onAction = onAction
                )
                AuthLegalFooter()
            }

            is AuthUiState.Initial,
            is AuthUiState.Recovering,
            is AuthUiState.Content -> {
                AuthHero(
                    title = "Chào mừng trở lại",
                    subtitle = "Đăng nhập để tiếp tục hành trình cùng TỚI."
                )

                LoginFormCard(
                    accountId = accountId,
                    password = password,
                    isSubmitEnabled = isSubmitEnabled,
                    onIdentifierChange = {
                        onAction(AuthUiAction.IdentifierChanged(it))
                    },
                    onPasswordChange = {
                        onAction(AuthUiAction.PasswordChanged(it))
                    },
                    onSubmit = { onAction(AuthUiAction.SubmitLogin) },
                    onNavigateToRegister = onNavigateToRegister
                )

                AuthLegalFooter()
            }
        }
    }
}

@Composable
private fun LoginFormCard(
    accountId: String,
    password: String,
    isSubmitEnabled: Boolean,
    onIdentifierChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onNavigateToRegister: () -> Unit
) {
    AuthCard(modifier = Modifier.padding(top = 18.dp)) {
        AuthTextField(
            value = accountId,
            onValueChange = onIdentifierChange,
            label = "Tài khoản",
            placeholder = "Email hoặc số điện thoại",
            leadingIcon = Icons.Rounded.Person,
            keyboardType = KeyboardType.Email,
            imeAction = ImeAction.Next
        )
        AuthTextField(
            value = password,
            onValueChange = onPasswordChange,
            label = "Mật khẩu",
            placeholder = "Nhập mật khẩu",
            leadingIcon = Icons.Rounded.Lock,
            imeAction = ImeAction.Done,
            isPassword = true,
            modifier = Modifier.padding(top = 10.dp)
        )
        Text(
            text = "Dùng cùng một ứng dụng cho hành khách và tài xế.",
            style = MaterialTheme.typography.labelSmall,
            color = AuthInk,
            modifier = Modifier.padding(top = 10.dp, start = 2.dp)
        )

        AuthPrimaryButton(
            text = "Đăng nhập",
            enabled = isSubmitEnabled,
            onClick = onSubmit,
            modifier = Modifier.padding(top = 18.dp)
        )

        AuthLinkButton(
            prefix = "Chưa có tài khoản? ",
            action = "Đăng ký",
            onClick = onNavigateToRegister,
            contentDescription = "Mở màn hình đăng ký tài khoản",
            modifier = Modifier.padding(top = 2.dp)
        )

        HorizontalDivider(
            color = ToiBrand.Line,
            modifier = Modifier.padding(top = 14.dp, bottom = 14.dp)
        )

        AuthInlineNote(
            icon = Icons.Rounded.Lock,
            text = "Thông tin chỉ dùng để xác thực phiên trên thiết bị này.",
            containerColor = ToiBrand.Sand
        )
    }
}

@Composable
internal fun DriverPendingCard(
    displayName: String?,
    onAction: (AuthUiAction) -> Unit
) {
    val greeting = displayName
        ?.takeIf { it.isNotBlank() }
        ?.let { "Xin chào, $it" }
        ?: "Xin chào"

    AuthCard(modifier = Modifier.padding(top = 18.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .background(ToiBrand.Amber.copy(alpha = 0.20f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Schedule,
                    contentDescription = null,
                    tint = AuthPendingInk,
                    modifier = Modifier.size(24.dp)
                )
            }
            Column(modifier = Modifier.padding(start = 12.dp)) {
                Text(
                    text = greeting,
                    style = MaterialTheme.typography.titleMedium,
                    color = ToiBrand.Navy,
                    fontWeight = FontWeight.Bold
                )
                Surface(
                    shape = CircleShape,
                    color = ToiBrand.Amber.copy(alpha = 0.20f),
                    modifier = Modifier.padding(top = 4.dp)
                ) {
                    Text(
                        text = "Đang chờ duyệt",
                        style = MaterialTheme.typography.labelSmall,
                        color = AuthPendingInk,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        Text(
            text = "Hồ sơ tài xế của bạn đã được tạo và đang chờ quản trị viên duyệt. " +
                "Bạn chưa thể bật nhận chuyến cho đến khi được duyệt.",
            style = MaterialTheme.typography.bodyMedium,
            color = AuthInk,
            modifier = Modifier.padding(top = 14.dp)
        )

        AuthInlineNote(
            icon = Icons.Rounded.Info,
            text = "Bạn chưa thể bật nhận chuyến cho đến khi hồ sơ được duyệt.",
            containerColor = ToiBrand.Sand,
            modifier = Modifier.padding(top = 14.dp)
        )

        AuthPrimaryButton(
            text = "Kiểm tra lại",
            enabled = true,
            onClick = { onAction(AuthUiAction.CheckApproval) },
            modifier = Modifier.padding(top = 18.dp)
        )

        TextButton(
            onClick = { onAction(AuthUiAction.Logout) },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(top = 2.dp)
        ) {
            Text(
                text = "Đăng xuất",
                style = MaterialTheme.typography.labelLarge,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
