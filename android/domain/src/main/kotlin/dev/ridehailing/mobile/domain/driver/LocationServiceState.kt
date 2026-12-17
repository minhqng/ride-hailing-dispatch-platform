package dev.ridehailing.mobile.domain.driver

/**
 * Domain representation of device system location service toggle state.
 * Separate from runtime permission state.
 */
sealed interface LocationServiceState {
    data object Enabled : LocationServiceState
    data object Disabled : LocationServiceState
}
