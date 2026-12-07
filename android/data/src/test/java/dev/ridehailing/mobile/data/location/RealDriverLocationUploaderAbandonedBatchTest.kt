package dev.ridehailing.mobile.data.location

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.location.LocationSample
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A batch that will never be transmitted must say so.
 *
 * `clearSamples()` runs at the Driver identity boundary (logout, account
 * replacement, invalidation) and can cancel an in-flight flush while a further
 * sample is still buffered. Dropping both is correct — they belong to a
 * principal that is no longer current — but dropping them silently is how
 * "samples were discarded" became indistinguishable from "the upload path is
 * healthy".
 *
 * The test is synchronised on the server's own request count, not on sleeps:
 * once the first upload is on the wire the flush has drained and holds the
 * flush mutex, so the second sample is provably buffered and the in-flight
 * batch is provably the drained one.
 */
class RealDriverLocationUploaderAbandonedBatchTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun sample(sequenceNo: Long) = LocationSample(
        messageId = "abandoned-$sequenceNo",
        deviceSessionId = "abandoned-session",
        sequenceNo = sequenceNo,
        latitude = 10.7629 + sequenceNo * 0.0001,
        longitude = 106.6820 + sequenceNo * 0.0001,
        capturedAt = System.currentTimeMillis(),
        accuracyMeters = 5f,
        sessionEpoch = 2L
    )

    private fun await(timeoutMs: Long = 10_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) Thread.sleep(25)
    }

    @Test
    fun `a batch abandoned by clearSamples is reported, never sent, never retried`() = runBlocking {
        // The first upload is held on the wire so the identity boundary lands
        // while it is in flight.
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"code":"APPLIED","state":null}""")
                .setBodyDelay(5, TimeUnit.SECONDS)
        )
        val diagnostics = mutableListOf<String>()
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = false,
            connectTimeoutSeconds = 5,
            readTimeoutSeconds = 5,
            writeTimeoutSeconds = 5
        )
        val client = HttpClientFactory.createOkHttpClient(config)
        val retrofit = HttpClientFactory.createRetrofit(config, client)
        val uploader = RealDriverLocationUploader(
            retrofit.create(DriverApiService::class.java),
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            onUploadSkipped = { reason -> diagnostics += reason }
        )

        uploader.enqueueSample(sample(1))
        await { server.requestCount >= 1 }
        assertEquals("the first sample must be on the wire", 1, server.requestCount)

        // The flush mutex is held by the in-flight upload, so this sample stays
        // buffered until the boundary clears it.
        uploader.enqueueSample(sample(2))
        assertEquals("the second sample must be buffered behind the in-flight flush", 1, uploader.buffer.size)

        uploader.clearSamples()

        await { diagnostics.size >= 2 }
        assertEquals("both discards must be reported exactly once, got: $diagnostics", 2, diagnostics.size)
        assertTrue(
            "the drained in-flight batch must be reported, got: $diagnostics",
            diagnostics.any {
                it.contains("abandoned") && it.contains("1 drained sample(s)") && it.contains("clearSamples")
            }
        )
        assertTrue(
            "the buffered sample discarded by the boundary must be reported, got: $diagnostics",
            diagnostics.any { it.contains("1 buffered sample(s)") && it.contains("clearSamples") }
        )

        assertEquals("no further request may leave the device", 1, server.requestCount)
        assertEquals("the abandoned batch must not be retained", 0, uploader.buffer.size)
    }
}
