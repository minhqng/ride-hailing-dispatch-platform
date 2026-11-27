package dev.ridehailing.mobile.presentation.driver.account

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiAction
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.platform.auto.AutoRefreshEffect
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiWordmark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Dispatch status shown here is server-owned; 30s keeps it current. */
internal val DriverAccountRefreshInterval: Duration = 30.seconds

/**
 * Driver Account tab. Sign-out reuses the established DriverHomeViewModel
 * auth-owner seam; the screen never clears credentials or session grants
 * itself. No profile fields are invented when the backend has not supplied
 * them: [displayName] and [rating] are optional session/profile projections,
 * and every missing field renders "Đang cập nhật".
 */
@Composable
fun DriverAccountScreen(
    viewModel: DriverHomeViewModel,
    modifier: Modifier = Modifier,
    onSessionEnded: () -> Unit = {},
    displayName: String? = null,
    rating: String? = null
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val sessionEnded by viewModel.sessionEnded.collectAsStateWithLifecycle()
    var signingOut by rememberSaveable { mutableStateOf(false) }
    var logoutAttempted by rememberSaveable { mutableStateOf(false) }

    // Read-only status reconciliation while the tab is STARTED. The ViewModel
    // coalesces a read that is still in flight, so 30s ticks never stack, and
    // it ignores the call once sign-out has begun. Unlike DriverHomeUiAction
    // .Refresh this never clears a visible sign-out error.
    AutoRefreshEffect(interval = DriverAccountRefreshInterval) {
        viewModel.onForegroundResumed()
    }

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
        onLogout = {
            if (!signingOut) {
                logoutAttempted = true
                signingOut = true
                viewModel.onAction(DriverHomeUiAction.EndSession)
            }
        },
        onRetry = { viewModel.onAction(DriverHomeUiAction.Refresh) },
        displayName = displayName,
        rating = rating,
        logoutAttempted = logoutAttempted,
        modifier = modifier
    )
}

@Composable
fun DriverAccountScreenContent(
    uiState: DriverHomeUiState,
    signingOut: Boolean,
    onLogout: () -> Unit,
    modifier: Modifier = Modifier,
    logoutAttempted: Boolean = false,
    displayName: String? = null,
    rating: String? = null,
    onRetry: () -> Unit = {}
) {
    val content = uiState as? DriverHomeUiState.Content
    val driverId = content?.driverState?.driverId
    val statusCopy = driverAccountStatusCopy(content)

    MaterialTheme(colorScheme = ToiAccountColorScheme) {
        AppScaffold(modifier = modifier, containerColor = ToiBrand.Sand) { contentPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(top = 14.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                AccountHeader()

                DriverProfileHero(
                    displayName = displayName,
                    rating = rating,
                    driverId = driverId,
                    status = statusCopy,
                    sessionLabel = when {
                        signingOut -> "Đang đăng xuất"
                        content?.isSessionActionRequired == true -> "Cần đăng nhập lại"
                        content == null -> "Đang tải phiên"
                        else -> "Phiên đang mở"
                    }
                )

                (uiState as? DriverHomeUiState.Error)?.let { error ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = Color(0xFFFFF1EF),
                        border = BorderStroke(1.dp, AccountDanger.copy(alpha = 0.25f))
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "Không thể tải hồ sơ tài xế",
                                style = MaterialTheme.typography.titleSmall,
                                color = AccountDanger,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = error.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = AccountDanger
                            )
                            PrimaryButton(text = "Thử lại", onClick = onRetry)
                        }
                    }
                }

                AccountSectionLabel(text = "Hồ sơ & giấy tờ")
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, ToiBrand.Line)
                ) {
                    Column {
                        AccountFieldRow(
                            icon = Icons.Rounded.Person,
                            title = "Họ tên",
                            value = accountProfileValue(displayName)
                        )
                        AccountDivider()
                        AccountFieldRow(
                            icon = Icons.Rounded.DirectionsCar,
                            title = "Xe & biển số",
                            value = "Đang cập nhật"
                        )
                        AccountDivider()
                        AccountFieldRow(
                            icon = Icons.Rounded.ReceiptLong,
                            title = "Giấy tờ xe",
                            value = "Đang cập nhật"
                        )
                        AccountDivider()
                        AccountFieldRow(
                            icon = Icons.Rounded.AccountBalanceWallet,
                            title = "Tài khoản nhận tiền",
                            value = "Đang cập nhật"
                        )
                    }
                }

                AccountSectionLabel(text = "Phiên làm việc")
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = Color.White,
                    border = BorderStroke(1.dp, ToiBrand.Line)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .background(statusCopy.dotColor, CircleShape)
                            )
                            Text(
                                text = when {
                                    signingOut -> "Đang đăng xuất"
                                    content?.isSessionActionRequired == true -> "Cần đăng nhập lại"
                                    else -> "Phiên đang mở"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = ToiBrand.Navy,
                                modifier = Modifier.padding(start = 8.dp)
                            )
                        }
                        Text(
                            text = "Đăng xuất kết thúc phiên trên thiết bị này.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ToiBrand.Muted,
                            modifier = Modifier.padding(top = 3.dp)
                        )
                        AccountInfoLine(label = "Vai trò", value = "Tài xế")
                        AccountInfoLine(
                            label = "Mã tài xế",
                            value = accountProfileValue(driverId)
                        )

                        if (uiState is DriverHomeUiState.Loading) {
                            CheckingStatusIndicator(
                                statusText = "Đang tải hồ sơ tài xế…",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 10.dp)
                            )
                        }
                        if (signingOut) {
                            CheckingStatusIndicator(
                                statusText = "Đang đăng xuất và dừng theo dõi vị trí.",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 10.dp)
                            )
                        }
                        content?.errorMessage?.takeIf { logoutAttempted }?.let { message ->
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 8.dp)
                            )
                        }
                    }
                }

                LogoutRow(
                    signingOut = signingOut,
                    onClick = onLogout
                )

                Text(
                    text = "Theo dõi vị trí sẽ dừng trước khi bạn quay lại màn hình đăng nhập.",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )

                Spacer(modifier = Modifier.height(4.dp))
            }
        }
    }
}

@Composable
private fun AccountHeader() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "TÀI XẾ TỚI",
                style = MaterialTheme.typography.labelSmall,
                color = ToiBrand.Teal,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "Tài khoản tài xế",
                style = MaterialTheme.typography.headlineSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = "Hồ sơ, giấy tờ và cài đặt",
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
        }
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = Color.White,
            shadowElevation = 4.dp
        ) {
            Box(modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp)) {
                ToiWordmark(markSize = 24.dp)
            }
        }
    }
}

private data class DriverAccountStatusCopy(
    val label: String,
    val dotColor: Color
)

private fun driverAccountStatusCopy(
    content: DriverHomeUiState.Content?
): DriverAccountStatusCopy {
    val status = content?.driverState?.status
    return when (status) {
        DriverStatus.AVAILABLE -> DriverAccountStatusCopy("Đang trực tuyến", ToiBrand.Online)
        DriverStatus.OFFLINE -> DriverAccountStatusCopy("Đang ngoại tuyến", ToiBrand.Muted)
        DriverStatus.RESERVED -> DriverAccountStatusCopy("Đã giữ chuyến", ToiBrand.Amber)
        DriverStatus.ON_TRIP -> DriverAccountStatusCopy("Đang chở khách", ToiBrand.Online)
        null -> DriverAccountStatusCopy(
            if (content == null) "Chưa tải trạng thái" else "Chưa có trạng thái",
            ToiBrand.Muted
        )
    }
}

@Composable
private fun DriverProfileHero(
    displayName: String?,
    rating: String?,
    driverId: String?,
    status: DriverAccountStatusCopy,
    sessionLabel: String
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                brush = Brush.linearGradient(
                    colors = listOf(ToiBrand.Navy, ToiBrand.NavySoft)
                ),
                shape = RoundedCornerShape(24.dp)
            )
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .background(ToiBrand.Mint, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = driverInitials(displayName),
                        style = MaterialTheme.typography.headlineSmall,
                        color = ToiBrand.Navy,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 14.dp)
                ) {
                    Text(
                        text = "Tài xế đối tác",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.62f)
                    )
                    Text(
                        text = accountProfileValue(displayName),
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(top = 2.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            tint = if (rating.isNullOrBlank()) {
                                Color.White.copy(alpha = 0.45f)
                            } else {
                                ToiBrand.Amber
                            },
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = accountProfileValue(rating),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White.copy(alpha = 0.82f),
                            modifier = Modifier.padding(start = 3.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Surface(
                        shape = CircleShape,
                        color = status.dotColor.copy(alpha = 0.18f)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RadioButtonChecked,
                                contentDescription = null,
                                tint = status.dotColor,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = status.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(start = 5.dp)
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp)
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.14f))
            )

            AccountHeroLine(label = "Mã tài xế", value = accountProfileValue(driverId))
            AccountHeroLine(label = "Phiên", value = sessionLabel)
        }
    }
}

@Composable
private fun AccountHeroLine(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.62f),
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1.6f),
            textAlign = androidx.compose.ui.text.style.TextAlign.End
        )
    }
}

@Composable
private fun AccountSectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = ToiBrand.Muted,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp)
    )
}

@Composable
private fun AccountFieldRow(
    icon: ImageVector,
    title: String,
    value: String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .background(ToiBrand.Mint, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ToiBrand.Teal,
                modifier = Modifier.size(19.dp)
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = ToiBrand.Navy,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = ToiBrand.Muted
            )
        }
    }
}

@Composable
private fun AccountDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 64.dp)
            .height(1.dp)
            .background(ToiBrand.Line)
    )
}

@Composable
private fun AccountInfoLine(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Muted,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = ToiBrand.Navy,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1.5f)
        )
    }
}

@Composable
private fun LogoutRow(
    signingOut: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !signingOut, onClick = onClick),
        shape = RoundedCornerShape(20.dp),
        color = Color.White,
        border = BorderStroke(1.dp, ToiBrand.Line)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .background(AccountDanger.copy(alpha = 0.1f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Logout,
                    contentDescription = null,
                    tint = AccountDanger,
                    modifier = Modifier.size(19.dp)
                )
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp)
            ) {
                Text(
                    text = if (signingOut) "Đang đăng xuất…" else "Đăng xuất",
                    style = MaterialTheme.typography.titleSmall,
                    color = AccountDanger,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Kết thúc phiên và dừng theo dõi vị trí.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ToiBrand.Muted
                )
            }
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = ToiBrand.Muted,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/** Two-letter initials from a real display name; brand "T" when unknown. */
internal fun driverInitials(displayName: String?): String {
    val parts = displayName
        ?.trim()
        ?.split(Regex("\\s+"))
        ?.filter { it.isNotEmpty() }
        .orEmpty()
    return when {
        parts.isEmpty() -> "T"
        parts.size == 1 -> parts.first().take(1).uppercase()
        else -> (parts.first().take(1) + parts.last().take(1)).uppercase()
    }
}

/** Backend-owned profile field, or an honest placeholder. Never invented. */
internal fun accountProfileValue(value: String?): String =
    value?.trim()?.takeIf { it.isNotEmpty() } ?: "Đang cập nhật"

private val AccountDanger = Color(0xFFB3261E)

private val ToiAccountColorScheme = LightColorScheme.copy(
    primary = ToiBrand.Teal,
    onPrimary = Color.White,
    primaryContainer = ToiBrand.Mint,
    onPrimaryContainer = ToiBrand.Navy,
    secondary = ToiBrand.Teal,
    onSecondary = Color.White,
    secondaryContainer = ToiBrand.Mint,
    onSecondaryContainer = ToiBrand.Navy,
    background = ToiBrand.Sand,
    onBackground = ToiBrand.Navy,
    surface = Color.White,
    onSurface = ToiBrand.Navy,
    surfaceVariant = Color(0xFFF1ECE4),
    onSurfaceVariant = ToiBrand.Muted,
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF4EFE8),
    surfaceContainerHigh = Color(0xFFEDE6DD),
    surfaceContainerHighest = Color(0xFFE6DED3),
    outline = ToiBrand.Muted,
    outlineVariant = ToiBrand.Line
)
