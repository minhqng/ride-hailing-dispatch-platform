package dev.ridehailing.mobile.presentation.rider.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.RideProductRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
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
    private var loadedCursor: String? = null

    init {
        load()
    }

    fun onAction(action: RiderTripHistoryUiAction) {
        when (action) {
            RiderTripHistoryUiAction.Refresh -> load()
            RiderTripHistoryUiAction.LoadMore -> loadMore()
            is RiderTripHistoryUiAction.LoadReceipt -> loadReceipt(action.tripId)
            RiderTripHistoryUiAction.DismissReceipt -> dismissReceipt()
            is RiderTripHistoryUiAction.SubmitRating ->
                submitRating(action.tripId, action.stars, action.tipMinor)
        }
    }

    private fun load() {
        val generation = ++loadGeneration
        receiptRequestGeneration++
        loadedCursor = null
        viewModelScope.launch {
            try {
                if (generation != loadGeneration) return@launch

                val repository = tripRepository
                if (repository == null) {
                    // Standalone shell: no canonical authority reachable; honest
                    // empty presentation, never a fabricated history.
                    _uiState.value = RiderTripHistoryUiState.Empty(
                        message = "Trip activity is unavailable in this environment."
                    )
                    return@launch
                }
                _uiState.value = RiderTripHistoryUiState.Loading

                val product = repository as? RideProductRepository
                if (product != null) {
                    val history = product.getRideHistory(limit = HISTORY_PAGE_SIZE)
                    if (generation != loadGeneration) return@launch
                    val failure = history.exceptionOrNull()
                    if (failure is UnsupportedOperationException) {
                        // Backend predates the history endpoint: preserve v1.
                        loadLegacy(generation)
                        return@launch
                    }
                    if (failure != null) {
                        _uiState.value = RiderTripHistoryUiState.Error(
                            failure.message ?: "Unable to load trip activity."
                        )
                        return@launch
                    }
                    val page = history.getOrThrow()
                    loadedCursor = page.nextCursor
                    val trips = page.items.map(RiderTripHistoryMapper::map)
                    if (trips.isEmpty()) {
                        clearStaleMarker()
                        _uiState.value = RiderTripHistoryUiState.Empty(
                            message = "No rides are available for this account yet."
                        )
                    } else {
                        _uiState.value = RiderTripHistoryUiState.Content(
                            trips = trips,
                            notice = HISTORY_NOTICE,
                            nextCursor = page.nextCursor
                        )
                    }
                    return@launch
                }

                loadLegacy(generation)
            } catch (_: IOException) {
                if (generation == loadGeneration) {
                    _uiState.value = RiderTripHistoryUiState.Error(
                        "Unable to read or update ride recovery information. Refresh to try again."
                    )
                }
            }
        }
    }

    /**
     * v1 behavior, preserved bit-for-bit for fixture/legacy wiring: the
     * recovery pointer is a hint only, and exactly the server-confirmed Trips
     * are presented.
     */
    private suspend fun loadLegacy(generation: Long) {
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
                _uiState.value = RiderTripHistoryUiState.Error(
                    byId.exceptionOrNull()?.message ?: "Unable to load trip activity."
                )
                return
            }
            if (byIdSnapshot != null) {
                confirmed += RiderTripHistoryMapper.map(byIdSnapshot)
                pointerConfirmed = true
            }
        }

        val liveRideConfirmed = pointerConfirmed && !confirmed.single().stateIsTerminal
        if (liveRideConfirmed) {
            _uiState.value = RiderTripHistoryUiState.Content(
                trips = confirmed,
                notice = HISTORY_LIMIT_NOTICE
            )
            return
        }

        val active = repository.getActiveTrip()
        if (generation != loadGeneration) return
        val activeSnapshot = active.getOrNull()
        if (active.isFailure && confirmed.isEmpty()) {
            _uiState.value = RiderTripHistoryUiState.Error(
                active.exceptionOrNull()?.message ?: "Unable to load trip activity."
            )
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
        _uiState.value = if (confirmed.isEmpty()) {
            RiderTripHistoryUiState.Empty(
                message = "No rides are available for this account yet."
            )
        } else {
            RiderTripHistoryUiState.Content(
                trips = confirmed,
                notice = HISTORY_LIMIT_NOTICE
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
                    val merged = content.trips + page.items
                        .filter { known.add(it.tripId) }
                        .map(RiderTripHistoryMapper::map)
                    loadedCursor = page.nextCursor
                    _uiState.value = content.copy(
                        trips = merged,
                        nextCursor = page.nextCursor,
                        isLoadingMore = false,
                        paginationError = null
                    )
                },
                onFailure = { error ->
                    _uiState.value = content.copy(
                        isLoadingMore = false,
                        paginationError = error.message ?: "Unable to load more rides."
                    )
                }
            )
        }
    }

    private fun loadReceipt(tripId: String) {
        val current = _uiState.value as? RiderTripHistoryUiState.Content ?: return
        val product = tripRepository as? RideProductRepository
        if (product == null) {
            _uiState.value = current.copy(
                receipt = RiderReceiptUiState.Error("Receipts are unavailable in this environment.")
            )
            return
        }
        val request = ++receiptRequestGeneration
        _uiState.value = current.copy(receipt = RiderReceiptUiState.Loading)
        viewModelScope.launch {
            val result = product.getRideReceipt(tripId)
            if (request != receiptRequestGeneration) return@launch
            val content = _uiState.value as? RiderTripHistoryUiState.Content ?: return@launch
            result.fold(
                onSuccess = { receipt ->
                    _uiState.value = content.copy(receipt = RiderReceiptUiState.Loaded(receipt))
                },
                onFailure = { error ->
                    _uiState.value = content.copy(
                        receipt = RiderReceiptUiState.Error(
                            error.message ?: "Unable to load the receipt."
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
            is RiderReceiptUiState.Error, RiderReceiptUiState.Loading -> return
        }
        if (receipt.tripId != tripId) return
        if (stars !in 1..5) {
            _uiState.value = current.copy(
                receipt = RiderReceiptUiState.RatingFailed(
                    receipt,
                    "Choose a rating between 1 and 5 stars."
                )
            )
            return
        }
        val product = tripRepository as? RideProductRepository
        if (product == null) {
            _uiState.value = current.copy(
                receipt = RiderReceiptUiState.RatingFailed(receipt, "Ratings are unavailable in this environment.")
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
                    _uiState.value = latest.copy(
                        receipt = RiderReceiptUiState.RatingSubmitted(
                            receipt.copy(rating = rating),
                            rating
                        )
                    )
                },
                onFailure = { error ->
                    _uiState.value = latest.copy(
                        receipt = RiderReceiptUiState.RatingFailed(
                            receipt,
                            error.message ?: "Unable to submit the rating."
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
        const val HISTORY_NOTICE =
            "Showing your most recent rides from the server. Older rides load as you scroll."
        const val HISTORY_LIMIT_NOTICE =
            "Until the ride history service is connected, this view shows the " +
                "rides the server can confirm for this account."
    }
}
