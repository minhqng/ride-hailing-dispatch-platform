package dev.ridehailing.mobile.data.auth

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.remote.client.RequestCredential
import dev.ridehailing.mobile.data.remote.client.RequestCredentialProvider
import java.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The single 401 authenticator, driven through the real interceptor stack.
 *
 * A request can reach the server with no `Authorization` header when the
 * credential provider could not read the token store at that instant
 * (`DataStoreAuthTokenStore.read()` returns null on a read failure). The server
 * then answers 401 and this authenticator is the only code that can recover the
 * call. It must therefore still attempt the single sanctioned refresh instead of
 * giving up silently, while staying bounded: one refresh, one replay, fail
 * closed when no usable token exists.
 */
class AuthRefreshAuthenticatorTest {

    private lateinit var server: MockWebServer
    private lateinit var api: ProductionAuthApi
    private lateinit var store: InMemoryAuthTokenStore
    private lateinit var manager: AuthSessionManager

    private var now: Instant = Instant.parse("2026-11-27T10:00:00Z")

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val config = TransportConfig(gatewayBaseUrl = server.url("/").toString(), isDebug = false)
        api = HttpClientFactory.createRetrofit(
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
    fun `a 401 for a request sent without a credential reaches the single refresh`() {
        seed(tokens(access = "access-old", refresh = "refresh-old", expired = true))
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            jsonResponse(200, tokenBody(access = "access-refreshed", refresh = "refresh-new"))
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        val response = client(credentialProvider = NoCredential).newCall(
            Request.Builder().url(server.url("/trips/current")).build()
        ).execute()

        response.use { assertEquals(200, it.code) }
        val first = server.takeRequest()
        assertEquals("/trips/current", first.path)
        assertNull("the request must model a missing credential", first.getHeader("Authorization"))
        assertEquals("/auth/refresh", server.takeRequest().path)
        val retried = server.takeRequest()
        assertEquals("/trips/current", retried.path)
        assertEquals("Bearer access-refreshed", retried.getHeader("Authorization"))
        assertEquals("access-refreshed", runBlocking { store.read() }?.accessToken)
    }

    @Test
    fun `a 401 without a credential fails closed when nothing can be refreshed`() {
        // No stored session at all: there is nothing to refresh and nothing to
        // attach, so the call must end as a 401 with no extra request.
        server.enqueue(MockResponse().setResponseCode(401))

        val response = client(credentialProvider = NoCredential).newCall(
            Request.Builder().url(server.url("/trips/current")).build()
        ).execute()

        response.use { assertEquals(401, it.code) }
        assertEquals("/trips/current", server.takeRequest().path)
        assertEquals("no request may be replayed", 1, server.requestCount)
    }

    @Test
    fun `a request that already retried is never replayed a second time`() {
        seed(tokens(access = "access-old", refresh = "refresh-old"))
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            jsonResponse(200, tokenBody(access = "access-refreshed", refresh = "refresh-new"))
        )
        server.enqueue(MockResponse().setResponseCode(401))

        val response = client(credentialProvider = Header("Bearer access-old")).newCall(
            Request.Builder().url(server.url("/trips/current")).build()
        ).execute()

        response.use { assertEquals(401, it.code) }
        // initial + one refresh + one replay, then stop: no unbounded 401 loop.
        assertEquals(3, server.requestCount)
        assertEquals("/trips/current", server.takeRequest().path)
        assertEquals("/auth/refresh", server.takeRequest().path)
        assertEquals("/trips/current", server.takeRequest().path)
    }

    @Test
    fun `concurrent unauthenticated 401s rotate the refresh credential once`() = runTest {
        seed(tokens(access = "access-old", refresh = "refresh-old", expired = true))
        server.enqueue(
            jsonResponse(200, tokenBody(access = "access-refreshed", refresh = "refresh-new"))
        )

        // Two callers that both observed "no credential" and the same expired
        // access token: the second must reuse the rotated token instead of
        // spending the single-use refresh token again.
        val first = manager.accessTokenAfterUnauthorized(null)
        val second = manager.accessTokenAfterUnauthorized(null)

        assertEquals("access-refreshed", first)
        assertEquals("access-refreshed", second)
        assertEquals("exactly one rotation", 1, server.requestCount)
        assertEquals("/auth/refresh", server.takeRequest().path)
        assertEquals("refresh-new", store.read()?.refreshToken)
    }

    @Test
    fun `an unauthenticated 401 reuses a usable token instead of rotating`() = runTest {
        seed(tokens(access = "access-live", refresh = "refresh-live"))

        assertEquals("access-live", manager.accessTokenAfterUnauthorized(null))
        assertEquals("a usable token is reused, never rotated", 0, server.requestCount)
    }

    @Test
    fun `every recovery decision reports one bounded reason code`() {
        val codes = mutableListOf<String>()
        val diagnosed = AuthSessionManager(store, api, onDiagnostic = { codes += it }) { now }
        val authenticator = AuthRefreshAuthenticator(diagnosed) { codes += it }

        // (a) A request that left without a credential, with an expired stored
        // access token: one rotation, one replay.
        seed(tokens(access = "access-old", refresh = "refresh-old", expired = true))
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(
            jsonResponse(200, tokenBody(access = "access-refreshed", refresh = "refresh-new"))
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        val recovering = HttpClientFactory.createOkHttpClient(
            TransportConfig(gatewayBaseUrl = server.url("/").toString(), isDebug = false),
            credentialProvider = NoCredential
        ).newBuilder().authenticator(authenticator).build()
        recovering.newCall(Request.Builder().url(server.url("/trips/current")).build())
            .execute().close()

        assertTrue(
            "expected a rotation and a replay code, got $codes",
            codes.contains(AuthDiagnostics.REFRESH_ROTATED) &&
                codes.contains(AuthDiagnostics.RETRY_WITH_ROTATED_CREDENTIAL)
        )
        // No code may ever carry session material.
        assertTrue(
            "a diagnostic code must never embed a credential",
            codes.none { code -> code.contains("access-") || code.contains("refresh-old") }
        )

        // (b) A replay that is answered 401 again: the bound is observable, and
        // no second rotation is spent.
        codes.clear()
        seed(tokens(access = "access-2", refresh = "refresh-2"))
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(jsonResponse(200, tokenBody(access = "access-3", refresh = "refresh-3")))
        server.enqueue(MockResponse().setResponseCode(401))

        val exhausting = HttpClientFactory.createOkHttpClient(
            TransportConfig(gatewayBaseUrl = server.url("/").toString(), isDebug = false),
            credentialProvider = Header("Bearer access-2")
        ).newBuilder().authenticator(authenticator).build()
        exhausting.newCall(Request.Builder().url(server.url("/trips/current")).build())
            .execute().close()

        assertTrue(
            "the bounded stop must be observable, got $codes",
            codes.contains(AuthDiagnostics.SKIP_ALREADY_RETRIED)
        )
    }

    private fun client(credentialProvider: RequestCredentialProvider): OkHttpClient =
        HttpClientFactory.createOkHttpClient(
            TransportConfig(gatewayBaseUrl = server.url("/").toString(), isDebug = false),
            credentialProvider = credentialProvider
        ).newBuilder().authenticator(AuthRefreshAuthenticator(manager)).build()

    private fun seed(tokens: AuthTokens) = runBlocking { store.save(tokens) }

    private object NoCredential : RequestCredentialProvider {
        override suspend fun getCredential(): RequestCredential? = null
    }

    private class Header(private val value: String) : RequestCredentialProvider {
        override suspend fun getCredential() = RequestCredential("Authorization", value)
    }

    private fun tokens(
        access: String,
        refresh: String,
        expired: Boolean = false
    ) = AuthTokens(
        accessToken = access,
        refreshToken = refresh,
        accessExpiresAt = if (expired) now else now.plusSeconds(900),
        refreshExpiresAt = now.plusSeconds(86400),
        accountId = "driver@example.test",
        role = dev.ridehailing.mobile.domain.auth.UserRole.DRIVER,
        driverApproved = true
    )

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
