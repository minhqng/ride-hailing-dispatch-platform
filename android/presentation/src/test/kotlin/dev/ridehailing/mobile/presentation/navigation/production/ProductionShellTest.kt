package dev.ridehailing.mobile.presentation.navigation.production

import dev.ridehailing.mobile.presentation.navigation.DriverAccount
import dev.ridehailing.mobile.presentation.navigation.DriverHome
import dev.ridehailing.mobile.presentation.navigation.DriverIncome
import dev.ridehailing.mobile.presentation.navigation.DriverTrips
import dev.ridehailing.mobile.presentation.navigation.RiderAccount
import dev.ridehailing.mobile.presentation.navigation.RiderBooking
import dev.ridehailing.mobile.presentation.navigation.RiderHome
import dev.ridehailing.mobile.presentation.navigation.RiderPromotions
import dev.ridehailing.mobile.presentation.navigation.RiderTripHistory
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM proof for the production TỚI v2 shell contract: five unique slots,
 * one raised center action, stable type-safe tab routes and a focus-only
 * Driver "Tìm khách" signal.
 */
class ProductionShellTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `rider shell exposes exactly five ordered slots`() {
        assertEquals(5, RiderRootTabs.size)
        assertEquals(listOf(0, 1, 2, 3, 4), RiderRootTabs.map { it.slot })
        assertEquals(
            listOf("Trang chủ", "Chuyến đi", "Đặt xe", "Ưu đãi", "Tài khoản"),
            RiderRootTabs.map { it.label }
        )
        assertEquals(ProductionCenterSlot, RiderTab.BOOKING.slot)
    }

    @Test
    fun `driver shell exposes exactly five ordered slots`() {
        assertEquals(5, DriverRootTabs.size)
        assertEquals(listOf(0, 1, 2, 3, 4), DriverRootTabs.map { it.slot })
        assertEquals(
            listOf("Tổng quan", "Chuyến", "Tìm khách", "Thu nhập", "Tài khoản"),
            DriverRootTabs.map { it.label }
        )
        assertEquals(ProductionCenterSlot, DriverTab.FIND_RIDER.slot)
        assertTrue(DriverTab.FIND_RIDER.isPrimaryAction)
        assertFalse(DriverTab.HOME.isPrimaryAction)
    }

    @Test
    fun `rider tab routes are distinct and type-safe`() {
        val routes = RiderRootTabs.map { it.route() }
        assertEquals(routes.size, routes.distinct().size)
        assertEquals(RiderHome, RiderTab.HOME.route())
        assertEquals(RiderTripHistory, RiderTab.TRIPS.route())
        assertEquals(RiderBooking, RiderTab.BOOKING.route())
        assertEquals(RiderPromotions, RiderTab.PROMOTIONS.route())
        assertEquals(RiderAccount, RiderTab.ACCOUNT.route())
    }

    @Test
    fun `driver find rider action resolves home without a duplicate route`() {
        assertEquals(DriverHome, DriverTab.HOME.route())
        assertEquals(DriverHome, DriverTab.FIND_RIDER.route())
        assertEquals(DriverTrips, DriverTab.TRIPS.route())
        assertEquals(DriverIncome, DriverTab.INCOME.route())
        assertEquals(DriverAccount, DriverTab.ACCOUNT.route())
    }

    @Test
    fun `new production tab routes serialize`() {
        assertNotNull(json.encodeToString(RiderPromotions))
        assertNotNull(json.encodeToString(RiderAccount))
        assertNotNull(json.encodeToString(DriverTrips))
        assertNotNull(json.encodeToString(DriverIncome))
        assertNotNull(json.encodeToString(DriverAccount))
    }

    @Test
    fun `find rider request tokens are monotonic`() {
        assertEquals(1, nextFindRiderRequest(null))
        assertEquals(2, nextFindRiderRequest(1))
        assertEquals(9, nextFindRiderRequest(8))
    }

    @Test
    fun `gross amounts format without inventing payout decimals`() {
        assertEquals("480.000 ₫", formatGrossAmount(480_000L, "VND"))
        assertEquals("480.000 ₫", formatGrossAmount(480_000L, ""))
        assertEquals("480.000 USD", formatGrossAmount(480_000L, "USD"))
    }
}
