package dev.ridehailing.mobile.presentation.driver.home

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.navigation.production.DriverHomeMode
import org.junit.Rule
import org.junit.Test

/**
 * Instrumented Compose proofs for the P1 production permission wiring surface
 * (D-W04-02, D-W04-08, D-W05-01).
 *
 * Renders [DriverHomeScreenContent] per permission state with semantic/text
 * selectors per D policy (D-W02-08); no testTag usage. Requires a
 * device/emulator; ViewModel unit tests
 * ([DriverProductionPermissionBoundaryTest]) carry the state-machine proof,
 * and the OS launcher path itself is device-only by platform definition.
 * This file must at minimum compile in CI
 * (`:presentation:compileDebugAndroidTestKotlin`).
 */
class DriverHomePermissionScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test fun signOutRemainsReachableDuringRecovery() {
        val actions = mutableListOf<DriverHomeUiAction>()
        setContent(DriverHomeUiState.Content(isMutatingState = true), onAction = { actions.add(it) })
        composeTestRule.onNodeWithText("Đăng xuất").performScrollTo().assertIsEnabled().performClick()
        org.junit.Assert.assertEquals(listOf(DriverHomeUiAction.EndSession), actions)
    }

    private fun setContent(
        uiState: DriverHomeUiState,
        onAction: (DriverHomeUiAction) -> Unit = {},
        onGrantLocationAccess: () -> Unit = { onAction(DriverHomeUiAction.RequestPermission) },
        onOpenAppSettings: () -> Unit = { onAction(DriverHomeUiAction.OpenSettings) },
        onOpenLocationSettings: () -> Unit = { onAction(DriverHomeUiAction.EnableLocationServices) }
    ) {
        composeTestRule.setContent {
            RideHailingTheme {
                // The Driver app has two canonical home panes ("Tổng quan" and
                // "Tìm khách", docs/06 §3.6). The permission and power controls
                // live in the dispatch pane, so the proofs must render it.
                DriverHomeScreenContent(
                    uiState = uiState,
                    onAction = onAction,
                    onGrantLocationAccess = onGrantLocationAccess,
                    onOpenAppSettings = onOpenAppSettings,
                    onOpenLocationSettings = onOpenLocationSettings,
                    presentation = DriverHomeMode.FIND_RIDER
                )
            }
        }
    }

    @Test
    fun notDetermined_rendersGrantAndRoutesTapToGrantCallback() {
        var granted = false
        setContent(
            DriverHomeUiState.Content(permissionState = PermissionState.NotDetermined),
            onGrantLocationAccess = { granted = true }
        )

        composeTestRule.onNodeWithText("Cấp quyền vị trí").assertExists()
        composeTestRule.onNodeWithText("Cấp quyền vị trí").performScrollTo().assertIsDisplayed().performClick()
        org.junit.Assert.assertTrue("Grant tap must reach the production permission launcher path.", granted)
    }

    @Test
    fun notDetermined_defaultWiringEmitsRequestPermission() {
        val actions = mutableListOf<DriverHomeUiAction>()
        composeTestRule.setContent {
            RideHailingTheme {
                DriverHomeScreenContent(
                    uiState = DriverHomeUiState.Content(permissionState = PermissionState.NotDetermined),
                    onAction = { actions.add(it) },
                    presentation = DriverHomeMode.FIND_RIDER
                )
            }
        }

        composeTestRule.onNodeWithText("Cấp quyền vị trí").performScrollTo().assertIsDisplayed().performClick()
        org.junit.Assert.assertTrue("Default wiring must record the permission request initiation.",
            actions.contains(DriverHomeUiAction.RequestPermission))
    }

    @Test
    fun granted_hidesGrantButton() {
        setContent(
            DriverHomeUiState.Content(
                permissionState = PermissionState.Granted(LocationPrecision.PRECISE)
            )
        )

        composeTestRule.onNodeWithText("Cấp quyền vị trí").assertDoesNotExist()
        composeTestRule.onNodeWithText("Đã cấp vị trí chính xác").assertExists()
    }

    @Test
    fun permanentlyDenied_rendersSettingsEntryPoint() {
        var opened = false
        setContent(
            DriverHomeUiState.Content(permissionState = PermissionState.PermanentlyDenied),
            onOpenAppSettings = { opened = true }
        )

        composeTestRule.onNodeWithText("Mở cài đặt ứng dụng").assertExists()
        composeTestRule.onNodeWithText("Mở cài đặt ứng dụng").performScrollTo().assertIsDisplayed().performClick()
        org.junit.Assert.assertTrue("Permanently denied must offer the system settings path, never a request loop.", opened)
    }

    @Test
    fun disabledServices_rendersLocationSettingsEntryPoint() {
        var opened = false
        setContent(
            DriverHomeUiState.Content(locationServiceState = LocationServiceState.Disabled),
            onOpenLocationSettings = { opened = true }
        )

        composeTestRule.onNodeWithText("Bật vị trí trong Cài đặt").assertExists()
        composeTestRule.onNodeWithText("Bật vị trí trong Cài đặt").performScrollTo().assertIsDisplayed().performClick()
        org.junit.Assert.assertTrue("Disabled services must offer the system location settings path.", opened)
    }

    @Test
    fun blockedGoOnline_offersThePermissionActionInsteadOfADeadButton() {
        var granted = false
        setContent(
            DriverHomeUiState.Content(
                isBackendAvailable = true,
                driverState = dev.ridehailing.mobile.domain.driver.DriverState(
                    driverId = "driver-1",
                    status = dev.ridehailing.mobile.domain.driver.DriverStatus.OFFLINE,
                    version = 1
                ),
                permissionState = PermissionState.Denied,
                locationServiceState = LocationServiceState.Enabled
            ),
            onGrantLocationAccess = { granted = true }
        )

        composeTestRule
            .onNodeWithText("Không thể bật nhận chuyến: Cần cấp quyền vị trí.")
            .performScrollTo()
            .assertExists()
        composeTestRule
            .onNodeWithText("Cấp quyền vị trí để nhận chuyến")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        org.junit.Assert.assertTrue(
            "A blocked GoOnline must route to the concrete permission fix.",
            granted
        )
    }

    @Test
    fun eligibleGoOnline_enablesButton() {
        setContent(
            DriverHomeUiState.Content(
                isBackendAvailable = true,
                driverState = dev.ridehailing.mobile.domain.driver.DriverState(
                    driverId = "driver-1",
                    status = dev.ridehailing.mobile.domain.driver.DriverStatus.OFFLINE,
                    version = 1
                ),
                permissionState = PermissionState.Granted(LocationPrecision.PRECISE),
                locationServiceState = LocationServiceState.Enabled
            )
        )

        composeTestRule.onNodeWithText("Bắt đầu nhận chuyến").assertExists()
        composeTestRule.onNodeWithText("Bắt đầu nhận chuyến").assertIsEnabled()
    }
}
