package dev.ridehailing.mobile.presentation.toi.backend

import dev.ridehailing.mobile.domain.map.GeoPoint
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Debug-only connection details injected through Intent extras. Tokens are
 * never persisted or logged; the demo only holds them for the Activity process.
 */
data class ToiBackendSession(
    val gateway: String,
    val riderToken: String,
    val driverToken: String,
    val driverId: String,
    val driverSessionEpoch: Long,
    val driverSessionId: String,
) {
    val isConfigured: Boolean
        get() = gateway.isNotBlank() &&
            riderToken.isNotBlank() &&
            driverToken.isNotBlank()
}

/** Wire geo point; mirrors TripContracts GeoDto. */
@Serializable
data class ToiBackendGeo(
    val latitude: Double,
    val longitude: Double,
) {
    fun toGeoPoint(): GeoPoint = GeoPoint(latitude = latitude, longitude = longitude)
}

/** Wire fare; mirrors TripContracts FareDto. */
@Serializable
data class ToiBackendFare(
    val amountMinor: Long,
    val currency: String,
    val priceVersion: String? = null,
    val frozenAt: String? = null,
)

/**
 * Advisory fare preview; mirrors RideQuoteDto. A quote is never a reservation
 * or price lock and is not sent back to CreateRide by this client.
 */
@Serializable
data class ToiBackendQuote(
    val quoteId: String,
    val fare: ToiBackendFare,
    val distanceKm: Double,
    val etaMinutes: Int,
    val expiresAt: String? = null,
    val quoteVersion: String? = null,
)

/**
 * One anonymous nearby cell. Deliberately models no driver id, plate,
 * reservation or raw coordinate: unknown wire fields are ignored.
 */
@Serializable
data class ToiBackendNearbyCell(
    val cellId: String? = null,
    val count: Int = 0,
    val distanceBucket: String? = null,
)

/** Privacy-limited nearby projection; only cells and anonymous buckets. */
@Serializable
data class ToiBackendNearbyDrivers(
    val asOf: String? = null,
    val radiusMeters: Int = 0,
    val quantizationMeters: Int = 0,
    val minimumCellCount: Int = 0,
    val countBucket: String? = null,
    val cells: List<ToiBackendNearbyCell> = emptyList(),
    val truncated: Boolean = false,
    val hintOnly: Boolean = true,
    val projection: String? = null,
)

/**
 * Canonical Trip snapshot subset used by the demo. Unknown fields are ignored
 * so newer Trip slices cannot break the debug screen.
 */
@Serializable
data class ToiBackendTrip(
    val tripId: String,
    val state: String,
    val statusVersion: Long,
    val pickup: ToiBackendGeo,
    val dropoff: ToiBackendGeo,
    val fare: ToiBackendFare? = null,
    val fareSnapshot: ToiBackendFare? = null,
    val matchingRound: Int = 0,
    val assignedDriverId: String? = null,
    val reservationId: String? = null,
    val isPaymentAuthorized: Boolean = false,
    val createdAt: String? = null,
    val lastUpdatedAt: String? = null,
    val matchingStage: String? = null,
    val matchingStatus: String? = null,
    val paymentStatus: String? = null,
    val pickupChallengeId: String? = null,
    val pickupVerificationState: String? = null,
    val pickupPinExpiresAt: String? = null,
) {
    val resolvedFare: ToiBackendFare?
        get() = fare ?: fareSnapshot
}

/** Current driver offer; mirrors Trip DriverOfferDto. */
@Serializable
data class ToiBackendOffer(
    val tripId: String,
    val reservationId: String,
    val matchingRound: Int,
    val driverVersion: Int,
    val correlationId: String? = null,
    val expiresAt: String? = null,
    val state: String? = null,
)

@Serializable
data class ToiBackendOfferReply(
    val outcome: String? = null,
    val offer: ToiBackendOffer? = null,
    val serverTime: String? = null,
)

/** Driver authority contract; mirrors DriverStateContract. */
@Serializable
data class ToiBackendDriverState(
    val driverId: String? = null,
    val status: String? = null,
    val version: Int = 0,
    val currentTripId: String? = null,
    val currentReservationId: String? = null,
    val sessionEpoch: Long = 0,
)

/** Rider pickup challenge; the clear PIN stays in memory only. */
@Serializable
data class ToiBackendPickupChallenge(
    val challengeId: String,
    val pin: String,
    val expiresAt: String? = null,
    val state: String? = null,
)

@Serializable
data class ToiBackendVerifyReply(
    val verified: Boolean = false,
    val challengeId: String? = null,
    val state: String? = null,
)

/** Accept/lifecycle outcome envelope used by the Driver authority. */
@Serializable
data class ToiBackendDriverResult(
    val outcome: String? = null,
    val version: Int? = null,
    val reason: String? = null,
)

@Serializable
private data class ToiBackendErrorEnvelope(
    val code: String? = null,
    val message: String? = null,
    val retryDirective: String? = null,
    val resourceId: String? = null,
    val remainingAttempts: Int? = null,
)

@Serializable
private data class ToiBackendCreateRideBody(
    val pickup: ToiBackendGeo,
    val dropoff: ToiBackendGeo,
)

@Serializable
private data class ToiBackendQuoteBody(
    val pickup: ToiBackendGeo,
    val dropoff: ToiBackendGeo,
    val serviceTier: String? = null,
    val paymentMethod: String? = null,
)

@Serializable
private data class ToiBackendCancelBody(
    val expectedVersion: Long,
)

@Serializable
private data class ToiBackendAcceptBody(
    val operationId: String,
    val reservationId: String,
    val matchingRound: Int,
    val expectedVersion: Int,
    val correlationId: String,
)

@Serializable
private data class ToiBackendCommandBody(
    val operationId: String,
    val reservationId: String,
    val matchingRound: Int,
    val expectedVersion: Long,
)

@Serializable
private data class ToiBackendVerifyBody(
    val challengeId: String,
    val pin: String,
)

@Serializable
private data class ToiBackendGoOnlineBody(
    val deviceSessionId: String,
    val sequenceNo: Long,
    val messageId: String,
    val lat: Double,
    val lon: Double,
    val capturedAt: String,
    val accuracyMeters: Double?,
    val sessionEpoch: Long,
)

@Serializable
private data class ToiBackendGoOfflineBody(
    val deviceSessionId: String,
    val sequenceNo: Long,
    val messageId: String,
    val sessionEpoch: Long,
)

/** One request handed to a [ToiBackendTransport]; header values are never logged. */
data class ToiBackendRequest(
    val method: String,
    val url: String,
    val body: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val connectTimeoutMillis: Int,
    val readTimeoutMillis: Int,
) {
    /** Redacts header values so accidental logging cannot leak a token. */
    override fun toString(): String =
        "ToiBackendRequest(method=$method, url=$url, headerNames=${headers.keys})"
}

/** Raw HTTP status/body; non-2xx bodies stay unparsed until error mapping. */
data class ToiBackendResponse(
    val statusCode: Int,
    val body: String,
)

/**
 * HTTP seam used by [ToiBackendClient]. Production uses
 * [HttpUrlConnectionToiBackendTransport]; unit tests substitute a fake so no
 * socket is opened.
 */
fun interface ToiBackendTransport {
    fun execute(request: ToiBackendRequest): ToiBackendResponse
}

/** Default [HttpURLConnection] transport. */
object HttpUrlConnectionToiBackendTransport : ToiBackendTransport {
    override fun execute(request: ToiBackendRequest): ToiBackendResponse {
        val connection = URL(request.url).openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = request.method
            connection.connectTimeout = request.connectTimeoutMillis
            connection.readTimeout = request.readTimeoutMillis
            request.headers.forEach { (name, value) ->
                connection.setRequestProperty(name, value)
            }
            if (request.body != null) {
                connection.doOutput = true
                connection.outputStream.use { it.write(request.body.toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()
            ToiBackendResponse(statusCode = status, body = body)
        } finally {
            connection.disconnect()
        }
    }
}

/** Stable, non-secret backend failure surfaced to the debug UI. */
class ToiBackendException(
    val code: String,
    override val message: String,
    val statusCode: Int = 0,
    val remainingAttempts: Int? = null,
) : Exception(message)

/** A PIN is valid only as exactly six ASCII digits. */
fun isValidToiPickupPin(pin: String): Boolean =
    pin.length == 6 && pin.all { it in '0'..'9' }

/**
 * Seconds left on an offer. Missing or malformed timestamps fall back to the
 * demo's original 15-second window.
 */
fun toiOfferSecondsRemaining(
    expiresAt: String?,
    nowMillis: Long = System.currentTimeMillis(),
): Int {
    val expiryMillis = expiresAt
        ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }
        ?: return 15
    return ((expiryMillis - nowMillis) / 1_000L).coerceAtLeast(0L).toInt()
}

/**
 * Minimal debug client for the real Trip/Driver services exposed by the
 * Gateway. Uses [HttpURLConnection] on [Dispatchers.IO]; every public call
 * returns a [Result] and never throws for transport/parse errors.
 *
 * The production app never constructs this class. Tokens stay inside
 * [ToiBackendSession]; no log statement prints them.
 */
class ToiBackendClient(
    private val session: ToiBackendSession,
    private val connectTimeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
    private val readTimeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
    private val transport: ToiBackendTransport = HttpUrlConnectionToiBackendTransport,
) {
    private val baseUrl = session.gateway.trim().trimEnd('/')
    private val sequenceNo = AtomicLong(0L)
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    suspend fun createRide(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        idempotencyKey: String = UUID.randomUUID().toString(),
    ): Result<ToiBackendTrip> = execute {
        require(idempotencyKey.isNotBlank()) { "Idempotency key is required" }
        val body = json.encodeToString(
            ToiBackendCreateRideBody(
                pickup = ToiBackendGeo(pickup.latitude, pickup.longitude),
                dropoff = ToiBackendGeo(dropoff.latitude, dropoff.longitude),
            ),
        )
        val response = request(
            method = "POST",
            path = "/rides",
            token = session.riderToken,
            body = body,
            idempotencyKey = idempotencyKey,
        )
        decode<ToiBackendTrip>(response)
    }

    /**
     * Advisory fare preview for the same pickup/dropoff. Failures are returned,
     * never thrown; the caller keeps its local fare. No quoteId is ever fed
     * back into [createRide].
     */
    suspend fun getQuote(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        serviceTier: String? = null,
        paymentMethod: String? = null,
    ): Result<ToiBackendQuote> = execute {
        val body = json.encodeToString(
            ToiBackendQuoteBody(
                pickup = ToiBackendGeo(pickup.latitude, pickup.longitude),
                dropoff = ToiBackendGeo(dropoff.latitude, dropoff.longitude),
                serviceTier = serviceTier?.takeIf { it.isNotBlank() },
                paymentMethod = paymentMethod?.takeIf { it.isNotBlank() },
            ),
        )
        decode<ToiBackendQuote>(
            request(
                method = "POST",
                path = "/quotes",
                token = session.riderToken,
                body = body,
                timeoutMillis = QUOTE_TIMEOUT_MILLIS,
            ),
        )
    }

    /** Anonymous nearby cells; the projection carries no driver identity. */
    suspend fun getNearbyDrivers(
        pickup: GeoPoint,
        radiusMeters: Int = DEFAULT_NEARBY_RADIUS_METERS,
    ): Result<ToiBackendNearbyDrivers> = execute {
        val radius = radiusMeters.coerceIn(MIN_NEARBY_RADIUS_METERS, MAX_NEARBY_RADIUS_METERS)
        val path = "/nearby-drivers?lat=${pickup.latitude}&lon=${pickup.longitude}" +
            "&radiusMeters=$radius"
        decode<ToiBackendNearbyDrivers>(
            request(
                method = "GET",
                path = path,
                token = session.riderToken,
                timeoutMillis = NEARBY_TIMEOUT_MILLIS,
            ),
        )
    }

    /** Returns null when the rider has no active trip (404 ACTIVE_TRIP_NOT_FOUND). */
    suspend fun getActiveRide(): Result<ToiBackendTrip?> = execute {
        val response = request("GET", "/rides/active", session.riderToken)
        if (response.statusCode == HTTP_NOT_FOUND && response.errorCode(json) == CODE_ACTIVE_TRIP_NOT_FOUND) {
            null
        } else {
            decode<ToiBackendTrip>(response)
        }
    }

    suspend fun getTrip(tripId: String): Result<ToiBackendTrip> = execute {
        require(tripId.isNotBlank()) { "tripId is required" }
        decode<ToiBackendTrip>(
            request("GET", "/rides/$tripId", session.riderToken),
        )
    }

    suspend fun cancel(tripId: String, expectedVersion: Long): Result<ToiBackendTrip> = execute {
        require(tripId.isNotBlank()) { "tripId is required" }
        require(expectedVersion >= 1L) { "expectedVersion must be positive" }
        val body = json.encodeToString(ToiBackendCancelBody(expectedVersion))
        decode<ToiBackendTrip>(
            request("POST", "/rides/$tripId/cancel", session.riderToken, body),
        )
    }

    suspend fun getPickupChallenge(tripId: String): Result<ToiBackendPickupChallenge> = execute {
        require(tripId.isNotBlank()) { "tripId is required" }
        decode<ToiBackendPickupChallenge>(
            request("GET", "/rides/$tripId/pickup-challenge", session.riderToken),
        )
    }

    /** Returns null when the Driver authority reports no current offer. */
    suspend fun getOffer(): Result<ToiBackendOffer?> = execute {
        val reply = decode<ToiBackendOfferReply>(
            request("GET", "/driver-offers/current", session.driverToken),
        )
        if (reply.outcome.equals("NONE", ignoreCase = true)) null else reply.offer
    }

    suspend fun getDriverState(): Result<ToiBackendDriverState> = execute {
        decode<ToiBackendDriverState>(
            request("GET", "/driver/state", session.driverToken),
        )
    }

    /** Driver-side active snapshot; null when no assigned non-terminal trip exists. */
    suspend fun getDriverActiveRide(): Result<ToiBackendTrip?> = execute {
        val response = request("GET", "/driver/rides/active", session.driverToken)
        if (response.statusCode == HTTP_NOT_FOUND && response.errorCode(json) == CODE_ACTIVE_TRIP_NOT_FOUND) {
            null
        } else {
            decode<ToiBackendTrip>(response)
        }
    }

    suspend fun getDriverTrip(tripId: String): Result<ToiBackendTrip> = execute {
        require(tripId.isNotBlank()) { "tripId is required" }
        decode<ToiBackendTrip>(
            request("GET", "/driver/rides/$tripId", session.driverToken),
        )
    }

    suspend fun goOnline(): Result<ToiBackendDriverState> = execute {
        require(session.driverSessionId.isNotBlank()) { "driverSessionId is required" }
        require(session.driverSessionEpoch >= 0L) { "driverSessionEpoch is invalid" }
        val body = json.encodeToString(
            ToiBackendGoOnlineBody(
                deviceSessionId = session.driverSessionId,
                sequenceNo = nextSequence(),
                messageId = UUID.randomUUID().toString(),
                lat = DEMO_DRIVER_LAT,
                lon = DEMO_DRIVER_LON,
                capturedAt = Instant.now().toString(),
                accuracyMeters = DEMO_ACCURACY_METERS,
                sessionEpoch = session.driverSessionEpoch,
            ),
        )
        decode<ToiBackendDriverState>(
            request("POST", "/driver/go-online", session.driverToken, body),
        )
    }

    suspend fun goOffline(): Result<ToiBackendDriverState> = execute {
        require(session.driverSessionId.isNotBlank()) { "driverSessionId is required" }
        require(session.driverSessionEpoch >= 0L) { "driverSessionEpoch is invalid" }
        val body = json.encodeToString(
            ToiBackendGoOfflineBody(
                deviceSessionId = session.driverSessionId,
                sequenceNo = nextSequence(),
                messageId = UUID.randomUUID().toString(),
                sessionEpoch = session.driverSessionEpoch,
            ),
        )
        decode<ToiBackendDriverState>(
            request("POST", "/driver/go-offline", session.driverToken, body),
        )
    }

    suspend fun accept(tripId: String, offer: ToiBackendOffer): Result<ToiBackendDriverResult> = execute {
        require(tripId.isNotBlank()) { "tripId is required" }
        require(offer.reservationId.isNotBlank()) { "reservationId is required" }
        require(offer.driverVersion > 0) { "driverVersion is invalid" }
        val body = json.encodeToString(
            ToiBackendAcceptBody(
                operationId = UUID.randomUUID().toString(),
                reservationId = offer.reservationId,
                matchingRound = offer.matchingRound,
                expectedVersion = offer.driverVersion,
                correlationId = offer.correlationId?.takeIf { it.isNotBlank() }
                    ?: UUID.randomUUID().toString(),
            ),
        )
        val result = decode<ToiBackendDriverResult>(
            request("POST", "/driver/trips/$tripId/accept", session.driverToken, body),
        )
        result.requireApplied("accept")
    }

    suspend fun verifyPin(
        tripId: String,
        challengeId: String,
        pin: String,
    ): Result<ToiBackendVerifyReply> = execute {
        require(tripId.isNotBlank()) { "tripId is required" }
        require(challengeId.isNotBlank()) { "challengeId is required" }
        require(isValidToiPickupPin(pin)) { "PIN must be six digits" }
        val body = json.encodeToString(ToiBackendVerifyBody(challengeId, pin))
        decode<ToiBackendVerifyReply>(
            request("POST", "/driver/rides/$tripId/pickup/verify", session.driverToken, body),
        )
    }

    suspend fun start(
        tripId: String,
        reservationId: String,
        matchingRound: Int,
        expectedVersion: Long,
    ): Result<ToiBackendTrip> = lifecycle(
        kind = "start",
        tripId = tripId,
        reservationId = reservationId,
        matchingRound = matchingRound,
        expectedVersion = expectedVersion,
    )

    suspend fun complete(
        tripId: String,
        reservationId: String,
        matchingRound: Int,
        expectedVersion: Long,
    ): Result<ToiBackendTrip> = lifecycle(
        kind = "complete",
        tripId = tripId,
        reservationId = reservationId,
        matchingRound = matchingRound,
        expectedVersion = expectedVersion,
    )

    private suspend fun lifecycle(
        kind: String,
        tripId: String,
        reservationId: String,
        matchingRound: Int,
        expectedVersion: Long,
    ): Result<ToiBackendTrip> = execute {
        require(tripId.isNotBlank()) { "tripId is required" }
        require(reservationId.isNotBlank()) { "reservationId is required" }
        require(matchingRound >= 0) { "matchingRound is invalid" }
        require(expectedVersion >= 1L) { "expectedVersion must be positive" }
        val body = json.encodeToString(
            ToiBackendCommandBody(
                operationId = UUID.randomUUID().toString(),
                reservationId = reservationId,
                matchingRound = matchingRound,
                expectedVersion = expectedVersion,
            ),
        )
        decode<ToiBackendTrip>(
            request("POST", "/driver/rides/$tripId/$kind", session.driverToken, body),
        )
    }

    private fun nextSequence(): Long = sequenceNo.getAndIncrement()

    private suspend fun <T> execute(block: suspend () -> T): Result<T> = try {
        Result.success(withContext(Dispatchers.IO) { block() })
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    private inline fun <reified T> decode(response: ToiBackendResponse): T {
        val body = response.requireSuccess(json)
        return json.decodeFromString(body)
    }

    private fun request(
        method: String,
        path: String,
        token: String,
        body: String? = null,
        idempotencyKey: String? = null,
        timeoutMillis: Int? = null,
    ): ToiBackendResponse {
        require(token.isNotBlank()) { "Authenticated token is required" }
        val headers = buildMap {
            put("Authorization", "Bearer $token")
            put("Accept", "application/json")
            if (idempotencyKey != null) put("Idempotency-Key", idempotencyKey)
            if (body != null) put("Content-Type", "application/json; charset=utf-8")
        }
        return transport.execute(
            ToiBackendRequest(
                method = method,
                url = baseUrl + path,
                body = body,
                headers = headers,
                connectTimeoutMillis = timeoutMillis ?: connectTimeoutMillis,
                readTimeoutMillis = timeoutMillis ?: readTimeoutMillis,
            ),
        )
    }

    private fun ToiBackendResponse.requireSuccess(json: Json): String {
        if (statusCode in 200..299) return body
        val envelope = runCatching {
            json.decodeFromString<ToiBackendErrorEnvelope>(body)
        }.getOrNull()
        val outcome = runCatching {
            json.decodeFromString<ToiBackendDriverResult>(body)
        }.getOrNull()?.outcome
        val code = envelope?.code ?: outcome ?: "HTTP_$statusCode"
        throw ToiBackendException(
            code = code,
            message = envelope?.message ?: "Backend request failed ($statusCode).",
            statusCode = statusCode,
            remainingAttempts = envelope?.remainingAttempts,
        )
    }

    private fun ToiBackendResponse.errorCode(json: Json): String? = runCatching {
        json.decodeFromString<ToiBackendErrorEnvelope>(body).code
    }.getOrNull()

    private fun ToiBackendDriverResult.requireApplied(operation: String): ToiBackendDriverResult {
        val outcome = outcome.orEmpty()
        if (!outcome.equals("Applied", ignoreCase = true) &&
            !outcome.equals("Replay", ignoreCase = true) &&
            !outcome.equals("ReplaySuccess", ignoreCase = true)
        ) {
            throw ToiBackendException(
                code = if (outcome.isBlank()) "UNKNOWN_OUTCOME" else outcome,
                message = reason ?: "The $operation command was not applied.",
            )
        }
        return this
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 9_000
        const val QUOTE_TIMEOUT_MILLIS = 4_000
        const val NEARBY_TIMEOUT_MILLIS = 3_000
        const val DEFAULT_NEARBY_RADIUS_METERS = 1_000
        const val MIN_NEARBY_RADIUS_METERS = 200
        const val MAX_NEARBY_RADIUS_METERS = 5_000
        const val HTTP_NOT_FOUND = 404
        const val CODE_ACTIVE_TRIP_NOT_FOUND = "ACTIVE_TRIP_NOT_FOUND"
        const val DEMO_DRIVER_LAT = 21.0245
        const val DEMO_DRIVER_LON = 105.8490
        const val DEMO_ACCURACY_METERS = 8.0
    }
}
