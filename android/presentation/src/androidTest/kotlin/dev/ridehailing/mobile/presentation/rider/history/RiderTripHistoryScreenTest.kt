package dev.ridehailing.mobile.presentation.rider.history

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.RideReceipt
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
        receiptState: ReceiptPresentation = ReceiptPresentation.OnDemand,
        stateIsTerminal: Boolean = true
    ) = TripHistoryItem(
        tripId = tripId,
        state = state,
        stateIsTerminal = stateIsTerminal,
        fareAmountMinor = 185000L,
        fareCurrency = "VND",
        createdAt = "2026-10-25T09:00:00Z",
        lastUpdatedAt = "2026-10-25T09:05:00Z",
        isPaymentAuthorized = isPaymentAuthorized,
        receiptState = receiptState
    )

    private fun cashReceipt() = RideReceipt(
        tripId = "trip-hist-1",
        state = "COMPLETED",
        serviceTier = "CAR",
        paymentMethod = "CASH",
        pickup = GeoPoint(10.772, 106.698),
        dropoff = GeoPoint(10.818, 106.652),
        distanceKm = 7.17,
        fareMinor = 152000L,
        tipMinor = 10000L,
        discountMinor = 20000L,
        totalMinor = 142000L,
        chargedMinor = 0L,
        currency = "VND",
        paymentAuthorized = false,
        paymentStatus = "NOT_CHARGED",
        driverId = "driver-a",
        requestedAt = "2026-10-25T09:00:00Z",
        completedAt = "2026-10-25T09:05:00Z"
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
    fun activeHistoryEntryOpensTheConfirmedTrip() {
        val trip = item(
            state = "READY_TO_START",
            receiptState = ReceiptPresentation.Pending,
            stateIsTerminal = false
        )
        val openedTrips = mutableListOf<String>()
        composeTestRule.setContent {
            RideHailingTheme {
                RiderTripHistoryScreenContent(
                    uiState = RiderTripHistoryUiState.Content(trips = listOf(trip)),
                    onAction = { error("Opening an active trip must not load a receipt") },
                    onOpenTrip = { openedTrips += it }
                )
            }
        }

        composeTestRule.onNodeWithText("Xem chuyến đi").assertIsDisplayed().performClick()
        composeTestRule.runOnIdle {
            org.junit.Assert.assertEquals(listOf(trip.tripId), openedTrips)
        }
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
        composeTestRule.onNode(hasText("Đã hoàn thành") and hasText("Mã chuyến: trip-his")).assertIsDisplayed()
        composeTestRule.onNodeWithText("Mã chuyến: trip-his").assertIsDisplayed()
        composeTestRule.onNodeWithText("185.000 ₫").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Uỷ quyền thanh toán: đã được dịch vụ chuyến đi ghi nhận."
        ).assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Nhấn để xem hoá đơn."
        ).assertIsDisplayed()
    }

    @Test
    fun content_terminalTripRequestsReceiptOnDemand() {
        val actions = mutableListOf<RiderTripHistoryUiAction>()
        setContent(RiderTripHistoryUiState.Content(trips = listOf(item())), actions::add)
        composeTestRule.onNodeWithText("Xem hoá đơn").performClick()
        composeTestRule.runOnIdle {
            org.junit.Assert.assertEquals(
                listOf<RiderTripHistoryUiAction>(RiderTripHistoryUiAction.LoadReceipt("trip-hist-1")),
                actions
            )
        }
    }

    @Test
    fun content_cancelledTripHasNoReceiptAffordance() {
        setContent(
            RiderTripHistoryUiState.Content(
                trips = listOf(item(state = "CANCELLED"))
            )
        )
        composeTestRule.onAllNodesWithText("Đã huỷ").onFirst().assertIsDisplayed()
        composeTestRule.onNodeWithText("Xem hoá đơn").assertDoesNotExist()
        composeTestRule.onNodeWithText("Nhấn để xem hoá đơn.").assertDoesNotExist()
        composeTestRule.onNodeWithText("Chuyến đã huỷ — không phát sinh cước.").assertIsDisplayed()
    }

    @Test
    fun content_cashReceiptShowsFactsWithoutClaimingCapture() {
        setContent(
            RiderTripHistoryUiState.Content(
                trips = listOf(item()),
                receipt = RiderReceiptUiState.Loaded(cashReceipt())
            )
        )
        composeTestRule.onNodeWithText("Hoá đơn chuyến đi").assertIsDisplayed()
        composeTestRule.onNodeWithText("152.000 ₫").assertIsDisplayed()
        composeTestRule.onNodeWithText("-20.000 ₫").assertIsDisplayed()
        composeTestRule.onNodeWithText("+10.000 ₫").assertIsDisplayed()
        composeTestRule.onNodeWithText("142.000 ₫").assertIsDisplayed()
        composeTestRule.onNodeWithText("Tiền mặt").assertIsDisplayed()
        composeTestRule.onNodeWithText("Thanh toán tiền mặt").assertIsDisplayed()
        composeTestRule.onNodeWithText("Chờ thu tiền mặt").assertIsDisplayed()
        composeTestRule.onNodeWithText("TỚI đang chờ tài xế xác nhận đã thu tiền mặt.").assertIsDisplayed()
        // The amount row must not contradict the pending status with a
        // "collected" claim while no driver attestation exists.
        composeTestRule.onNodeWithText("Chưa thu (chờ tài xế xác nhận)").assertExists()
        composeTestRule.onNodeWithText("Đã thu (chờ tài xế xác nhận)").assertDoesNotExist()
    }

    @Test
    fun content_completedReceiptOffersRatingAndDispatchesIt() {
        val actions = mutableListOf<RiderTripHistoryUiAction>()
        setContent(
            RiderTripHistoryUiState.Content(
                trips = listOf(item()),
                receipt = RiderReceiptUiState.Loaded(cashReceipt())
            ),
            actions::add
        )
        composeTestRule.onNodeWithText("Đánh giá ngay").performScrollTo().performClick()
        composeTestRule.onNodeWithText("Gửi đánh giá").performScrollTo().performClick()
        composeTestRule.runOnIdle {
            org.junit.Assert.assertEquals(
                listOf(
                    RiderTripHistoryUiAction.SubmitRating(
                        tripId = "trip-hist-1",
                        stars = 5,
                        tipMinor = 0L
                    )
                ),
                actions
            )
        }
    }

    @Test
    fun content_receiptErrorRetriesTheSelectedTrip() {
        val actions = mutableListOf<RiderTripHistoryUiAction>()
        setContent(
            RiderTripHistoryUiState.Content(
                trips = listOf(item()),
                receipt = RiderReceiptUiState.Error(
                    message = "Receipt is not available yet.",
                    tripId = "trip-hist-1"
                )
            ),
            actions::add
        )
        composeTestRule.onNodeWithText("Không thể tải hoá đơn").assertIsDisplayed()
        composeTestRule.onNodeWithText("Thử lại").performClick()
        composeTestRule.runOnIdle {
            org.junit.Assert.assertEquals(
                listOf<RiderTripHistoryUiAction>(RiderTripHistoryUiAction.LoadReceipt("trip-hist-1")),
                actions
            )
        }
    }

    @Test
    fun content_nonTerminalTripShowsPendingPaymentWithoutCompletionClaim() {
        setContent(
            RiderTripHistoryUiState.Content(
                trips = listOf(
                    item(
                        tripId = "trip-hist-2",
                        state = "IN_PROGRESS",
                        receiptState = ReceiptPresentation.Pending,
                        stateIsTerminal = false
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
    fun content_rowLoadingRendersTheInFlightCopy() {
        setContent(
            RiderTripHistoryUiState.Content(
                trips = listOf(item()),
                receipt = RiderReceiptUiState.Loading("trip-hist-1")
            )
        )
        // Both the row and the open sheet are loading copy, so assert presence
        // rather than pinning a node count.
        composeTestRule.onAllNodesWithText("Đang tải hoá đơn…").onFirst().assertIsDisplayed()
    }

    @Test
    fun content_settledFailureRendersTheUnavailableCopy() {
        setContent(
            RiderTripHistoryUiState.Content(
                trips = listOf(item(receiptState = ReceiptPresentation.ReceiptUnavailable)),
                receipt = RiderReceiptUiState.Error(
                    message = "Receipt is not available yet.",
                    tripId = "trip-hist-1"
                )
            )
        )
        composeTestRule.onNodeWithText("Hoá đơn chưa sẵn sàng cho chuyến này.").assertIsDisplayed()
    }

    @Test
    fun content_hasNoNormalManualRefreshAction() {
        setContent(RiderTripHistoryUiState.Content(trips = listOf(item())))
        composeTestRule.onNodeWithText("Làm mới").assertDoesNotExist()
    }
}
