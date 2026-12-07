package dev.ridehailing.mobile.data.location

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.remote.dto.LocationUploadRequestDto
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Wire-level contract for the one endpoint the dispatch slice depends on.
 *
 * The runtime failure this pins was a synchronous [IllegalArgumentException]
 * raised by the client stack *before* any socket was opened: the uploader
 * reported "request dispatched" and never produced a request, and the Driver
 * therefore never became a matching candidate. A value-type assertion cannot
 * catch that, so this test drives the real `DriverApiService` through the real
 * `HttpClientFactory` client and converter stack against a real HTTP server.
 *
 * No repository, no fake service and no product seam is bypassed: the only
 * substitution is the transport peer, which is what makes the request legible.
 */
class DriverLocationUploadWireTest {

    private lateinit var server: MockWebServer
    private lateinit var api: DriverApiService

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = true
        )
        val client = HttpClientFactory.createOkHttpClient(config)
        api = HttpClientFactory.createRetrofit(config, client).create(DriverApiService::class.java)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun sampleRequest() = LocationUploadRequestDto(
        deviceSessionId = "bbf3ff94-e4a2-4835-8d77-98b786a16fed",
        sequenceNo = 183,
        messageId = "0f6b1d2c-8d2f-4a1e-9a52-1c3f4d5e6a7b",
        lat = 10.776889,
        lon = 106.700806,
        capturedAt = "2026-12-02T16:04:38.925Z",
        accuracyMeters = 5.0,
        sessionEpoch = 3
    )

    @Test
    fun `location upload reaches the wire and is accepted`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"code":"APPLIED"}""")
        )

        val response = api.uploadLocation(sampleRequest())

        val recorded = server.takeRequest()
        assertEquals("POST", recorded.method)
        assertEquals("/driver/location", recorded.path)
        assertTrue("expected 2xx, got ${response.code()}", response.isSuccessful)

        val body = recorded.body.readUtf8()
        assertTrue("request must carry the device capture timestamp", body.contains("\"capturedAt\""))
        assertTrue("request must carry the grant epoch", body.contains("\"sessionEpoch\":3"))
        assertTrue("request must carry the sequence number", body.contains("\"sequenceNo\":183"))
    }
}
