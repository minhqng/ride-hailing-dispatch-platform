package dev.ridehailing.mobile.presentation.map

/**
 * Which trip endpoint a map selection targets (W14 map slice).
 *
 * UI-owned enumeration: it never reaches domain or CreateRide logic; the
 * ViewModel translates a selection into the canonical coordinate strings.
 */
enum class MapPointTarget {
    PICKUP,
    DROPOFF,
}
