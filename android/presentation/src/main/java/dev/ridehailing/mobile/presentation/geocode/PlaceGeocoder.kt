package dev.ridehailing.mobile.presentation.geocode

import dev.ridehailing.mobile.domain.map.GeoPoint
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A real human place label returned by reverse geocoding.
 *
 * [displayName] is the most specific usable label ("Số nhà/đường, phường,
 * quận") and [area] is the coarser real fallback (ward/district/city). A label
 * is never a coordinate and never a bare house number: [text] returns null when
 * the server only produced a numeric fragment.
 */
data class PlaceLabel(
    val displayName: String,
    val area: String? = null
) {
    /** Label safe for the UI, preferring the specific name over the area. */
    val text: String?
        get() = placeLabelText(displayName) ?: placeLabelText(area)
}

/**
 * Presentation state for one reverse-geocoded endpoint. [Loading] is shown only
 * while a real request is in flight; [Unavailable] means the caller must render
 * its own neutral fallback, never coordinates.
 */
sealed interface PlaceLabelUiState {
    data object Loading : PlaceLabelUiState
    data class Resolved(val place: PlaceLabel) : PlaceLabelUiState
    data object Unavailable : PlaceLabelUiState

    companion object {
        const val LOADING_TEXT = "Đang xác định địa chỉ"
    }
}

/** Display value for a place-label state; null and failures use [fallback]. */
fun PlaceLabelUiState?.displayText(fallback: String): String = when (this) {
    is PlaceLabelUiState.Resolved -> place.text ?: fallback
    PlaceLabelUiState.Loading -> PlaceLabelUiState.LOADING_TEXT
    PlaceLabelUiState.Unavailable, null -> fallback
}

/**
 * Production reverse-geocoding seam. The real implementation queries
 * OpenStreetMap Nominatim; tests substitute a transport so no socket is opened.
 */
fun interface ReverseGeocoder {
    suspend fun reverse(point: GeoPoint): Result<PlaceLabel>
}

/**
 * One guarded reverse-geocode call. Cancellation propagates; any other failure
 * or an unusable numeric-only label becomes [PlaceLabelUiState.Unavailable] so
 * callers always have an explicit fallback.
 */
suspend fun resolvePlaceLabel(
    geocoder: ReverseGeocoder,
    point: GeoPoint
): PlaceLabelUiState = try {
    val result = geocoder.reverse(point)
    val place = result.getOrNull()
    if (result.isSuccess && place != null && place.text != null) {
        PlaceLabelUiState.Resolved(place)
    } else {
        PlaceLabelUiState.Unavailable
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    PlaceLabelUiState.Unavailable
}

/**
 * In-memory access-order LRU for successful reverse-geocoding results. Failures
 * are deliberately not cached, so a later attempt can recover.
 */
class PlaceLabelCache(private val maxEntries: Int = DEFAULT_MAX_ENTRIES) {

    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    private val entries = object : LinkedHashMap<String, PlaceLabel>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, PlaceLabel>?
        ): Boolean = size > maxEntries
    }

    @Synchronized
    fun get(key: String): PlaceLabel? = entries[key]

    @Synchronized
    fun put(key: String, label: PlaceLabel) {
        entries[key] = label
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size

    companion object {
        const val DEFAULT_MAX_ENTRIES = 128
    }
}

/**
 * Nominatim reverse geocoder with a production User-Agent, a hard five-second
 * request bound, IO-dispatched networking and a successful-result LRU.
 *
 * The query is the public jsonv2 reverse endpoint with Vietnamese labels and
 * address details, so a real ward/street can be composed instead of a raw
 * display-name fragment. Responses are never logged.
 */
class NominatimReverseGeocoder(
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val timeoutMillis: Int = TIMEOUT_MILLIS,
    private val cache: PlaceLabelCache = PlaceLabelCache(),
    private val httpGet: suspend (url: String, timeoutMillis: Int) -> Pair<Int, String> =
        { url, timeout -> nominatimHttpGet(url, timeout) }
) : ReverseGeocoder {

    override suspend fun reverse(point: GeoPoint): Result<PlaceLabel> {
        if (!point.latitude.isFinite() || point.latitude !in -90.0..90.0) {
            return Result.failure(IllegalArgumentException("Invalid latitude"))
        }
        if (!point.longitude.isFinite() || point.longitude !in -180.0..180.0) {
            return Result.failure(IllegalArgumentException("Invalid longitude"))
        }
        val key = placeLabelCacheKey(point)
        cache.get(key)?.let { return Result.success(it) }
        return try {
            val url = nominatimReverseUrl(baseUrl, point)
            val (statusCode, body) = withContext(Dispatchers.IO) {
                httpGet(url, timeoutMillis)
            }
            if (statusCode !in 200..299) {
                throw IllegalStateException("Nominatim reverse failed ($statusCode)")
            }
            val label = parseNominatimPlace(body)
                ?: throw IllegalStateException("Nominatim returned no usable place label")
            cache.put(key, label)
            Result.success(label)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://nominatim.openstreetmap.org"
        const val USER_AGENT =
            "ToiRide/1.0 (production rider app; contact: support@toi.app)"
        const val TIMEOUT_MILLIS = 5_000
    }
}

/** Cache key rounded to ~11 m so GPS jitter reuses one real lookup. */
fun placeLabelCacheKey(point: GeoPoint): String = String.format(
    Locale.US,
    "%.4f,%.4f",
    point.latitude,
    point.longitude
)

/** Trimmed human label, or null for blank, "null", coordinate-only text. */
fun placeLabelText(raw: String?): String? {
    val cleaned = raw
        ?.trim()
        ?.replace(Regex("\\s+"), " ")
        ?.takeIf { it.isNotEmpty() }
        ?: return null
    if (cleaned.equals("null", ignoreCase = true)) return null
    // "12123", "10.772, 106.698" and similar fragments are not place names.
    if (cleaned.none { it.isLetter() }) return null
    return cleaned
}

internal fun nominatimReverseUrl(baseUrl: String, point: GeoPoint): String = buildString {
    append(baseUrl.trimEnd('/'))
    append("/reverse?format=jsonv2")
    append("&lat=").append(String.format(Locale.US, "%.6f", point.latitude))
    append("&lon=").append(String.format(Locale.US, "%.6f", point.longitude))
    append("&accept-language=vi")
    append("&addressdetails=1&zoom=18")
}

private fun nominatimHttpGet(url: String, timeoutMillis: Int): Pair<Int, String> {
    val connection = URL(url).openConnection() as HttpURLConnection
    return try {
        connection.requestMethod = "GET"
        connection.connectTimeout = timeoutMillis
        connection.readTimeout = timeoutMillis
        connection.setRequestProperty(
            "User-Agent",
            NominatimReverseGeocoder.USER_AGENT
        )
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
private data class NominatimReverseItem(
    @SerialName("display_name") val displayName: String? = null,
    val address: NominatimAddress? = null,
    val error: String? = null
)

@Serializable
internal data class NominatimAddress(
    @SerialName("house_number") val houseNumber: String? = null,
    val road: String? = null,
    val pedestrian: String? = null,
    val footway: String? = null,
    val residential: String? = null,
    val path: String? = null,
    val neighbourhood: String? = null,
    val suburb: String? = null,
    val quarter: String? = null,
    val ward: String? = null,
    @SerialName("city_district") val cityDistrict: String? = null,
    val district: String? = null,
    val county: String? = null,
    val borough: String? = null,
    val city: String? = null,
    val town: String? = null,
    val municipality: String? = null,
    val village: String? = null,
    val state: String? = null
)

internal val placeGeocodeJson = Json { ignoreUnknownKeys = true }

/** Parses one Nominatim jsonv2 reverse response; null when unusable. */
internal fun parseNominatimPlace(body: String): PlaceLabel? {
    if (body.isBlank()) return null
    val item = placeGeocodeJson.decodeFromString<NominatimReverseItem>(body)
    if (!item.error.isNullOrBlank()) return null
    return placeLabelFromNominatim(item.displayName, item.address)
}

/**
 * Composes a human label from Nominatim's structured address, falling back to
 * the display name. Country parts and numeric-only fragments are dropped, so a
 * response like "12123, Việt Nam" yields no label instead of "12123".
 */
internal fun placeLabelFromNominatim(
    displayName: String?,
    address: NominatimAddress?
): PlaceLabel? {
    val road = firstPlaceText(
        address?.road,
        address?.pedestrian,
        address?.footway,
        address?.residential,
        address?.path
    )
    // A house number is a legitimate numeric address component ("12 Nguyễn
    // Huệ"); only a bare house number without a road is unusable.
    val street = road?.let {
        listOfNotNull(placeLabelHouseNumber(address?.houseNumber), it)
            .joinToString(" ")
    }
    val ward = firstPlaceText(
        address?.ward,
        address?.suburb,
        address?.quarter,
        address?.neighbourhood
    )
    val district = firstPlaceText(
        address?.cityDistrict,
        address?.district,
        address?.county,
        address?.borough
    )
    val city = firstPlaceText(
        address?.city,
        address?.town,
        address?.municipality,
        address?.village,
        address?.state
    )

    val structuredDisplay = joinPlaceParts(street, ward, district)
        ?: city
    val structuredArea = joinPlaceParts(ward, district) ?: city

    val rawParts = displayName
        ?.split(',')
        ?.mapNotNull { placeLabelText(it) }
        ?.filterNot { isCountryPart(it) }
        .orEmpty()
    val rawDisplay = rawParts.take(MAX_DISPLAY_PARTS).joinToString(", ")
        .takeIf { it.isNotBlank() }
    val rawArea = rawParts.lastOrNull()

    val display = placeLabelText(structuredDisplay) ?: rawDisplay
    val area = placeLabelText(structuredArea) ?: rawArea
    if (display == null && area == null) return null
    return PlaceLabel(
        displayName = display ?: area.orEmpty(),
        area = area?.takeIf { it != display }
    )
}

private fun firstPlaceText(vararg values: String?): String? =
    values.firstNotNullOfOrNull { placeLabelText(it) }

/** Numeric house numbers are valid address parts, unlike bare numeric labels. */
private fun placeLabelHouseNumber(raw: String?): String? = raw
    ?.trim()
    ?.replace(Regex("\\s+"), " ")
    ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }

private fun joinPlaceParts(vararg parts: String?): String? {
    val joined = parts
        .mapNotNull { placeLabelText(it) }
        .distinct()
        .joinToString(", ")
    return joined.takeIf { it.isNotBlank() }
}

private fun isCountryPart(value: String): Boolean =
    value.equals("Việt Nam", ignoreCase = true) ||
        value.equals("Vietnam", ignoreCase = true)

private const val MAX_DISPLAY_PARTS = 3
