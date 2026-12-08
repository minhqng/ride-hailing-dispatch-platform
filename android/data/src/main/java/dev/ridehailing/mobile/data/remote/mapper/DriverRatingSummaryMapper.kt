package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.DriverRatingSummaryDto
import dev.ridehailing.mobile.domain.driver.DriverRatingSummary

/**
 * Maps the Trip-owned Driver rating aggregate. An out-of-range score or a
 * count without an average fails closed instead of producing a fabricated
 * rating; the repository turns that into a typed failure and the chip stays a
 * neutral placeholder.
 */
object DriverRatingSummaryMapper {

    fun toDomain(dto: DriverRatingSummaryDto): DriverRatingSummary {
        require(dto.count >= 0) { "Driver rating count must be non-negative." }
        require(dto.average == null ||
            (dto.average.isFinite() && dto.average in 0.0..5.0)) {
            "Driver rating average is out of range."
        }
        require(dto.average != null || dto.count == 0) {
            "Driver rating count cannot exist without a rating average."
        }
        return DriverRatingSummary(
            average = dto.average,
            count = dto.count
        )
    }
}
