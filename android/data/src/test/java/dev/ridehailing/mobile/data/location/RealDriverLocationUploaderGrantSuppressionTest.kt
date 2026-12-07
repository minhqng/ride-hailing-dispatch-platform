package dev.ridehailing.mobile.data.location

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.driver.DriverSessionGrants
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.location.LocationUploadState
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Diagnosability proof for the `canUpload` gate.
 *
 * A sample whose Driver session grant is no longer current must still never be
 * transmitted — the fence is not weakened here. What changes is that the drop
 * stops being invisible: it is reported through the uploader's diagnostic sink
 * and reflected in [LocationUploadState] instead of vanishing inside the flush
 * loop while the UI keeps showing a healthy "Online" Driver.
 */
class RealDriverLocationUploaderGrantSuppressionTest {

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

    /** The grant advanced: only the currently adopted epoch may be uploaded. */
    private class CurrentEpochGrant(private val currentEpoch: Long) : DriverSessionGrants {
        override suspend fun persistedSessionEpoch(): Long? = currentEpoch
        override suspend fun retiredSessionEpochs(): Set<Long> = emptySet()
        override suspend fun canUpload(sample: LocationSample): Boolean = sample.sessionEpoch == currentEpoch
    }

    private fun uploader(
        sessionGrants: DriverSessionGrants,
        diagnostics: MutableList<String>
    ): RealDriverLocationUploader {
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
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            sessionGrants = sessionGrants,
            onUploadSkipped = { reason -> diagnostics += reason }
        )
    }

    private fun sample(sequenceNo: Long, epoch: Long) = LocationSample(
        messageId = "grant-m-$sequenceNo",
        deviceSessionId = "grant-session-$epoch",
        sequenceNo = sequenceNo,
        latitude = 10.7629 + sequenceNo * 0.0001,
        longitude = 106.6820 + sequenceNo * 0.0001,
        capturedAt = System.currentTimeMillis(),
        accuracyMeters = 5f,
        sessionEpoch = epoch
    )

    private fun awaitState(
        uploader: RealDriverLocationUploader,
        timeoutMs: Long = 10_000L,
        predicate: (LocationUploadState) -> Boolean
    ): LocationUploadState {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val state = uploader.uploadState.value
            if (predicate(state)) return state
            Thread.sleep(25)
        }
        return uploader.uploadState.value
    }

    @Test
    fun `sample refused by the current grant is not sent and the reason is visible`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"code":"APPLIED","state":null}"""))
        val diagnostics = mutableListOf<String>()
        val uploader = uploader(CurrentEpochGrant(currentEpoch = 2L), diagnostics)

        assertTrue(uploader.enqueueSample(sample(sequenceNo = 1, epoch = 1)))

        val state = awaitState(uploader) { it is LocationUploadState.Failed }
        assertEquals("A sample fenced by the current grant must never reach the network", 0, server.requestCount)
        val failed = state as? LocationUploadState.Failed ?: error("expected Failed, got $state")
        assertTrue(
            "The upload state must name the grant as the reason, got: ${failed.message}",
            failed.message.contains("grant", ignoreCase = true)
        )
        assertEquals("exactly one skip is reported", 1, diagnostics.size)
        val diagnostic = diagnostics.single()
        assertTrue(
            "The diagnostic must identify the sample as grant-fenced, got: $diagnostic",
            diagnostic.contains("grant", ignoreCase = true)
        )
        assertTrue(
            "The diagnostic must name the sample's own epoch so a superseded grant is distinguishable, got: $diagnostic",
            diagnostic.contains("epoch=1")
        )
        assertTrue(
            "The diagnostic must report the store's current epoch to discriminate (a)/(b)/(c), got: $diagnostic",
            diagnostic.contains("currentEpoch=2")
        )
        assertTrue(
            "The diagnostic must report the retired epochs, got: $diagnostic",
            diagnostic.contains("retiredEpochs=")
        )
        assertEquals("a fenced sample is dropped, never retained for an endless retry", 0, uploader.buffer.size)
    }

    @Test
    fun `samples under the adopted grant still upload after a fenced one is reported`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"code":"APPLIED","state":null}"""))
        val diagnostics = mutableListOf<String>()
        val uploader = uploader(CurrentEpochGrant(currentEpoch = 2L), diagnostics)

        uploader.enqueueSample(sample(sequenceNo = 1, epoch = 1))
        awaitState(uploader) { it is LocationUploadState.Failed }
        assertEquals(0, server.requestCount)

        // The next genuine fix carries the adopted epoch: it must go out.
        uploader.enqueueSample(sample(sequenceNo = 2, epoch = 2))
        val recorded = server.takeRequest(10, TimeUnit.SECONDS)
        assertEquals("/driver/location", recorded?.path)
        val body = recorded!!.body.readUtf8()
        assertTrue("the adopted-epoch sample must be transmitted, body=$body", body.contains("\"sessionEpoch\":2"))
        assertFalse("the fenced sample must never be transmitted", body.contains("grant-session-1"))
        assertTrue(
            "the upload path must settle to Idle once the adopted-grant sample is confirmed",
            awaitState(uploader) { it is LocationUploadState.Idle } is LocationUploadState.Idle
        )
    }
}
