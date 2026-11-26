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

/**
 * One slot of the production TỚI v2 five-slot bottom navigation.
 * Slot [ProductionCenterSlot] is the raised center action; every other slot is
 * a regular top-level tab.
 */
interface ProductionTabSpec {
    val slot: Int
    val label: String
}

const val ProductionCenterSlot: Int = 2

/**
 * Production Rider roots. The center action is the canonical [RiderBooking]
 * destination, so opening Booking from anywhere marks the same center slot.
 */
enum class RiderTab(
    override val slot: Int,
    override val label: String
) : ProductionTabSpec {
    HOME(0, "Trang chủ"),
    TRIPS(1, "Chuyến đi"),
    BOOKING(2, "Đặt xe"),
    PROMOTIONS(3, "Ưu đãi"),
    ACCOUNT(4, "Tài khoản");

    /** Navigation route for this slot. All routes are argumentless tabs. */
    fun route(): Any = when (this) {
        HOME -> RiderHome
        TRIPS -> RiderTripHistory
        BOOKING -> RiderBooking
        PROMOTIONS -> RiderPromotions
        ACCOUNT -> RiderAccount
    }
}

/**
 * Production Driver roots. [FIND_RIDER] is an action that returns to
 * [DriverHome] and focuses the authoritative GoOnline/find area; it never
 * creates a second Driver authority.
 */
enum class DriverTab(
    override val slot: Int,
    override val label: String
) : ProductionTabSpec {
    HOME(0, "Tổng quan"),
    TRIPS(1, "Chuyến"),
    FIND_RIDER(2, "Tìm khách"),
    INCOME(3, "Thu nhập"),
    ACCOUNT(4, "Tài khoản");

    val isPrimaryAction: Boolean get() = this == FIND_RIDER

    /** Navigation route for this slot. FIND_RIDER intentionally resolves home. */
    fun route(): Any = when (this) {
        HOME, FIND_RIDER -> DriverHome
        TRIPS -> DriverTrips
        INCOME -> DriverIncome
        ACCOUNT -> DriverAccount
    }
}

val RiderRootTabs: List<RiderTab> = RiderTab.entries

val DriverRootTabs: List<DriverTab> = DriverTab.entries
