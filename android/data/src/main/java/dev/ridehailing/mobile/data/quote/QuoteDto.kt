package dev.ridehailing.mobile.data.quote

import dev.ridehailing.mobile.data.remote.dto.GeoDto
import kotlinx.serialization.Serializable

/**
 * `POST /quotes` request body (RideQuoteEndpoints.cs).
 * Rider identity is derived from auth context and never travels in the body.
 */
@Serializable
data class CreateQuoteRequestDto(
    val pickup: GeoDto,
    val dropoff: GeoDto,
    /** Ordered intermediate stops; empty keeps the legacy two-point request. */
    val stops: List<GeoDto> = emptyList(),
    val serviceTier: String? = null,
    val paymentMethod: String? = null,
    val promoCode: String? = null
)

/**
 * `POST /quotes` response. Timestamps stay strings at the wire boundary; the
 * mapper owns tolerant ISO-8601 parsing.
 */
@Serializable
data class RideQuoteDto(
    val quoteId: String,
    val fare: QuoteFareDto,
    val distanceKm: Double,
    val etaMinutes: Int,
    val expiresAt: String,
    val quoteVersion: String,
    val pricing: QuotePricingDto,
    val promoCode: String? = null,
    val distanceSource: String = "",
    val stops: List<GeoDto> = emptyList()
)

@Serializable
data class QuoteFareDto(
    val amountMinor: Long,
    val currency: String,
    val priceVersion: String,
    val frozenAt: String
)

/**
 * Additive pricing projection. Promo and membership fields are nullable so a
 * quote without a promo or a membership projection maps without inventing a
 * tier or discount.
 */
@Serializable
data class QuotePricingDto(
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
    val promoCode: String? = null,
    val promoDiscountMinor: Long = 0L,
    val taxMinor: Long,
    val taxMode: String,
    val commissionMinor: Long,
    val driverNetMinor: Long,
    val totalMinor: Long,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val distanceSource: String,
    val membershipTier: String? = null,
    val membershipDiscountMinor: Long? = null
)
