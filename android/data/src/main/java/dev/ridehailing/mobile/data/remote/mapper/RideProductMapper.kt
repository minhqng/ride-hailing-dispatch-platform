package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.DriverDailyEarningsDto
import dev.ridehailing.mobile.data.remote.dto.DriverEarningsSummaryDto
import dev.ridehailing.mobile.data.remote.dto.RideHistoryItemDto
import dev.ridehailing.mobile.data.remote.dto.RideHistoryPageDto
import dev.ridehailing.mobile.data.remote.dto.RideRatingDto
import dev.ridehailing.mobile.data.remote.dto.RideReceiptDto
import dev.ridehailing.mobile.domain.driver.DailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverDailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverEarningsSummary
import dev.ridehailing.mobile.domain.driver.ServiceTierEarnings
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.RideHistoryItem
import dev.ridehailing.mobile.domain.trip.RideHistoryPage
import dev.ridehailing.mobile.domain.trip.RideRating
import dev.ridehailing.mobile.domain.trip.RideReceipt

/** Pure wire-to-domain mapping for the Trip product-parity and earnings surfaces. */
object RideProductMapper {
    fun toDomain(dto: RideHistoryPageDto): RideHistoryPage = RideHistoryPage(
        items = dto.items.map(::toDomain),
        nextCursor = dto.nextCursor
    )

    fun toDomain(dto: RideHistoryItemDto): RideHistoryItem = RideHistoryItem(
        tripId = dto.tripId,
        state = dto.state,
        statusVersion = dto.statusVersion,
        serviceTier = dto.serviceTier,
        paymentMethod = dto.paymentMethod,
        pickup = GeoPoint(dto.pickup.latitude, dto.pickup.longitude),
        dropoff = GeoPoint(dto.dropoff.latitude, dto.dropoff.longitude),
        fareAmountMinor = dto.fare.amountMinor,
        fareCurrency = dto.fare.currency,
        createdAt = dto.createdAt,
        lastUpdatedAt = dto.lastUpdatedAt,
        arrivedAt = dto.arrivedAt,
        completedAt = dto.completedAt
    )

    fun toDomain(dto: RideReceiptDto): RideReceipt = RideReceipt(
        tripId = dto.tripId,
        state = dto.state,
        serviceTier = dto.serviceTier,
        paymentMethod = dto.paymentMethod,
        pickup = GeoPoint(dto.pickup.latitude, dto.pickup.longitude),
        dropoff = GeoPoint(dto.dropoff.latitude, dto.dropoff.longitude),
        distanceKm = dto.distanceKm,
        fareMinor = dto.fare.fareMinor,
        tipMinor = dto.fare.tipMinor,
        discountMinor = dto.fare.discountMinor,
        totalMinor = dto.fare.totalMinor,
        chargedMinor = dto.fare.chargedMinor,
        currency = dto.fare.currency,
        paymentAuthorized = dto.payment.authorized,
        paymentStatus = dto.payment.status,
        driverId = dto.driverId,
        requestedAt = dto.requestedAt,
        arrivedAt = dto.arrivedAt,
        completedAt = dto.completedAt,
        rating = dto.rating?.let(::toDomain)
    )

    fun toDomain(dto: RideRatingDto): RideRating = RideRating(
        tripId = dto.tripId,
        stars = dto.stars,
        tipMinor = dto.tipMinor,
        driverId = dto.driverId,
        createdAt = dto.createdAt
    )

    fun toDomain(dto: DriverEarningsSummaryDto): DriverEarningsSummary = DriverEarningsSummary(
        driverId = dto.driverId,
        currency = dto.currency,
        from = dto.from,
        to = dto.to,
        completedTrips = dto.completedTrips,
        paymentAuthorizedTrips = dto.paymentAuthorizedTrips,
        capturedTrips = dto.capturedTrips,
        grossFareMinor = dto.grossFareMinor,
        tipsMinor = dto.tipsMinor,
        totalMinor = dto.totalMinor,
        byServiceTier = dto.byServiceTier.map {
            ServiceTierEarnings(
                serviceTier = it.serviceTier,
                trips = it.trips,
                grossFareMinor = it.grossFareMinor,
                tipsMinor = it.tipsMinor,
                totalMinor = it.totalMinor
            )
        }
    )

    fun toDomain(dto: DriverDailyEarningsDto): DriverDailyEarnings = DriverDailyEarnings(
        driverId = dto.driverId,
        currency = dto.currency,
        from = dto.from,
        to = dto.to,
        days = dto.days.map {
            DailyEarnings(
                date = it.date,
                trips = it.trips,
                paymentAuthorizedTrips = it.paymentAuthorizedTrips,
                capturedTrips = it.capturedTrips,
                grossFareMinor = it.grossFareMinor,
                tipsMinor = it.tipsMinor,
                totalMinor = it.totalMinor
            )
        }
    )
}
