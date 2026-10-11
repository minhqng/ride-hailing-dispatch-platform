package dev.ridehailing.mobile.domain.location

import kotlinx.coroutines.flow.Flow

/**
 * Domain port for streaming location updates from device sensors (D-W04-04, docs/02 §7.5).
 * Implementation is provided by `:data` and isolated from third-party vendor frameworks.
 */
interface DriverLocationSource {
    fun updates(config: LocationCaptureConfig = LocationCaptureConfig()): Flow<LocationSample>
}
