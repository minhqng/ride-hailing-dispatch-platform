package dev.ridehailing.mobile.data.quote

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.RideQuote
import dev.ridehailing.mobile.domain.trip.RideQuotePricing
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

/**
 * Pure wire-to-domain mapping for a server-owned quote.
 *
 * No amount is defaulted or derived here: every monetary value comes from the
 * payload. Optional promo/membership fields stay absent rather than being
 * replaced with a synthetic code, tier or discount.
 */
object QuoteMapper {

    fun toDomain(dto: RideQuoteDto): RideQuote = RideQuote(
        quoteId = dto.quoteId,
        fareAmountMinor = dto.fare.amountMinor,
        currency = dto.fare.currency,
        priceVersion = dto.fare.priceVersion,
        frozenAt = parseInstant(dto.fare.frozenAt),
        distanceKm = dto.distanceKm,
        etaMinutes = dto.etaMinutes,
        expiresAt = parseInstant(dto.expiresAt),
        quoteVersion = dto.quoteVersion,
        pricing = toDomain(dto.pricing),
        promoCode = dto.promoCode?.takeIf { it.isNotBlank() },
        distanceSource = dto.distanceSource,
        stops = dto.stops.map { GeoPoint(latitude = it.latitude, longitude = it.longitude) }
    )

    fun toDomain(dto: QuotePricingDto): RideQuotePricing = RideQuotePricing(
        priceVersion = dto.priceVersion,
        currency = dto.currency,
        baseMinor = dto.baseMinor,
        distanceMinor = dto.distanceMinor,
        timeMinor = dto.timeMinor,
        bookingMinor = dto.bookingMinor,
        tollMinor = dto.tollMinor,
        parkingMinor = dto.parkingMinor,
        waitingMinor = dto.waitingMinor,
        subtotalMinor = dto.subtotalMinor,
        minFareAdjustmentMinor = dto.minFareAdjustmentMinor,
        surgeMinor = dto.surgeMinor,
        surgeMultiplier = dto.surgeMultiplier,
        promoCode = dto.promoCode?.takeIf { it.isNotBlank() },
        promoDiscountMinor = dto.promoDiscountMinor,
        taxMinor = dto.taxMinor,
        taxMode = dto.taxMode,
        commissionMinor = dto.commissionMinor,
        driverNetMinor = dto.driverNetMinor,
        totalMinor = dto.totalMinor,
        distanceMeters = dto.distanceMeters,
        durationSeconds = dto.durationSeconds,
        distanceSource = dto.distanceSource,
        membershipTier = dto.membershipTier?.takeIf { it.isNotBlank() },
        membershipDiscountMinor = dto.membershipDiscountMinor ?: 0L
    )

    /**
     * Accepts the .NET serializer's ISO-8601 variants: `Z`, numeric offset,
     * fractional seconds and a zone-less UTC fallback.
     */
    fun parseInstant(raw: String): Instant {
        val value = raw.trim()
        return runCatching { OffsetDateTime.parse(value).toInstant() }
            .recoverCatching { Instant.parse(value) }
            .recoverCatching { LocalDateTime.parse(value).toInstant(ZoneOffset.UTC) }
            .getOrElse { throw IllegalArgumentException("Invalid ISO-8601 timestamp: $raw", it) }
    }
}
