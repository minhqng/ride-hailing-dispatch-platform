package dev.ridehailing.mobile.data.driver.offer

import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.driver.FixtureDriverRepository
import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.trip.FixtureTripRepository
import dev.ridehailing.mobile.domain.driver.*
import dev.ridehailing.mobile.domain.driver.offer.*
import dev.ridehailing.mobile.domain.map.GeoPoint
import dev.ridehailing.mobile.domain.trip.*
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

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
    private var trip: TripSnapshot? = tripSnapshot(context)
    private val extraTrips = mutableMapOf<String, TripSnapshot>()
    private val drivers = object : DriverRepository by FixtureDriverRepository() {
        override suspend fun getDriverState() = Result.success(driver)
    }
    private val trips = object : TripRepository by FixtureTripRepository() {
        override suspend fun getDriverTripById(tripId: String): Result<TripSnapshot?> = Result.success(
            extraTrips[tripId] ?: trip
        )
    }
    private val file by lazy { File(temp.root, "accept.preferences_pb") }
    private val preferences by lazy { PreferenceDataStoreFactory.create(
        storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer, producePath = { file.absolutePath.toPath() }), scope = scope) }
    private val store by lazy { DataStoreDriverAcceptAttemptStore(preferences) }

    private fun repository(readTimeoutSeconds: Long = 1): RealDriverAcceptCommands {
        val config = TransportConfig(gatewayBaseUrl = server.url("/").toString(), isDebug = false,
            connectTimeoutSeconds = 1, readTimeoutSeconds = readTimeoutSeconds, writeTimeoutSeconds = 1)
        val client = HttpClientFactory.createOkHttpClient(config).newBuilder().retryOnConnectionFailure(false).build()
        return RealDriverAcceptCommands(HttpClientFactory.createRetrofit(config, client).create(DriverApiService::class.java),
            authority, store, drivers, trips)
    }

    @After fun close() { scope.cancel(); server.shutdown() }

    // ---------- Pre-existing contract tests ----------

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
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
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

    // ---------- R-05 bounded explicit recovery policy ----------

    @Test fun r05_1_persistBeforeDispatchCrashRecoversOnlyWithExplicitSameOperationRetry() = runTest {
        // Exactly the durable state left by a crash after ledger persistence, before dispatch.
        val persisted = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(persisted)
        val relaunched = repository()
        assertEquals(0, relaunched.dispatchCount.value)
        assertEquals(DriverAcceptResult.Unknown(persisted), relaunched.reconcile())
        assertEquals(0, server.requestCount)

        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))
        val acknowledged = relaunched.retryPending(context) as DriverAcceptResult.Acknowledged
        assertEquals(persisted.operationId, acknowledged.attempt.operationId)
        assertEquals(1, server.requestCount)
        assertEquals(1, relaunched.dispatchCount.value)
        assertEquals(persisted, store.read()) // Acknowledgement alone is not Trip confirmation.

        driver = driver.copy(version = 9)
        trip = trip!!.copy(state = "DRIVER_ACCEPTED", statusVersion = 41)
        assertEquals(DriverAcceptResult.Confirmed(persisted), relaunched.reconcile())
        assertNull(store.read())
    }

    @Test fun r05_2_relaunchNeverResendsAutomatically() = runTest {
        val persisted = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(persisted)
        val first = repository()
        val second = repository()
        assertEquals(0, first.dispatchCount.value + second.dispatchCount.value)
        assertEquals(0, server.requestCount)
        second.reconcile() // canonical read only
        assertEquals(0, server.requestCount)
        assertEquals(persisted, store.read())
    }

    @Test fun r05_3_explicitIdenticalCommandRetryPreservesTheExactRequest() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val repo = repository()
        val unknown = repo.submit(context) as DriverAcceptResult.Unknown
        val firstBody = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()

        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))
        val acknowledged = repo.retryPending(context) as DriverAcceptResult.Acknowledged
        val secondBody = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()

        assertEquals(firstBody, secondBody)
        assertEquals(unknown.attempt.operationId, acknowledged.attempt.operationId)
        assertEquals(2, repo.dispatchCount.value) // One original dispatch, one explicit retry.
    }

    @Test fun r05_4_serverCommittedButReplyLostConvergesThroughReplayThenCanonical() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val repo = repository()
        val unknown = repo.submit(context) as DriverAcceptResult.Unknown

        // The original operation did commit server-side; the replay contract answers the retry.
        server.enqueue(MockResponse().setBody("""{"outcome":"Replay","version":9}"""))
        val acknowledged = repo.retryPending(context) as DriverAcceptResult.Acknowledged
        assertTrue(acknowledged.replay)
        assertEquals(unknown.attempt, acknowledged.attempt)
        assertEquals(unknown.attempt, store.read())

        // Canonical state has not caught up yet: the replay stays unconfirmed.
        assertEquals(DriverAcceptResult.Unknown(unknown.attempt), repo.reconcile())
        driver = driver.copy(version = 9)
        trip = trip!!.copy(state = "DRIVER_ACCEPTED", statusVersion = 41)
        assertEquals(DriverAcceptResult.Confirmed(unknown.attempt), repo.reconcile())
        assertNull(store.read())
    }

    @Test fun r05_5_serverDidNotCommitAndExplicitRetrySucceeds() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        val repo = repository()
        val unknown = repo.submit(context) as DriverAcceptResult.Unknown
        assertNotNull(store.read())

        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))
        val acknowledged = repo.retryPending(context) as DriverAcceptResult.Acknowledged
        assertEquals(unknown.attempt.operationId, acknowledged.attempt.operationId)
        driver = driver.copy(version = 9)
        trip = trip!!.copy(state = "DRIVER_ACCEPTED", statusVersion = 41)
        assertEquals(DriverAcceptResult.Confirmed(unknown.attempt), repo.reconcile())
    }

    @Test fun r05_6_replayAcknowledgementIsDistinctFromTripConfirmation() = runTest {
        server.enqueue(MockResponse().setBody("""{"outcome":"Replay","version":9}"""))
        val repo = repository()
        val acknowledged = repo.submit(context) as DriverAcceptResult.Acknowledged
        assertTrue(acknowledged.replay)
        assertEquals(acknowledged.attempt, store.read())
        assertEquals(DriverAcceptResult.Unknown(acknowledged.attempt), repo.reconcile())
        assertNotEquals(DriverAcceptResult.Confirmed(acknowledged.attempt), repo.reconcile())
        driver = driver.copy(version = 9)
        trip = trip!!.copy(state = "READY_TO_START", statusVersion = 42)
        assertEquals(DriverAcceptResult.Confirmed(acknowledged.attempt), repo.reconcile())
    }

    @Test fun r05_7_reservationAndRoundChangeClearsInsteadOfResending() = runTest {
        val pending = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(pending)
        driver = driver.copy(currentReservationId = UUID.randomUUID().toString())
        trip = trip!!.copy(reservationId = UUID.randomUUID().toString(), matchingRound = 5)
        val repo = repository()
        assertEquals(DriverAcceptResult.Conflict, repo.retryPending(context))
        assertNull(store.read())
        assertEquals(0, repo.dispatchCount.value)
        assertEquals(0, server.requestCount)
    }

    @Test fun r05_8_retryNeverRewritesImmutableRequestFieldsOrVersion() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val repo = repository()
        repo.submit(context)
        val first = Json.parseToJsonElement(
            server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
        ).jsonObject
        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))
        repo.retryPending(context)
        val second = Json.parseToJsonElement(
            server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
        ).jsonObject
        assertEquals(first, second)
        assertEquals(setOf("operationId", "reservationId", "matchingRound", "expectedVersion", "correlationId"), second.keys)
    }

    @Test fun r05_9_sessionReplacementFencesRetryAndRetainsHistory() = runTest {
        val pending = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(pending)
        currentSession = session.copy(generation = 4)
        val repo = repository()
        assertEquals(DriverAcceptResult.SessionChanged, repo.retryPending(context))
        assertEquals(pending, store.read())
        assertEquals(DriverAcceptResult.SessionChanged, repo.reconcile())
        assertEquals(0, repo.dispatchCount.value)
        assertEquals(0, server.requestCount)
    }

    @Test fun r05_10_unrelatedValidOperationIsNotBlockedByUnresolvedHistory() = runTest {
        val old = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(old)

        // New authoritative assignment: same driver, new trip/reservation/round.
        val nextTrip = UUID.randomUUID().toString()
        val nextReservation = UUID.randomUUID().toString()
        val nextContext = DriverAcceptContext(nextTrip, nextReservation, 5, 9, "next-flow", session)
        extraTrips[nextTrip] = tripSnapshot(nextContext)
        driver = DriverState(session.driverId, DriverStatus.RESERVED, 9, nextTrip, nextReservation, session.epoch)

        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":10}"""))
        val repo = repository()
        val acknowledged = repo.submit(nextContext) as DriverAcceptResult.Acknowledged
        assertEquals(nextReservation, acknowledged.attempt.context.reservationId)

        val retained = store.readAll()
        assertEquals(2, retained.size)
        assertEquals(old, retained.first { it.operationId == old.operationId })
        assertEquals(1, server.requestCount)
        assertEquals(1, repo.dispatchCount.value)
    }

    @Test fun r05_11_sameLogicalAcceptanceCannotMintAnotherOperation() = runTest {
        val pending = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(pending)
        val repo = repository()
        val result = repo.submit(context.copy(correlationId = "retapped-flow")) as DriverAcceptResult.Unknown
        assertEquals(pending.operationId, result.attempt.operationId)
        assertEquals(listOf(pending), store.readAll())
        assertEquals(0, server.requestCount)
        assertEquals(0, repo.dispatchCount.value)
    }

    @Test fun r05_12_concurrentRetryCallersDispatchTheIdenticalOperationOnce() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val repo = repository()
        repo.submit(context)
        server.takeRequest(2, TimeUnit.SECONDS)

        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))
        val results = awaitAll(async { repo.retryPending(context) }, async { repo.retryPending(context) })
        val acknowledged = results.filterIsInstance<DriverAcceptResult.Acknowledged>()
        assertEquals(2, acknowledged.size)
        assertEquals(1, acknowledged.map { it.attempt.operationId }.distinct().size)
        assertEquals(2, server.requestCount) // Original dispatch + exactly one retry dispatch.
        assertEquals(2, repo.dispatchCount.value)
    }

    @Test fun r05_13_logoutDuringRetryFencesTheLateResponseAndRetainsHistory() = runTest {
        val pending = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(pending)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                currentSession = null
                return MockResponse().setBody("""{"outcome":"Applied","version":9}""")
            }
        }
        val repo = repository()
        assertEquals(DriverAcceptResult.SessionChanged, repo.retryPending(context))
        assertEquals(pending, store.read())
        assertEquals(1, server.requestCount)
    }

    @Test fun r05_14_corruptLedgerFailsClosedWithoutDispatch() = runTest {
        preferences.edit { it[stringPreferencesKey("pending_accept")] = "{not-json" }
        val repo = repository()
        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))
        assertEquals(DriverAcceptResult.LedgerUnavailable, repo.submit(context))
        assertEquals(DriverAcceptResult.LedgerUnavailable, repo.retryPending(context))
        assertEquals(DriverAcceptResult.LedgerUnavailable, repo.reconcile())
        assertEquals(0, server.requestCount)
        assertEquals(0, repo.dispatchCount.value)
    }

    @Test fun r05_15_boundedLedgerRetentionAndExactClear() = runTest {
        val retained = (0 until DriverAcceptAttemptStore.MAX_RETAINED_ATTEMPTS).map { index ->
            DriverAcceptAttempt(
                UUID.randomUUID().toString(),
                context.copy(
                    tripId = UUID.randomUUID().toString(),
                    reservationId = UUID.randomUUID().toString(),
                    matchingRound = index,
                    correlationId = "capacity-$index"
                )
            )
        }
        retained.forEach { store.write(it) }
        assertEquals(DriverAcceptAttemptStore.MAX_RETAINED_ATTEMPTS, store.readAll().size)
        val rejected = runCatching {
            store.write(DriverAcceptAttempt(UUID.randomUUID().toString(), context))
        }.exceptionOrNull()
        assertTrue(rejected is IllegalStateException)
        assertEquals(DriverAcceptAttemptStore.MAX_RETAINED_ATTEMPTS, store.readAll().size)

        store.clear(retained[3])
        assertEquals(DriverAcceptAttemptStore.MAX_RETAINED_ATTEMPTS - 1, store.readAll().size)
        assertFalse(store.readAll().contains(retained[3]))
        assertTrue(store.readAll().contains(retained[2]))

        // Refill to capacity, then the command layer fails closed instead of evicting identity.
        store.write(
            DriverAcceptAttempt(
                UUID.randomUUID().toString(),
                context.copy(
                    tripId = UUID.randomUUID().toString(),
                    reservationId = UUID.randomUUID().toString(),
                    matchingRound = 99,
                    correlationId = "refill-capacity"
                )
            )
        )
        assertEquals(DriverAcceptAttemptStore.MAX_RETAINED_ATTEMPTS, store.readAll().size)
        val repo = repository()
        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))
        assertEquals(DriverAcceptResult.LedgerUnavailable, repo.submit(context))
        assertEquals(0, server.requestCount)
    }

    @Test fun r05_16_cancellationWithUnknownServerOutcomeRetainsIdentityForExplicitRetry() = runTest {
        val persisted = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(persisted)
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val repo = repository(readTimeoutSeconds = 30)
        val call = launch { repo.retryPending(context) }
        awaitRequestCount(1)
        call.cancelAndJoin()

        assertEquals(1, repo.dispatchCount.value)
        assertEquals(persisted, store.read())

        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))
        val acknowledged = repo.retryPending(context) as DriverAcceptResult.Acknowledged
        assertEquals(persisted.operationId, acknowledged.attempt.operationId)
        assertEquals(2, repo.dispatchCount.value)
    }

    private suspend fun awaitRequestCount(expected: Int) {
        withContext(Dispatchers.IO) {
            val deadline = System.currentTimeMillis() + 10_000
            while (server.requestCount < expected && System.currentTimeMillis() < deadline) {
                Thread.sleep(10)
            }
        }
        assertTrue("Expected at least $expected server requests", server.requestCount >= expected)
    }

    private companion object {
        fun tripSnapshot(context: DriverAcceptContext) = TripSnapshot(
            context.tripId, "DRIVER_RESERVED", 40, GeoPoint(0.0, 0.0),
            GeoPoint(0.0, 0.0), 100, "VND", context.matchingRound,
            context.session.driverId, context.reservationId, false, "now", "now"
        )
    }
}
