package dev.ridehailing.mobile.presentation.toi.geocode

import dev.ridehailing.mobile.presentation.toi.backend.HttpUrlConnectionToiBackendTransport
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendRequest
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendResponse
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendTransport
import java.net.URLEncoder
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * OpenStreetMap Nominatim client used by the debug TỚI demo. A proper
 * User-Agent is mandatory by the public usage policy, and every request is
 * bounded to five seconds. The client never logs the query or the response.
 */
class NominatimToiGeocoder(
    private val transport: ToiBackendTransport = HttpUrlConnectionToiBackendTransport,
    private val baseUrl: String = DEFAULT_BASE_URL,
) : ToiGeocoder {
    override suspend fun search(
        query: String,
        limit: Int,
    ): Result<List<ToiGeocodePlace>> = execute {
        val text = query.trim()
        if (text.isEmpty()) return@execute emptyList()
        val boundedLimit = limit.coerceIn(1, ToiGeocoder.DEFAULT_SEARCH_LIMIT)
        val url = buildString {
            append(baseUrl.trimEnd('/'))
            append("/search?format=jsonv2")
            append("&limit=").append(boundedLimit)
            append("&countrycodes=vn")
            append("&q=").append(URLEncoder.encode(text, Charsets.UTF_8.name()))
        }
        val response = request(url)
        if (response.statusCode !in 200..299) {
            throw IllegalStateException("Nominatim search failed (${response.statusCode})")
        }
        toiParseNominatimSearch(response.body)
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
        val response = request(url)
        if (response.statusCode !in 200..299) {
            throw IllegalStateException("Nominatim reverse failed (${response.statusCode})")
        }
        toiParseNominatimReverse(response.body)
            ?: throw IllegalStateException("Nominatim returned no address")
    }

    private suspend fun request(url: String): ToiBackendResponse = withContext(Dispatchers.IO) {
        transport.execute(
            ToiBackendRequest(
                method = "GET",
                url = url,
                headers = mapOf(
                    "User-Agent" to USER_AGENT,
                    "Accept" to "application/json",
                ),
                connectTimeoutMillis = TIMEOUT_MILLIS,
                readTimeoutMillis = TIMEOUT_MILLIS,
            ),
        )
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
        const val USER_AGENT = "ToiRideHailingDebugDemo/1.0 (OpenStreetMap Nominatim; debug build)"
        const val TIMEOUT_MILLIS = 5_000
    }
}
