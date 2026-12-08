package dev.ridehailing.mobile.presentation.driver.home

import dev.ridehailing.mobile.domain.driver.DriverRatingSummary

/**
 * Presentation state of the Trip-owned Driver rating aggregate.
 *
 * Only [Loaded] carries a score. [Loading] is a neutral placeholder and
 * [Unavailable] means the backend/capability did not answer, so neither ever
 * renders a star. A loaded zero count is the settled "Chưa có đánh giá".
 */
sealed interface DriverRatingUiState {
    data object Loading : DriverRatingUiState
    data object Unavailable : DriverRatingUiState
    data class Loaded(val summary: DriverRatingSummary) : DriverRatingUiState
}
