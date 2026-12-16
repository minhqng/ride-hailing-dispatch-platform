package dev.ridehailing.mobile.presentation.a11y

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import dev.ridehailing.mobile.domain.auth.AccountProfile
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.domain.driver.DailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverDailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverEarningsSummary
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.presentation.account.AccountPersonalInfoCard
import dev.ridehailing.mobile.presentation.auth.AuthUiState
import dev.ridehailing.mobile.presentation.auth.LoginScreenContent
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.driver.home.DriverEarningsUiState
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeScreenContent
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.driver.offer.DriverOfferScreenContent
import dev.ridehailing.mobile.presentation.driver.offer.DriverOfferUiState
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripScreenContent
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripUiState
import dev.ridehailing.mobile.presentation.driver.trip.PickupPinEntry
import dev.ridehailing.mobile.presentation.map.RideMapReadiness
import dev.ridehailing.mobile.presentation.navigation.TripDetailContent
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripScreenContent
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripUiState
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingInput
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingScreenContent
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingUiState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** Presentation fixtures only. Never proves authenticated commands or TalkBack. */
@RunWith(Parameterized::class)
class CoreScreenAccessibilityTest(private val case: String) {
    @get:Rule val compose = createComposeRule()

    @Test
    fun productionSurfaceHasNoAccessibilityFindings() {
        compose.setContent { RideHailingTheme { SurfaceForCase() } }
        if (case == "pin-filled") {
            compose.onNodeWithTag("pickup_pin_input").performTextInput("000000")
        }
        if (case == "trip-progress") {
            // At peek height the sheet's last card is clipped to a ~2px sliver by
            // the sticky action bar, and ATF estimates contrast from that sliver.
            // Nudge every scrollable container so the card is fully visible first.
            val header = compose.onNodeWithText("Đưa khách tới điểm trả an toàn.")
            header.performTouchInput { swipeUp() }
            compose.waitForIdle()
        }
        val outcome = compose.executeW14AccessibilityChecks()
        W14A11yEvidenceWriter("core").recordCheck(case, compose.currentW14DeviceProfile(), outcome)
        assertEquals("Strict acceptance for $case: $outcome",
            W14AccessibilityCheckOutcome.CheckExecutedAndPassed, outcome)
    }

    @Composable
    private fun SurfaceForCase() {
        when {
            case.startsWith("login-") -> LoginScreenContent(when (case) {
                "login-loading" -> AuthUiState.Loading
                "login-recovering" -> AuthUiState.Recovering
                "login-error" -> AuthUiState.Error("Authentication unavailable")
                "login-enabled" -> AuthUiState.Content("synthetic-account", true)
                "login-empty" -> AuthUiState.Content()
                else -> error("Unknown Login fixture: $case")
            }, {})
            case.startsWith("booking-") -> RiderBookingScreenContent(when (case) {
                "booking-loading" -> RiderBookingUiState.Submitting()
                "booking-unknown" -> RiderBookingUiState.CheckingExistingTrip()
                "booking-offline" -> RiderBookingUiState.NetworkUnavailable("Network unavailable", input)
                "booking-invalid" -> RiderBookingUiState.ValidationError("Coordinates are out of range", input)
                "booking-editing" -> RiderBookingUiState.Editing(input, true)
                else -> error("Unknown Booking fixture: $case")
            }, {}, mapReadinessOverride = RideMapReadiness.UNAVAILABLE)
            case.startsWith("matching-") -> RiderActiveTripScreenContent(when (case) {
                "matching-loading" -> RiderActiveTripUiState.Loading
                "matching-recovering" -> RiderActiveTripUiState.Recovering(riderTrip)
                "matching-offline" -> RiderActiveTripUiState.NetworkUnavailable("Network unavailable")
                "matching-unknown" -> RiderActiveTripUiState.UnknownOutcome("Rechecking server state")
                "matching-conflict" -> RiderActiveTripUiState.CancelConflict(RiderActiveTripUiState.Matching(riderTrip))
                "matching-normal" -> RiderActiveTripUiState.Matching(riderTrip)
                else -> error("Unknown Matching fixture: $case")
            }, {})
            case.startsWith("home-") -> DriverHomeScreenContent(when (case) {
                "home-loading" -> DriverHomeUiState.Loading
                "home-error" -> DriverHomeUiState.Error("Network unavailable")
                "home-unknown" -> DriverHomeUiState.Content(isReconciling = true, isMutationOutcomeUnconfirmed = true)
                "home-offline" -> DriverHomeUiState.Content()
                // Covers the OFFLINE presentation, which no other case reaches.
                "home-offline-available" -> DriverHomeUiState.Content(
                    driverState = DriverState("synthetic-driver", DriverStatus.OFFLINE, 1))
                // Covers the Overview earnings card and its repaired caption.
                "home-earnings" -> DriverHomeUiState.Content(earnings = earningsLoaded)
                "home-available" -> DriverHomeUiState.Content(
                    driverState = DriverState("synthetic-driver", DriverStatus.AVAILABLE, 1),
                    isBackendAvailable = true, hasStatusCheckCompleted = true,
                    backendStatusText = "Dispatch connected", backendNotice = null,
                    permissionState = PermissionState.Granted(LocationPrecision.PRECISE),
                    locationServiceState = LocationServiceState.Enabled)
                else -> error("Unknown Home fixture: $case")
            }, {})
            case.startsWith("offer-") -> DriverOfferScreenContent(when (case) {
                "offer-loading" -> DriverOfferUiState.Loading
                "offer-empty" -> DriverOfferUiState.NoCurrentOffer
                "offer-error" -> DriverOfferUiState.Error("Network unavailable")
                "offer-conflict" -> DriverOfferUiState.ExpiredConflict()
                "offer-refreshing" -> DriverOfferUiState.Refreshing()
                "offer-ready" -> DriverOfferUiState.OfferReady(DriverOfferRef("synthetic-trip"))
                else -> error("Unknown Offer fixture: $case")
            }, {}, {})
            case in setOf("pin-empty", "pin-filled", "pin-disabled", "pin-error") -> Column(Modifier.verticalScroll(rememberScrollState())) {
                PickupPinEntry(6, {}, enabled = case != "pin-disabled",
                    errorMessage = if (case == "pin-error") "Challenge unavailable; refresh before retrying" else null)
            }
            case.startsWith("trip-") -> DriverTripScreenContent(when (case) {
                "trip-loading" -> DriverTripUiState.Loading
                "trip-unknown" -> DriverTripUiState.UnknownOutcome("Rechecking canonical state", "Start")
                "trip-error" -> DriverTripUiState.Error("Network unavailable")
                "trip-conflict" -> DriverTripUiState.Conflict("Assignment changed")
                "trip-superseded" -> DriverTripUiState.Superseded(driverTrip.copy(state = "RECOVERING"), recovering = true)
                "trip-progress" -> DriverTripUiState.InProgress(driverTrip.copy(state = "IN_PROGRESS"))
                "trip-verified" -> DriverTripUiState.ReadyToStart(driverTrip, PickupVerificationState.Verified("synthetic-challenge", ""))
                "trip-unverified" -> DriverTripUiState.ReadyToStart(driverTrip)
                else -> error("Unknown Trip fixture: $case")
            }, canStart = case == "trip-verified", onAction = {})
            // Loaded personal-information surface; no network contract needed.
            case == "account-personal-info" -> Column(Modifier.verticalScroll(rememberScrollState())) {
                AccountPersonalInfoCard(
                    profile = AccountProfile(
                        accountId = "synthetic-account",
                        role = UserRole.RIDER,
                        displayName = "Synthetic Rider",
                        phone = "+84900000000",
                        approved = true),
                    onEdit = {})
            }
            case == "detail-placeholder" -> TripDetailContent("synthetic-trip")
            else -> error("Unknown core fixture: $case")
        }
    }

    companion object {
        private val input = RiderBookingInput("0", "0", "1", "1")
        private val riderTrip = RiderActiveTripUiState.ActiveTripInfo("synthetic-trip", 1, 1)
        private val driverTrip = DriverTripUiState.ActiveDriverTripInfo(
            "synthetic-trip", 1, "READY_TO_START", 1, "synthetic-driver", "synthetic-reservation",
            true, 100, "VND", GeoPoint(0.0, 0.0), GeoPoint(1.0, 1.0), "", "",
            "2026-11-20T08:00:00Z", "2026-11-20T08:05:00Z")

        /**
         * Settled 30-day earnings fixture in VND minor units. Net is the
         * canonical `gross − VAT − commission`, and netTotal adds the recorded
         * tips, so the card renders every money row and the deductions caption.
         */
        private val earningsLoaded = DriverEarningsUiState.Loaded(
            summary = DriverEarningsSummary(
                driverId = "synthetic-driver",
                currency = "VND",
                from = "2026-11-08T00:00:00Z",
                to = "2026-12-08T00:00:00Z",
                completedTrips = 12,
                paymentAuthorizedTrips = 12,
                capturedTrips = 12,
                grossFareMinor = 2_480_000L,
                tipsMinor = 40_000L,
                totalMinor = 2_520_000L,
                taxMinor = 183_704L,
                commissionMinor = 459_000L,
                driverNetMinor = 1_837_296L,
                netTotalMinor = 1_877_296L,
                legacyTrips = 0),
            daily = DriverDailyEarnings(
                driverId = "synthetic-driver",
                currency = "VND",
                from = "2026-11-08T00:00:00Z",
                to = "2026-12-08T00:00:00Z",
                days = listOf(
                    DailyEarnings(
                        date = "2026-12-07",
                        trips = 1,
                        paymentAuthorizedTrips = 1,
                        capturedTrips = 1,
                        grossFareMinor = 206_667L,
                        tipsMinor = 3_333L,
                        totalMinor = 210_000L),
                    DailyEarnings(
                        date = "2026-12-06",
                        trips = 1,
                        paymentAuthorizedTrips = 1,
                        capturedTrips = 1,
                        grossFareMinor = 206_667L,
                        tipsMinor = 3_333L,
                        totalMinor = 210_000L))),
            periodDays = 30)

        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun cases() = listOf(
            "login-empty", "login-enabled", "login-loading", "login-recovering", "login-error",
            "booking-editing", "booking-loading", "booking-unknown", "booking-offline", "booking-invalid",
            "matching-normal", "matching-loading", "matching-recovering", "matching-offline", "matching-unknown", "matching-conflict",
            "home-available", "home-loading", "home-error", "home-unknown", "home-offline",
            "home-earnings", "home-offline-available",
            "offer-ready", "offer-loading", "offer-empty", "offer-error", "offer-conflict", "offer-refreshing",
            "pin-empty", "pin-filled", "pin-disabled", "pin-error",
            "trip-unverified", "trip-verified", "trip-loading", "trip-unknown", "trip-error", "trip-conflict", "trip-superseded", "trip-progress",
            "account-personal-info",
            "detail-placeholder",
        )
    }
}
