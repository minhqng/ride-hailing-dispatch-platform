package dev.ridehailing.mobile.presentation.driver.trip

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.domain.trip.TripSnapshot
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** D-W12-04 / D-W12-06: every canonical state renders distinctly; Start needs Verified. */
@RunWith(AndroidJUnit4::class)
class PickupVerificationStatusTest {

    @get:Rule
    val compose = createComposeRule()

    private val trip = TripSnapshot(
        tripId = "trip-w12-status",
        state = "READY_TO_START",
        statusVersion = 3L,
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        fareAmountMinor = 185_000L,
        fareCurrency = "VND",
        matchingRound = 1,
        assignedDriverId = "driver-w12",
        reservationId = "reservation-w12",
        isPaymentAuthorized = true,
        createdAt = "2026-11-25T00:00:00Z",
        lastUpdatedAt = "2026-11-25T00:05:00Z"
    )

    @Test
    fun eachCanonicalStateHasItsOwnMessageAndOnlyVerifiedEnablesStart() {
        val state = mutableStateOf<PickupVerificationState>(PickupVerificationState.Unverified)
        compose.setContent {
            RideHailingTheme {
                val current = state.value
                DriverTripScreenContent(
                    uiState = DriverTripUiState.ReadyToStart(
                        trip = DriverTripUiState.ActiveDriverTripInfo.fromDomain(trip),
                        pickupVerificationState = current
                    ),
                    canStart = current.isVerified,
                    onAction = {},
                    canComplete = false
                )
            }
        }

        val cases = listOf(
            PickupVerificationState.Unverified to "Pickup verification is currently unavailable. Start Trip stays unavailable until server verification is available.",
            PickupVerificationState.Verifying to "Verifying the pickup PIN with the dispatch service…",
            PickupVerificationState.Verified("challenge-w12", "2026-11-25T00:05:00Z") to "Pickup verified for the current assignment.",
            PickupVerificationState.Failed("rejected") to "The pickup PIN was not accepted. Ask the rider for the current PIN.",
            PickupVerificationState.Expired to "The pickup PIN expired. Ask the rider to refresh the code.",
            PickupVerificationState.Revoked to "This pickup PIN is no longer valid for the current assignment.",
            PickupVerificationState.Refreshing to "Checking the current pickup verification status…"
        )

        val messages = mutableSetOf<String>()
        for ((verification, message) in cases) {
            state.value = verification
            compose.waitForIdle()
            compose.onNodeWithText(message).assertExists()
            messages.add(message)
            if (verification.isVerified) {
                compose.onNodeWithTag("driver_trip_primary_button").assertIsEnabled()
            } else {
                compose.onNodeWithTag("driver_trip_primary_button").assertIsNotEnabled()
            }
        }
        assertEquals("Each state must render a distinct message", cases.size, messages.size)
    }

    @Test
    fun productionUnavailableScreenDoesNotInviteNonfunctionalPinEntry() {
        compose.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.ReadyToStart(
                        trip = DriverTripUiState.ActiveDriverTripInfo.fromDomain(trip),
                        pickupVerificationState = PickupVerificationState.Unverified
                    ), canStart = false, onAction = {}, canComplete = false
                )
            }
        }
        compose.onNodeWithText("Pickup verification is currently unavailable. Start Trip stays unavailable until server verification is available.").assertExists()
        compose.onNodeWithTag("driver_trip_primary_button").assertIsNotEnabled()
        compose.onNodeWithTag("pickup_pin_input").assertDoesNotExist()
        compose.onNodeWithTag("pickup_pin_submit").assertDoesNotExist()
        compose.onNodeWithText("Enter the rider's pickup PIN to verify before starting.").assertDoesNotExist()
    }
}
