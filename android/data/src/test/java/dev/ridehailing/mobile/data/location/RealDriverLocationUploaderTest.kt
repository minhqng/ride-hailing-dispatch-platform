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
        latitude = 10.7629,
        longitude = 106.6820,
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
        assertTrue(uploader.enqueueSample(sample()))
        val recorded = server.takeRequest(10, TimeUnit.SECONDS)
        assertEquals("/driver/location", recorded?.path)
        awaitSettled(uploader)
        assertEquals(0, uploader.buffer.size)
        assertTrue(uploader.uploadState.value is LocationUploadState.Idle)
    }

    @Test
    fun `rejected upload retains the sample and reports Failed`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"code":"STATE_CONFLICT"}"""))
        val uploader = uploader(CoroutineScope(SupervisorJob() + Dispatchers.IO))
        assertTrue(uploader.enqueueSample(sample()))
        val recorded = server.takeRequest(10, TimeUnit.SECONDS)
        assertEquals("/driver/location", recorded?.path)
        awaitSettled(uploader)
        assertEquals(1, uploader.buffer.size)
        assertTrue(uploader.uploadState.value is LocationUploadState.Failed)
    }
}
