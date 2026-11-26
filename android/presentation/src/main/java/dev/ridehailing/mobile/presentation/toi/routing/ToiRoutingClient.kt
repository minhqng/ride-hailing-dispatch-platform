package dev.ridehailing.mobile.presentation.toi.routing

import dev.ridehailing.mobile.domain.map.GeoPoint
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** A routed polyline plus the summary reported by Valhalla. */
data class ToiRoute(
    val points: List<GeoPoint>,
    val distanceKm: Double,
    val durationSeconds: Double,
)

/** One source/target matrix result. */
data class ToiMatrixCell(
    val timeSeconds: Double,
    val distanceKm: Double,
)

/** Row-major Valhalla matrix: one row per source, one cell per target. */
data class ToiMatrix(
    val rows: List<List<ToiMatrixCell>>,
)

/** Where the demo sends routing requests. */
enum class ToiRoutingMode {
    /**
     * Authenticated Gateway proxy (`/routing/{action}`). Requires a Rider or
     * Driver bearer token; without one the client fails closed before any request.
     */
    Gateway,

    /**
     * Direct Valhalla (`:8002`) for an explicitly configured local-only stack.
     * Never selected implicitly: no token is sent in this mode.
     */
    LocalValhalla,
}

/** One POST handed to a [ToiRoutingTransport]; headers are never logged. */
data class ToiRoutingRequest(
    val url: String,
    val body: String,
    val headers: Map<String, String>,
    val connectTimeoutMillis: Int,
    val readTimeoutMillis: Int,
) {
    /** Redacts header and body values so accidental logging cannot leak a token. */
    override fun toString(): String =
        "ToiRoutingRequest(url=$url, headerNames=${headers.keys})"
}

/** Raw HTTP status/body; non-2xx bodies stay unparsed until error mapping. */
data class ToiRoutingResponse(
    val statusCode: Int,
    val body: String,
)

/**
 * HTTP seam used by [ToiRoutingClient]. Production uses
 * [HttpUrlConnectionToiRoutingTransport]; unit tests substitute a fake so no
 * socket is opened.
 */
fun interface ToiRoutingTransport {
    fun execute(request: ToiRoutingRequest): ToiRoutingResponse
}

/** Default [HttpURLConnection] transport. */
object HttpUrlConnectionToiRoutingTransport : ToiRoutingTransport {
    override fun execute(request: ToiRoutingRequest): ToiRoutingResponse {
        val connection = URL(request.url).openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = request.connectTimeoutMillis
            connection.readTimeout = request.readTimeoutMillis
            connection.doOutput = true
            request.headers.forEach { (name, value) ->
                connection.setRequestProperty(name, value)
            }
            connection.outputStream.use { it.write(request.body.toByteArray(Charsets.UTF_8)) }

            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = stream
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()
            ToiRoutingResponse(statusCode = status, body = body)
        } finally {
            connection.disconnect()
        }
    }
}

/** Stable, non-secret routing failure surfaced to the demo UI. */
class ToiRoutingException(
    message: String,
    val statusCode: Int = 0,
    val code: String = "ROUTING_ERROR",
    val retryDirective: String? = null,
) : Exception(message)

/**
 * Minimal debug-demo routing client. The default is the authenticated Gateway
 * proxy (`http://10.0.2.2:8080/routing` on the emulator), which forwards
 * `/route`, `/sources_to_targets` and `/trace_route` to Valhalla unchanged.
 *
 * A Rider or Driver token is supplied through the constructor or per call and
 * sent as `Authorization: Bearer ...`; tokens are never logged. Without a token
 * the Gateway mode fails closed, so callers keep their bundled fallback
 * geometry. The direct `:8002` service is reachable only by explicitly setting
 * [ToiRoutingMode.LocalValhalla] and a Valhalla base URL.
 *
 * Every call returns a [Result] and never throws for transport/parse errors.
 */
class ToiRoutingClient(
    baseUrl: String = DEFAULT_BASE_URL,
    private val mode: ToiRoutingMode = ToiRoutingMode.Gateway,
    private val bearerToken: String? = null,
    private val connectTimeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
    private val readTimeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
    private val transport: ToiRoutingTransport = HttpUrlConnectionToiRoutingTransport,
) {
    private val baseUrl = normalizeRoutingBaseUrl(baseUrl)

    suspend fun route(
        pickup: GeoPoint,
        dropoff: GeoPoint,
        token: String? = null,
    ): Result<ToiRoute> =
        post("/route", buildRouteRequest(pickup, dropoff), token)
            .mapCatching(::parseTripResponse)

    /**
     * Valhalla `sources_to_targets` matrix. Not wired to UI yet; exposed for
     * the demo's future ETA/pickup-distance experiments.
     */
    suspend fun matrix(
        sources: List<GeoPoint>,
        targets: List<GeoPoint>,
        token: String? = null,
    ): Result<ToiMatrix> {
        if (sources.isEmpty() || targets.isEmpty()) {
            return Result.failure(IllegalArgumentException("Matrix needs at least one source and target"))
        }
        return post("/sources_to_targets", buildMatrixRequest(sources, targets), token)
            .mapCatching(::parseMatrixResponse)
    }

    /**
     * Valhalla map matching. Not wired to UI yet; exposed so the demo can later
     * snap recorded traces onto the road network.
     */
    suspend fun traceRoute(
        points: List<GeoPoint>,
        token: String? = null,
    ): Result<ToiRoute> {
        if (points.isEmpty()) {
            return Result.failure(IllegalArgumentException("Trace needs at least one point"))
        }
        return post("/trace_route", buildTraceRequest(points), token)
            .mapCatching(::parseTripResponse)
    }

    private suspend fun post(
        path: String,
        body: String,
        token: String?,
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val gateway = mode == ToiRoutingMode.Gateway
            val authToken = if (gateway) normalizeToken(token ?: bearerToken) else null
            if (gateway && authToken == null) {
                return@withContext Result.failure(
                    ToiRoutingException(
                        message = "Gateway routing requires a Rider or Driver token.",
                        code = CODE_TOKEN_REQUIRED,
                        retryDirective = "DO_NOT_RETRY",
                    ),
                )
            }

            val headers = buildMap {
                put("Content-Type", "application/json; charset=utf-8")
                put("Accept", "application/json")
                // Direct Valhalla is internal and unauthenticated; never leak a
                // token to it, even if one was configured on this instance.
                if (authToken != null) put("Authorization", "Bearer $authToken")
            }
            val response = transport.execute(
                ToiRoutingRequest(
                    url = baseUrl + path,
                    body = body,
                    headers = headers,
                    connectTimeoutMillis = connectTimeoutMillis,
                    readTimeoutMillis = readTimeoutMillis,
                ),
            )
            if (response.statusCode in 200..299) {
                Result.success(response.body)
            } else {
                Result.failure(response.toRoutingFailure())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Maps Gateway 503/504 envelopes (and forwarded 4xx bodies) to a stable
     * failure. Only the envelope message/code is surfaced; the raw body is not
     * copied into the exception.
     */
    private fun ToiRoutingResponse.toRoutingFailure(): ToiRoutingException {
        val envelope = runCatching {
            valhallaJson.parseToJsonElement(body).jsonObject
        }.getOrNull()
        val envelopeCode = envelope?.get("code")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
        val envelopeMessage = envelope?.get("message")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
        val retryDirective = envelope?.get("retryDirective")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
        val fallbackMessage = when (statusCode) {
            503 -> "Gateway routing is unavailable."
            504 -> "Gateway routing timed out."
            else -> "Routing request failed (HTTP $statusCode)."
        }
        return ToiRoutingException(
            message = envelopeMessage ?: fallbackMessage,
            statusCode = statusCode,
            code = envelopeCode ?: "HTTP_$statusCode",
            retryDirective = retryDirective,
        )
    }

    private fun buildRouteRequest(pickup: GeoPoint, dropoff: GeoPoint): String =
        buildJsonObject {
            put(
                "locations",
                buildJsonArray {
                    add(locationJson(pickup))
                    add(locationJson(dropoff))
                },
            )
            put("costing", "auto")
            put("units", "kilometers")
            put("language", "vi-VN")
        }.toString()

    private fun buildMatrixRequest(
        sources: List<GeoPoint>,
        targets: List<GeoPoint>,
    ): String = buildJsonObject {
        put("sources", pointsJson(sources))
        put("targets", pointsJson(targets))
        put("costing", "auto")
        put("units", "kilometers")
    }.toString()

    private fun buildTraceRequest(points: List<GeoPoint>): String =
        buildJsonObject {
            put("shape", pointsJson(points))
            put("costing", "auto")
            put("shape_match", "map_snap")
            put("units", "kilometers")
        }.toString()

    private fun pointsJson(points: List<GeoPoint>): JsonArray =
        buildJsonArray {
            points.forEach { add(locationJson(it)) }
        }

    private fun locationJson(point: GeoPoint): JsonObject =
        buildJsonObject {
            put("lat", point.latitude)
            put("lon", point.longitude)
        }

    companion object {
        /** Authenticated Gateway proxy from the Android emulator host loopback. */
        const val DEFAULT_BASE_URL: String = "http://10.0.2.2:8080/routing"

        /** Loopback base for a physical device after `adb reverse tcp:8080 tcp:8080`. */
        const val LOOPBACK_BASE_URL: String = "http://127.0.0.1:8080/routing"

        /** Direct Valhalla base for explicit [ToiRoutingMode.LocalValhalla] use only. */
        const val DEFAULT_VALHALLA_BASE_URL: String = "http://10.0.2.2:8002"

        const val DEFAULT_TIMEOUT_MILLIS: Int = 9_000
        const val CODE_TOKEN_REQUIRED: String = "ROUTING_TOKEN_REQUIRED"
    }
}

private fun normalizeRoutingBaseUrl(raw: String): String {
    val value = raw.trim().trimEnd('/')
    require(value.isNotEmpty()) { "Routing base URL must not be blank" }
    require(value.startsWith("http://") || value.startsWith("https://")) {
        "Routing base URL must use http or https"
    }
    return value
}

/** Trims a token and rejects header injection; never includes it in errors. */
private fun normalizeToken(raw: String?): String? {
    val value = raw?.trim().orEmpty()
    if (value.isEmpty()) return null
    require('\r' !in value && '\n' !in value) {
        "Routing token contains invalid characters"
    }
    return value
}

private val valhallaJson = Json { ignoreUnknownKeys = true }

/** Parses a `/route` or `/trace_route` response into drawable coordinates. */
internal fun parseTripResponse(body: String): ToiRoute {
    val root = valhallaJson.parseToJsonElement(body).jsonObject
    val trip = root.requiredObject("trip")
    val summary = trip.requiredObject("summary")
    val legs = trip.requiredArray("legs")
    require(legs.isNotEmpty()) { "Valhalla response has no legs" }

    val shape = legs.first().jsonObject.requiredString("shape")
    val points = decodePolyline6(shape)
    require(points.isNotEmpty()) { "Valhalla response has no route geometry" }

    val distanceKm = summary.requiredDouble("length")
    val durationSeconds = summary.requiredDouble("time")
    require(distanceKm >= 0.0) { "Valhalla distance must not be negative" }
    require(durationSeconds >= 0.0) { "Valhalla duration must not be negative" }

    return ToiRoute(
        points = points,
        distanceKm = distanceKm,
        durationSeconds = durationSeconds,
    )
}

internal fun parseMatrixResponse(body: String): ToiMatrix {
    val root = valhallaJson.parseToJsonElement(body).jsonObject
    val rows = root.requiredArray("sources_to_targets").map { rowElement ->
        rowElement.jsonArray.map { cellElement ->
            val cell = cellElement.jsonObject
            ToiMatrixCell(
                timeSeconds = cell.requiredDouble("time"),
                distanceKm = cell.requiredDouble("distance"),
            )
        }
    }
    require(rows.isNotEmpty() && rows.all { it.isNotEmpty() }) {
        "Valhalla matrix response is empty"
    }
    return ToiMatrix(rows = rows)
}

/**
 * Decodes a Valhalla polyline (precision 6) into validated [GeoPoint]s.
 * Malformed or out-of-range coordinates throw; the public client converts
 * that into a failed [Result] so screens retain their fallback route.
 */
internal fun decodePolyline6(encoded: String): List<GeoPoint> {
    require(encoded.isNotEmpty()) { "Encoded polyline is empty" }

    val points = ArrayList<GeoPoint>()
    var index = 0
    var latitude = 0L
    var longitude = 0L

    while (index < encoded.length) {
        val (latDelta, afterLatitude) = decodePolylineValue(encoded, index)
        index = afterLatitude
        val (lonDelta, afterLongitude) = decodePolylineValue(encoded, index)
        index = afterLongitude

        latitude += latDelta
        longitude += lonDelta
        val lat = latitude / POLYLINE_PRECISION
        val lon = longitude / POLYLINE_PRECISION
        require(lat.isFinite() && lon.isFinite()) { "Polyline produced a non-finite point" }
        points += GeoPoint(latitude = lat, longitude = lon)
    }
    return points
}

private fun decodePolylineValue(encoded: String, startIndex: Int): Pair<Long, Int> {
    var index = startIndex
    var result = 0L
    var shift = 0
    var byte: Int

    do {
        require(index < encoded.length) { "Truncated polyline" }
        byte = encoded[index++].code - 63
        require(byte in 0..63) { "Invalid polyline character" }
        result = result or ((byte and 0x1f).toLong() shl shift)
        shift += 5
        require(shift <= 60) { "Polyline delta is too large" }
    } while (byte >= 0x20)

    val value = if (result and 1L != 0L) (result shr 1).inv() else result shr 1
    return value to index
}

private fun JsonObject.requiredObject(key: String): JsonObject =
    this[key]?.jsonObject ?: throw IllegalArgumentException("Missing '$key' object")

private fun JsonObject.requiredArray(key: String): JsonArray =
    this[key]?.jsonArray ?: throw IllegalArgumentException("Missing '$key' array")

private fun JsonObject.requiredString(key: String): String =
    this[key]?.jsonPrimitive?.contentOrNull
        ?: throw IllegalArgumentException("Missing '$key' string")

private fun JsonObject.requiredDouble(key: String): Double {
    val value = this[key]?.jsonPrimitive?.doubleOrNull
        ?: throw IllegalArgumentException("Missing '$key' number")
    require(value.isFinite()) { "Non-finite '$key' number" }
    return value
}

private const val POLYLINE_PRECISION: Double = 1_000_000.0
