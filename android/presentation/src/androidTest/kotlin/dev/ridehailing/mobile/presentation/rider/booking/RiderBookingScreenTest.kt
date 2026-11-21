package dev.ridehailing.mobile.presentation.rider.booking

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

/**
 * Instrumented Compose proofs for the A-W04 Rider booking states (A-W04-M02, §49).
 * Renders [RiderBookingScreenContent] per state with semantic/text selectors per D policy
 * (D-W02-08); no testTag usage. Requires a device/emulator (same harness as
 * ResilienceComponentsTest); ViewModel unit tests carry the state-machine proof.
 */
class RiderBookingScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun setContent(
        uiState: RiderBookingUiState,
        onAction: (RiderBookingUiAction) -> Unit = {},
        mapReadinessOverride: dev.ridehailing.mobile.presentation.map.RideMapReadiness? = null
    ) {
        composeTestRule.setContent {
            RideHailingTheme {
                RiderBookingScreenContent(
                    uiState = uiState,
                    onAction = onAction,
                    mapReadinessOverride = mapReadinessOverride
                )
            }
        }
    }

    @Test
    fun editing_rendersMapFirstFormAndDisabledSubmit() {
        // W14 map slice: the Editing state is now the map-first form; the four
        // coordinate fields live behind the explicit manual fallback.
        var submitted = false
        setContent(
            RiderBookingUiState.Editing(canSubmit = false),
            onAction = { if (it is RiderBookingUiAction.SubmitRide) submitted = true },
            mapReadinessOverride = dev.ridehailing.mobile.presentation.map.RideMapReadiness.UNAVAILABLE
        )

        composeTestRule.onNodeWithText("Đi đâu hôm nay?").assertExists()
        composeTestRule.onNodeWithText("Đặt xe").assertExists()
        composeTestRule.onNodeWithText("Nhập tọa độ thủ công").performClick()

        composeTestRule.onNodeWithText("Pickup Latitude").assertExists()
        composeTestRule.onNodeWithText("Pickup Longitude").assertExists()
        composeTestRule.onNodeWithText("Dropoff Latitude").assertExists()
        composeTestRule.onNodeWithText("Dropoff Longitude").assertExists()
        composeTestRule.onNodeWithText("Đặt xe").performClick()
        assertFalse("Disabled submit must not emit SubmitRide.", submitted)
    }

    @Test
    fun editing_routesFieldInputIntoActions() {
        val actions = mutableListOf<RiderBookingUiAction>()
        setContent(
            RiderBookingUiState.Editing(
                input = RiderBookingInput(),
                canSubmit = true
            ),
            onAction = { actions.add(it) },
            mapReadinessOverride = dev.ridehailing.mobile.presentation.map.RideMapReadiness.UNAVAILABLE
        )

        composeTestRule.onNodeWithText("Nhập tọa độ thủ công").performClick()
        composeTestRule.onNodeWithText("Pickup Latitude").performTextInput("10.772")

        assertTrue(
            "Expected PickupLatitudeChanged, got $actions.",
            actions.any { it is RiderBookingUiAction.PickupLatitudeChanged },
        )
    }

    @Test
    fun submitting_rendersSubmittingStatus() {
        setContent(RiderBookingUiState.Submitting())

        composeTestRule.onNodeWithText("Submitting ride request…").assertExists()
    }

    @Test
    fun checkingExistingTrip_rendersReconciliationStatus() {
        setContent(RiderBookingUiState.CheckingExistingTrip())

        composeTestRule.onNodeWithText("Checking existing trip with server…").assertExists()
    }

    @Test
    fun validationError_rendersMessageWithEditAction() {
        var dismissed = false
        setContent(
            RiderBookingUiState.ValidationError(
                message = "Enter valid decimal coordinates.",
                input = RiderBookingInput()
            ),
            onAction = { if (it is RiderBookingUiAction.DismissError) dismissed = true }
        )

        composeTestRule.onNodeWithText("Enter valid decimal coordinates.").assertExists()
        composeTestRule.onNodeWithText("Edit details").performClick()
        assertTrue("Edit details must emit DismissError.", dismissed)
    }

    @Test
    fun networkUnavailable_rendersOfflineBannerWithSameKeyRetry() {
        var retried = false
        setContent(
            RiderBookingUiState.NetworkUnavailable(
                message = "Network connection is unavailable.",
                input = RiderBookingInput()
            ),
            onAction = { if (it is RiderBookingUiAction.RetryPending) retried = true }
        )

        composeTestRule.onNodeWithText("Network connection is unavailable.").assertExists()
        composeTestRule.onNodeWithText("Retry request").performClick()
        assertTrue("Retry request must emit RetryPending.", retried)
    }

    @Test
    fun created_rendersCanonicalTripSnapshot() {
        setContent(
            RiderBookingUiState.Created(
                tripId = "trip-1",
                tripState = "MATCHING",
                statusVersion = 1L,
                fareAmountMinor = 185000L,
                fareCurrency = "VND",
                createdAt = "2026-10-05T09:00:00Z"
            )
        )

        composeTestRule.onNodeWithText("Trip ID: trip-1").assertExists()
        composeTestRule.onNodeWithText("Status: MATCHING").assertExists()
        composeTestRule.onNodeWithText("Fare: 185000 VND").assertExists()
    }

    @Test
    fun failed_rendersTerminalMessageWithEditAction() {
        var dismissed = false
        setContent(
            RiderBookingUiState.Failed(
                message = "The Idempotency-Key was already used with a different request.",
                input = RiderBookingInput()
            ),
            onAction = { if (it is RiderBookingUiAction.DismissError) dismissed = true }
        )

        composeTestRule.onNodeWithText("Ride request failed").assertExists()
        composeTestRule.onNodeWithText("Edit details").performClick()
        assertTrue("Edit details must emit DismissError.", dismissed)
    }
}
