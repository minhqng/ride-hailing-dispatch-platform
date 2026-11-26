package dev.ridehailing.mobile.presentation.driver.home

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.LocationServicesChecker
import dev.ridehailing.mobile.domain.location.LocationUploadState
import kotlinx.coroutines.launch
import dev.ridehailing.mobile.presentation.designsystem.components.AppScaffold
import dev.ridehailing.mobile.presentation.designsystem.components.ErrorState
import dev.ridehailing.mobile.presentation.designsystem.components.InfoRow
import dev.ridehailing.mobile.presentation.designsystem.components.LoadingState
import dev.ridehailing.mobile.presentation.designsystem.components.PrimaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.ScreenHeader
import dev.ridehailing.mobile.presentation.designsystem.components.SecondaryButton
import dev.ridehailing.mobile.presentation.designsystem.components.SectionCard
import dev.ridehailing.mobile.presentation.designsystem.components.StatusChip
import dev.ridehailing.mobile.presentation.designsystem.components.StatusStyle
import dev.ridehailing.mobile.presentation.designsystem.tokens.Spacing

/**
 * Driver Home screen platform layer (D-W04-08, docs/02 §2.4).
 *
 * Rules:
 * - Collects [DriverHomeUiState] lifecycle-aware via [collectAsStateWithLifecycle].
 * - Requests bounded Driver-state reconciliation on genuine RESUME via [LifecycleResumeEffect]
 *   (D-W07-05 Home scope): read-only refetch through the shared single-flight query owner.
 *   Recomposition alone never issues a refresh; the ViewModel ignores duplicates while a
 *   current query is active or an authority mutation is in flight.
 * - Displays 4 separate dimensions: backend status, permission state, location service state, tracking state.
 * - Free of internal milestone text or temporary schedule placeholders.
 * - Prevents starting tracking when backend dispatch service is unavailable.
 */
@Composable
fun DriverHomeScreen(
    viewModel: DriverHomeViewModel,
    modifier: Modifier = Modifier,
    locationServicesChecker: LocationServicesChecker? = null,
    onSessionEnded: () -> Unit = {},
    onNavigateToTrip: (String) -> Unit = {},
    onNavigateToOffer: () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val onAction = viewModel::onAction
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val sessionEnded by viewModel.sessionEnded.collectAsStateWithLifecycle()
    LaunchedEffect(sessionEnded) {
        if (sessionEnded) onSessionEnded()
    }

    fun currentRationale(): Boolean {
        val activity = context as? Activity ?: return false
        return activity.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION) ||
            activity.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION)
    }

    // P1: real OS permission request. Launched from the user's Grant tap only
    // (see onGrantLocationAccess below) — never on recomposition, never on
    // screen visibility. The OS result updates the ViewModel; denial stays
    // denied under existing UI policy (no infinite request loop here).
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        onAction(
            DriverHomeUiAction.UpdatePermissionResult(
                coarseGranted = results[Manifest.permission.ACCESS_COARSE_LOCATION] == true,
                fineGranted = results[Manifest.permission.ACCESS_FINE_LOCATION] == true,
                shouldShowRationale = currentRationale()
            )
        )
    }

    // §6: POST_NOTIFICATIONS (API 33+) is offered once tracking actually
    // starts so the FGS notification is visible. The result is recorded only;
    // denial never blocks GoOnline or FGS eligibility.
    var askedNotifications by rememberSaveable { mutableStateOf(false) }
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* recorded only; never a gate */ }

    // P1: re-observe the real OS state on every resume — first composition,
    // Activity recreation, and return from system settings. State always
    // reflects the last OS inspection, never invented in-memory success.
    // checkPermission semantics (via SyncPermissionState) preserve
    // NotDetermined when the user was never prompted.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val fineGranted = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                val coarseGranted = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                onAction(
                    DriverHomeUiAction.SyncPermissionState(
                        coarseGranted = coarseGranted,
                        fineGranted = fineGranted,
                        shouldShowRationale = currentRationale()
                    )
                )
                scope.launch {
                    val enabled = locationServicesChecker?.isLocationEnabled() ?: false
                    onAction(DriverHomeUiAction.UpdateLocationServiceState(isEnabled = enabled))
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val trackingRunning = (uiState as? DriverHomeUiState.Content)?.trackingState is TrackingState.Running
    LaunchedEffect(trackingRunning) {
        if (trackingRunning && !askedNotifications &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            askedNotifications = true
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LifecycleResumeEffect(Unit) {
        viewModel.onForegroundResumed()
        onPauseOrDispose { }
    }

    DriverHomeScreenContent(
        uiState = uiState,
        onAction = onAction,
        modifier = modifier,
        onGrantLocationAccess = {
            onAction(DriverHomeUiAction.RequestPermission)
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        },
        onOpenAppSettings = {
            onAction(DriverHomeUiAction.OpenSettings)
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", context.packageName, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        },
        onOpenLocationSettings = {
            onAction(DriverHomeUiAction.EnableLocationServices)
            context.startActivity(
                Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        },
        onNavigateToTrip = onNavigateToTrip,
        onNavigateToOffer = onNavigateToOffer
    )
}

@Composable
fun DriverHomeScreenContent(
    uiState: DriverHomeUiState,
    onAction: (DriverHomeUiAction) -> Unit,
    modifier: Modifier = Modifier,
    onGrantLocationAccess: () -> Unit = { onAction(DriverHomeUiAction.RequestPermission) },
    onOpenAppSettings: () -> Unit = { onAction(DriverHomeUiAction.OpenSettings) },
    onOpenLocationSettings: () -> Unit = { onAction(DriverHomeUiAction.EnableLocationServices) },
    onNavigateToTrip: (String) -> Unit = {},
    onNavigateToOffer: () -> Unit = {}
) {
    AppScaffold(modifier = modifier) { contentPadding ->
        when (uiState) {
            is DriverHomeUiState.Loading -> {
                LoadingState(
                    message = "Đang tải bảng điều khiển…",
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is DriverHomeUiState.Error -> {
                ErrorState(
                    title = "Không thể tải bảng điều khiển",
                    message = uiState.message,
                    retryText = "Thử lại",
                    onRetryClick = { onAction(DriverHomeUiAction.Refresh) },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                )
            }
            is DriverHomeUiState.Content -> {
                val driverStatus = uiState.driverState?.status
                val (chipLabel, chipStyle) = when {
                    uiState.isReconciling || uiState.isMutationOutcomeUnconfirmed ->
                        "Đang kiểm tra" to StatusStyle.WARNING
                    uiState.isSessionActionRequired ->
                        "Cần đăng nhập" to StatusStyle.ERROR
                    uiState.isAccountPermissionRequired ->
                        "Cần quyền tài khoản" to StatusStyle.ERROR
                    uiState.isDriverStateStale -> "Trạng thái cũ" to StatusStyle.WARNING
                    driverStatus == DriverStatus.AVAILABLE -> "Đang trực tuyến" to StatusStyle.SUCCESS
                    driverStatus == DriverStatus.OFFLINE -> "Đang ngoại tuyến" to StatusStyle.WARNING
                    driverStatus == DriverStatus.RESERVED -> "Đã giữ chuyến" to StatusStyle.NEUTRAL
                    driverStatus == DriverStatus.ON_TRIP -> "Đang chở khách" to StatusStyle.SUCCESS
                    uiState.isBackendAvailable -> "Đã kết nối điều phối" to StatusStyle.NEUTRAL
                    !uiState.hasStatusCheckCompleted -> "Chưa kiểm tra trạng thái" to StatusStyle.NEUTRAL
                    else -> "Điều phối không khả dụng" to StatusStyle.WARNING
                }

                val heroHeadline = when {
                    uiState.isReconciling || uiState.isMutationOutcomeUnconfirmed ->
                        "Đang đồng bộ trạng thái"
                    uiState.isSessionActionRequired -> "Cần khôi phục phiên"
                    uiState.isAccountPermissionRequired -> "Tài khoản chưa đủ quyền"
                    uiState.isDriverStateStale -> "Trạng thái cần làm mới"
                    driverStatus == DriverStatus.AVAILABLE -> "Sẵn sàng nhận chuyến"
                    driverStatus == DriverStatus.OFFLINE -> "Chưa nhận chuyến"
                    driverStatus == DriverStatus.RESERVED -> "Đang giữ chuyến"
                    driverStatus == DriverStatus.ON_TRIP -> "Đang phục vụ chuyến"
                    !uiState.hasStatusCheckCompleted -> "Chưa có trạng thái"
                    uiState.isBackendAvailable -> "Kết nối điều phối ổn định"
                    else -> "Điều phối chưa sẵn sàng"
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .padding(horizontal = Spacing.screenHorizontal)
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = Spacing.medium),
                    verticalArrangement = Arrangement.spacedBy(Spacing.medium)
                ) {
                    ScreenHeader(
                        eyebrow = "Tài xế",
                        title = "Bảng điều khiển",
                        subtitle = "Quản lý trạng thái nhận chuyến."
                    )

                    SectionCard(
                        title = "Trạng thái nhận chuyến",
                        subtitle = "Bật nhận chuyến khi bạn sẵn sàng.",
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        StatusChip(label = chipLabel, style = chipStyle)
                        Text(
                            text = heroHeadline,
                            style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        if (driverStatus == DriverStatus.AVAILABLE) {
                            PrimaryButton(
                                text = "Tắt nhận chuyến",
                                onClick = { onAction(DriverHomeUiAction.GoOffline) },
                                enabled = uiState.canGoOffline
                            )
                            if (!uiState.canGoOffline) {
                                Text(
                                    text = "Không thể tắt nhận chuyến: ${goOfflineReason(uiState)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        } else {
                            PrimaryButton(
                                text = "Bật nhận chuyến",
                                onClick = { onAction(DriverHomeUiAction.GoOnline) },
                                enabled = uiState.canGoOnline
                            )
                            if (!uiState.canGoOnline) {
                                Text(
                                    text = "Không thể bật nhận chuyến: ${goOnlineReason(uiState)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }

                    uiState.errorMessage?.let { message ->
                        SectionCard(title = "Thông báo") {
                            Text(
                                text = message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }

                    val activeTripId = uiState.driverState?.currentTripId
                    if (activeTripId != null) {
                        SectionCard(title = "Chuyến đi hiện tại") {
                            InfoRow(label = "Mã chuyến", value = activeTripId)
                            PrimaryButton(
                                text = "Xem chuyến đi",
                                onClick = { onNavigateToTrip(activeTripId) }
                            )
                        }
                    }

                    SectionCard(title = "Chuyến mời hiện tại") {
                        PrimaryButton(
                            text = "Xem chuyến mời",
                            onClick = onNavigateToOffer
                        )
                    }

                    val (permissionLabel, permissionDescription) =
                        permissionCopy(uiState.permissionState)
                    SectionCard(title = "Quyền vị trí") {
                        InfoRow(
                            label = "Trạng thái",
                            value = permissionLabel,
                            valueColor = if (uiState.permissionState is PermissionState.Granted) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                        Text(
                            text = permissionDescription,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        when (uiState.permissionState) {
                            is PermissionState.NotDetermined,
                            is PermissionState.Denied -> {
                                PrimaryButton(
                                    text = "Cấp quyền vị trí",
                                    onClick = onGrantLocationAccess
                                )
                            }
                            is PermissionState.PermanentlyDenied -> {
                                PrimaryButton(
                                    text = "Mở cài đặt ứng dụng",
                                    onClick = onOpenAppSettings
                                )
                            }
                            is PermissionState.Granted -> Unit
                        }
                    }

                    val locationEnabled =
                        uiState.locationServiceState is LocationServiceState.Enabled
                    SectionCard(title = "Vị trí thiết bị") {
                        InfoRow(
                            label = "Trạng thái",
                            value = if (locationEnabled) {
                                "Đã bật vị trí hệ thống"
                            } else {
                                "Đã tắt vị trí hệ thống"
                            },
                            valueColor = if (locationEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                        if (!locationEnabled) {
                            Text(
                                text = "Công tắc vị trí trên thiết bị đang tắt.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            PrimaryButton(
                                text = "Bật vị trí trong Cài đặt",
                                onClick = onOpenLocationSettings
                            )
                        }
                    }

                    SectionCard(title = "Theo dõi vị trí") {
                        Text(
                            text = trackingCopy(uiState.trackingState),
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (uiState.trackingState is TrackingState.Running) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        if (uiState.isMutatingState || uiState.isReconciling) {
                            Text(
                                text = if (uiState.isReconciling) {
                                    "Đang xác nhận trạng thái điều phối…"
                                } else {
                                    "Đang cập nhật trạng thái điều phối…"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    PrimaryButton(
                        text = "Khôi phục phiên tài xế",
                        onClick = { onAction(DriverHomeUiAction.RecoverSession) },
                        enabled = uiState.canRecoverSession
                    )

                    val authorityFenced = uiState.isReconciling ||
                        uiState.isMutationOutcomeUnconfirmed ||
                        uiState.isSessionActionRequired ||
                        uiState.isAccountPermissionRequired ||
                        uiState.isDriverStateStale
                    SectionCard(
                        title = "Chi tiết kỹ thuật",
                        subtitle = "Thông tin chẩn đoán dành cho hỗ trợ.",
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        Text(
                            text = "Driver Authority: ${driverAuthorityText(uiState)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (!authorityFenced && uiState.driverState != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Text(
                            text = uiState.backendStatusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        uiState.backendNotice?.let { notice ->
                            Text(
                                text = notice,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(
                            text = "Telemetry Upload Health",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = uploadCopy(uiState.uploadState),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    SecondaryButton(
                        text = "Làm mới trạng thái",
                        onClick = { onAction(DriverHomeUiAction.Refresh) }
                    )

                    SecondaryButton(
                        text = "Đăng xuất",
                        onClick = { onAction(DriverHomeUiAction.EndSession) },
                        enabled = true
                    )
                }
            }
        }
    }
}

private fun permissionCopy(permissionState: PermissionState): Pair<String, String> =
    when (permissionState) {
        is PermissionState.NotDetermined -> "Chưa yêu cầu" to
            "Cần quyền vị trí để nhận chuyến."
        is PermissionState.Denied -> "Quyền bị từ chối" to
            "Quyền vị trí đã bị từ chối. Vui lòng cấp quyền để tiếp tục."
        is PermissionState.PermanentlyDenied -> "Bị từ chối vĩnh viễn" to
            "Quyền vị trí đã bị tắt trong cài đặt hệ thống."
        is PermissionState.Granted -> when (permissionState.precision) {
            LocationPrecision.PRECISE -> "Đã cấp vị trí chính xác" to
                "GPS độ chính xác cao đang hoạt động."
            LocationPrecision.APPROXIMATE -> "Chỉ vị trí gần đúng" to
                "Đang dùng vị trí gần đúng; nên bật vị trí chính xác."
        }
    }

private fun trackingCopy(trackingState: TrackingState): String = when (trackingState) {
    is TrackingState.Stopped -> "Theo dõi đang tắt"
    is TrackingState.Starting -> "Đang bắt đầu theo dõi…"
    is TrackingState.Running -> "Đang theo dõi (Phiên: ${trackingState.sessionId.take(8)})"
    is TrackingState.Stopping -> "Đang dừng theo dõi…"
    is TrackingState.RecoveryRequired -> "Theo dõi bị gián đoạn: ${trackingState.reason}"
    is TrackingState.Error -> "Lỗi theo dõi: ${trackingState.message}"
}

private fun uploadCopy(uploadState: LocationUploadState): String = when (uploadState) {
    is LocationUploadState.Idle -> "Upload Seam: Idle"
    is LocationUploadState.Buffering -> "Upload Seam: Buffering (${uploadState.count} samples)"
    is LocationUploadState.Unavailable -> "Upload Seam: Unavailable (${uploadState.reason})"
    is LocationUploadState.Failed -> "Upload Seam: Failed (${uploadState.message})"
}

private fun driverAuthorityText(uiState: DriverHomeUiState.Content): String {
    val status = uiState.driverState?.status
    return when {
        uiState.isReconciling -> "Checking with dispatch…"
        uiState.isMutationOutcomeUnconfirmed -> status?.let {
            "Last known ${it.name} (unconfirmed)"
        } ?: "Unconfirmed"
        uiState.isSessionActionRequired || uiState.isAccountPermissionRequired -> status?.let {
            "Last known ${it.name} (access action required)"
        } ?: "Access action required"
        uiState.isDriverStateStale -> status?.let {
            "Last known ${it.name} (stale)"
        } ?: "Stale"
        else -> status?.name ?: "UNKNOWN (Not Loaded)"
    }
}

private fun driverStatusLabel(status: DriverStatus): String = when (status) {
    DriverStatus.AVAILABLE -> "trực tuyến"
    DriverStatus.OFFLINE -> "ngoại tuyến"
    DriverStatus.RESERVED -> "giữ chuyến"
    DriverStatus.ON_TRIP -> "chở khách"
}

private fun goOnlineReason(uiState: DriverHomeUiState.Content): String {
    val status = uiState.driverState?.status
    return when {
        uiState.isSessionActionRequired ->
            "Đăng xuất rồi đăng nhập lại để khôi phục quyền điều phối."
        uiState.isAccountPermissionRequired ->
            "Tài khoản này không được phép thay đổi trạng thái điều phối."
        uiState.isReconciling || uiState.isMutationOutcomeUnconfirmed ->
            "Trạng thái điều phối đang được xác nhận. Nhấn Làm mới nếu chưa cập nhật."
        uiState.isDriverStateStale ->
            "Trạng thái điều phối đã cũ. Nhấn Làm mới để tải lại."
        !uiState.isBackendAvailable -> "Không thể kết nối dịch vụ điều phối."
        status == null -> "Chưa tải được quyền tài xế. Nhấn Làm mới."
        status != DriverStatus.OFFLINE -> "Tài xế hiện đang ${driverStatusLabel(status)}."
        uiState.permissionState !is PermissionState.Granted -> "Cần cấp quyền vị trí."
        uiState.locationServiceState !is LocationServiceState.Enabled ->
            "Công tắc vị trí trên thiết bị đang tắt."
        uiState.isMutatingState -> "Đang xử lý."
        else -> "Chưa đủ điều kiện để bật nhận chuyến."
    }
}

private fun goOfflineReason(uiState: DriverHomeUiState.Content): String {
    return when {
        uiState.isSessionActionRequired ->
            "Đăng xuất rồi đăng nhập lại để khôi phục quyền điều phối."
        uiState.isAccountPermissionRequired ->
            "Tài khoản này không được phép thay đổi trạng thái điều phối."
        uiState.isReconciling || uiState.isMutationOutcomeUnconfirmed ->
            "Trạng thái điều phối đang được xác nhận. Nhấn Làm mới nếu chưa cập nhật."
        uiState.isDriverStateStale ->
            "Trạng thái điều phối đã cũ. Nhấn Làm mới để tải lại."
        !uiState.isBackendAvailable -> "Không thể kết nối dịch vụ điều phối."
        uiState.isMutatingState -> "Đang xử lý."
        else -> "Chưa đủ điều kiện để tắt nhận chuyến."
    }
}
