package dev.ridehailing.mobile.presentation.rider.activetrip

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnySibling
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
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
    private var rebookHandler: () -> Unit = {}
    private var homeHandler: () -> Unit = {}

    private fun setContent(
        uiState: RiderActiveTripUiState,
        onAction: (RiderActiveTripUiAction) -> Unit = {},
        onRebook: () -> Unit = {},
        onNavigateHome: () -> Unit = {}
    ) {
        if (installed) {
            composeTestRule.runOnIdle {
                actionHandler = onAction
                rebookHandler = onRebook
                homeHandler = onNavigateHome
                renderedState.value = uiState
            }
        } else {
            actionHandler = onAction
            rebookHandler = onRebook
            homeHandler = onNavigateHome
            renderedState.value = uiState
            composeTestRule.setContent {
                RideHailingTheme {
                    RiderActiveTripScreenContent(
                        uiState = renderedState.value,
                        onAction = { actionHandler(it) },
                        onRebook = { rebookHandler() },
                        onNavigateHome = { homeHandler() }
                    )
                }
            }
            installed = true
        }
    }

    @Test
    fun cancelConfirmation_dispatchesOnlyExplicitConfirmation() {
        val actions = mutableListOf<RiderActiveTripUiAction>()
        setContent(RiderActiveTripUiState.CancelConfirm(RiderActiveTripUiState.Matching(info())), actions::add)
        composeTestRule.onNodeWithText("Huỷ yêu cầu đặt xe?").assertIsDisplayed()
        composeTestRule.onNodeWithText("Xác nhận huỷ").performScrollTo().performClick()
        assertEquals(listOf(RiderActiveTripUiAction.ConfirmCancel), actions)
    }

    @Test
    fun cancellingAndConflict_doNotPretendCancellationSucceeded() {
        val matching = RiderActiveTripUiState.Matching(info())
        setContent(RiderActiveTripUiState.Cancelling(matching))
        composeTestRule.onNodeWithText("Đang kiểm tra yêu cầu huỷ.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Xác nhận huỷ").assertDoesNotExist()
        setContent(RiderActiveTripUiState.CancelConflict(matching))
        composeTestRule.onNodeWithText("Chuyến đi đã thay đổi").assertIsDisplayed()
        composeTestRule.onNodeWithText("Yêu cầu huỷ chưa được áp dụng. Kiểm tra lại trạng thái chuyến.").assertIsDisplayed()
    }

    @Test
    fun progressiveSearch_rendersServerStageAndUnknownOutcome() {
        setContent(RiderActiveTripUiState.Matching(info().copy(matchingStage = "S1", matchingStatus = "OPEN")))
        composeTestRule.onNodeWithText("Đang mở rộng khu vực tìm kiếm").performScrollTo().assertIsDisplayed()
        setContent(RiderActiveTripUiState.Matching(info().copy(matchingStage = "S2", matchingStatus = "EXHAUSTED")))
        composeTestRule.onNodeWithText("Đang kiểm tra kết quả tìm kiếm…").performScrollTo().assertIsDisplayed()
        setContent(RiderActiveTripUiState.Matching(info().copy(matchingStage = "S2", matchingStatus = "UNKNOWN")))
        composeTestRule.onNodeWithText("Đang khôi phục trạng thái tìm kiếm…").performScrollTo().assertIsDisplayed()
    }

    // Match the sheet heading with its own subtitle, independently of
    // the duplicate status label on the map.
    private fun assertHeader(headline: String, subtitle: String) {
        composeTestRule.onNode(hasText(headline) and hasAnySibling(hasText(subtitle))).assertIsDisplayed()
    }

    @Test
    fun matching_rendersMatchingStatus() {
        setContent(RiderActiveTripUiState.Matching(info()))

        assertHeader("Đang tìm tài xế", "Chúng tôi đang tìm tài xế gần bạn.")
        composeTestRule.onNodeWithText("Chúng tôi đang tìm tài xế gần bạn.").assertIsDisplayed()
        composeTestRule.onNodeWithText("Đã chờ").assertIsDisplayed()
        // Canonical state refreshes automatically; only error surfaces retry.
        composeTestRule.onNodeWithText("Làm mới trạng thái").assertDoesNotExist()
    }

    @Test
    fun assigned_rendersNeutralSearchCardWithoutIdentity() {
        setContent(
            RiderActiveTripUiState.Assigned(
                info(assignedDriverId = "driver-w05-a", reservationId = "res-1")
            )
        )

        // A reserved (not accepted) Driver must not expose identity.
        composeTestRule
            .onNodeWithText(
                "Tài xế đã được giữ chỗ và chưa xác nhận. " +
                    "Thông tin tài xế sẽ hiện khi tài xế nhận chuyến."
            )
            .assertIsDisplayed()
        composeTestRule.onNodeWithText("driver-w05-a").assertDoesNotExist()
    }

    @Test
    fun acceptedAndReady_renderDistinctStatuses() {
        setContent(
            RiderActiveTripUiState.Accepted(
                info(assignedDriverId = "driver-w05-a", reservationId = "res-1")
            )
        )
        composeTestRule
            .onNodeWithText("Tài xế đã nhận chuyến và đang tới điểm hẹn.")
            .assertIsDisplayed()

        setContent(
            RiderActiveTripUiState.ReadyToStart(
                info(assignedDriverId = "driver-w05-a", reservationId = "res-1")
            )
        )
        composeTestRule
            .onNodeWithText("Đã xác nhận thanh toán. Tài xế đang tới điểm hẹn.")
            .assertIsDisplayed()
    }

    @Test
    fun driverIdentity_shownOnlyWhenActuallyPresent() {
        setContent(RiderActiveTripUiState.Matching(info()))

        assertHeader("Đang tìm tài xế", "Chúng tôi đang tìm tài xế gần bạn.")
        composeTestRule.onNodeWithText("driver-w05-a").assertDoesNotExist()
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
            .onNodeWithContentDescription("Mã PIN đón khách 1 2 3 4 5 6")
            .assertIsDisplayed()
        val localExpiry = OffsetDateTime.parse("2099-12-31T23:59:59Z")
            .atZoneSameInstant(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("HH:mm · dd/MM/yyyy", Locale.forLanguageTag("vi-VN")))
        composeTestRule.onNodeWithText("Hết hạn lúc: $localExpiry").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun canonicalState_hasNoNormalManualRefreshButton() {
        setContent(RiderActiveTripUiState.Matching(info()))

        composeTestRule.onNodeWithText("Làm mới trạng thái").assertDoesNotExist()
    }

    @Test
    fun loadingAndError_areDistinguishable() {
        setContent(RiderActiveTripUiState.Loading)
        composeTestRule.onNodeWithText("Đang tải chuyến đi hiện tại…").assertIsDisplayed()

        setContent(RiderActiveTripUiState.Unauthorized("Authentication required."))
        composeTestRule.onNodeWithText("Phiên đã hết hạn").assertIsDisplayed()
        composeTestRule.onNodeWithText("Authentication required.").assertIsDisplayed()
    }

    @Test
    fun terminal_statesAreDistinguishable() {
        setContent(RiderActiveTripUiState.Completed(info()))
        assertHeader("Chuyến đã hoàn tất", "Cảm ơn bạn đã đi cùng TỚI.")

        setContent(RiderActiveTripUiState.Cancelled(info()))
        assertHeader("Chuyến đã huỷ", "Chuyến đi đã được huỷ.")

        setContent(RiderActiveTripUiState.MatchFailed(info()))
        assertHeader("Không tìm thấy tài xế", "Không tìm được tài xế phù hợp. Bạn có thể đặt lại chuyến.")
    }

    @Test
    fun matchFailed_offersRebookAndHomeActions() {
        var rebooked = 0
        var wentHome = 0
        setContent(
            RiderActiveTripUiState.MatchFailed(info()),
            onRebook = { rebooked++ },
            onNavigateHome = { wentHome++ }
        )

        assertHeader("Không tìm thấy tài xế", "Không tìm được tài xế phù hợp. Bạn có thể đặt lại chuyến.")
        // "Đặt lại" lives in the pinned action area, outside the scrolling body.
        composeTestRule.onNodeWithText("Đặt lại").performClick()
        composeTestRule.onNodeWithText("Về trang chủ").performClick()
        assertEquals(1, rebooked)
        assertEquals(1, wentHome)
    }

    @Test
    fun recovering_rendersReplacementStatusWithSameFareNote() {
        setContent(RiderActiveTripUiState.Recovering(info(
            assignedDriverId = "driver-w05-a",
            reservationId = "res-1"
        )))

        assertHeader("Đang tìm tài xế thay thế", "Cùng chuyến đi, cùng giá cước. Không cần đặt lại.")
        composeTestRule.onNodeWithText("driver-w05-a").assertDoesNotExist()
        composeTestRule.onNodeWithText("185.000 ₫").performScrollTo().assertIsDisplayed()
        composeTestRule
            .onNodeWithText("Cùng chuyến đi, cùng giá cước — không cần đặt lại.").performScrollTo()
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
        assertHeader("Đang kết nối tài xế", "Đã giữ chỗ tài xế. Chờ tài xế xác nhận chuyến.")
        composeTestRule.onNodeWithText("driver-w05-a").assertDoesNotExist()
        composeTestRule.onNodeWithText("Thử lại").assertIsDisplayed().performClick()
        assertEquals(listOf(RiderActiveTripUiAction.Refresh), actions)
    }
}
