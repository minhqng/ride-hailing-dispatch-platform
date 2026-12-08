package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.CashCollectionDto
import dev.ridehailing.mobile.data.remote.dto.DriverDailyEarningsDto
import dev.ridehailing.mobile.data.remote.dto.DriverEarningsSummaryDto
import dev.ridehailing.mobile.data.remote.dto.DriverEarningsTripDto
import dev.ridehailing.mobile.data.remote.dto.DriverEarningsTripPageDto
import dev.ridehailing.mobile.data.remote.dto.RideHistoryItemDto
import dev.ridehailing.mobile.data.remote.dto.RideHistoryPageDto
import dev.ridehailing.mobile.data.remote.dto.RideRatingDto
import dev.ridehailing.mobile.data.remote.dto.RideReceiptDto
import dev.ridehailing.mobile.domain.driver.DailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverDailyEarnings
import dev.ridehailing.mobile.domain.driver.DriverEarningsSummary
import dev.ridehailing.mobile.domain.driver.DriverEarningsTrip
import dev.ridehailing.mobile.domain.driver.DriverEarningsTripPage
import dev.ridehailing.mobile.domain.driver.ServiceTierEarnings
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.CashCollectionRecord
import dev.ridehailing.mobile.domain.trip.RideHistoryItem
import dev.ridehailing.mobile.domain.trip.RideHistoryPage
import dev.ridehailing.mobile.domain.trip.RideRating
import dev.ridehailing.mobile.domain.trip.RideReceipt
import dev.ridehailing.mobile.domain.trip.TipStatus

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
        paymentReviewRequired = dto.payment.reviewRequired,
        driverId = dto.driverId,
        requestedAt = dto.requestedAt,
        grossBeforeDiscountMinor = dto.fare.grossBeforeDiscountMinor,
        membershipDiscountMinor = dto.fare.membershipDiscountMinor ?: dto.fare.pricing?.membershipDiscountMinor,
        minFareAdjustmentMinor = dto.fare.minFareAdjustmentMinor ?: dto.fare.pricing?.minFareAdjustmentMinor,
        taxMinor = dto.fare.taxMinor,
        taxMode = dto.fare.taxMode,
        commissionMinor = dto.fare.commissionMinor,
        driverNetMinor = dto.fare.driverNetMinor,
        tipStatus = dto.fare.tipStatus?.let(::toTipStatus),
        priceVersion = dto.fare.priceVersion ?: dto.fare.pricing?.priceVersion,
        cashCollection = dto.cashCollection?.let { toDomain(it).copy(tripId = dto.tripId, currency = dto.fare.currency) },
        cashCollected = dto.cashCollected,
        cashCollectedAt = dto.cashCollectedAt,
        onlinePaid = dto.onlinePaid,
        onlinePaidAt = dto.onlinePaidAt,
        arrivedAt = dto.arrivedAt,
        completedAt = dto.completedAt,
        rating = dto.rating?.let(::toDomain)
    )

    /**
     * Wire `tipStatus` → [TipStatus]. An unknown value maps to null: the UI
     * then makes no claim about collection instead of inventing one.
     */
    fun toTipStatus(wire: String): TipStatus? = when (wire.uppercase()) {
        "NONE" -> TipStatus.NONE
        "RECORDED_NOT_COLLECTED" -> TipStatus.RECORDED_NOT_COLLECTED
        "OUT_OF_BAND" -> TipStatus.OUT_OF_BAND
        else -> null
    }

    fun toDomain(dto: CashCollectionDto): CashCollectionRecord = CashCollectionRecord(
        tripId = dto.tripId ?: "",
        collectedAmountMinor = dto.collectedAmountMinor,
        currency = dto.currency,
        confirmedAt = dto.confirmedAt,
        confirmedByDriverId = dto.confirmedByDriverId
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
        taxMinor = dto.taxMinor,
        commissionMinor = dto.commissionMinor,
        driverNetMinor = dto.driverNetMinor,
        netTotalMinor = dto.netTotalMinor,
        legacyTrips = dto.legacyTrips,
        byServiceTier = dto.byServiceTier.map {
            ServiceTierEarnings(
                serviceTier = it.serviceTier,
                trips = it.trips,
                grossFareMinor = it.grossFareMinor,
                tipsMinor = it.tipsMinor,
                totalMinor = it.totalMinor,
                taxMinor = it.taxMinor,
                commissionMinor = it.commissionMinor,
                driverNetMinor = it.driverNetMinor,
                netTotalMinor = it.netTotalMinor,
                legacyTrips = it.legacyTrips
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
                totalMinor = it.totalMinor,
                taxMinor = it.taxMinor,
                commissionMinor = it.commissionMinor,
                driverNetMinor = it.driverNetMinor,
                netTotalMinor = it.netTotalMinor,
                legacyTrips = it.legacyTrips
            )
        }
    )

    fun toDomain(dto: DriverEarningsTripPageDto): DriverEarningsTripPage = DriverEarningsTripPage(
        items = dto.items.map(::toDomain),
        nextCursor = dto.nextCursor
    )

    fun toDomain(dto: DriverEarningsTripDto): DriverEarningsTrip = DriverEarningsTrip(
        tripId = dto.tripId,
        completedAt = dto.completedAt,
        serviceTier = dto.serviceTier,
        paymentMethod = dto.paymentMethod,
        fareMinor = dto.fareMinor,
        taxMinor = dto.taxMinor,
        commissionMinor = dto.commissionMinor,
        driverNetMinor = dto.driverNetMinor,
        tipMinor = dto.tipMinor,
        tipStatus = dto.tipStatus?.let(::toTipStatus),
        paymentStatus = dto.paymentStatus,
        cashConfirmed = dto.cashConfirmed,
        priceVersion = dto.priceVersion,
        currency = dto.currency
    )
}
