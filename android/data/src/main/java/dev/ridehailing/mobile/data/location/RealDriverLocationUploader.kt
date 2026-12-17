package dev.ridehailing.mobile.data.location

import android.util.Log
import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.dto.LocationUploadRequestDto
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverSessionGrants
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Job
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.currentCoroutineContext
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock


/**
 * Production implementation of [DriverLocationUploader] transmitting validated
 * telemetry to the backend Driver service (W05 DriverEndpoints.cs).
 *
 * Authoritative buffer/flush policy (F-06):
 * - Samples are validated by the domain model on construction and bounded by
 *   [BoundedLocationBuffer] (capacity 50 + stationary conflation); overflow
 *   deterministically drops the oldest unsent sample, never unbounded.
 * - Flushes are serialized by a Mutex (single consumer): concurrent
 *   enqueue-triggered flushes never compete, FIFO is preserved for retained
 *   samples. Requeue inserts at the front so samples enqueued during a flush
 *   stay behind the failed + unattempted batch.
 * - Delivery is confirmed only by 2xx. No fake success.
 * - 409/400 terminal rejection: the rejected sample is dropped (never
 *   retried blindly), remaining samples continue in order.
 * - Transient 5xx/network/408/429/401/403: the failed sample and all
 *   unattempted samples are retained at the front, no retry storm (single
 *   retry on next enqueue, no loop).
 * - No tracking, session or permission authority is claimed here; transport
 *   failures never mutate authoritative Driver state.
 */
class RealDriverLocationUploader(
    private val driverApiService: DriverApiService,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    val buffer: BoundedLocationBuffer = BoundedLocationBuffer(),
    private val sessionGrants: DriverSessionGrants? = null,
    /**
     * Diagnosability seam for samples the current grant refuses. The sample is
     * still never transmitted — this only makes the drop visible, so a fenced
     * or rotated grant can no longer look like a healthy upload path while the
     * Driver UI reports "Online". Diagnostics must never affect delivery, so
     * the production default swallows its own failure.
     */
    private val onUploadSkipped: (reason: String) -> Unit = { reason ->
        runCatching { Log.w(TAG, reason) }
    },
    /**
     * Diagnosability seam for the transmission half of the pipeline: whether a
     * flush was scheduled, what it drained, what it attempted and what the
     * server answered. `uploadState` alone cannot distinguish "nothing was
     * ever enqueued" from "a flush was suppressed" from "a request failed
     * before it left the device", and those are repaired by different actions.
     * Reporting only; it never changes what is transmitted.
     */
    private val onUploadDiagnostic: (message: String) -> Unit = { message ->
        runCatching { Log.i(TAG, message) }
    }
) : DriverLocationUploader {

    private companion object {
        const val TAG = "DriverLocationUpload"

        /**
         * Bound on a reported client-stack failure message. The message names a
         * class or a field; it never carries a request body. The cap keeps a
         * pathological message from flooding the device log.
         */
        const val MAX_REPORTED_FAILURE_CHARS = 200
    }

    private val _uploadState = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
    override val uploadState: StateFlow<LocationUploadState> = _uploadState.asStateFlow()

    private val flushMutex = Mutex()
    private val lifecycle = AtomicLong()
    private val activeFlush = AtomicReference<Job?>(null)

    init {
        // Application-scoped uploader observes logout even when Home is absent.
        sessionGrants?.addInvalidationListener { clearSamples() }
    }

    override fun enqueueSample(sample: LocationSample): Boolean {
        val accepted = buffer.enqueue(sample)
        if (!accepted) {
            return false
        }
        _uploadState.value = LocationUploadState.Buffering(buffer.size)
        val generation = lifecycle.get()
        onUploadDiagnostic(
            "Location upload enqueued: sequence=${sample.sequenceNo}, epoch=${sample.sessionEpoch}, " +
                "buffered=${buffer.size}, generation=$generation."
        )
        scope.launch { flushOldest(generation) }
        return true
    }


    override fun clearSamples() {
        // Identity boundary (logout, account replacement, invalidation): these
        // samples belong to a principal that is no longer current, so they are
        // discarded — never transmitted. The count is reported because a silent
        // discard is indistinguishable from a healthy upload path.
        val discarded = buffer.size
        lifecycle.incrementAndGet()
        activeFlush.getAndSet(null)?.cancel()
        buffer.clear()
        _uploadState.value = LocationUploadState.Idle
        if (discarded > 0) {
            onUploadSkipped(
                "Location upload dropped $discarded buffered sample(s) at the Driver identity " +
                    "boundary (clearSamples)."
            )
        }
    }

    private suspend fun flushOldest(generation: Long) {
        flushMutex.withLock {
            if (generation != lifecycle.get()) {
                onUploadDiagnostic(
                    "Location upload flush skipped: the uploader identity changed while the batch waited " +
                        "(batch generation=$generation, current=${lifecycle.get()}, buffered=${buffer.size})."
                )
                return
            }
            activeFlush.set(currentCoroutineContext()[Job])
            val pending = buffer.drain()
            if (pending.isEmpty()) {
                onUploadDiagnostic("Location upload flush ran with no buffered sample.")
                _uploadState.value = LocationUploadState.Idle
                return
            }
            val retiredEpochs = sessionGrants?.retiredSessionEpochs() ?: emptySet()
            val pendingTransmit = pending.filter { it.sessionEpoch !in retiredEpochs }
            val suppressed = pending.size - pendingTransmit.size
            onUploadDiagnostic(
                "Location upload flush drained ${pending.size} sample(s); transmitting " +
                    "${pendingTransmit.size} after the retired-epoch filter (retired=$retiredEpochs)."
            )
            if (pendingTransmit.isEmpty()) {
                if (buffer.size > 0) {
                    _uploadState.value = LocationUploadState.Buffering(buffer.size)
                } else if (suppressed > 0) {
                    _uploadState.value = LocationUploadState.Failed(
                        "Retired-session samples suppressed ($suppressed); no request sent."
                    )
                } else {
                    _uploadState.value = LocationUploadState.Idle
                }
                return
            }
            // Upload oldest-first. Terminal rejections drop only the rejected
            // sample and continue with the in-memory batch; transient failures
            // retain failed + unattempted at the front and stop (no retry storm).
            var staleFix = false
            var sawTerminal = false
            var terminalCode = 0
            var grantSuppressed = 0
            var grantSuppressionContext: String? = null
            for (index in pendingTransmit.indices) {
                val sample = pendingTransmit[index]
                if (generation != lifecycle.get()) {
                    reportAbandonedBatch(index, pendingTransmit, "the uploader was cleared for another identity")
                    return
                }
                if (sessionGrants?.canUpload(sample) == false) {
                    // Fence, not policy: the sample is still never sent. It is
                    // reported instead of vanishing, because a silent drop here
                    // is indistinguishable from a healthy upload path; the
                    // reported epochs are what separate a superseded grant from
                    // a retired epoch.
                    grantSuppressed++
                    val context = grantSuppressionContext
                        ?: ("currentEpoch=" + runCatching { sessionGrants?.persistedSessionEpoch() }.getOrNull() +
                            ", retiredEpochs=$retiredEpochs").also { grantSuppressionContext = it }
                    onUploadSkipped(
                        "Location sample not uploaded: the Driver session grant is not current " +
                            "(epoch=${sample.sessionEpoch}, session=${sample.deviceSessionId}, " +
                            "sequence=${sample.sequenceNo}; $context)."
                    )
                    continue
                }
                if (generation != lifecycle.get()) {
                    reportAbandonedBatch(index, pendingTransmit, "the uploader was cleared for another identity")
                    return
                }
                try {
                    onUploadDiagnostic(
                        "Location upload request dispatched: sequence=${sample.sequenceNo}, " +
                            "epoch=${sample.sessionEpoch}, accuracy=${sample.accuracyMeters}."
                    )
                    val response = driverApiService.uploadLocation(
                        LocationUploadRequestDto(
                            deviceSessionId = sample.deviceSessionId,
                            sequenceNo = sample.sequenceNo,
                            messageId = sample.messageId,
                            lat = sample.latitude,
                            lon = sample.longitude,
                            capturedAt = Instant.ofEpochMilli(sample.capturedAt).toString(),
                            accuracyMeters = sample.accuracyMeters?.toDouble(),
                            sessionEpoch = sample.sessionEpoch
                        )
                    )
                    onUploadDiagnostic(
                        "Location upload response: sequence=${sample.sequenceNo}, HTTP ${response.code()}."
                    )
                    if (generation != lifecycle.get()) return
                    if (response.isSuccessful) {
                        staleFix = false
                        continue
                    }
                    val code = response.code()
                    // A cached fix can predate GoOnline. Restarting the session here
                    // resubscribes to that same fix, preventing a live update.
                    if (code == 409 && isStaleFix(response.errorBody()?.string())) {
                        staleFix = true
                        onUploadDiagnostic("Location fix predates Driver state. Waiting for a newer fix.")
                        continue
                    }
                    if (code == 409 || (code in 400..499 && code != 408 && code != 429 && code != 401 && code != 403)) {
                        // Terminal: drop rejected, continue with remaining batch.
                        sawTerminal = true
                        terminalCode = code
                        continue
                    } else {
                        // Transient (5xx, 408, 429, 401, 403): retain failed +
                        // unattempted at front, stop.
                        requeueFront(pendingTransmit, index)
                        _uploadState.value = LocationUploadState.Failed(
                            "Upload failed ($code); sample retained."
                        )
                        return
                    }
                } catch (e: CancellationException) {
                    // Cancellation: retain failed + unattempted, propagate.
                    // When the batch was cancelled by clearSamples the samples
                    // belong to a retired identity and must never be sent, so
                    // they are dropped — and reported, not silently lost.
                    if (generation == lifecycle.get()) {
                        requeueFront(pendingTransmit, index)
                    } else {
                        reportAbandonedBatch(index, pendingTransmit, "the upload batch was cancelled by clearSamples")
                    }
                    throw e
                } catch (e: IOException) {
                    onUploadDiagnostic(
                        "Location upload failed before a response was read: ${e.javaClass.simpleName}."
                    )
                    if (generation != lifecycle.get()) return
                    requeueFront(pendingTransmit, index)
                    _uploadState.value = LocationUploadState.Failed(
                        "Upload failed: network unavailable; sample retained."
                    )
                    return
                } catch (e: Exception) {
                    // A failure raised inside the client stack before a response
                    // exists names its own cause in its message (for example a
                    // response type the optimized build no longer contains). The
                    // class name alone cannot separate those causes, and each one
                    // is a different repair, so the message is reported — bounded,
                    // and never the request body (coordinates and identifiers are
                    // not part of any such message).
                    onUploadDiagnostic(
                        "Location upload failed before a response was read: " +
                            "${e.javaClass.simpleName}: " +
                            (e.message?.take(MAX_REPORTED_FAILURE_CHARS) ?: "no message")
                    )
                    if (generation != lifecycle.get()) return
                    requeueFront(pendingTransmit, index)
                    _uploadState.value = LocationUploadState.Failed(
                        "Upload failed: ${e.message}; sample retained."
                    )
                    return
                }
            }
            _uploadState.value = when {
                buffer.size > 0 -> LocationUploadState.Buffering(buffer.size)
                sawTerminal -> LocationUploadState.Failed(
                    "Upload rejected ($terminalCode); rejected sample dropped.",
                    terminal = true
                )
                suppressed > 0 -> LocationUploadState.Failed(
                    "Retired-session samples suppressed ($suppressed); no request sent.",
                    terminal = true
                )
                grantSuppressed > 0 -> LocationUploadState.Failed(
                    "Driver session grant is not current; $grantSuppressed sample(s) not sent " +
                        "($grantSuppressionContext).",
                    terminal = true
                )
                staleFix -> LocationUploadState.Failed(
                    "Vị trí đã cũ. Đang chờ cập nhật vị trí mới.",
                    terminal = false
                )
                else -> LocationUploadState.Idle
            }
        }
    }

    private fun isStaleFix(body: String?): Boolean = try {
        body != null && Json.parseToJsonElement(body).jsonObject["code"]?.jsonPrimitive?.content == "STALE_FIX"
    } catch (_: IllegalArgumentException) {
        false
    }

    private fun requeueFront(pendingTransmit: List<LocationSample>, fromIndex: Int) {
        if (fromIndex >= pendingTransmit.size) return
        buffer.prependAll(pendingTransmit.subList(fromIndex, pendingTransmit.size))
    }

    /**
     * A drained batch that will never be transmitted. This only happens when the
     * uploader was cleared for another identity (logout, account replacement,
     * session invalidation): dropping is correct there, but it must be visible,
     * because "some samples were discarded" and "the upload path is healthy"
     * are indistinguishable in `uploadState` alone.
     */
    private fun reportAbandonedBatch(
        fromIndex: Int,
        pendingTransmit: List<LocationSample>,
        reason: String
    ) {
        val dropped = pendingTransmit.size - fromIndex
        if (dropped <= 0) return
        onUploadSkipped(
            "Location upload abandoned: $dropped drained sample(s) will never be sent ($reason)."
        )
    }
}
