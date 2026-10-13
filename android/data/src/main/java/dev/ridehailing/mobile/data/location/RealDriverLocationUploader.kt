package dev.ridehailing.mobile.data.location

import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.dto.LocationUploadRequestDto
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Production implementation of [DriverLocationUploader] transmitting validated
 * telemetry to the backend Driver service (W05 DriverEndpoints.cs).
 *
 * Behavior:
 * - Samples are validated by the domain model on construction and bounded by
 *   [BoundedLocationBuffer] (capacity + stationary conflation); overflow drops
 *   oldest first and is never unbounded.
 * - Each accepted sample is flushed oldest-first over HTTP on [scope]; delivery
 *   is confirmed only by a 2xx response. There is no fake "Delivered" state:
 *   success drains the buffer, failure surfaces [LocationUploadState.Failed]
 *   and retains the sample for retry. A 409 (driver not AVAILABLE / stale
 *   sample) is reported as Failed with the server state, never retried blindly.
 * - No tracking, session or permission authority is claimed here; transport
 *   failures never mutate authoritative Driver state.
 */
class RealDriverLocationUploader(
    private val driverApiService: DriverApiService,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    val buffer: BoundedLocationBuffer = BoundedLocationBuffer()
) : DriverLocationUploader {

    private val _uploadState = MutableStateFlow<LocationUploadState>(LocationUploadState.Idle)
    override val uploadState: StateFlow<LocationUploadState> = _uploadState.asStateFlow()

    override fun enqueueSample(sample: LocationSample): Boolean {
        val accepted = buffer.enqueue(sample)
        if (!accepted) {
            return false
        }
        _uploadState.value = LocationUploadState.Buffering(buffer.size)
        scope.launch { flushOldest() }
        return true
    }

    private suspend fun flushOldest() {
        val pending = buffer.drain()
        if (pending.isEmpty()) {
            _uploadState.value = LocationUploadState.Idle
            return
        }
        // Upload oldest-first; on the first failure the failed sample and
        // every unattempted sample are re-queued in order so nothing is lost.
        for (index in pending.indices) {
            val sample = pending[index]
            try {
                val response = driverApiService.uploadLocation(
                    LocationUploadRequestDto(
                        deviceSessionId = sample.deviceSessionId,
                        sequenceNo = sample.sequenceNo,
                        messageId = sample.messageId,
                        lat = sample.latitude,
                        lon = sample.longitude,
                        capturedAt = Instant.ofEpochMilli(sample.capturedAt).toString(),
                        accuracyMeters = sample.accuracyMeters?.toDouble()
                    )
                )
                if (!response.isSuccessful) {
                    requeueFrom(pending, index)
                    _uploadState.value = LocationUploadState.Failed(
                        "Upload rejected (${response.code()}); sample retained."
                    )
                    return
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                requeueFrom(pending, index)
                _uploadState.value = LocationUploadState.Failed(
                    "Upload failed: network unavailable; sample retained."
                )
                return
            } catch (e: Exception) {
                requeueFrom(pending, index)
                _uploadState.value = LocationUploadState.Failed(
                    "Upload failed: ${e.message}; sample retained."
                )
                return
            }
        }
        _uploadState.value = if (buffer.size == 0) {
            LocationUploadState.Idle
        } else {
            LocationUploadState.Buffering(buffer.size)
        }
    }

    private fun requeueFrom(pending: List<LocationSample>, index: Int) {
        for (i in index until pending.size) {
            buffer.enqueue(pending[i])
        }
    }
}
