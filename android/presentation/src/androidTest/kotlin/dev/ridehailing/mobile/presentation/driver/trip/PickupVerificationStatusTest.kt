package dev.ridehailing.mobile.presentation.driver.trip

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
            PickupVerificationState.Unverified to "Nhập mã PIN của hành khách để xác minh trước khi bắt đầu.",
            PickupVerificationState.Verifying to "Đang xác minh mã PIN với dịch vụ điều phối…",
            PickupVerificationState.Verified("challenge-w12", "2026-11-25T00:05:00Z") to "Đã xác minh mã PIN cho chuyến hiện tại.",
            PickupVerificationState.Failed("rejected") to "Mã PIN không được chấp nhận. Hãy hỏi hành khách mã PIN hiện tại.",
            PickupVerificationState.Locked(30) to "Mã PIN đã bị khóa tạm thời do nhập sai quá nhiều lần.",
            PickupVerificationState.Expired to "Mã PIN đã hết hạn. Hãy đề nghị hành khách làm mới mã.",
            PickupVerificationState.Revoked to "Mã PIN không còn hiệu lực cho chuyến hiện tại.",
            PickupVerificationState.Refreshing to "Đang kiểm tra trạng thái xác minh mã PIN…"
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
    fun unverifiedScreenShowsAnEditablePinEntry() {
        compose.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.ReadyToStart(
                        trip = DriverTripUiState.ActiveDriverTripInfo.fromDomain(trip),
                        pickupVerificationState = PickupVerificationState.Unverified,
                        pickupPin = DriverTripUiState.PickupPinUiState()
                    ), canStart = false, onAction = {}, canComplete = false
                )
            }
        }
        compose.onNodeWithText("Nhập mã PIN của hành khách để xác minh trước khi bắt đầu.").assertExists()
        compose.onNodeWithTag("driver_trip_primary_button").assertIsNotEnabled()
        compose.onNodeWithTag("pickup_pin_input").assertExists().assertIsEnabled()
        compose.onNodeWithTag("pickup_pin_submit").assertExists().assertIsNotEnabled()
        compose.onNodeWithText("Nhập đủ 6 chữ số để gửi.").assertExists()
    }

    @Test
    fun lockedScreenDisablesEntryAndShowsRetryDelay() {
        compose.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.ReadyToStart(
                        trip = DriverTripUiState.ActiveDriverTripInfo.fromDomain(trip),
                        pickupVerificationState = PickupVerificationState.Locked(30),
                        pickupPin = DriverTripUiState.PickupPinUiState(
                            error = DriverTripUiState.PickupPinError.Locked(30)
                        )
                    ), canStart = false, onAction = {}, canComplete = false
                )
            }
        }
        compose.onNodeWithText("Thử lại sau 30 giây.").assertExists()
        compose.onNodeWithTag("pickup_pin_input").assertIsNotEnabled()
        compose.onNodeWithTag("pickup_pin_submit").assertIsNotEnabled()
    }
}
