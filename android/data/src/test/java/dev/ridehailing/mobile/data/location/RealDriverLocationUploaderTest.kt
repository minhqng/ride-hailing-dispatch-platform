package dev.ridehailing.mobile.data.location

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Uploader proofs for the W05 telemetry seam against a real HTTP stack.
 * Uses MockWebServer with the production converter and [RealDriverLocationUploader];
 * only the coroutine scope is test-controlled. Samples are never claimed delivered
 * without a 2xx response, and failures retain the sample for retry.
 */
class RealDriverLocationUploaderTest {

    private lateinit var server: MockWebServer

    private fun sample(seq: Long = 1) = LocationSample(
        messageId = "m-$seq",
        deviceSessionId = "sess-1",
        sequenceNo = seq,
        latitude = 10.7629 + seq * 0.0001,
        longitude = 106.6820 + seq * 0.0001,
        capturedAt = System.currentTimeMillis(),
        accuracyMeters = 5f
    )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun uploader(scope: CoroutineScope): RealDriverLocationUploader {
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = false,
            connectTimeoutSeconds = 5,
            readTimeoutSeconds = 5,
            writeTimeoutSeconds = 5
        )
        val client = HttpClientFactory.createOkHttpClient(config)
        val retrofit = HttpClientFactory.createRetrofit(config, client)
        return RealDriverLocationUploader(
            retrofit.create(DriverApiService::class.java),
            scope
        )
    }

    // The uploader flushes on background threads over real HTTP; tests poll for
    // the terminal state with a bounded deadline rather than virtual time.
    private fun awaitSettled(uploader: RealDriverLocationUploader, timeoutMs: Long = 10_000L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (uploader.uploadState.value is LocationUploadState.Buffering &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(25)
        }
    }

    @Test
    fun `accepted sample is posted and buffer drains`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"code":"APPLIED","state":null}""")
        )
        val uploader = uploader(CoroutineScope(SupervisorJob() + Dispatchers.IO))
        assertTrue(uploader.enqueueSample(sample().copy(sessionEpoch = 8)))
        val recorded = server.takeRequest(10, TimeUnit.SECONDS)
        assertEquals("/driver/location", recorded?.path)
        assertTrue(recorded!!.body.readUtf8().contains("\"sessionEpoch\":8"))
        awaitSettled(uploader)
        assertEquals(0, uploader.buffer.size)
        assertTrue(uploader.uploadState.value is LocationUploadState.Idle)
    }

    @Test
    fun `rejected 409 drops terminal sample and reports Failed`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"code":"STATE_CONFLICT"}"""))
        val uploader = uploader(CoroutineScope(SupervisorJob() + Dispatchers.IO))
        assertTrue(uploader.enqueueSample(sample()))
        val recorded = server.takeRequest(10, TimeUnit.SECONDS)
        assertEquals("/driver/location", recorded?.path)
        awaitSettled(uploader)
        // Terminal 409 is dropped (never retried blindly), not retained.
        assertEquals(0, uploader.buffer.size)
        assertTrue(uploader.uploadState.value is LocationUploadState.Failed)
    }

    @Test
    fun `transient 500 retains sample for retry`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"code":"TRANSIENT"}"""))
        val uploader = uploader(CoroutineScope(SupervisorJob() + Dispatchers.IO))
        assertTrue(uploader.enqueueSample(sample()))
        server.takeRequest(10, TimeUnit.SECONDS)
        awaitSettled(uploader)
        assertEquals(1, uploader.buffer.size)
        assertTrue(uploader.uploadState.value is LocationUploadState.Failed)
    }

    @Test
    fun `concurrent enqueues preserve FIFO order`() = runBlocking {
        repeat(3) {
            server.enqueue(
                MockResponse().setResponseCode(200)
                    .setBody("""{"code":"APPLIED","state":null}""")
            )
        }
        val uploader = uploader(CoroutineScope(SupervisorJob() + Dispatchers.IO))
        assertTrue(uploader.enqueueSample(sample(seq = 1)))
        assertTrue(uploader.enqueueSample(sample(seq = 2)))
        assertTrue(uploader.enqueueSample(sample(seq = 3)))
        val first = server.takeRequest(10, TimeUnit.SECONDS)
        val second = server.takeRequest(10, TimeUnit.SECONDS)
        val third = server.takeRequest(10, TimeUnit.SECONDS)
        // FIFO: request bodies arrive in sequence order.
        assertTrue(first?.body?.readUtf8()?.contains("\"sequenceNo\":1") == true)
        assertTrue(second?.body?.readUtf8()?.contains("\"sequenceNo\":2") == true)
        assertTrue(third?.body?.readUtf8()?.contains("\"sequenceNo\":3") == true)
        awaitSettled(uploader)
        assertEquals(0, uploader.buffer.size)
    }

    @Test
    fun `terminal 409 then success drops first and delivers second`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"code":"STATE_CONFLICT"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"code":"APPLIED","state":null}""")
        )
        val uploader = uploader(CoroutineScope(SupervisorJob() + Dispatchers.IO))
        assertTrue(uploader.enqueueSample(sample(seq = 1)))
        assertTrue(uploader.enqueueSample(sample(seq = 2)))
        val first = server.takeRequest(10, TimeUnit.SECONDS)
        val second = server.takeRequest(10, TimeUnit.SECONDS)
        // Both attempted once, in FIFO order, no blind retry of the 409.
        assertTrue(first?.body?.readUtf8()?.contains("\"sequenceNo\":1") == true)
        assertTrue(second?.body?.readUtf8()?.contains("\"sequenceNo\":2") == true)
        awaitSettled(uploader)
        assertEquals(0, uploader.buffer.size)
        // Terminal drop + success: buffer empty, no retained retry. Final state
        // is Idle (all done) or Failed (terminal surfaced); never fake success
        // with retained work hidden.
        assertTrue(
            uploader.uploadState.value is LocationUploadState.Idle ||
                uploader.uploadState.value is LocationUploadState.Failed
        )
        // No extra retry storm: only 2 requests for 2 samples.
        assertEquals(2, server.requestCount)
    }
}
