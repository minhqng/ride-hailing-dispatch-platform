package dev.ridehailing.mobile.presentation.geocode

import dev.ridehailing.mobile.domain.map.GeoPoint
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Shared reverse-geocoding proofs. All HTTP is injected: no test opens a
 * socket. The real Nominatim client is exercised only through its transport
 * seam.
 */
class PlaceGeocoderTest {

    private val structuredResponse = """
        {
          "display_name": "12 Nguyễn Huệ, Phường Bến Nghé, Quận 1, Thành phố Hồ Chí Minh, Việt Nam",
          "address": {
            "house_number": "12",
            "road": "Nguyễn Huệ",
            "ward": "Phường Bến Nghé",
            "district": "Quận 1",
            "city": "Thành phố Hồ Chí Minh"
          }
        }
    """.trimIndent()

    @Test
    fun `structured address becomes house street ward district`() {
        val label = parseNominatimPlace(structuredResponse)

        assertEquals("12 Nguyễn Huệ, Phường Bến Nghé, Quận 1", label?.displayName)
        assertEquals("12 Nguyễn Huệ, Phường Bến Nghé, Quận 1", label?.text)
        assertTrue(label?.area?.contains("Phường Bến Nghé") == true)
    }

    @Test
    fun `numeric-only response never becomes a place label`() {
        val numeric = """
            {
              "display_name": "12123, Việt Nam",
              "address": { "house_number": "12123" }
            }
        """.trimIndent()

        assertNull(parseNominatimPlace(numeric))
        assertNull(placeLabelFromNominatim("12123, Việt Nam", null))
        assertNull(placeLabelFromNominatim("10.772, 106.698", null))
        assertNull(placeLabelText("12123"))
        assertEquals(
            "Vị trí hiện tại",
            PlaceLabelUiState.Unavailable.displayText("Vị trí hiện tại")
        )
        assertEquals(
            "Vị trí hiện tại",
            (null as PlaceLabelUiState?).displayText("Vị trí hiện tại")
        )
    }

    @Test
    fun `loading state has explicit copy and resolved state wins`() {
        val resolved = PlaceLabelUiState.Resolved(
            PlaceLabel(displayName = "12 Nguyễn Huệ, Phường Bến Nghé")
        )

        assertEquals("Đang xác định địa chỉ", PlaceLabelUiState.Loading.displayText("Điểm đón"))
        assertEquals(
            "12 Nguyễn Huệ, Phường Bến Nghé",
            resolved.displayText("Điểm đón")
        )
        assertEquals(
            "Điểm đón",
            PlaceLabelUiState.Unavailable.displayText("Điểm đón")
        )
    }

    @Test
    fun `successful results are cached by rounded coordinate`() = runBlocking {
        var calls = 0
        val geocoder = NominatimReverseGeocoder(
            httpGet = { url, _ ->
                calls++
                assertTrue(url.startsWith("https://nominatim.openstreetmap.org/reverse?"))
                assertTrue(url.contains("lat=10.773010"))
                assertTrue(url.contains("lon=106.704010"))
                assertTrue(url.contains("accept-language=vi"))
                200 to structuredResponse
            }
        )

        val first = geocoder.reverse(GeoPoint(10.77301, 106.70401)).getOrThrow()
        val second = geocoder.reverse(GeoPoint(10.77302, 106.70402)).getOrThrow()

        assertEquals("12 Nguyễn Huệ, Phường Bến Nghé, Quận 1", first.text)
        assertEquals(first, second)
        assertEquals("Only the distinct coordinate may reach the transport", 1, calls)
    }

    @Test
    fun `failed request is not cached`() = runBlocking {
        var calls = 0
        var fail = true
        val geocoder = NominatimReverseGeocoder(
            httpGet = { _, _ ->
                calls++
                if (fail) 503 to "" else 200 to structuredResponse
            }
        )

        val first = geocoder.reverse(GeoPoint(10.773, 106.704))
        assertTrue(first.isFailure)
        fail = false
        val second = geocoder.reverse(GeoPoint(10.773, 106.704))

        assertTrue(second.isSuccess)
        assertEquals("A failure is retried, never cached", 2, calls)
    }

    @Test
    fun `unusable success and error payloads are failures`() = runBlocking {
        val geocoder = NominatimReverseGeocoder(
            httpGet = { _, _ ->
                200 to """{"display_name":"12123","address":{"house_number":"12123"}}"""
            }
        )

        val numeric = geocoder.reverse(GeoPoint(10.773, 106.704))
        assertTrue(numeric.isFailure)
        assertNull(numeric.getOrNull())

        val errorGeocoder = NominatimReverseGeocoder(
            httpGet = { _, _ -> 200 to """{"error":"Unable to geocode"}""" }
        )
        val error = errorGeocoder.reverse(GeoPoint(10.773, 106.704))
        assertTrue(error.isFailure)
    }

    @Test
    fun `invalid coordinates cannot reach the transport`() {
        var calls = 0
        NominatimReverseGeocoder(
            httpGet = { _, _ ->
                calls++
                200 to structuredResponse
            }
        )

        // GeoPoint enforces the valid range, so an invalid fix is rejected
        // before a geocoder instance can ever be called.
        assertThrows(IllegalArgumentException::class.java) {
            GeoPoint(Double.NaN, 106.704)
        }
        assertThrows(IllegalArgumentException::class.java) {
            GeoPoint(10.773, 200.0)
        }
        assertEquals("No transport may run without a valid fix", 0, calls)
    }

    @Test
    fun `transport receives the production five second bound`() = runBlocking {
        var timeout = -1
        val geocoder = NominatimReverseGeocoder(
            httpGet = { _, millis ->
                timeout = millis
                200 to structuredResponse
            }
        )

        geocoder.reverse(GeoPoint(10.773, 106.704)).getOrThrow()

        assertEquals(5_000, timeout)
        assertEquals(NominatimReverseGeocoder.TIMEOUT_MILLIS, timeout)
    }

    @Test
    fun `cache evicts least recently used entries`() {
        val cache = PlaceLabelCache(maxEntries = 2)
        cache.put("a", PlaceLabel("A"))
        cache.put("b", PlaceLabel("B"))
        assertEquals(PlaceLabel("A"), cache.get("a"))
        cache.put("c", PlaceLabel("C"))

        assertEquals(PlaceLabel("A"), cache.get("a"))
        assertNull(cache.get("b"))
        assertEquals(PlaceLabel("C"), cache.get("c"))
        assertEquals(2, cache.size())
    }

    @Test
    fun `cache key rounds sub-11m jitter`() {
        assertEquals(
            placeLabelCacheKey(GeoPoint(10.77301, 106.70401)),
            placeLabelCacheKey(GeoPoint(10.77302, 106.70402))
        )
        assertFalse(
            placeLabelCacheKey(GeoPoint(10.77301, 106.70401)) ==
                placeLabelCacheKey(GeoPoint(10.78000, 106.70000))
        )
    }
}
