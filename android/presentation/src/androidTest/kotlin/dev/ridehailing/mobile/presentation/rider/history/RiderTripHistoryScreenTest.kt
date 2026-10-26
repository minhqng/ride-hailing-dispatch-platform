package dev.ridehailing.mobile.presentation.rider.history

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
        composeTestRule.onNodeWithText("Loading trip activity…").assertIsDisplayed()
    }

    @Test
    fun error_showsHonestMessageAndRetries() {
        val actions = mutableListOf<RiderTripHistoryUiAction>()
        setContent(RiderTripHistoryUiState.Error("The network is unavailable."), actions::add)
        composeTestRule.onNodeWithText("Trip Activity Unavailable").assertIsDisplayed()
        composeTestRule.onNodeWithText("The network is unavailable.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry").performClick()
        composeTestRule.runOnIdle {
            org.junit.Assert.assertEquals(listOf<RiderTripHistoryUiAction>(RiderTripHistoryUiAction.Refresh), actions)
        }
    }

    @Test
    fun empty_showsServerConfirmedAbsence() {
        setContent(RiderTripHistoryUiState.Empty(message = "No rides are available for this account yet."))
        composeTestRule.onNodeWithText("No Rides Yet").assertIsDisplayed()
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
        composeTestRule.onNodeWithText("Trip activity").assertIsDisplayed()
        composeTestRule.onNodeWithText("COMPLETED").assertIsDisplayed()
        composeTestRule.onNodeWithText("Trip ID: trip-hist-1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Fare: 185000 VND").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Payment authorization: recorded by the Trip service."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Receipt will appear here once the payment service is connected."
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
        composeTestRule.onNodeWithText("IN_PROGRESS").assertIsDisplayed()
        composeTestRule.onNodeWithText("Payment is pending until the ride completes.").assertIsDisplayed()
    }

    @Test
    fun content_unauthorizedTripDoesNotClaimPaymentAuthorization() {
        setContent(
            RiderTripHistoryUiState.Content(
                trips = listOf(item(isPaymentAuthorized = false))
            )
        )
        composeTestRule.onNodeWithText(
            "Payment authorization: recorded by the Trip service."
        ).assertDoesNotExist()
    }

    @Test
    fun content_refreshActionDispatched() {
        val actions = mutableListOf<RiderTripHistoryUiAction>()
        setContent(RiderTripHistoryUiState.Content(trips = listOf(item())), actions::add)
        composeTestRule.onNodeWithText("Refresh Activity").performClick()
        composeTestRule.runOnIdle {
            org.junit.Assert.assertEquals(listOf<RiderTripHistoryUiAction>(RiderTripHistoryUiAction.Refresh), actions)
        }
    }
}
