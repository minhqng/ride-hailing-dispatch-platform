package dev.ridehailing.mobile.presentation.driver.trip

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PaymentReceiptState
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Instrumented UI tests for [DriverTripScreenContent] (D-W10-01 through D-W10-08).
 * Tests rendering, action routing, and distinct lifecycle presentation on an Android device/emulator.
 */
class DriverTripScreenTest {

    // Queue MapLibre style completions on the UI test dispatcher. The legacy
    // unconfined rule could resume map work on the native loader thread.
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
                        hasArrived = true,
                        pickupVerificationState = PickupVerificationState.Verified("verified", "")
                    ),
                    canStart = true,
                    onAction = { actions.add(it) }
                )
            }
        }

        composeTestRule.onNodeWithText("Đã xác thực mã PIN. Sẵn sàng khởi hành.").assertExists()
        composeTestRule.onNodeWithText("150.000 ₫").assertExists()
        composeTestRule.onNodeWithTag("driver_trip_mark_arrived_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("driver_trip_primary_button")
            .assertIsDisplayed()
            .assertIsEnabled()
        composeTestRule.onNodeWithText("Bắt đầu chuyến")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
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

        composeTestRule.onNode(
            hasText("Đang di chuyển") and hasAnySibling(hasText("Đưa khách tới điểm trả an toàn."))
        ).assertExists()
        composeTestRule.onNodeWithText("Theo dõi: Đang bật").assertExists()
        composeTestRule.onNodeWithText("Dịch vụ vị trí nền đang hoạt động.").assertExists()
        composeTestRule.onNodeWithText("Hoàn thành chuyến")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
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

        composeTestRule.onNode(
            hasText("Đang di chuyển") and hasAnySibling(hasText("Đưa khách tới điểm trả an toàn."))
        ).assertExists()
        composeTestRule.onNodeWithText("Theo dõi: Đã tắt").assertExists()
        composeTestRule.onNodeWithText("Theo dõi vị trí đang tắt. Vị trí tài xế không được tải lên.").assertExists()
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

        composeTestRule.onNodeWithText("Đã hoàn thành").assertExists()
        composeTestRule.onNodeWithText("Thanh toán: Đang chờ duyệt").assertExists()
        // The exit now lives in the sticky bottom bar, so it is always
        // reachable without scrolling.
        composeTestRule.onNodeWithText("Tắt nhận chuyến & kết thúc")
            .assertExists()
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals(1, actions.size)
        val action = actions[0] as DriverTripUiAction.DriverGoOffline
        action.onComplete.invoke()
        assertEquals(true, navigatedBack)
    }

    @Test
    fun completed_showsNavigationOnlySecondaryAction() {
        val actions = mutableListOf<DriverTripUiAction>()
        var navigatedBack = false
        var navigatedHome = false
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.Completed(
                        trip = sampleTrip,
                        paymentState = PaymentReceiptState.PendingReview("pending", "Settlement in progress")
                    ),
                    canStart = false,
                    onAction = { actions.add(it) },
                    onNavigateBack = { navigatedBack = true },
                    onNavigateHome = { navigatedHome = true }
                )
            }
        }

        // The secondary affordance is navigation-only: it must not emit any
        // server-mutating action.
        composeTestRule.onNodeWithText("Về màn hình chính")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals(true, navigatedHome)
        assertEquals(false, navigatedBack)
        assertEquals(0, actions.size)
    }

    @Test
    fun completedCashShowsFrozenAmountAndRoutesDeliberateConfirmation() {
        val cash = mutableStateOf<DriverTripUiState.CashCollectionUiState>(DriverTripUiState.CashCollectionUiState.Idle)
        val actions = mutableListOf<DriverTripUiAction>()
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.Completed(
                        trip = sampleTrip.copy(state = "COMPLETED", paymentMethod = "CASH"),
                        paymentState = PaymentReceiptState.CashPendingCollection,
                        cashCollection = cash.value
                    ),
                    canStart = false,
                    onAction = { action ->
                        actions.add(action)
                        if (action == DriverTripUiAction.RequestCashCollectionConfirm) {
                            cash.value = DriverTripUiState.CashCollectionUiState.AwaitingConfirmation
                        }
                    },
                    onNavigateBack = {}
                )
            }
        }
        composeTestRule.onNodeWithTag("driver_cash_collect_request_button").performScrollTo().performClick()
        composeTestRule.onNodeWithText("số tiền 150.000 ₫", substring = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("driver_cash_collect_confirm_button").assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(
            listOf(DriverTripUiAction.RequestCashCollectionConfirm, DriverTripUiAction.ConfirmCashCollection),
            actions
        )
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

        composeTestRule.onNodeWithText("Chưa rõ kết quả").assertExists()
        composeTestRule.onNodeWithText("Network timeout during start").assertExists()
        composeTestRule.onNodeWithText("Đối soát trạng thái")
            .assertExists()
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals(listOf(DriverTripUiAction.ReconcileUnknown), actions)
    }

    @Test
    fun trailingEnterAfterAutomaticPinVerificationDoesNotActivateAnotherControl() {
        val pin = mutableStateOf(DriverTripUiState.PickupPinUiState())
        val verified = mutableStateOf(false)
        val unexpected = mutableListOf<DriverTripUiAction>()
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.ReadyToStart(
                        trip = sampleTrip,
                        hasArrived = true,
                        pickupVerificationState = if (verified.value) {
                            PickupVerificationState.Verified("verified", "")
                        } else PickupVerificationState.Unverified,
                        pickupPin = pin.value
                    ),
                    canStart = verified.value,
                    onAction = { action ->
                        if (action is DriverTripUiAction.PinChanged) {
                            pin.value = pin.value.copy(digits = action.digits)
                        } else unexpected.add(action)
                    }
                )
            }
        }
        val field = composeTestRule.onNodeWithTag("pickup_pin_input")
        field.performScrollTo().performClick().performTextInput("12345")
        field.assertIsFocused()
        field.performTextInput("6")
        field.assertIsNotFocused()
        composeTestRule.runOnIdle {
            assertEquals("123456", pin.value.digits)
            verified.value = true
        }
        field.assertDoesNotExist()
        composeTestRule.onNodeWithText("Gọi tổng đài TỚI").assertIsNotFocused()
        composeTestRule.onRoot().performKeyInput { pressKey(Key.Enter) }
        composeTestRule.onNodeWithTag("driver_trip_primary_button").assertIsEnabled()
        composeTestRule.runOnIdle { assertTrue(unexpected.isEmpty()) }
    }

    @Test
    fun readyToStart_pinEntryWiresDigitsAndSubmitAction() {
        val actions = mutableListOf<DriverTripUiAction>()
        val pinState = mutableStateOf(DriverTripUiState.PickupPinUiState())
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.ReadyToStart(
                        trip = sampleTrip,
                        hasArrived = true,
                        pickupVerificationState = PickupVerificationState.Unverified,
                        pickupPin = pinState.value
                    ),
                    canStart = false,
                    onAction = { action ->
                        actions.add(action)
                        when (action) {
                            is DriverTripUiAction.PinChanged ->
                                pinState.value = pinState.value.copy(digits = action.digits)
                            DriverTripUiAction.PinSubmit ->
                                pinState.value = pinState.value.copy(isSubmitting = true)
                            else -> Unit
                        }
                    }
                )
            }
        }

        composeTestRule.onNodeWithTag("pickup_pin_input")
            .performScrollTo()
            .assertIsDisplayed()
            .performTextInput("123456")
        assertTrue(
            "Typed digits must flow through PinChanged",
            actions.any { it is DriverTripUiAction.PinChanged && it.digits == "123456" }
        )
        composeTestRule.onNodeWithTag("pickup_pin_clear")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
        composeTestRule.onNodeWithTag("pickup_pin_submit")
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertTrue(
            "The submit button must dispatch PinSubmit",
            actions.contains(DriverTripUiAction.PinSubmit)
        )
    }

    @Test
    fun readyToStart_wrongPinShowsAttemptsAndKeepsEntryEditable() {
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.ReadyToStart(
                        trip = sampleTrip,
                        hasArrived = true,
                        pickupVerificationState = PickupVerificationState.Failed("rejected", 2),
                        pickupPin = DriverTripUiState.PickupPinUiState(
                            digits = "000000",
                            error = DriverTripUiState.PickupPinError.Invalid(2),
                            attemptsRemaining = 2
                        )
                    ),
                    canStart = false,
                    onAction = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Mã PIN không đúng. Còn 2 lần thử.").assertExists()
        composeTestRule.onNodeWithTag("pickup_pin_input").assertIsEnabled()
        composeTestRule.onNodeWithTag("pickup_pin_submit").assertIsEnabled()
        composeTestRule.onNodeWithTag("driver_trip_primary_button").assertIsNotEnabled()
    }

    @Test
    fun readyToStart_showsUnableButtonAndTriggersAction() {
        val actions = mutableListOf<DriverTripUiAction>()
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.ReadyToStart(
                        trip = sampleTrip,
                        hasArrived = true,
                        pickupVerificationState = PickupVerificationState.Unverified
                    ),
                    canStart = false,
                    canReportUnable = true,
                    onAction = { actions.add(it) }
                )
            }
        }

        composeTestRule.onNodeWithText("Không thể đón khách").assertExists()
        composeTestRule.onNodeWithTag("driver_trip_unable_button")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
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
                        hasArrived = true,
                        pickupVerificationState = PickupVerificationState.Unverified,
                        showUnableConfirmation = true
                    ),
                    canStart = false,
                    canReportUnable = true,
                    onAction = { actions.add(it) }
                )
            }
        }

        composeTestRule.onNodeWithText("Không thể đón khách?").assertExists()
        composeTestRule.onNodeWithText("Huỷ").assertExists().performClick()
        assertEquals(listOf(DriverTripUiAction.DismissUnableToPickupConfirmation), actions)

        actions.clear()
        composeTestRule.onNodeWithText("Xác nhận").assertExists().performClick()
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

        composeTestRule.onNodeWithText("Không thể đón khách").assertDoesNotExist()
    }

    @Test
    fun awaitingAcceptance_isAnOfferPromptWithWorkingReconcileAndExit() {
        val actions = mutableListOf<DriverTripUiAction>()
        var navigatedBack = false
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.AwaitingAcceptance(trip = sampleTrip.copy(state = "DRIVER_RESERVED")),
                    canStart = false,
                    onAction = { actions.add(it) },
                    onNavigateBack = { navigatedBack = true }
                )
            }
        }

        composeTestRule.onNodeWithText("Chuyến đang chờ nhận").assertExists()
        composeTestRule.onNodeWithText("Xung đột trạng thái chuyến").assertDoesNotExist()
        composeTestRule.onNodeWithText("Đối soát trạng thái")
            .assertIsDisplayed()
            .performClick()
        assertEquals(listOf(DriverTripUiAction.Refresh), actions)

        composeTestRule.onNodeWithTag("driver_trip_awaiting_offer_back_button")
            .assertIsDisplayed()
            .performClick()
        assertTrue(navigatedBack)
    }

    @Test
    fun conflict_showsVietnameseCopyAndProvidesABackExit() {
        val actions = mutableListOf<DriverTripUiAction>()
        var navigatedBack = false
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.Conflict(
                        message = "Chuyến đang ở trạng thái \"Đã huỷ\"."
                    ),
                    canStart = false,
                    onAction = { actions.add(it) },
                    onNavigateBack = { navigatedBack = true }
                )
            }
        }

        composeTestRule.onNodeWithText("Xung đột trạng thái chuyến").assertExists()
        composeTestRule.onNodeWithText("Chuyến đang ở trạng thái \"Đã huỷ\".").assertExists()
        composeTestRule.onNodeWithText("Trip entered state", substring = true).assertDoesNotExist()
        composeTestRule.onNodeWithText("Đối soát trạng thái")
            .assertIsDisplayed()
            .performClick()
        assertEquals(listOf(DriverTripUiAction.Refresh), actions)

        composeTestRule.onNodeWithTag("driver_trip_conflict_back_button")
            .assertIsDisplayed()
            .performClick()
        assertTrue(navigatedBack)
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

        composeTestRule.onNodeWithText("Chuyến đã đóng").assertExists()
        composeTestRule.onNodeWithText("Chuyến đang xử lý lại").assertExists()
        composeTestRule.onNodeWithText("Chuyến đã được điều phối lại cho tài xế khác. Bạn không còn phụ trách chuyến này.").assertExists()
        composeTestRule.onNodeWithText("Bắt đầu chuyến").assertDoesNotExist()
        composeTestRule.onNodeWithText("Hoàn thành chuyến").assertDoesNotExist()
        composeTestRule.onNodeWithText("Không thể đón khách").assertDoesNotExist()

        composeTestRule.onNodeWithText("Quay lại bảng điều khiển")
            .assertExists()
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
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

        composeTestRule.onNodeWithText("Chuyến đã kết thúc").assertExists()
        composeTestRule.onNodeWithText("Tài xế khác đã nhận chuyến này.").assertExists()
        composeTestRule.onNodeWithText("Chuyến đang xử lý lại").assertDoesNotExist()
        composeTestRule.onNodeWithText("Đang xử lý lại").assertDoesNotExist()
        composeTestRule.onNodeWithText("Sẵn sàng khởi hành").assertExists()
    }
}
