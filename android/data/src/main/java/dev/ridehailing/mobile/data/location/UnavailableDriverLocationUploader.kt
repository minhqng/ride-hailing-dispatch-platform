package dev.ridehailing.mobile.data.location

import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Fail-closed production adapter for [DriverLocationUploader].
 *
 * Invariants:
 * - Active in production and normal debug builds while the backend telemetry ingestion routes are unmapped.
 * - [uploadState] truthfully exposes [LocationUploadState.Unavailable].
 * - [enqueueSample] rejects telemetry samples (returns false) without unbounded memory retention.
 * - NEVER simulates remote delivery or fake HTTP transmission.
 */
class UnavailableDriverLocationUploader(
    private val unavailableReason: String = "Location upload service is currently unavailable."
) : DriverLocationUploader {

    private val _uploadState = MutableStateFlow<LocationUploadState>(
        LocationUploadState.Unavailable(unavailableReason)
    )
    override val uploadState: StateFlow<LocationUploadState> = _uploadState.asStateFlow()

    override fun enqueueSample(sample: LocationSample): Boolean {
        // Telemetry service is unavailable; reject sample deterministically without retention
        return false
    }

    override fun clearSamples() {
        // Nothing retained by construction.
    }
}
