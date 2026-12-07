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
    // A credential resolution is two network round trips on the production link (measured
    // 2.06 s), so the command must resolve exactly once and fence on durable grant state.
    private var authorizationCalls = 0
    private var forcedRevalidate: Boolean? = null
    private val authority = object : DriverAcceptAuthority {
        override suspend fun authorization(session: DriverAcceptSession): String? {
            authorizationCalls += 1
            return if (session == currentSession) "Bearer contract-fixture" else null
        }
        override suspend fun currentAuthorization() = currentSession?.let { "Bearer contract-fixture" }
        override suspend fun revalidate(session: DriverAcceptSession): Boolean =
            forcedRevalidate ?: (session == currentSession)
    }
    private var driver = DriverState(session.driverId, DriverStatus.RESERVED, 8, context.tripId, context.reservationId, session.epoch)
    private var trip: TripSnapshot? = TripSnapshot(context.tripId, "DRIVER_RESERVED", 40, GeoPoint(0.0, 0.0),
        GeoPoint(0.0, 0.0), 100, "VND", 4, session.driverId, context.reservationId, false, "now", "now")
    // Round-trip instrumentation: acceptance cost is measured in canonical reads and
    // ledger reads, which are the only client-side work the command path controls.
    private var driverReads = 0
    private var tripReads = 0
    private var ledgerReads = 0
    private val drivers = object : DriverRepository by FixtureDriverRepository() {
        override suspend fun getDriverState(): Result<DriverState> {
            driverReads += 1
            return Result.success(driver)
        }
    }
    private val trips = object : TripRepository by FixtureTripRepository() {
        override suspend fun getDriverTripById(tripId: String): Result<TripSnapshot?> {
            tripReads += 1
            return Result.success(trip)
        }
    }
    private val file by lazy { File(temp.root, "accept.preferences_pb") }
    private val store by lazy { DataStoreDriverAcceptAttemptStore(PreferenceDataStoreFactory.create(
        storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer, producePath = { file.absolutePath.toPath() }), scope = scope)) }
    private fun repository(attemptStore: DriverAcceptAttemptStore = store): RealDriverAcceptCommands {
        val config = TransportConfig(gatewayBaseUrl = server.url("/").toString(), isDebug = false,
            connectTimeoutSeconds = 1, readTimeoutSeconds = 1, writeTimeoutSeconds = 1)
        val client = HttpClientFactory.createOkHttpClient(config).newBuilder().retryOnConnectionFailure(false).build()
        return RealDriverAcceptCommands(HttpClientFactory.createRetrofit(config, client).create(DriverApiService::class.java),
            authority, attemptStore, drivers, trips)
    }

    private fun countingRepository(): RealDriverAcceptCommands {
        val counting = object : DriverAcceptAttemptStore by store {
            override suspend fun readAll(): List<DriverAcceptAttempt> {
                ledgerReads += 1
                return store.readAll()
            }
        }
        return repository(counting)
    }
    @After fun close() { scope.cancel(); server.shutdown() }

    private fun staleAttempt(staleSession: DriverAcceptSession, index: Int) = DriverAcceptAttempt(
        UUID.randomUUID().toString(),
        DriverAcceptContext(UUID.randomUUID().toString(), UUID.randomUUID().toString(), 4, 8,
            "stale-$index", staleSession))

    private fun status(attempt: DriverAcceptAttempt, outcome: String, echo: DriverAcceptContext = attempt.context) =
        buildJsonObject {
            put("operationId", attempt.operationId)
            put("outcome", outcome)
            put("tripId", echo.tripId)
            put("reservationId", echo.reservationId)
            put("matchingRound", echo.matchingRound)
            put("expectedVersion", echo.driverVersion)
            put("correlationId", echo.correlationId)
            put("version", 9)
        }

    private fun resultsBody(items: List<JsonObject>) = buildJsonObject {
        put("results", buildJsonArray { items.forEach { add(it) } })
    }.toString()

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
        // A fresh submit for an already-committed reservation cannot produce a second
        // acceptance: the server refuses it (:42 one Accept per reservation, and :36 the
        // stale expectedVersion). The refusal is now proven at the authoritative layer.
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"outcome":"Conflict","version":null}"""))
        assertEquals(DriverAcceptResult.Conflict, relaunched.submit(context))
        assertEquals(2, server.requestCount)
        assertNull(store.read())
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

    @Test fun staleContextIsRefusedByTheAuthoritativeServerInOnePost() = runTest {
        // The command no longer pre-reads Driver/Trip before dispatch. Every field those
        // reads compared is re-checked by the server inside the accept transaction
        // (AcceptDriverTripService.cs:31 epoch/session, :35 status+trip, :36 reservation+version,
        // :38-40 reservation history + round, :47 server-owned expiry). A stale context
        // therefore costs exactly ONE authoritative POST and is refused there.
        repeat(4) {
            server.enqueue(MockResponse().setResponseCode(409).setBody("""{"outcome":"Conflict","version":null}"""))
        }
        val repo = countingRepository()
        for (bad in listOf(context.copy(driverVersion = 7), context.copy(reservationId = UUID.randomUUID().toString()),
            context.copy(matchingRound = 5), context.copy(tripId = UUID.randomUUID().toString()))) {
            assertEquals(DriverAcceptResult.Conflict, repo.submit(bad))
        }
        assertEquals("each stale intent must spend exactly one POST", 4, server.requestCount)
        assertEquals("a pre-dispatch canonical read must not happen", 0, driverReads)
        assertEquals("a pre-dispatch canonical read must not happen", 0, tripReads)
        assertNull("a server refusal must not retain a blocking ledger row", store.read())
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

    @Test fun crashBeforeDispatchRequiresExplicitIdenticalRetry() = runTest {
        val attempt = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(attempt) // A process died after durable persistence and before its first network call.
        val relaunched = repository()
        assertEquals(DriverAcceptResult.Unknown(attempt), relaunched.reconcile())
        assertEquals(DriverAcceptResult.Unknown(attempt), relaunched.submit(context))
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))
        val result = relaunched.retryPending(context) as DriverAcceptResult.Acknowledged
        assertEquals(attempt, result.attempt)
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals(attempt.operationId, body.getValue("operationId").jsonPrimitive.content)
        assertEquals(context.driverVersion, body.getValue("expectedVersion").jsonPrimitive.int)
        assertEquals(1, relaunched.dispatchCount.value)
    }

    @Test fun explicitRetryKeepsIdentityAndDoesNotTreatReplayAsTripConfirmation() = runTest {
        val attempt = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(attempt)
        server.enqueue(MockResponse().setBody("""{"outcome":"Replay","version":9}"""))
        val repo = repository()
        val acknowledged = repo.retryPending(context) as DriverAcceptResult.Acknowledged
        assertTrue(acknowledged.replay)
        assertEquals(attempt, acknowledged.attempt)
        assertEquals(DriverAcceptResult.Unknown(attempt), repo.reconcile())
        assertEquals(attempt, store.read())
    }

    @Test fun queuedConcurrentRetryCallersDispatchOnlyOnce() = runTest {
        val attempt = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(attempt)
        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))
        val repo = repository()
        val results = awaitAll(async { repo.retryPending(context) }, async { repo.retryPending(context) })
        assertEquals(1, results.count { it is DriverAcceptResult.Acknowledged })
        assertEquals(1, results.count { it is DriverAcceptResult.Unknown })
        assertEquals(1, server.requestCount)
        assertEquals(1, repo.dispatchCount.value)
    }

    @Test fun oldSessionUncertaintyDoesNotBlockUnrelatedReservation() = runTest {
        val old = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(old)
        val newSession = session.copy(sessionId = UUID.randomUUID().toString(), generation = 4)
        val newContext = context.copy(tripId = UUID.randomUUID().toString(),
            reservationId = UUID.randomUUID().toString(), session = newSession)
        currentSession = newSession
        driver = driver.copy(currentTripId = newContext.tripId, currentReservationId = newContext.reservationId)
        trip = trip!!.copy(tripId = newContext.tripId, reservationId = newContext.reservationId)
        server.enqueue(MockResponse().setBody(resultsBody(listOf(status(old, "NotOwned")))))
        assertEquals(DriverAcceptResult.NoPendingOperation, repository().reconcileFor(newContext))
        server.enqueue(MockResponse().setBody(resultsBody(listOf(status(old, "NotOwned")))))
        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))
        val result = repository().submit(newContext)
        assertTrue(result is DriverAcceptResult.Acknowledged)
        assertEquals(2, store.readAll().size)
        assertTrue(store.readAll().contains(old))
        assertEquals(3, server.requestCount)
        assertEquals(DriverAcceptResult.SessionChanged, repository().retryPending(context))
        assertEquals(3, server.requestCount)
    }

    @Test fun fullStaleLedgerRetiredByNotFoundAdmitsUnrelatedSubmit() = runTest {
        val stale = List(DriverAcceptAttemptStore.CAPACITY) { staleAttempt(session, it) }
        stale.forEach { store.write(it) }
        val newSession = session.copy(sessionId = UUID.randomUUID().toString(), generation = 4)
        currentSession = newSession
        val newContext = context.copy(tripId = UUID.randomUUID().toString(),
            reservationId = UUID.randomUUID().toString(), session = newSession)
        driver = driver.copy(currentTripId = newContext.tripId, currentReservationId = newContext.reservationId)
        trip = trip!!.copy(tripId = newContext.tripId, reservationId = newContext.reservationId)
        server.enqueue(MockResponse().setBody(resultsBody(stale.map { status(it, "NotFound") })))
        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))

        val result = repository().submit(newContext)

        assertTrue(result is DriverAcceptResult.Acknowledged)
        val query = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("POST", query.method)
        assertEquals("/driver/runtime-operations/query", query.path)
        assertEquals("Bearer contract-fixture", query.getHeader("Authorization"))
        val ids = Json.parseToJsonElement(query.body.readUtf8()).jsonObject
            .getValue("operationIds").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(stale.map { it.operationId }.toSet(), ids.toSet())
        assertEquals(1, store.readAll().size)
        assertEquals(newContext, store.read()!!.context)
    }

    @Test fun fullStaleLedgerRetainedByNotOwnedStaysClosed() = runTest {
        val stale = List(DriverAcceptAttemptStore.CAPACITY) { staleAttempt(session, it) }
        stale.forEach { store.write(it) }
        currentSession = session.copy(sessionId = UUID.randomUUID().toString(), generation = 4)
        server.enqueue(MockResponse().setBody(resultsBody(stale.map { status(it, "NotOwned") })))

        val result = repository().submit(context.copy(tripId = UUID.randomUUID().toString(),
            reservationId = UUID.randomUUID().toString(), session = currentSession!!))

        assertEquals(DriverAcceptResult.ContextUnavailable, result)
        assertEquals(DriverAcceptAttemptStore.CAPACITY, store.readAll().size)
        assertEquals(1, server.requestCount)
        assertTrue(store.readAll().containsAll(stale))
    }

    @Test fun committedEchoOfStaleAttemptIsRetired() = runTest {
        val stale = staleAttempt(session, 0)
        store.write(stale)
        currentSession = session.copy(sessionId = UUID.randomUUID().toString(), generation = 4)
        server.enqueue(MockResponse().setBody(resultsBody(listOf(status(stale, "Committed")))))

        assertEquals(DriverAcceptResult.NoPendingOperation, repository().reconcile())

        assertTrue(store.readAll().isEmpty())
        assertEquals(1, server.requestCount)
    }

    @Test fun committedEchoWithMismatchedFieldsRetainsStaleAttempt() = runTest {
        val stale = staleAttempt(session, 0)
        store.write(stale)
        currentSession = session.copy(sessionId = UUID.randomUUID().toString(), generation = 4)
        for (echo in listOf(stale.context.copy(correlationId = "other-flow"),
            stale.context.copy(tripId = UUID.randomUUID().toString()),
            stale.context.copy(reservationId = UUID.randomUUID().toString()),
            stale.context.copy(matchingRound = 5), stale.context.copy(driverVersion = 9))) {
            server.enqueue(MockResponse().setBody(resultsBody(listOf(status(stale, "Committed", echo)))))
            assertEquals(DriverAcceptResult.NoPendingOperation, repository().reconcile())
            assertEquals(listOf(stale), store.readAll())
        }
        assertEquals(5, server.requestCount)
    }

    @Test fun failedRetirementQueryRetainsRecordsAndFullLedgerStaysClosed() = runTest {
        val stale = List(DriverAcceptAttemptStore.CAPACITY) { staleAttempt(session, it) }
        stale.forEach { store.write(it) }
        currentSession = session.copy(sessionId = UUID.randomUUID().toString(), generation = 4)
        val newContext = context.copy(tripId = UUID.randomUUID().toString(),
            reservationId = UUID.randomUUID().toString(), session = currentSession!!)
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"outcome":"DependencyUnavailable"}"""))
        assertEquals(DriverAcceptResult.ContextUnavailable, repository().submit(newContext))
        assertEquals(DriverAcceptAttemptStore.CAPACITY, store.readAll().size)
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        assertEquals(DriverAcceptResult.ContextUnavailable, repository().submit(newContext))
        assertEquals(DriverAcceptAttemptStore.CAPACITY, store.readAll().size)
        assertTrue(store.readAll().containsAll(stale))
        assertEquals(2, server.requestCount)
    }

    @Test fun currentSessionAttemptIsNeverQueriedOrClearedByRetirement() = runTest {
        val newSession = session.copy(sessionId = UUID.randomUUID().toString(), generation = 4)
        val stale = staleAttempt(session, 0)
        val current = DriverAcceptAttempt(UUID.randomUUID().toString(), context.copy(session = newSession))
        store.write(stale)
        store.write(current)
        currentSession = newSession
        server.enqueue(MockResponse().setBody(resultsBody(listOf(status(stale, "NotFound")))))

        assertEquals(DriverAcceptResult.Unknown(current), repository().reconcile())

        assertEquals(listOf(current), store.readAll())
        val query = server.takeRequest(2, TimeUnit.SECONDS)!!
        val ids = Json.parseToJsonElement(query.body.readUtf8()).jsonObject
            .getValue("operationIds").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf(stale.operationId), ids)
        assertEquals(1, server.requestCount)
    }

    @Test fun sameReservationCannotMintNewIdentityAfterSessionReplacement() = runTest {
        val old = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(old)
        val newSession = session.copy(sessionId = UUID.randomUUID().toString(), generation = 4)
        currentSession = newSession
        assertEquals(DriverAcceptResult.Conflict, repository().submit(context.copy(session = newSession)))
        assertEquals(listOf(old), store.readAll())
        assertEquals(0, server.requestCount)
    }

    @Test fun changedCommandCannotUsePendingRetryAndCapacityNeverEvictsUnresolved() = runTest {
        val old = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(old)
        assertEquals(DriverAcceptResult.Conflict, repository().retryPending(context.copy(matchingRound = 5)))
        repeat(31) {
            store.write(DriverAcceptAttempt(UUID.randomUUID().toString(), context.copy(
                tripId = UUID.randomUUID().toString(), reservationId = UUID.randomUUID().toString())))
        }
        assertEquals(32, store.readAll().size)
        assertThrows(IllegalStateException::class.java) {
            runBlocking { store.write(DriverAcceptAttempt(UUID.randomUUID().toString(), context.copy(
                tripId = UUID.randomUUID().toString(), reservationId = UUID.randomUUID().toString()))) }
        }
        assertEquals(32, store.readAll().size)
        assertTrue(store.readAll().contains(old))
    }

    @Test fun malformedOperationIdentityCannotPoisonTheDurableLedger() = runTest {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { store.write(DriverAcceptAttempt("not-a-uuid", context)) }
        }
        assertTrue(store.readAll().isEmpty())
    }

    // ---- Pre-dispatch round-trip budget ------------------------------------------------
    // The measured tap->gateway Accept cost 12.55 s of a 30 s reservation. These tests pin
    // the CLIENT-side work the command path owns, so a future change cannot silently
    // reintroduce a canonical read or a second ledger read before the authoritative POST.

    @Test fun submitSpendsNoCanonicalReadAndOneLedgerReadBeforeDispatch() = runTest {
        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))
        val repo = countingRepository()

        assertTrue(repo.submit(context) is DriverAcceptResult.Acknowledged)

        assertEquals("Accept must not read the Driver row before dispatch", 0, driverReads)
        assertEquals("Accept must not read the Trip row before dispatch", 0, tripReads)
        assertEquals("one ledger read must serve retirement, dedupe and capacity", 1, ledgerReads)
        assertEquals(1, server.requestCount)
        assertEquals(1, repo.dispatchCount.value)
    }

    @Test fun submitResolvesTheGrantExactlyOnce() = runTest {
        // Measured: one credential resolution = 2.06 s (two round trips). Two of them made
        // the accept command ~10 s on device; the fence must not re-resolve.
        server.enqueue(MockResponse().setBody("""{"outcome":"Applied","version":9}"""))
        authorizationCalls = 0
        val repo = countingRepository()

        assertTrue(repo.submit(context) is DriverAcceptResult.Acknowledged)

        assertEquals("one credential resolution per accept command", 1, authorizationCalls)
        assertEquals(1, server.requestCount)
    }

    @Test fun thePreDispatchFenceRefusesARotatedGrantWithoutPosting() = runTest {
        // The credential was resolved, then the grant was retired before dispatch.
        forcedRevalidate = false
        val repo = countingRepository()

        assertEquals(DriverAcceptResult.SessionChanged, repo.submit(context))

        assertEquals("the fence must refuse before any POST", 0, server.requestCount)
        assertEquals(0, repo.dispatchCount.value)
        assertEquals(
            "a refused dispatch keeps its durable row for reconciliation",
            1,
            store.readAll().size
        )
    }

    @Test fun theGrantFenceStillRefusesBeforeAnyDispatchOrRead() = runTest {
        // Removing the canonical pre-flight must not remove the session/epoch fence.
        currentSession = session.copy(generation = 4)
        val repo = countingRepository()

        assertEquals(DriverAcceptResult.SessionChanged, repo.submit(context))

        assertEquals(0, driverReads)
        assertEquals(0, tripReads)
        assertEquals("retirement reads the ledger once, before the grant gate", 1, ledgerReads)
        assertEquals(0, server.requestCount)
        assertEquals(0, repo.dispatchCount.value)
        assertNull(store.read())
    }

    @Test fun retryPendingReadsTheCanonicalPairOnceAndStillReDispatchesExactlyOnce() = runTest {
        val attempt = DriverAcceptAttempt(UUID.randomUUID().toString(), context)
        store.write(attempt)
        server.enqueue(MockResponse().setBody("""{"outcome":"Replay","version":9}"""))
        driverReads = 0
        tripReads = 0
        val repo = countingRepository()

        assertTrue(repo.retryPending(context) is DriverAcceptResult.Acknowledged)

        assertEquals("retry must reuse one Driver read for both decisions", 1, driverReads)
        assertEquals("retry must reuse one Trip read for both decisions", 1, tripReads)
        assertEquals("a retry is still exactly one POST", 1, server.requestCount)
        assertEquals(1, repo.dispatchCount.value)
    }

    @Test fun aTransportFailureRetainsDurableIdentityInsteadOfBeingDropped() = runTest {
        // With no local pre-flight, a failed POST is honestly UNKNOWN rather than a
        // ContextUnavailable that recorded nothing. The durable row is what makes
        // reconciliation possible without ever replaying a duplicate Accept.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        driverReads = 0
        val repo = countingRepository()

        val result = repo.submit(context) as DriverAcceptResult.Unknown

        assertEquals(0, driverReads)
        assertEquals("an unresolved Accept must stay durable", result.attempt, store.read())
        assertEquals(1, server.requestCount)
    }
}
