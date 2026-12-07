package dev.ridehailing.mobile.data.auth

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.di.DataModule
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.auth.UserRole
import dev.ridehailing.mobile.domain.location.LocationSample
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * Which production clients can actually reach the single 401 authenticator, and
 * what credential they transmit.
 *
 * "401 with no refresh attempt" has two possible causes that look identical
 * from a device log: the client never carried an authenticator, or the
 * authenticator was reached and declined. These proofs drive the real
 * [DataModule] factory and the real interceptor stack, so a future wiring change
 * that drops the authenticator from a Driver path fails here instead of on a
 * device.
 */
class DriverCredentialWiringTest {

    private lateinit var server: MockWebServer
    private lateinit var store: InMemoryAuthTokenStore
    private lateinit var manager: AuthSessionManager
    private lateinit var config: TransportConfig

    private var now: Instant = Instant.parse("2026-11-27T10:00:00Z")

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        config = TransportConfig(gatewayBaseUrl = server.url("/").toString(), isDebug = false)
        val api = HttpClientFactory.createRetrofit(
            config,
            HttpClientFactory.createOkHttpClient(config)
        ).create(ProductionAuthApi::class.java)
        store = InMemoryAuthTokenStore()
        manager = AuthSessionManager(store, api) { now }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `the production driver location client carries the authenticator`() {
        seed(access = "access-old", refresh = "refresh-old")
        // 401 for the upload, then the rotation, then the replayed upload.
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(jsonResponse(200, tokenBody(access = "access-refreshed", refresh = "refresh-new")))
        server.enqueue(jsonResponse(200, """{"code":"ACCEPTED"}"""))

        val uploader = DataModule.createDriverLocationUploader(
            config = config,
            sessionGrants = null,
            credentials = ProductionRequestCredentialProvider(manager),
            authenticator = AuthorizationRefresher(AuthRefreshAuthenticator(manager))
        )
        uploader.enqueueSample(sample())

        val first = takeRequest()
        assertEquals("/driver/location", first.path)
        assertEquals("Bearer access-old", first.getHeader("Authorization"))
        assertEquals("/auth/refresh", takeRequest().path)
        val retried = takeRequest()
        assertEquals("/driver/location", retried.path)
        assertEquals("Bearer access-refreshed", retried.getHeader("Authorization"))
    }

    @Test
    fun `the transmitted credential is re-derived from the live session, never left stale`() {
        seed(access = "access-live", refresh = "refresh-live")
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        val client = HttpClientFactory.createOkHttpClient(
            config,
            credentialProvider = ProductionRequestCredentialProvider(manager)
        )
        client.newCall(
            Request.Builder()
                .url(server.url("/driver/rides/trip-1/events"))
                // The grant-pinned credential an Accept fence computed earlier.
                .header("Authorization", "Bearer access-pinned")
                .build()
        ).execute().close()

        // Replacing the pinned value is deliberate: the interceptor attaches the
        // single live session's token, so a long-lived pinned header can never
        // outlive a rotation and be transmitted stale.
        assertEquals("Bearer access-live", takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `an unreadable session never strips a credential the caller already pinned`() {
        // Empty store: the provider has nothing to attach, so the interceptor
        // must leave the request exactly as the caller built it. It never
        // invents, downgrades or removes authority.
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        val client = HttpClientFactory.createOkHttpClient(
            config,
            credentialProvider = ProductionRequestCredentialProvider(manager)
        )
        client.newCall(
            Request.Builder()
                .url(server.url("/driver/trips/trip-1/accept"))
                .header("Authorization", "Bearer access-pinned")
                .build()
        ).execute().close()

        assertEquals("Bearer access-pinned", takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `an expired stored token is refreshed before a request is built`() {
        seed(access = "access-expired", refresh = "refresh-old", expired = true)
        server.enqueue(jsonResponse(200, tokenBody(access = "access-fresh", refresh = "refresh-new")))
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        val client = HttpClientFactory.createOkHttpClient(
            config,
            credentialProvider = ProductionRequestCredentialProvider(manager)
        )
        client.newCall(Request.Builder().url(server.url("/driver/current-offer")).build())
            .execute().close()

        assertEquals("/auth/refresh", takeRequest().path)
        val request = takeRequest()
        assertEquals("Bearer access-fresh", request.getHeader("Authorization"))
    }

    @Test
    fun `a 401 on a driver path without a stored session fails closed`() {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(401))

        val client: OkHttpClient = HttpClientFactory.createOkHttpClient(
            config,
            credentialProvider = ProductionRequestCredentialProvider(manager)
        ).newBuilder().authenticator(AuthRefreshAuthenticator(manager)).build()
        val response = client.newCall(
            Request.Builder().url(server.url("/driver/current-offer")).build()
        ).execute()

        response.use { assertEquals(401, it.code) }
        val only = takeRequest()
        assertNull(only.getHeader("Authorization"))
        assertEquals("nothing to replay", 1, server.requestCount)
    }

    private fun takeRequest(): RecordedRequest {
        val request = server.takeRequest(10, TimeUnit.SECONDS)
        assertNotNull("expected one request", request)
        return request!!
    }

    private fun sample() = LocationSample(
        messageId = "0f6b1d2c-8d2f-4a1e-9a52-1c3f4d5e6a7b",
        deviceSessionId = "bbf3ff94-e4a2-4835-8d77-98b786a16fed",
        sequenceNo = 1,
        latitude = 10.776889,
        longitude = 106.700806,
        capturedAt = 1_766_000_000_000,
        accuracyMeters = 5f,
        sessionEpoch = 1
    )

    private fun seed(access: String, refresh: String, expired: Boolean = false) = runBlocking {
        store.save(
            AuthTokens(
                accessToken = access,
                refreshToken = refresh,
                accessExpiresAt = if (expired) now else now.plusSeconds(900),
                refreshExpiresAt = now.plusSeconds(86400),
                accountId = "driver@example.test",
                role = UserRole.DRIVER,
                driverApproved = true
            )
        )
    }

    private fun tokenBody(access: String, refresh: String): String = """
        {
          "accessToken": "$access",
          "tokenType": "Bearer",
          "expiresAt": "${now.plusSeconds(900)}",
          "refreshToken": "$refresh",
          "refreshTokenExpiresAt": "${now.plusSeconds(86400)}",
          "accountId": "driver@example.test",
          "role": "Driver",
          "driverApproved": true,
          "approved": true
        }
    """.trimIndent()

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse()
            .setResponseCode(code)
            .setHeader("Content-Type", "application/json")
            .setBody(body)
}
