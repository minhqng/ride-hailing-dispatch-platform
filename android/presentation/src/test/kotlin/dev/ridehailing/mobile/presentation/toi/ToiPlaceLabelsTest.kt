package dev.ridehailing.mobile.presentation.toi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Pure mapping guards: known demo points resolve, unknown points never leak raw lat/lon. */
class ToiPlaceLabelsTest {
    @Test
    fun `known pickup resolves to the Hoan Kiem label`() {
        assertEquals(
            "Hồ Hoàn Kiếm, Quận Hoàn Kiếm",
            ToiPlaceLabels.pickupLabel(21.0285, 105.8538),
        )
    }

    @Test
    fun `old in-water pickup is no longer a known demo place`() {
        assertNull(ToiPlaceLabels.labelFor(21.0287, 105.8524))
    }

    @Test
    fun `known dropoff resolves within tolerance`() {
        assertEquals(
            "Lotte Center, Quận Ba Đình",
            ToiPlaceLabels.dropoffLabel(21.0313 + 0.0003, 105.8128 - 0.0003),
        )
    }

    @Test
    fun `driver location maps to the same Hoan Kiem place`() {
        assertEquals(
            "Hồ Hoàn Kiếm, Quận Hoàn Kiếm",
            ToiPlaceLabels.labelFor(21.0245, 105.8490),
        )
    }

    @Test
    fun `unknown point returns generic labels and never raw coordinates`() {
        val pickup = ToiPlaceLabels.pickupLabel(10.7626, 106.6602)
        val dropoff = ToiPlaceLabels.dropoffLabel(10.7626, 106.6602)

        assertEquals("Điểm đón đã chọn", pickup)
        assertEquals("Điểm trả đã chọn", dropoff)
        assertFalse(pickup.contains("10.7626"))
        assertFalse(dropoff.contains("106.6602"))
        assertNull(ToiPlaceLabels.labelFor(10.7626, 106.6602))
    }

    @Test
    fun `point outside tolerance does not match a known place`() {
        assertNull(ToiPlaceLabels.labelFor(21.0285 + 0.01, 105.8538))
    }
}
