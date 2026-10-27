package dev.ridehailing.mobile.presentation.platform.tracking

import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Presentation-level coordinator for local driver location tracking (D-W04-06, D-W04-07).
 *
 * Production bridge (F-05): the single collector of [locationSource] in
 * production. Each validated sample is stored as [_lastSample] for UI and
 * forwarded to [uploader] (bounded buffer → backend). No second location
 * client is created; the foreground service is lifecycle-only (notification),
 * never a parallel collector.
 *
 * Invariants:
 * - Validates legal prerequisites before starting.
 * - Does NOT mutate backend Driver state.
 * - Manages local [TrackingState] deterministically.
 * - Transport failures never mutate authoritative Driver state; uploader
 *   unavailable never fabricates delivery success.
 */
class DriverTrackingCoordinator(
    private val locationSource: DriverLocationSource,
    private val captureConfig: LocationCaptureConfig = LocationCaptureConfig(),
    private val uploader: DriverLocationUploader? = null
) {
    private val _trackingState = MutableStateFlow<TrackingState>(TrackingState.Stopped)
    val trackingState: StateFlow<TrackingState> = _trackingState.asStateFlow()

    private val _lastSample = MutableStateFlow<LocationSample?>(null)
    val lastSample: StateFlow<LocationSample?> = _lastSample.asStateFlow()

    private var trackingJob: Job? = null
    private var collectorGeneration = 0L

    fun canStartTracking(
        permissionState: PermissionState,
        locationServiceState: LocationServiceState
    ): Boolean {
        val hasPermission = permissionState is PermissionState.Granted
        val hasService = locationServiceState is LocationServiceState.Enabled
        val isStoppedOrError = _trackingState.value is TrackingState.Stopped || _trackingState.value is TrackingState.Error
        return hasPermission && hasService && isStoppedOrError
    }

    fun startTracking(
        scope: CoroutineScope,
        sessionId: String = UUID.randomUUID().toString()
    ): Boolean {
        // RecoveryRequired refuses capture: only a confirmed recovery
        // (clearRecoveryRequired → Stopped) may unlock tracking again.
        if (_trackingState.value is TrackingState.Running || _trackingState.value is TrackingState.Starting ||
            _trackingState.value is TrackingState.RecoveryRequired
        ) {
            return false
        }

        _trackingState.value = TrackingState.Starting
        val generation = ++collectorGeneration
        trackingJob?.cancel()

        trackingJob = scope.launch {
            _trackingState.value = TrackingState.Running(
                sessionId = sessionId,
                startedAt = System.currentTimeMillis()
            )
            try {
                locationSource.updates(captureConfig)
                    .catch { e ->
                        if (generation != collectorGeneration) return@catch
                        _trackingState.value = TrackingState.Error(
                            e.message ?: "Location tracking encountered an unexpected error."
                        )
                    }
                    .collect { sample ->
                        if (generation != collectorGeneration) return@collect
                        _lastSample.value = sample
                        // Production bridge: validated sample → bounded buffer → uploader.
                        // Uploader unavailable returns false; never fabricated as success.
                        try {
                            uploader?.enqueueSample(sample)
                        } catch (_: Exception) {
                            // Enqueue must never crash tracking; uploader surfaces Failed.
                        }
                    }
            } finally {
                if (generation == collectorGeneration && _trackingState.value is TrackingState.Running) {
                    _trackingState.value = TrackingState.Stopped
                }
            }
        }
        return true
    }

    fun stopTracking() {
        collectorGeneration++
        if (_trackingState.value is TrackingState.Stopped) return

        _trackingState.value = TrackingState.Stopping
        trackingJob?.cancel()
        trackingJob = null
        _trackingState.value = TrackingState.Stopped
    }


    fun markRecoveryRequired(reason: String) {
        collectorGeneration++
        val trackingJob = trackingJob
        if (trackingJob != null) {
            trackingJob.cancel()
            this.trackingJob = null
        }
        _trackingState.value = TrackingState.RecoveryRequired(reason)
    }

    /**
     * Exits the recovery requirement after a confirmed recovery (a grant was
     * durably adopted from the server) so ordinary tracking can start again.
     * No-op for any other state — silently restarting capture from
     * RecoveryRequired without a recovered grant would risk stale-epoch
     * writes, which this API refuses by construction.
     */
    fun clearRecoveryRequired() {
        if (_trackingState.value is TrackingState.RecoveryRequired) {
            _trackingState.value = TrackingState.Stopped
        }
    }

    fun foregroundServiceFailed(message: String) {
        stopTracking()
        _trackingState.value = TrackingState.Error(message)
    }

    /**
     * Drops the sample retained only for UI. Used when the owning Driver
     * identity/session ends so a later account can never observe it.
     */
    fun clearRetainedState() {
        _lastSample.value = null
    }
}
