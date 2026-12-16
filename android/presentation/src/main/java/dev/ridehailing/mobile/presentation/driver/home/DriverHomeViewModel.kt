package dev.ridehailing.mobile.presentation.driver.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.driver.DriverEarningsRepository
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverSelfProfile
import dev.ridehailing.mobile.domain.driver.DriverSessionGrants
import dev.ridehailing.mobile.domain.driver.DriverState
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferAuthority
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferQuery
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.error.RetryDirective
import dev.ridehailing.mobile.presentation.driver.trips.DriverEarningsTripsUiState
import dev.ridehailing.mobile.presentation.platform.permission.PermissionCoordinator
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex


/**
 * State holder and ViewModel for Driver Home platform layer (D-W04-01, D-W04-08, D-W05-01, D-W05-04, D-W05-05, D-W05-06).
 *
 * Rules:
 * - Requires non-null [DriverRepository], [DriverLocationUploader], and [DriverTrackingCoordinator].
 * - Separates independent dimensions: authoritative DriverState, backend reachability, permissions, GPS,
 *   tracking lifecycle, telemetry upload state, in-flight mutation lock, and user errors.
 * - GoOnline requires known authoritative OFFLINE state and reachable backend before starting local tracking.
 * - GoOffline follows canonical backend-first ordering: backend call commits before local tracking stop.
 * - Telemetry upload state is observed and exposed without mutating authoritative DriverState.
 * - Raw tracking bypass is eliminated: no direct StartTracking/StopTracking handlers in production.
 * - Foreground reconciliation (D-W07-05): every genuine Home RESUME re-requests Driver-state
 *   reconciliation unless a query is already running (resume storms coalesce) or an
 *   authority mutation is in flight. Manual Refresh always issues a new sequence-fenced
 *   read (subject to the mutation guard) so rapid taps converge on the latest tap
 *   (W05 F-03 latest-wins).
 * - authorityEpoch invalidates every read that began before a later GoOnline/GoOffline ATTEMPT,
 *   including attempts that later fail. Query cancellation is local cleanup only, never authority.
 * - A typed unknown outcome or unprovable side-effect failure installs an uncertainty fence before
 *   releasing the command lock and requests one canonical read. The command is never replayed.
 *   A conflict refreshes canonical state. Only a definitive typed rejection preserves the prior
 *   DriverState as current without reconciliation.
 * - Offer discovery: while Home is composed, foreground-active and the authoritative status is
 *   AVAILABLE/RESERVED, the existing `AutoRefreshEffect`/`AutoRefreshController` loop calls
 *   [refreshOfferPresence]. It queries the existing [DriverOfferRepository] (the same object that
 *   implements [DriverOfferAuthority]) with a single-flight guard, never overlaps requests, and
 *   maps only a server `CURRENT` reply to [DriverHomeOfferUiState.Incoming]. A failed query
 *   withdraws the indication, so a banner is never presented from cached state; it never invents
 *   an offer, never expires one locally and never accepts one.
 */
class DriverHomeViewModel(
    private val driverRepository: DriverRepository,
    private val driverLocationUploader: DriverLocationUploader,
    private val trackingCoordinator: DriverTrackingCoordinator,
    val permissionCoordinator: PermissionCoordinator = PermissionCoordinator(),
    private val sessionGrants: DriverSessionGrants? = null,
    private val authRepository: AuthRepository? = null,
    private val recoveryAttempts: Int = 2,
    /**
     * Production current-offer adapter, the exact object `:app` already exposes as
     * `driverOfferRepository`. It is also the [DriverOfferAuthority] (`as?`, the same
     * cast `AppContainer` uses), so Home reads reservation identity and the
     * server-owned deadline from one authority instead of a parallel source.
     * Null keeps discovery disabled (fixtures/tests) rather than fabricating data.
     */
    private val driverOfferRepository: DriverOfferRepository? = null
) : ViewModel() {

    /** Same production object, richer port. Never a second authority. */
    private val offerAuthority: DriverOfferAuthority? = driverOfferRepository as? DriverOfferAuthority

    init {
        require(recoveryAttempts >= 1) { "recoveryAttempts must be positive" }
    }

    private data class StateSlice(
        val driverState: DriverState?,
        val isBackendAvailable: Boolean,
        val backendStatusText: String,
        val backendNotice: String?,
        val isMutating: Boolean,
        val isReconciling: Boolean,
        val isMutationOutcomeUnconfirmed: Boolean,
        val isDriverStateStale: Boolean,
        val errorMessage: String?,
        val isSessionActionRequired: Boolean,
        val isAccountPermissionRequired: Boolean,
        val hasStatusCheckCompleted: Boolean,
        val earnings: DriverEarningsUiState,
        val rating: DriverRatingUiState,
        val displayName: String?,
        val vehiclePlate: String?,
        val ratingAverage: Double?,
        val ratingCount: Int?
    )

    private data class MutationSlice(
        val isMutating: Boolean,
        val isReconciling: Boolean,
        val isMutationOutcomeUnconfirmed: Boolean,
        val isDriverStateStale: Boolean,
        val errorMessage: String?
    )

    private data class GuardSlice(
        val isSessionActionRequired: Boolean,
        val isAccountPermissionRequired: Boolean,
        val hasStatusCheckCompleted: Boolean
    )

    /** The canonical read that follows a non-confirmed mutation outcome. */
    private enum class ReconciliationReason {
        UNCONFIRMED_MUTATION,
        CONFLICT
    }

    private enum class MutationAuthorityRequirement {
        NONE,
        REAUTHENTICATION,
        PERMISSION
    }

    private val _driverState = MutableStateFlow<DriverState?>(null)
    private val _isBackendAvailable = MutableStateFlow(false)
    private val _backendStatusText = MutableStateFlow("Dispatch status not checked")
    private val _backendNotice = MutableStateFlow<String?>(
        "Dispatch status has not been confirmed yet."
    )
    private val _locationServiceState = MutableStateFlow<LocationServiceState>(LocationServiceState.Disabled)
    private val _isMutatingState = MutableStateFlow(false)
    private val _isReconciling = MutableStateFlow(false)
    private val _isMutationOutcomeUnconfirmed = MutableStateFlow(false)
    private val _isDriverStateStale = MutableStateFlow(false)
    private val _errorMessage = MutableStateFlow<String?>(null)
    private val _mutationAuthorityRequirement = MutableStateFlow(MutationAuthorityRequirement.NONE)
    private val _hasStatusCheckCompleted = MutableStateFlow(false)
    private val _earnings = MutableStateFlow<DriverEarningsUiState>(DriverEarningsUiState.Unavailable)
    /** Trip-owned rating aggregate; Loading until the first answer. */
    private val _rating = MutableStateFlow<DriverRatingUiState>(DriverRatingUiState.Loading)
    private var ratingRequested = false
    private var ratingGeneration = 0L
    /** Authenticated Driver's own profile; null means not loaded/present. */
    private val _driverProfile = MutableStateFlow<DriverSelfProfile?>(null)
    private var driverProfileRequested = false
    private var earningsGeneration = 0L
    /** Period of the last requested projection, so a refresh never silently re-scopes it. */
    private var earningsPeriodDays = 30
    /** Coalesces duplicate projection reads (init, resume storms, manual Refresh). */
    private var earningsRequestInFlight = false
    private var earningsRefreshPending = false
    private var inFlightEarningsPeriod: Int? = null
    /**
     * Per-trip earnings history. Separate from the aggregate
     * [_earnings] so pagination never replays the period spinner, and a
     * backend without the endpoint keeps [DriverEarningsTripsUiState.Unavailable]
     * without touching the aggregate view.
     */
    private val _earningsTrips =
        MutableStateFlow<dev.ridehailing.mobile.presentation.driver.trips.DriverEarningsTripsUiState>(
            dev.ridehailing.mobile.presentation.driver.trips.DriverEarningsTripsUiState.Unavailable
        )
    val earningsTrips: StateFlow<dev.ridehailing.mobile.presentation.driver.trips.DriverEarningsTripsUiState> =
        _earningsTrips.asStateFlow()
    private var earningsTripsGeneration = 0L
    private var earningsTripsAppendInFlight = false
    private val _sessionEnded = MutableStateFlow(false)
    /** True while [_errorMessage] is the conflict notice, so a confirming read can retire it. */
    private var conflictMessageActive = false
    /** Latest observation of the durable Driver grant, refreshed from [sessionGrants]. */
    private var sessionGrantBound = true
    private var sessionBootstrapAttempted = false
    private var sessionRotationDetected = false
    private var resumeOnlineAfterRecovery = false

    // One automatic repair per foreground session. A terminal location refusal
    // (409 STALE_COMMAND) means the persisted grant can no longer authorize
    // uploads; recovery rotates it. It is attempted once so a genuinely broken
    // backend cannot turn into a recovery loop, and it re-arms only after
    // capture is running again.
    private var trackingRejectionRepairAttempted = false

    init {
        viewModelScope.launch {
            trackingCoordinator.trackingState.collect { tracking ->
                when (tracking) {
                    is TrackingState.Running -> trackingRejectionRepairAttempted = false
                    is TrackingState.RecoveryRequired -> maybeRepairRejectedTracking(tracking.reason)
                    is TrackingState.Error -> maybeRepairRejectedTracking(tracking.message)
                    else -> Unit
                }
            }
        }
    }

    /**
     * Repairs a location session the backend terminally refused, without the
     * Driver tapping anything: the persisted grant is rotated through the
     * existing recovery flow, and that flow restarts capture under the new
     * epoch. Only session/authority refusals qualify; permission and provider
     * failures are repaired by their own surfaces, never by rotating a grant.
     */
    private fun maybeRepairRejectedTracking(message: String) {
        if (trackingRejectionRepairAttempted || endingSession || _isMutatingState.value ||
            _isReconciling.value || _isMutationOutcomeUnconfirmed.value || _isDriverStateStale.value ||
            !_isBackendAvailable.value || activeQueries.isNotEmpty()
        ) return
        val state = _driverState.value ?: return
        if (!state.status.supportsActiveTracking()) return
        if (!message.contains("hiệu lực") && !message.contains("session", ignoreCase = true)) return
        // Only the location-rejection marker qualifies. A server-side grant
        // rotation is a different, deliberate event: it stays an explicit user
        // action and must never auto-recover from here.
        if (!message.startsWith("Location session rejected")) return
        trackingRejectionRepairAttempted = true
        beginRecovery(recoveryAttempts)
    }


    val sessionEnded: StateFlow<Boolean> = _sessionEnded.asStateFlow()

    /**
     * Server-owned current offer as last answered by the offer surface.
     * Started as [DriverHomeOfferUiState.Unavailable]: Home never claims an
     * absence before a query proves it.
     */
    private val _offer = MutableStateFlow<DriverHomeOfferUiState>(DriverHomeOfferUiState.Unavailable)

    /**
     * Reservation → Trip references confirmed by the server for this session.
     * Used only when the Driver state has a reservation but its Trip projection
     * has not arrived yet, so Home can still open the trip the Driver accepted.
     * Bounded and cleared with the session; never persisted or invented.
     */
    private val _reservationTripHints = MutableStateFlow<Map<String, String>>(emptyMap())

    /**
     * One-shot navigation request for a newly discovered offer identity.
     * A poll, a recomposition or a foreground return re-emits nothing while the
     * identity is unchanged (see [navigatedOfferIdentities]).
     */
    private val _offerNavigation = MutableStateFlow<DriverHomeOfferNavigation?>(null)
    val offerNavigation: StateFlow<DriverHomeOfferNavigation?> = _offerNavigation.asStateFlow()

    /** Offer identities already surfaced to the screen; bounded by offers per session. */
    private val navigatedOfferIdentities = mutableSetOf<String>()

    /** Single-flight guard: a second discovery request is dropped, never queued. */
    private val offerQueryLock = Mutex()

    /**
     * Local generation invalidating stale Driver-state reads (D-W07-05).
     *
     * Incremented ONLY when an accepted GoOnline/GoOffline mutation ATTEMPT begins —
     * never on queries or on mutation completion. A read captures this value before its
     * repository call and may apply its result only when the value is unchanged, so reads
     * older than a later attempt (including failed attempts) are always discarded.
     * Main-thread ViewModel entries mutate this synchronously before suspension.
     * This subsumes the earlier W05 fetch-generation fence (which bumped only on
     * mutation success): invalidation at attempt start is strictly earlier and covers
     * failed attempts as well, so no separate success-only generation is retained.
     */
    private var authorityEpoch: Long = 0
    private var endingSession = false
    private var logoutInProgress = false

    /**
     * Latest-wins sequence for concurrent Driver-state reads (W05 F-03, unified with
     * D-W07-05 by leader repair).
     *
     * Every issued read (init, manual Refresh, non-coalesced foreground resume) takes
     * the next sequence value; only the newest issued sequence may apply its result.
     * Manual Refresh always issues a new read while no authority mutation is in
     * flight, so rapid taps converge on the latest tap (F-03); stale completions and
     * stale failures are discarded. This replaces
     * D-W07's draft single-flight-ignore, which dropped overlapping manual Refresh
     * calls and regressed F-03. Foreground auto-resume still coalesces with an
     * in-flight read (see [activeQueries]) because a resume storm adds no information
     * beyond the already-running query; no W05 oracle covers foreground entry.
     */
    private var readSequence = 0L
    private var latestIssuedSequence = 0L

    /**
     * Currently running Driver-state read jobs. Used ONLY to coalesce system-driven
     * foreground resumes with an already-running query (non-empty set ⇒ resume adds
     * no new query). Manual Refresh never consults this set and always issues its own
     * sequence-fenced read (W05 F-03 latest-wins).
     *
     * A mutation attempt cancels and untracks every job in this set (best-effort
     * drain): cooperative reads abort, and non-cooperative reads that still produce
     * a late result are discarded by [authorityEpoch]/sequence mismatch. Cancellation
     * is therefore cleanup/drain only — never authority — but it IS load-bearing:
     * without it, a swallowed late result lingers in test fakes (and conceivably in
     * real transports) and poisons the next legitimately-issued query (D-W07 S1-11).
     */
    private val activeQueries = mutableSetOf<Job>()
    private var removeInvalidationListener: (() -> Unit)? = null

    private val backendReachabilityFlow = combine(
        _isBackendAvailable,
        _backendStatusText,
        _backendNotice
    ) { isAvail, statusText, notice ->
        Triple(isAvail, statusText, notice)
    }

    private val mutationFlow = combine(
        _isMutatingState,
        _isReconciling,
        _isMutationOutcomeUnconfirmed,
        _isDriverStateStale,
        _errorMessage
    ) { isMutating, isReconciling, isUnconfirmed, isStale, err ->
        MutationSlice(isMutating, isReconciling, isUnconfirmed, isStale, err)
    }

    private val guardFlow = combine(
        _mutationAuthorityRequirement,
        _hasStatusCheckCompleted
    ) { requirement, checked ->
        GuardSlice(
            isSessionActionRequired = requirement == MutationAuthorityRequirement.REAUTHENTICATION,
            isAccountPermissionRequired = requirement == MutationAuthorityRequirement.PERMISSION,
            hasStatusCheckCompleted = checked
        )
    }

    private val stateSliceFlow = combine(
        _driverState,
        backendReachabilityFlow,
        mutationFlow,
        guardFlow,
        combine(_earnings, _driverProfile, _rating) { earnings, profile, rating ->
            Triple(earnings, profile, rating)
        }
    ) { dState, (isAvail, statusText, notice), mutation, guard, (earnings, profile, rating) ->
        StateSlice(
            driverState = dState,
            isBackendAvailable = isAvail,
            backendStatusText = statusText,
            backendNotice = notice,
            isMutating = mutation.isMutating,
            isReconciling = mutation.isReconciling,
            isMutationOutcomeUnconfirmed = mutation.isMutationOutcomeUnconfirmed,
            isDriverStateStale = mutation.isDriverStateStale,
            errorMessage = mutation.errorMessage,
            isSessionActionRequired = guard.isSessionActionRequired,
            isAccountPermissionRequired = guard.isAccountPermissionRequired,
            hasStatusCheckCompleted = guard.hasStatusCheckCompleted,
            earnings = earnings,
            rating = rating,
            displayName = profile?.displayName,
            vehiclePlate = profile?.vehiclePlate,
            ratingAverage = profile?.ratingAverage,
            ratingCount = profile?.ratingCount
        )
    }

    /**
     * [StateSlice] plus the raw offer query result. The offer is projected
     * through the same eligibility rule the discovery loop uses
     * ([DriverHomeUiState.Content.canDiscoverOffers]) so a Driver who becomes
     * OFFLINE/ON_TRIP stops advertising an offer immediately, without waiting
     * for the next poll to fail.
     */
    private val stateWithOfferSliceFlow = combine(
        stateSliceFlow,
        _offer,
        _reservationTripHints
    ) { slice, offer, hints ->
        Triple(slice, offer, hints)
    }

    val uiState: StateFlow<DriverHomeUiState> = combine(
        stateWithOfferSliceFlow,
        permissionCoordinator.permissionState,
        _locationServiceState,
        trackingCoordinator.trackingState,
        combine(trackingCoordinator.lastSample, driverLocationUploader.uploadState) { sample, upload ->
            sample to upload
        }
    ) { offerSlice, permState, locSvcState, trackState, (sample, upload) ->
        val slice = offerSlice.first
        val offer = offerSlice.second
        val hints = offerSlice.third
        DriverHomeUiState.Content(
            driverState = slice.driverState,
            isBackendAvailable = slice.isBackendAvailable,
            backendStatusText = slice.backendStatusText,
            backendNotice = slice.backendNotice,
            permissionState = permState,
            locationServiceState = locSvcState,
            trackingState = trackState,
            lastSample = sample,
            uploadState = upload,
            isMutatingState = slice.isMutating,
            isReconciling = slice.isReconciling,
            isMutationOutcomeUnconfirmed = slice.isMutationOutcomeUnconfirmed,
            isDriverStateStale = slice.isDriverStateStale,
            isSessionActionRequired = slice.isSessionActionRequired,
            isAccountPermissionRequired = slice.isAccountPermissionRequired,
            hasStatusCheckCompleted = slice.hasStatusCheckCompleted,
            errorMessage = slice.errorMessage,
            displayName = slice.displayName,
            vehiclePlate = slice.vehiclePlate,
            earnings = slice.earnings,
            rating = slice.rating,
            activeTripId = driverHomeActiveTripId(slice.driverState, hints),
            ratingAverage = slice.ratingAverage,
            ratingCount = slice.ratingCount,
            offer = if (
                driverHomeCanDiscoverOffers(
                    driverState = slice.driverState,
                    isBackendAvailable = slice.isBackendAvailable,
                    isSessionActionRequired = slice.isSessionActionRequired
                )
            ) {
                offer
            } else {
                DriverHomeOfferUiState.Unavailable
            }
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = DriverHomeUiState.Content()
    )

    init {
        removeInvalidationListener = sessionGrants?.addInvalidationListener { owner ->
            if (owner != null && _driverState.value?.driverId == owner) {
                endingSession = true
                authorityEpoch++
                activeQueries.toList().forEach { it.cancel() }
                activeQueries.clear()
                trackingCoordinator.stopTracking()
                driverLocationUploader.clearSamples()
                _driverState.value = null
                _isBackendAvailable.value = false
                sessionGrantBound = false
                sessionBootstrapAttempted = false
                sessionRotationDetected = false
                resumeOnlineAfterRecovery = false
                _backendStatusText.value = "Dispatch status unavailable"
                _backendNotice.value =
                    "Driver dispatch service is disconnected. Background matching is currently unavailable."
                _isReconciling.value = false
                _isMutationOutcomeUnconfirmed.value = false
                _isDriverStateStale.value = false
                _mutationAuthorityRequirement.value = MutationAuthorityRequirement.NONE
                _hasStatusCheckCompleted.value = true
                conflictMessageActive = false
                _errorMessage.value = null
                earningsGeneration++
                earningsRequestInFlight = false
                earningsRefreshPending = false
                inFlightEarningsPeriod = null
                _earnings.value = DriverEarningsUiState.Unavailable
                _rating.value = DriverRatingUiState.Loading
                ratingRequested = false
                ratingGeneration++
                _driverProfile.value = null
                driverProfileRequested = false
                _offer.value = DriverHomeOfferUiState.Unavailable
                _offerNavigation.value = null
                navigatedOfferIdentities.clear()
                _reservationTripHints.value = emptyMap()
            }
        }
        requestDriverStateRefresh()
        loadEarnings()
        loadRatingSummary()
    }

    /**
     * Foreground reconciliation entry (D-W07-05 Home scope).
     * Called on genuine Home RESUME / navigation re-entry. Read-only refetch request;
     * coalesced with an already-running query (resume storms add no information) and
     * guarded by the mutation lock. Never invents state. Manual Refresh always issues
     * its own fenced read (W05 F-03) and is unaffected by this coalescing.
     *
     * It is also the Driver's earnings-refresh boundary: a trip completed — and, for
     * cash, collected — on the trip destination mutates the Trip-owned projection, so
     * the summary has to be re-read when Home becomes visible again. Without that
     * boundary the Overview card kept the amount captured at process start until the
     * app restarted. See [refreshEarningsOnForeground]; this reuses the projection's
     * single read path, it adds no second earnings source and no polling loop.
     *
     * [refreshEarnings] is false for the one caller that is not a Driver surface: the
     * Account tab polls this entry every 30 s for status only and renders no earnings,
     * so a projection read there would be work nothing consumes.
     */
    fun onForegroundResumed(refreshEarnings: Boolean = true) {
        requestDriverStateRefresh(fromForeground = true)
        if (refreshEarnings) {
            refreshEarningsOnForeground()
            loadRatingSummary(force = true)
        }
    }

    /**
     * Foreground-background entry (Home scope).
     *
     * Leaving the foreground withdraws the offer indication, so a later resume can
     * never present a pre-background value as current: the discovery loop's
     * immediate fresh query re-confirms it. Withdrawing here (rather than on
     * resume) races with nothing, because the loop is cancelled below
     * `Lifecycle.STARTED` and restarts only after this point. The consumed
     * identity is retained, so the same offer never navigates twice.
     */
    fun onForegroundStopped() {
        _offer.value = DriverHomeOfferUiState.Unavailable
    }

    /**
     * One foreground offer-discovery attempt (Driver Home scope).
     *
     * The screen drives this from the existing `AutoRefreshEffect` polling loop
     * while [DriverHomeUiState.Content.canDiscoverOffers] holds, so an online
     * Driver who stays on Home discovers a server-created offer without any
     * manual refresh. Contract:
     * - Ineligible (OFFLINE, ON_TRIP, backend down, re-auth fence) or no offer
     *   surface wired: no query is issued and the indication is withdrawn.
     * - Single-flight: a request that overlaps an in-flight one is dropped, never
     *   queued, so two offer queries can never race.
     * - Only a server `CURRENT` reply becomes [DriverHomeOfferUiState.Incoming].
     *   `NONE` and `EXPIRED` clear it. Nothing local expires, accepts or rejects.
     * - A failed query withdraws the indication (never cached presence) and is
     *   rethrown so the caller's backoff reacts to the failure.
     */
    suspend fun refreshOfferPresence() {
        val content = uiState.value as? DriverHomeUiState.Content
        val repository = driverOfferRepository
        if (repository == null || content == null || !content.canDiscoverOffers) {
            _offer.value = DriverHomeOfferUiState.Unavailable
            return
        }
        if (!offerQueryLock.tryLock()) return
        try {
            val authority = offerAuthority
            if (authority != null) {
                val result = authority.currentOffer()
                val query = result.getOrNull()
                if (query == null) {
                    withdrawOffer()
                    throw result.exceptionOrNull()
                        ?: IllegalStateException("Current offer query failed.")
                }
                applyOfferQuery(query)
            } else {
                // Presence-only port: the repository cannot supply reservation
                // identity or the server deadline, so those stay null and the UI
                // shows them as unavailable instead of inventing them.
                val result = repository.getCurrentOffer()
                val reference = result.getOrNull()
                when {
                    result.isFailure -> {
                        withdrawOffer()
                        throw result.exceptionOrNull()
                            ?: IllegalStateException("Current offer query failed.")
                    }
                    reference == null -> _offer.value = DriverHomeOfferUiState.None
                    else -> publishOffer(
                        DriverHomeOfferUiState.Incoming(
                            tripId = reference.tripId,
                            reservationId = null,
                            matchingRound = null,
                            expiresAt = null
                        )
                    )
                }
            }
        } finally {
            offerQueryLock.unlock()
        }
    }

    /**
     * Acknowledges a one-shot offer navigation. Safe to call repeatedly and for
     * an already-cleared request; the identity stays consumed, so the same offer
     * is never pushed into the offer destination twice.
     */
    fun onOfferNavigationHandled(navigation: DriverHomeOfferNavigation) {
        if (_offerNavigation.value == navigation) _offerNavigation.value = null
    }

    private fun applyOfferQuery(query: DriverOfferQuery) {
        when (query) {
            is DriverOfferQuery.Current -> publishOffer(
                DriverHomeOfferUiState.Incoming(
                    tripId = query.offer.context.tripId,
                    reservationId = query.offer.context.reservationId,
                    matchingRound = query.offer.context.matchingRound,
                    expiresAt = query.offer.expiresAt
                )
            )
            // Three distinct server outcomes stay three distinct states: an
            // expired window clears the banner without ever claiming that no
            // offer was coming.
            DriverOfferQuery.Expired -> _offer.value = DriverHomeOfferUiState.Expired
            DriverOfferQuery.None -> _offer.value = DriverHomeOfferUiState.None
        }
    }

    private fun publishOffer(offer: DriverHomeOfferUiState.Incoming) {
        rememberReservationTripHint(offer.reservationId, offer.tripId)
        _offer.value = offer
        if (navigatedOfferIdentities.add(offer.identityKey)) {
            _offerNavigation.value = DriverHomeOfferNavigation(offer.identityKey)
        }
    }

    /**
     * Remembers a server-confirmed reservation → Trip reference. A later
     * Driver-state read can carry the reservation before its Trip projection,
     * so the accepted trip stays reachable without waiting for a retry.
     */
    private fun rememberReservationTripHint(reservationId: String?, tripId: String?) {
        val reservation = reservationId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val trip = tripId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val current = _reservationTripHints.value
        if (current[reservation] == trip) return
        val next = LinkedHashMap(current)
        next[reservation] = trip
        while (next.size > 8) {
            next.remove(next.keys.first())
        }
        _reservationTripHints.value = next
    }

    /**
     * A failed or ineligible query withdraws the indication. Home never shows a
     * banner that the latest successful query did not confirm, so a backgrounded
     * or disconnected Driver cannot keep an offer on screen as if it were live.
     */
    private fun withdrawOffer() {
        _offer.value = DriverHomeOfferUiState.Unavailable
    }

    fun onAction(action: DriverHomeUiAction) {
        if (endingSession && action !is DriverHomeUiAction.EndSession) return
        when (action) {
            is DriverHomeUiAction.Refresh -> {
                _errorMessage.value = null
                conflictMessageActive = false
                // A manual refresh is the only way to retry a profile read that
                // failed or resolved "no profile"; it stays one-shot otherwise.
                if (_driverProfile.value == null) driverProfileRequested = false
                requestDriverStateRefresh()
                loadEarnings()
                loadRatingSummary(force = true)
                loadEarningsTrips()
            }
            is DriverHomeUiAction.RefreshEarnings -> loadEarnings(action.days)
            is DriverHomeUiAction.RefreshEarningsTrips -> loadEarningsTrips()
            is DriverHomeUiAction.RetryEarningsTrips -> loadEarningsTrips()
            is DriverHomeUiAction.LoadMoreEarningsTrips -> loadMoreEarningsTrips()
            is DriverHomeUiAction.RetryLoadMoreEarningsTrips -> loadMoreEarningsTrips(retry = true)
            is DriverHomeUiAction.DismissError -> {
                _errorMessage.value = null
                conflictMessageActive = false
            }
            is DriverHomeUiAction.GoOnline -> goOnline()
            is DriverHomeUiAction.GoOffline -> goOffline()
            is DriverHomeUiAction.RecoverSession -> {
                _errorMessage.value = null
                conflictMessageActive = false
                // User-initiated: this is the only control allowed to force a real takeover.
                beginRecovery(recoveryAttempts, explicitRecovery = true)
            }
            is DriverHomeUiAction.EndSession -> endSession()
            is DriverHomeUiAction.UpdatePermissionResult -> {
                permissionCoordinator.onPermissionResult(
                    coarseGranted = action.coarseGranted,
                    fineGranted = action.fineGranted,
                    shouldShowRationale = action.shouldShowRationale
                )
                onTrackingPrerequisitesChanged()
            }
            is DriverHomeUiAction.SyncPermissionState -> {
                // P1 production sync: resume/settings-return re-observation of
                // the real OS state. Uses checkPermission (not
                // onPermissionResult) so a fresh install that never prompted
                // stays NotDetermined instead of being misread as
                // PermanentlyDenied.
                permissionCoordinator.checkPermission(
                    hasCoarse = action.coarseGranted,
                    hasFine = action.fineGranted,
                    shouldShowRationale = action.shouldShowRationale
                )
                onTrackingPrerequisitesChanged()
            }
            is DriverHomeUiAction.UpdateLocationServiceState -> {
                _locationServiceState.value = if (action.isEnabled) {
                    LocationServiceState.Enabled
                } else {
                    LocationServiceState.Disabled
                }
                onTrackingPrerequisitesChanged()
            }
            is DriverHomeUiAction.RequestPermission -> {
                permissionCoordinator.markRequestInitiated()
            }
            is DriverHomeUiAction.OpenSettings,
            is DriverHomeUiAction.EnableLocationServices -> Unit
            is DriverHomeUiAction.RefreshLocation -> refreshLastKnownLocation()
        }
    }

    /**
     * Single shared Driver-state read entry for init, manual Refresh and foreground resume.
     *
     * Rules (leader-unified W05 F-03 + D-W07-05):
     * - No new query while [_isMutatingState] is true (authority intent in flight).
     * - Foreground auto-resume coalesces with an already-running query (resume storms
     *   add no information); manual Refresh always issues (the mutation guard above
     *   applies first) so rapid taps converge on the latest tap (F-03 latest-wins).
     * - Captures [authorityEpoch] and a read sequence before the repository call; a
     *   result (success or failure) applies only when the captured epoch still matches,
     *   the sequence is still the newest issued, and no mutation is active.
     *   Stale results are discarded completely, including stale failures (which must not
     *   downgrade newer presentation to backend-unavailable).
     */
    private fun requestDriverStateRefresh(
        fromForeground: Boolean = false,
        reconciliation: ReconciliationReason? = null
    ): Boolean {
        if (_isMutatingState.value || endingSession) return false
        if (fromForeground && activeQueries.isNotEmpty()) return false
        val capturedEpoch = authorityEpoch
        val mySequence = ++readSequence
        latestIssuedSequence = mySequence
        // Lazy start + register-then-start: under Main.immediate a repository result
        // that completes without suspending would otherwise finish the coroutine
        // before activeQueries.add(job), leaving a dead job tracked indefinitely and
        // silently coalescing every future foreground resume away (W7-S1-16).
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                driverRepository.getDriverState().fold(
                    onSuccess = { state ->
                        if (capturedEpoch != authorityEpoch || mySequence != latestIssuedSequence || _isMutatingState.value) return@fold
                        val wasOutcomeUnconfirmed = _isMutationOutcomeUnconfirmed.value
                        val hadAuthorityRequirement = _mutationAuthorityRequirement.value != MutationAuthorityRequirement.NONE
                        val hadConflictNotice = conflictMessageActive
                        _driverState.value = state
                        rememberReservationTripHint(
                            reservationId = state.currentReservationId,
                            tripId = state.currentTripId
                        )
                        if (state.status == DriverStatus.OFFLINE) {
                            val tracking = trackingCoordinator.trackingState.value
                            if (tracking is TrackingState.Running || tracking is TrackingState.Starting) {
                                trackingCoordinator.stopTracking()
                            }
                        }
                        _isBackendAvailable.value = true
                        _backendStatusText.value = when (state.status) {
                            DriverStatus.OFFLINE -> "Dispatch Connected — Offline"
                            DriverStatus.AVAILABLE -> "Dispatch Connected — Available"
                            DriverStatus.RESERVED -> "Dispatch Connected — Reserved"
                            DriverStatus.ON_TRIP -> "Dispatch Connected — On Trip"
                        }
                        _backendNotice.value = null
                        // Any current canonical read resolves an earlier unknown
                        // mutation outcome. This does not claim the original command
                        // succeeded; it only establishes the server's current state.
                        _isReconciling.value = false
                        _isMutationOutcomeUnconfirmed.value = false
                        _isDriverStateStale.value = false
                        _hasStatusCheckCompleted.value = true
                        // A successful canonical read is the only evidence that
                        // authorization/account permission is usable again. The
                        // action fence is dropped only after that proof arrives.
                        _mutationAuthorityRequirement.value = MutationAuthorityRequirement.NONE
                        if (hadAuthorityRequirement) {
                            _errorMessage.value = null
                            conflictMessageActive = false
                            _backendNotice.value = "Dispatch access restored. Current status confirmed with the server."
                        } else if (wasOutcomeUnconfirmed || reconciliation == ReconciliationReason.UNCONFIRMED_MUTATION) {
                            _errorMessage.value = null
                            _backendNotice.value = "Current dispatch status confirmed with the server."
                        }
                        if (hadConflictNotice) {
                            _errorMessage.value = null
                            conflictMessageActive = false
                            if (!hadAuthorityRequirement) {
                                _backendNotice.value = "Current dispatch status confirmed with the server."
                            }
                        }
                        val rotated = detectRotatedGrant(state)
                        if (endingSession || capturedEpoch != authorityEpoch || mySequence != latestIssuedSequence) return@fold
                        when (rotated) {
                            true -> onGrantRotationDetected()
                            false -> {
                                maybeResumeTracking(state, capturedEpoch, mySequence)
                                maybeBootstrapSessionGrant(state)
                                // A location session the backend refused stays
                                // locked behind recovery. Re-attempt the repair on
                                // every successful state read, because the first
                                // attempt can be blocked by an in-flight read.
                                (trackingCoordinator.trackingState.value as? TrackingState.RecoveryRequired)
                                    ?.let { maybeRepairRejectedTracking(it.reason) }
                                loadDriverProfileOnce()
                            }
                        }
                    },
                    onFailure = { error ->
                        if (capturedEpoch != authorityEpoch || mySequence != latestIssuedSequence || _isMutatingState.value) return@fold
                        _isReconciling.value = false
                        _hasStatusCheckCompleted.value = true
                        val appError = (error as? AppErrorException)?.error
                        val authorityError = appError?.takeIf { requiresAuthorityAction(it) }
                        val hasKnownState = _driverState.value != null
                        if (_isMutationOutcomeUnconfirmed.value) {
                            _isBackendAvailable.value = serverAnswered(error)
                            if (authorityError != null) {
                                applyAuthorityRequirement(authorityError)
                                _backendStatusText.value = unconfirmedAuthorityStatus(authorityError)
                                _backendNotice.value = unconfirmedAuthorityNotice(authorityError)
                                _errorMessage.value = unconfirmedAuthorityMessage(authorityError)
                                conflictMessageActive = false
                            } else {
                                _backendStatusText.value = "Dispatch status unconfirmed"
                                _backendNotice.value =
                                    "Your last dispatch update may not have reached the server. Tap Refresh to check again."
                                _errorMessage.value =
                                    "Status unconfirmed. Tap Refresh to check your current dispatch state."
                            }
                            return@fold
                        }
                        if (reconciliation == ReconciliationReason.CONFLICT) {
                            // A conflict proved the retained snapshot stale even
                            // when the refresh itself could not complete.
                            _isDriverStateStale.value = true
                            _isBackendAvailable.value = serverAnswered(error)
                            if (authorityError != null) {
                                applyAuthorityRequirement(authorityError)
                                _backendStatusText.value = staleAuthorityStatus(authorityError)
                                _backendNotice.value = staleAuthorityNotice(authorityError)
                                _errorMessage.value = staleAuthorityMessage(authorityError)
                                conflictMessageActive = false
                            } else {
                                _backendStatusText.value = "Dispatch status refresh failed"
                                _backendNotice.value =
                                    "The server reported a conflict, but the latest status could not be loaded. Tap Refresh."
                            }
                            return@fold
                        }
                        if (authorityError != null) {
                            applyAuthorityRequirement(authorityError)
                            if (hasKnownState) _isDriverStateStale.value = true
                            // A 401/403 is a server answer, not a transport
                            // disconnection. Keep the actionable auth/permission
                            // guidance instead of an unreachable claim.
                            _isBackendAvailable.value = true
                            _backendStatusText.value = readAuthorityStatus(authorityError)
                            _backendNotice.value = readAuthorityNotice(authorityError)
                            _errorMessage.value = readAuthorityMessage(authorityError)
                            conflictMessageActive = false
                            return@fold
                        }
                        if (serverAnswered(error)) {
                            // Typed server rejection after a retry: the server is
                            // reachable, so never label it as an unreachable network.
                            _isBackendAvailable.value = true
                            if (hasKnownState) _isDriverStateStale.value = true
                            _backendStatusText.value = "Dispatch status refresh failed"
                            _backendNotice.value = if (hasKnownState) {
                                "Dispatch status could not be refreshed. Showing last known state. Tap Refresh to try again."
                            } else {
                                "Dispatch status could not be loaded. Tap Refresh to try again."
                            }
                            return@fold
                        }
                        _isBackendAvailable.value = false
                        _backendStatusText.value = "Dispatch status unavailable"
                        if (hasKnownState) {
                            // Reachability and currency are independent proofs:
                            // a failed read leaves retained state last-known only.
                            _isDriverStateStale.value = true
                            _backendNotice.value = "Dispatch service unreachable. Showing last known state."
                        } else {
                            _backendNotice.value = "Driver dispatch service is disconnected. Background matching is currently unavailable."
                        }
                    }
                )
            } finally {
                activeQueries.remove(coroutineContext[Job])
            }
        }
        activeQueries.add(job)
        job.start()
        return true
    }


    /**
     * One profile read after the first authenticated Driver-state success.
     *
     * `Result.success(null)` (404 DRIVER_PROFILE_NOT_FOUND) and any failed read
     * both leave the profile null, so the header renders neutral copy instead
     * of inventing identity. A response that belongs to a different Driver than
     * the current authoritative state is discarded. A manual Refresh may retry
     * when no profile is loaded; nothing polls.
     */
    private fun loadDriverProfileOnce() {
        if (driverProfileRequested || endingSession) return
        driverProfileRequested = true
        viewModelScope.launch {
            try {
                val profile = driverRepository.getProfile().getOrNull()
                if (endingSession) return@launch
                val currentDriverId = _driverState.value?.driverId
                if (profile != null && currentDriverId != profile.driverId) return@launch
                _driverProfile.value = profile
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep the honest fallback; never synthesize a name or plate.
            }
        }
    }

    /**
     * Trip-owned gross earnings read. A repository that does not implement
     * [DriverEarningsRepository] (fixtures/legacy) keeps [Unavailable]; a
     * backend 404 also resolves to Unavailable instead of a false zero income.
     *
     * Same-period reads share one request at a time. A foreground return during
     * that request queues one fresh read because the server may already have
     * returned a summary from before a trip changed. A different period
     * supersedes the current generation and its queued refresh.
     *
     * [silent] keeps an already-published [Loaded] snapshot on screen while the
     * refresh is in flight, so returning to Home does not replace a served amount
     * with a spinner. Nothing is invented: the next result still replaces the
     * snapshot, including when it fails.
     */
    private fun loadEarnings(days: Int = earningsPeriodDays, silent: Boolean = false) {
        val repository = driverRepository as? DriverEarningsRepository ?: run {
            _earnings.value = DriverEarningsUiState.Unavailable
            return
        }
        if (endingSession) return
        val period = days.coerceIn(1, 365)
        if (earningsRequestInFlight && inFlightEarningsPeriod == period) return
        val generation = ++earningsGeneration
        earningsRefreshPending = false
        earningsRequestInFlight = true
        inFlightEarningsPeriod = period
        earningsPeriodDays = period
        if (!silent || _earnings.value !is DriverEarningsUiState.Loaded) {
            _earnings.value = DriverEarningsUiState.Loading
        }
        viewModelScope.launch {
            try {
                val summary = repository.getEarningsSummary(period)
                val daily = repository.getDailyEarnings(period)
                if (generation != earningsGeneration || endingSession) return@launch
                val failure = summary.exceptionOrNull() ?: daily.exceptionOrNull()
                _earnings.value = when {
                    failure is UnsupportedOperationException -> DriverEarningsUiState.Unavailable
                    failure != null -> DriverEarningsUiState.Error(
                        failure.message ?: "Không tải được thu nhập."
                    )
                    else -> DriverEarningsUiState.Loaded(
                        summary = summary.getOrThrow(),
                        daily = daily.getOrThrow(),
                        periodDays = period
                    )
                }
            } catch (cancelled: CancellationException) {
                if (generation == earningsGeneration) earningsRefreshPending = false
                throw cancelled
            } catch (error: Exception) {
                if (generation == earningsGeneration && !endingSession) {
                    _earnings.value = DriverEarningsUiState.Error(
                        error.message ?: "Không tải được thu nhập."
                    )
                }
            } finally {
                if (generation == earningsGeneration) {
                    earningsRequestInFlight = false
                    inFlightEarningsPeriod = null
                    if (earningsRefreshPending) {
                        earningsRefreshPending = false
                        refreshEarningsOnForeground()
                    }
                }
            }
        }
    }

    /**
     * Trip-owned rating aggregate. A failed or unsupported read stays
     * [DriverRatingUiState.Unavailable]; no score is ever synthesized. A zero
     * count is a Loaded fact and renders "Chưa có đánh giá".
     */
    private fun loadRatingSummary(force: Boolean = false) {
        if (endingSession) return
        if (ratingRequested && !force) return
        ratingRequested = true
        val generation = ++ratingGeneration
        viewModelScope.launch {
            try {
                val result = driverRepository.getRatingSummary()
                if (generation != ratingGeneration || endingSession) return@launch
                _rating.value = result.fold(
                    onSuccess = { DriverRatingUiState.Loaded(it) },
                    onFailure = { DriverRatingUiState.Unavailable }
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (generation == ratingGeneration && !endingSession) {
                    _rating.value = DriverRatingUiState.Unavailable
                }
            }
        }
    }

    /**
     * Re-reads the Trip-owned projection when Home becomes visible again.
     *
     * A trip is completed — and, for cash, collected — on the trip destination,
     * which owns a separate ViewModel instance and shares no invalidation channel
     * with this screen. Without this boundary the Overview card kept the amount
     * captured at process start until the app restarted, and the Income tab (whose
     * own read is current) disagreed with it. This reuses the single projection
     * read path: no second earnings source, no additional polling loop and no
     * client-side recomputation.
     *
     * [DriverEarningsUiState.Unavailable] is left alone because it means the backend
     * does not expose the projection at all; a resume retry would only repeat a known
     * absence. A failed refresh still surfaces [DriverEarningsUiState.Error], so a
     * stale amount is never presented as current.
     *
     * The same boundary re-reads the Trip-owned rating aggregate, so a
     * completed+rated Trip updates the income chip/card count.
     */
    private fun refreshEarningsOnForeground() {
        if (endingSession) return
        if (_earnings.value is DriverEarningsUiState.Unavailable) return
        if (earningsRequestInFlight) {
            earningsRefreshPending = true
            return
        }
        loadEarnings(days = earningsPeriodDays, silent = true)
    }

    /**
     * Per-trip earnings history first page. Same honest rules
     * as [loadEarnings]: an absent capability or a backend 404 keeps
     * [DriverEarningsTripsUiState.Unavailable]; no row is ever invented.
     */
    private fun loadEarningsTrips() {
        val repository = driverRepository as? DriverEarningsRepository ?: run {
            _earningsTrips.value = DriverEarningsTripsUiState.Unavailable
            return
        }
        if (endingSession || earningsTripsAppendInFlight) return
        val generation = ++earningsTripsGeneration
        _earningsTrips.value = DriverEarningsTripsUiState.Loading
        viewModelScope.launch {
            try {
                val result = repository.getEarningsTrips(limit = 20, cursor = null)
                if (generation != earningsTripsGeneration || endingSession) return@launch
                _earningsTrips.value = when (val failure = result.exceptionOrNull()) {
                    null -> DriverEarningsTripsUiState.Loaded(
                        items = result.getOrThrow().items,
                        nextCursor = result.getOrThrow().nextCursor
                    )
                    is UnsupportedOperationException -> DriverEarningsTripsUiState.Unavailable
                    else -> DriverEarningsTripsUiState.Error(
                        failure.message ?: "Không tải được lịch sử thu nhập theo chuyến."
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (generation == earningsTripsGeneration && !endingSession) {
                    _earningsTrips.value = DriverEarningsTripsUiState.Error(
                        error.message ?: "Không tải được lịch sử thu nhập theo chuyến."
                    )
                }
            }
        }
    }

    /**
     * Keyset append of the next per-trip page. The loaded rows stay on
     * screen while appending and on a failed append (typed retry), so the
     * list never flashes empty or loses pages mid-scroll.
     */
    private fun loadMoreEarningsTrips(retry: Boolean = false) {
        val repository = driverRepository as? DriverEarningsRepository ?: return
        val current = _earningsTrips.value as? DriverEarningsTripsUiState.Loaded ?: return
        if (endingSession || earningsTripsAppendInFlight) return
        val cursor = current.nextCursor ?: return
        earningsTripsAppendInFlight = true
        _earningsTrips.value = current.copy(isLoadingMore = true, loadMoreError = null)
        viewModelScope.launch {
            try {
                val result = repository.getEarningsTrips(limit = 20, cursor = cursor)
                val latest = _earningsTrips.value as? DriverEarningsTripsUiState.Loaded
                if (latest != null) {
                    _earningsTrips.value = when (val failure = result.exceptionOrNull()) {
                        null -> {
                            val page = result.getOrThrow()
                            DriverEarningsTripsUiState.Loaded(
                                items = latest.items + page.items,
                                nextCursor = page.nextCursor
                            )
                        }
                        is UnsupportedOperationException -> latest.copy(
                            isLoadingMore = false,
                            nextCursor = null
                        )
                        else -> latest.copy(
                            isLoadingMore = false,
                            loadMoreError = failure.message
                                ?: "Không tải thêm được thu nhập theo chuyến."
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val latest = _earningsTrips.value as? DriverEarningsTripsUiState.Loaded
                if (latest != null) {
                    _earningsTrips.value = latest.copy(
                        isLoadingMore = false,
                        loadMoreError = error.message ?: "Không tải thêm được thu nhập theo chuyến."
                    )
                }
            } finally {
                earningsTripsAppendInFlight = false
            }
        }
    }

    private fun beginRecovery(attempts: Int, thenGoOnline: Boolean = false, explicitRecovery: Boolean = false) {
        if (_isMutatingState.value || _isReconciling.value ||
            _isMutationOutcomeUnconfirmed.value || _isDriverStateStale.value ||
            endingSession) return
        resumeOnlineAfterRecovery = thenGoOnline
        sessionBootstrapAttempted = true
        authorityEpoch++
        activeQueries.toList().forEach { it.cancel() }
        activeQueries.clear()
        _isMutatingState.value = true
        _errorMessage.value = null
        // Explicit takeover retires the prior grant; old collectors must stop before adoption.
        trackingCoordinator.stopTracking()
        val recoveryEpoch = authorityEpoch
        viewModelScope.launch {
            var resumeOnline = false
            try {
                // Adoption is the only recovery step that advances the durable
                // lifecycle generation, so remember the grant this attempt
                // starts from: a changed epoch on success is exactly the case
                // where a collector alive right now was fenced.
                val epochBeforeRecovery = runCatching { sessionGrants?.persistedSessionEpoch() }.getOrNull()
                var attempt = 1
                // The explicit "Recover Driver session" control must reach the server even when
                // the persisted epoch already matches: rotation is the only sanctioned re-base of
                // a lifecycle sequence fence written by a previous build. Automatic bootstrap and
                // ensure paths keep the idempotent short-circuit (explicitRecovery stays false).
                var outcome = driverRepository.recoverSession(force = explicitRecovery)
                while (!endingSession && recoveryEpoch == authorityEpoch && outcome.isFailure && attempt < attempts && recoveryMayConverge(outcome.exceptionOrNull())) {
                    attempt++
                    outcome = driverRepository.recoverSession(force = explicitRecovery)
                }
                if (endingSession || recoveryEpoch != authorityEpoch) return@launch
                outcome.fold(
                    onSuccess = { state ->
                        sessionGrantBound = true
                        sessionRotationDetected = false
                        _driverState.value = state
                        rememberReservationTripHint(
                            reservationId = state.currentReservationId,
                            tripId = state.currentTripId
                        )
                        _isBackendAvailable.value = true
                        _backendStatusText.value = "Dispatch Connected — ${state.status.name}"
                        _backendNotice.value = "Driver session recovered. Tracking can resume when location requirements are met."
                        _hasStatusCheckCompleted.value = true
                        _mutationAuthorityRequirement.value = MutationAuthorityRequirement.NONE
                        conflictMessageActive = false
                        _errorMessage.value = null
                        trackingCoordinator.clearRecoveryRequired()
                        restartCaptureUnderAdoptedGrant(epochBeforeRecovery)
                        // Recovery does not grant tracking by itself: the same
                        // grant, epoch, identity and prerequisite checks as
                        // continuity resume still decide whether capture starts.
                        maybeResumeTracking(state, recoveryEpoch)
                        loadDriverProfileOnce()
                        resumeOnline = resumeOnlineAfterRecovery && state.status == DriverStatus.OFFLINE
                    },
                    onFailure = { error ->
                        val confirmed = driverRepository.getDriverState().getOrNull()
                        if (endingSession || recoveryEpoch != authorityEpoch) return@fold
                        sessionGrantBound = sessionGrants?.persistedSessionEpoch() != null
                        val authorized = confirmed != null && sessionGrants?.isCurrentGrantAuthorized(confirmed) == true
                        if (endingSession || recoveryEpoch != authorityEpoch) return@fold
                        if (authorized && confirmed != null) {
                            _driverState.value = confirmed
                            rememberReservationTripHint(
                                reservationId = confirmed.currentReservationId,
                                tripId = confirmed.currentTripId
                            )
                            _hasStatusCheckCompleted.value = true
                            _mutationAuthorityRequirement.value = MutationAuthorityRequirement.NONE
                            conflictMessageActive = false
                            _errorMessage.value = null
                            trackingCoordinator.clearRecoveryRequired()
                            restartCaptureUnderAdoptedGrant(epochBeforeRecovery)
                            maybeResumeTracking(confirmed, recoveryEpoch)
                        } else {
                            trackingCoordinator.markRecoveryRequired(
                                "Recovery not confirmed: ${error.message ?: "unknown failure"}.")
                        }
                        _errorMessage.value = driverHomeUserFacingError(error.message)
                            ?: "Không thể xác nhận phiên tài xế. Vui lòng thử lại."
                        resumeOnline = false
                    }
                )
            } finally {
                resumeOnlineAfterRecovery = false
                _isMutatingState.value = false
            }
            if (resumeOnline && !endingSession && recoveryEpoch == authorityEpoch) {
                goOnline()
            }
        }
    }


    private fun recoveryMayConverge(error: Throwable?): Boolean {
        val appError = (error as? AppErrorException)?.error
        return when (appError?.retryDirective) {
            RetryDirective.RETRY_SAME_COMMAND,
            RetryDirective.RECONCILE_EXISTING,
            RetryDirective.REFRESH_RESOURCE -> true
            else -> false
        }
    }


    private suspend fun detectRotatedGrant(state: DriverState): Boolean {
        val grants = sessionGrants ?: return false
        val persisted = grants.persistedSessionEpoch() ?: return false
        return state.sessionEpoch > 0 && state.sessionEpoch != persisted
    }


    private fun onGrantRotationDetected() {
        sessionRotationDetected = true
        if (trackingCoordinator.trackingState.value is TrackingState.RecoveryRequired) {
            // Already surfaced; a recovery may be in flight or awaited. A
            // persistent mismatch stays user-visible and retriable — no loop.
            return
        }
        trackingCoordinator.markRecoveryRequired(
            "Driver session was rotated on the server. Recovery required before tracking can resume.")
    }


    /**
     * A confirmed recovery may have durably adopted a strictly newer grant.
     * `DriverLifecycleSessionStore.adoptGrant` advances the lifecycle
     * generation for exactly that case ("Fence collectors still carrying the
     * retired grant"), and this class's session store and tracking coordinator
     * are process-wide while its own mutation flags are not: a collector armed
     * by another owner during the recovery window pins the pre-adoption
     * generation and then drops every fix silently, while TrackingState keeps
     * reporting Running. Re-arm capture so the new collector pins the adopted
     * generation.
     *
     * A recovery that confirmed the grant already adopted changed nothing, so
     * no running collector is disturbed. [DriverTrackingCoordinator.restartTracking]
     * refuses unless capture is already running, so status, grant, permission
     * and provider prerequisites stay exactly where [maybeResumeTracking] and
     * [canStartTracking] left them.
     */
    private suspend fun restartCaptureUnderAdoptedGrant(epochBeforeRecovery: Long?) {
        if (endingSession) return
        val adopted = runCatching { sessionGrants?.persistedSessionEpoch() }.getOrNull() ?: return
        if (adopted == epochBeforeRecovery) return
        trackingCoordinator.restartTracking(viewModelScope, sessionGrants?.persistedSessionId())
    }

    private suspend fun maybeResumeTracking(state: DriverState, expectedAuthorityEpoch: Long, expectedReadSequence: Long? = null) {
        val current = trackingCoordinator.trackingState.value
        if (current !is TrackingState.Stopped && current !is TrackingState.Error) return
        // An authorized Driver with an active assignment must keep sending
        // location: RESERVED and ON_TRIP are eligible states, not a reason to
        // drop capture. OFFLINE/terminal states never auto-resume.
        if (!state.status.supportsActiveTracking()) return
        val grants = sessionGrants ?: return
        // No bound grant: the fresh-client flow requires an explicit recovery
        // first; auto-starting capture without a grant would emit nothing
        // (identity allocation fails closed) and would not resume upload.
        val persisted = grants.persistedSessionEpoch() ?: return
        if (state.sessionEpoch <= 0 || persisted != state.sessionEpoch || persisted in grants.retiredSessionEpochs()) return
        if (!grants.isCurrentGrantAuthorized(state)) return
        if (endingSession || expectedAuthorityEpoch != authorityEpoch) return
        if (expectedReadSequence != null && expectedReadSequence != latestIssuedSequence) return
        if (!trackingCoordinator.canStartTracking(
                permissionCoordinator.permissionState.value, _locationServiceState.value)) return
        // Pass the server grant id when available; the coordinator fails closed
        // when a production provider is wired but no grant exists.
        trackingCoordinator.startTracking(viewModelScope, grants.persistedSessionId())
    }

    /**
     * Fresh-client grant bootstrap (Identity tokens carry no Driver session
     * claims). With no durably adopted grant and no active assignment, request
     * exactly one server recovery so GoOnline, location upload, offers and
     * accept all share one canonical server session id/epoch. A server-side
     * rotation of an already adopted grant is never auto-recovered: that
     * remains an explicit user action.
     */
    private suspend fun maybeBootstrapSessionGrant(state: DriverState) {
        val grants = sessionGrants ?: return
        val persisted = grants.persistedSessionEpoch()
        sessionGrantBound = persisted != null
        if (persisted != null || sessionBootstrapAttempted) return
        if (endingSession || _isMutatingState.value || _isReconciling.value ||
            _isMutationOutcomeUnconfirmed.value || _isDriverStateStale.value) return
        if (state.currentTripId != null || state.currentReservationId != null) return
        if (state.status != DriverStatus.OFFLINE && state.status != DriverStatus.AVAILABLE) return
        sessionBootstrapAttempted = true
        beginRecovery(recoveryAttempts)
    }

    private fun onTrackingPrerequisitesChanged() {
        stopTrackingIfPrerequisitesLost()
        if (endingSession || _isMutatingState.value || _isReconciling.value ||
            _isMutationOutcomeUnconfirmed.value || _isDriverStateStale.value ||
            !_isBackendAvailable.value || activeQueries.isNotEmpty()) return
        val state = _driverState.value ?: return
        // Capture before launch: a later read or logout must not lend its
        // generation to an already queued readiness callback.
        val capturedEpoch = authorityEpoch
        val capturedRead = latestIssuedSequence
        viewModelScope.launch {
            try {
                maybeResumeTracking(state, capturedEpoch, capturedRead)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (!endingSession && capturedEpoch == authorityEpoch && capturedRead == latestIssuedSequence) {
                    _errorMessage.value = "Tracking could not resume. Refresh status to retry."
                }
            }
        }
    }

    /**
     * User-initiated map retry: reads one freshest last-known fix without
     * starting dispatch tracking. Requires the same real prerequisites as
     * capture; a missing permission or disabled location service is handled by
     * the placeholder's dedicated action instead.
     */
    private fun refreshLastKnownLocation() {
        if (endingSession || logoutInProgress) return
        if (permissionCoordinator.permissionState.value !is PermissionState.Granted) return
        if (_locationServiceState.value !is LocationServiceState.Enabled) return
        trackingCoordinator.requestLastKnownSample(viewModelScope)
    }

    override fun onCleared() {
        removeInvalidationListener?.invoke()
        super.onCleared()
    }


    private fun endSession() {
        if (authRepository == null) return
        if (logoutInProgress || _sessionEnded.value) return
        endingSession = true
        logoutInProgress = true
        authorityEpoch++
        activeQueries.toList().forEach { it.cancel() }
        activeQueries.clear()
        trackingCoordinator.stopTracking()
        try {
            driverLocationUploader.clearSamples()
        } catch (_: Exception) {
            // User-facing logout must not fail on a best-effort buffer clear.
        }
        _driverState.value = null
        _isBackendAvailable.value = false
        _backendStatusText.value = "Dispatch status unavailable"
        _backendNotice.value =
            "Driver dispatch service is disconnected. Background matching is currently unavailable."
        _isReconciling.value = false
        _isMutationOutcomeUnconfirmed.value = false
        _isDriverStateStale.value = false
        _mutationAuthorityRequirement.value = MutationAuthorityRequirement.NONE
        _hasStatusCheckCompleted.value = true
        conflictMessageActive = false
        _errorMessage.value = null
        earningsGeneration++
        earningsRequestInFlight = false
        earningsRefreshPending = false
        inFlightEarningsPeriod = null
        _earnings.value = DriverEarningsUiState.Unavailable
        _offer.value = DriverHomeOfferUiState.Unavailable
        _offerNavigation.value = null
        navigatedOfferIdentities.clear()
        _reservationTripHints.value = emptyMap()
        viewModelScope.launch {
            try {
                authRepository.logout()
                _sessionEnded.value = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keep Driver actions fenced until the same auth owner can
                // finish invalidation; a storage failure is not sign-out success.
                _errorMessage.value = "Tracking stopped. Sign-out could not finish. Retry Sign Out."
            } finally {
                logoutInProgress = false
            }
        }
    }
    /**
     * Synchronous entry fence for authoritative lifecycle commands.
     *
     * uiState is a combine(...).stateIn(...) projection and can legitimately be one
     * emission behind a raw StateFlow transition on Main.immediate. Safety-critical
     * entry checks therefore read the raw flags directly; derived canGo* remains the
     * UX/business projection and is rechecked in [goOnline]/[goOffline].
     */
    private fun mutationEntryBlocked(): Boolean =
        _isMutatingState.value || _isReconciling.value ||
            _isMutationOutcomeUnconfirmed.value || _isDriverStateStale.value ||
            _mutationAuthorityRequirement.value != MutationAuthorityRequirement.NONE ||
            endingSession || logoutInProgress || _sessionEnded.value

    private fun onlineEntryAllowed(): Boolean {
        if (mutationEntryBlocked() || !_isBackendAvailable.value) return false
        if (_driverState.value?.status != DriverStatus.OFFLINE) return false
        if (permissionCoordinator.permissionState.value !is PermissionState.Granted) return false
        if (_locationServiceState.value !is LocationServiceState.Enabled) return false
        // Raw flags above are the full authoritative gate; uiState.canGoOnline
        // is the UX projection and may lag one combine emission. Rechecking the
        // lagging projection here could silently swallow a valid tap (the
        // device failure mode), so it is intentionally not consulted.
        return true
    }

    /**
     * Concrete reason for a rejected GoOnline tap, in product copy. Returns null
     * only when a mutation is already in flight (the loading state is the
     * feedback) or when no actionable explanation exists.
     */
    private fun onlineBlockedMessage(): String? = when {
        _isMutatingState.value -> null
        _isReconciling.value || _isMutationOutcomeUnconfirmed.value ->
            "Trạng thái điều phối đang được xác nhận. Vui lòng chờ hoặc nhấn Làm mới."
        _mutationAuthorityRequirement.value == MutationAuthorityRequirement.REAUTHENTICATION ->
            "Phiên đăng nhập đã hết hiệu lực. Đăng xuất rồi đăng nhập lại để bật nhận chuyến."
        _mutationAuthorityRequirement.value == MutationAuthorityRequirement.PERMISSION ->
            "Tài khoản này không được phép thay đổi trạng thái điều phối."
        _isDriverStateStale.value ->
            "Trạng thái điều phối đã cũ. Nhấn Làm mới để tải lại."
        !_isBackendAvailable.value ->
            "Không thể kết nối dịch vụ điều phối. Kiểm tra kết nối và thử lại."
        _driverState.value == null ->
            "Chưa tải được trạng thái tài xế. Nhấn Làm mới để thử lại."
        _driverState.value?.status != DriverStatus.OFFLINE ->
            "Tài xế hiện không ở trạng thái ngoại tuyến."
        permissionCoordinator.permissionState.value !is PermissionState.Granted ->
            "Cần cấp quyền vị trí để bật nhận chuyến."
        _locationServiceState.value !is LocationServiceState.Enabled ->
            "Công tắc vị trí trên thiết bị đang tắt. Bật vị trí và thử lại."
        else -> null
    }

    private fun offlineEntryAllowed(): Boolean {
        if (mutationEntryBlocked() || !_isBackendAvailable.value) return false
        if (_driverState.value?.status != DriverStatus.AVAILABLE) return false
        return (uiState.value as? DriverHomeUiState.Content)?.canGoOffline == true
    }

    private fun goOnline() {
        if (!onlineEntryAllowed()) {
            // A blocked tap must never be silent: expose the concrete reason so
            // the screen can offer the matching recovery action (permission,
            // location services, refresh, sign-in) instead of a dead button.
            onlineBlockedMessage()?.let { message ->
                _errorMessage.value = message
                conflictMessageActive = false
            }
            return
        }
        if (sessionRotationDetected) {
            _errorMessage.value =
                "Phiên tài xế đã được làm mới trên máy chủ. Nhấn \"Khôi phục phiên tài xế\" trước khi bật nhận chuyến."
            return
        }
        if (sessionGrants != null && !sessionGrantBound) {
            // No server grant yet: bind it first, then continue this same
            // intent. The tap is not a silent no-op; a failed recovery keeps
            // its concrete error and stays retriable.
            beginRecovery(recoveryAttempts, thenGoOnline = true)
            return
        }

        // Authority-attempt invalidation (D-W07-05): every accepted mutation attempt
        // invalidates older reads, including attempts that later fail. Synchronous on the
        // Main thread before suspension so no in-flight query can slip a completion between
        // acceptance and invalidation. In-flight reads are cancelled as a best-effort
        // drain (cooperative reads abort; non-cooperative late results are still
        // discarded by epoch/sequence mismatch) and untracked so a post-mutation
        // foreground resume starts fresh. Cancellation is cleanup/drain only, never
        // authority.
        authorityEpoch++
        activeQueries.toList().forEach { it.cancel() }
        activeQueries.clear()
        _isMutatingState.value = true
        _errorMessage.value = null

        val mutationEpoch = authorityEpoch
        viewModelScope.launch {
            driverRepository.goOnline().fold(
                onSuccess = { state ->
                    if (endingSession || mutationEpoch != authorityEpoch) return@fold
                    _driverState.value = state
                    _isBackendAvailable.value = true
                    _backendStatusText.value = "Dispatch Connected — Available"
                    _backendNotice.value = null
                    _isReconciling.value = false
                    _isMutationOutcomeUnconfirmed.value = false
                    _isDriverStateStale.value = false
                    _mutationAuthorityRequirement.value = MutationAuthorityRequirement.NONE
                    _hasStatusCheckCompleted.value = true
                    conflictMessageActive = false
                    _isMutatingState.value = false

                    // Defense-in-depth: verify prerequisites still hold after
                    // backend success before starting collection. UI gate
                    // (canGoOnline) already checked, but permission could have
                    // been revoked during the network call.
                    val permission = permissionCoordinator.permissionState.value
                    val serviceState = _locationServiceState.value
                    if (!trackingCoordinator.canStartTracking(permission, serviceState)) {
                        _errorMessage.value = "Online dispatch confirmed, but background location tracking failed to start. Please check location settings."
                        return@fold
                    }
                    val sessionId = sessionGrants?.persistedSessionId()
                    val started = trackingCoordinator.startTracking(viewModelScope, sessionId)
                    if (!started && trackingCoordinator.trackingState.value !is TrackingState.Running) {
                        _errorMessage.value = "Online dispatch confirmed, but background location tracking failed to start. Please check location settings."
                    }
                },
                onFailure = { error ->
                    handleMutationFailure(error, mutationEpoch)
                }
            )
        }
    }

    private fun goOffline() {
        if (!offlineEntryAllowed()) return

        // Authority-attempt invalidation (D-W07-05): symmetric to goOnline().
        authorityEpoch++
        activeQueries.toList().forEach { it.cancel() }
        activeQueries.clear()
        _isMutatingState.value = true
        _errorMessage.value = null

        val mutationEpoch = authorityEpoch
        viewModelScope.launch {
            driverRepository.goOffline().fold(
                onSuccess = { state ->
                    if (endingSession || mutationEpoch != authorityEpoch) return@fold
                    _driverState.value = state
                    _isBackendAvailable.value = true
                    _backendStatusText.value = "Dispatch Connected — Offline"
                    _backendNotice.value = null
                    _isReconciling.value = false
                    _isMutationOutcomeUnconfirmed.value = false
                    _isDriverStateStale.value = false
                    _mutationAuthorityRequirement.value = MutationAuthorityRequirement.NONE
                    _hasStatusCheckCompleted.value = true
                    conflictMessageActive = false
                    _isMutatingState.value = false

                    try {
                        trackingCoordinator.stopTracking()
                    } catch (e: Exception) {
                        _errorMessage.value = "Went offline on dispatch, but local tracking stop failed: ${e.message}"
                    }
                },
                onFailure = { error ->
                    handleMutationFailure(error, mutationEpoch)
                }
            )
        }
    }

    /**
     * Classifies a mutation failure by its canonical [AppError] semantics.
     *
     * Only a definitive typed server rejection may preserve the old Driver state
     * as current while leaving dispatch reachable. An unknown outcome or an
     * untyped side-effecting failure must reconcile canonical Driver state without
     * replaying the command. A conflict refreshes canonical state instead of
     * pretending the backend is disconnected.
     */
    private fun handleMutationFailure(error: Throwable, mutationEpoch: Long) {
        if (endingSession || mutationEpoch != authorityEpoch) return
        val appError = (error as? AppErrorException)?.error
        when {
            appError == null && isSessionPreconditionFailure(error) ->
                finishSessionPreconditionFailure(mutationEpoch)
            appError == null && isLocationPreconditionFailure(error) ->
                finishLocationPreconditionFailure(mutationEpoch)
            appError == null -> startMutationReconciliation(
                ReconciliationReason.UNCONFIRMED_MUTATION,
                mutationEpoch
            )
            requiresAuthorityAction(appError) ->
                finishDefinitiveMutationFailure(appError, mutationEpoch)
            appError is AppError.UnknownOutcome ||
                appError.retryDirective == RetryDirective.RECONCILE_EXISTING -> startMutationReconciliation(
                ReconciliationReason.UNCONFIRMED_MUTATION,
                mutationEpoch
            )
            appError is AppError.Conflict ||
                appError.retryDirective == RetryDirective.REFRESH_RESOURCE -> {
                _errorMessage.value =
                    "Dispatch status changed on the server. Review the updated status before trying again."
                conflictMessageActive = true
                _isBackendAvailable.value = true
                startMutationReconciliation(ReconciliationReason.CONFLICT, mutationEpoch)
            }
            else -> finishDefinitiveMutationFailure(appError, mutationEpoch)
        }
    }

    /**
     * Installs the uncertainty fence before releasing the command lock, then asks
     * for exactly one canonical read. The read reuses the existing epoch/sequence
     * authority; it never retries the mutation.
     */
    private fun startMutationReconciliation(
        reason: ReconciliationReason,
        mutationEpoch: Long
    ) {
        if (endingSession || mutationEpoch != authorityEpoch) return
        _isReconciling.value = true
        if (reason == ReconciliationReason.UNCONFIRMED_MUTATION) {
            _isMutationOutcomeUnconfirmed.value = true
            _isDriverStateStale.value = false
            _backendNotice.value =
                "Your last dispatch update may not have reached the server. Checking the current status."
            conflictMessageActive = false
            _errorMessage.value = null
        } else {
            // A conflict proves the prior snapshot is not current even before
            // the canonical read returns.
            _isDriverStateStale.value = true
            _backendNotice.value = "Reviewing the latest dispatch status."
        }
        _backendStatusText.value = "Checking dispatch status…"
        _isMutatingState.value = false

        if (!requestDriverStateRefresh(reconciliation = reason)) {
            _isReconciling.value = false
        }
    }

    private fun finishDefinitiveMutationFailure(appError: AppError, mutationEpoch: Long) {
        if (endingSession || mutationEpoch != authorityEpoch) return
        _isReconciling.value = false
        _isMutationOutcomeUnconfirmed.value = false
        _isDriverStateStale.value = false
        conflictMessageActive = false
        if (requiresAuthorityAction(appError)) {
            // The command was rejected by a reachable server. Keep both lifecycle
            // commands fenced until a canonical read proves usable authorization.
            applyAuthorityRequirement(appError)
            _isBackendAvailable.value = true
            _backendStatusText.value = readAuthorityStatus(appError)
            _backendNotice.value = readAuthorityNotice(appError)
            _errorMessage.value = definitiveAuthorityMessage(appError)
            _isMutatingState.value = false
            return
        }
        if (appError is AppError.NetworkUnavailable) {
            _isBackendAvailable.value = false
            _backendStatusText.value = "Dispatch status unavailable"
            _backendNotice.value = "Dispatch service unreachable."
        } else {
            // The server answered the command; a rejected business operation is
            // not evidence that the dispatch infrastructure is disconnected.
            _isBackendAvailable.value = true
        }
        _errorMessage.value = definitiveMutationMessage(appError)
        _isMutatingState.value = false
    }

    /**
     * A missing/stale device fix is a local pre-command failure: the production
     * repository requests a bounded fresh fix and, when none arrives, returns
     * before issuing HTTP. It must therefore not be treated as an unknown
     * mutation outcome (which would fence dispatch and hide the real retry
     * path). Retry stays available by tapping GoOnline again.
     */
    private fun isLocationPreconditionFailure(error: Throwable): Boolean {
        if (error !is IllegalStateException) return false
        val message = error.message ?: return false
        return message.contains("location fix", ignoreCase = true) ||
            message.contains("location source", ignoreCase = true)
    }

    /** A grant precondition is local, pre-HTTP: never fence it as an unknown outcome. */
    private fun isSessionPreconditionFailure(error: Throwable): Boolean {
        if (error !is IllegalStateException) return false
        val message = error.message ?: return false
        return message.contains("session recovery required", ignoreCase = true) ||
            message.contains("another grant", ignoreCase = true) ||
            message.contains("lifecycle session is bound", ignoreCase = true)
    }

    private fun finishSessionPreconditionFailure(mutationEpoch: Long) {
        if (endingSession || mutationEpoch != authorityEpoch) return
        sessionGrantBound = false
        sessionRotationDetected = true
        _isReconciling.value = false
        _isMutationOutcomeUnconfirmed.value = false
        _isDriverStateStale.value = false
        conflictMessageActive = false
        _isMutatingState.value = false
        _errorMessage.value =
            "Phiên tài xế chưa sẵn sàng để bật nhận chuyến. Nhấn \"Khôi phục phiên tài xế\" rồi thử lại."
    }

    private fun finishLocationPreconditionFailure(mutationEpoch: Long) {
        if (endingSession || mutationEpoch != authorityEpoch) return
        _isReconciling.value = false
        _isMutationOutcomeUnconfirmed.value = false
        _isDriverStateStale.value = false
        conflictMessageActive = false
        _isMutatingState.value = false
        _errorMessage.value =
            "Không thể lấy vị trí hiện tại để bật nhận chuyến. Kiểm tra GPS và thử lại."
    }

    private fun requiresAuthorityAction(appError: AppError): Boolean =
        appError is AppError.Auth || appError is AppError.Permission ||
            appError.retryDirective == RetryDirective.REAUTH_OR_USER_ACTION

    private fun applyAuthorityRequirement(appError: AppError) {
        _mutationAuthorityRequirement.value =
            if (appError is AppError.Permission) {
                MutationAuthorityRequirement.PERMISSION
            } else {
                MutationAuthorityRequirement.REAUTHENTICATION
            }
    }

    private fun readAuthorityStatus(appError: AppError): String =
        if (appError is AppError.Permission) "Dispatch access not permitted"
        else "Dispatch access requires sign-in"

    private fun readAuthorityNotice(appError: AppError): String =
        if (appError is AppError.Permission) {
            "This account is not permitted to load dispatch status. Sign out if you need a different account."
        } else {
            "Your session is no longer authorized. Sign out and sign in again to load dispatch status."
        }

    private fun readAuthorityMessage(appError: AppError): String =
        if (appError is AppError.Permission) {
            "Your account is not permitted to load dispatch status. Sign out if you need a different account."
        } else {
            "Your session is no longer authorized. Sign out and sign in again to load dispatch status."
        }

    private fun definitiveAuthorityMessage(appError: AppError): String =
        if (appError is AppError.Permission) {
            "Your account is not permitted to change dispatch status. Sign out if you need a different account."
        } else {
            "Your session is no longer authorized. Sign out and sign in again to change dispatch status."
        }

    private fun unconfirmedAuthorityStatus(appError: AppError): String =
        if (appError is AppError.Permission) "Dispatch status unconfirmed — access not permitted"
        else "Dispatch status unconfirmed — sign-in required"

    private fun unconfirmedAuthorityNotice(appError: AppError): String =
        if (appError is AppError.Permission) {
            "Your last dispatch update is still unconfirmed. Sign out if you need a different account."
        } else {
            "Your last dispatch update is still unconfirmed. Sign out and sign in again; dispatch will be checked after sign-in."
        }

    private fun unconfirmedAuthorityMessage(appError: AppError): String =
        if (appError is AppError.Permission) {
            "Your account is not permitted, and your last dispatch update is still unconfirmed. Sign out if you need a different account."
        } else {
            "Your session is no longer authorized, and your last dispatch update is still unconfirmed. Sign out and sign in again."
        }

    private fun staleAuthorityStatus(appError: AppError): String =
        if (appError is AppError.Permission) "Dispatch status stale — access not permitted"
        else "Dispatch status stale — sign-in required"

    private fun staleAuthorityNotice(appError: AppError): String =
        if (appError is AppError.Permission) {
            "The last known dispatch status is stale. Sign out if you need a different account."
        } else {
            "The last known dispatch status is stale. Sign out and sign in again."
        }

    private fun staleAuthorityMessage(appError: AppError): String =
        if (appError is AppError.Permission) {
            "Your account is not permitted, and the last known dispatch status is stale. Sign out if you need a different account."
        } else {
            "Your session is no longer authorized, and the last known dispatch status is stale. Sign out and sign in again."
        }

    private fun serverAnswered(error: Throwable): Boolean {
        val appError = (error as? AppErrorException)?.error ?: return false
        return appError !is AppError.NetworkUnavailable && appError !is AppError.UnknownOutcome
    }

    private fun definitiveMutationMessage(appError: AppError): String = when (appError) {
        is AppError.Validation ->
            "This dispatch update is not valid for the current Driver state. Tap Refresh to review it."
        is AppError.Auth ->
            "Your session is no longer authorized. Sign out and sign in again to change dispatch status."
        is AppError.Permission ->
            "Your account is not permitted to change dispatch status. Sign out if you need a different account."
        is AppError.Terminal ->
            "Dispatch cannot complete this update in the current state."
        is AppError.Transient ->
            "Dispatch could not complete the update. Try again."
        is AppError.NetworkUnavailable ->
            "Cannot reach dispatch. Check your connection and try again."
        is AppError.Conflict ->
            "Dispatch status changed on the server. Review the updated status before trying again."
        is AppError.UnknownOutcome ->
            "Dispatch status is unconfirmed. Tap Refresh to check again."
        is AppError.CapabilityUnavailable ->
            "Dispatch does not offer this update in this build."
    }

    /**
     * Stops collection when prerequisites are lost while tracking (permission
     * revoked or location services disabled). No new unauthorized samples are
     * collected; retained buffer handling stays with the uploader (no fake
     * success, no auto-discard of transient). FGS stop follows via NavHost
     * observing trackingState.
     */
    private fun stopTrackingIfPrerequisitesLost() {
        val tracking = trackingCoordinator.trackingState.value
        if (tracking !is TrackingState.Running && tracking !is TrackingState.Starting) return
        val permission = permissionCoordinator.permissionState.value
        val serviceState = _locationServiceState.value
        val hasPermission = permission is dev.ridehailing.mobile.domain.driver.PermissionState.Granted
        val hasService = serviceState is dev.ridehailing.mobile.domain.driver.LocationServiceState.Enabled
        if (!hasPermission || !hasService) {
            try {
                trackingCoordinator.stopTracking()
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        /**
         * Foreground offer-discovery cadence.
         *
         * The server offer window defaults to 30 s (`DriverOfferTtl.DefaultSeconds`),
         * so 2 s gives ~15 chances to surface an offer and keeps the worst-case
         * discovery latency (one interval plus one local round trip) far inside the
         * 5 s target. It only runs while Home is foreground-active and the Driver is
         * AVAILABLE/RESERVED, so backgrounding or going offline stops it entirely;
         * failures back off from 2 s to 30 s through `AutoRefreshBackoff`.
         *
         * Chosen over a stream because the only Trip SSE channel is per-tripId
         * (`driver/rides/{tripId}/events`) and a Driver cannot subscribe to an offer
         * it does not yet know exists; there is no offer push/stream to reuse.
         */
        val OFFER_DISCOVERY_INTERVAL: Duration = 2.seconds

        fun provideFactory(
            driverRepository: DriverRepository,
            driverLocationUploader: DriverLocationUploader,
            trackingCoordinator: DriverTrackingCoordinator,
            permissionCoordinator: PermissionCoordinator = PermissionCoordinator(),
            sessionGrants: DriverSessionGrants? = null,
            authRepository: AuthRepository? = null,
            recoveryAttempts: Int = 2,
            driverOfferRepository: DriverOfferRepository? = null
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return DriverHomeViewModel(
                    driverRepository = driverRepository,
                    driverLocationUploader = driverLocationUploader,
                    trackingCoordinator = trackingCoordinator,
                    permissionCoordinator = permissionCoordinator,
                    sessionGrants = sessionGrants,
                    authRepository = authRepository,
                    recoveryAttempts = recoveryAttempts,
                    driverOfferRepository = driverOfferRepository
                ) as T
            }
        }
    }
}

/**
 * States in which an authorized Driver who already holds a session grant must
 * keep or resume location capture. OFFLINE is never auto-resumed; any future
 * terminal status is excluded by default.
 */
private fun DriverStatus.supportsActiveTracking(): Boolean = when (this) {
    DriverStatus.AVAILABLE, DriverStatus.RESERVED, DriverStatus.ON_TRIP -> true
    DriverStatus.OFFLINE -> false
}
