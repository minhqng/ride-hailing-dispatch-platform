package dev.ridehailing.mobile.presentation.toi.geocode

import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendRequest
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendResponse
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendTransport
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure parse, cache and fake-HTTP tests; no socket is opened. */
class ToiGeocoderTest {
    @Test
    fun `search parses display name and coordinates and drops malformed rows`() {
        val places = toiParseNominatimSearch(
            """
            [
              {"display_name":"Lotte Center Hà Nội, 54 Liễu Giai, Ba Đình, Hà Nội","lat":"21.0313","lon":"105.8128"},
              {"display_name":"","lat":"21.0","lon":"105.0"},
              {"display_name":"Broken","lat":"not-a-number","lon":"105.0"},
              {"display_name":"Hồ Hoàn Kiếm, Hoàn Kiếm, Hà Nội","lat":"21.0285","lon":"105.8538"}
            ]
            """.trimIndent(),
        )

        assertEquals(2, places.size)
        assertEquals(21.0313, places.first().latitude, 0.0)
        assertEquals(105.8128, places.first().longitude, 0.0)
        assertEquals("Lotte Center Hà Nội, 54 Liễu Giai, Ba Đình", places.first().label)
        assertEquals("21.03130, 105.81280", places.first().coordinateLabel)
    }

    @Test
    fun `search empty body returns no results`() {
        assertTrue(toiParseNominatimSearch("").isEmpty())
        assertTrue(toiParseNominatimSearch("[]").isEmpty())
    }

    @Test(expected = Exception::class)
    fun `search malformed JSON throws so callers can show an error`() {
        toiParseNominatimSearch("<html>rate limited</html>")
    }

    @Test
    fun `reverse parse returns a human label and rejects errors`() {
        assertEquals(
            "Hồ Hoàn Kiếm, Đinh Tiên Hoàng, Hoàn Kiếm, Hà Nội",
            toiParseNominatimReverse(
                """{"display_name":"Hồ Hoàn Kiếm, Đinh Tiên Hoàng, Hoàn Kiếm, Hà Nội"}""",
            ),
        )
        assertNull(toiParseNominatimReverse("""{"error":"Unable to geocode"}"""))
        assertNull(toiParseNominatimReverse(""))
    }

    @Test
    fun `nominatim search sends a proper user agent country filter and five second timeout`() =
        runBlocking {
            val transport = FakeTransport(
                ToiBackendResponse(
                    200,
                    """[{"display_name":"Hồ Gươm, Hoàn Kiếm, Hà Nội","lat":"21.0285","lon":"105.8538"}]""",
                ),
            )
            val geocoder = NominatimToiGeocoder(transport = transport)

            val result = geocoder.search("Hồ Gươm").getOrThrow()

            assertEquals(1, result.size)
            val request = transport.requests.single()
            assertEquals("GET", request.method)
            assertTrue(request.url.startsWith("https://nominatim.openstreetmap.org/search?"))
            assertTrue(request.url.contains("format=jsonv2"))
            assertTrue(request.url.contains("limit=5"))
            assertTrue(request.url.contains("countrycodes=vn"))
            assertTrue(request.url.contains("q=H%E1%BB%93+G%C6%B0%C6%A1m"))
            assertEquals(NominatimToiGeocoder.USER_AGENT, request.headers["User-Agent"])
            assertEquals(5_000, request.connectTimeoutMillis)
            assertEquals(5_000, request.readTimeoutMillis)
        }

    @Test
    fun `nominatim HTTP errors and empty results are distinguishable`() = runBlocking {
        val errorGeocoder = NominatimToiGeocoder(
            transport = FakeTransport(ToiBackendResponse(503, "busy")),
        )
        assertTrue(errorGeocoder.search("Hồ Tây").isFailure)

        val emptyGeocoder = NominatimToiGeocoder(
            transport = FakeTransport(ToiBackendResponse(200, "[]")),
        )
        assertEquals(emptyList<ToiGeocodePlace>(), emptyGeocoder.search("nowhere").getOrThrow())
    }

    @Test
    fun `caching geocoder reuses a reverse label and never caches failures`() = runBlocking {
        val delegate = CountingGeocoder()
        val cached = CachingToiGeocoder(delegate)

        val first = cached.reverse(21.02851, 105.85382).getOrThrow()
        val second = cached.reverse(21.02852, 105.85383).getOrThrow()
        cached.reverse(10.7626, 106.6602).getOrThrow()

        assertEquals(first, second)
        assertEquals(2, delegate.reverseCalls)
        assertEquals("Hồ Hoàn Kiếm, Hoàn Kiếm, Hà Nội", first)
    }

    @Test
    fun `cache failure lets the caller keep the human fallback`() = runBlocking {
        val delegate = CountingGeocoder(failFirstReverse = true)
        val cached = CachingToiGeocoder(delegate)

        assertTrue(cached.reverse(21.0285, 105.8538).isFailure)
        assertNotNull(cached.reverse(21.0285, 105.8538).getOrNull())
        assertEquals(2, delegate.reverseCalls)
    }

    private class FakeTransport(
        private val response: ToiBackendResponse,
    ) : ToiBackendTransport {
        val requests = mutableListOf<ToiBackendRequest>()

        override fun execute(request: ToiBackendRequest): ToiBackendResponse {
            synchronized(requests) { requests += request }
            return response
        }
    }

    private class CountingGeocoder(
        private val failFirstReverse: Boolean = false,
    ) : ToiGeocoder {
        var reverseCalls = 0

        override suspend fun search(
            query: String,
            limit: Int,
        ): Result<List<ToiGeocodePlace>> = Result.success(emptyList())

        override suspend fun reverse(latitude: Double, longitude: Double): Result<String> {
            reverseCalls += 1
            if (failFirstReverse && reverseCalls == 1) {
                return Result.failure(IllegalStateException("timeout"))
            }
            return Result.success("Hồ Hoàn Kiếm, Hoàn Kiếm, Hà Nội")
        }
    }
}
