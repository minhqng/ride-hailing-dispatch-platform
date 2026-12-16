package dev.ridehailing.mobile.presentation.rider.booking

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
        onNavigateToHome: () -> Unit = {},
        mapReadinessOverride: dev.ridehailing.mobile.presentation.map.RideMapReadiness? = null
    ) {
        composeTestRule.setContent {
            RideHailingTheme {
                RiderBookingScreenContent(
                    uiState = uiState,
                    onAction = onAction,
                    onNavigateToHome = onNavigateToHome,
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

        composeTestRule.onNodeWithText("Bạn muốn đi đâu?").assertExists()
        composeTestRule.onNodeWithText("Đặt xe").assertExists()
        composeTestRule.onNodeWithText("Nhập tọa độ thủ công").performScrollTo().performClick()

        composeTestRule.onNodeWithText("Vĩ độ điểm đón").assertExists()
        composeTestRule.onNodeWithText("Kinh độ điểm đón").assertExists()
        composeTestRule.onNodeWithText("Vĩ độ điểm đến").assertExists()
        composeTestRule.onNodeWithText("Kinh độ điểm đến").assertExists()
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

        composeTestRule.onNodeWithText("Nhập tọa độ thủ công").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Vĩ độ điểm đón").performScrollTo().performTextInput("10.772")

        assertTrue(
            "Expected PickupLatitudeChanged, got $actions.",
            actions.any { it is RiderBookingUiAction.PickupLatitudeChanged },
        )
    }

    @Test
    fun submitting_rendersSubmittingStatus() {
        setContent(RiderBookingUiState.Submitting())

        composeTestRule.onNodeWithText("Đang gửi yêu cầu đặt xe…").assertExists()
    }

    @Test
    fun checkingExistingTrip_rendersReconciliationStatus() {
        setContent(RiderBookingUiState.CheckingExistingTrip())

        composeTestRule.onNodeWithText("Đang kiểm tra chuyến đi hiện có…").assertExists()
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
        composeTestRule.onNodeWithText("Chỉnh sửa").performClick()
        assertTrue("Chỉnh sửa must emit DismissError.", dismissed)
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
        composeTestRule.onNodeWithText("Thử lại").performClick()
        assertTrue("Thử lại must emit RetryPending.", retried)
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

        composeTestRule.onNodeWithText("Mã chuyến").assertExists()
        composeTestRule.onNodeWithText("trip-1").assertExists()
        composeTestRule.onNodeWithText("Trạng thái").assertExists()
        composeTestRule.onNodeWithText("Đang tìm tài xế").assertExists()
        composeTestRule.onNodeWithText("Giá cước").assertExists()
        composeTestRule.onNodeWithText("185.000 ₫").assertExists()
        composeTestRule.onNodeWithText("185000 VND").assertDoesNotExist()
    }

    @Test
    fun cancelledCreated_neverShowsPreBookingConfirmationOrFare() {
        setContent(
            RiderBookingUiState.Created(
                tripId = "trip-cancelled",
                tripState = "CANCELLED",
                statusVersion = 2L,
                fareAmountMinor = 20000L,
                fareCurrency = "VND",
                createdAt = "2026-10-05T09:00:00Z"
            )
        )

        composeTestRule.onNodeWithText("Chuyến đã huỷ").assertExists()
        composeTestRule.onNodeWithText("Chuyến đi đã tạo").assertDoesNotExist()
        composeTestRule.onNodeWithText("Yêu cầu đặt xe của bạn đã được ghi nhận.")
            .assertDoesNotExist()
        composeTestRule.onNodeWithText("Giá cước").assertDoesNotExist()
        composeTestRule.onNodeWithText("20.000 ₫").assertDoesNotExist()
        composeTestRule.onNodeWithText("Xem chuyến đi").assertDoesNotExist()
    }

    @Test
    fun matchFailedCreated_offersRebookAndHomeActions() {
        var action: RiderBookingUiAction? = null
        var wentHome = 0
        setContent(
            RiderBookingUiState.Created(
                tripId = "trip-failed",
                tripState = "MATCH_FAILED",
                statusVersion = 7L,
                fareAmountMinor = 185000L,
                fareCurrency = "VND",
                createdAt = "2026-10-05T09:00:00Z"
            ),
            onAction = { action = it },
            onNavigateToHome = { wentHome++ }
        )

        composeTestRule.onNodeWithText("Đặt lại").performClick()
        assertTrue(action is RiderBookingUiAction.StartNewBooking)
        composeTestRule.onNodeWithText("Về trang chủ").performClick()
        assertTrue(wentHome == 1)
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

        composeTestRule.onNodeWithText("Không thể đặt xe").assertExists()
        composeTestRule.onNodeWithText("Chỉnh sửa").performClick()
        assertTrue("Chỉnh sửa must emit DismissError.", dismissed)
    }
}
