package dev.ridehailing.mobile.data.driver.offer

import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptSession
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferActionResult
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferQuery
import java.util.UUID
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RealDriverOfferRepositoryTest {
    private lateinit var server: MockWebServer
    private val tripId = UUID.randomUUID().toString()
    private val reservationId = UUID.randomUUID().toString()
    private val session = DriverAcceptSession("driver-offer", UUID.randomUUID().toString(), 4, 2)
    private var currentSession: DriverAcceptSession? = session
    private var sessionSource: DriverOfferSessionSource = DriverOfferSessionSource { currentSession }
    private val authority = object : DriverAcceptAuthority {
        override suspend fun authorization(session: DriverAcceptSession) =
            if (session == currentSession) "Bearer offer-fixture" else null
    }

    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.shutdown() }

    private fun repository(ensureGrant: (suspend () -> Boolean)? = null) = RealDriverOfferRepository(
        HttpClientFactory.createRetrofit(
            TransportConfig(
                gatewayBaseUrl = server.url("/").toString(), isDebug = false,
                connectTimeoutSeconds = 1, readTimeoutSeconds = 1, writeTimeoutSeconds = 1
            ),
            HttpClientFactory.createOkHttpClient(
                TransportConfig(
                    gatewayBaseUrl = server.url("/").toString(), isDebug = false,
                    connectTimeoutSeconds = 1, readTimeoutSeconds = 1, writeTimeoutSeconds = 1
                )
            ).newBuilder().retryOnConnectionFailure(false).build()
        ).create(DriverApiService::class.java),
        authority,
        sessionSource,
        ensureGrant = ensureGrant
    )

    private fun offerJson(outcome: String = "CURRENT", offer: String? = null) = """
        {"outcome":"$outcome",${if (offer == null) "" else "\"offer\":$offer,"}"serverTime":"2026-11-26T10:00:00Z"}
    """.trimIndent()

    private val currentOfferJson = """
        {"tripId":"$tripId","reservationId":"$reservationId","matchingRound":3,
         "driverVersion":7,"correlationId":"offer:$reservationId",
         "expiresAt":"2026-11-26T10:00:30Z","state":"CURRENT"}
    """.trimIndent()

    @Test fun currentOfferWireAndExactAcceptContext() = runTest {
        server.enqueue(MockResponse().setBody(offerJson(offer = currentOfferJson)))
        val query = repository().currentOffer().getOrThrow() as DriverOfferQuery.Current
        assertEquals(tripId, query.offer.context.tripId)
        assertEquals(reservationId, query.offer.context.reservationId)
        assertEquals(3, query.offer.context.matchingRound)
        assertEquals(7, query.offer.context.driverVersion)
        assertEquals("offer:$reservationId", query.offer.context.correlationId)
        assertEquals(session, query.offer.context.session)
        assertEquals("2026-11-26T10:00:30Z", query.offer.expiresAt.toString())

        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/driver-offers/current", request.path)
        assertEquals("Bearer offer-fixture", request.getHeader("Authorization"))
    }

    /**
     * Failing-first: the reply already carried `serverTime`, and the mapper
     * discarded it, so no client could express the server window on its own
     * clock. Absent stays absent; present must survive the mapping.
     */
    @Test fun replyServerTimeIsCarriedSoTheWindowIsNotDeviceClockDependent() = runTest {
        server.enqueue(MockResponse().setBody(offerJson(offer = currentOfferJson)))
        val query = repository().currentOffer().getOrThrow() as DriverOfferQuery.Current
        assertEquals("2026-11-26T10:00:00Z", query.offer.serverTime?.toString())
        assertEquals("2026-11-26T10:00:30Z", query.offer.expiresAt.toString())
        // 30 s of server-owned window, independent of what this host clock says.
        assertEquals(
            30_000L,
            java.time.Duration.between(query.offer.serverTime, query.offer.expiresAt).toMillis()
        )
    }

    @Test fun unreadableServerTimeIsAbsentRatherThanSubstituted() = runTest {
        server.enqueue(MockResponse().setBody("""
            {"outcome":"CURRENT","offer":$currentOfferJson,"serverTime":"not-a-timestamp"}
        """.trimIndent()))
        val query = repository().currentOffer().getOrThrow() as DriverOfferQuery.Current
        assertNull("a value the server did not publish as a time must stay absent", query.offer.serverTime)
    }

    @Test fun emptyReplyIsCanonicalNoOfferNotFailure() = runTest {        repeat(3) { server.enqueue(MockResponse().setBody(offerJson("NONE"))) }
        val repo = repository()
        assertTrue(repo.currentOffer().getOrThrow() is DriverOfferQuery.None)
        assertNull(repo.getCurrentOffer().getOrThrow())
        assertNull(repo.currentContext())
    }

    @Test fun serverExpiredReplyNeverBecomesLocalAuthority() = runTest {
        repeat(3) { server.enqueue(MockResponse().setBody(offerJson("EXPIRED"))) }
        val repo = repository()
        assertTrue(repo.currentOffer().getOrThrow() is DriverOfferQuery.Expired)
        assertNull(repo.getCurrentOffer().getOrThrow())
        assertNull(repo.currentContext())
    }

    @Test fun rejectAndExpirySendExactContextAndMapServerOutcome() = runTest {
        server.enqueue(MockResponse().setBody(offerJson(offer = currentOfferJson)))
        val offer = (repository().currentOffer().getOrThrow() as DriverOfferQuery.Current).offer
        server.takeRequest()
        server.enqueue(MockResponse().setBody("""{"outcome":"Rejected","statusVersion":9,"serverTime":"2026-11-26T10:00:01Z"}"""))
        assertEquals(DriverOfferActionResult.Rejected, repository().reject(offer).getOrThrow())
        server.enqueue(MockResponse().setBody("""{"outcome":"Expired","statusVersion":10,"serverTime":"2026-11-26T10:00:31Z"}"""))
        assertEquals(DriverOfferActionResult.Expired, repository().expire(offer).getOrThrow())

        val reject = server.takeRequest()
        assertEquals("POST", reject.method)
        assertEquals("/rides/$tripId/reject", reject.path)
        val rejectJson = Json.parseToJsonElement(reject.body.readUtf8()).jsonObject
        assertEquals(setOf("reservationId", "matchingRound", "expectedVersion", "correlationId", "reason"), rejectJson.keys)
        assertEquals(reservationId, rejectJson.getValue("reservationId").jsonPrimitive.content)
        assertEquals(3, rejectJson.getValue("matchingRound").jsonPrimitive.int)
        assertEquals(7, rejectJson.getValue("expectedVersion").jsonPrimitive.int)
        assertEquals("REJECTED", rejectJson.getValue("reason").jsonPrimitive.content)

        val expire = server.takeRequest()
        assertEquals("/rides/$tripId/reject", expire.path)
        assertEquals("EXPIRED", Json.parseToJsonElement(expire.body.readUtf8())
            .jsonObject.getValue("reason").jsonPrimitive.content)
    }

    @Test fun conflictAndNotExpiredStayExplicit() = runTest {
        server.enqueue(MockResponse().setBody(offerJson(offer = currentOfferJson)))
        val offer = (repository().currentOffer().getOrThrow() as DriverOfferQuery.Current).offer
        server.takeRequest()
        server.enqueue(MockResponse().setResponseCode(409)
            .setBody("""{"code":"STALE_OFFER","message":"changed","retryDirective":"REFRESH_RESOURCE"}"""))
        assertEquals(DriverOfferActionResult.Stale, repository().reject(offer).getOrThrow())
        server.enqueue(MockResponse().setResponseCode(409)
            .setBody("""{"code":"OFFER_NOT_EXPIRED","message":"wait","retryDirective":"REFRESH_RESOURCE"}"""))
        assertEquals(DriverOfferActionResult.NotExpired, repository().expire(offer).getOrThrow())
    }

    @Test fun sessionFailureFailsClosedWithoutNetwork() = runTest {
        currentSession = null
        val repo = repository()
        assertTrue(repo.currentOffer().isFailure)
        assertTrue(repo.getCurrentOffer().isFailure)
        assertNull(repo.currentContext())
        assertEquals(0, server.requestCount)
    }

    @Test fun unavailableQueryIsFailureNeverNoOffer() = runTest {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(503).setBody("""{"code":"DEPENDENCY_UNAVAILABLE"}""")) }
        val repo = repository()
        assertTrue(repo.currentOffer().isFailure)
        assertTrue(repo.getCurrentOffer().isFailure)
        assertNull(repo.currentContext())
    }

    @Test fun missingGrantBootstrapsTheServerGrantBeforeQuerying() = runTest {
        currentSession = null
        var ensureCalls = 0
        server.enqueue(MockResponse().setBody(offerJson(offer = currentOfferJson)))
        val repo = repository(ensureGrant = {
            ensureCalls++
            currentSession = session
            true
        })

        val query = repo.currentOffer().getOrThrow() as DriverOfferQuery.Current
        assertEquals(1, ensureCalls)
        assertEquals(session, query.offer.context.session)
        assertEquals("/driver-offers/current", server.takeRequest().path)
    }

    @Test fun failedGrantBootstrapStaysAFailureWithoutNetwork() = runTest {
        currentSession = null
        val repo = repository(ensureGrant = { false })
        assertTrue(repo.currentOffer().isFailure)
        assertEquals(0, server.requestCount)
    }
}
