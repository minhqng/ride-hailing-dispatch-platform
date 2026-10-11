package dev.ridehailing.mobile.presentation.rider.activetrip

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import org.junit.Rule
import org.junit.Test

/**
 * Instrumented Compose proofs for the A-W05 Rider active-trip states
 * (A-W05-M02). Renders [RiderActiveTripScreenContent] per state with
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

    private fun setContent(
        uiState: RiderActiveTripUiState,
        onAction: (RiderActiveTripUiAction) -> Unit = {}
    ) {
        composeTestRule.setContent {
            RideHailingTheme {
                RiderActiveTripScreenContent(uiState = uiState, onAction = onAction)
            }
        }
    }

    @Test
    fun matching_rendersMatchingStatus() {
        setContent(RiderActiveTripUiState.Matching(info()))

        composeTestRule.onNodeWithText("Matching").assertIsDisplayed()
        composeTestRule.onNodeWithText("Looking for a suitable driver…").assertIsDisplayed()
        composeTestRule.onNodeWithText("Refresh status").assertIsDisplayed()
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
    fun refresh_invokesRefreshEvent() {
        val actions = mutableListOf<RiderActiveTripUiAction>()
        setContent(RiderActiveTripUiState.Matching(info()), onAction = { actions.add(it) })

        composeTestRule.onNodeWithText("Refresh status").performClick()

        assert(actions.any { it is RiderActiveTripUiAction.Refresh }) {
            "Expected Refresh, got $actions."
        }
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
        setContent(RiderActiveTripUiState.Recovering(info()))

        composeTestRule.onNodeWithText("Finding replacement").assertIsDisplayed()
        composeTestRule.onNodeWithText("Finding a replacement driver…").assertIsDisplayed()
        composeTestRule
            .onNodeWithText("Same ride, same fare — no new booking is needed.")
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
        composeTestRule.onNodeWithText("Retry status check").performClick()
        assert(actions.any { it is RiderActiveTripUiAction.Refresh }) {
            "Expected Refresh, got $actions."
        }
    }
}
