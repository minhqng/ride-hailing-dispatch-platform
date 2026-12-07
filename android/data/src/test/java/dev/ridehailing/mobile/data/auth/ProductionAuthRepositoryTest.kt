package dev.ridehailing.mobile.data.auth

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.auth.AccountProfileUpdate
import dev.ridehailing.mobile.domain.auth.AuthException
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Real HTTP contract tests against MockWebServer: no fake repository, no
 * mocked Retrofit. Covers login, register, refresh rotation, logout
 * revocation, expiry, pending driver and the one-shot 401 refresh.
 */
class ProductionAuthRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var api: ProductionAuthApi
    private lateinit var store: InMemoryAuthTokenStore
    private lateinit var manager: AuthSessionManager
    private lateinit var repository: ProductionAuthRepository

    private var now: Instant = Instant.parse("2026-11-27T10:00:00Z")

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = true
        )
        val client = HttpClientFactory.createOkHttpClient(config)
        api = HttpClientFactory.createRetrofit(config, client).create(ProductionAuthApi::class.java)
        store = InMemoryAuthTokenStore()
        manager = AuthSessionManager(store, api) { now }
        repository = ProductionAuthRepository(api, manager, now = { now })
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `login stores server tokens and restores the authenticated role`() = runTest {
        server.enqueue(jsonResponse(200, tokenBody(access = "access-1", refresh = "refresh-1")))

        val result = repository.login("rider@example.test", "correct-horse")

        assertTrue(result.isSuccess)
        assertEquals(UserRole.RIDER, result.getOrThrow().role)
        assertEquals("access-1", store.read()?.accessToken)
        assertEquals("refresh-1", store.read()?.refreshToken)
        server.enqueue(jsonResponse(200, sessionBody(role = "Rider", approved = true)))
        assertEquals(
            SessionState.Authenticated(UserRole.RIDER),
            repository.getSessionState()
        )

        val request = server.takeRequest()
        assertEquals("/auth/login", request.path)
        assertTrue(request.body.readUtf8().contains("\"password\":\"correct-horse\""))
    }

    @Test
    fun `register creates account then logs in with the same credentials`() = runTest {
        server.enqueue(jsonResponse(201, accountBody(role = "Rider", approved = true)))
        server.enqueue(jsonResponse(200, tokenBody(access = "access-r", refresh = "refresh-r")))

        val result = repository.register(
            "new-rider@example.test", "correct-horse", UserRole.RIDER, "Ngọc Anh"
        )

        assertTrue(result.isSuccess)
        assertEquals(UserRole.RIDER, result.getOrThrow().role)
        assertEquals("/auth/register", server.takeRequest().path)
        assertEquals("/auth/login", server.takeRequest().path)
        assertEquals("access-r", store.read()?.accessToken)
    }

    @Test
    fun `expired access token refreshes once before restoring the session`() = runTest {
        store.save(
            tokens(
                access = "expired-access",
                refresh = "refresh-old",
                accessExpiresAt = now.minusSeconds(30),
                refreshExpiresAt = now.plusSeconds(3600)
            )
        )
        server.enqueue(jsonResponse(200, tokenBody(access = "access-new", refresh = "refresh-new")))
        server.enqueue(jsonResponse(200, sessionBody(role = "Rider", approved = true)))

        val state = repository.getSessionState()

        assertEquals(SessionState.Authenticated(UserRole.RIDER), state)
        assertEquals("/auth/refresh", server.takeRequest().path)
        assertEquals("/auth/session", server.takeRequest().path)
        assertEquals("access-new", store.read()?.accessToken)
        assertEquals("refresh-new", store.read()?.refreshToken)
    }

    @Test
    fun `refresh rejection clears local tokens and fails closed`() = runTest {
        store.save(
            tokens(
                access = "expired-access",
                refresh = "revoked-refresh",
                accessExpiresAt = now.minusSeconds(30),
                refreshExpiresAt = now.plusSeconds(3600)
            )
        )
        server.enqueue(jsonResponse(401, """{"code":"INVALID_REFRESH_TOKEN","message":"no"}"""))

        val state = repository.getSessionState()

        assertEquals(SessionState.Unauthenticated, state)
        assertNull(store.read())
    }

    @Test
    fun `a 401 on the session probe recovers through the one sanctioned rotation`() = runTest {
        // A rejected access token is not proof that the session is revoked: the
        // probe path is under /auth/, which the transport authenticator skips, so
        // only this repository can recover it. Clearing here would destroy a
        // session whose refresh credential is still valid.
        store.save(tokens(access = "access-stale", refresh = "refresh-valid"))
        server.enqueue(
            jsonResponse(401, """{"code":"UNAUTHENTICATED","message":"token not accepted"}""")
        )
        server.enqueue(jsonResponse(200, tokenBody(access = "access-rotated", refresh = "refresh-rotated")))
        server.enqueue(jsonResponse(200, sessionBody(role = "Rider", approved = true)))

        assertEquals(SessionState.Authenticated(UserRole.RIDER), repository.getSessionState())

        assertEquals("access-rotated", store.read()?.accessToken)
        assertEquals("refresh-rotated", store.read()?.refreshToken)
        assertEquals("/auth/session", server.takeRequest().path)
        assertEquals("/auth/refresh", server.takeRequest().path)
        assertEquals("/auth/session", server.takeRequest().path)
    }

    @Test
    fun `a 401 that survives the rotation still fails closed`() = runTest {
        store.save(tokens(access = "access-stale", refresh = "refresh-valid"))
        server.enqueue(
            jsonResponse(401, """{"code":"UNAUTHENTICATED","message":"token not accepted"}""")
        )
        server.enqueue(jsonResponse(200, tokenBody(access = "access-rotated", refresh = "refresh-rotated")))
        server.enqueue(
            jsonResponse(401, """{"code":"UNAUTHENTICATED","message":"session revoked"}""")
        )

        assertEquals(SessionState.Unauthenticated, repository.getSessionState())
        assertNull(store.read())
        // Discriminates the repair: the retired behaviour cleared the store on the first 401
        // and never rotated, so only the repaired path emits this request sequence. Bounded
        // reads keep a regression failing cleanly instead of blocking on a request that the
        // defective implementation never sends.
        assertEquals("/auth/session", server.takeRequest(2, TimeUnit.SECONDS)?.path)
        assertEquals("/auth/refresh", server.takeRequest(2, TimeUnit.SECONDS)?.path)
        assertEquals("/auth/session", server.takeRequest(2, TimeUnit.SECONDS)?.path)
    }

    @Test
    fun `revoked live session fails closed when the refresh credential is rejected too`() = runTest {
        store.save(tokens(access = "access-revoked", refresh = "refresh-revoked"))
        server.enqueue(
            jsonResponse(401, """{"code":"UNAUTHENTICATED","message":"session revoked"}""")
        )
        server.enqueue(
            jsonResponse(401, """{"code":"INVALID_REFRESH_TOKEN","message":"refresh rejected"}""")
        )

        assertEquals(SessionState.Unauthenticated, repository.getSessionState())
        assertNull(store.read())
        // Discriminates the repair: the retired behaviour cleared on the first 401 without
        // ever presenting the refresh credential, so a second request could not exist.
        assertEquals("/auth/session", server.takeRequest(2, TimeUnit.SECONDS)?.path)
        val rejectedRefresh = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull("the rejected refresh credential must have been presented once", rejectedRefresh)
        assertEquals("/auth/refresh", rejectedRefresh?.path)
    }

    @Test
    fun `expired refresh token clears the session without a network call`() = runTest {
        store.save(
            tokens(
                access = "access",
                refresh = "refresh",
                accessExpiresAt = now.minusSeconds(30),
                refreshExpiresAt = now.minusSeconds(1)
            )
        )

        assertEquals(SessionState.Unauthenticated, repository.getSessionState())
        assertNull(store.read())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `logout posts the bearer token then clears tokens`() = runTest {
        store.save(tokens(access = "access-logout", refresh = "refresh-logout"))
        server.enqueue(MockResponse().setResponseCode(204))

        repository.logout()

        val request = server.takeRequest()
        assertEquals("/auth/logout", request.path)
        assertEquals("Bearer access-logout", request.getHeader("Authorization"))
        assertNull(store.read())
    }

    @Test
    fun `logout refreshes an expired access token before revoking`() = runTest {
        store.save(
            tokens(
                access = "expired-access",
                refresh = "refresh-old",
                accessExpiresAt = now.minusSeconds(30),
                refreshExpiresAt = now.plusSeconds(3600)
            )
        )
        server.enqueue(jsonResponse(200, tokenBody(access = "access-fresh", refresh = "refresh-new")))
        server.enqueue(MockResponse().setResponseCode(204))

        repository.logout()

        assertEquals("/auth/refresh", server.takeRequest().path)
        val logout = server.takeRequest()
        assertEquals("/auth/logout", logout.path)
        assertEquals("Bearer access-fresh", logout.getHeader("Authorization"))
        assertNull(store.read())
    }

    @Test
    fun `logout unregisters push state before tokens are cleared`() = runTest {
        store.save(tokens(access = "access-logout", refresh = "refresh-logout"))
        var tokenSeenByCleanup: String? = null
        val hooked = ProductionAuthRepository(
            api = api,
            manager = manager,
            preClearCleanup = { tokenSeenByCleanup = store.read()?.accessToken },
            now = { now }
        )
        server.enqueue(MockResponse().setResponseCode(204))

        hooked.logout()

        assertEquals("access-logout", tokenSeenByCleanup)
        assertNull(store.read())
    }

    @Test
    fun `pending driver can sign in but is not authorized for driver navigation`() = runTest {
        server.enqueue(
            jsonResponse(200, tokenBody(access = "driver-access", refresh = "driver-refresh", role = "Driver", approved = false))
        )

        val result = repository.login("driver@example.test", "correct-horse")

        assertTrue(result.isSuccess)
        assertFalse(result.getOrThrow().driverApproved)
        server.enqueue(jsonResponse(200, sessionBody(role = "Driver", approved = false)))
        assertEquals(SessionState.Unauthenticated, repository.getSessionState())
        assertTrue(repository.isDriverApprovalPending())
    }

    @Test
    fun `pending driver observes admin approval through session validation`() = runTest {
        store.save(
            AuthTokens(
                accessToken = "driver-access",
                refreshToken = "driver-refresh",
                accessExpiresAt = now.plusSeconds(900),
                refreshExpiresAt = now.plusSeconds(86400),
                accountId = "driver@example.test",
                role = UserRole.DRIVER,
                driverApproved = false
            )
        )
        server.enqueue(jsonResponse(200, sessionBody(role = "Driver", approved = true)))
        server.enqueue(
            jsonResponse(
                200,
                tokenBody(
                    access = "driver-access-approved",
                    refresh = "driver-refresh-approved",
                    role = "Driver",
                    approved = true
                )
            )
        )

        assertEquals(
            SessionState.Authenticated(UserRole.DRIVER),
            repository.getSessionState()
        )
        assertEquals("/auth/session", server.takeRequest().path)
        assertEquals("/auth/refresh", server.takeRequest().path)
        assertEquals("driver-access-approved", store.read()?.accessToken)
        assertTrue(store.read()?.driverApproved == true)
        assertFalse(repository.isDriverApprovalPending())
    }

    @Test
    fun `rate limited login maps to a typed generic failure`() = runTest {
        server.enqueue(
            jsonResponse(429, """{"code":"TOO_MANY_ATTEMPTS","message":"Too many sign-in attempts."}""")
        )

        val result = repository.login("rider@example.test", "wrong-password")

        assertTrue(result.isFailure)
        assertEquals("TOO_MANY_ATTEMPTS", (result.exceptionOrNull() as AuthException).code)
    }

    @Test
    fun `401 authenticator refreshes once and retries the original request`() = runTest {
        store.save(tokens(access = "access-old", refresh = "refresh-old"))
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(jsonResponse(200, tokenBody(access = "access-refreshed", refresh = "refresh-new")))
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))

        val config = TransportConfig(gatewayBaseUrl = server.url("/").toString(), isDebug = true)
        val client: OkHttpClient = HttpClientFactory.createOkHttpClient(config)
            .newBuilder()
            .authenticator(AuthRefreshAuthenticator(manager))
            .build()
        val response = client.newCall(
            Request.Builder()
                .url(server.url("/trips/current"))
                .header("Authorization", "Bearer access-old")
                .build()
        ).execute()

        response.use { assertEquals(200, it.code) }
        val first = server.takeRequest()
        assertEquals("/trips/current", first.path)
        assertEquals("Bearer access-old", first.getHeader("Authorization"))
        assertEquals("/auth/refresh", server.takeRequest().path)
        val retried = server.takeRequest()
        assertEquals("/trips/current", retried.path)
        assertEquals("Bearer access-refreshed", retried.getHeader("Authorization"))
        assertEquals("access-refreshed", store.read()?.accessToken)
    }

    @Test
    fun `readProfile maps the session response onto the account profile`() = runTest {
        store.save(tokens(access = "access-profile", refresh = "refresh-profile"))
        server.enqueue(jsonResponse(200, profileSessionBody()))

        val result = repository.readProfile()

        assertTrue(result.isSuccess)
        val profile = result.getOrThrow()
        assertEquals("rider@example.test", profile.accountId)
        assertEquals(UserRole.RIDER, profile.role)
        assertEquals("Ngọc Anh", profile.displayName)
        assertEquals("+84912345678", profile.phone)
        // approved is server-owned: either flag may carry it, the profile is approved.
        assertTrue(profile.approved)
        assertFalse(profile.disabled)

        val request = server.takeRequest()
        assertEquals("/auth/session", request.path)
        assertEquals("Bearer access-profile", request.getHeader("Authorization"))
    }

    @Test
    fun `updateProfile sends only the field that changed`() = runTest {
        store.save(tokens(access = "access-edit", refresh = "refresh-edit"))
        server.enqueue(
            jsonResponse(200, accountProfileBody(displayName = "Ngọc Anh 2", phone = "+84912345678"))
        )

        val result = repository.updateProfile(AccountProfileUpdate(displayName = "Ngọc Anh 2"))

        assertTrue(result.isSuccess)
        assertEquals("Ngọc Anh 2", result.getOrThrow().displayName)
        assertEquals("+84912345678", result.getOrThrow().phone)

        val request = server.takeRequest()
        assertEquals("PATCH", request.method)
        assertEquals("/auth/me", request.path)
        assertEquals("Bearer access-edit", request.getHeader("Authorization"))
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals(setOf("displayName"), body.keys)
        assertEquals("Ngọc Anh 2", body["displayName"]?.jsonPrimitive?.content)
    }

    @Test
    fun `updateProfile expresses an explicit clear as a real JSON null`() = runTest {
        store.save(tokens(access = "access-clear", refresh = "refresh-clear"))
        server.enqueue(jsonResponse(200, accountProfileBody(displayName = "Ngọc Anh", phone = null)))

        val result = repository.updateProfile(AccountProfileUpdate(clearPhone = true))

        assertTrue(result.isSuccess)
        assertNull(result.getOrThrow().phone)

        val body = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
        // An omitted field is absent, an explicit clear is a JSON null: the server
        // must be able to tell the two apart, so neither case may be elided.
        assertEquals(setOf("phone"), body.keys)
        assertTrue("an explicit clear must be a JSON null", body["phone"] is JsonNull)
    }

    @Test
    fun `updateProfile without a change fails locally without a network call`() = runTest {
        store.save(tokens(access = "access-noop", refresh = "refresh-noop"))

        val result = repository.updateProfile(AccountProfileUpdate())

        assertTrue(result.isFailure)
        assertEquals("INVALID_REQUEST", (result.exceptionOrNull() as AuthException).code)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a phone owned by another account surfaces as a typed duplicate failure`() = runTest {
        store.save(tokens(access = "access-dupe", refresh = "refresh-dupe"))
        server.enqueue(
            jsonResponse(
                409,
                """{"code":"PHONE_ALREADY_IN_USE","message":"This phone number belongs to another account."}"""
            )
        )

        val result = repository.updateProfile(AccountProfileUpdate(phone = "+84900000000"))

        assertTrue(result.isFailure)
        assertEquals("PHONE_ALREADY_IN_USE", (result.exceptionOrNull() as AuthException).code)
        assertEquals("/auth/me", server.takeRequest().path)
    }

    private fun tokens(
        access: String,
        refresh: String,
        accessExpiresAt: Instant = now.plusSeconds(900),
        refreshExpiresAt: Instant = now.plusSeconds(86400)
    ) = AuthTokens(
        accessToken = access,
        refreshToken = refresh,
        accessExpiresAt = accessExpiresAt,
        refreshExpiresAt = refreshExpiresAt,
        accountId = "rider@example.test",
        role = UserRole.RIDER,
        driverApproved = true
    )

    private fun tokenBody(
        access: String,
        refresh: String,
        role: String = "Rider",
        approved: Boolean = true
    ): String = """
        {
          "accessToken": "$access",
          "tokenType": "Bearer",
          "expiresAt": "${now.plusSeconds(900)}",
          "refreshToken": "$refresh",
          "refreshTokenExpiresAt": "${now.plusSeconds(86400)}",
          "accountId": "rider@example.test",
          "role": "$role",
          "driverApproved": $approved,
          "approved": $approved
        }
    """.trimIndent()

    private fun accountBody(role: String, approved: Boolean): String = """
        {
          "accountId": "new-rider@example.test",
          "role": "$role",
          "approved": $approved,
          "driverApproved": $approved,
          "disabled": false
        }
    """.trimIndent()

    private fun sessionBody(role: String, approved: Boolean): String = """
        {
          "accountId": "driver@example.test",
          "role": "$role",
          "approved": $approved,
          "driverApproved": $approved,
          "disabled": false,
          "expiresAt": "${now.plusSeconds(900)}",
          "mfaEnabled": false
        }
    """.trimIndent()

    /**
     * Session body carrying the personal-information fields. [driverApproved]
     * defaults to false so a Rider profile's `approved` comes from `approved`.
     */
    private fun profileSessionBody(
        role: String = "Rider",
        approved: Boolean = true,
        driverApproved: Boolean = false,
        displayName: String? = "Ngọc Anh",
        phone: String? = "+84912345678"
    ): String = buildString {
        append("{\"accountId\":\"rider@example.test\",")
        append("\"role\":\"$role\",")
        append("\"approved\":$approved,")
        append("\"driverApproved\":$driverApproved,")
        append("\"disabled\":false")
        if (displayName != null) append(",\"displayName\":\"$displayName\"")
        if (phone != null) append(",\"phone\":\"$phone\"")
        append("}")
    }

    private fun accountProfileBody(
        role: String = "Rider",
        approved: Boolean = true,
        displayName: String? = null,
        phone: String? = null
    ): String = buildString {
        append("{\"accountId\":\"rider@example.test\",")
        append("\"role\":\"$role\",")
        append("\"approved\":$approved,")
        append("\"driverApproved\":false,")
        append("\"disabled\":false")
        if (displayName != null) append(",\"displayName\":\"$displayName\"")
        if (phone != null) append(",\"phone\":\"$phone\"")
        append("}")
    }

    private fun jsonResponse(code: Int, body: String): MockResponse =
        MockResponse()
            .setResponseCode(code)
            .setHeader("Content-Type", "application/json")
            .setBody(body)
}
