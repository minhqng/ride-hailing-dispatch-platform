package dev.ridehailing.mobile.presentation.toi.geocode

import dev.ridehailing.mobile.domain.map.GeoPoint
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** One OpenStreetMap search hit; latitude/longitude are real WGS84 degrees. */
data class ToiGeocodePlace(
    val displayName: String,
    val latitude: Double,
    val longitude: Double,
) {
    val point: GeoPoint
        get() = GeoPoint(latitude = latitude, longitude = longitude)

    /** Compact human label (first address parts), never raw coordinates. */
    val label: String
        get() = toiCompactPlaceLabel(displayName)

    /** Coordinates are shown for transparency, not used as the label. */
    val coordinateLabel: String
        get() = String.format(Locale.US, "%.5f, %.5f", latitude, longitude)
}

/**
 * Geocoding seam. Production uses [NominatimToiGeocoder]; tests substitute a
 * fake so no socket is ever opened.
 */
interface ToiGeocoder {
    suspend fun search(query: String, limit: Int = DEFAULT_SEARCH_LIMIT): Result<List<ToiGeocodePlace>>

    suspend fun reverse(latitude: Double, longitude: Double): Result<String>

    companion object {
        const val DEFAULT_SEARCH_LIMIT = 5
    }
}

/**
 * Adds an in-memory reverse-geocode cache in front of [delegate]. Only
 * successful labels are cached; a failure is retried on the next call and the
 * caller keeps its human fallback label.
 */
class CachingToiGeocoder(
    private val delegate: ToiGeocoder,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) : ToiGeocoder {
    private val cache = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > maxEntries
    }

    override suspend fun search(
        query: String,
        limit: Int,
    ): Result<List<ToiGeocodePlace>> = delegate.search(query, limit)

    override suspend fun reverse(latitude: Double, longitude: Double): Result<String> {
        val key = toiGeocodeCacheKey(latitude, longitude)
        synchronized(cache) { cache[key] }?.let { return Result.success(it) }
        val result = delegate.reverse(latitude, longitude)
        val label = result.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        if (label != null) {
            synchronized(cache) { cache[key] = label }
            return Result.success(label)
        }
        return Result.failure(result.exceptionOrNull() ?: IllegalStateException("Empty reverse geocode"))
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 32
    }
}

/** Cache key rounded to ~11 m so sub-meter GPS jitter reuses one lookup. */
internal fun toiGeocodeCacheKey(latitude: Double, longitude: Double): String =
    String.format(Locale.US, "%.4f,%.4f", latitude, longitude)

/**
 * Nominatim display names are long ("Tên, số nhà, đường, phường, quận, thành
 * phố, Việt Nam"). Keep the first [maxParts] comma-separated parts so the demo
 * cards stay readable; an empty input is returned unchanged.
 */
fun toiCompactPlaceLabel(raw: String, maxParts: Int = 3): String {
    val cleaned = raw.trim().replace(Regex("\\s+"), " ")
    if (cleaned.isEmpty() || maxParts <= 0) return cleaned
    return cleaned.split(',')
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .take(maxParts)
        .joinToString(", ")
}

/** Haversine distance in kilometres; used for the local map fallback only. */
fun toiDistanceKm(from: GeoPoint, to: GeoPoint): Double {
    val earthRadiusKm = 6371.0
    val dLat = Math.toRadians(to.latitude - from.latitude)
    val dLon = Math.toRadians(to.longitude - from.longitude)
    val lat1 = Math.toRadians(from.latitude)
    val lat2 = Math.toRadians(to.latitude)
    val a = sin(dLat / 2) * sin(dLat / 2) +
        cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
    return earthRadiusKm * 2 * atan2(sqrt(a), sqrt(1 - a))
}

@Serializable
private data class ToiNominatimSearchItem(
    val display_name: String = "",
    val lat: String = "",
    val lon: String = "",
)

@Serializable
private data class ToiNominatimReverseItem(
    val display_name: String? = null,
    val error: String? = null,
)

internal val toiGeocodeJson = Json { ignoreUnknownKeys = true }

/**
 * Parses the `jsonv2` search array. Malformed entries and non-finite
 * coordinates are dropped instead of rendering an unusable hit. Returns an
 * empty list for empty bodies and throws for structurally invalid JSON so the
 * caller can distinguish "no results" from "request failed".
 */
internal fun toiParseNominatimSearch(body: String): List<ToiGeocodePlace> {
    if (body.isBlank()) return emptyList()
    val items = toiGeocodeJson.decodeFromString<List<ToiNominatimSearchItem>>(body)
    return items.mapNotNull { item ->
        val lat = item.lat.toDoubleOrNull()
        val lon = item.lon.toDoubleOrNull()
        val name = item.display_name.trim()
        if (name.isEmpty() || lat == null || lon == null) return@mapNotNull null
        if (!lat.isFinite() || !lon.isFinite()) return@mapNotNull null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return@mapNotNull null
        ToiGeocodePlace(displayName = name, latitude = lat, longitude = lon)
    }.take(ToiGeocoder.DEFAULT_SEARCH_LIMIT)
}

/** Returns a compact human label, or null when Nominatim reported an error. */
internal fun toiParseNominatimReverse(body: String): String? {
    if (body.isBlank()) return null
    val item = toiGeocodeJson.decodeFromString<ToiNominatimReverseItem>(body)
    if (!item.error.isNullOrBlank()) return null
    val label = item.display_name?.trim().orEmpty()
    return label.takeIf { it.isNotEmpty() }
}
