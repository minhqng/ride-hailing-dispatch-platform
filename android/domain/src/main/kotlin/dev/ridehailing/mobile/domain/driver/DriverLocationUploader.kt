package dev.ridehailing.mobile.domain.driver

import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import kotlinx.coroutines.flow.StateFlow


/**
 * Domain port for accepting captured location telemetry into the upload seam (D-W05-02, docs/02 §7.5).
 *
 * Classification: PROPOSED_D_DOMAIN_DECISION
 *
 * Invariants:
 * - Free of Android SDK, Retrofit, OkHttp, or Service types.
 * - [uploadState] truthfully exposes local telemetry buffering/unavailability state.
 * - [enqueueSample] returns true if accepted into local buffer, false if rejected or dropped.
 */
interface DriverLocationUploader {
    val uploadState: StateFlow<LocationUploadState>
    fun enqueueSample(sample: LocationSample): Boolean
    fun clearSamples()
}
