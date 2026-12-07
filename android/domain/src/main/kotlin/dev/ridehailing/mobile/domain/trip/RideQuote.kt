package dev.ridehailing.mobile.domain.trip

import dev.ridehailing.mobile.domain.map.GeoPoint
import java.time.Instant

/**
 * Server-owned, short-lived price lock returned by `POST /quotes`.
 *
 * Every amount is an integer minor unit supplied by the server. The client
 * never computes, rounds or substitutes a fare; an unavailable or expired
 * quote is rendered explicitly and never as an estimate.
 *
 * [promoCode] and the membership projection are nullable because legacy or
 * unpriced quotes may omit them. A missing field stays null (or zero for the
 * discount) instead of being synthesized locally.
 */
data class RideQuote(
    val quoteId: String,
    val fareAmountMinor: Long,
    val currency: String,
    val priceVersion: String,
    val frozenAt: Instant,
    val distanceKm: Double,
    val etaMinutes: Int,
    val expiresAt: Instant,
    val quoteVersion: String,
    val pricing: RideQuotePricing,
    val promoCode: String?,
    val distanceSource: String,
    /** Ordered intermediate stops echoed by the server; empty when absent. */
    val stops: List<GeoPoint> = emptyList()
) {
    /** True at or after the server expiry instant; such a quote is not redeemable. */
    fun isExpired(now: Instant): Boolean = !now.isBefore(expiresAt)
}

/** Additive server pricing breakdown (`PricingBreakdownDto`). */
data class RideQuotePricing(
    val priceVersion: String,
    val currency: String,
    val baseMinor: Long,
    val distanceMinor: Long,
    val timeMinor: Long,
    val bookingMinor: Long,
    val tollMinor: Long,
    val parkingMinor: Long,
    val waitingMinor: Long,
    val subtotalMinor: Long,
    val minFareAdjustmentMinor: Long,
    val surgeMinor: Long,
    val surgeMultiplier: Double,
    val promoCode: String?,
    val promoDiscountMinor: Long,
    val taxMinor: Long,
    val taxMode: String,
    val commissionMinor: Long,
    val driverNetMinor: Long,
    val totalMinor: Long,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val distanceSource: String,
    val membershipTier: String?,
    val membershipDiscountMinor: Long
)

/**
 * Rider-scoped quote port. Implementations use the same authenticated
 * gateway client and canonical error envelope as [TripRepository]; failures
 * carry [dev.ridehailing.mobile.domain.error.AppErrorException] (with the
 * stable wire code when one was returned) so the UI branches on codes, not
 * message text.
 */
interface QuoteRepository {
    suspend fun getQuote(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        serviceTier: String,
        paymentMethod: String,
        promoCode: String? = null
    ): Result<RideQuote>

    /**
     * Multi-stop extension of [getQuote]. The default keeps legacy/fixture
     * implementations working without a stop, while production forwards the
     * ordered [stops] to `POST /quotes`.
     */
    suspend fun getQuoteWithStops(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        stops: List<GeoPoint>,
        serviceTier: String,
        paymentMethod: String,
        promoCode: String? = null
    ): Result<RideQuote> = getQuote(pickup, dropoff, serviceTier, paymentMethod, promoCode)
}
