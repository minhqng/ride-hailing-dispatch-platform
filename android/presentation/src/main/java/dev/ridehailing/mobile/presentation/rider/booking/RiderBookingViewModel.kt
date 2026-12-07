package dev.ridehailing.mobile.presentation.rider.booking

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.CreateRideDecision
import dev.ridehailing.mobile.domain.trip.CreateRideUseCase
import dev.ridehailing.mobile.domain.trip.QuoteRepository
import dev.ridehailing.mobile.domain.trip.RideQuote
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.presentation.map.MapCoordinates
import dev.ridehailing.mobile.presentation.map.MapPointTarget
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationException
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationFailure
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationFix
import dev.ridehailing.mobile.presentation.rider.booking.location.RiderDeviceLocationProvider
import dev.ridehailing.mobile.presentation.rider.booking.search.NominatimRiderPlaceSearch
import dev.ridehailing.mobile.presentation.rider.booking.search.RiderPlaceSearch
import dev.ridehailing.mobile.presentation.rider.booking.search.RiderPlaceSuggestion
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * State holder and ViewModel for Rider booking (A-W04-M02, docs/05A §8.3, docs/02 §3.1).
 *
 * Rules:
 * - Exposes a single immutable StateFlow of [RiderBookingUiState]; events arrive as [RiderBookingUiAction].
 * - Owns the [CreateRideUseCase] instance, so the pending logical submit and its stable
 *   idempotency key live in ViewModel scope and survive configuration changes. No composable
 *   `remember` value ever owns the key.
 * - Pickup comes from a real device fix ([RiderDeviceLocationProvider]) bound by the
 *   production screen. A permission denial, disabled provider or timeout surfaces as an
 *   explicit "Bật GPS" state; no fake/default coordinate is ever substituted.
 * - Destination search calls the real OSM/Nominatim seam ([RiderPlaceSearch]) with a
 *   debounce, five-hit cap and country filter. Empty/error states are explicit and
 *   retryable; the production path has no curated mock fallback.
 * - Duplicate submits while Submitting/CheckingExistingTrip are dropped by a synchronous
 *   in-flight gate (Main thread) backed by the use-case pending guard (D §3.6, UX only;
 *   backend RHI-006 is final authority).
 * - A key is generated only when a VALID logical submit begins; local validation failures
 *   never mint one.
 * - `activeTripId` is written to [RecoveryPreferencesRepository] ONLY after canonical server
 *   evidence (Created from fresh create, same-key replay, or active-trip reconciliation),
 *   never optimistically. Local storage stays a recovery marker, not Trip authority.
 * - Auth/session failures surface as fail-closed terminal state; no fake credential is ever
 *   introduced (session ownership stays with the platform auth flow).
 * - When no repository is wired (standalone shell, same precedent as RiderHomeViewModel),
 *   the form renders with submit disabled instead of fabricating behavior.
 */
class RiderBookingViewModel(
    tripRepository: TripRepository? = null,
    private val recoveryPreferencesRepository: RecoveryPreferencesRepository? = null,
    /**
     * Server quote port. Production always supplies it. A null port is the
     * explicit legacy/standalone-shell seam only (same precedent as null Trip
     * repositories): no quote is fabricated, and quote gating is disabled so
     * old fixture harnesses still render honestly without a fare.
     */
    private val quoteRepository: QuoteRepository? = null,
    private val nowProvider: () -> Instant = Instant::now,
    keyGenerator: () -> String = { UUID.randomUUID().toString() }
) : ViewModel() {

    private val createRideUseCase = tripRepository?.let { CreateRideUseCase(it, keyGenerator) }

    /**
     * Canonical Trip read used only to converge the created-Trip confirmation on
     * server truth. Null in the explicit legacy/standalone shell.
     */
    private val tripReads: TripRepository? = tripRepository

    /** Retained draft so a terminal created Trip can be replaced by a new booking. */
    private var createdInput: RiderBookingInput = RiderBookingInput()

    /**
     * Production seams bound by the screen (Android location needs a Context)
     * or directly by tests with fakes. The place search defaults to the real
     * Nominatim client but is never exercised until the rider types.
     */
    private var locationProvider: RiderDeviceLocationProvider? = null
    private var placeSearch: RiderPlaceSearch = NominatimRiderPlaceSearch()
    private var pickupJob: Job? = null
    private var searchJob: Job? = null
    private var quoteJob: Job? = null

    /**
     * Latest quote for the current quote-relevant inputs. Kept outside the
     * sealed screen state so terminal/error states can restore the same quote.
     */
    private var quoteState: RiderQuoteUiState = RiderQuoteUiState.Idle
    private var quoteKey: QuoteRequestKey? = null

    private val _uiState =
        MutableStateFlow<RiderBookingUiState>(
            RiderBookingUiState.Editing(canSubmit = createRideUseCase != null && RiderBookingInput().isComplete)
        )
    val uiState: StateFlow<RiderBookingUiState> =
        _uiState.asStateFlow()

    private var submissionInFlight = false

    /**
     * Binds the real Android location adapter. Called once by the production
     * screen with the application context; tests bind a fake instead.
     */
    fun attachDeviceLocationProvider(provider: RiderDeviceLocationProvider) {
        locationProvider = provider
    }

    /** Test seam for deterministic destination search; production keeps Nominatim. */
    fun attachPlaceSearch(search: RiderPlaceSearch) {
        placeSearch = search
    }

    /**
     * Production composition factory for the RiderBooking destination (F1 repair).
     *
     * The normal production route MUST be built through this factory with the real
     * repositories supplied downward by the application composition root, never
     * through the nullable standalone-shell constructor defaults. Trip and
     * recovery ports are non-null by construction; the production app also
     * supplies [QuoteRepository] so every submit is quote-gated. A null quote
     * port remains only for legacy fixture harnesses (same precedent as the
     * nullable constructor) and never fabricates a fare.
     */
    class Factory(
        private val tripRepository: TripRepository,
        private val recoveryPreferencesRepository: RecoveryPreferencesRepository,
        private val quoteRepository: QuoteRepository? = null,
        private val keyGenerator: () -> String = { UUID.randomUUID().toString() }
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(RiderBookingViewModel::class.java)) {
                "RiderBookingViewModel.Factory can only create RiderBookingViewModel."
            }
            return RiderBookingViewModel(
                tripRepository = tripRepository,
                recoveryPreferencesRepository = recoveryPreferencesRepository,
                quoteRepository = quoteRepository,
                keyGenerator = keyGenerator
            ) as T
        }
    }

    fun onAction(action: RiderBookingUiAction) {
        when (action) {
            is RiderBookingUiAction.PickupLatitudeChanged ->
                updateInput { copy(pickupLatitude = action.value) }
            is RiderBookingUiAction.PickupLongitudeChanged ->
                updateInput { copy(pickupLongitude = action.value) }
            is RiderBookingUiAction.DropoffLatitudeChanged ->
                updateInput { copy(dropoffLatitude = action.value) }
            is RiderBookingUiAction.DropoffLongitudeChanged ->
                updateInput { copy(dropoffLongitude = action.value) }
            is RiderBookingUiAction.ServiceTierChanged ->
                updateInput {
                    if (action.value in RiderBookingInput.serviceTiers) {
                        copy(serviceTier = action.value)
                    } else {
                        this
                    }
                }
            is RiderBookingUiAction.PaymentMethodChanged ->
                updateInput {
                    // The pilot enables CASH only. CARD/WALLET stay visible and
                    // disabled in the UI, and the same fail-closed rule holds
                    // here so no programmatic action can fake a payment method.
                    if (action.value == RiderBookingInput.CASH) {
                        copy(paymentMethod = RiderBookingInput.CASH)
                    } else {
                        this
                    }
                }
            is RiderBookingUiAction.PromoCodeChanged ->
                updateInput {
                    copy(
                        promoCodeInput = action.value,
                        // Emptying the field is an explicit clear; a non-blank edit
                        // keeps the last server-applied code until ApplyPromo.
                        appliedPromoCode = if (action.value.isBlank()) null else appliedPromoCode
                    )
                }
            is RiderBookingUiAction.ApplyPromo -> applyPromo(action.code)
            RiderBookingUiAction.ClearPromo -> clearPromo()
            RiderBookingUiAction.RefreshQuote -> refreshQuote()
            RiderBookingUiAction.QuoteExpired -> markQuoteExpired()
            is RiderBookingUiAction.MapPointSelected ->
                applyMapPoint(action.target, action.point)
            RiderBookingUiAction.StartPickupLocation -> startPickupLocation()
            RiderBookingUiAction.RefreshPickupLocation -> refreshPickupLocation()
            RiderBookingUiAction.PickupLocationPermissionDenied ->
                updatePickupState(
                    RiderPickupLocationUiState(
                        status = RiderPickupLocationStatus.PERMISSION_REQUIRED,
                        message = "Cần quyền vị trí để xác định điểm đón."
                    )
                )
            is RiderBookingUiAction.DestinationQueryChanged ->
                updateDestinationQuery(action.value)
            is RiderBookingUiAction.DestinationSelected ->
                selectDestination(action.place)
            RiderBookingUiAction.RetryDestinationSearch ->
                retryDestinationSearch()
            RiderBookingUiAction.SubmitRide -> submitRide()
            RiderBookingUiAction.RetryPending -> retryPending()
            RiderBookingUiAction.RefreshCreatedTrip -> refreshCreatedTrip()
            RiderBookingUiAction.StartNewBooking -> startNewBooking()
            RiderBookingUiAction.DismissError -> dismissError()
        }
    }

    private fun currentEditing(): RiderBookingUiState.Editing? =
        _uiState.value as? RiderBookingUiState.Editing

    private fun currentInput(): RiderBookingInput? = when (val state = _uiState.value) {
        is RiderBookingUiState.Editing -> state.input
        is RiderBookingUiState.ValidationError -> state.input
        is RiderBookingUiState.Failed -> state.input
        // NetworkUnavailable retains pending under its original key: field edits must not
        // fork a second logical submit, and in-flight/terminal states carry no form.
        else -> null
    }

    private fun canSubmit(
        input: RiderBookingInput,
        quote: RiderQuoteUiState = quoteState
    ): Boolean {
        if (createRideUseCase == null || !input.isComplete) return false
        // Legacy/standalone seam without pricing wiring keeps the old form
        // behavior; production always binds a QuoteRepository.
        if (quoteRepository == null) return true
        val ready = quote as? RiderQuoteUiState.Ready ?: return false
        return !ready.stale && !ready.quote.isExpired(nowProvider())
    }

    /**
     * Rebuilds an Editing state after an error while retaining coordinates,
     * labels and the last quote. Pickup status is reconstructed from the
     * retained real point.
     */
    private fun restoredEditing(input: RiderBookingInput): RiderBookingUiState.Editing {
        val pickupState = if (input.pickupLatitude.isNotBlank() &&
            input.pickupLongitude.isNotBlank()
        ) {
            RiderPickupLocationUiState(
                status = RiderPickupLocationStatus.READY,
                label = input.pickupLabel
            )
        } else {
            RiderPickupLocationUiState()
        }
        return RiderBookingUiState.Editing(
            input = input,
            canSubmit = canSubmit(input),
            pickupLocation = pickupState,
            quote = quoteState
        )
    }

    private fun updateInput(transform: RiderBookingInput.() -> RiderBookingInput) {
        val state = _uiState.value
        val input = when (state) {
            is RiderBookingUiState.Editing -> state.input
            is RiderBookingUiState.ValidationError -> state.input
            is RiderBookingUiState.Failed -> state.input
            else -> return
        }
        val transformed = input.transform()
        // A coordinate typed/edited by hand no longer matches the old human label.
        val updated = transformed.copy(
            pickupLabel = if (transformed.pickupLatitude != input.pickupLatitude ||
                transformed.pickupLongitude != input.pickupLongitude
            ) {
                null
            } else {
                transformed.pickupLabel
            },
            dropoffLabel = if (transformed.dropoffLatitude != input.dropoffLatitude ||
                transformed.dropoffLongitude != input.dropoffLongitude
            ) {
                null
            } else {
                transformed.dropoffLabel
            }
        )
        commitInput(state, updated)
    }

    /**
     * Single input commit path for manual edits, map taps, GPS fixes and OSM
     * selections. Any quote-relevant change invalidates the old fare
     * immediately, then debounces exactly one request for the new inputs.
     */
    private fun commitInput(
        state: RiderBookingUiState,
        updated: RiderBookingInput,
        immediate: Boolean = false,
        editingTransform: (RiderBookingUiState.Editing) -> RiderBookingUiState.Editing =
            { it }
    ) {
        val previous = when (state) {
            is RiderBookingUiState.Editing -> state.input
            is RiderBookingUiState.ValidationError -> state.input
            is RiderBookingUiState.Failed -> state.input
            else -> return
        }
        val previousKey = quoteRequestKey(previous)
        val updatedKey = quoteRequestKey(updated)
        val quoteInputsChanged = previousKey != updatedKey

        if (quoteInputsChanged) {
            quoteJob?.cancel()
            quoteJob = null
            quoteKey = updatedKey
            quoteState = if (quoteRepository != null && updatedKey != null) {
                RiderQuoteUiState.Loading
            } else {
                RiderQuoteUiState.Idle
            }
        }

        _uiState.value = when (state) {
            is RiderBookingUiState.Editing -> {
                val pickupState = if (updated.pickupLatitude.isNotBlank() &&
                    updated.pickupLongitude.isNotBlank() &&
                    state.pickupLocation.status != RiderPickupLocationStatus.LOCATING
                ) {
                    state.pickupLocation.copy(status = RiderPickupLocationStatus.READY)
                } else {
                    state.pickupLocation
                }
                editingTransform(state).copy(
                    input = updated,
                    canSubmit = canSubmit(updated),
                    pickupLocation = pickupState,
                    quote = quoteState
                )
            }
            else -> restoredEditing(updated)
        }

        if (quoteInputsChanged && quoteRepository != null && updatedKey != null) {
            scheduleQuote(updatedKey, immediate)
        }
    }

    private fun scheduleQuote(key: QuoteRequestKey, immediate: Boolean) {
        quoteJob?.cancel()
        quoteJob = viewModelScope.launch {
            if (!immediate) delay(QUOTE_DEBOUNCE_MILLIS)
            fetchQuote(key)
        }
    }

    private suspend fun fetchQuote(key: QuoteRequestKey) {
        val repository = quoteRepository ?: return
        val result = try {
            repository.getQuote(
                pickup = GeoPoint(key.pickupLatitude, key.pickupLongitude),
                dropoff = GeoPoint(key.dropoffLatitude, key.dropoffLongitude),
                serviceTier = key.serviceTier,
                paymentMethod = key.paymentMethod,
                promoCode = key.promoCode
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }

        // A newer input set superseded this response; never render its fare.
        if (quoteKey != key) return

        val newState = result.fold(
            onSuccess = { quote ->
                if (quote.isExpired(nowProvider())) {
                    RiderQuoteUiState.Ready(quote = quote, stale = true)
                } else {
                    RiderQuoteUiState.Ready(quote = quote)
                }
            },
            onFailure = { error -> quoteFailure(error) }
        )
        publishQuoteState(newState)
    }

    private fun publishQuoteState(newState: RiderQuoteUiState) {
        quoteState = newState
        when (val state = _uiState.value) {
            is RiderBookingUiState.Editing -> _uiState.value = state.copy(
                quote = newState,
                canSubmit = canSubmit(state.input, newState)
            )
            is RiderBookingUiState.ValidationError ->
                _uiState.value = restoredEditing(state.input)
            is RiderBookingUiState.Failed ->
                _uiState.value = restoredEditing(state.input)
            else -> Unit
        }
    }

    private fun quoteFailure(error: Throwable): RiderQuoteUiState.Failed {
        val typed = error as? AppErrorException
        val code = typed?.wireCode
        val message = when (code) {
            "PROMO_INVALID" ->
                "Mã khuyến mãi không hợp lệ (PROMO_INVALID). Kiểm tra lại hoặc xóa mã."
            "ROUTE_UNAVAILABLE" ->
                "Không thể tính tuyến đường (ROUTE_UNAVAILABLE). Kiểm tra kết nối và thử lại."
            "QUOTE_EXPIRED" ->
                "Giá đã hết hạn (QUOTE_EXPIRED). Cập nhật giá để tiếp tục."
            else -> when (val appError = typed?.error) {
                is AppError.NetworkUnavailable ->
                    "Không có kết nối mạng. Không thể lấy giá; thử lại sau."
                is AppError.Auth, is AppError.Permission ->
                    "Phiên đăng nhập không hợp lệ. Đăng nhập lại để xem giá."
                else -> appError?.message
                    ?: "Không thể lấy giá. Kiểm tra kết nối và thử lại."
            }
        }
        return RiderQuoteUiState.Failed(code = code, message = message)
    }

    private fun applyPromo(code: String? = null) {
        val state = _uiState.value
        val input = currentInput() ?: return
        val raw = code ?: input.promoCodeInput
        val applied = raw.trim().uppercase(Locale.US).takeIf { it.isNotEmpty() }
        if (applied == input.appliedPromoCode && applied != null) {
            // Same code (for example after a rejected attempt): retry the quote
            // instead of silently keeping a stale promo state.
            refreshQuote()
            return
        }
        commitInput(
            state = state,
            updated = input.copy(
                promoCodeInput = applied ?: raw,
                appliedPromoCode = applied
            )
        )
    }

    private fun clearPromo() {
        val state = _uiState.value
        val input = currentInput() ?: return
        if (input.appliedPromoCode == null && input.promoCodeInput.isBlank()) return
        commitInput(
            state = state,
            updated = input.copy(promoCodeInput = "", appliedPromoCode = null)
        )
    }

    /** Explicit "Cập nhật giá": bypasses the debounce and retries the same inputs. */
    private fun refreshQuote() {
        val input = currentInput() ?: return
        val key = quoteRequestKey(input)
        if (quoteRepository == null || key == null) {
            quoteJob?.cancel()
            quoteJob = null
            quoteKey = key
            publishQuoteState(RiderQuoteUiState.Idle)
            return
        }
        quoteJob?.cancel()
        quoteKey = key
        publishQuoteState(RiderQuoteUiState.Loading)
        quoteJob = viewModelScope.launch { fetchQuote(key) }
    }

    private fun markQuoteExpired() {
        val ready = quoteState as? RiderQuoteUiState.Ready ?: return
        if (ready.stale || !ready.quote.isExpired(nowProvider())) return
        publishQuoteState(ready.copy(stale = true))
    }

    private fun updatePickupState(state: RiderPickupLocationUiState) {
        val editing = currentEditing() ?: return
        _uiState.value = editing.copy(pickupLocation = state)
    }

    /**
     * W14 map slice: maps one validated map selection onto the canonical
     * coordinate strings. The formatted strings remain the single source of
     * truth consumed by [parseCoordinates], so map selection and manual entry
     * share one input path and can never diverge. Locale-independent format
     * keeps lat/lon order unambiguous.
     */
    private fun applyMapPoint(
        target: MapPointTarget,
        point: GeoPoint
    ) {
        val editing = currentEditing() ?: return
        val latitude = MapCoordinates.formatCoordinate(point.latitude)
        val longitude = MapCoordinates.formatCoordinate(point.longitude)
        val input = editing.input
        when (target) {
            MapPointTarget.PICKUP -> commitInput(
                state = editing,
                updated = input.copy(
                    pickupLatitude = latitude,
                    pickupLongitude = longitude,
                    pickupLabel = null
                ),
                editingTransform = {
                    it.copy(
                        pickupLocation = RiderPickupLocationUiState(
                            status = RiderPickupLocationStatus.READY
                        )
                    )
                }
            )
            MapPointTarget.DROPOFF -> {
                searchJob?.cancel()
                commitInput(
                    state = editing,
                    updated = input.copy(
                        dropoffLatitude = latitude,
                        dropoffLongitude = longitude,
                        dropoffLabel = null
                    ),
                    editingTransform = {
                        it.copy(
                            destinationQuery = "",
                            destinationSearch = RiderDestinationSearchUiState.Idle
                        )
                    }
                )
            }
        }
    }

    /** First automatic attempt; never overwrites an already resolved real point. */
    private fun startPickupLocation() {
        val editing = currentEditing() ?: return
        if (editing.pickupLocation.status == RiderPickupLocationStatus.LOCATING) return
        if (editing.pickupLocation.status == RiderPickupLocationStatus.READY &&
            editing.input.pickupLatitude.isNotBlank() &&
            editing.input.pickupLongitude.isNotBlank()
        ) {
            return
        }
        refreshPickupLocation()
    }

    private fun refreshPickupLocation() {
        val editing = currentEditing() ?: return
        if (pickupJob?.isActive == true) return
        val provider = locationProvider
        if (provider == null) {
            _uiState.value = editing.copy(
                pickupLocation = RiderPickupLocationUiState(
                    status = RiderPickupLocationStatus.UNAVAILABLE,
                    message = "Chưa có vị trí. Bật GPS và thử lại."
                )
            )
            return
        }

        _uiState.value = editing.copy(
            pickupLocation = RiderPickupLocationUiState(
                status = RiderPickupLocationStatus.LOCATING
            )
        )
        pickupJob = viewModelScope.launch {
            val result = try {
                provider.currentLocation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
            val current = currentEditing() ?: return@launch
            result.fold(
                onSuccess = { fix -> applyDeviceFix(current, fix) },
                onFailure = { error -> applyDeviceFailure(current, error) }
            )
        }
    }

    private suspend fun applyDeviceFix(
        editing: RiderBookingUiState.Editing,
        fix: RiderDeviceLocationFix
    ) {
        if (!fix.isValid) {
            applyDeviceFailure(
                editing,
                RiderDeviceLocationException(
                    reason = RiderDeviceLocationFailure.Timeout,
                    message = "Device returned an invalid fix."
                )
            )
            return
        }
        val fallbackLabel = "Vị trí hiện tại"
        val current = currentEditing() ?: return
        val updated = current.input.copy(
            pickupLatitude = MapCoordinates.formatCoordinate(fix.latitude),
            pickupLongitude = MapCoordinates.formatCoordinate(fix.longitude),
            pickupLabel = fallbackLabel
        )
        commitInput(
            state = current,
            updated = updated,
            editingTransform = {
                it.copy(
                    pickupLocation = RiderPickupLocationUiState(
                        status = RiderPickupLocationStatus.READY,
                        label = fallbackLabel
                    )
                )
            }
        )

        // Reverse geocoding is best effort: a failure keeps the honest
        // fallback label and never changes the real coordinates.
        val label = try {
            placeSearch.reverse(fix.latitude, fix.longitude).getOrNull()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }?.trim()?.takeIf { it.isNotEmpty() } ?: return

        val latest = currentEditing() ?: return
        if (latest.input.pickupLatitude == updated.pickupLatitude &&
            latest.input.pickupLongitude == updated.pickupLongitude
        ) {
            _uiState.value = latest.copy(
                input = latest.input.copy(pickupLabel = label),
                pickupLocation = RiderPickupLocationUiState(
                    status = RiderPickupLocationStatus.READY,
                    label = label
                )
            )
        }
    }

    private fun applyDeviceFailure(
        editing: RiderBookingUiState.Editing,
        error: Throwable
    ) {
        val reason = (error as? RiderDeviceLocationException)?.reason
        val pickupState = when (reason) {
            RiderDeviceLocationFailure.PermissionDenied ->
                RiderPickupLocationUiState(
                    status = RiderPickupLocationStatus.PERMISSION_REQUIRED,
                    message = "Cần quyền vị trí để xác định điểm đón."
                )
            RiderDeviceLocationFailure.ProviderUnavailable ->
                RiderPickupLocationUiState(
                    status = RiderPickupLocationStatus.UNAVAILABLE,
                    message = "GPS đang tắt. Bật GPS và thử lại."
                )
            RiderDeviceLocationFailure.Timeout, null ->
                RiderPickupLocationUiState(
                    status = RiderPickupLocationStatus.UNAVAILABLE,
                    message = "Chưa có vị trí. Kiểm tra GPS và thử lại."
                )
        }
        _uiState.value = editing.copy(pickupLocation = pickupState)
    }

    private fun updateDestinationQuery(value: String) {
        val editing = currentEditing() ?: return
        // Editing the query invalidates a previously selected destination until
        // a new real OSM hit is chosen; CreateRide must never use a stale point.
        val input = if (editing.destinationQuery != value &&
            (editing.input.dropoffLabel != null ||
                editing.input.dropoffLatitude.isNotBlank() ||
                editing.input.dropoffLongitude.isNotBlank())
        ) {
            editing.input.copy(
                dropoffLatitude = "",
                dropoffLongitude = "",
                dropoffLabel = null
            )
        } else {
            editing.input
        }
        val searchState = if (value.isBlank()) {
            RiderDestinationSearchUiState.Idle
        } else {
            RiderDestinationSearchUiState.Searching
        }
        commitInput(
            state = editing,
            updated = input,
            editingTransform = {
                it.copy(
                    destinationQuery = value,
                    destinationSearch = searchState
                )
            }
        )
        scheduleSearch(value)
    }

    private fun scheduleSearch(query: String) {
        searchJob?.cancel()
        val text = query.trim()
        if (text.length < MIN_SEARCH_QUERY_LENGTH) {
            val editing = currentEditing() ?: return
            _uiState.value = editing.copy(destinationSearch = RiderDestinationSearchUiState.Idle)
            return
        }
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MILLIS)
            performSearch(text)
        }
    }

    private fun retryDestinationSearch() {
        val editing = currentEditing() ?: return
        val text = editing.destinationQuery.trim()
        if (text.length < MIN_SEARCH_QUERY_LENGTH) return
        searchJob?.cancel()
        _uiState.value = editing.copy(destinationSearch = RiderDestinationSearchUiState.Searching)
        searchJob = viewModelScope.launch { performSearch(text) }
    }

    private suspend fun performSearch(text: String) {
        val result = try {
            placeSearch.search(text, RiderPlaceSearch.DEFAULT_SEARCH_LIMIT)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
        val latest = currentEditing() ?: return
        // A newer query superseded this response; never render stale hits.
        if (latest.destinationQuery.trim() != text) return
        val searchState = result.fold(
            onSuccess = { places ->
                if (places.isEmpty()) {
                    RiderDestinationSearchUiState.Empty
                } else {
                    RiderDestinationSearchUiState.Results(places.take(RiderPlaceSearch.DEFAULT_SEARCH_LIMIT))
                }
            },
            onFailure = {
                RiderDestinationSearchUiState.Failed(
                    "Không thể tìm địa điểm. Kiểm tra kết nối và thử lại."
                )
            }
        )
        _uiState.value = latest.copy(destinationSearch = searchState)
    }

    private fun selectDestination(place: RiderPlaceSuggestion) {
        val editing = currentEditing() ?: return
        searchJob?.cancel()
        commitInput(
            state = editing,
            updated = editing.input.copy(
                dropoffLatitude = MapCoordinates.formatCoordinate(place.latitude),
                dropoffLongitude = MapCoordinates.formatCoordinate(place.longitude),
                dropoffLabel = place.label
            ),
            editingTransform = {
                it.copy(
                    destinationQuery = place.label,
                    destinationSearch = RiderDestinationSearchUiState.Idle
                )
            }
        )
    }

    private fun dismissError() {
        val input = currentInput() ?: return
        _uiState.value = restoredEditing(input)
    }

    private fun submitRide() {
        val useCase = createRideUseCase ?: return
        val input = currentInput() ?: return
        if (submissionInFlight || useCase.hasPendingSubmit()) return
        val coordinates = parseCoordinates(input) ?: return
        val quote = quoteForSubmit(input)
        // A configured pricing port requires a current server quote. Without
        // one there is nothing redeemable, so no CreateRide is sent.
        if (quoteRepository != null && quote == null) return

        submissionInFlight = true
        _uiState.value = RiderBookingUiState.Submitting()
        viewModelScope.launch {
            try {
                applyDecision(
                    useCase.submit(
                        pickup = coordinates.first,
                        dropoff = coordinates.second,
                        serviceTier = input.serviceTier,
                        paymentMethod = input.paymentMethod,
                        quoteId = quote?.quoteId,
                        promoCode = quote?.promoCode ?: input.appliedPromoCode
                    ),
                    input
                )
            } finally {
                submissionInFlight = false
            }
        }
    }

    /**
     * Returns the only redeemable quote: server data for exactly these inputs,
     * neither stale nor past `expiresAt`. A null result blocks submission; a
     * fare is never estimated or reused after an input change.
     */
    private fun quoteForSubmit(input: RiderBookingInput): RideQuote? {
        if (quoteRepository == null) return null
        val key = quoteRequestKey(input) ?: return null
        if (key != quoteKey) return null
        val ready = quoteState as? RiderQuoteUiState.Ready ?: return null
        if (ready.stale || ready.quote.isExpired(nowProvider())) {
            if (!ready.stale) publishQuoteState(ready.copy(stale = true))
            return null
        }
        return ready.quote
    }

    private fun retryPending() {
        val useCase = createRideUseCase ?: return
        if (_uiState.value !is RiderBookingUiState.NetworkUnavailable) return
        if (submissionInFlight || !useCase.hasPendingSubmit()) return

        submissionInFlight = true
        val retainedInput = (_uiState.value as RiderBookingUiState.NetworkUnavailable).input
        _uiState.value = RiderBookingUiState.CheckingExistingTrip()
        viewModelScope.launch {
            try {
                applyDecision(useCase.retryPending(), retainedInput)
            } finally {
                submissionInFlight = false
            }
        }
    }

    /**
     * Converges the created-Trip confirmation on the canonical snapshot.
     *
     * The failure this repairs was a screen frozen on the `MATCHING` label it
     * captured at creation while the backend had already reached `MATCH_FAILED`.
     * Only the server value is written back, the locked fare observation is left
     * untouched, and a failed read changes nothing (the next tick retries).
     */
    private fun refreshCreatedTrip() {
        val current = _uiState.value as? RiderBookingUiState.Created ?: return
        val repository = tripReads ?: return
        viewModelScope.launch {
            val snapshot = repository.getTripById(current.tripId).getOrNull() ?: return@launch
            // A late read must not resurrect a state the user has moved past.
            val latest = _uiState.value as? RiderBookingUiState.Created ?: return@launch
            if (latest.tripId != snapshot.tripId) return@launch
            // Monotonic fence: two detached reads can land out of order, and an
            // older MATCHING snapshot must never overwrite a newer terminal one.
            if (snapshot.statusVersion < latest.statusVersion) return@launch
            if (latest.tripState == snapshot.state &&
                latest.statusVersion == snapshot.statusVersion
            ) {
                return@launch
            }
            _uiState.value = latest.copy(
                tripState = snapshot.state,
                statusVersion = snapshot.statusVersion
            )
        }
    }

    /**
     * Replaces a terminal created Trip with a new draft. The pickup, dropoff,
     * tier and current quote are retained so the Rider re-books the same journey
     * in one tap; nothing about the finished Trip is mutated and the next submit
     * gets its own idempotency key from the canonical use case.
     */
    private fun startNewBooking() {
        val current = _uiState.value as? RiderBookingUiState.Created ?: return
        if (!isTerminalTripState(current.tripState)) return
        submissionInFlight = false
        // Reuse the single submit gate: a retained quote that has already
        // expired must not leave an enabled "Đặt xe" button that submitRide()
        // silently refuses.
        _uiState.value = RiderBookingUiState.Editing(
            input = createdInput,
            canSubmit = canSubmit(createdInput),
            quote = quoteState
        )
    }

    /** Structural local validation only; the server remains authoritative. */
    private fun parseCoordinates(input: RiderBookingInput): Pair<GeoPoint, GeoPoint>? {
        val pickupLat = input.pickupLatitude.toDoubleOrNull()
        val pickupLon = input.pickupLongitude.toDoubleOrNull()
        val dropoffLat = input.dropoffLatitude.toDoubleOrNull()
        val dropoffLon = input.dropoffLongitude.toDoubleOrNull()
        if (pickupLat == null || pickupLon == null || dropoffLat == null || dropoffLon == null) {
            _uiState.value = RiderBookingUiState.ValidationError(
                message = "Nhập tọa độ hợp lệ cho điểm đón và điểm đến.",
                input = input
            )
            return null
        }
        return try {
            Pair(GeoPoint(pickupLat, pickupLon), GeoPoint(dropoffLat, dropoffLon))
        } catch (_: IllegalArgumentException) {
            _uiState.value = RiderBookingUiState.ValidationError(
                message = "Tọa độ ngoài phạm vi: vĩ độ -90..90, kinh độ -180..180.",
                input = input
            )
            null
        }
    }

    private suspend fun applyDecision(decision: CreateRideDecision, input: RiderBookingInput) {
        when (decision) {
            is CreateRideDecision.Created -> {
                // Canonical server evidence only: persist the recovery marker, then render.
                // A failing marker write must not hide an authoritative Trip.
                try {
                    recoveryPreferencesRepository?.setActiveTripId(decision.snapshot.tripId)
                } catch (_: Exception) {
                }
                createdInput = input
                _uiState.value = RiderBookingUiState.Created(
                    tripId = decision.snapshot.tripId,
                    tripState = decision.snapshot.state,
                    statusVersion = decision.snapshot.statusVersion,
                    fareAmountMinor = decision.snapshot.fareAmountMinor,
                    fareCurrency = decision.snapshot.fareCurrency,
                    createdAt = decision.snapshot.createdAt,
                    serviceTier = decision.snapshot.serviceTier ?: input.serviceTier,
                    paymentMethod = decision.snapshot.paymentMethod ?: input.paymentMethod
                )
            }
            // Ambiguous POST with no active Trip after the bounded automatic re-POST:
            // keep the pending submit and let an explicit user retry resume it.
            is CreateRideDecision.AwaitingConfirm ->
                _uiState.value = RiderBookingUiState.NetworkUnavailable(
                    message = "Chưa thể xác nhận yêu cầu đặt xe. " +
                        "Thử lại sẽ tiếp tục đúng yêu cầu này; không tạo thêm yêu cầu trùng.",
                    input = input
                )
            is CreateRideDecision.ReconciliationUnavailable ->
                _uiState.value = RiderBookingUiState.NetworkUnavailable(
                    message = decision.error.message,
                    input = input
                )
            is CreateRideDecision.Rejected ->
                _uiState.value = when (val error = decision.error) {
                    is AppError.Validation -> RiderBookingUiState.ValidationError(
                        message = error.message,
                        input = input
                    )
                    is AppError.Auth, is AppError.Permission ->
                        RiderBookingUiState.Failed(
                            message = error.message,
                            input = input
                        )
                    else ->
                        RiderBookingUiState.Failed(
                            message = error.message,
                            input = input
                        )
                }
            // Defensive: the synchronous gate above should have dropped these already.
            is CreateRideDecision.AlreadyInProgress,
            is CreateRideDecision.NoPendingOperation -> Unit
        }
    }

    /**
     * Identity of one quote request: every input that can change the server
     * price. Identity fields (labels, search text) are deliberately absent.
     */
    private data class QuoteRequestKey(
        val pickupLatitude: Double,
        val pickupLongitude: Double,
        val dropoffLatitude: Double,
        val dropoffLongitude: Double,
        val serviceTier: String,
        val paymentMethod: String,
        val promoCode: String?
    )

    private fun quoteRequestKey(input: RiderBookingInput): QuoteRequestKey? {
        val pickupLatitude = input.pickupLatitude.toDoubleOrNull() ?: return null
        val pickupLongitude = input.pickupLongitude.toDoubleOrNull() ?: return null
        val dropoffLatitude = input.dropoffLatitude.toDoubleOrNull() ?: return null
        val dropoffLongitude = input.dropoffLongitude.toDoubleOrNull() ?: return null
        // Reuse the same coordinate range gate as submission so an invalid
        // field never reaches /quotes.
        try {
            GeoPoint(pickupLatitude, pickupLongitude)
            GeoPoint(dropoffLatitude, dropoffLongitude)
        } catch (_: IllegalArgumentException) {
            return null
        }
        return QuoteRequestKey(
            pickupLatitude = pickupLatitude,
            pickupLongitude = pickupLongitude,
            dropoffLatitude = dropoffLatitude,
            dropoffLongitude = dropoffLongitude,
            serviceTier = input.serviceTier,
            paymentMethod = input.paymentMethod,
            promoCode = input.appliedPromoCode
        )
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MILLIS = 350L
        const val QUOTE_DEBOUNCE_MILLIS = 400L
        const val MIN_SEARCH_QUERY_LENGTH = 2
    }
}

/**
 * Canonical terminal Trip states (docs/01 RHI-004): `COMPLETED`, `CANCELLED`,
 * `MATCH_FAILED`. A created-Trip confirmation may only be dismissed for a new
 * booking once the backend has actually settled the Trip.
 */
internal fun isTerminalTripState(state: String): Boolean = when (state.uppercase()) {
    "COMPLETED", "CANCELLED", "MATCH_FAILED" -> true
    else -> false
}
