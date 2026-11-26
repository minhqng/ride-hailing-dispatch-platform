package dev.ridehailing.mobile.presentation.driver.account

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiAction
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.navigation.production.ProductionGreen
import dev.ridehailing.mobile.presentation.navigation.production.ProductionToiColorScheme

/**
 * Driver Account tab. Sign-out reuses the established DriverHomeViewModel
 * auth-owner seam; the screen never clears credentials or session grants
 * itself. No profile fields are invented when the backend has not supplied
 * them.
 */
@Composable
fun DriverAccountScreen(
    viewModel: DriverHomeViewModel,
    modifier: Modifier = Modifier,
    onSessionEnded: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val sessionEnded by viewModel.sessionEnded.collectAsStateWithLifecycle()
    var signingOut by rememberSaveable { mutableStateOf(false) }
    var logoutAttempted by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(sessionEnded) {
        if (sessionEnded) onSessionEnded()
    }

    val content = uiState as? DriverHomeUiState.Content
    LaunchedEffect(content?.errorMessage) {
        // A failed sign-out stays retryable: re-enable the action and show the
        // ViewModel's honest error instead of pretending the session ended.
        if (logoutAttempted && content?.errorMessage != null) signingOut = false
    }

    DriverAccountScreenContent(
        uiState = uiState,
        signingOut = signingOut,
        logoutAttempted = logoutAttempted,
        onLogout = {
            if (!signingOut) {
                logoutAttempted = true
                signingOut = true
                viewModel.onAction(DriverHomeUiAction.EndSession)
            }
        },
        modifier = modifier
    )
}

@Composable
fun DriverAccountScreenContent(
    uiState: DriverHomeUiState,
    signingOut: Boolean,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
    logoutAttempted: Boolean = false
) {
    val content = uiState as? DriverHomeUiState.Content

    MaterialTheme(colorScheme = ProductionToiColorScheme) {
        AppScaffold(modifier = modifier) { contentPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.screenHorizontal)
                    .padding(top = Spacing.large, bottom = Spacing.extraLarge),
                verticalArrangement = Arrangement.spacedBy(Spacing.medium)
            ) {
                ScreenHeader(
                    eyebrow = "Tài khoản",
                    title = "Tài khoản tài xế",
                    subtitle = "Quản lý phiên nhận chuyến trên thiết bị này."
                )

                SectionCard(
                    title = "Phiên tài xế",
                    subtitle = "Đăng xuất kết thúc phiên trên thiết bị này."
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .background(ProductionGreen, CircleShape)
                        )
                        Text(
                            text = when {
                                signingOut -> "Đang đăng xuất"
                                content?.isSessionActionRequired == true -> "Cần đăng nhập lại"
                                else -> "Phiên đang mở"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(start = Spacing.small)
                        )
                    }
                    InfoRow(label = "Vai trò", value = "Tài xế")
                    if (content?.driverState != null) {
                        InfoRow(
                            label = "Mã tài xế",
                            value = content.driverState.driverId
                        )
                    }
                    Text(
                        text = "Hồ sơ cá nhân chưa được máy chủ cung cấp trong phiên này.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (signingOut) {
                    CheckingStatusIndicator(
                        statusText = "Đang đăng xuất và dừng theo dõi vị trí.",
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                content?.errorMessage?.takeIf { logoutAttempted }?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                SecondaryButton(
                    text = if (signingOut) "Đang đăng xuất…" else "Đăng xuất",
                    onClick = onLogout,
                    enabled = !signingOut
                )

                Text(
                    text = "Theo dõi vị trí sẽ dừng trước khi bạn quay lại màn hình đăng nhập.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(Spacing.large))
            }
        }
    }
}
