package dev.ridehailing.mobile.presentation.rider.tripcomplete

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot
import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.rider.activetrip.DriverProfileUiState
import org.junit.Rule
import org.junit.Test

/**
 * Post-trip rating surface proofs:
 * - the Driver card shows the canonical profile name, never the placeholder;
 * - a loaded receipt with zero ratings says "Chưa có đánh giá";
 * - a receipt still loading says "Đang cập nhật" instead;
 * - the fare renders with the shared formatter.
 */
class RiderTripCompleteScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun profile() = DriverProfileSnapshot(
        driverId = "driver-a",
        displayName = "Nguyen Minh",
        vehicleModel = "Honda Vision",
        vehicleColor = "Trắng",
        vehiclePlate = "29A-123.45",
        ratingAverage = null,
        ratingCount = 0
    )

    private fun receipt() = RideReceipt(
        tripId = "trip-1",
        state = "COMPLETED",
        serviceTier = "CAR",
        paymentMethod = "CASH",
        pickup = GeoPoint(10.0, 106.0),
        dropoff = GeoPoint(10.1, 106.1),
        distanceKm = 4.3,
        fareMinor = 20_000L,
        tipMinor = 0L,
        discountMinor = 0L,
        totalMinor = 20_000L,
        chargedMinor = 20_000L,
        currency = "VND",
        paymentAuthorized = true,
        paymentStatus = "CASH_COLLECTED",
        driverId = "driver-a",
        requestedAt = "2026-12-09T08:00:00Z",
        completedAt = "2026-12-09T08:20:00Z"
    )

    private fun setContent(state: RiderTripCompleteUiState) {
        composeTestRule.setContent {
            RideHailingTheme {
                RiderTripCompleteScreen(state = state)
            }
        }
    }

    @Test
    fun completedTripShowsKnownNameAndNoRatingsCopy() {
        setContent(
            RiderTripCompleteUiState(
                tripId = "trip-1",
                receipt = receipt(),
                driverProfile = DriverProfileUiState.Loaded(profile())
            )
        )
        composeTestRule.onNodeWithText("Nguyen Minh").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Chưa có đánh giá").onFirst().assertIsDisplayed()
        composeTestRule.onNodeWithText("Đánh giá ngay").performScrollTo().assertIsDisplayed()
        composeTestRule.onAllNodesWithText("20.000 ₫").onFirst().performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithText("Đang cập nhật").assertDoesNotExist()
    }

    @Test
    fun loadingReceiptKeepsTheUnknownPlaceholder() {
        setContent(
            RiderTripCompleteUiState(
                tripId = "trip-1",
                receiptLoading = true,
                driverProfile = DriverProfileUiState.Unavailable
            )
        )
        composeTestRule.onNodeWithText("Đang cập nhật").assertIsDisplayed()
        composeTestRule.onNodeWithText("Chưa có đánh giá").assertDoesNotExist()
    }
}
