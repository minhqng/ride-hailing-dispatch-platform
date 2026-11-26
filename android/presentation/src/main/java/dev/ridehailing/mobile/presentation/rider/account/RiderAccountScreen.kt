package dev.ridehailing.mobile.presentation.rider.account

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
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing
import dev.ridehailing.mobile.presentation.navigation.production.ProductionGreen
import dev.ridehailing.mobile.presentation.navigation.production.ProductionToiColorScheme
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeUiAction
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeUiState
import dev.ridehailing.mobile.presentation.rider.home.RiderHomeViewModel

/**
 * Rider account tab. It reuses the established RiderHomeViewModel auth-owner
 * seam for sign-out; the screen never clears credentials itself and never
 * fabricates a profile that the backend has not supplied.
 */
@Composable
fun RiderAccountScreen(
    modifier: Modifier = Modifier,
    viewModelFactory: RiderHomeViewModel.Factory? = null,
    viewModel: RiderHomeViewModel = if (viewModelFactory != null) {
        viewModel(factory = viewModelFactory)
    } else {
        viewModel()
    },
    onSessionEnded: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val sessionEnded by viewModel.sessionEnded.collectAsStateWithLifecycle()
    var logoutAttempted by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(sessionEnded) {
        if (sessionEnded) onSessionEnded()
    }

    RiderAccountScreenContent(
        uiState = uiState,
        onAction = viewModel::onAction,
        logoutAttempted = logoutAttempted,
        onLogoutAttempted = { logoutAttempted = true },
        modifier = modifier
    )
}

@Composable
fun RiderAccountScreenContent(
    uiState: RiderHomeUiState,
    onAction: (RiderHomeUiAction) -> Unit,
    modifier: Modifier = Modifier,
    logoutAttempted: Boolean = false,
    onLogoutAttempted: () -> Unit = {}
) {
    val content = uiState as? RiderHomeUiState.Content
    val signingOut = content?.isSigningOut == true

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
                    title = "Tài khoản của bạn",
                    subtitle = "Quản lý phiên đăng nhập TỚI trên thiết bị này."
                )

                SectionCard(
                    title = "Phiên đăng nhập",
                    subtitle = "Đăng xuất kết thúc phiên trên thiết bị này."
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .background(ProductionGreen, CircleShape)
                        )
                        Text(
                            text = if (signingOut) "Đang đăng xuất" else "Phiên đang mở",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(start = Spacing.small)
                        )
                    }
                    InfoRow(label = "Vai trò", value = "Hành khách")
                    Text(
                        text = "Hồ sơ cá nhân chưa được máy chủ cung cấp trong phiên này.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                if (signingOut) {
                    CheckingStatusIndicator(
                        statusText = "Đang đăng xuất.",
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                content?.statusMessage?.takeIf { logoutAttempted }?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                SecondaryButton(
                    text = if (signingOut) "Đang đăng xuất…" else "Đăng xuất",
                    onClick = {
                        onLogoutAttempted()
                        onAction(RiderHomeUiAction.EndSession)
                    },
                    enabled = !signingOut
                )

                Text(
                    text = "Bạn sẽ quay lại màn hình đăng nhập sau khi máy chủ xác nhận.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(Spacing.large))
            }
        }
    }
}
