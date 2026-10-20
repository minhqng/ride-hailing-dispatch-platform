package dev.ridehailing.mobile.data.location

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
    private val sessionGrants: DriverSessionGrants? = null
) : DriverLocationUploader {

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
        scope.launch { flushOldest(generation) }
        return true
    }


    override fun clearSamples() {
        lifecycle.incrementAndGet()
        activeFlush.getAndSet(null)?.cancel()
        buffer.clear()
        _uploadState.value = LocationUploadState.Idle
    }

    private suspend fun flushOldest(generation: Long) {
        flushMutex.withLock {
            if (generation != lifecycle.get()) return
            activeFlush.set(currentCoroutineContext()[Job])
            val pending = buffer.drain()
            if (pending.isEmpty()) {
                _uploadState.value = LocationUploadState.Idle
                return
            }
            val retiredEpochs = sessionGrants?.retiredSessionEpochs() ?: emptySet()
            val pendingTransmit = pending.filter { it.sessionEpoch !in retiredEpochs }
            val suppressed = pending.size - pendingTransmit.size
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
            var sawTerminal = false
            var terminalCode = 0
            for (index in pendingTransmit.indices) {
                val sample = pendingTransmit[index]
                if (generation != lifecycle.get()) return
                if (sessionGrants?.canUpload(sample) == false) continue
                if (generation != lifecycle.get()) return
                try {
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
                    if (generation != lifecycle.get()) return
                    if (response.isSuccessful) {
                        continue
                    }
                    val code = response.code()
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
                    if (generation == lifecycle.get()) requeueFront(pendingTransmit, index)
                    throw e
                } catch (e: IOException) {
                    if (generation != lifecycle.get()) return
                    requeueFront(pendingTransmit, index)
                    _uploadState.value = LocationUploadState.Failed(
                        "Upload failed: network unavailable; sample retained."
                    )
                    return
                } catch (e: Exception) {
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
                    "Upload rejected ($terminalCode); rejected sample dropped."
                )
                suppressed > 0 -> LocationUploadState.Failed(
                    "Retired-session samples suppressed ($suppressed); no request sent."
                )
                else -> LocationUploadState.Idle
            }
        }
    }

    private fun requeueFront(pendingTransmit: List<LocationSample>, fromIndex: Int) {
        if (fromIndex >= pendingTransmit.size) return
        buffer.prependAll(pendingTransmit.subList(fromIndex, pendingTransmit.size))
    }
}
