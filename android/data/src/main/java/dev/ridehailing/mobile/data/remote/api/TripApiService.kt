package dev.ridehailing.mobile.data.remote.api

import dev.ridehailing.mobile.data.remote.dto.CashCollectionConfirmationDto
import dev.ridehailing.mobile.data.remote.dto.CreateRideRequestDto
import dev.ridehailing.mobile.data.remote.dto.DriverLocationDto
import dev.ridehailing.mobile.data.remote.dto.DriverProfileDto
import dev.ridehailing.mobile.data.remote.dto.PickupChallengeDto
import dev.ridehailing.mobile.data.remote.dto.PickupVerifyRequestDto
import dev.ridehailing.mobile.data.remote.dto.PickupVerifyResponseDto
import dev.ridehailing.mobile.data.remote.dto.RateRideRequestDto
import dev.ridehailing.mobile.data.remote.dto.RideHistoryPageDto
import dev.ridehailing.mobile.data.remote.dto.RideRatingDto
import dev.ridehailing.mobile.data.remote.dto.RideReceiptDto
import dev.ridehailing.mobile.data.remote.dto.SandboxPaymentDto
import dev.ridehailing.mobile.data.remote.dto.TripSnapshotDto
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * Retrofit service boundary for Trip endpoints matching Member A's published contract (A-W04 CreateRideEndpoints.cs).
 * In W3, only the GET /rides/active read path is consumed by Android for recovery (docs/04 §W3, docs/05D §7.2).
 * A-W04 adds the POST /rides CreateRide command: the Idempotency-Key header carries the caller-owned
 * stable logical-submit identity (generated once above the HTTP layer, never per-request).
 */
@kotlinx.serialization.Serializable
data class CancelTripRequestDto(val expectedVersion: Long)

@kotlinx.serialization.Serializable
data class DriverTripCommandDto(val operationId: String, val reservationId: String,
    val matchingRound: Int, val expectedVersion: Long)

@kotlinx.serialization.Serializable
data class UnableToPickupRequestDto(
    val expectedVersion: Long,
    val reservationId: String,
    val matchingRound: Int
)

/**
 * `POST /driver/rides/{tripId}/cash-collection` body.
 * [collectedAmountMinor] is optional and must
 * equal the frozen fare.
 */
@kotlinx.serialization.Serializable
data class CashCollectionConfirmRequestDto(
    val operationId: String,
    val reservationId: String,
    val matchingRound: Int,
    val expectedVersion: Long,
    val collectedAmountMinor: Long? = null
)

interface TripApiService {
    @GET("driver/rides/active")
    suspend fun getCurrentDriverTrip(): Response<TripSnapshotDto>

    @GET("driver/rides/{tripId}")
    suspend fun getDriverTripById(@Path("tripId") tripId: String): Response<TripSnapshotDto>

    @POST("driver/rides/{tripId}/start")
    suspend fun startDriverTrip(@Path("tripId") tripId: String, @Body body: DriverTripCommandDto): Response<TripSnapshotDto>

    @POST("driver/rides/{tripId}/complete")
    suspend fun completeDriverTrip(@Path("tripId") tripId: String, @Body body: DriverTripCommandDto): Response<TripSnapshotDto>

    @POST("driver/rides/{tripId}/arrived")
    suspend fun arrivedDriverTrip(@Path("tripId") tripId: String, @Body body: DriverTripCommandDto): Response<TripSnapshotDto>

    /** Records collection on a completed cash trip, idempotent by operation ID. */
    @POST("driver/rides/{tripId}/cash-collection")
    suspend fun confirmCashCollection(
        @Path("tripId") tripId: String,
        @Body body: CashCollectionConfirmRequestDto
    ): Response<CashCollectionConfirmationDto>

    /**
     * Canonical cash-collected confirmation (`POST /rides/{tripId}/cash-collected`).
     * No body: identity is derived from auth, and the Trip carries its own
     * assignment. The response is the canonical Trip snapshot with
     * `cashCollected = true`; retries are idempotent 200.
     */
    @POST("rides/{tripId}/cash-collected")
    suspend fun confirmCashCollected(@Path("tripId") tripId: String): Response<TripSnapshotDto>

    /**
     * Internal mock PSP (sandbox) session start/replay
     * (`POST /rides/{tripId}/sandbox-payment`, Rider auth). No body: identity
     * is derived from auth and the Trip carries its own assignment. Retries
     * replay the same session idempotently.
     */
    @POST("rides/{tripId}/sandbox-payment")
    suspend fun startSandboxPayment(@Path("tripId") tripId: String): Response<SandboxPaymentDto>

    /**
     * Internal mock PSP (sandbox) session read
     * (`GET /rides/{tripId}/sandbox-payment`, Rider auth). `{ "status": "NONE" }`
     * means no session exists for this Trip.
     */
    @GET("rides/{tripId}/sandbox-payment")
    suspend fun getSandboxPayment(@Path("tripId") tripId: String): Response<SandboxPaymentDto>

    @POST("rides/{tripId}/cancel")
    suspend fun cancelTrip(@Path("tripId") tripId: String,
        @Body body: CancelTripRequestDto): Response<TripSnapshotDto>

    @GET("rides/active")
    suspend fun getActiveTrip(): Response<TripSnapshotDto>

    @GET("rides/{tripId}")
    suspend fun getTripById(@Path("tripId") tripId: String): Response<TripSnapshotDto>

    /** Rider-scoped current-assignment clear PIN (A-W12-M07). */
    @GET("rides/{tripId}/pickup-challenge")
    suspend fun getPickupChallenge(@Path("tripId") tripId: String): Response<PickupChallengeDto>

    /**
     * Driver-scoped Pickup PIN verification (W12). The body carries the current
     * challenge id and PIN; assignment/session fencing is server-side.
     */
    @POST("driver/rides/{tripId}/pickup/verify")
    suspend fun verifyDriverPickup(
        @Path("tripId") tripId: String,
        @Body body: PickupVerifyRequestDto
    ): Response<PickupVerifyResponseDto>

    /**
     * Rider-scoped current-assignment device location. A live location is 200
     * with [DriverLocationDto]; no location is 404 DRIVER_LOCATION_UNAVAILABLE.
     */
    @GET("rides/{tripId}/driver-location")
    suspend fun getDriverLocation(@Path("tripId") tripId: String): Response<DriverLocationDto>

    /**
     * Rider-scoped Driver profile for the current assignment. 200 carries
     * nullable identity/vehicle fields; no profile is 404
     * DRIVER_PROFILE_UNAVAILABLE.
     */
    @GET("rides/{tripId}/driver-profile")
    suspend fun getDriverProfile(@Path("tripId") tripId: String): Response<DriverProfileDto>

    @POST("rides")
    suspend fun createRide(
        @Header("Idempotency-Key") idempotencyKey: String,
        @Body body: CreateRideRequestDto
    ): Response<TripSnapshotDto>

    @POST("rides/{tripId}/unable-to-pickup")
    suspend fun reportUnableToPickup(
        @Path("tripId") tripId: String,
        @Body body: UnableToPickupRequestDto
    ): Response<TripSnapshotDto>

    /** Rider product parity: keyset history, newest first. */
    @GET("rides")
    suspend fun getRideHistory(
        @Query("limit") limit: Int,
        @Query("cursor") cursor: String?
    ): Response<RideHistoryPageDto>

    /** Rider product parity: terminal-Trip receipt. */
    @GET("rides/{tripId}/receipt")
    suspend fun getRideReceipt(@Path("tripId") tripId: String): Response<RideReceiptDto>

    /** Rider product parity: one rating per COMPLETED owned Trip. */
    @POST("rides/{tripId}/rating")
    suspend fun rateRide(
        @Path("tripId") tripId: String,
        @Body body: RateRideRequestDto
    ): Response<RideRatingDto>
}
