package dev.ridehailing.mobile.domain.driver

/**
 * Trip-owned rating aggregate for the authenticated Driver
 * (`GET /driver/rating-summary`, Driver auth).
 *
 * Ratings live with the Trip rows, not with the Driver aggregate, so this is a
 * separate read. [count] == 0 is a settled "no ratings yet" and [average] is
 * null; a score is never manufactured. Every value is server-owned.
 */
data class DriverRatingSummary(
    val average: Double? = null,
    val count: Int = 0
) {
    init {
        require(count >= 0) { "rating count must be non-negative" }
        require(average == null || (average.isFinite() && average in 0.0..5.0)) {
            "rating average must be within 0..5"
        }
        require(average != null || count == 0) {
            "a rating count cannot exist without an average"
        }
    }

    /** True when the server confirmed at least one real rating. */
    val hasRatings: Boolean get() = count > 0 && average != null
}
