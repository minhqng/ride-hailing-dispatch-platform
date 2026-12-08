package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/**
 * Rider-visible Driver profile (`GET /rides/{tripId}/driver-profile`).
 *
 * A profile that cannot be resolved is a 404 envelope, never a body with
 * placeholder identity. The optional fields stay nullable so the UI can say
 * "Đang cập nhật" instead of inventing a name, vehicle or rating.
 */
@Serializable
data class DriverProfileDto(
    val driverId: String,
    val displayName: String? = null,
    val vehicleModel: String? = null,
    val vehicleColor: String? = null,
    val vehiclePlate: String? = null,
    val ratingAverage: Double? = null,
    val ratingCount: Int = 0,
)

/**
 * Authenticated Driver's own profile (`GET /driver/profile`).
 *
 * Rating aggregates are Trip-owned and therefore absent here: both nullable
 * fields mean "not present in this authority", never a manufactured 0. A
 * missing profile row is a 404 `DRIVER_PROFILE_NOT_FOUND` envelope.
 */
@Serializable
data class DriverSelfProfileDto(
    val driverId: String,
    val displayName: String? = null,
    val vehicleModel: String? = null,
    val vehicleColor: String? = null,
    val vehiclePlate: String? = null,
    val ratingAverage: Double? = null,
    val ratingCount: Int? = null,
)
