package dev.ridehailing.mobile.presentation.driver.trip

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * Instrumented UI tests for [DriverTripScreenContent] (D-W10-01 through D-W10-08).
 * Tests rendering, action routing, and distinct lifecycle presentation on an Android device/emulator.
 */
class DriverTripScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val sampleTrip = DriverTripUiState.ActiveDriverTripInfo(
        tripId = "trip-w10-proof",
        statusVersion = 1L,
        state = "READY_TO_START",
        matchingRound = 1,
        assignedDriverId = "driver-123",
        reservationId = "res-456",
        isPaymentAuthorized = true,
        fareAmountMinor = 150000L,
        fareCurrency = "VND",
        pickup = GeoPoint(10.762622, 106.660172),
        dropoff = GeoPoint(10.776889, 106.700806),
        createdAt = "2026-10-25T10:00:00Z",
        lastUpdatedAt = "2026-10-25T10:05:00Z"
    )

    @Test
    fun readyToStart_showsStartButtonAndTripDetails() {
        val actions = mutableListOf<DriverTripUiAction>()
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.ReadyToStart(
                        trip = sampleTrip,
                        pickupVerificationState = PickupVerificationState.Verified("verified", "")
                    ),
                    canStart = true,
                    onAction = { actions.add(it) }
                )
            }
        }

        composeTestRule.onNodeWithText("Ready to Start").assertExists()
        composeTestRule.onNodeWithText("Trip: trip-w10-proof").assertExists()
        composeTestRule.onNodeWithText("Start Ride").assertExists().performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(listOf(DriverTripUiAction.StartRide), actions)
    }

    @Test
    fun inProgress_showsCompleteButtonAndTrackingIndicator() {
        val actions = mutableListOf<DriverTripUiAction>()
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.InProgress(
                        trip = sampleTrip,
                        trackingState = TrackingState.Running("session-test-w10", 1000L)
                    ),
                    canStart = false,
                    onAction = { actions.add(it) }
                )
            }
        }

        composeTestRule.onNodeWithText("Ride In Progress").assertExists()
        composeTestRule.onNodeWithText("Tracking: Active").assertExists()
        composeTestRule.onNodeWithText("Foreground location tracking is actively capturing.").assertExists()
        composeTestRule.onNodeWithText("Complete Ride").assertExists().performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(listOf(DriverTripUiAction.CompleteRide), actions)
    }

    @Test
    fun inProgress_whenTrackingStopped_showsWarningNotice() {
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.InProgress(
                        trip = sampleTrip,
                        trackingState = TrackingState.Stopped
                    ),
                    canStart = false,
                    onAction = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Ride In Progress").assertExists()
        composeTestRule.onNodeWithText("Tracking: Stopped").assertExists()
        composeTestRule.onNodeWithText("Location tracking is not running. Driver location is not being uploaded.").assertExists()
    }

    @Test
    fun completed_showsTerminalSummaryAndReceiptNotice() {
        val actions = mutableListOf<DriverTripUiAction>()
        var navigatedBack = false
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.Completed(
                        trip = sampleTrip,
                        paymentState = PaymentReceiptState.PendingReview("pending", "Settlement in progress")
                    ),
                    canStart = false,
                    onAction = { actions.add(it) },
                    onNavigateBack = { navigatedBack = true }
                )
            }
        }

        composeTestRule.onNodeWithText("Completed").assertExists()
        composeTestRule.onNodeWithText("Payment: Pending Review").assertExists()
        composeTestRule.onNodeWithText("Go Offline & Finish").assertExists().performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(1, actions.size)
        val action = actions[0] as DriverTripUiAction.DriverGoOffline
        action.onComplete.invoke()
        assertEquals(true, navigatedBack)
    }

    @Test
    fun unknownOutcome_showsReconciliationNotice() {
        val actions = mutableListOf<DriverTripUiAction>()
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.UnknownOutcome(
                        message = "Network timeout during start",
                        pendingAction = "START"
                    ),
                    canStart = false,
                    onAction = { actions.add(it) }
                )
            }
        }

        composeTestRule.onNodeWithText("Unknown Outcome").assertExists()
        composeTestRule.onNodeWithText("Network timeout during start").assertExists()
        composeTestRule.onNodeWithText("Reconcile Status").assertExists().performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(listOf(DriverTripUiAction.ReconcileUnknown), actions)
    }

    @Test
    fun readyToStart_showsUnableButtonAndTriggersAction() {
        val actions = mutableListOf<DriverTripUiAction>()
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.ReadyToStart(
                        trip = sampleTrip,
                        pickupVerificationState = PickupVerificationState.Unverified
                    ),
                    canStart = false,
                    canReportUnable = true,
                    onAction = { actions.add(it) }
                )
            }
        }

        composeTestRule.onNodeWithText("Unable to Pick Up").assertExists().performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(listOf(DriverTripUiAction.RequestUnableToPickup), actions)
    }

    @Test
    fun readyToStart_withConfirmationDialog_showsDialogAndActions() {
        val actions = mutableListOf<DriverTripUiAction>()
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.ReadyToStart(
                        trip = sampleTrip,
                        pickupVerificationState = PickupVerificationState.Unverified,
                        showUnableConfirmation = true
                    ),
                    canStart = false,
                    canReportUnable = true,
                    onAction = { actions.add(it) }
                )
            }
        }

        composeTestRule.onNodeWithText("Unable to Pick Up?").assertExists()
        composeTestRule.onNodeWithText("Cancel").assertExists().performClick()
        assertEquals(listOf(DriverTripUiAction.DismissUnableToPickupConfirmation), actions)

        actions.clear()
        composeTestRule.onNodeWithText("Confirm").assertExists().performClick()
        assertEquals(listOf(DriverTripUiAction.ConfirmUnableToPickup), actions)
    }

    @Test
    fun inProgress_doesNotShowUnableToPickupButton() {
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.InProgress(
                        trip = sampleTrip,
                        trackingState = TrackingState.Running("session-test-w10", 1000L)
                    ),
                    canStart = false,
                    canReportUnable = false,
                    onAction = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Unable to Pick Up").assertDoesNotExist()
    }

    @Test
    fun superseded_showsReleasedStatusAndNoMutationControls() {
        val actions = mutableListOf<DriverTripUiAction>()
        var navigatedBack = false
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.Superseded(
                        trip = sampleTrip,
                        reason = "Ride entered recovery. You are no longer assigned to this trip.",
                        recovering = true
                    ),
                    canStart = false,
                    onAction = { actions.add(it) },
                    onNavigateBack = { navigatedBack = true }
                )
            }
        }

        composeTestRule.onNodeWithText("Assignment Released").assertExists()
        composeTestRule.onNodeWithText("Ride in Recovery").assertExists()
        composeTestRule.onNodeWithText("Ride entered recovery. You are no longer assigned to this trip.").assertExists()
        composeTestRule.onNodeWithText("Start Ride").assertDoesNotExist()
        composeTestRule.onNodeWithText("Complete Ride").assertDoesNotExist()
        composeTestRule.onNodeWithText("Unable to Pick Up").assertDoesNotExist()

        composeTestRule.onNodeWithText("Return to Dashboard").assertExists().performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(1, actions.size)
        val action = actions[0] as DriverTripUiAction.AcknowledgeSuperseded
        action.onComplete.invoke()
        assertEquals(true, navigatedBack)
    }

    @Test
    fun superseded_by_replacement_does_not_claim_recovery() {
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.Superseded(
                        trip = sampleTrip,
                        reason = "Another driver has been assigned to this trip.",
                        recovering = false
                    ),
                    canStart = false,
                    onAction = {},
                    onNavigateBack = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Assignment Ended").assertExists()
        composeTestRule.onNodeWithText("Another driver has been assigned to this trip.").assertExists()
        composeTestRule.onNodeWithText("Ride in Recovery").assertDoesNotExist()
        composeTestRule.onNodeWithText("Status: RECOVERING").assertDoesNotExist()
        composeTestRule.onNodeWithText("Status: READY TO START").assertExists()
    }
}
