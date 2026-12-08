package dev.ridehailing.mobile.data.remote.dto

import kotlinx.serialization.Serializable

/** `GET /rides?limit&cursor` page (Trip RiderProductEndpoints.cs). */
@Serializable
data class RideHistoryPageDto(
    val items: List<RideHistoryItemDto> = emptyList(),
    val nextCursor: String? = null
)

@Serializable
data class RideHistoryItemDto(
    val tripId: String,
    val state: String,
    val statusVersion: Long = 0L,
    val serviceTier: String = "MOTORBIKE",
    val paymentMethod: String = "CASH",
    val pickup: GeoDto,
    val dropoff: GeoDto,
    val fare: FareDto,
    val createdAt: String,
    val lastUpdatedAt: String,
    val arrivedAt: String? = null,
    val completedAt: String? = null
)

/** `GET /rides/{tripId}/receipt` (terminal Trips only). */
@Serializable
data class RideReceiptDto(
    val tripId: String,
    val state: String,
    val serviceTier: String = "MOTORBIKE",
    val paymentMethod: String = "CASH",
    val pickup: GeoDto,
    val dropoff: GeoDto,
    val distanceKm: Double = 0.0,
    val fare: ReceiptFareDto,
    val payment: ReceiptPaymentDto,
    val driverId: String? = null,
    val requestedAt: String,
    /** Present only when a driver cash-collection attestation exists. */
    val cashCollection: CashCollectionDto? = null,
    val arrivedAt: String? = null,
    val completedAt: String? = null,
    val rating: RideRatingDto? = null,
    /** Server truth; false/null until the assigned Driver confirms collection. */
    val cashCollected: Boolean = false,
    val cashCollectedAt: String? = null,
    /** Internal mock PSP (sandbox) payment truth; absent means "not paid". */
    val onlinePaid: Boolean = false,
    val onlinePaidAt: String? = null
)

/**
 * Rider-facing receipt fare lines.
 *
 * The new financial-correctness fields are nullable so a backend that
 * predates the contract still parses: an omitted field must render as
 * absent/unknown — never as a fake zero amount. A genuine server zero stays
 * a zero; `null` vs `0` is the missing-vs-zero distinction.
 */
@Serializable
data class ReceiptFareDto(
    val fareMinor: Long,
    val tipMinor: Long = 0L,
    /** Promo discount only; membership discount is a separate field. */
    val discountMinor: Long = 0L,
    val totalMinor: Long,
    val chargedMinor: Long,
    val currency: String,
    /** Rider gross before any discount: `subtotalMinor + surgeMinor`. */
    val grossBeforeDiscountMinor: Long? = null,
    /** Frozen membership discount for the trip, top-level. */
    val membershipDiscountMinor: Long? = null,
    /** Min-fare clamp adjustment so displayed lines reconcile to [fareMinor]. */
    val minFareAdjustmentMinor: Long? = null,
    /** Informational VAT extraction; INCLUDED in every displayed amount. */
    val taxMinor: Long? = null,
    val taxMode: String? = null,
    /** Platform commission, informational transparency line. */
    val commissionMinor: Long? = null,
    /** Driver take-home from the fare, informational transparency line. */
    val driverNetMinor: Long? = null,
    /** Truthful tip status: NONE / RECORDED_NOT_COLLECTED / OUT_OF_BAND. */
    val tipStatus: String? = null,
    /** `p0-v1` rows have no breakdown; the version flag disambiguates zeros. */
    val priceVersion: String? = null,
    val pricing: ReceiptPricingDto? = null
)

@Serializable
data class ReceiptPricingDto(
    val priceVersion: String? = null,
    val membershipDiscountMinor: Long? = null,
    val minFareAdjustmentMinor: Long? = null
)

/** Driver cash-collection attestation as exposed on the receipt. */
@Serializable
data class CashCollectionDto(
    val tripId: String? = null,
    val collectedAmountMinor: Long? = null,
    val currency: String = "VND",
    val confirmedAt: String? = null,
    val confirmedByDriverId: String? = null
)

@Serializable
data class CashCollectionConfirmationDto(
    val tripId: String,
    val state: String,
    val paymentMethod: String,
    val paymentStatus: String,
    val matchingRound: Int,
    val reservationId: String,
    val cashCollection: DriverCashCollectionFactDto
)

@Serializable
data class DriverCashCollectionFactDto(
    val tripId: String,
    val collectedAmountMinor: Long,
    val currency: String,
    val confirmedAt: String,
    val confirmedByDriverId: String
)

@Serializable
data class ReceiptPaymentDto(
    val method: String,
    val authorized: Boolean,
    val status: String,
    /**
     * The trip's payment saga left the capture outcome unresolved
     * (reconciliation/retry exhausted). This is an ADDITIONAL financial state
     * beside [status], never a replacement: CASH keeps its attestation-derived
     * status. Defaults to false so a payload from a backend that predates the
     * field still parses.
     */
    val reviewRequired: Boolean = false
)

/** `POST /rides/{tripId}/rating` body/response. */
@Serializable
data class RateRideRequestDto(
    val stars: Int,
    val tipMinor: Long = 0L
)

@Serializable
data class RideRatingDto(
    val tripId: String,
    val stars: Int,
    val tipMinor: Long = 0L,
    val driverId: String = "",
    val createdAt: String
)
