package dev.ridehailing.mobile.presentation.rider.home

import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.presentation.geocode.NominatimReverseGeocoder
import dev.ridehailing.mobile.presentation.geocode.PlaceLabel
import dev.ridehailing.mobile.presentation.geocode.ReverseGeocoder
import dev.ridehailing.mobile.presentation.geocode.placeLabelFromNominatim
import dev.ridehailing.mobile.presentation.geocode.placeLabelText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Home location-pill proofs. Every reverse call is served by a fake transport;
 * no Nominatim socket is opened and no label is invented locally.
 */
class RiderHomePlaceLabelTest {

    private class FakeReverseGeocoder(
        var result: Result<PlaceLabel>
    ) : ReverseGeocoder {
        var calls = 0

        override suspend fun reverse(point: GeoPoint): Result<PlaceLabel> {
            calls++
            return result
        }
    }

    private fun place(name: String, area: String? = null) = PlaceLabel(name, area)

    @Test
    fun `numeric-only geocode fragments never become labels`() {
        assertNull(placeLabelText("12123"))
        assertNull(placeLabelText(" 12123, 456 "))
        assertNull(placeLabelText("10.772, 106.698"))
        assertNull(placeLabelFromNominatim("12123, Việt Nam", null))

        assertEquals(
            "Lotte Center, Ba Đình, Hà Nội",
            placeLabelText("  Lotte Center,  Ba Đình, Hà Nội  ")
        )
    }

    @Test
    fun `provider exposes the real house street ward label`() = runBlocking {
        val geocoder = FakeReverseGeocoder(
            Result.success(place("12 Nguyễn Huệ, Phường Bến Nghé, Quận 1"))
        )
        val provider = NominatimRiderHomePlaceLabelProvider(geocoder)

        val label = provider.labelFor(GeoPoint(10.773, 106.704)).getOrNull()

        assertEquals(
            "12 Nguyễn Huệ, Phường Bến Nghé, Quận 1",
            label?.text
        )
        assertEquals(1, geocoder.calls)
    }

    @Test
    fun `numeric-only provider result has no text for the pill`() = runBlocking {
        val provider = NominatimRiderHomePlaceLabelProvider(
            FakeReverseGeocoder(Result.success(place("12123")))
        )

        assertNull(provider.labelFor(GeoPoint(21.0285, 105.8538)).getOrNull()?.text)
    }

    @Test
    fun `failed reverse keeps the neutral current-location copy`() = runBlocking {
        val provider = NominatimRiderHomePlaceLabelProvider(
            FakeReverseGeocoder(Result.failure(IllegalStateException("offline")))
        )

        assertNull(provider.labelFor(GeoPoint(21.0285, 105.8538)).getOrNull())
        assertEquals(
            "Vị trí hiện tại",
            riderHomeLocationText(
                RiderHomeLocationState.Available(
                    point = GeoPoint(21.0285, 105.8538),
                    label = null
                )
            )
        )
    }

    @Test
    fun `a numeric label that slips through is still shown as current location`() {
        assertEquals(
            "Vị trí hiện tại",
            riderHomeLocationText(
                RiderHomeLocationState.Available(
                    point = GeoPoint(21.0285, 105.8538),
                    label = "12123"
                )
            )
        )
        assertEquals(
            "12 Nguyễn Huệ, Phường Bến Nghé",
            riderHomeLocationText(
                RiderHomeLocationState.Available(
                    point = GeoPoint(10.773, 106.704),
                    label = "12 Nguyễn Huệ, Phường Bến Nghé"
                )
            )
        )
    }

    @Test
    fun `the shared geocoder cache is used for the same rounded fix`() = runBlocking {
        var calls = 0
        val geocoder = NominatimReverseGeocoder(
            httpGet = { _, _ ->
                calls++
                200 to """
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
            }
        )

        val first = geocoder.reverse(GeoPoint(10.77301, 106.70401)).getOrNull()
        val second = geocoder.reverse(GeoPoint(10.77302, 106.70402)).getOrNull()

        assertEquals("12 Nguyễn Huệ, Phường Bến Nghé, Quận 1", first?.text)
        assertEquals(first, second)
        assertEquals("A rounded-coordinate hit must not hit the network twice", 1, calls)
    }

    @Test
    fun `provider failure is propagated instead of a fabricated address`() = runBlocking {
        val error = IllegalStateException("offline")
        val provider = NominatimRiderHomePlaceLabelProvider(
            FakeReverseGeocoder(Result.failure(error))
        )

        val result = provider.labelFor(GeoPoint(21.0285, 105.8538))

        assertTrue(result.isFailure)
        assertEquals(error, result.exceptionOrNull())
    }
}
