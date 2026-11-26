package dev.ridehailing.mobile.presentation.driver.home

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/**
 * D-W07-07 / D-W07-10 Compose semantics proofs for mutation-outcome and
 * authoritative-state presentation. Every status assertion is text-visible,
 * so no state depends on chip color or a map.
 *
 * Requires a device/emulator; CI must at minimum compile this file through
 * `:presentation:compileDebugAndroidTestKotlin`.
 */
class DriverHomeMutationOutcomeScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun checkingStatus_isTextVisible_andGoOnlineStaysDisabled() {
        setContent(
            baseOfflineContent(
                isReconciling = true,
                isMutationOutcomeUnconfirmed = true,
                backendStatusText = "Checking dispatch status…",
                backendNotice = "Your last dispatch update may not have reached the server. Checking the current status."
            )
        )

        composeTestRule.onNodeWithText("Đang kiểm tra").assertExists()
        composeTestRule.onNodeWithText("Driver Authority: Checking with dispatch…").assertExists()
        assertFalse(
            "In-flight reconciliation must not display a confirmed dispatch connection",
            composeTestRule.onAllNodesWithText("Đã kết nối điều phối", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        )
        composeTestRule.onNodeWithText("Bật nhận chuyến").performScrollTo().assertIsNotEnabled()
        composeTestRule
            .onNodeWithText(
                "Không thể bật nhận chuyến: Trạng thái điều phối đang được xác nhận. Nhấn Làm mới nếu chưa cập nhật."
            )
            .performScrollTo()
            .assertExists()
    }

    @Test
    fun unconfirmedStatus_showsLastKnown_andGoOnlineStaysDisabled() {
        setContent(
            baseOfflineContent(
                isMutationOutcomeUnconfirmed = true,
                backendStatusText = "Dispatch status unconfirmed",
                backendNotice = "Your last dispatch update may not have reached the server. Tap Refresh to check again.",
                errorMessage = "Status unconfirmed. Tap Refresh to check your current dispatch state."
            )
        )

        composeTestRule.onNodeWithText("Đang kiểm tra").assertExists()
        composeTestRule.onNodeWithText("Driver Authority: Last known OFFLINE (unconfirmed)").assertExists()
        composeTestRule
            .onNodeWithText("Status unconfirmed. Tap Refresh to check your current dispatch state.")
            .assertExists()
        composeTestRule.onNodeWithText("Bật nhận chuyến").performScrollTo().assertIsNotEnabled()
        composeTestRule
            .onNodeWithText(
                "Không thể bật nhận chuyến: Trạng thái điều phối đang được xác nhận. Nhấn Làm mới nếu chưa cập nhật."
            )
            .performScrollTo()
            .assertExists()
    }

    @Test
    fun staleStatus_isTextVisible_andGoOfflineStaysDisabled() {
        setContent(
            DriverHomeUiState.Content(
                driverState = DriverState(
                    driverId = "driver-1",
                    status = DriverStatus.AVAILABLE,
                    version = 2
                ),
                isBackendAvailable = true,
                backendStatusText = "Dispatch status refresh failed",
                backendNotice = "Dispatch status could not be refreshed. Showing last known state. Tap Refresh to try again.",
                permissionState = PermissionState.Granted(LocationPrecision.PRECISE),
                locationServiceState = LocationServiceState.Enabled,
                trackingState = TrackingState.Stopped,
                isDriverStateStale = true,
                hasStatusCheckCompleted = true
            )
        )

        composeTestRule.onNodeWithText("Trạng thái cũ").assertExists()
        composeTestRule.onNodeWithText("Driver Authority: Last known AVAILABLE (stale)").assertExists()
        composeTestRule.onNodeWithText("Tắt nhận chuyến").performScrollTo().assertIsNotEnabled()
        composeTestRule
            .onNodeWithText("Không thể tắt nhận chuyến: Trạng thái điều phối đã cũ. Nhấn Làm mới để tải lại.")
            .performScrollTo()
            .assertExists()
    }

    @Test
    fun sessionRejection_isActionable_andSignOutRemainsReachable() {
        setContent(
            baseOfflineContent(
                isBackendAvailable = true,
                backendStatusText = "Dispatch access requires sign-in",
                backendNotice = "Your session is no longer authorized. Sign out and sign in again to load dispatch status.",
                isSessionActionRequired = true,
                errorMessage = "Your session is no longer authorized. Sign out and sign in again to change dispatch status."
            )
        )

        composeTestRule.onNodeWithText("Cần đăng nhập").assertExists()
        composeTestRule.onNodeWithText("Driver Authority: Last known OFFLINE (access action required)").assertExists()
        composeTestRule
            .onNodeWithText("Your session is no longer authorized. Sign out and sign in again to change dispatch status.")
            .assertExists()
        composeTestRule.onNodeWithText("Bật nhận chuyến").performScrollTo().assertIsNotEnabled()
        composeTestRule
            .onNodeWithText("Không thể bật nhận chuyến: Đăng xuất rồi đăng nhập lại để khôi phục quyền điều phối.")
            .performScrollTo()
            .assertExists()
        composeTestRule.onNodeWithText("Đăng xuất").performScrollTo().assertIsEnabled()
    }

    @Test
    fun permissionRejection_isActionable_andSignOutRemainsReachable() {
        setContent(
            DriverHomeUiState.Content(
                driverState = DriverState(
                    driverId = "driver-1",
                    status = DriverStatus.AVAILABLE,
                    version = 2
                ),
                isBackendAvailable = true,
                backendStatusText = "Dispatch access not permitted",
                backendNotice = "This account is not permitted to load dispatch status. Sign out if you need a different account.",
                permissionState = PermissionState.Granted(LocationPrecision.PRECISE),
                locationServiceState = LocationServiceState.Enabled,
                trackingState = TrackingState.Stopped,
                isAccountPermissionRequired = true,
                hasStatusCheckCompleted = true,
                errorMessage = "Your account is not permitted to change dispatch status. Sign out if you need a different account."
            )
        )

        composeTestRule.onNodeWithText("Cần quyền tài khoản").assertExists()
        composeTestRule.onNodeWithText("Tắt nhận chuyến").performScrollTo().assertIsNotEnabled()
        composeTestRule
            .onNodeWithText("Không thể tắt nhận chuyến: Tài khoản này không được phép thay đổi trạng thái điều phối.")
            .performScrollTo()
            .assertExists()
        composeTestRule.onNodeWithText("Đăng xuất").performScrollTo().assertIsEnabled()
    }

    @Test
    fun coldStart_doesNotClaimDisconnectionBeforeFirstRead() {
        setContent(DriverHomeUiState.Content())

        composeTestRule.onNodeWithText("Chưa kiểm tra trạng thái").assertExists()
        composeTestRule.onNodeWithText("Dispatch status not checked").assertExists()
        composeTestRule.onNodeWithText("Dispatch status has not been confirmed yet.").assertExists()
        assertFalse(
            "Reachability must not be asserted before the first read",
            composeTestRule.onAllNodesWithText("disconnected", substring = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        )
    }

    private fun baseOfflineContent(
        isBackendAvailable: Boolean = true,
        backendStatusText: String = "Dispatch Connected — Offline",
        backendNotice: String? = null,
        isReconciling: Boolean = false,
        isMutationOutcomeUnconfirmed: Boolean = false,
        isSessionActionRequired: Boolean = false,
        isAccountPermissionRequired: Boolean = false,
        errorMessage: String? = null
    ) = DriverHomeUiState.Content(
        driverState = DriverState(
            driverId = "driver-1",
            status = DriverStatus.OFFLINE,
            version = 1
        ),
        isBackendAvailable = isBackendAvailable,
        backendStatusText = backendStatusText,
        backendNotice = backendNotice,
        permissionState = PermissionState.Granted(LocationPrecision.PRECISE),
        locationServiceState = LocationServiceState.Enabled,
        trackingState = TrackingState.Stopped,
        isReconciling = isReconciling,
        isMutationOutcomeUnconfirmed = isMutationOutcomeUnconfirmed,
        isSessionActionRequired = isSessionActionRequired,
        isAccountPermissionRequired = isAccountPermissionRequired,
        hasStatusCheckCompleted = true,
        errorMessage = errorMessage
    )

    private fun setContent(uiState: DriverHomeUiState) {
        composeTestRule.setContent {
            RideHailingTheme {
                DriverHomeScreenContent(uiState = uiState, onAction = {})
            }
        }
    }
}
