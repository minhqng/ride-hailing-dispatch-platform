package dev.ridehailing.mobile.presentation.visual

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationPrecision
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.PickupVerificationState
import dev.ridehailing.mobile.presentation.auth.AuthUiState
import dev.ridehailing.mobile.presentation.auth.LoginScreenContent
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeScreenContent
import dev.ridehailing.mobile.presentation.driver.home.DriverHomeUiState
import dev.ridehailing.mobile.presentation.driver.offer.DriverOfferScreen
import dev.ridehailing.mobile.presentation.driver.offer.DriverOfferViewModel
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripScreenContent
import dev.ridehailing.mobile.presentation.driver.trip.DriverTripUiState
import dev.ridehailing.mobile.presentation.driver.trip.PickupPinEntry
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripScreenContent
import dev.ridehailing.mobile.presentation.rider.activetrip.RiderActiveTripUiState
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingInput
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingScreenContent
import dev.ridehailing.mobile.presentation.rider.booking.RiderBookingUiState
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * W14 T1 visual baseline of the eight canonical screens (docs/05D §18 T1 contract §7).
 *
 * Every screenshot renders the real production composable on an emulator. Where the
 * production flow cannot reach a screen without a live backend (login service, offer
 * wire, pickup-PIN production wiring), the test uses the screen's own production
 * composable with an explicitly labeled fixture state and records the honest
 * reachability classification in the metadata sidecar. Nothing is repaired, restyled
 * or redesigned here.
 *
 * No real PINs, tokens, accounts or coordinates: every identifier in this file is a
 * clearly synthetic W14 baseline value, and the PIN is masked by the production
 * component itself.
 */
@RunWith(AndroidJUnit4::class)
class W14VisualBaselineTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Before
    fun removeStaleFilesForThisCapture() {
        // Per-class cleanup happens once in [cleanEvidenceOnce]; per-test we must NOT
        // wipe the directory (each test contributes its own captures). Instead, stale
        // files of the SAME base name are removed right before capture/record so a
        // failed capture can never leave a misleading newer-run artifact behind.
    }

    companion object {
        @BeforeClass
        @JvmStatic
        fun cleanEvidenceOnce() {
            W14VisualEvidence.cleanVisualDir()
        }
    }

    private fun removeStale(baseName: String) {
        java.io.File(W14VisualEvidence.visualDir(), "$baseName.png").delete()
        java.io.File(W14VisualEvidence.visualDir(), "$baseName.txt").delete()
    }

    private fun capture(
        baseName: String,
        screen: String,
        stateDescription: String,
        reachability: String
    ) {
        composeTestRule.waitForIdle()
        removeStale(baseName)
        val captured = W14VisualEvidence.captureWindow(
            rule = composeTestRule,
            outputFile = java.io.File(W14VisualEvidence.visualDir(), "$baseName.png")
        )
        if (captured) {
            W14VisualEvidence.writeMetadata(
                composeTestRule, baseName, screen, stateDescription, reachability, captured = true
            )
        } else {
            W14VisualEvidence.recordNotCaptured(
                composeTestRule, baseName, screen, stateDescription, reachability,
                reason = "PixelCopy did not return success within the timeout"
            )
        }
    }

    // 1. Login — production shell; the Content state below is what first launch renders.
    @Test
    fun visual01_login_content() {
        composeTestRule.setContent {
            RideHailingTheme {
                LoginScreenContent(
                    uiState = AuthUiState.Content(accountIdentifier = "", isSubmitEnabled = false),
                    onAction = {}
                )
            }
        }
        capture(
            "w14-01-login-content", "Login",
            "Initial Content state: empty account identifier, Sign In disabled",
            "PRODUCTION_REACHABLE (real app launch); real-app capture also taken via adb"
        )
    }

    // 1b. Login — the honest failure state a real device shows without the auth backend.
    @Test
    fun visual01b_login_error() {
        composeTestRule.setContent {
            RideHailingTheme {
                LoginScreenContent(
                    uiState = AuthUiState.Error(
                        message = "Authentication service is currently unavailable.",
                        canRetry = true
                    ),
                    onAction = {}
                )
            }
        }
        capture(
            "w14-01b-login-error", "Login",
            "Error state: auth service unavailable, Retry offered",
            "PRODUCTION_COMPOSABLE + FIXTURE_UI_STATE (production submit fails without the local gateway)"
        )
    }

    // 2. Rider Booking.
    @Test
    fun visual02_riderBooking_editing() {
        composeTestRule.setContent {
            RideHailingTheme {
                RiderBookingScreenContent(
                    uiState = RiderBookingUiState.Editing(
                        input = RiderBookingInput(
                            pickupLatitude = "10.772",
                            pickupLongitude = "106.698",
                            dropoffLatitude = "10.818",
                            dropoffLongitude = "106.652"
                        ),
                        canSubmit = true
                    ),
                    onAction = {},
                    // W14 map slice: deterministic run below — the live map cannot
                    // be mounted under createComposeRule (MapLibre MainThreadGuard).
                    mapReadinessOverride = dev.ridehailing.mobile.presentation.map.RideMapReadiness.UNAVAILABLE
                )
            }
        }
        capture(
            "w14-02-rider-booking-editing", "Rider Booking",
            "Editing state: coordinates filled from committed server snapshot, submit enabled",
            "PRODUCTION_COMPOSABLE + FIXTURE_UI_STATE (production flow needs login + backend)"
        )
    }

    // 3. Rider Matching.
    @Test
    fun visual03_riderMatching_matching() {
        composeTestRule.setContent {
            RideHailingTheme {
                RiderActiveTripScreenContent(
                    uiState = RiderActiveTripUiState.Matching(
                        trip = matchingTrip()
                    ),
                    onAction = {}
                )
            }
        }
        capture(
            "w14-03-rider-matching", "Rider Matching",
            "Matching canonical state: search label, trip card, cancel + refresh",
            "PRODUCTION_COMPOSABLE + FIXTURE_UI_STATE (production flow needs login + backend)"
        )
    }

    // 3b. Rider Matching — assigned driver.
    @Test
    fun visual03b_riderMatching_assigned() {
        composeTestRule.setContent {
            RideHailingTheme {
                RiderActiveTripScreenContent(
                    uiState = RiderActiveTripUiState.Assigned(
                        trip = matchingTrip().copy(assignedDriverId = "driver-w14-baseline")
                    ),
                    onAction = {}
                )
            }
        }
        capture(
            "w14-03b-rider-assigned", "Rider Matching",
            "Assigned canonical state: driver reserved warning chip, trip card, cancel + refresh",
            "PRODUCTION_COMPOSABLE + FIXTURE_UI_STATE (production flow needs login + backend)"
        )
    }

    // 4. Driver Home — online/available.
    @Test
    fun visual04_driverHome_available() {
        composeTestRule.setContent {
            RideHailingTheme {
                DriverHomeScreenContent(
                    uiState = DriverHomeUiState.Content(
                        driverState = DriverState(
                            driverId = "driver-w14-baseline",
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
        capture(
            "w14-04-driver-home-available", "Driver Home",
            "Available canonical state: online chip, permission granted, tracking inactive, Go Offline",
            "PRODUCTION_COMPOSABLE + FIXTURE_UI_STATE (production flow needs login + backend)"
        )
    }

    // 4b. Driver Home — permission not determined (grant path).
    @Test
    fun visual04b_driverHome_permissionNotDetermined() {
        composeTestRule.setContent {
            RideHailingTheme {
                DriverHomeScreenContent(
                    uiState = DriverHomeUiState.Content(),
                    onAction = {}
                )
            }
        }
        capture(
            "w14-04b-driver-home-permission", "Driver Home",
            "NotDetermined permission state: grant CTA, offline services notice, Go Online disabled with reason",
            "PRODUCTION_COMPOSABLE + FIXTURE_UI_STATE (production flow needs login + backend)"
        )
    }

    // 5. Driver Offer — real screen + real ViewModel + fail-closed fixture repository
    // (mirrors the production wiring, which fails closed until the offer wire exists).
    @Test
    fun visual05_driverOffer_error() {
        composeTestRule.setContent {
            RideHailingTheme {
                DriverOfferScreen(
                    viewModel = androidx.lifecycle.viewmodel.compose.viewModel<DriverOfferViewModel>(
                        factory = DriverOfferViewModel.provideFactory(failingOfferRepository())
                    ),
                    // The Error state exits by design; keep the host activity alive for capture.
                    onNavigateBack = {}
                )
            }
        }
        composeTestRule.waitUntil(10_000) {
            composeTestRule.onNodeWithText("Không thể tải ưu đãi ngay bây giờ. Kiểm tra kết nối và thử lại.").assertExists()
            true
        }
        capture(
            "w14-05-driver-offer-error", "Driver Offer",
            "Honest fail-closed Error state from the production ViewModel/repo path (backend offer wire unmapped)",
            "PRODUCTION_COMPOSABLE + PRODUCTION_VIEWMODEL + FIXTURE_REPOSITORY (fail-closed; mirrors production wiring)"
        )
    }

    // 6. Pickup PIN — component level; production wiring is deferred (W12 server integration).
    @Test
    fun visual06_pickupPin_empty() {
        composeTestRule.setContent {
            RideHailingTheme {
                PickupPinEntry(expectedLength = 6, onSubmit = {})
            }
        }
        capture(
            "w14-06-pickup-pin-empty", "Pickup PIN",
            "Empty PIN entry: masked numeric field, Clear + Submit disabled, 0 of 6 digits",
            "PRODUCTION_COMPOSABLE (component); production DriverTrip wiring deferred since W12"
        )
    }

    // 6b. Pickup PIN — filled with synthetic digits only (masked by the production field).
    @Test
    fun visual06b_pickupPin_filledMasked() {
        composeTestRule.setContent {
            RideHailingTheme {
                PickupPinEntry(expectedLength = 6, onSubmit = {})
            }
        }
        composeTestRule.onNodeWithTag("pickup_pin_input").performTextInput("000000")
        composeTestRule.waitForIdle()
        capture(
            "w14-06b-pickup-pin-filled-masked", "Pickup PIN",
            "Filled with synthetic 000000 (masked dots), Submit enabled, 6 of 6 digits",
            "PRODUCTION_COMPOSABLE (component); synthetic digits only — never a real PIN"
        )
    }

    // 7. Driver Trip.
    @Test
    fun visual07_driverTrip_readyToStart() {
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.ReadyToStart(
                        trip = driverTrip(),
                        pickupVerificationState = PickupVerificationState.Verified(
                            challengeId = "challenge-w14-baseline",
                            verifiedAt = "2026-11-20T08:05:00Z"
                        )
                    ),
                    canStart = true,
                    onAction = {}
                )
            }
        }
        capture(
            "w14-07-driver-trip-ready-to-start", "Driver Trip",
            "ReadyToStart: verified pickup, Start Ride enabled, trip card (synthetic coordinates)",
            "PRODUCTION_COMPOSABLE + FIXTURE_UI_STATE (production flow needs a real assignment)"
        )
    }

    // 7b. Driver Trip — in progress with active tracking.
    @Test
    fun visual07b_driverTrip_inProgress() {
        composeTestRule.setContent {
            RideHailingTheme {
                DriverTripScreenContent(
                    uiState = DriverTripUiState.InProgress(
                        trip = driverTrip(),
                        trackingState = TrackingState.Running(
                            sessionId = "session-w14-baseline", startedAt = 1000L
                        )
                    ),
                    canStart = false,
                    canComplete = true,
                    onAction = {}
                )
            }
        }
        capture(
            "w14-07b-driver-trip-in-progress", "Driver Trip",
            "InProgress: Ride In Progress chip, Tracking Active, Complete Ride enabled",
            "PRODUCTION_COMPOSABLE + FIXTURE_UI_STATE (production flow needs a real assignment)"
        )
    }

    // 8. Trip Detail — production destination currently renders an inline placeholder.
    // Rendered here exactly as production composes it (Box + centered Text), honestly
    // labeled as fixture-only until the destination gains a real screen.
    @Test
    fun visual08_tripDetail_placeholder() {
        composeTestRule.setContent {
            RideHailingTheme {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    androidx.compose.material3.Text(text = "Trip Detail: trip-w14-baseline")
                }
            }
        }
        capture(
            "w14-08-trip-detail-placeholder", "Trip Detail",
            "Production inline placeholder (Box + Text) reached at the TripDetail destination",
            "FIXTURE_ONLY (production destination is an inline placeholder; exact content replicated)"
        )
    }

    private fun matchingTrip() = RiderActiveTripUiState.ActiveTripInfo(
        tripId = "trip-w14-baseline",
        statusVersion = 5,
        matchingRound = 2,
        isPaymentAuthorized = true,
        fareAmountMinor = 150000,
        fareCurrency = "VND",
        // Empty forces the deterministic 00:00 state-entry clock instead of a
        // stale fixed date, which would render days of waiting in the baseline.
        createdAt = "",
        lastUpdatedAt = "2026-11-20T08:05:00Z",
        matchingStage = "DRIVER_SEARCH",
        matchingStatus = "SEARCHING"
    )

    private fun driverTrip() = DriverTripUiState.ActiveDriverTripInfo(
        tripId = "trip-w14-baseline",
        statusVersion = 4,
        state = "IN_PROGRESS",
        matchingRound = 1,
        assignedDriverId = "driver-w14-baseline",
        reservationId = "reservation-w14-baseline",
        isPaymentAuthorized = true,
        fareAmountMinor = 150000,
        fareCurrency = "VND",
        pickup = GeoPoint(0.0, 0.0),
        dropoff = GeoPoint(0.0, 0.0),
        createdAt = "2026-11-20T08:00:00Z",
        lastUpdatedAt = "2026-11-20T08:05:00Z"
    )

    /**
     * Fail-closed offer repository fixture mirroring the production unwired offer
     * transport: `Result.failure`, never a fabricated success, never `success(null)`
     * (that would mean "confirmed no offer" per the domain contract).
     */
    private fun failingOfferRepository() = object : DriverOfferRepository {
        override suspend fun getCurrentOffer() = Result.failure<dev.ridehailing.mobile.domain.driver.offer.DriverOfferRef?>(
            IllegalStateException("Offer dispatch is not wired to the backend service yet.")
        )
    }
}
