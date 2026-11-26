package dev.ridehailing.mobile.presentation.rider.booking

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.map.RideMapReadiness
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertTrue

/**
 * Instrumented Compose proofs for the deterministic parts of the W14 map-first
 * Rider Booking surface.
 *
 * Deliberate split (docs/03 verification discipline):
 *
 * 1. Screen-level contracts (this class) run with the map region in its
 *    unavailable state — fully deterministic, no network, no tile dependency.
 *    They prove header copy, selection chips, journey summary, CTA gating and
 *    the manual-entry fallback.
 *
 * 2. The REAL map (native MapLibre rendering actual OpenFreeMap tiles, tap →
 *    GeoPoint) is proven on-device through [RiderBookingMapHarnessActivity]
 *    (debug source set) with captured screenshots; public tile services are
 *    never a required dependency of the automated suite (docs/03; W14 §10.3).
 *
 * The [RideMapReadiness] override is the documented test seam of
 * [MapFirstBookingForm]; production callers never pass it.
 */
class RiderBookingMapScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val unavailableOverride = RideMapReadiness.UNAVAILABLE

    @Test
    fun mapFirst_editing_rendersHeaderChipsSummaryAndDisabledCta() {
        composeTestRule.setContent {
            RideHailingTheme {
                MapFirstBookingForm(
                    input = RiderBookingInput(),
                    canSubmit = false,
                    onAction = {},
                    mapReadinessOverride = unavailableOverride
                )
            }
        }

        composeTestRule.onNodeWithText("Đi đâu hôm nay?").assertExists()
        composeTestRule.onNodeWithText("Điểm đón").assertExists()
        composeTestRule.onNodeWithText("Điểm đến").assertExists()
        composeTestRule.onNodeWithText("Chọn điểm đón").assertExists()
        composeTestRule.onNodeWithText("Chọn điểm đến").assertExists()
        composeTestRule.onNodeWithText("Xác nhận hành trình").assertExists()
        composeTestRule.onNodeWithText("Đặt xe").assertExists().assertIsNotEnabled()
    }

    @Test
    fun mapFirst_editing_showsMapUnavailableNoticeText() {
        composeTestRule.setContent {
            RideHailingTheme {
                MapFirstBookingForm(
                    input = RiderBookingInput(),
                    canSubmit = false,
                    onAction = {},
                    mapReadinessOverride = unavailableOverride
                )
            }
        }

        composeTestRule.onNodeWithText("Bản đồ tạm thời không khả dụng").assertIsDisplayed()
        composeTestRule.onNodeWithText("Thử lại").assertExists()
    }

    @Test
    fun mapFirst_editing_summaryRowsShowBothCoordinates_whenComplete() {
        composeTestRule.setContent {
            RideHailingTheme {
                MapFirstBookingForm(
                    input = RiderBookingInput(
                        pickupLatitude = "10.772",
                        pickupLongitude = "106.698",
                        dropoffLatitude = "10.818",
                        dropoffLongitude = "106.652",
                    ),
                    canSubmit = true,
                    onAction = {},
                    mapReadinessOverride = unavailableOverride
                )
            }
        }

        composeTestRule.onNodeWithText("10.772000, 106.698000").assertExists()
        composeTestRule.onNodeWithText("10.818000, 106.652000").assertExists()
        composeTestRule
            .onNodeWithContentDescription(
                "Điểm đón: 10.772000, 106.698000. Điểm đến: 10.818000, 106.652000."
            )
            .assertExists()
        composeTestRule.onNodeWithText("Đặt xe").assertExists().assertIsEnabled()
    }

    @Test
    fun mapFirst_editing_manualFallback_revealsCoordinateFieldsAndAppliesEdits() {
        val actions = mutableListOf<RiderBookingUiAction>()
        composeTestRule.setContent {
            RideHailingTheme {
                MapFirstBookingForm(
                    input = RiderBookingInput(),
                    canSubmit = false,
                    onAction = { actions.add(it) },
                    mapReadinessOverride = unavailableOverride
                )
            }
        }

        composeTestRule.onNodeWithText("Nhập tọa độ thủ công").performScrollTo().assertIsDisplayed().performClick()
        composeTestRule.onNodeWithText("Vĩ độ điểm đón").performScrollTo().performTextInput("10.660")

        // The typed text is governed by the state holder (this test passes a
        // fixed state), so the CONTRACT here is the canonical action emission:
        // the presentational form forwards it and the ViewModel owns the state.
        assertTrue(
            "Manual entry must feed the canonical PickupLatitudeChanged action, got $actions",
            actions.any { it is RiderBookingUiAction.PickupLatitudeChanged && it.value == "10.660" },
        )
    }

    @Test
    fun mapFirst_editing_changeButtons_retargetSelectionToPickupOrDropoff() {
        composeTestRule.setContent {
            RideHailingTheme {
                MapFirstBookingForm(
                    input = RiderBookingInput(),
                    canSubmit = false,
                    onAction = {},
                    mapReadinessOverride = unavailableOverride
                )
            }
        }

        composeTestRule
            .onNodeWithContentDescription("Đổi điểm đón")
            .assertExists()
        composeTestRule
            .onNodeWithContentDescription("Đổi điểm đến")
            .assertExists()
        composeTestRule.onNodeWithText("Điểm đón").assertExists()
        composeTestRule.onNodeWithText("Điểm đến").assertExists()
        composeTestRule.onNodeWithContentDescription("Đổi điểm đến").performScrollTo().assertIsDisplayed().performClick()
        composeTestRule.onNodeWithText("Chọn điểm đến").assertIsSelected()
        composeTestRule.onNodeWithContentDescription("Đổi điểm đón").performScrollTo().assertIsDisplayed().performClick()
        composeTestRule.onNodeWithText("Chọn điểm đón").assertIsSelected()
    }

    @Test
    fun mapFirst_errorAndNetworkStates_keepCanonicalSemantics_withoutMapCrash() {
        // The other canonical states keep their rendering; this documents the
        // W13 handoff boundary: map integration is Editing-only and must not
        // alter submit/recovery semantics.
        composeTestRule.setContent {
            RideHailingTheme {
                RiderBookingScreenContent(
                    uiState = RiderBookingUiState.NetworkUnavailable(
                        message = "Network unavailable",
                        input = RiderBookingInput()
                    ),
                    onAction = {},
                    onNavigateToTrip = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Network unavailable").assertExists()
        composeTestRule.onNodeWithText("Thử lại").assertExists()
    }
}
