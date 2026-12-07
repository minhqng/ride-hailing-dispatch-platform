package dev.ridehailing.mobile.presentation.driver.home

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.navigation.production.DriverHomeMode
import org.junit.Rule
import org.junit.Test

/**
 * Instrumented Compose proofs for the D-W13-11 user-visible recovery surface:
 * when local tracking enters [TrackingState.RecoveryRequired], the driver
 * sees the interrupted reason and retains an explicit, ordinarily-fenced
 * recovery action; while any mutation fence is held the recovery action is
 * disabled. State-machine behavior is covered by
 * DriverTrackingRecoveryCompletenessTest (JVM); rendering here is
 * device/emulator-only by platform definition.
 */
class DriverTrackingRecoveryScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val rotatedReason =
        "Driver session was rotated on the server. Recovery required before tracking can resume."

    private fun recoveryUiState(
        isMutatingState: Boolean = false
    ) = DriverHomeUiState.Content(
        driverState = DriverState(
            driverId = "driver-1",
            status = DriverStatus.AVAILABLE,
            version = 7,
            sessionEpoch = 1L
        ),
        isBackendAvailable = true,
        backendStatusText = "Dispatch Connected — AVAILABLE",
        hasStatusCheckCompleted = true,
        permissionState = PermissionState.Granted(LocationPrecision.PRECISE),
        locationServiceState = LocationServiceState.Enabled,
        trackingState = TrackingState.RecoveryRequired(rotatedReason),
        isMutatingState = isMutatingState
    )

    @Test
    fun recoveryRequiredReasonIsVisibleAndRecoveryActionIsDispatched() {
        val actions = mutableListOf<DriverHomeUiAction>()
        composeTestRule.setContent {
            RideHailingTheme {
                // Tracking recovery belongs to the dispatch pane of the two
                // canonical Driver home panes (docs/06 §3.6).
                DriverHomeScreenContent(
                    uiState = recoveryUiState(),
                    onAction = { actions.add(it) },
                    presentation = DriverHomeMode.FIND_RIDER
                )
            }
        }
        composeTestRule.onNodeWithText("Theo dõi bị gián đoạn: $rotatedReason")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Khôi phục phiên tài xế")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        org.junit.Assert.assertEquals(listOf(DriverHomeUiAction.RecoverSession), actions)
    }

    @Test
    fun recoveryActionStaysFencedWhileAMutationIsInFlight() {
        val actions = mutableListOf<DriverHomeUiAction>()
        composeTestRule.setContent {
            RideHailingTheme {
                DriverHomeScreenContent(
                    uiState = recoveryUiState(isMutatingState = true),
                    onAction = { actions.add(it) },
                    presentation = DriverHomeMode.FIND_RIDER
                )
            }
        }
        composeTestRule.onNodeWithText("Theo dõi bị gián đoạn: $rotatedReason")
            .performScrollTo()
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Khôi phục phiên tài xế")
            .performScrollTo()
            .assertIsNotEnabled()
        org.junit.Assert.assertEquals(emptyList<DriverHomeUiAction>(), actions)
    }
}
