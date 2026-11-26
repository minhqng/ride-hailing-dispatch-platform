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
