package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState

/**
 * Why the OFFLINE → AVAILABLE command is currently unavailable.
 *
 * The screen and the ViewModel share this single projection so a blocked
 * GoOnline is never a silently disabled control: every non-[NONE] value maps
 * to a specific user-facing reason (and, where the user can fix it, an action).
 */
enum class GoOnlineBlocker {
    NONE,
    PROCESSING,
    CHECKING,
    SESSION_ACTION,
    ACCOUNT_PERMISSION,
    STALE_STATE,
    BACKEND_UNAVAILABLE,
    UNKNOWN_STATE,
    NOT_OFFLINE,
    PERMISSION_MISSING,
    LOCATION_SERVICES_DISABLED
}

/**
 * Screen UiState for Driver Home platform layer (D-W04-01, D-W04-08, D-W05-01, D-W05-04, D-W05-05, D-W05-06).
 *
 * Rules:
 * - Separates independent dimensions: authoritative DriverState, backend reachability, permission state,
 *   location services state, tracking state, telemetry upload state, mutation lock, canonical-state
 *   reconciliation, mutation-outcome uncertainty, and transient error.
 * - Does NOT infer backend reachability from DriverStatus; successful OFFLINE query means backend is available.
 * - driverState == null represents unknown authority and strictly disables GoOnline.
 * - While mutation outcome is unconfirmed or reconciliation is running, mutations and explicit recovery
 *   stay fenced and any retained DriverState is presented only as last known, never as current.
 * - Stale state with isBackendAvailable == false disables all mutations (GoOnline / GoOffline).
 * - Product-facing copy only; zero internal project or team jargon.
 */
sealed interface DriverHomeUiState {
    data object Loading : DriverHomeUiState

    data class Content(
        // Dimension 1: Authoritative Backend Driver State
        val driverState: DriverState? = null,

        // Dimension 2: Backend Dispatch Reachability & Notices
        val isBackendAvailable: Boolean = false,
        val backendStatusText: String = "Dispatch status not checked",
        val backendNotice: String? = "Dispatch status has not been confirmed yet.",
        val hasStatusCheckCompleted: Boolean = false,

        // Dimension 3: Runtime Permission State
        val permissionState: PermissionState = PermissionState.NotDetermined,

        // Dimension 4: Device System Location Services State
        val locationServiceState: LocationServiceState = LocationServiceState.Disabled,

        // Dimension 5: Local Platform Tracking State
        val trackingState: TrackingState = TrackingState.Stopped,
        val lastSample: LocationSample? = null,

        // Dimension 6: Telemetry Upload Seam State
        val uploadState: LocationUploadState = LocationUploadState.Idle,

        // Dimension 7: In-Flight Mutation Lock
        val isMutatingState: Boolean = false,

        // Dimension 8: Canonical-State Reconciliation
        /**
         * True while an automatic canonical Driver-state read is resolving a
         * mutation that could not be confirmed or a server conflict.
         */
        val isReconciling: Boolean = false,

        /**
         * True when the last GoOnline/GoOffline command may have reached the
         * server but its outcome is still unknown. Mutations remain fenced until
         * a canonical read confirms the current Driver state.
         */
        val isMutationOutcomeUnconfirmed: Boolean = false,

        /**
         * True when a conflict proved [driverState] outdated, or an ordinary
         * canonical read failed after a known state. The retained value is last
         * known, not current.
         */
        val isDriverStateStale: Boolean = false,

        /**
         * True after a 401/auth rejection remains unresolved. GoOnline/GoOffline
         * stay fenced until a successful canonical read proves authorization.
         * Sign Out and Refresh remain reachable; session recovery keeps the
         * ordinary mutation/staleness fence.
         */
        val isSessionActionRequired: Boolean = false,

        /** True after a 403/permission rejection remains unresolved. */
        val isAccountPermissionRequired: Boolean = false,

        // Dimension 9: Transient Error Message
        val errorMessage: String? = null,

        /**
         * Authenticated Driver's own profile (`GET /driver/profile`), loaded
         * once after auth. Null means "not present / not loaded" — the header
         * falls back to neutral copy and never invents a name or plate.
         */
        val displayName: String? = null,
        val vehiclePlate: String? = null,

        // Dimension 10: Trip-owned gross earnings projection (driver income UI)
        val earnings: DriverEarningsUiState = DriverEarningsUiState.Unavailable,

        /** Trip-owned rating aggregate for the income rating chip/card. */
        val rating: DriverRatingUiState = DriverRatingUiState.Loading,

        // Dimension 11: Server-owned current offer indication (query result only)
        val offer: DriverHomeOfferUiState = DriverHomeOfferUiState.Unavailable,

        /**
         * Trip the current assignment belongs to, or null while the server has
         * not exposed it yet. A RESERVED/ON_TRIP Driver with a reservation but
         * no Trip id is not "holding" a trip: Home is still opening it.
         */
        val activeTripId: String? = null,

        /** Trip-owned aggregate rating; null means the profile did not supply it. */
        val ratingAverage: Double? = null,
        val ratingCount: Int? = null
    ) : DriverHomeUiState {
        private val isMutationFenced: Boolean
            get() = isMutatingState || isReconciling ||
                isMutationOutcomeUnconfirmed || isDriverStateStale

        private val isAuthorityActionRequired: Boolean
            get() = isSessionActionRequired || isAccountPermissionRequired

        // Authoritative business command eligibilities
        val goOnlineBlocker: GoOnlineBlocker get() = when {
            isMutatingState -> GoOnlineBlocker.PROCESSING
            isReconciling || isMutationOutcomeUnconfirmed -> GoOnlineBlocker.CHECKING
            isSessionActionRequired -> GoOnlineBlocker.SESSION_ACTION
            isAccountPermissionRequired -> GoOnlineBlocker.ACCOUNT_PERMISSION
            isDriverStateStale -> GoOnlineBlocker.STALE_STATE
            !isBackendAvailable -> GoOnlineBlocker.BACKEND_UNAVAILABLE
            driverState == null -> GoOnlineBlocker.UNKNOWN_STATE
            driverState.status != DriverStatus.OFFLINE -> GoOnlineBlocker.NOT_OFFLINE
            permissionState !is PermissionState.Granted -> GoOnlineBlocker.PERMISSION_MISSING
            locationServiceState !is LocationServiceState.Enabled ->
                GoOnlineBlocker.LOCATION_SERVICES_DISABLED
            else -> GoOnlineBlocker.NONE
        }

        val canGoOnline: Boolean get() = goOnlineBlocker == GoOnlineBlocker.NONE

        val canGoOffline: Boolean get() = isBackendAvailable &&
            driverState?.status == DriverStatus.AVAILABLE &&
            !isMutationFenced && !isAuthorityActionRequired

        val canRecoverSession: Boolean get() = !isMutationFenced

        /**
         * True while dispatch already assigned this Driver to a trip but the
         * Trip id is not available yet. The sheet says "Đang mở chuyến…" and
         * offers a retry instead of a locked dispatch toggle.
         */
        val isOpeningTrip: Boolean
            get() = driverHomeIsOpeningTrip(driverState, activeTripId)

        /**
         * True when dispatch considers this Driver online for active tracking
         * (AVAILABLE/RESERVED/ON_TRIP) but local capture is not running
         * (Stopped or Error). The screen then shows the honest resume notice
         * instead of pretending location is being shared.
         */
        val showsTrackingResumeNotice: Boolean
            get() = driverHomeShowsTrackingResumeNotice(
                status = driverState?.status,
                trackingState = trackingState
            )

        /**
         * True only while a server offer can exist for this Driver and the
         * session can read it: backend reachable, no re-authentication fence,
         * and an authoritative status of AVAILABLE or RESERVED.
         *
         * RESERVED is eligible on purpose: the Driver service reserves the
         * Driver before Trip exposes the offer, so an outstanding offer is
         * exactly the window in which the Driver is RESERVED. OFFLINE and
         * ON_TRIP can never hold an offer.
         *
         * The Home discovery loop polls only while this is true, and the Home
         * projection drops any previously seen offer when it turns false.
         */
        val canDiscoverOffers: Boolean
            get() = driverHomeCanDiscoverOffers(
                driverState = driverState,
                isBackendAvailable = isBackendAvailable,
                isSessionActionRequired = isSessionActionRequired
            )

        // Compatibility properties for W3/W4 callers
        val isDispatchAvailable: Boolean get() = isBackendAvailable
        val dispatchStatus: String get() = backendStatusText
        val statusNotice: String? get() = backendNotice
    }

    data class Error(
        val message: String
    ) : DriverHomeUiState
}

/**
 * Single eligibility rule shared by [DriverHomeUiState.Content.canDiscoverOffers]
 * (the screen's discovery gate) and the ViewModel's offer projection, so the
 * polling loop and the rendered state can never disagree about whether an offer
 * may exist for this Driver. Derived only from authoritative Driver state and
 * session/backend reachability — never from a local toggle or a cached offer.
 */
internal fun driverHomeCanDiscoverOffers(
    driverState: DriverState?,
    isBackendAvailable: Boolean,
    isSessionActionRequired: Boolean
): Boolean = isBackendAvailable &&
    !isSessionActionRequired &&
    (driverState?.status == DriverStatus.AVAILABLE || driverState?.status == DriverStatus.RESERVED)

/**
 * Tracking-resume notice rule shared by the UiState projection and its tests:
 * only an active-tracking Driver status (AVAILABLE/RESERVED/ON_TRIP) whose
 * local capture is Stopped/Error qualifies. OFFLINE never resumes capture, and
 * Starting/Running/Stopping/RecoveryRequired are handled by existing surfaces.
 */
internal fun driverHomeShowsTrackingResumeNotice(
    status: DriverStatus?,
    trackingState: TrackingState
): Boolean {
    val activeStatus = status == DriverStatus.AVAILABLE ||
        status == DriverStatus.RESERVED ||
        status == DriverStatus.ON_TRIP
    return activeStatus && (trackingState is TrackingState.Stopped || trackingState is TrackingState.Error)
}

/**
 * Trip identity for the current assignment.
 *
 * The authoritative Driver state is the only source of an active assignment. A
 * reservation whose Trip id has not been projected yet keeps the Driver
 * navigable: the Trip id remembered from the server-confirmed offer for the
 * exact reservation is a reference to that same server fact, never a guess.
 * OFFLINE/AVAILABLE never exposes a Trip, so a finished trip's retained id
 * cannot keep a stale "current trip" card on screen.
 */
internal fun driverHomeActiveTripId(
    driverState: DriverState?,
    reservationTripHints: Map<String, String>
): String? {
    val status = driverState?.status ?: return null
    if (status != DriverStatus.RESERVED && status != DriverStatus.ON_TRIP) return null
    driverState.currentTripId?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val reservationId = driverState.currentReservationId
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?: return null
    return reservationTripHints[reservationId]?.trim()?.takeIf { it.isNotEmpty() }
}

/** RESERVED/ON_TRIP assignment whose Trip id is still unknown. */
internal fun driverHomeIsOpeningTrip(
    driverState: DriverState?,
    activeTripId: String?
): Boolean {
    val status = driverState?.status ?: return false
    val assigned = status == DriverStatus.RESERVED || status == DriverStatus.ON_TRIP
    return assigned && activeTripId.isNullOrBlank()
}

/**
 * Short human-readable Trip reference. The full UUID stays in state; the UI
 * shows its first eight characters in upper case so a raw identifier is never
 * presented as a label.
 */
internal fun driverTripShortReference(tripId: String?): String? =
    tripId?.trim()?.takeIf { it.isNotEmpty() }?.take(8)?.uppercase(java.util.Locale.ROOT)

/**
 * Neutral product copy for diagnostic session/authority failures.
 *
 * The state machine keeps its exact reasons and fences; only the text shown to
 * the Driver is translated. Product-facing messages already written for the
 * Driver pass through unchanged.
 */
internal fun driverHomeUserFacingError(message: String?): String? {
    val text = message?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val diagnostic = listOf(
        "driver lifecycle generation",
        "lifecycle generation",
        "stale callback",
        "no authenticated driver lifecycle session",
        "driver session recovery required",
        "grant retired",
        "session grant",
        "recovery outcome is unresolved"
    )
    return if (diagnostic.any { text.contains(it, ignoreCase = true) }) {
        DriverSessionChangedMessage
    } else {
        text
    }
}

internal const val DriverSessionChangedMessage: String =
    "Phiên làm việc vừa thay đổi, vui lòng thử lại."
