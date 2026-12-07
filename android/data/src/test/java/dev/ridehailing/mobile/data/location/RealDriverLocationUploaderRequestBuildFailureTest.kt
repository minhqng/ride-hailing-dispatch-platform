package dev.ridehailing.mobile.data.location

import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import java.lang.reflect.Proxy
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Failing-first regression pin for the boundary where the shipped Driver
 * location pipeline actually dies.
 *
 * Device evidence (artifacts/driver-location-pipeline-repair/raw/run1/logcat.txt,
 * 13 consecutive attempts 23:04:49Z..23:07:23Z on the instrumented qaRelease
 * artifact) shows the sample travelling the whole way —
 *
 *   enqueued -> flush drained 1 -> request dispatched -> failure
 *
 * — and the failure being a plain `java.lang.IllegalArgumentException` thrown
 * *inside* `driverApiService.uploadLocation(...)` before any response is read.
 * [RealDriverLocationUploader] catches it at `catch (e: Exception)` and reports
 * only `e.javaClass.simpleName`, so the log line reads
 * "Location upload failed before a response was read: IllegalArgumentException."
 * and the single sentence that would name the cause is discarded. That is why a
 * deterministic, 100 %-reproducible failure survived two slices of runtime
 * forensics as "no evidence".
 *
 * Retrofit resolves the response type of a service method when it parses the
 * method, i.e. before any I/O, so a construction failure here is never visible
 * in a gateway access log — exactly what was observed (zero POST /driver/location
 * while the caller reports success at every earlier boundary).
 *
 * These tests use only the JDK dynamic proxy as the double: no new dependency,
 * no mock framework, and the production [RealDriverLocationUploader] with its
 * real [BoundedLocationBuffer].
 */
class RealDriverLocationUploaderRequestBuildFailureTest {

    private fun sample(seq: Long = 183) = LocationSample(
        messageId = "m-$seq",
        deviceSessionId = "bbf3ff94-e4a2-4835-8d77-98b786a16fed",
        sequenceNo = seq,
        latitude = 10.7769,
        longitude = 106.7009,
        capturedAt = 1_796_227_478_925L,
        accuracyMeters = 5f,
        sessionEpoch = 3
    )

    /**
     * Stands in for the Retrofit service object whose method resolution fails:
     * the exception is thrown synchronously by the suspend call, before any
     * request exists, which is what a failed `ServiceMethod` parse does.
     */
    private fun apiThatFailsToBuildTheRequest(error: Throwable): DriverApiService =
        Proxy.newProxyInstance(
            DriverApiService::class.java.classLoader,
            arrayOf(DriverApiService::class.java)
        ) { _, _, _ ->
            throw error
        } as DriverApiService

    private fun uploader(
        api: DriverApiService,
        diagnostics: MutableList<String>
    ) = RealDriverLocationUploader(
        driverApiService = api,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        onUploadDiagnostic = { message -> diagnostics += message }
    )

    private fun awaitDiagnostic(
        diagnostics: MutableList<String>,
        needle: String,
        timeoutMs: Long = 10_000L
    ): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            // The uploader appends from an IO dispatcher, so every read takes a
            // locked snapshot; iterating the shared list directly can throw
            // ConcurrentModificationException and mask the real assertion.
            val snapshot = synchronized(diagnostics) { diagnostics.toList() }
            snapshot.firstOrNull { it.contains(needle) }?.let { return it }
            Thread.sleep(20)
        }
        val observed = synchronized(diagnostics) { diagnostics.toList() }
        throw AssertionError("No diagnostic containing '$needle' within ${timeoutMs}ms. Observed:\n" +
            observed.joinToString("\n"))
    }

    /**
     * THE FAILING TEST.
     *
     * The reported reason must carry the exception's own message, because the
     * class name alone cannot distinguish "the response type was shrunk out of
     * the artifact", "the @Body converter is missing", and "a header value is
     * malformed" — three different repairs. Today the message is dropped, so
     * this assertion fails and names the gap.
     */
    @Test
    fun `a request build failure is reported with the exception message, not only its class`() {
        val diagnostics = Collections.synchronizedList(mutableListOf<String>())
        val cause = "Unable to create converter for class " +
            "dev.ridehailing.mobile.data.remote.dto.LocationUploadResponseDto for method uploadLocation"
        val uploader = uploader(apiThatFailsToBuildTheRequest(IllegalArgumentException(cause)), diagnostics)

        assertTrue(uploader.enqueueSample(sample()))

        val reported = awaitDiagnostic(diagnostics, "failed before a response was read")
        assertTrue(
            "The single sentence that names the cause was discarded. Reported: <$reported>",
            reported.contains(cause)
        )
        assertTrue(
            "The throwable class must still be reported. Reported: <$reported>",
            reported.contains("IllegalArgumentException")
        )
    }

    /**
     * Guard, not the failing pin: a request-construction failure keeps the
     * sample, so nothing is "lost" — the pipeline retries the same broken call
     * forever at the capture cadence. That is precisely the steady state the
     * device reached (13/13 identical failures, buffer never draining to a
     * successful POST), and it means "no sample was dropped" must never be read
     * as "the upload path is healthy".
     */
    @Test
    fun `a request build failure retains the sample instead of dropping it`() {
        val diagnostics = Collections.synchronizedList(mutableListOf<String>())
        val uploader = uploader(
            apiThatFailsToBuildTheRequest(IllegalArgumentException("Unable to create @Body converter")),
            diagnostics
        )

        assertTrue(uploader.enqueueSample(sample()))
        awaitDiagnostic(diagnostics, "failed before a response was read")

        assertEquals(1, uploader.buffer.size)
        val state = uploader.uploadState.value
        assertTrue("Expected Failed, was $state", state is LocationUploadState.Failed)
    }
}
