package dev.ridehailing.mobile.data.notification

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.client.RequestCredential
import dev.ridehailing.mobile.data.remote.client.RequestCredentialProvider
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

/**
 * Wire-level proofs for [HttpDeviceTokenRegistrar] against the production HTTP
 * stack (HttpClientFactory + Retrofit + MockWebServer). Scripted status codes
 * mirror the Notification W11 device contract.
 */
class HttpDeviceTokenRegistrarTest {

    private lateinit var server: MockWebServer
    private val installationId = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"
    private val json = Json { ignoreUnknownKeys = true }

    private val credentials = object : RequestCredentialProvider {
        override suspend fun getCredential(): RequestCredential =
            RequestCredential("Authorization", "Bearer rider-or-driver-jwt")
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    private fun registrar(retryDelayMillis: Long = 1L): HttpDeviceTokenRegistrar {
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = false,
            connectTimeoutSeconds = 2,
            readTimeoutSeconds = 2,
            writeTimeoutSeconds = 2
        )
        return HttpDeviceTokenRegistrar(config, credentials, retryDelayMillis)
    }

    @Test
    fun `register sends PUT with token body path and credential headers`() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))

        val result = registrar().register(installationId, "fcm-token-abc")

        assertTrue("204 must succeed, got ${result.exceptionOrNull()}", result.isSuccess)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/notifications/installations/$installationId", request.path)
        assertEquals("Bearer rider-or-driver-jwt", request.getHeader("Authorization"))
        assertTrue(
            "Expected JSON content type, got ${request.getHeader("Content-Type")}",
            request.getHeader("Content-Type")?.startsWith("application/json") == true
        )
        assertTrue(
            "Correlation interceptor must apply to token registration.",
            !request.getHeader("X-Correlation-Id").isNullOrBlank()
        )
        val body = json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals(setOf("token"), body.keys)
        assertEquals("fcm-token-abc", body.getValue("token").jsonPrimitive.content)
    }

    @Test
    fun `unregister sends DELETE to the installation path`() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))

        val result = registrar().unregister(installationId)

        assertTrue("204 must succeed, got ${result.exceptionOrNull()}", result.isSuccess)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/notifications/installations/$installationId", request.path)
        assertEquals("Bearer rider-or-driver-jwt", request.getHeader("Authorization"))
        assertEquals(0L, request.bodySize)
    }

    @Test
    fun `client errors are never retried`() = runTest {
        val registrar = registrar()
        var expectedRequests = 0

        listOf(400, 401, 403, 409).forEach { status ->
            server.enqueue(MockResponse().setResponseCode(status))

            val result = registrar.register(installationId, "fcm-token-never-retried")

            assertTrue("HTTP $status must fail.", result.isFailure)
            expectedRequests += 1
            assertEquals(
                "HTTP $status must not be retried.",
                expectedRequests,
                server.requestCount
            )
        }
    }

    @Test
    fun `server error retries once and succeeds`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(204))

        val result = registrar().register(installationId, "fcm-token-retry")

        assertTrue("Retry after 500 must succeed, got ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals(2, server.requestCount)
        repeat(2) {
            val request = server.takeRequest()
            assertEquals("PUT", request.method)
            assertEquals("/notifications/installations/$installationId", request.path)
            assertEquals("fcm-token-retry", tokenOf(request.body.readUtf8()))
        }
    }

    @Test
    fun `408 429 and 5xx are the only retryable statuses`() = runTest {
        val registrar = registrar()
        var expectedRequests = 0

        listOf(408, 429, 500).forEach { status ->
            server.enqueue(MockResponse().setResponseCode(status))
            server.enqueue(MockResponse().setResponseCode(204))

            val result = registrar.register(installationId, "fcm-token-transient-$status")

            assertTrue("HTTP $status then 204 must succeed.", result.isSuccess)
            expectedRequests += 2
            assertEquals("HTTP $status must retry exactly once.", expectedRequests, server.requestCount)
        }
    }

    @Test
    fun `second server error is terminal after two attempts`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(500))
        server.enqueue(MockResponse().setResponseCode(204))

        val result = registrar().register(installationId, "fcm-token-exhausted")

        assertTrue("Two 500s must fail.", result.isFailure)
        assertEquals("Retry is bounded to two attempts total.", 2, server.requestCount)
    }

    @Test
    fun `network failure after bounded attempts returns failure`() = runTest {
        val registrar = registrar()
        server.shutdown()

        val result = registrar.register(installationId, "fcm-token-offline")

        assertTrue("Unreachable host must fail.", result.isFailure)
        assertTrue(
            "Expected an IOException failure, got ${result.exceptionOrNull()}",
            result.exceptionOrNull() is IOException
        )
    }

    private fun tokenOf(body: String): String =
        json.parseToJsonElement(body).jsonObject.getValue("token").jsonPrimitive.content
}
