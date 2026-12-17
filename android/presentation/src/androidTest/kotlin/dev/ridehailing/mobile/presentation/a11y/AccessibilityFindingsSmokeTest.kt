package dev.ridehailing.mobile.presentation.a11y

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeScreenContent
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingScreenContent
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingUiState
import dev.ridehailing.mobile.presentation.map.RideMapReadiness
import dev.ridehailing.mobile.presentation.driver.trip.PickupPinEntry
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Strict accessibility gate: instrumented Compose tests over real
 * production composables on API 36 emulators.
 *
 * Pass/fail contract (violations are never accepted):
 * - CHECK_EXECUTED_AND_PASSED        -> TEST PASSES
 * - CHECK_EXECUTED_WITH_VIOLATIONS   -> TEST FAILS (report preserved in outcome + sidecar)
 * - CHECK_NOT_EXECUTED               -> TEST FAILS
 * - TEST_INFRASTRUCTURE_FAILURE      -> TEST FAILS
 *
 * Every outcome — including a failing one — is written to the device-side sidecar by
 * [A11yReportWriter] before the assertion, so the record survives a red
 * test. Detection capability is verified separately by
 * [AccessibilityNegativeControlTest], which expects violations and therefore passes
 * only when the checker genuinely catches them.
 *
 * Fixture discipline (inherited): production composables render fixture UiState/model
 * values only; no business command is dispatched, and no state here is treated as
 * backend authority.
 */
@RunWith(AndroidJUnit4::class)
class AccessibilityFindingsSmokeTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var evidenceWriter: A11yReportWriter

    @Before
    fun setUp() {
        evidenceWriter = A11yReportWriter(suiteLabel = "smoke")
    }

    @Test
    fun smoke01_driverHomeContent_available_executesAccessibilityChecks() {
        composeTestRule.setContent {
            RideHailingTheme {
                DriverHomeScreenContent(
                    uiState = DriverHomeUiState.Content(
                        driverState = DriverState(
                            driverId = "driver-w14-smoke",
                            status = DriverStatus.AVAILABLE,
                            version = 3
                        ),
                        isBackendAvailable = true,
                        backendStatusText = "Dispatch connected",
                        backendNotice = null,
                        hasStatusCheckCompleted = true,
                        permissionState = PermissionState.Granted(LocationPrecision.PRECISE),
                        locationServiceState = LocationServiceState.Enabled
                    ),
                    onAction = {}
                )
            }
        }

        val outcome = composeTestRule.executeAccessibilityChecks()
        val profile = composeTestRule.currentDeviceProfile()
        evidenceWriter.recordCheck("driver-home-available", profile, outcome)

        assertTrue(
            "Accessibility gate (strict): expected CHECK_EXECUTED_AND_PASSED, got: $outcome. " +
                "A violation must fail this gate; the full report is preserved in the outcome and sidecar.",
            outcome == AccessibilityCheckOutcome.CheckExecutedAndPassed
        )
    }

    @Test
    fun smoke02_riderBookingContent_editing_executesAccessibilityChecks() {
        composeTestRule.setContent {
            RideHailingTheme {
                RiderBookingScreenContent(
                    uiState = RiderBookingUiState.Editing(canSubmit = true),
                    onAction = {},
                    // Deterministic run below — the live map cannot
                    // be mounted under createComposeRule (MapLibre MainThreadGuard).
                    mapReadinessOverride = RideMapReadiness.UNAVAILABLE
                )
            }
        }

        val outcome = composeTestRule.executeAccessibilityChecks()
        val profile = composeTestRule.currentDeviceProfile()
        evidenceWriter.recordCheck("rider-booking-editing", profile, outcome)

        assertTrue(
            "Accessibility gate (strict): expected CHECK_EXECUTED_AND_PASSED, got: $outcome. " +
                "A violation must fail this gate; the full report is preserved in the outcome and sidecar.",
            outcome == AccessibilityCheckOutcome.CheckExecutedAndPassed
        )
    }

    @Test
    fun smoke03_pickupPinEntry_executesAccessibilityChecks() {
        composeTestRule.setContent {
            RideHailingTheme {
                PickupPinEntry(
                    expectedLength = 6,
                    onSubmit = { /* presentation event only; never verified in tests */ },
                    enabled = true
                )
            }
        }

        val outcome = composeTestRule.executeAccessibilityChecks()
        val profile = composeTestRule.currentDeviceProfile()
        evidenceWriter.recordCheck("pickup-pin-entry", profile, outcome)

        assertTrue(
            "Accessibility gate (strict): expected CHECK_EXECUTED_AND_PASSED, got: $outcome. " +
                "A violation must fail this gate; the full report is preserved in the outcome and sidecar.",
            outcome == AccessibilityCheckOutcome.CheckExecutedAndPassed
        )
    }
}
