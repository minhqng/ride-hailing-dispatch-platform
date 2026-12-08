package dev.ridehailing.mobile.data.trip

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.TripApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.trip.SandboxPaymentError
import dev.ridehailing.mobile.domain.trip.SandboxPaymentException
import dev.ridehailing.mobile.domain.trip.SandboxPaymentStatus
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Repository proofs for the internal mock PSP (sandbox) against a real HTTP
 * stack: production [HttpClientFactory], Retrofit converter and
 * [RealTripRepository], with MockWebServer conformance to the published wire
 * contract for both endpoints.
 */
class RealTripRepositorySandboxPaymentTest {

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

    private fun repository(): RealTripRepository {
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = false,
            connectTimeoutSeconds = 5,
            readTimeoutSeconds = 5,
            writeTimeoutSeconds = 5
        )
        val client = HttpClientFactory.createOkHttpClient(config)
        val retrofit = HttpClientFactory.createRetrofit(config, client)
        return RealTripRepository(retrofit.create(TripApiService::class.java))
    }

    private fun paymentBody(
        status: String = "PENDING",
        sessionId: String = "sess-1",
        paidAt: String? = null
    ): String = """
        {
          "sessionId": "$sessionId",
          "status": "$status",
          "amountMinor": 156545,
          "currency": "VND",
          "expiresAt": "2026-12-08T12:00:00Z",
          "checkoutUrl": "https://host/sandbox/checkout/$sessionId",
          "paidAt": ${paidAt?.let { "\"$it\"" } ?: "null"}
        }
    """.trimIndent()

    private fun errorBody(code: String, directive: String): String = """
        {
          "code": "$code",
          "message": "Server message for $code.",
          "retryDirective": "$directive",
          "resourceId": "trip-sandbox",
          "correlationId": "corr-1"
        }
    """.trimIndent()

    private fun sandboxFailure(result: Result<*>): SandboxPaymentException {
        val failure = result.exceptionOrNull()
        assertTrue("Expected a typed failure, got $result", failure is SandboxPaymentException)
        return failure as SandboxPaymentException
    }

    @Test
    fun `start posts the trip-scoped endpoint and maps the pending session`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody(paymentBody()))
        val payment = repository().startSandboxPayment("trip-sandbox").getOrThrow()

        assertEquals(SandboxPaymentStatus.PENDING, payment.status)
        assertEquals("sess-1", payment.sessionId)
        assertEquals(156545L, payment.amountMinor)
        assertEquals("VND", payment.currency)
        assertEquals("2026-12-08T12:00:00Z", payment.expiresAt)
        assertEquals("https://host/sandbox/checkout/sess-1", payment.checkoutUrl)
        assertNull(payment.paidAt)

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/rides/trip-sandbox/sandbox-payment", request.path)
    }

    @Test
    fun `status get maps paid and no-session answers`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody(paymentBody(status = "PAID", paidAt = "2026-12-08T12:03:00Z"))
        )
        val repo = repository()
        val paid = repo.sandboxPaymentStatus("trip-sandbox").getOrThrow()
        assertEquals(SandboxPaymentStatus.PAID, paid.status)
        assertEquals("2026-12-08T12:03:00Z", paid.paidAt)
        val paidRequest = server.takeRequest()
        assertEquals("/rides/trip-sandbox/sandbox-payment", paidRequest.path)
        assertEquals("GET", paidRequest.method)

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"NONE"}"""))
        val none = repo.sandboxPaymentStatus("trip-sandbox").getOrThrow()
        assertEquals(SandboxPaymentStatus.NONE, none.status)
        assertNull(none.sessionId)
        assertNull(none.checkoutUrl)
        assertTrue(none.paidAt == null)
    }

    @Test
    fun `sandbox disabled 409 is a typed disabled failure`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(409)
                .setBody(errorBody("SANDBOX_DISABLED", "DO_NOT_RETRY"))
        )
        val failure = sandboxFailure(repository().startSandboxPayment("trip-sandbox"))
        assertEquals(SandboxPaymentError.Disabled, failure.reason)
        assertEquals("SANDBOX_DISABLED", failure.wireCode)
    }

    @Test
    fun `payment not applicable 409 is a typed not-applicable failure`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(409)
                .setBody(errorBody("PAYMENT_NOT_APPLICABLE", "DO_NOT_RETRY"))
        )
        val failure = sandboxFailure(repository().startSandboxPayment("trip-sandbox"))
        assertEquals(SandboxPaymentError.NotApplicable, failure.reason)
    }

    @Test
    fun `active trip not found 404 is a typed trip-not-found failure`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(404)
                .setBody(errorBody("ACTIVE_TRIP_NOT_FOUND", "DO_NOT_RETRY"))
        )
        val failure = sandboxFailure(repository().sandboxPaymentStatus("trip-sandbox"))
        assertEquals(SandboxPaymentError.TripNotFound, failure.reason)
    }

    @Test
    fun `unparseable 500 stays a typed unavailable failure`() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("not-json{{{"))
        val failure = sandboxFailure(repository().sandboxPaymentStatus("trip-sandbox"))
        assertTrue(failure.reason is SandboxPaymentError.Unavailable)
    }
}
