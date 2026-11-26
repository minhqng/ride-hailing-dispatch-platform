package dev.ridehailing.mobile.presentation.rider.history

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import org.junit.Rule
import org.junit.Test

/**
 * Instrumented Compose proofs for the read-only trip-activity/history shell
 * (D-W09-06, D-W09-07). Renders [RiderTripHistoryScreenContent] with
 * text/semantic selectors per D policy (D-W02-08); no testTag usage.
 * Requires a device/emulator; ViewModel unit tests carry the state proof.
 */
class RiderTripHistoryScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun item(
        tripId: String = "trip-hist-1",
        state: String = "COMPLETED",
        isPaymentAuthorized: Boolean = true,
        receiptState: ReceiptPresentation = ReceiptPresentation.ReceiptUnavailable
    ) = TripHistoryItem(
        tripId = tripId,
        state = state,
        stateIsTerminal = receiptState == ReceiptPresentation.ReceiptUnavailable,
        fareAmountMinor = 185000L,
        fareCurrency = "VND",
        createdAt = "2026-10-25T09:00:00Z",
        lastUpdatedAt = "2026-10-25T09:05:00Z",
        isPaymentAuthorized = isPaymentAuthorized,
        receiptState = receiptState
    )

    private fun setContent(state: RiderTripHistoryUiState, onAction: (RiderTripHistoryUiAction) -> Unit = {}) {
        composeTestRule.setContent {
            RideHailingTheme {
                RiderTripHistoryScreenContent(uiState = state, onAction = onAction)
            }
        }
    }

    @Test
    fun loading_showsProgressMessage() {
        setContent(RiderTripHistoryUiState.Loading)
        composeTestRule.onNodeWithText("Đang tải lịch sử chuyến đi…").assertIsDisplayed()
    }

    @Test
    fun error_showsHonestMessageAndRetries() {
        val actions = mutableListOf<RiderTripHistoryUiAction>()
        setContent(RiderTripHistoryUiState.Error("The network is unavailable."), actions::add)
        composeTestRule.onNodeWithText("Không thể tải lịch sử chuyến đi").assertIsDisplayed()
        composeTestRule.onNodeWithText("The network is unavailable.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Thử lại").performClick()
        composeTestRule.runOnIdle {
            org.junit.Assert.assertEquals(listOf<RiderTripHistoryUiAction>(RiderTripHistoryUiAction.Refresh), actions)
        }
    }

    @Test
    fun empty_showsServerConfirmedAbsence() {
        setContent(RiderTripHistoryUiState.Empty(message = "No rides are available for this account yet."))
        composeTestRule.onNodeWithText("Chưa có chuyến đi").assertIsDisplayed()
        composeTestRule.onNodeWithText("No rides are available for this account yet.").assertIsDisplayed()
    }

    @Test
    fun content_rendersCanonicalTripFactsWithoutClaimingPaymentSuccess() {
        setContent(
            RiderTripHistoryUiState.Content(
                trips = listOf(item()),
                notice = "Until the ride history service is connected, this view shows the rides the server can confirm for this account."
            )
        )
        composeTestRule.onNodeWithText("Lịch sử chuyến đi").assertIsDisplayed()
        composeTestRule.onNodeWithText("Đã hoàn thành").assertIsDisplayed()
        composeTestRule.onNodeWithText("trip-hist-1").assertIsDisplayed()
        composeTestRule.onNodeWithText("185000 VND").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Uỷ quyền thanh toán: đã được dịch vụ chuyến đi ghi nhận."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Hoá đơn sẽ xuất hiện khi dịch vụ thanh toán được kết nối."
        ).assertIsDisplayed()
    }

    @Test
    fun content_nonTerminalTripShowsPendingPaymentWithoutCompletionClaim() {
        setContent(
            RiderTripHistoryUiState.Content(
                trips = listOf(
                    item(
                        tripId = "trip-hist-2",
                        state = "IN_PROGRESS",
                        receiptState = ReceiptPresentation.Pending
                    )
                )
            )
        )
        composeTestRule.onNodeWithText("Đang di chuyển").assertIsDisplayed()
        composeTestRule.onNodeWithText("Thanh toán đang chờ đến khi chuyến đi hoàn thành.").assertIsDisplayed()
    }

    @Test
    fun content_unauthorizedTripDoesNotClaimPaymentAuthorization() {
        setContent(
            RiderTripHistoryUiState.Content(
                trips = listOf(item(isPaymentAuthorized = false))
            )
        )
        composeTestRule.onNodeWithText(
            "Uỷ quyền thanh toán: đã được dịch vụ chuyến đi ghi nhận."
        ).assertDoesNotExist()
    }

    @Test
    fun content_refreshActionDispatched() {
        val actions = mutableListOf<RiderTripHistoryUiAction>()
        setContent(RiderTripHistoryUiState.Content(trips = listOf(item())), actions::add)
        composeTestRule.onNodeWithText("Làm mới").performClick()
        composeTestRule.runOnIdle {
            org.junit.Assert.assertEquals(listOf<RiderTripHistoryUiAction>(RiderTripHistoryUiAction.Refresh), actions)
        }
    }
}
