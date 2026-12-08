package dev.ridehailing.mobile.presentation.platform.tracking

import android.util.Log
import dev.ridehailing.mobile.domain.driver.LocationServiceState
import dev.ridehailing.mobile.domain.driver.PermissionState
import dev.ridehailing.mobile.domain.driver.TrackingState
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * Backend matching drops Driver locations older than 60 seconds. A stationary
 * Driver receives no new LocationManager callbacks, so the last sample must be
 * re-sent with a fresh timestamp/sequence to stay dispatchable.
 */
private const val LOCATION_HEARTBEAT_INTERVAL_MS = 20_000L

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
    private val uploader: DriverLocationUploader? = null,
    /**
     * Canonical server grant id for the UI/telemetry session. Production wires
     * the durable Driver grant; a null value (legacy tests) keeps the explicit
     * caller-supplied id. A production provider that yields no grant fails
     * closed instead of displaying or uploading a locally invented session id.
     */
    private val sessionIdProvider: (suspend () -> String?)? = null,
    /**
     * Diagnosability seam for the delivery half of capture: whether a fix
     * reached this collector, and whether the uploader accepted it. The
     * platform's own "locations=N" provider statistic cannot answer either
     * question, so these facts must be reported by the process that observes
     * them. Diagnostics never affect tracking: the default swallows its own
     * failure.
     */
    private val onDeliveryDiagnostic: (message: String) -> Unit = { message ->
        runCatching { Log.i(TAG, message) }
    }
) {
    private val _trackingState = MutableStateFlow<TrackingState>(TrackingState.Stopped)
    val trackingState: StateFlow<TrackingState> = _trackingState.asStateFlow()

    private val _lastSample = MutableStateFlow<LocationSample?>(null)
    val lastSample: StateFlow<LocationSample?> = _lastSample.asStateFlow()

    private var trackingJob: Job? = null
    private var previewJob: Job? = null
    private var rejectionWatcher: Job? = null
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
        sessionId: String? = null
    ): Boolean = startTracking(scope, sessionId, previousCollector = trackingJob)

    /**
     * Re-arms the single capture collector under the current durable grant.
     *
     * A confirmed Driver session recovery adopts a grant, and
     * `DriverLifecycleSessionStore.adoptGrant` deliberately advances the
     * lifecycle generation to "fence collectors still carrying the retired
     * grant". A collector pins that generation only at start, so once it moves,
     * every fix the collector receives fails identity allocation and is
     * dropped before the uploader sees it — while [trackingState] keeps
     * reporting [TrackingState.Running]. Restarting capture is the intended
     * counterpart of that fence: the new collector pins the adopted
     * generation. The fence itself is never weakened.
     *
     * Refuses (returns false) unless capture is already [TrackingState.Running]
     * or [TrackingState.Starting], so this can never start capture for a Driver
     * whose status, grant, permission or provider prerequisites were never
     * approved: [startTracking] and its callers own those gates.
     *
     * @return true when a fresh collector was started.
     */
    fun restartTracking(
        scope: CoroutineScope,
        sessionId: String? = null
    ): Boolean {
        val current = _trackingState.value
        if (current !is TrackingState.Running && current !is TrackingState.Starting) return false
        val previousCollector = trackingJob
        stopTracking()
        return startTracking(scope, sessionId, previousCollector)
    }

    /**
     * [previousCollector] is supplied only by [restartTracking]: the fresh
     * collector waits for the cancelled one to finish its platform
     * `removeUpdates` cleanup, so a restart can never leave two registrations
     * delivering duplicate fixes.
     */
    private fun startTracking(
        scope: CoroutineScope,
        sessionId: String?,
        previousCollector: Job?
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
        // A terminal upload refusal (HTTP 409 STALE_COMMAND, or a retired
        // grant) means the local session identity no longer matches the
        // Driver's authoritative grant. Retrying the same sample can never
        // succeed, and a healthy-looking Running state would hide a Driver who
        // is not sharing any accepted position. Stop capture and surface an
        // honest Error so the UI offers session recovery instead.
        rejectionWatcher?.cancel()
        rejectionWatcher = uploader?.let { sink ->
            scope.launch {
                sink.uploadState.collect { state ->
                    if (state is LocationUploadState.Failed && state.terminal &&
                        generation == collectorGeneration &&
                        _trackingState.value is TrackingState.Running
                    ) {
                        // RecoveryRequired (not Error) so ordinary resume cannot
                        // restart capture under the same refused grant: only a
                        // confirmed recovery may unlock tracking again.
                        markRecoveryRequired(
                            "Location session rejected: phiên chia sẻ vị trí không còn hiệu lực. " +
                                "Khôi phục phiên để chia sẻ vị trí lại."
                        )
                    }
                }
            }
        }
        // A UI-only seed read must never compete with the authoritative
        // tracking collector or land after tracking ownership changed.
        previewJob?.cancel()
        previewJob = null

        trackingJob = scope.launch {
            previousCollector?.join()
            if (generation != collectorGeneration) return@launch
            var deliveredSamples = 0
            var refusedSamples = 0
            val heartbeatSequence = AtomicLong(0)
            // Keep the backend projection fresh while the Driver is stationary.
            // The source stops emitting fixes when nothing moves; matching
            // ignores locations older than 60 seconds.
            val heartbeatJob = CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
                while (isActive) {
                    delay(LOCATION_HEARTBEAT_INTERVAL_MS)
                    val last = _lastSample.value ?: continue
                    val sink = uploader ?: continue
                    val sequence = heartbeatSequence.updateAndGet { current ->
                        maxOf(current, last.sequenceNo) + 1
                    }
                    try {
                        sink.enqueueSample(
                            last.copy(
                                messageId = UUID.randomUUID().toString(),
                                sequenceNo = sequence,
                                capturedAt = System.currentTimeMillis()
                            )
                        )
                    } catch (_: Exception) {
                        // Heartbeat failures never crash tracking; the uploader
                        // surfaces transport state through uploadState.
                    }
                }
            }
            // The displayed/uploaded session id is always the server grant.
            // Never mint a local UUID when the production provider exists.
            val canonicalSessionId = sessionId ?: sessionIdProvider?.invoke()
            if (generation != collectorGeneration) return@launch
            if (canonicalSessionId.isNullOrBlank() && sessionIdProvider != null) {
                if (generation == collectorGeneration) {
                    _trackingState.value = TrackingState.Error(
                        "Driver session grant is not available; recover the Driver session before tracking."
                    )
                }
                return@launch
            }
            _trackingState.value = TrackingState.Running(
                sessionId = canonicalSessionId ?: UUID.randomUUID().toString(),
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
                        heartbeatSequence.updateAndGet { current -> maxOf(current, sample.sequenceNo) }
                        deliveredSamples++
                        if (deliveredSamples == 1 || deliveredSamples % DIAGNOSTIC_SAMPLE_STRIDE == 0) {
                            onDeliveryDiagnostic(
                                "Location capture delivered fix #$deliveredSamples " +
                                    "(sequence=${sample.sequenceNo}, epoch=${sample.sessionEpoch}, " +
                                    "capturedAt=${sample.capturedAt})."
                            )
                        }
                        // Production bridge: validated sample → bounded buffer → uploader.
                        // Uploader unavailable returns false; never fabricated as success.
                        if (uploader == null) {
                            if (deliveredSamples == 1) {
                                onDeliveryDiagnostic(
                                    "Location capture has no Driver location uploader wired: captured fixes " +
                                        "are kept for display only and nothing will be transmitted."
                                )
                            }
                        } else {
                            try {
                                if (!uploader.enqueueSample(sample)) {
                                    refusedSamples++
                                    if (refusedSamples == 1) {
                                        onDeliveryDiagnostic(
                                            "The Driver location uploader refused a captured fix " +
                                                "(buffer refused or sample rejected; see uploadState)."
                                        )
                                    }
                                }
                            } catch (_: Exception) {
                                // Enqueue must never crash tracking; uploader surfaces Failed.
                            }
                        }
                    }
            } finally {
                heartbeatJob.cancel()
                if (generation == collectorGeneration && _trackingState.value is TrackingState.Running) {
                    _trackingState.value = TrackingState.Stopped
                }
            }
        }
        return true
    }

    /**
     * UI-only one-shot seed for the Driver Home map.
     *
     * Collects at most one emission from the location source and retains it
     * for display. The Android source emits the freshest usable last-known fix
     * immediately, so this returns even when a fresh GPS update is slow. It
     * never changes [trackingState], never enqueues an upload and never mints
     * a session: identity allocation remains the source's responsibility.
     * Used only by an explicit user retry, never as background capture.
     */
    fun requestLastKnownSample(scope: CoroutineScope) {
        if (_trackingState.value is TrackingState.Running ||
            _trackingState.value is TrackingState.Starting
        ) {
            return
        }
        if (previewJob?.isActive == true) return
        val generation = collectorGeneration
        previewJob = scope.launch {
            try {
                val sample = withTimeoutOrNull(PREVIEW_TIMEOUT_MILLIS) {
                    locationSource.updates(captureConfig).firstOrNull()
                }
                if (sample != null && generation == collectorGeneration &&
                    _trackingState.value !is TrackingState.Running &&
                    _trackingState.value !is TrackingState.Starting
                ) {
                    _lastSample.value = sample
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A preview failure is not a tracking failure: the placeholder
                // stays with its retry action and truthful no-fix copy.
            }
        }
    }

    fun stopTracking() {
        collectorGeneration++
        previewJob?.cancel()
        previewJob = null
        rejectionWatcher?.cancel()
        rejectionWatcher = null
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
        previewJob?.cancel()
        previewJob = null
        _lastSample.value = null
    }

    private companion object {
        /**
         * Bounded wait for a UI seed. The Android source emits last-known
         * immediately; this only caps a genuinely absent fix so the retry
         * action cannot start an indefinite collector.
         */
        const val PREVIEW_TIMEOUT_MILLIS = 5_000L

        /** Every Nth delivered fix is reported, so a run yields a countable receipt without flooding. */
        const val DIAGNOSTIC_SAMPLE_STRIDE = 20

        private const val TAG = "DriverTracking"
    }
}

