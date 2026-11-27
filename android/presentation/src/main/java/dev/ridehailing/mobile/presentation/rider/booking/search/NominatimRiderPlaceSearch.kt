package dev.ridehailing.mobile.presentation.rider.booking.search

import dev.ridehailing.mobile.domain.map.GeoPoint
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One real OpenStreetMap search hit; latitude/longitude are WGS84 degrees. */
data class RiderPlaceSuggestion(
    val displayName: String,
    val latitude: Double,
    val longitude: Double,
) {
    val point: GeoPoint
        get() = GeoPoint(latitude = latitude, longitude = longitude)

    /** Compact human label (first address parts), never raw coordinates. */
    val label: String
        get() = riderCompactPlaceLabel(displayName)
}

/**
 * Production place-search seam for the Rider destination field. The real
 * implementation queries OpenStreetMap Nominatim; tests substitute a fake so
 * no socket is ever opened and no curated fallback can leak into production.
 */
interface RiderPlaceSearch {
    suspend fun search(
        query: String,
        limit: Int = DEFAULT_SEARCH_LIMIT,
    ): Result<List<RiderPlaceSuggestion>>

    suspend fun reverse(latitude: Double, longitude: Double): Result<String>

    companion object {
        const val DEFAULT_SEARCH_LIMIT = 5
    }
}

/**
 * OpenStreetMap Nominatim client used by the production Rider booking form.
 * A proper User-Agent is mandatory by the public usage policy, every request
 * is bounded to five seconds, and searches are restricted to Vietnam with at
 * most five hits. Queries and responses are never logged.
 */
class NominatimRiderPlaceSearch(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val timeoutMillis: Int = TIMEOUT_MILLIS,
    private val httpGet: (url: String, timeoutMillis: Int) -> Pair<Int, String> = ::riderHttpGet,
) : RiderPlaceSearch {

    override suspend fun search(
        query: String,
        limit: Int,
    ): Result<List<RiderPlaceSuggestion>> = execute {
        val text = query.trim()
        if (text.isEmpty()) return@execute emptyList()
        val boundedLimit = limit.coerceIn(1, RiderPlaceSearch.DEFAULT_SEARCH_LIMIT)
        val url = buildString {
            append(baseUrl.trimEnd('/'))
            append("/search?format=jsonv2")
            append("&limit=").append(boundedLimit)
            append("&countrycodes=vn")
            append("&accept-language=vi")
            append("&q=").append(URLEncoder.encode(text, Charsets.UTF_8.name()))
        }
        val (statusCode, body) = request(url)
        if (statusCode !in 200..299) {
            throw IllegalStateException("Nominatim search failed ($statusCode)")
        }
        riderParseNominatimSearch(body)
    }

    override suspend fun reverse(latitude: Double, longitude: Double): Result<String> = execute {
        require(latitude.isFinite() && latitude in -90.0..90.0) { "Invalid latitude" }
        require(longitude.isFinite() && longitude in -180.0..180.0) { "Invalid longitude" }
        val url = buildString {
            append(baseUrl.trimEnd('/'))
            append("/reverse?format=jsonv2&zoom=18&addressdetails=1&accept-language=vi")
            append("&lat=").append(String.format(Locale.US, "%.6f", latitude))
            append("&lon=").append(String.format(Locale.US, "%.6f", longitude))
        }
        val (statusCode, body) = request(url)
        if (statusCode !in 200..299) {
            throw IllegalStateException("Nominatim reverse failed ($statusCode)")
        }
        riderParseNominatimReverse(body)
            ?: throw IllegalStateException("Nominatim returned no address")
    }

    private suspend fun request(url: String): Pair<Int, String> = withContext(Dispatchers.IO) {
        httpGet(url, timeoutMillis)
    }

    private suspend fun <T> execute(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://nominatim.openstreetmap.org"
        const val USER_AGENT = "ToiRide/1.0 (production rider booking; contact: support@toi.app)"
        const val TIMEOUT_MILLIS = 5_000
    }
}

private fun riderHttpGet(url: String, timeoutMillis: Int): Pair<Int, String> {
    val connection = URL(url).openConnection() as HttpURLConnection
    return try {
        connection.requestMethod = "GET"
        connection.connectTimeout = timeoutMillis
        connection.readTimeout = timeoutMillis
        connection.setRequestProperty("User-Agent", NominatimRiderPlaceSearch.USER_AGENT)
        connection.setRequestProperty("Accept", "application/json")
        val statusCode = connection.responseCode
        val stream = if (statusCode in 200..299) {
            connection.inputStream
        } else {
            connection.errorStream
        }
        val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        statusCode to body
    } finally {
        connection.disconnect()
    }
}

@Serializable
private data class RiderNominatimSearchItem(
    val display_name: String = "",
    val lat: String = "",
    val lon: String = "",
)

@Serializable
private data class RiderNominatimReverseItem(
    val display_name: String? = null,
    val error: String? = null,
)

internal val riderGeocodeJson = Json { ignoreUnknownKeys = true }

/**
 * Parses the `jsonv2` search array. Malformed entries and non-finite or
 * out-of-range coordinates are dropped instead of rendering an unusable hit.
 * An empty body yields an empty list; structurally invalid JSON throws so the
 * caller can distinguish "no results" from "request failed".
 */
internal fun riderParseNominatimSearch(body: String): List<RiderPlaceSuggestion> {
    if (body.isBlank()) return emptyList()
    val items = riderGeocodeJson.decodeFromString<List<RiderNominatimSearchItem>>(body)
    return items.mapNotNull { item ->
        val lat = item.lat.toDoubleOrNull()
        val lon = item.lon.toDoubleOrNull()
        val name = item.display_name.trim()
        if (name.isEmpty() || lat == null || lon == null) return@mapNotNull null
        if (!lat.isFinite() || !lon.isFinite()) return@mapNotNull null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return@mapNotNull null
        RiderPlaceSuggestion(displayName = name, latitude = lat, longitude = lon)
    }.take(RiderPlaceSearch.DEFAULT_SEARCH_LIMIT)
}

/** Returns a compact human label, or null when Nominatim reported an error. */
internal fun riderParseNominatimReverse(body: String): String? {
    if (body.isBlank()) return null
    val item = riderGeocodeJson.decodeFromString<RiderNominatimReverseItem>(body)
    if (!item.error.isNullOrBlank()) return null
    val label = item.display_name?.trim().orEmpty()
    return label.takeIf { it.isNotEmpty() }
}

/**
 * Nominatim display names are long ("Tên, số nhà, đường, phường, quận, thành
 * phố, Việt Nam"). Keep the first [maxParts] comma-separated parts so the
 * booking cards stay readable; an empty input is returned unchanged.
 */
fun riderCompactPlaceLabel(raw: String, maxParts: Int = 3): String {
    val cleaned = raw.trim().replace(Regex("\\s+"), " ")
    if (cleaned.isEmpty() || maxParts <= 0) return cleaned
    return cleaned.split(',')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .take(maxParts)
        .joinToString(", ")
}
