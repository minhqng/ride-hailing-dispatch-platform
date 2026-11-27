package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState

/** Recovery action offered by the no-fix map placeholder. */
internal enum class DriverHomeMapPlaceholderAction {
    GRANT_PERMISSION,
    OPEN_APP_SETTINGS,
    OPEN_LOCATION_SETTINGS,
    RETRY_LOCATION
}

/**
 * Neutral, actionable replacement for a blank map area when no real device
 * fix exists. It deliberately carries no coordinate: rendering a map at an
 * invented center would misrepresent the driver's position.
 */
internal data class DriverHomeMapPlaceholder(
    val title: String,
    val message: String,
    val actionLabel: String,
    val action: DriverHomeMapPlaceholderAction
)

internal fun driverHomeMapPlaceholder(
    uiState: DriverHomeUiState.Content
): DriverHomeMapPlaceholder? {
    if (uiState.lastSample != null) return null
    val permission = uiState.permissionState
    val locationEnabled = uiState.locationServiceState is LocationServiceState.Enabled
    return when {
        permission is PermissionState.NotDetermined || permission is PermissionState.Denied ->
            DriverHomeMapPlaceholder(
                title = "Chưa có vị trí hiện tại",
                message = "Cấp quyền vị trí để bản đồ hiển thị khu vực quanh bạn.",
                actionLabel = "Cấp quyền định vị",
                action = DriverHomeMapPlaceholderAction.GRANT_PERMISSION
            )
        permission is PermissionState.PermanentlyDenied ->
            DriverHomeMapPlaceholder(
                title = "Chưa có vị trí hiện tại",
                message = "Quyền vị trí đang bị tắt trong cài đặt hệ thống.",
                actionLabel = "Mở cài đặt định vị",
                action = DriverHomeMapPlaceholderAction.OPEN_APP_SETTINGS
            )
        !locationEnabled ->
            DriverHomeMapPlaceholder(
                title = "Chưa có vị trí hiện tại",
                message = "Vị trí hệ thống đang tắt nên bản đồ chưa thể hoạt động.",
                actionLabel = "Bật định vị hệ thống",
                action = DriverHomeMapPlaceholderAction.OPEN_LOCATION_SETTINGS
            )
        else ->
            DriverHomeMapPlaceholder(
                title = "Chưa lấy được vị trí",
                message = "Thử lấy lại vị trí hoặc bật nhận chuyến để bắt đầu cập nhật.",
                actionLabel = "Thử lấy lại vị trí",
                action = DriverHomeMapPlaceholderAction.RETRY_LOCATION
            )
    }
}
