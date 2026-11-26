package dev.ridehailing.mobile.data.auth.development

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.domain.auth.UserRole
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * JVM contract tests for the Development-only identity slice. These use
 * MockWebServer only; no Android runtime, Docker or real Identity service.
 */
class DevelopmentAuthRepositoryTest {

    private lateinit var server: MockWebServer
    private lateinit var config: TransportConfig

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        config = TransportConfig(gatewayBaseUrl = server.url("/").toString(), isDebug = true)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun wiring(
        demoPassword: String = DEMO_PASSWORD,
        sessionStore: DevelopmentSessionStore = InMemoryDevelopmentSessionStore(),
        lifecycleInvalidation: (suspend () -> Unit)? = null,
        localStateCleanup: (suspend () -> Unit)? = null
    ): DevelopmentIdentityDemoWiring = DevelopmentIdentityDemo.create(
        transportConfig = config,
        identityBaseUrl = server.url("/").toString(),
        demoPassword = demoPassword,
        sessionStore = sessionStore,
        lifecycleInvalidation = lifecycleInvalidation,
        localStateCleanup = localStateCleanup
    )

    private fun sessionJson(
        accountId: String = "rider-demo",
        role: String = "Rider",
        token: String = "demo-session-token",
        expiresAt: String = "2099-01-01T00:00:00Z"
    ) = """{"accountId":"$accountId","role":"$role","sessionToken":"$token","expiresAt":"$expiresAt"}"""

    private fun enqueueJson(body: String, code: Int = 200) {
        server.enqueue(
            MockResponse()
                .setResponseCode(code)
                .setHeader("Content-Type", "application/json")
                .setBody(body)
        )
    }

    @Test
    fun `login obtains server-derived role and credential provider attaches bearer token`() = runTest {
        enqueueJson(sessionJson())
        val demo = wiring()
        val repository = demo.authRepository

        val result = repository.login("rider-demo")

        assertEquals(Result.success(UserRole.RIDER), result)
        val loginRequest = server.takeRequest()
        assertEquals("/auth/demo/login", loginRequest.path)
        assertEquals("POST", loginRequest.method)
        val loginBody = loginRequest.body.readUtf8()
        assertTrue(loginBody.contains("\"accountIdentifier\":\"rider-demo\""))
        assertTrue(loginBody.contains("\"password\":\"$DEMO_PASSWORD\""))

        val credential = demo.credentialProvider.getCredential()
        assertEquals("Authorization", credential?.headerName)
        assertEquals("Bearer demo-session-token", credential?.headerValue)

        // Prove the same provider actually attaches the header on a request.
        enqueueJson("{}")
        val client = HttpClientFactory.createOkHttpClient(
            config,
            credentialProvider = demo.credentialProvider
        )
        client.newCall(Request.Builder().url(server.url("/probe")).build()).execute().close()
        assertEquals("Bearer demo-session-token", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `session is validated against identity and exposes authoritative role`() = runTest {
        enqueueJson(sessionJson(role = "Driver", accountId = "driver-demo"))
        enqueueJson("""{"accountId":"driver-demo","role":"Driver","expiresAt":"2099-01-01T00:00:00Z"}""")
        val demo = wiring()
        val repository = demo.authRepository
        repository.login("driver-demo")
        server.takeRequest() // login

        val state = repository.getSessionState()

        assertEquals(SessionState.Authenticated(UserRole.DRIVER), state)
        val sessionRequest = server.takeRequest()
        assertEquals("/auth/demo/session", sessionRequest.path)
        assertEquals("Bearer demo-session-token", sessionRequest.getHeader("Authorization"))
    }

    @Test
    fun `logout revokes server session clears token and keeps existing invalidation order`() = runTest {
        val events = mutableListOf<String>()
        enqueueJson(sessionJson())
        val demo = wiring(
            lifecycleInvalidation = { events.add("lifecycle") },
            localStateCleanup = { events.add("recovery") }
        )
        val repository = demo.authRepository
        repository.login("rider-demo")
        server.takeRequest() // login

        server.enqueue(MockResponse().setResponseCode(204))
        repository.logout()

        val logoutRequest = server.takeRequest()
        assertEquals("/auth/demo/logout", logoutRequest.path)
        assertEquals("Bearer demo-session-token", logoutRequest.getHeader("Authorization"))
        assertNull("Logout must drop the attachable credential", demo.credentialProvider.getCredential())
        assertTrue(repository.getSessionState() is SessionState.Unauthenticated)
        assertEquals(listOf("lifecycle", "recovery"), events)
    }

    @Test
    fun `rejected login leaves no credential behind`() = runTest {
        enqueueJson("""{"code":"INVALID_CREDENTIALS","message":"rejected"}""", code = 401)
        val demo = wiring()

        val result = demo.authRepository.login("rider-demo")

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is DevelopmentIdentityException)
        assertNull(demo.credentialProvider.getCredential())
    }

    @Test
    fun `revoked session clears local token and reports unauthenticated`() = runTest {
        enqueueJson(sessionJson())
        enqueueJson("""{"code":"UNAUTHENTICATED","message":"revoked"}""", code = 401)
        val demo = wiring()
        val repository = demo.authRepository
        repository.login("rider-demo")

        val state = repository.getSessionState()

        assertTrue(state is SessionState.Unauthenticated)
        assertNull(demo.credentialProvider.getCredential())
    }

    @Test
    fun `expired local session is not attached or exposed`() = runTest {
        val store = InMemoryDevelopmentSessionStore()
        store.save(
            DevelopmentIdentitySession(
                accountId = "rider-demo",
                role = UserRole.RIDER,
                token = "expired-token",
                expiresAt = java.time.Instant.parse("2000-01-01T00:00:00Z")
            )
        )
        val demo = wiring(sessionStore = store)

        assertTrue(demo.authRepository.getSessionState() is SessionState.Unauthenticated)
        assertNull(demo.credentialProvider.getCredential())
        assertFalse(store.current() != null)
    }

    private companion object {
        const val DEMO_PASSWORD = "demo-password-from-local-config"
    }
}
