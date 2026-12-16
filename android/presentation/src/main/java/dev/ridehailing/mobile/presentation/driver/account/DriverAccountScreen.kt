package dev.ridehailing.mobile.presentation.driver.account

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.LocationServicesChecker
import dev.ridehailing.mobile.presentation.account.AccountPersonalInfoCard
import dev.ridehailing.mobile.presentation.account.AccountPersonalInfoPlaceholder
import dev.ridehailing.mobile.presentation.account.AccountProfileEditSheet
import dev.ridehailing.mobile.presentation.account.AccountProfileUiAction
import dev.ridehailing.mobile.presentation.account.AccountProfileUiState
import dev.ridehailing.mobile.presentation.account.AccountProfileViewModel
import dev.ridehailing.mobile.presentation.account.AccountEditorState
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.CheckingStatusIndicator
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandCoralAction
import dev.ridehailing.mobile.presentation.designsystem.theme.BrandCoralInk
import dev.ridehailing.mobile.presentation.designsystem.theme.LightColorScheme
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiAction
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel
import dev.ridehailing.mobile.presentation.driver.home.driverTripShortReference
import dev.ridehailing.mobile.presentation.platform.auto.AutoRefreshEffect
import dev.ridehailing.mobile.presentation.toi.ToiBrand
import dev.ridehailing.mobile.presentation.toi.ToiAboutEntryRow
import dev.ridehailing.mobile.presentation.toi.ToiWordmark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Dispatch status shown here is server-owned; 30s keeps it current. */
internal val DriverAccountRefreshInterval: Duration = 30.seconds

/**
 * Driver Account tab. Sign-out reuses the established DriverHomeViewModel
 * auth-owner seam; the screen never clears credentials or session grants
 * itself. The visible Driver name is the same `GET /driver/profile`
 * projection Home renders; when the authority supplies no name the row says
 * "Chưa cập nhật tên" instead of promising a generic update.
 */
@Composable
fun DriverAccountScreen(
    viewModel: DriverHomeViewModel,
    modifier: Modifier = Modifier,
    onSessionEnded: () -> Unit = {},
    displayName: String? = null,
    rating: String? = null,
    profileViewModelFactory: AccountProfileViewModel.Factory? = null,
    onNavigateToAbout: () -> Unit = {},
    locationServicesChecker: LocationServicesChecker? = null
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // This tab gets its own DriverHomeViewModel instance, and only Driver Home
    // feeds it the OS permission and Location Services readings. Read them here
    // for display only, so the rows do not stay at their defaults. No action is
    // dispatched: that would let this instance resume tracking a second time.
    var osPermission by remember { mutableStateOf<PermissionState?>(null) }
    var osPermissionMissing by remember { mutableStateOf(false) }
    var osLocationService by remember { mutableStateOf<LocationServiceState?>(null) }
    val sessionEnded by viewModel.sessionEnded.collectAsStateWithLifecycle()
    var signingOut by rememberSaveable { mutableStateOf(false) }
    var logoutAttempted by rememberSaveable { mutableStateOf(false) }
    val profileViewModel: AccountProfileViewModel? = if (profileViewModelFactory != null) {
        androidx.lifecycle.viewmodel.compose.viewModel(factory = profileViewModelFactory)
    } else {
        null
    }
    val profileUiState: AccountProfileUiState? = if (profileViewModel != null) {
        val state by profileViewModel.uiState.collectAsStateWithLifecycle()
        state
    } else {
        null
    }

    // Read-only status reconciliation while the tab is STARTED. The ViewModel
    // coalesces a read that is still in flight, so 30s ticks never stack, and
    // it ignores the call once sign-out has begun. Unlike DriverHomeUiAction
    // .Refresh this never clears a visible sign-out error. refreshEarnings is
    // false: this tab renders no earnings, so the projection re-read that Home's
    // resume performs would be data nothing consumes.
    AutoRefreshEffect(interval = DriverAccountRefreshInterval) {
        viewModel.onForegroundResumed(refreshEarnings = false)
        val permission = readLocationPermission(context)
        osPermission = permission
        osPermissionMissing = permission == null
        osLocationService = locationServicesChecker?.let { checker ->
            runCatching { checker.isLocationEnabled() }.getOrNull()?.let { enabled ->
                if (enabled) LocationServiceState.Enabled else LocationServiceState.Disabled
            }
        }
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

    val displayedState = content?.let { loaded ->
        loaded.copy(
            permissionState = osPermission ?: loaded.permissionState,
            locationServiceState = osLocationService ?: loaded.locationServiceState
        )
    } ?: uiState

    DriverAccountScreenContent(
        uiState = displayedState,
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
        profileUiState = profileUiState,
        onProfileAction = profileViewModel?.let { it::onAction } ?: {},
        onNavigateToAbout = onNavigateToAbout,
        permissionLabelOverride = if (osPermissionMissing) DRIVER_PERMISSION_NOT_GRANTED_LABEL else null,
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
    onRetry: () -> Unit = {},
    profileUiState: AccountProfileUiState? = null,
    onProfileAction: (AccountProfileUiAction) -> Unit = {},
    onNavigateToAbout: () -> Unit = {},
    permissionLabelOverride: String? = null
) {
    val content = uiState as? DriverHomeUiState.Content
    val driverId = content?.driverState?.driverId
    // The Driver profile (`GET /driver/profile`) is the only source of the
    // displayed driver name. The Identity profile can carry a different
    // account label, so it is never substituted here: that mismatch is what
    // made "Driver Demo" appear beside the real dispatch name.
    val profile = (profileUiState as? AccountProfileUiState.Content)?.profile
    val profileDriverName = content?.displayName
    val resolvedName = profileDriverName ?: displayName
    val resolvedApproval = profile?.approved
    val activeTripId = content?.activeTripId
    val currentTripValue = when {
        activeTripId != null -> driverCurrentTripValue(activeTripId)
        content?.isOpeningTrip == true -> "Đang mở chuyến…"
        else -> "Không có chuyến đang mở"
    }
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
                    displayName = resolvedName,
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
                            value = driverAccountName(resolvedName)
                        )
                        AccountDivider()
                        AccountFieldRow(
                            icon = Icons.Rounded.DirectionsCar,
                            title = "Xe & giấy tờ",
                            value = AccountValueNotProvided
                        )
                    }
                }
                Text(
                    text = "Thông tin xe và giấy tờ chưa có trong dữ liệu máy chủ của bản này.",
                    style = MaterialTheme.typography.labelSmall,
                    color = ToiBrand.Muted,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )

                AccountSectionLabel(text = "Thông tin cá nhân")
                when (val state = profileUiState) {
                    is AccountProfileUiState.Content -> AccountPersonalInfoCard(
                        // The Driver profile name is the single displayed name;
                        // an absent name is a settled absence, not a pending update.
                        profile = state.profile.copy(displayName = driverAccountName(resolvedName)),
                        onEdit = { onProfileAction(AccountProfileUiAction.BeginEdit) },
                        extraRows = {
                            AccountInfoLine(
                                label = "Duyệt hoạt động",
                                value = driverApprovalLabel(resolvedApproval)
                            )
                            AccountInfoLine(
                                label = "Chuyến hiện tại",
                                value = currentTripValue
                            )
                        }
                    )
                    is AccountProfileUiState.Error -> Text(
                        text = state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = ToiBrand.Muted,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                    else -> if (profileUiState != null) {
                        AccountPersonalInfoPlaceholder(onRetry = null)
                    }
                }

                AccountSectionLabel(text = "Thông tin")
                ToiAboutEntryRow(onClick = onNavigateToAbout)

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
                        // Reaching this destination already required an approved
                        // Driver session: `RootDestinationResolver` only enters
                        // DriverGraph for `Authenticated(DRIVER)`, and
                        // `ProductionAuthRepository.getSessionState` reports a
                        // pending-approval Driver as `Unauthenticated`. The row is
                        // therefore a statement about the session that rendered
                        // this screen, not a fabricated server field.
                        AccountInfoLine(
                            label = "Duyệt hoạt động",
                            value = driverApprovalLabel(resolvedApproval)
                        )
                        AccountInfoLine(
                            label = "Chuyến hiện tại",
                            value = currentTripValue
                        )
                        AccountInfoLine(
                            label = "Chia sẻ vị trí",
                            value = driverTrackingLabel(content?.trackingState)
                        )
                        AccountInfoLine(
                            label = "Quyền vị trí",
                            value = permissionLabelOverride ?: driverPermissionLabel(content?.permissionState)
                        )
                        AccountInfoLine(
                            label = "Dịch vụ vị trí",
                            value = driverLocationServiceLabel(content?.locationServiceState)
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

        val profileContent = profileUiState as? AccountProfileUiState.Content
        val editor = profileContent?.editor as? AccountEditorState.Open
        if (profileContent != null && editor != null) {
            AccountProfileEditSheet(
                profile = profileContent.profile,
                editor = editor,
                onAction = onProfileAction,
                onDismiss = { onProfileAction(AccountProfileUiAction.CancelEdit) }
            )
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
                color = BrandCoralInk,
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
    if (content?.isOpeningTrip == true) {
        return DriverAccountStatusCopy("Đang mở chuyến…", ToiBrand.Amber)
    }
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
                        text = driverAccountName(displayName),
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
                // Vivid coral on the mint circle is 2.66:1; the deep coral is 4.75:1.
                tint = BrandCoralInk,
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

/**
 * Driver display name from `GET /driver/profile`. A known profile without a
 * name is a settled absence, not a pending update, so it says so explicitly.
 */
internal fun driverAccountName(displayName: String?): String =
    displayName?.trim()?.takeIf { it.isNotEmpty() } ?: AccountNameNotProvided

internal const val AccountNameNotProvided: String = "Chưa cập nhật tên"

/**
 * Rendered for a field this build has no contract for at all. Distinct from
 * [accountProfileValue]'s "Đang cập nhật": nothing is loading and nothing is
 * pending — `DriverState` simply has no vehicle, document or payout field
 * (`domain/driver/DriverState.kt:21-27`), so an "updating" promise would be false.
 */
internal const val AccountValueNotProvided: String = "Máy chủ chưa cung cấp"

/** See the call site: an approved session is a precondition of this screen. */
internal const val DriverApprovalApproved: String = "Đã được duyệt"

/**
 * Truthful approval statement from the server-issued profile flag.
 *
 * `null` means the Identity profile has not settled yet, so the row says that
 * instead of asserting a status the client did not receive. Reaching this tab
 * still requires an approved Driver session, but the card must not print a
 * constant: an approval-policy change would silently make it lie.
 */
internal fun driverApprovalLabel(approved: Boolean?): String = when (approved) {
    true -> DriverApprovalApproved
    false -> "Chưa được duyệt"
    null -> AccountValueNotProvided
}

/**
 * Current assignment reference, or an explicit "none".
 *
 * The raw Trip UUID is never printed. The short reference is the first eight
 * characters in upper case; when the caller also has the server-provided stop
 * labels they are appended as "pickup → dropoff".
 */
internal fun driverCurrentTripValue(
    tripId: String?,
    pickupLabel: String? = null,
    dropoffLabel: String? = null
): String {
    val reference = driverTripShortReference(tripId) ?: return "Không có chuyến đang mở"
    val pickup = pickupLabel?.trim()?.takeIf { it.isNotEmpty() }
    val dropoff = dropoffLabel?.trim()?.takeIf { it.isNotEmpty() }
    return if (pickup != null && dropoff != null) {
        "$reference · $pickup → $dropoff"
    } else {
        reference
    }
}

/**
 * Local foreground tracking lifecycle (`domain/driver/TrackingState.kt`).
 * `Running` says the foreground service is capturing fixes; it never implies the
 * backend Driver is AVAILABLE, so the copy stays strictly about the device.
 */
internal fun driverTrackingLabel(state: TrackingState?): String = when (state) {
    null -> "Chưa đọc trạng thái"
    is TrackingState.Stopped -> "Đang tắt"
    is TrackingState.Starting -> "Đang bật…"
    is TrackingState.Running -> "Đang chia sẻ"
    is TrackingState.Stopping -> "Đang dừng…"
    is TrackingState.RecoveryRequired -> "Cần khôi phục"
    is TrackingState.Error -> "Lỗi chia sẻ vị trí"
    // A future platform state must not invent a status; it states the gap.
    else -> "Chưa xác định"
}

/** Shown when the OS reports no location grant and cannot say whether it was ever asked. */
internal const val DRIVER_PERMISSION_NOT_GRANTED_LABEL = "Chưa cấp quyền"

/**
 * Location permission as the OS reports it for this tab, which never sees the
 * request history Driver Home keeps. A grant maps to its precision; a refusal
 * the OS still explains (rationale) is Denied. Null means not granted with no
 * rationale, which is either never asked or permanently denied: the caller
 * shows [DRIVER_PERMISSION_NOT_GRANTED_LABEL] rather than guess "Chưa được hỏi".
 */
internal fun readLocationPermission(context: Context): PermissionState? {
    fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    val activity = context.findActivity()
    fun rationale(permission: String) =
        activity?.shouldShowRequestPermissionRationale(permission) == true
    return when {
        granted(Manifest.permission.ACCESS_FINE_LOCATION) -> PermissionState.Granted(LocationPrecision.PRECISE)
        granted(Manifest.permission.ACCESS_COARSE_LOCATION) -> PermissionState.Granted(LocationPrecision.APPROXIMATE)
        rationale(Manifest.permission.ACCESS_FINE_LOCATION) ||
            rationale(Manifest.permission.ACCESS_COARSE_LOCATION) -> PermissionState.Denied
        else -> null
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Runtime location permission (`domain/driver/PermissionState.kt`). */
internal fun driverPermissionLabel(state: PermissionState?): String = when (state) {
    null -> "Chưa đọc trạng thái"
    is PermissionState.NotDetermined -> "Chưa được hỏi"
    is PermissionState.Denied -> "Đã từ chối"
    is PermissionState.PermanentlyDenied -> "Từ chối vĩnh viễn"
    is PermissionState.Granted -> when (state.precision) {
        LocationPrecision.PRECISE -> "Đã cấp quyền chính xác"
        LocationPrecision.APPROXIMATE -> "Đã cấp quyền gần đúng"
    }
    else -> "Chưa xác định"
}

/** OS Location Services switch (`domain/driver/LocationServiceState.kt`). */
internal fun driverLocationServiceLabel(state: LocationServiceState?): String = when (state) {
    null -> "Chưa đọc trạng thái"
    is LocationServiceState.Enabled -> "Đang bật"
    is LocationServiceState.Disabled -> "Đang tắt"
    else -> "Chưa xác định"
}

private val AccountDanger = Color(0xFFB3261E)

private val ToiAccountColorScheme = LightColorScheme.copy(
    // Filled actions carry white label text, so the primary is the 5.54:1
    // action coral, not the 3.10:1 vivid brand coral.
    primary = BrandCoralAction,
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
