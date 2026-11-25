package dev.ridehailing.mobile.data.driver.offer

import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.PreferencesSerializer
import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.driver.FixtureDriverRepository
import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.trip.FixtureTripRepository
import dev.ridehailing.mobile.domain.driver.*
import dev.ridehailing.mobile.domain.driver.offer.*
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** HTTP contract fixtures exercise production Retrofit/serialization/adapter, not live authentication. */
class RealDriverAcceptCommandsTest {
    @get:Rule val temp = TemporaryFolder()
    private val server = MockWebServer().apply { start() }
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val session = DriverAcceptSession("driver-contract", UUID.randomUUID().toString(), 7, 3)
    private val context = DriverAcceptContext(UUID.randomUUID().toString(), UUID.randomUUID().toString(), 4, 8, "contract-flow", session)
    private var currentSession: DriverAcceptSession? = session
    private val authority = object : DriverAcceptAuthority {
        override suspend fun authorization(session: DriverAcceptSession) = if (session == currentSession) "Bearer contract-fixture" else null
    }
    private var driver = DriverState(session.driverId, DriverStatus.RESERVED, 8, context.tripId, context.reservationId, session.epoch)
    private var trip: TripSnapshot? = TripSnapshot(context.tripId, "DRIVER_RESERVED", 40, GeoPoint(0.0, 0.0),
        GeoPoint(0.0, 0.0), 100, "VND", 4, session.driverId, context.reservationId, false, "now", "now")
    private val drivers = object : DriverRepository by FixtureDriverRepository() {
        override suspend fun getDriverState() = Result.success(driver)
    }
    private val trips = object : TripRepository by FixtureTripRepository() {
        override suspend fun getDriverTripById(tripId: String) = Result.success(trip)
    }
    private val file by lazy { File(temp.root, "accept.preferences_pb") }
    private val store by lazy { DataStoreDriverAcceptAttemptStore(PreferenceDataStoreFactory.create(
        storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer, producePath = { file.absolutePath.toPath() }), scope = scope)) }
    private fun repository(): RealDriverAcceptCommands {
        val config = TransportConfig(gatewayBaseUrl = server.url("/").toString(), isDebug = false,
            connectTimeoutSeconds = 1, readTimeoutSeconds = 1, writeTimeoutSeconds = 1)
        val client = HttpClientFactory.createOkHttpClient(config).newBuilder().retryOnConnectionFailure(false).build()
        return RealDriverAcceptCommands(HttpClientFactory.createRetrofit(config, client).create(DriverApiService::class.java),
            authority, store, drivers, trips)
    }
    @After fun close() { scope.cancel(); server.shutdown() }

    @Test fun exactWireContainsOnlyCommandFieldsAndCapturedAuthorization() = runTest {
        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))
        val repo = repository()
        val result = repo.submit(context) as DriverAcceptResult.Acknowledged
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("POST", request.method)
        assertEquals("/driver/trips/${context.tripId}/accept", request.path)
        assertEquals("Bearer contract-fixture", request.getHeader("Authorization"))
        val json = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals(setOf("operationId", "reservationId", "matchingRound", "expectedVersion", "correlationId"), json.keys)
        assertEquals(result.attempt.operationId, json.getValue("operationId").jsonPrimitive.content)
        assertEquals(result.attempt.operationId, UUID.fromString(result.attempt.operationId).toString())
        assertEquals(context.reservationId, json.getValue("reservationId").jsonPrimitive.content)
        assertEquals(4, json.getValue("matchingRound").jsonPrimitive.int)
        assertEquals(8, json.getValue("expectedVersion").jsonPrimitive.int)
        assertEquals("contract-flow", json.getValue("correlationId").jsonPrimitive.content)
        assertEquals(1, repo.dispatchCount.value)
        assertTrue(repo.reconcile() is DriverAcceptResult.Unknown)
    }

    @Test fun supportedReplayIsAcknowledgementNotInventedTripSuccess() = runTest {
        server.enqueue(MockResponse().setBody("""{"outcome":"Replay","version":9}"""))
        val result = repository().submit(context) as DriverAcceptResult.Acknowledged
        assertTrue(result.replay)
    }

    @Test fun supportedDefinitiveRejectionsRemainTyped() = runTest {
        for ((status, outcome) in listOf(400 to "ValidationFailure", 403 to "Unauthorized", 404 to "NotFound", 409 to "Conflict")) {
            server.enqueue(MockResponse().setResponseCode(status).setBody("""{"outcome":"$outcome","version":null}"""))
            val result = repository().submit(context)
            if (status == 409) assertEquals(DriverAcceptResult.Conflict, result) else assertEquals(DriverAcceptResult.Rejected, result)
            assertNull(store.read())
        }
    }

    @Test fun unsupportedOrIncompleteRepliesStayUnknownWithOriginalIdentity() = runTest {
        for ((status, body) in listOf(200 to "{}", 200 to "", 200 to "not-json",
            200 to """{"outcome":"Applied"}""", 200 to """{"outcome":"Applied","version":8}""",
            200 to """{"outcome":"Success","version":9}""", 503 to """{"outcome":"UnknownOutcome"}""",
            503 to """{"outcome":"DependencyUnavailable"}""", 401 to """{"code":"UNAUTHENTICATED"}""")) {
            server.enqueue(MockResponse().setResponseCode(status).setBody(body))
            val result = repository().submit(context) as DriverAcceptResult.Unknown
            assertEquals(result.attempt, store.read())
            store.clear(result.attempt) // Isolate distinct contract response cases.
        }
    }

    @Test fun concurrentSubmitsDispatchOnceAndKeepOneOperation() = runTest {
        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))
        val repo = repository()
        val results = awaitAll(async { repo.submit(context) }, async { repo.submit(context) })
        val first = results.filterIsInstance<DriverAcceptResult.Acknowledged>().single()
        assertEquals(first.attempt, results.filterIsInstance<DriverAcceptResult.Unknown>().single().attempt)
        assertEquals(1, server.requestCount)
        assertEquals(1, repo.dispatchCount.value)
    }

    @Test fun lostReplyNeverReplaysAndCommittedAcceptConvergesByCanonicalReads() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val first = repository()
        val unknown = first.submit(context) as DriverAcceptResult.Unknown
        val relaunched = repository() // Same durable store, new adapter, zero constructor dispatch.
        assertEquals(unknown, relaunched.reconcile())
        assertEquals(unknown, relaunched.submit(context))
        assertEquals(1, server.requestCount)
        assertEquals(0, relaunched.dispatchCount.value)
        driver = driver.copy(version = 9)
        trip = trip!!.copy(state = "DRIVER_ACCEPTED", statusVersion = 41)
        assertEquals(DriverAcceptResult.Confirmed(unknown.attempt), relaunched.reconcile())
        assertNull(store.read())
        assertEquals(DriverAcceptResult.Conflict, relaunched.submit(context))
        assertEquals(1, server.requestCount)
    }

    @Test fun timeoutRetainsIdentityAndExplicitReconciliationDoesNotResend() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val repo = repository()
        val result = repo.submit(context) as DriverAcceptResult.Unknown
        repeat(2) { assertEquals(result, repo.reconcile()) }
        assertEquals(1, server.requestCount)
    }

    @Test fun sessionReplacementAndLogoutCannotDispatchPendingWork() = runTest {
        currentSession = session.copy(generation = 4)
        assertEquals(DriverAcceptResult.SessionChanged, repository().submit(context))
        currentSession = null
        assertEquals(DriverAcceptResult.SessionChanged, repository().submit(context))
        assertEquals(0, server.requestCount)
    }

    @Test fun logoutDuringNetworkCallDiscardsLateAcknowledgement() = runTest {
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                currentSession = null
                return MockResponse().setBody("""{"outcome":"Applied","version":9}""")
            }
        }
        val repo = repository()
        assertEquals(DriverAcceptResult.SessionChanged, repo.submit(context))
        assertNotNull(store.read())
        assertEquals(DriverAcceptResult.SessionChanged, repo.reconcile())
        assertEquals(1, server.requestCount)
    }

    @Test fun staleVersionReservationRoundAndDriverCannotDispatch() = runTest {
        for (bad in listOf(context.copy(driverVersion = 7), context.copy(reservationId = UUID.randomUUID().toString()),
            context.copy(matchingRound = 5), context.copy(tripId = UUID.randomUUID().toString()))) {
            assertEquals(DriverAcceptResult.Conflict, repository().submit(bad))
        }
        trip = null
        assertEquals(DriverAcceptResult.ContextUnavailable, repository().submit(context))
        assertEquals(0, server.requestCount)
    }

    @Test fun newerCanonicalRoundResolvesOldUncertaintyWithoutAcceptOnNewReservation() = runTest {
        val pending = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(pending)
        trip = trip!!.copy(state = "RECOVERING", matchingRound = 5)
        val repo = repository()
        assertEquals(DriverAcceptResult.Conflict, repo.reconcile())
        assertNull(store.read())
        assertEquals(0, repo.dispatchCount.value)
    }

    @Test fun changedReservationWithoutConclusiveCanonicalTransitionStaysUnknown() = runTest {
        val pending = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(pending)
        driver = driver.copy(currentReservationId = UUID.randomUUID().toString())
        assertEquals(DriverAcceptResult.Unknown(pending), repository().reconcile())
        assertEquals(pending, store.read())
    }
}
