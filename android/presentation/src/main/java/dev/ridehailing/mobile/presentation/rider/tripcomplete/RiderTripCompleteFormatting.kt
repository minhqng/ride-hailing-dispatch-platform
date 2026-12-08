package dev.ridehailing.mobile.presentation.rider.tripcomplete

import dev.ridehailing.mobile.domain.trip.DriverProfileSnapshot
import dev.ridehailing.mobile.domain.trip.RideRating
import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.presentation.designsystem.components.formatFareAmount
import dev.ridehailing.mobile.presentation.rider.activetrip.DriverProfileUiState
import dev.ridehailing.mobile.presentation.rider.history.HistoryNoRatingLabel
import dev.ridehailing.mobile.presentation.rider.history.historyReceiptAvailable
import java.util.Locale

/**
 * Pure copy for the Rider post-trip screen.
 *
 * The screen reads the same canonical receipt and Driver profile the rest of
 * the app uses. A loading profile stays "Đang cập nhật"; a loaded profile with
 * zero ratings is a settled fact and reads "Chưa có đánh giá" — the two states
 * are never collapsed. A known driver name is never replaced with a
 * placeholder, and a fare always goes through the shared currency formatter.
 */
internal object RiderTripCompleteFormat {

    const val UnknownLabel: String = "Đang cập nhật"

    fun driverName(profile: DriverProfileSnapshot): String =
        profile.displayName
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: UnknownLabel

    fun driverRating(profile: DriverProfileSnapshot): String {
        val average = profile.ratingAverage
        if (average == null) {
            // A zero count is a settled "no ratings yet"; an inconsistent
            // count-without-average is unknown data, not an empty rating.
            return if (profile.ratingCount <= 0) HistoryNoRatingLabel else UnknownLabel
        }
        val score = String.format(Locale.US, "%.1f", average).replace('.', ',')
        return if (profile.ratingCount > 0) {
            "$score · ${profile.ratingCount} đánh giá"
        } else {
            score
        }
    }

    /** Null means the card is hidden (no real server profile). */
    fun driverName(state: DriverProfileUiState): String? = when (state) {
        is DriverProfileUiState.Loaded -> driverName(state.profile)
        DriverProfileUiState.Loading -> UnknownLabel
        DriverProfileUiState.Unknown,
        DriverProfileUiState.Unavailable,
        DriverProfileUiState.Failed -> null
    }

    /** Null means the rating row is hidden; loading is distinct from empty. */
    fun driverRating(state: DriverProfileUiState): String? = when (state) {
        is DriverProfileUiState.Loaded -> driverRating(state.profile)
        DriverProfileUiState.Loading -> UnknownLabel
        DriverProfileUiState.Unknown,
        DriverProfileUiState.Unavailable,
        DriverProfileUiState.Failed -> null
    }

    fun fareLabel(receipt: RideReceipt?): String? =
        receipt?.let { formatFareAmount(it.totalMinor, it.currency) }

    fun receiptVisible(receipt: RideReceipt?): Boolean =
        receipt != null && historyReceiptAvailable(receipt.state)

    fun canRate(receipt: RideReceipt?): Boolean =
        receiptVisible(receipt) && receipt?.rating == null

    fun ratingSummary(rating: RideRating?): String =
        rating?.let { "Bạn đã đánh giá ${it.stars}/5" } ?: HistoryNoRatingLabel
}
