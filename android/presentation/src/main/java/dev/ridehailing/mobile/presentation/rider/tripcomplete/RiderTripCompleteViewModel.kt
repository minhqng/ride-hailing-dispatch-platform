package dev.ridehailing.mobile.presentation.rider.tripcomplete

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.ridehailing.mobile.domain.trip.RideProductRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.presentation.rider.activetrip.DriverProfileUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * State holder for the Rider post-trip destination.
 *
 * It reads the same canonical receipt (`GET /rides/{tripId}/receipt`) and the
 * same one-rating write (`POST /rides/{tripId}/rating`) the history receipt
 * uses, so the copy, tip options and one-rating rule never fork. Nothing is
 * fabricated: a failed receipt read is a settled error, a missing capability
 * stays explicit, and a submitted rating is only rendered when the server
 * returns it.
 */
class RiderTripCompleteViewModel(
    private val tripId: String,
    private val tripRepository: TripRepository? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        RiderTripCompleteUiState(
            tripId = tripId,
            receiptLoading = true,
            driverProfile = DriverProfileUiState.Loading
        )
    )
    val uiState: StateFlow<RiderTripCompleteUiState> = _uiState.asStateFlow()

    private var receiptRequest = 0L
    private var ratingRequest = 0L
    private var ratingInFlight = false
    private var pendingPaymentRead: Job? = null

    init {
        loadReceipt()
        loadDriverProfile()
    }

    /**
     * Quiet re-read while cash is still pending collection: the Driver confirms
     * collection on their own device, and this screen otherwise read the
     * receipt once and stayed on "Chờ thu tiền mặt". The visible receipt stays
     * in place during the read, and a rating already shown is kept if the
     * re-read does not carry it yet. Only one read runs at a time: a slow
     * response is never superseded by the next tick, so a "collected" answer
     * that arrives late still lands.
     */
    fun refreshPendingPayment() {
        val product = tripRepository as? RideProductRepository ?: return
        if (_uiState.value.receipt == null || ratingInFlight) return
        if (pendingPaymentRead?.isActive == true) return
        val request = ++receiptRequest
        pendingPaymentRead = viewModelScope.launch {
            val refreshed = try {
                product.getRideReceipt(tripId).getOrNull()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: return@launch
            if (request != receiptRequest || refreshed.tripId != tripId) return@launch
            val shownRating = _uiState.value.receipt?.rating
            _uiState.value = _uiState.value.copy(
                receipt = if (refreshed.rating == null && shownRating != null) {
                    refreshed.copy(rating = shownRating)
                } else {
                    refreshed
                },
                receiptError = null
            )
        }
    }

    /** Explicit retry for the receipt/rating card. */
    fun retry() {
        if (_uiState.value.receipt == null) loadReceipt()
    }

    private fun loadReceipt() {
        val product = tripRepository as? RideProductRepository
        if (product == null) {
            _uiState.value = _uiState.value.copy(
                receiptLoading = false,
                receiptError = "Hoá đơn chưa khả dụng trong môi trường này."
            )
            return
        }
        val request = ++receiptRequest
        _uiState.value = _uiState.value.copy(receiptLoading = true, receiptError = null)
        viewModelScope.launch {
            val result = try {
                product.getRideReceipt(tripId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
            if (request != receiptRequest) return@launch
            val receipt = result.getOrNull()
            _uiState.value = _uiState.value.copy(
                receipt = receipt ?: _uiState.value.receipt,
                receiptLoading = false,
                receiptError = if (receipt == null) {
                    result.exceptionOrNull()?.message ?: "Không thể tải hoá đơn."
                } else {
                    null
                }
            )
        }
    }

    private fun loadDriverProfile() {
        val repository = tripRepository ?: run {
            _uiState.value = _uiState.value.copy(driverProfile = DriverProfileUiState.Unavailable)
            return
        }
        viewModelScope.launch {
            val profile = try {
                repository.getDriverProfile(tripId).getOrNull()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            _uiState.value = _uiState.value.copy(
                driverProfile = if (profile != null) {
                    DriverProfileUiState.Loaded(profile)
                } else {
                    DriverProfileUiState.Unavailable
                }
            )
        }
    }

    /**
     * One rating/tip write for this COMPLETED Trip. A duplicate submit while
     * one is in flight is dropped; a Trip that already carries a rating is
     * never rated twice locally.
     */
    fun onRate(tripId: String, stars: Int, tipMinor: Long) {
        if (tripId != this.tripId || ratingInFlight) return
        val state = _uiState.value
        val receipt = state.receipt ?: return
        if (receipt.tripId != tripId || receipt.rating != null) return
        if (stars !in 1..5) {
            _uiState.value = state.copy(
                ratingError = "Hãy chọn số sao từ 1 đến 5."
            )
            return
        }
        val product = tripRepository as? RideProductRepository
        if (product == null) {
            _uiState.value = state.copy(
                ratingError = "Đánh giá chưa khả dụng trong môi trường này."
            )
            return
        }
        ratingInFlight = true
        val request = ++ratingRequest
        _uiState.value = state.copy(ratingSubmitting = true, ratingError = null)
        viewModelScope.launch {
            val result = try {
                product.rateRide(tripId, stars, tipMinor)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
            if (request != ratingRequest) return@launch
            ratingInFlight = false
            result.fold(
                onSuccess = { rating ->
                    val rated = _uiState.value.receipt?.copy(rating = rating)
                    _uiState.value = _uiState.value.copy(
                        receipt = rated,
                        ratingSubmitting = false,
                        ratingError = null
                    )
                    if (rating.tipMinor != receipt.tipMinor) {
                        refreshReceiptPreservingRating(rating)
                    }
                },
                onFailure = { error ->
                    _uiState.value = _uiState.value.copy(
                        ratingSubmitting = false,
                        ratingError = error.message ?: "Không thể gửi đánh giá."
                    )
                }
            )
        }
    }

    /**
     * A tip change mutates the receipt total. Re-read the canonical receipt and
     * re-attach the server-returned rating so the fare line converges without
     * losing the just-recorded rating.
     */
    private fun refreshReceiptPreservingRating(rating: dev.ridehailing.mobile.domain.trip.RideRating) {
        val product = tripRepository as? RideProductRepository ?: return
        viewModelScope.launch {
            val refreshed = try {
                product.getRideReceipt(tripId).getOrNull()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } ?: return@launch
            if (refreshed.tripId != tripId) return@launch
            _uiState.value = _uiState.value.copy(
                receipt = refreshed.copy(rating = rating),
                receiptLoading = false,
                receiptError = null
            )
        }
    }

    class Factory(
        private val tripId: String,
        private val tripRepository: TripRepository
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(RiderTripCompleteViewModel::class.java)) {
                "RiderTripCompleteViewModel.Factory can only create RiderTripCompleteViewModel."
            }
            return RiderTripCompleteViewModel(
                tripId = tripId,
                tripRepository = tripRepository
            ) as T
        }
    }
}
