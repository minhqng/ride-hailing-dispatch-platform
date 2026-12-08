package dev.ridehailing.mobile.data.remote.mapper

import dev.ridehailing.mobile.data.remote.dto.DriverRatingSummaryDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wire-shape proofs for the Trip-owned Driver rating aggregate. */
class DriverRatingSummaryMapperTest {

    @Test
    fun `real aggregate maps average and count verbatim`() {
        val summary = DriverRatingSummaryMapper.toDomain(
            DriverRatingSummaryDto(average = 4.5, count = 2)
        )

        assertEquals(4.5, summary.average!!, 0.0)
        assertEquals(2, summary.count)
        assertTrue(summary.hasRatings)
    }

    @Test
    fun `zero count maps an honest no-rating aggregate`() {
        val summary = DriverRatingSummaryMapper.toDomain(
            DriverRatingSummaryDto(average = null, count = 0)
        )

        assertEquals(null, summary.average)
        assertEquals(0, summary.count)
        assertTrue(!summary.hasRatings)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `count without an average fails closed`() {
        DriverRatingSummaryMapper.toDomain(
            DriverRatingSummaryDto(average = null, count = 3)
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `out-of-range average fails closed`() {
        DriverRatingSummaryMapper.toDomain(
            DriverRatingSummaryDto(average = 5.5, count = 1)
        )
    }
}
