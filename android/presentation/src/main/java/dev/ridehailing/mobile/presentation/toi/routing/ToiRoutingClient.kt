package dev.ridehailing.mobile.presentation.toi.routing

import dev.ridehailing.mobile.domain.map.GeoPoint
import java.io.IOException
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

/**
 * Minimal debug-demo client for the self-hosted Valhalla routing service.
 * Pure Kotlin + [HttpURLConnection]; no production repository depends on it.
 *
 * Every call returns a [Result] and never throws for transport/parse errors.
 * Callers keep their fallback geometry when the service is unavailable.
 */
class ToiRoutingClient(
    baseUrl: String = DEFAULT_BASE_URL,
    private val connectTimeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
    private val readTimeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
) {
    private val baseUrl = baseUrl.trimEnd('/')

    suspend fun route(pickup: GeoPoint, dropoff: GeoPoint): Result<ToiRoute> =
        post("/route", buildRouteRequest(pickup, dropoff))
            .mapCatching(::parseTripResponse)

    /**
     * Valhalla `sources_to_targets` matrix. Not wired to UI yet; exposed for
     * the demo's future ETA/pickup-distance experiments.
     */
    suspend fun matrix(
        sources: List<GeoPoint>,
        targets: List<GeoPoint>,
    ): Result<ToiMatrix> {
        if (sources.isEmpty() || targets.isEmpty()) {
            return Result.failure(IllegalArgumentException("Matrix needs at least one source and target"))
        }
        return post("/sources_to_targets", buildMatrixRequest(sources, targets))
            .mapCatching(::parseMatrixResponse)
    }

    /**
     * Valhalla map matching. Not wired to UI yet; exposed so the demo can later
     * snap recorded traces onto the road network.
     */
    suspend fun traceRoute(points: List<GeoPoint>): Result<ToiRoute> {
        if (points.isEmpty()) {
            return Result.failure(IllegalArgumentException("Trace needs at least one point"))
        }
        return post("/trace_route", buildTraceRequest(points))
            .mapCatching(::parseTripResponse)
    }

    private suspend fun post(path: String, body: String): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                Result.success(executePost(path, body))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private fun executePost(path: String, body: String): String {
        val connection = URL(baseUrl + path).openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.connectTimeout = connectTimeoutMillis
            connection.readTimeout = readTimeoutMillis
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }

            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()
            if (status !in 200..299) {
                throw IOException("Valhalla HTTP $status: ${response.take(180)}")
            }
            response
        } finally {
            connection.disconnect()
        }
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
        const val DEFAULT_BASE_URL: String = "http://10.0.2.2:8002"
        const val DEFAULT_TIMEOUT_MILLIS: Int = 8_000
    }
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
