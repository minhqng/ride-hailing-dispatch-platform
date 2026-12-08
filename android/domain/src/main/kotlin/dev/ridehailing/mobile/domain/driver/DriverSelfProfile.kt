package dev.ridehailing.mobile.domain.driver

/**
 * The authenticated Driver's own profile (`GET /driver/profile`, Driver auth).
 *
 * Every personal/vehicle field is nullable because the Driver authority never
 * invents a value the Driver has not configured. [ratingAverage]/[ratingCount]
 * are Trip-owned aggregates: null means "not present in this authority", never
 * a manufactured 0. A missing profile row is represented by a null repository
 * result (HTTP 404 DRIVER_PROFILE_NOT_FOUND), not by a placeholder identity.
 */
data class DriverSelfProfile(
    val driverId: String,
    val displayName: String? = null,
    val vehicleModel: String? = null,
    val vehicleColor: String? = null,
    val vehiclePlate: String? = null,
    val ratingAverage: Double? = null,
    val ratingCount: Int? = null,
) {
    init {
        require(driverId.isNotBlank()) { "driverId must not be blank" }
        require(ratingCount == null || ratingCount >= 0) { "ratingCount must be non-negative" }
        require(ratingAverage == null || (ratingAverage.isFinite() && ratingAverage in 0.0..5.0)) {
            "ratingAverage must be within 0..5"
        }
    }
}
