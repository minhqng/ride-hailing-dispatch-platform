package dev.ridehailing.mobile.presentation.navigation.production

import androidx.navigation.NavBackStackEntry

/**
 * SavedStateHandle key used by the Driver "Tìm khách" slot. The value is a
 * monotonic request token, never dispatch authority: DriverHome only scrolls
 * its existing GoOnline/find card and never mutates Driver state.
 */
const val FIND_RIDER_REQUEST_KEY: String = "production_find_rider_request"

/** Pure token increment so repeated center taps each produce a new focus event. */
fun nextFindRiderRequest(current: Int?): Int = (current ?: 0) + 1

/** Requests one DriverHome find-area focus without creating a second home entry. */
fun NavBackStackEntry.requestFindRiderFocus() {
    val handle = savedStateHandle
    handle[FIND_RIDER_REQUEST_KEY] = nextFindRiderRequest(handle.get<Int>(FIND_RIDER_REQUEST_KEY))
}

/**
 * Which of the two user-facing Driver destinations the single [DriverHome]
 * screen is presenting.
 *
 * This is a *presentation* choice, never dispatch authority: both modes read and
 * command the same [dev.ridehailing.mobile.presentation.driver.home.DriverHomeViewModel]
 * instance, the same Driver session, and the same operation pipeline. Nothing
 * here brings a Driver online.
 */
enum class DriverHomeMode {
    /** Operational summary: current status, earnings, trips, warnings. */
    OVERVIEW,

    /** Active dispatch workspace: map, GPS readiness, online control, offers. */
    FIND_RIDER
}

/**
 * SavedStateHandle key holding the requested [DriverHomeMode]. Stored per
 * DriverHome back-stack entry so switching to another tab and returning
 * preserves the mode the user last chose.
 */
const val DRIVER_HOME_MODE_KEY: String = "production_driver_home_mode"

/** Reads the entry's mode, defaulting to the overview the shell starts on. */
fun NavBackStackEntry.driverHomeMode(): DriverHomeMode {
    val stored = savedStateHandle.get<String>(DRIVER_HOME_MODE_KEY)
    return DriverHomeMode.entries.firstOrNull { it.name == stored } ?: DriverHomeMode.OVERVIEW
}

/** Records the requested presentation mode without touching Driver state. */
fun NavBackStackEntry.requestDriverHomeMode(mode: DriverHomeMode) {
    savedStateHandle[DRIVER_HOME_MODE_KEY] = mode.name
}
