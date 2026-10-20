package dev.ridehailing.mobile.data.location

import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory test double for [DriverLocationUploader] (D-W05-02, D-W05-03).
 *
 * Classification: PROPOSED_D_DOMAIN_DECISION
 *
 * Invariants:
 * - Allowed ONLY in debug builds with explicit fixture configuration (config.isDebug && config.useFixtures).
 * - Enforces ARCH-RH-004: must NEVER be bound in production release builds.
 * - Buffers incoming telemetry into [BoundedLocationBuffer] and reflects local buffer count.
 * - Does NOT perform HTTP transmission or pretend samples are delivered to a remote backend.
 */
class FixtureDriverLocationUploader(
    val buffer: BoundedLocationBuffer = BoundedLocationBuffer()
) : DriverLocationUploader {

    private val _uploadState = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
    override val uploadState: StateFlow<LocationUploadState> = _uploadState.asStateFlow()

    override fun enqueueSample(sample: LocationSample): Boolean {
        val accepted = buffer.enqueue(sample)
        if (accepted) {
            _uploadState.value = LocationUploadState.Buffering(buffer.size)
        }
        return accepted
    }

    override fun clearSamples() {
        buffer.clear()
        _uploadState.value = LocationUploadState.Idle
    }
}
