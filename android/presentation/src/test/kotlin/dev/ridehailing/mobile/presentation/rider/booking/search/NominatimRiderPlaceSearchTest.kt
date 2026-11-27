package dev.ridehailing.mobile.presentation.rider.booking.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure parsing proofs for the production Nominatim destination client. */
class NominatimRiderPlaceSearchTest {

    @Test
    fun `search parses real hits, caps at five and drops malformed entries`() {
        val body = """
            [
              {"display_name":"Chợ Bến Thành, Quận 1, TP.HCM, Việt Nam","lat":"10.7725","lon":"106.6980"},
              {"display_name":"","lat":"10.1","lon":"106.1"},
              {"display_name":"Bad lat","lat":"abc","lon":"106.1"},
              {"display_name":"Out of range","lat":"95.0","lon":"106.1"},
              {"display_name":"A","lat":"10.1","lon":"106.1"},
              {"display_name":"B","lat":"10.2","lon":"106.2"},
              {"display_name":"C","lat":"10.3","lon":"106.3"},
              {"display_name":"D","lat":"10.4","lon":"106.4"},
              {"display_name":"E","lat":"10.5","lon":"106.5"}
            ]
        """.trimIndent()

        val places = riderParseNominatimSearch(body)

        assertEquals(5, places.size)
        assertEquals("Chợ Bến Thành, Quận 1, TP.HCM", places.first().label)
        assertEquals(10.7725, places.first().latitude, 0.0)
        assertEquals(106.6980, places.first().longitude, 0.0)
    }

    @Test
    fun `empty search body and empty array both yield no results`() {
        assertTrue(riderParseNominatimSearch("").isEmpty())
        assertTrue(riderParseNominatimSearch("[]").isEmpty())
    }

    @Test
    fun `malformed json fails so the caller can distinguish request failure`() {
        val result = runCatching { riderParseNominatimSearch("<html>504</html>") }
        assertTrue(result.isFailure)
    }

    @Test
    fun `reverse geocode returns the display label or null on error`() {
        assertEquals(
            "Chợ Bến Thành, Quận 1, TP.HCM, Việt Nam",
            riderParseNominatimReverse("""{"display_name":"Chợ Bến Thành, Quận 1, TP.HCM, Việt Nam"}""")
        )
        assertNull(riderParseNominatimReverse("""{"error":"Unable to geocode"}"""))
        assertNull(riderParseNominatimReverse("{}"))
    }

    @Test
    fun `compact label keeps readable leading parts`() {
        assertEquals(
            "Chợ Bến Thành, Quận 1, TP.HCM",
            riderCompactPlaceLabel("Chợ Bến Thành, Quận 1, TP.HCM, Việt Nam")
        )
        assertEquals("", riderCompactPlaceLabel("   "))
    }
}
