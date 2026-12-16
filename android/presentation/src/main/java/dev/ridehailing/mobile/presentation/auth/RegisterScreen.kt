package dev.ridehailing.mobile.presentation.auth

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Badge
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
 * Registration screen with the same TỚI visual language as [LoginScreen].
 * Rider accounts are usable immediately; Driver accounts see the waiting
 * state after registration until an operator approves them.
 */
@Composable
fun RegisterScreen(
    modifier: Modifier = Modifier,
    viewModel: AuthViewModel = viewModel(),
    onRegistered: (UserRole) -> Unit = {},
    onNavigateToLogin: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val authenticatedRole by viewModel.authenticatedRole.collectAsStateWithLifecycle()

    LaunchedEffect(authenticatedRole) {
        authenticatedRole?.let(onRegistered)
    }

    AuthPage(modifier = modifier) {
        AuthBrandHeader()
        AuthHero(
            title = "Tạo tài khoản TỚI",
            subtitle = "Chọn vai trò phù hợp; bạn có thể dùng cùng ứng dụng cho cả hai."
        )

        val currentState = uiState
        when (currentState) {
            is AuthUiState.Loading -> AuthCard(modifier = Modifier.padding(top = 18.dp)) {
                MaterialTheme(colorScheme = LightColorScheme) {
                    LoadingState(
                        message = "Đang tạo tài khoản.",
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp)
                    )
                }
            }

            is AuthUiState.DriverPendingApproval -> DriverPendingCard(
                displayName = currentState.displayName,
                onAction = viewModel::onAction
            )

            is AuthUiState.Error -> AuthCard(modifier = Modifier.padding(top = 18.dp)) {
                MaterialTheme(colorScheme = LightColorScheme) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        ErrorState(
                            title = "Không thể tạo tài khoản",
                            message = currentState.message,
                            retryText = if (currentState.canRetry) "Thử lại" else null,
                            onRetryClick = { viewModel.onAction(AuthUiAction.Retry) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        HorizontalDivider(
                            color = ToiBrand.Line,
                            modifier = Modifier.padding(vertical = 6.dp)
                        )
                        TextButton(
                            onClick = { viewModel.onAction(AuthUiAction.DismissError) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        ) {
                            Text(
                                text = "Chỉnh sửa thông tin",
                                style = MaterialTheme.typography.labelLarge,
                                color = ToiBrand.Navy,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        TextButton(
                            onClick = onNavigateToLogin,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        ) {
                            Text(
                                text = "Quay lại đăng nhập",
                                style = MaterialTheme.typography.labelLarge,
                                color = ToiBrand.Navy,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            else -> RegisterFormCard(
                state = currentState as? AuthUiState.Content ?: AuthUiState.Content(
                    mode = AuthMode.REGISTER
                ),
                onAction = viewModel::onAction,
                onNavigateToLogin = onNavigateToLogin
            )
        }

        AuthLegalFooter()
    }
}

@Composable
private fun RegisterFormCard(
    state: AuthUiState.Content,
    onAction: (AuthUiAction) -> Unit,
    onNavigateToLogin: () -> Unit
) {
    AuthCard(modifier = Modifier.padding(top = 18.dp)) {
        Text(
            text = "Vai trò",
            style = MaterialTheme.typography.labelMedium,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Bold
        )
        Row(modifier = Modifier.padding(top = 8.dp)) {
            RoleChip(
                label = "Hành khách",
                selected = state.role == UserRole.RIDER,
                onClick = { onAction(AuthUiAction.RoleChanged(UserRole.RIDER)) }
            )
            Spacer(modifier = Modifier.width(8.dp))
            RoleChip(
                label = "Tài xế",
                selected = state.role == UserRole.DRIVER,
                onClick = { onAction(AuthUiAction.RoleChanged(UserRole.DRIVER)) }
            )
        }

        AuthTextField(
            value = state.accountIdentifier,
            onValueChange = { onAction(AuthUiAction.IdentifierChanged(it)) },
            label = "Tài khoản",
            placeholder = "Email hoặc số điện thoại",
            leadingIcon = Icons.Rounded.Person,
            keyboardType = KeyboardType.Email,
            imeAction = ImeAction.Next,
            modifier = Modifier.padding(top = 16.dp)
        )
        AuthTextField(
            value = state.displayName,
            onValueChange = { onAction(AuthUiAction.DisplayNameChanged(it)) },
            label = "Tên hiển thị (không bắt buộc)",
            placeholder = "Ví dụ: Ngọc Anh",
            leadingIcon = Icons.Rounded.Badge,
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Next,
            modifier = Modifier.padding(top = 10.dp)
        )
        AuthTextField(
            value = state.password,
            onValueChange = { onAction(AuthUiAction.PasswordChanged(it)) },
            label = "Mật khẩu",
            placeholder = "Ít nhất 8 ký tự",
            leadingIcon = Icons.Rounded.Lock,
            imeAction = ImeAction.Done,
            isPassword = true,
            modifier = Modifier.padding(top = 10.dp)
        )

        Text(
            text = "Tài xế cần được quản trị viên duyệt trước khi nhận chuyến.",
            style = MaterialTheme.typography.labelSmall,
            color = AuthInk,
            modifier = Modifier.padding(top = 10.dp, start = 2.dp)
        )

        AuthPrimaryButton(
            text = "Tạo tài khoản",
            enabled = state.isSubmitEnabled,
            onClick = { onAction(AuthUiAction.SubmitRegister) },
            modifier = Modifier.padding(top = 18.dp)
        )

        AuthLinkButton(
            prefix = "Đã có tài khoản? ",
            action = "Đăng nhập",
            onClick = onNavigateToLogin,
            contentDescription = "Quay lại màn hình đăng nhập",
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}

@Composable
private fun RoleChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, fontWeight = FontWeight.Bold) },
        leadingIcon = if (selected) {
            {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    modifier = Modifier.size(FilterChipDefaults.IconSize)
                )
            }
        } else {
            null
        },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = AuthOrange,
            selectedLabelColor = Color.White,
            selectedLeadingIconColor = Color.White,
            containerColor = ToiBrand.Sand,
            labelColor = ToiBrand.Navy,
            iconColor = ToiBrand.Navy
        ),
        modifier = modifier.semantics { contentDescription = "Vai trò $label" }
    )
}
