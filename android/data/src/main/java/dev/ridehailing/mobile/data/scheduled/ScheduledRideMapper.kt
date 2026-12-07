package dev.ridehailing.mobile.data.scheduled

import dev.ridehailing.mobile.data.quote.QuoteMapper
import dev.ridehailing.mobile.domain.trip.ScheduledRide

/** Pure wire-to-domain mapping; no status or time is invented locally. */
object ScheduledRideMapper {
    fun toDomain(dto: ScheduledRideDto): ScheduledRide = ScheduledRide(
        scheduledRideId = dto.scheduledRideId,
        scheduledAt = QuoteMapper.parseInstant(dto.scheduledAt),
        status = dto.status
    )
}
