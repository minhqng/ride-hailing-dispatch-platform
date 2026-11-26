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

/**
 * Coordinator behavior over the real [HttpDeviceTokenRegistrar] stack and
 * MockWebServer. No Firebase type is involved; [FakePushTokenSource] stands in
 * for the absent production provider.
 */
class PushTokenRegistrationCoordinatorTest {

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

    private fun coordinator(source: FakePushTokenSource): PushTokenRegistrationCoordinator {
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = false,
            connectTimeoutSeconds = 2,
            readTimeoutSeconds = 2,
            writeTimeoutSeconds = 2
        )
        return PushTokenRegistrationCoordinator(
            installationId = installationId,
            tokenSource = source,
            registrar = HttpDeviceTokenRegistrar(config, credentials, retryDelayMillis = 1L)
        )
    }

    @Test
    fun `register puts current token once and skips the duplicate`() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))
        val coordinator = coordinator(FakePushTokenSource("fcm-token-one"))

        assertTrue(coordinator.register().isSuccess)
        assertTrue("Same token must not be PUT twice.", coordinator.register().isSuccess)

        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/notifications/installations/$installationId", request.path)
        assertEquals("fcm-token-one", tokenOf(request.body.readUtf8()))
    }

    @Test
    fun `changed token refreshes the registration`() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(MockResponse().setResponseCode(204))
        val source = FakePushTokenSource("fcm-token-old")
        val coordinator = coordinator(source)

        assertTrue(coordinator.register().isSuccess)
        source.token = "fcm-token-new"
        assertTrue(coordinator.register().isSuccess)

        assertEquals(2, server.requestCount)
        assertEquals("fcm-token-old", tokenOf(server.takeRequest().body.readUtf8()))
        assertEquals("fcm-token-new", tokenOf(server.takeRequest().body.readUtf8()))
    }

    @Test
    fun `provider token event registers without reading the source`() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))
        val source = FakePushTokenSource(initialToken = null)
        val coordinator = coordinator(source)

        assertTrue(coordinator.onTokenRefresh("fcm-token-pushed").isSuccess)
        assertEquals(1, server.requestCount)
        assertEquals("fcm-token-pushed", tokenOf(server.takeRequest().body.readUtf8()))
    }

    @Test
    fun `unregister deletes the installation and allows re-registration`() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(MockResponse().setResponseCode(204))
        val source = FakePushTokenSource("fcm-token-session")
        val coordinator = coordinator(source)

        assertTrue(coordinator.register().isSuccess)
        assertTrue(coordinator.unregister().isSuccess)
        assertTrue("A new session must register the same token again.", coordinator.register().isSuccess)

        assertEquals(3, server.requestCount)
        assertEquals("PUT", server.takeRequest().method)
        val unregister = server.takeRequest()
        assertEquals("DELETE", unregister.method)
        assertEquals("/notifications/installations/$installationId", unregister.path)
        assertEquals("PUT", server.takeRequest().method)
    }

    @Test
    fun `failed registration is returned and retried on the next attempt`() = runTest {
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setResponseCode(204))
        val coordinator = coordinator(FakePushTokenSource("fcm-token-conflict"))

        assertTrue("409 must fail.", coordinator.register().isFailure)
        assertTrue("Failure must not be cached.", coordinator.register().isSuccess)

        assertEquals(2, server.requestCount)
    }

    @Test
    fun `missing token is a local no-op`() = runTest {
        val coordinator = coordinator(FakePushTokenSource(initialToken = null))

        assertTrue(coordinator.register().isSuccess)
        assertTrue(coordinator.onTokenRefresh(null).isSuccess)
        assertTrue(coordinator.onTokenRefresh("  ").isSuccess)

        assertEquals(0, server.requestCount)
    }

    private fun tokenOf(body: String): String =
        json.parseToJsonElement(body).jsonObject.getValue("token").jsonPrimitive.content
}
