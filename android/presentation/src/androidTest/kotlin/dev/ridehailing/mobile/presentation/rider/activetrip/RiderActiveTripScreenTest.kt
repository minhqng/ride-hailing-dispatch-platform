package dev.ridehailing.mobile.presentation.rider.activetrip

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import org.junit.Rule
import org.junit.Test

/**
 * Instrumented Compose proofs for Rider active-trip, W7 cancellation and
 * W8 progressive matching states. Renders [RiderActiveTripScreenContent] with
 * semantic/text selectors per D policy (D-W02-08); no testTag usage.
 * Requires a device/emulator; ViewModel unit tests carry the state-machine
 * proof.
 */
class RiderActiveTripScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun info(
        assignedDriverId: String? = null,
        reservationId: String? = null
    ) = RiderActiveTripUiState.ActiveTripInfo(
        tripId = "trip-ui-1",
        statusVersion = 5L,
        matchingRound = 1,
        assignedDriverId = assignedDriverId,
        reservationId = reservationId,
        isPaymentAuthorized = false,
        fareAmountMinor = 185000L,
        fareCurrency = "VND"
    )

    private var installed = false
    private val renderedState = mutableStateOf<RiderActiveTripUiState>(RiderActiveTripUiState.Loading)
    private var actionHandler: (RiderActiveTripUiAction) -> Unit = {}

    private fun setContent(
        uiState: RiderActiveTripUiState,
        onAction: (RiderActiveTripUiAction) -> Unit = {}
    ) {
        if (installed) {
            composeTestRule.runOnIdle {
                actionHandler = onAction
                renderedState.value = uiState
            }
        } else {
            actionHandler = onAction
            renderedState.value = uiState
            composeTestRule.setContent {
                RideHailingTheme {
                    RiderActiveTripScreenContent(uiState = renderedState.value, onAction = { actionHandler(it) })
                }
            }
            installed = true
        }
    }

    @Test
    fun cancelConfirmation_dispatchesOnlyExplicitConfirmation() {
        val actions = mutableListOf<RiderActiveTripUiAction>()
        setContent(RiderActiveTripUiState.CancelConfirm(RiderActiveTripUiState.Matching(info())), actions::add)
        composeTestRule.onNodeWithText("Cancel this ride?").assertIsDisplayed()
        composeTestRule.onNodeWithText("Confirm cancellation").performScrollTo().performClick()
        assertEquals(listOf(RiderActiveTripUiAction.ConfirmCancel), actions)
    }

    @Test
    fun cancellingAndConflict_doNotPretendCancellationSucceeded() {
        val matching = RiderActiveTripUiState.Matching(info())
        setContent(RiderActiveTripUiState.Cancelling(matching))
        composeTestRule.onNodeWithText("Checking cancellation…").assertIsDisplayed()
        composeTestRule.onNodeWithText("Confirm cancellation").assertDoesNotExist()
        setContent(RiderActiveTripUiState.CancelConflict(matching))
        composeTestRule.onNodeWithText("Ride already advanced").assertIsDisplayed()
        composeTestRule.onNodeWithText("Cancellation was not applied. Review the current ride status.").assertIsDisplayed()
    }

    @Test
    fun progressiveSearch_rendersServerStageAndUnknownOutcome() {
        setContent(RiderActiveTripUiState.Matching(info().copy(matchingStage = "S1", matchingStatus = "OPEN")))
        composeTestRule.onNodeWithText("Expanding search…").assertIsDisplayed()
        setContent(RiderActiveTripUiState.Matching(info().copy(matchingStage = "S2", matchingStatus = "EXHAUSTED")))
        composeTestRule.onNodeWithText("Checking search outcome…").assertIsDisplayed()
        setContent(RiderActiveTripUiState.Matching(info().copy(matchingStage = "S2", matchingStatus = "UNKNOWN")))
        composeTestRule.onNodeWithText("Recovering search status…").assertIsDisplayed()
    }

    @Test
    fun matching_rendersMatchingStatus() {
        setContent(RiderActiveTripUiState.Matching(info()))

        composeTestRule.onNodeWithText("Matching").assertIsDisplayed()
        composeTestRule.onNodeWithText("Looking for a suitable driver…").assertIsDisplayed()
        composeTestRule.onNodeWithText("Refresh status").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun assigned_rendersAssignedStatusWithDriverReference() {
        setContent(
            RiderActiveTripUiState.Assigned(
                info(assignedDriverId = "driver-w05-a", reservationId = "res-1")
            )
        )

        composeTestRule.onNodeWithText("Driver reserved").assertIsDisplayed()
        composeTestRule.onNodeWithText("A driver has been reserved").assertIsDisplayed()
        composeTestRule.onNodeWithText("Driver reference: driver-w05-a").assertIsDisplayed()
    }

    @Test
    fun acceptedAndReady_renderDistinctStatuses() {
        setContent(
            RiderActiveTripUiState.Accepted(
                info(assignedDriverId = "driver-w05-a", reservationId = "res-1")
            )
        )
        composeTestRule.onNodeWithText("Driver accepted").assertIsDisplayed()
        composeTestRule.onNodeWithText("Your driver accepted the ride").assertIsDisplayed()

        setContent(
            RiderActiveTripUiState.ReadyToStart(
                info(assignedDriverId = "driver-w05-a", reservationId = "res-1")
            )
        )
        composeTestRule.onNodeWithText("Ready to start").assertIsDisplayed()
        composeTestRule.onNodeWithText("Your ride is ready to start").assertIsDisplayed()
    }

    @Test
    fun driverIdentity_shownOnlyWhenActuallyPresent() {
        setContent(RiderActiveTripUiState.Matching(info()))

        composeTestRule.onNodeWithText("Matching").assertIsDisplayed()
        composeTestRule.onNodeWithText("Driver reference: driver-w05-a").assertDoesNotExist()
        // No fabricated ETA, plate, photo or location affordances.
        composeTestRule.onNodeWithText("ETA", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("license plate", substring = true).assertDoesNotExist()
    }

    @Test
    fun acceptedWithPin_rendersGroupedPinAndSpokenDigitSemantics() {
        setContent(
            RiderActiveTripUiState.Accepted(
                info(assignedDriverId = "driver-w05-a", reservationId = "res-1"),
                pickupPin = PickupPinUiState.Pin("123456", "2099-12-31T23:59:59Z")
            )
        )

        composeTestRule.onNodeWithText("123 456").assertIsDisplayed()
        composeTestRule
            .onNodeWithContentDescription("Pickup PIN 1 2 3 4 5 6")
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("Expires at: 2099-12-31T23:59:59Z").assertIsDisplayed()
    }

    @Test
    fun refresh_invokesRefreshEvent() {
        val actions = mutableListOf<RiderActiveTripUiAction>()
        setContent(RiderActiveTripUiState.Matching(info()), onAction = { actions.add(it) })

        composeTestRule.onNodeWithText("Refresh status").performScrollTo().assertIsDisplayed().performClick()

        assertEquals(listOf(RiderActiveTripUiAction.Refresh), actions)
    }

    @Test
    fun loadingAndError_areDistinguishable() {
        setContent(RiderActiveTripUiState.Loading)
        composeTestRule.onNodeWithText("Loading current ride…").assertIsDisplayed()

        setContent(RiderActiveTripUiState.Unauthorized("Authentication required."))
        composeTestRule.onNodeWithText("Session expired").assertIsDisplayed()
        composeTestRule.onNodeWithText("Authentication required.").assertIsDisplayed()
    }

    @Test
    fun terminal_statesAreDistinguishable() {
        setContent(RiderActiveTripUiState.Completed(info()))
        composeTestRule.onNodeWithText("Completed").assertIsDisplayed()
        composeTestRule.onNodeWithText("Your ride is completed").assertIsDisplayed()

        setContent(RiderActiveTripUiState.Cancelled(info()))
        composeTestRule.onNodeWithText("Cancelled").assertIsDisplayed()

        setContent(RiderActiveTripUiState.MatchFailed(info()))
        composeTestRule.onNodeWithText("No driver found").assertIsDisplayed()
    }

    @Test
    fun recovering_rendersReplacementStatusWithSameFareNote() {
        setContent(RiderActiveTripUiState.Recovering(info(
            assignedDriverId = "driver-w05-a",
            reservationId = "res-1"
        )))

        composeTestRule.onNodeWithText("Đang tìm tài xế").assertIsDisplayed()
        composeTestRule.onNodeWithText("Đang tìm tài xế thay thế").assertIsDisplayed()
        composeTestRule.onNodeWithText("Trip ID: trip-ui-1").assertIsDisplayed()
        composeTestRule.onNodeWithText("Tài xế trước: driver-w05-a").assertIsDisplayed()
        composeTestRule.onNodeWithText("Fare: 185000 VND").assertIsDisplayed()
        composeTestRule
            .onNodeWithText("Cùng chuyến đi, cùng giá cước — không cần đặt lại.")
            .assertIsDisplayed()
    }

    @Test
    fun networkUnavailable_preservesLastKnownWithRetry() {
        val actions = mutableListOf<RiderActiveTripUiAction>()
        setContent(
            RiderActiveTripUiState.NetworkUnavailable(
                message = "Network connection is unavailable.",
                lastKnown = RiderActiveTripUiState.Assigned(
                    info(assignedDriverId = "driver-w05-a", reservationId = "res-1")
                )
            ),
            onAction = { actions.add(it) }
        )

        composeTestRule.onNodeWithText("Network connection is unavailable.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Driver reference: driver-w05-a").assertIsDisplayed()
        composeTestRule.onNodeWithText("Retry status check").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(listOf(RiderActiveTripUiAction.Refresh), actions)
    }
}
