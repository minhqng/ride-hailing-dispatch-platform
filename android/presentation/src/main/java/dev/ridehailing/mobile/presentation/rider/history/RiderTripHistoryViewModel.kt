package dev.ridehailing.mobile.presentation.rider.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.RideProductRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.presentation.geocode.PlaceLabelUiState
import dev.ridehailing.mobile.presentation.geocode.ReverseGeocoder
import dev.ridehailing.mobile.presentation.geocode.placeLabelCacheKey
import dev.ridehailing.mobile.presentation.geocode.resolvePlaceLabel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * State holder for the Rider trip-activity/history shell (D-W09-06, D-W09-07).
 *
 * Backend mode:
 * ```
 * GET /rides?limit=20&cursor=...  → server page (items, nextCursor)
 * GET /rides/{tripId}/receipt      → selected receipt overlay
 * POST /rides/{tripId}/rating      → rating/tip for a COMPLETED Trip
 * ```
 * A repository that does not implement [RideProductRepository], or a backend
 * that answers 404 for the history endpoint, keeps the v1 behavior exactly:
 * recovery pointer → per-Trip read → active lookup. No Trip, receipt or rating
 * is ever fabricated locally.
 */
class RiderTripHistoryViewModel(
    private val tripRepository: TripRepository? = null,
    private val recoveryPreferencesRepository: RecoveryPreferencesRepository? = null
) : ViewModel() {

    private val _uiState =
        MutableStateFlow<RiderTripHistoryUiState>(RiderTripHistoryUiState.Loading)
    val uiState: StateFlow<RiderTripHistoryUiState> = _uiState.asStateFlow()

    private var loadGeneration = 0L
    private var receiptRequestGeneration = 0L
    private var pendingReceiptRefresh: Job? = null
    private var loadedCursor: String? = null

    /** True while any list read is unsettled; automatic ticks skip, not stack. */
    private var loadInFlight = false

    /** Real reverse-geocode seam; null until composition attaches it. */
    private var reverseGeocoder: ReverseGeocoder? = null
    private var placeLabelJob: Job? = null
    private var placeLabelGeneration = 0L

    init {
        load()
    }

    /**
     * Binds the shared reverse geocoder. Composition owns attachment (network
     * needs are injected); tests attach a fake, and a missing geocoder leaves
     * the neutral stop-name fallback instead of inventing a place.
     */
    fun attachReverseGeocoder(geocoder: ReverseGeocoder) {
        reverseGeocoder = geocoder
        // A list may already be on screen when attachment happens (screen
        // composition runs after init); resolve only its unresolved stops.
        val content = _uiState.value as? RiderTripHistoryUiState.Content ?: return
        if (content.trips.isNotEmpty()) resolvePlaceLabels()
    }

    fun onAction(action: RiderTripHistoryUiAction) {
        when (action) {
            RiderTripHistoryUiAction.Refresh -> load()
            RiderTripHistoryUiAction.AutoRefresh -> autoRefresh()
            RiderTripHistoryUiAction.LoadMore -> loadMore()
            is RiderTripHistoryUiAction.LoadReceipt -> loadReceipt(action.tripId)
            RiderTripHistoryUiAction.DismissReceipt -> dismissReceipt()
            is RiderTripHistoryUiAction.SubmitRating ->
                submitRating(action.tripId, action.stars, action.tipMinor)
        }
    }

    /**
     * Automatic tick: refresh the list in place without a full-page spinner or
     * closing the receipt/rating overlay. Skips while another read or a
     * pagination append is unsettled so requests never stack.
     */
    private fun autoRefresh() {
        if (loadInFlight) return
        val current = _uiState.value
        if (current is RiderTripHistoryUiState.Content && current.isLoadingMore) return
        load(automatic = true)
        if (current is RiderTripHistoryUiState.Content) refreshPendingReceipt(current.receipt)
    }

    /** A list refresh cannot update the separately loaded receipt sheet. */
    private fun refreshPendingReceipt(sheet: RiderReceiptUiState?) {
        val product = tripRepository as? RideProductRepository ?: return
        val shown = when (sheet) {
            is RiderReceiptUiState.Loaded -> sheet.receipt
            is RiderReceiptUiState.RatingSubmitted -> sheet.receipt
            is RiderReceiptUiState.RatingFailed -> sheet.receipt
            else -> return
        }
        if (effectiveReceiptPaymentStatus(shown) != "CASH_PENDING_COLLECTION") return
        if (pendingReceiptRefresh?.isActive == true) return
        val request = receiptRequestGeneration
        pendingReceiptRefresh = viewModelScope.launch {
            val fresh = try {
                product.getRideReceipt(shown.tripId).getOrNull()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: return@launch
            val latest = _uiState.value as? RiderTripHistoryUiState.Content ?: return@launch
            // A dismiss, another selection or rating submission owns the sheet now.
            if (request != receiptRequestGeneration || latest.receipt !== sheet ||
                fresh.tripId != shown.tripId) return@launch
            val receipt = fresh.copy(rating = fresh.rating ?: shown.rating)
            val updated = when (sheet) {
                is RiderReceiptUiState.Loaded -> sheet.copy(receipt = receipt)
                is RiderReceiptUiState.RatingSubmitted -> sheet.copy(receipt = receipt)
                is RiderReceiptUiState.RatingFailed -> sheet.copy(receipt = receipt)
                else -> return@launch
            }
            _uiState.value = latest.copy(receipt = updated)
        }
    }

    private fun load(automatic: Boolean = false) {
        val generation = ++loadGeneration
        if (!automatic) {
            // An explicit retry/first load replaces the page, so a pending
            // receipt read belongs to the state being replaced.
            receiptRequestGeneration++
            loadedCursor = null
        }
        placeLabelGeneration++
        placeLabelJob?.cancel()
        loadInFlight = true
        viewModelScope.launch {
            try {
                if (generation != loadGeneration) return@launch

                val repository = tripRepository
                if (repository == null) {
                    // Standalone shell: no canonical authority reachable; honest
                    // empty presentation, never a fabricated history. An
                    // automatic tick leaves the settled screen untouched.
                    if (!automatic) {
                        _uiState.value = RiderTripHistoryUiState.Empty(
                            message = "Lịch sử chuyến đi chưa khả dụng trong môi trường này."
                        )
                    }
                    return@launch
                }
                if (!automatic) {
                    _uiState.value = RiderTripHistoryUiState.Loading
                }

                val product = repository as? RideProductRepository
                if (product != null) {
                    val history = product.getRideHistory(limit = HISTORY_PAGE_SIZE)
                    if (generation != loadGeneration) return@launch
                    val failure = history.exceptionOrNull()
                    if (failure is UnsupportedOperationException) {
                        // Backend predates the history endpoint: preserve v1.
                        loadLegacy(generation, automatic)
                        return@launch
                    }
                    if (failure != null) {
                        if (!automatic) {
                            _uiState.value = RiderTripHistoryUiState.Error(
                                failure.message ?: "Không thể tải lịch sử chuyến đi."
                            )
                        }
                        return@launch
                    }
                    val page = history.getOrThrow()
                    loadedCursor = page.nextCursor
                    val trips = page.items.map(RiderTripHistoryMapper::map)
                    if (trips.isEmpty()) {
                        clearStaleMarker()
                        if (generation != loadGeneration) return@launch
                        _uiState.value = RiderTripHistoryUiState.Empty(
                            message = "Tài khoản này chưa có chuyến đi nào."
                        )
                    } else {
                        publishTrips(
                            freshTrips = trips,
                            notice = HISTORY_NOTICE,
                            serverNextCursor = page.nextCursor,
                            automatic = automatic
                        )
                    }
                    return@launch
                }

                loadLegacy(generation, automatic)
            } catch (_: IOException) {
                // Automatic failures keep the settled list/dialog visible; the
                // visible error card still offers an explicit retry.
                if (generation == loadGeneration && !automatic) {
                    _uiState.value = RiderTripHistoryUiState.Error(
                        "Không thể đọc hoặc cập nhật thông tin khôi phục chuyến đi. Hãy làm mới để thử lại."
                    )
                }
            } finally {
                if (generation == loadGeneration) {
                    loadInFlight = false
                }
            }
        }
    }

    /**
     * Publishes a fresh first page while preserving what the rider already
     * owns: any additionally loaded pages/cursor, per-Trip place labels, the
     * pagination error, and an open receipt/rating overlay.
     */
    private fun publishTrips(
        freshTrips: List<TripHistoryItem>,
        notice: String,
        serverNextCursor: String?,
        automatic: Boolean
    ) {
        val base = if (automatic) {
            _uiState.value as? RiderTripHistoryUiState.Content
        } else {
            null
        }
        val freshIds = freshTrips.mapTo(mutableSetOf()) { it.tripId }
        val retained = base?.trips?.filter { it.tripId !in freshIds }.orEmpty()
        val trips = freshTrips + retained
        val placeLabels = trips.associate { trip ->
            trip.tripId to (
                base?.placeLabels?.get(trip.tripId)
                    ?: initialPlaceLabelsFor(trip)
                )
        }
        _uiState.value = RiderTripHistoryUiState.Content(
            trips = trips,
            notice = notice,
            nextCursor = if (retained.isNotEmpty()) base?.nextCursor else serverNextCursor,
            isLoadingMore = false,
            paginationError = base?.paginationError,
            receipt = base?.receipt,
            placeLabels = placeLabels
        )
        resolvePlaceLabels()
    }

    /**
     * v1 behavior, preserved bit-for-bit for fixture/legacy wiring: the
     * recovery pointer is a hint only, and exactly the server-confirmed Trips
     * are presented.
     */
    private suspend fun loadLegacy(generation: Long, automatic: Boolean = false) {
        val repository = tripRepository ?: return
        val marker = recoveryPreferencesRepository?.activeTripId?.firstOrNull()
        if (generation != loadGeneration) return

        val confirmed = mutableListOf<TripHistoryItem>()
        var pointerConfirmed = false

        if (marker != null) {
            val byId = repository.getTripById(marker)
            if (generation != loadGeneration) return
            val byIdSnapshot = byId.getOrNull()
            if (byId.isFailure) {
                if (!automatic) {
                    _uiState.value = RiderTripHistoryUiState.Error(
                        byId.exceptionOrNull()?.message ?: "Không thể tải lịch sử chuyến đi."
                    )
                }
                return
            }
            if (byIdSnapshot != null) {
                confirmed += RiderTripHistoryMapper.map(byIdSnapshot)
                pointerConfirmed = true
            }
        }

        val liveRideConfirmed = pointerConfirmed && !confirmed.single().stateIsTerminal
        if (liveRideConfirmed) {
            publishTrips(
                freshTrips = confirmed,
                notice = HISTORY_LIMIT_NOTICE,
                serverNextCursor = null,
                automatic = automatic
            )
            return
        }

        val active = repository.getActiveTrip()
        if (generation != loadGeneration) return
        val activeSnapshot = active.getOrNull()
        if (active.isFailure && confirmed.isEmpty()) {
            if (!automatic) {
                _uiState.value = RiderTripHistoryUiState.Error(
                    active.exceptionOrNull()?.message ?: "Không thể tải lịch sử chuyến đi."
                )
            }
            return
        }
        if (activeSnapshot != null) {
            if (confirmed.none { it.tripId == activeSnapshot.tripId }) {
                confirmed += RiderTripHistoryMapper.map(activeSnapshot)
            }
            if (marker != null && !pointerConfirmed) {
                recoveryPreferencesRepository?.clearActiveTripIdIfMatches(marker)
                if (generation != loadGeneration) return
            }
        } else if (marker != null && !pointerConfirmed) {
            recoveryPreferencesRepository?.clearActiveTripIdIfMatches(marker)
            if (generation != loadGeneration) return
        }
        if (confirmed.isEmpty()) {
            _uiState.value = RiderTripHistoryUiState.Empty(
                message = "Tài khoản này chưa có chuyến đi nào."
            )
        } else {
            publishTrips(
                freshTrips = confirmed,
                notice = HISTORY_LIMIT_NOTICE,
                serverNextCursor = null,
                automatic = automatic
            )
        }
    }

    private fun loadMore() {
        val current = _uiState.value as? RiderTripHistoryUiState.Content ?: return
        val cursor = current.nextCursor ?: return
        if (current.isLoadingMore) return
        val product = tripRepository as? RideProductRepository ?: return
        val generation = loadGeneration
        _uiState.value = current.copy(isLoadingMore = true, paginationError = null)
        viewModelScope.launch {
            val result = product.getRideHistory(limit = HISTORY_PAGE_SIZE, cursor = cursor)
            if (generation != loadGeneration) return@launch
            val content = _uiState.value as? RiderTripHistoryUiState.Content ?: return@launch
            result.fold(
                onSuccess = { page ->
                    val known = content.trips.mapTo(mutableSetOf()) { it.tripId }
                    val added = page.items
                        .filter { known.add(it.tripId) }
                        .map(RiderTripHistoryMapper::map)
                    val merged = content.trips + added
                    val labels = content.placeLabels.toMutableMap()
                    added.forEach { trip ->
                        labels.getOrPut(trip.tripId) { initialPlaceLabelsFor(trip) }
                    }
                    loadedCursor = page.nextCursor
                    _uiState.value = content.copy(
                        trips = merged,
                        nextCursor = page.nextCursor,
                        isLoadingMore = false,
                        paginationError = null,
                        placeLabels = labels
                    )
                    resolvePlaceLabels()
                },
                onFailure = { error ->
                    _uiState.value = content.copy(
                        isLoadingMore = false,
                        paginationError = error.message ?: "Không thể tải thêm chuyến đi."
                    )
                }
            )
        }
    }

    private fun initialPlaceLabelsFor(trip: TripHistoryItem): TripPlaceLabels =
        TripPlaceLabels(
            pickup = if (trip.pickup != null) {
                PlaceLabelUiState.Loading
            } else {
                PlaceLabelUiState.Unavailable
            },
            dropoff = if (trip.dropoff != null) {
                PlaceLabelUiState.Loading
            } else {
                PlaceLabelUiState.Unavailable
            }
        )

    /**
     * Streams real pickup/dropoff labels into the already-rendered list. Reads
     * are sequential, bounded per page and de-duplicated by rounded coordinate;
     * the shared geocoder adds its successful-result LRU. A new list load
     * increments the generation and cancels this job, so a late label from an
     * obsolete list can never repaint the current one.
     */
    private fun resolvePlaceLabels() {
        val geocoder = reverseGeocoder ?: return
        val content = _uiState.value as? RiderTripHistoryUiState.Content ?: return
        val trips = content.trips
        if (trips.isEmpty()) return
        val generation = ++placeLabelGeneration
        placeLabelJob?.cancel()
        placeLabelJob = viewModelScope.launch {
            val resolvedByKey = mutableMapOf<String, PlaceLabelUiState>()
            var requests = 0
            for (trip in trips) {
                if (generation != placeLabelGeneration) return@launch
                val current = _uiState.value as? RiderTripHistoryUiState.Content
                    ?: return@launch
                if (current.trips.none { it.tripId == trip.tripId }) continue
                val labels = current.placeLabels[trip.tripId] ?: continue
                var pickup = labels.pickup
                var dropoff = labels.dropoff

                val pickupPoint = trip.pickup
                val pickupKey = pickupPoint?.let(::placeLabelCacheKey)
                if (pickup == PlaceLabelUiState.Loading && pickupPoint != null && pickupKey != null) {
                    pickup = resolvedByKey[pickupKey] ?: run {
                        if (requests >= MAX_PLACE_LABEL_REQUESTS) {
                            PlaceLabelUiState.Unavailable
                        } else {
                            requests++
                            resolvePlaceLabel(geocoder, pickupPoint)
                                .also { resolvedByKey[pickupKey] = it }
                        }
                    }
                }
                if (generation != placeLabelGeneration) return@launch

                val dropoffPoint = trip.dropoff
                val dropoffKey = dropoffPoint?.let(::placeLabelCacheKey)
                if (dropoff == PlaceLabelUiState.Loading && dropoffPoint != null && dropoffKey != null) {
                    dropoff = resolvedByKey[dropoffKey] ?: run {
                        if (requests >= MAX_PLACE_LABEL_REQUESTS) {
                            PlaceLabelUiState.Unavailable
                        } else {
                            requests++
                            resolvePlaceLabel(geocoder, dropoffPoint)
                                .also { resolvedByKey[dropoffKey] = it }
                        }
                    }
                }
                if (generation != placeLabelGeneration) return@launch
                if (pickup == labels.pickup && dropoff == labels.dropoff) continue

                val latest = _uiState.value as? RiderTripHistoryUiState.Content
                    ?: return@launch
                if (latest.trips.none { it.tripId == trip.tripId }) continue
                _uiState.value = latest.copy(
                    placeLabels = latest.placeLabels + (
                        trip.tripId to TripPlaceLabels(
                            pickup = pickup,
                            dropoff = dropoff
                        )
                    )
                )
            }
        }
    }

    private fun loadReceipt(tripId: String) {
        val current = _uiState.value as? RiderTripHistoryUiState.Content ?: return
        val product = tripRepository as? RideProductRepository
        if (product == null) {
            _uiState.value = current.copy(
                receipt = RiderReceiptUiState.Error(
                    message = "Hoá đơn chưa khả dụng trong môi trường này.",
                    tripId = tripId
                )
            )
            return
        }
        val request = ++receiptRequestGeneration
        _uiState.value = current.copy(receipt = RiderReceiptUiState.Loading(tripId))
        viewModelScope.launch {
            val result = product.getRideReceipt(tripId)
            if (request != receiptRequestGeneration) return@launch
            val content = _uiState.value as? RiderTripHistoryUiState.Content ?: return@launch
            result.fold(
                onSuccess = { receipt ->
                    // A successful read never marks the Trip unavailable: it
                    // stays on the neutral on-demand state.
                    _uiState.value = content.copy(receipt = RiderReceiptUiState.Loaded(receipt))
                },
                onFailure = { error ->
                    // Only the requested Trip is demoted; every other row keeps
                    // its own presentation.
                    _uiState.value = content.copy(
                        trips = content.trips.map { trip ->
                            if (trip.tripId == tripId) {
                                trip.copy(receiptState = ReceiptPresentation.ReceiptUnavailable)
                            } else {
                                trip
                            }
                        },
                        receipt = RiderReceiptUiState.Error(
                            message = error.message ?: "Không thể tải hoá đơn.",
                            tripId = tripId
                        )
                    )
                }
            )
        }
    }

    private fun dismissReceipt() {
        val current = _uiState.value as? RiderTripHistoryUiState.Content ?: return
        receiptRequestGeneration++
        _uiState.value = current.copy(receipt = null)
    }

    private fun submitRating(tripId: String, stars: Int, tipMinor: Long) {
        val current = _uiState.value as? RiderTripHistoryUiState.Content ?: return
        val receiptState = current.receipt ?: return
        val receipt = when (receiptState) {
            is RiderReceiptUiState.Loaded -> receiptState.receipt
            is RiderReceiptUiState.RatingFailed -> receiptState.receipt
            is RiderReceiptUiState.RatingSubmitted -> receiptState.receipt
            is RiderReceiptUiState.RatingSubmitting -> return
            is RiderReceiptUiState.Error, is RiderReceiptUiState.Loading -> return
        }
        if (receipt.tripId != tripId) return
        if (stars !in 1..5) {
            _uiState.value = current.copy(
                receipt = RiderReceiptUiState.RatingFailed(
                    receipt,
                    "Hãy chọn số sao từ 1 đến 5."
                )
            )
            return
        }
        val product = tripRepository as? RideProductRepository
        if (product == null) {
            _uiState.value = current.copy(
                receipt = RiderReceiptUiState.RatingFailed(receipt, "Đánh giá chưa khả dụng trong môi trường này.")
            )
            return
        }
        val request = ++receiptRequestGeneration
        _uiState.value = current.copy(receipt = RiderReceiptUiState.RatingSubmitting(receipt))
        viewModelScope.launch {
            val result = product.rateRide(tripId, stars, tipMinor)
            if (request != receiptRequestGeneration) return@launch
            val latest = _uiState.value as? RiderTripHistoryUiState.Content ?: return@launch
            result.fold(
                onSuccess = { rating ->
                    val ratedReceipt = receipt.copy(rating = rating)
                    _uiState.value = latest.copy(receipt = RiderReceiptUiState.RatingSubmitted(ratedReceipt, rating))
                    if (rating.tipMinor != receipt.tipMinor) {
                        val refreshed = product.getRideReceipt(tripId).getOrNull()
                        val currentContent = _uiState.value as? RiderTripHistoryUiState.Content
                        if (refreshed != null && currentContent != null && request == receiptRequestGeneration) {
                            _uiState.value = currentContent.copy(
                                receipt = RiderReceiptUiState.RatingSubmitted(refreshed.copy(rating = rating), rating)
                            )
                        }
                    }
                },
                onFailure = { error ->
                    _uiState.value = latest.copy(
                        receipt = RiderReceiptUiState.RatingFailed(
                            receipt,
                            error.message ?: "Không thể gửi đánh giá."
                        )
                    )
                }
            )
        }
    }

    private suspend fun clearStaleMarker() {
        val marker = recoveryPreferencesRepository?.activeTripId?.firstOrNull() ?: return
        try {
            recoveryPreferencesRepository.clearActiveTripIdIfMatches(marker)
        } catch (_: Exception) {
            // Recovery hint cleanup is best-effort; the server list is authority.
        }
    }

    override fun onCleared() {
        placeLabelGeneration++
        placeLabelJob?.cancel()
        placeLabelJob = null
        super.onCleared()
    }

    /**
     * Production composition factory for the RiderTripHistory destination.
     * Repositories arrive downward from the application composition root.
     * Nullable constructor defaults remain only as an explicit test/preview
     * seam (same precedent as RiderHomeViewModel).
     */
    class Factory(
        private val tripRepository: TripRepository,
        private val recoveryPreferencesRepository: RecoveryPreferencesRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(RiderTripHistoryViewModel::class.java)) {
                "RiderTripHistoryViewModel.Factory can only create RiderTripHistoryViewModel."
            }
            return RiderTripHistoryViewModel(
                tripRepository = tripRepository,
                recoveryPreferencesRepository = recoveryPreferencesRepository
            ) as T
        }
    }

    private companion object {
        const val HISTORY_PAGE_SIZE = 20
        /** Upper bound on unique stop lookups per page; cached repeats are free. */
        const val MAX_PLACE_LABEL_REQUESTS = 32
        const val HISTORY_NOTICE =
            "Đang hiển thị các chuyến đi gần đây nhất từ máy chủ. " +
                "Các chuyến cũ hơn sẽ tải khi bạn cuộn xuống."
        const val HISTORY_LIMIT_NOTICE =
            "Khi dịch vụ lịch sử chuyến đi chưa được kết nối, màn hình này chỉ " +
                "hiển thị những chuyến đi mà máy chủ xác nhận cho tài khoản của bạn."
    }
}
