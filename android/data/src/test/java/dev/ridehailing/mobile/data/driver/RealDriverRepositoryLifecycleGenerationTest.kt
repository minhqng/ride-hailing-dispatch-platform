package dev.ridehailing.mobile.data.driver

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.domain.driver.DriverStatus
import java.io.File
import java.time.Instant
import java.util.UUID
import okio.Path.Companion.toPath
import okio.FileSystem
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferencesSerializer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.flow
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.domain.error.AppError
import dev.ridehailing.mobile.domain.error.AppErrorException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Real Retrofit/HTTP and file-backed DataStore; responses implement the approved Driver wire contract. */
class RealDriverRepositoryLifecycleGenerationTest {
    @get:Rule val tempFolder = TemporaryFolder()
    private val scopes = mutableListOf<CoroutineScope>()
    private lateinit var server: MockWebServer
    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.shutdown(); scopes.forEach { it.cancel() } }
    private fun store(file: File = File(tempFolder.newFolder(), "grant.preferences_pb")): DriverLifecycleSessionStore {
        val scope = CoroutineScope(Dispatchers.IO + Job())
        scopes.add(scope)
        return DriverLifecycleSessionStore(PreferenceDataStoreFactory.create(
            storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer, producePath = { file.absolutePath.toPath() }),
            scope = scope
        ))
    }
    private fun repository(store: DriverLifecycleSessionStore, source: DriverLocationSource? = null): RealDriverRepository {
        val config = TransportConfig(gatewayBaseUrl = server.url("/").toString(), isDebug = false,
            connectTimeoutSeconds = 5, readTimeoutSeconds = 5, writeTimeoutSeconds = 5)
        val client = HttpClientFactory.createOkHttpClient(config).newBuilder().retryOnConnectionFailure(false).build()
        return RealDriverRepository(HttpClientFactory.createRetrofit(config, client).create(DriverApiService::class.java), source, store)
    }
    private fun state(epoch: Long = 0) =
        """{"driverId":"driver-A","status":"AVAILABLE","version":7,"sessionEpoch":$epoch}"""
    private fun ok(body: String) = MockResponse().setResponseCode(200).setBody(body)
    private fun grant(id: String, session: String, epoch: Long = 1) =
        """{"requestId":"$id","sessionId":"$session","epoch":$epoch}"""

    @Test fun ordinaryCommandsNeverCreateOrRotateMissingGrant() = runTest {
        val store = store()
        server.enqueue(ok(state()))
        val result = repository(store).goOffline()
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("recovery required"))
        assertNull(store.snapshot())
        assertEquals("/driver/state", server.takeRequest().path)
        assertEquals(1, server.requestCount)
    }

    @Test fun explicitRecoveryAdoptsServerGrantRefetchesAndOfflineUsesEpoch() = runTest {
        val store = store()
        val session = UUID.randomUUID().toString()
        var id = ""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/driver/state" -> ok(state(if (id.isEmpty()) 0 else 1))
                request.method == "GET" -> MockResponse().setResponseCode(404)
                request.path == "/driver/session-recoveries" -> {
                    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    id = body.getValue("requestId").jsonPrimitive.content
                    assertEquals("0", body.getValue("expectedEpoch").jsonPrimitive.content)
                    assertEquals("7", body.getValue("expectedVersion").jsonPrimitive.content)
                    assertEquals(id, kotlinx.coroutines.runBlocking { store.pendingRecovery(99, 99, store.currentGeneration()).requestId })
                    ok(grant(id, session))
                }
                request.path == "/driver/go-offline" -> {
                    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    assertEquals(session, body.getValue("deviceSessionId").jsonPrimitive.content)
                    assertEquals("1", body.getValue("sessionEpoch").jsonPrimitive.content)
                    assertEquals("0", body.getValue("sequenceNo").jsonPrimitive.content)
                    ok(state(1).replace("AVAILABLE", "OFFLINE"))
                }
                else -> MockResponse().setResponseCode(500)
            }
        }
        val repository = repository(store)
        assertTrue(repository.recoverSession().isSuccess)
        assertEquals(session, store.snapshot()!!.sessionId)
        assertEquals(1L, store.snapshot()!!.epoch)
        assertTrue(repository.goOffline().isSuccess)
        assertEquals(6, server.requestCount)
    }

    @Test fun lostRecoveryResponseLooksUpSameOperationWithoutRotatingAgain() = runTest {
        val store = store()
        val session = UUID.randomUUID().toString()
        var operation: String? = null
        var posts = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/driver/state" -> ok(state(if (operation == null) 0 else 1))
                request.method == "GET" -> operation?.let { ok(grant(it, session)) }
                    ?: MockResponse().setResponseCode(404)
                else -> {
                    posts++
                    operation = Json.parseToJsonElement(request.body.readUtf8()).jsonObject.getValue("requestId").jsonPrimitive.content
                    MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                }
            }
        }
        assertTrue(repository(store).recoverSession().isSuccess)
        assertEquals(1, posts)
        assertEquals(session, store.snapshot()!!.sessionId)
        val requests = (1..server.requestCount).map { server.takeRequest() }
        assertEquals(2, requests.count { it.path == "/driver/session-recoveries/$operation" })
    }

    @Test fun uncertainRecoveryRetriesSamePersistedOperationAfterRepositoryRestart() = runTest {
        val store = store()
        val session = UUID.randomUUID().toString()
        var operation: String? = null
        var confirmed = false
        var posts = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/driver/state" -> ok(state(if (operation == null) 0 else 1))
                request.method == "GET" -> if (operation == null) MockResponse().setResponseCode(404)
                    else if (confirmed) {
                        assertEquals("/driver/session-recoveries/$operation", request.path)
                        ok(grant(operation!!, session))
                    } else MockResponse().setResponseCode(503)
                else -> {
                    posts++
                    operation = Json.parseToJsonElement(request.body.readUtf8()).jsonObject.getValue("requestId").jsonPrimitive.content
                    MockResponse().setResponseCode(503)
                }
            }
        }
        val uncertain = repository(store).recoverSession()
        assertTrue((uncertain.exceptionOrNull() as AppErrorException).error is AppError.UnknownOutcome)
        assertNull(store.snapshot())
        confirmed = true
        assertTrue(repository(store).recoverSession().isSuccess)
        assertEquals(1, posts)
        assertEquals(session, store.snapshot()!!.sessionId)
    }

    @Test fun onlineUsesThePersistedServerEpochWithTheAuthorizingSample() = runTest {
        val store = store()
        val bound = store.bindAuthenticatedDriver("driver-A")
        val pending = store.pendingRecovery(2, 7, bound)
        val session = UUID.randomUUID().toString()
        val generation = store.adoptGrant(pending.requestId, session, 3, bound)
        val source = object : DriverLocationSource {
            override fun updates(config: LocationCaptureConfig) = flow {
                val identity = store.nextCommandIdentity(generation)
                emit(LocationSample("sample", identity.sessionId, identity.sequenceNo, 10.7, 106.6,
                    System.currentTimeMillis(), sessionEpoch = identity.epoch))
            }
        }
        server.enqueue(ok(state(3).replace("AVAILABLE", "OFFLINE")))
        server.enqueue(ok(state(3)))
        // The location flow allocates through real disk IO; its production timeout uses real time.
        val result = withContext(Dispatchers.Default) { repository(store, source).goOnline() }
        assertTrue("Expected online grant acceptance, got ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals("/driver/state", server.takeRequest().path)
        val request = server.takeRequest()
        assertEquals("/driver/go-online", request.path)
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        assertEquals(session, body.getValue("deviceSessionId").jsonPrimitive.content)
        assertEquals("3", body.getValue("sessionEpoch").jsonPrimitive.content)
        assertEquals("0", body.getValue("sequenceNo").jsonPrimitive.content)
        assertEquals(3L, store.snapshot()!!.epoch)
    }

    @Test fun adoptedGrantSurvivesFailedFinalRefetchAndRetryDoesNotRotate() = runTest {
        val store = store()
        val session = UUID.randomUUID().toString()
        var stateReads = 0
        var posts = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/driver/state" -> {
                    stateReads++
                    when (stateReads) {
                        1 -> ok(state())
                        2 -> MockResponse().setResponseCode(503)
                        else -> ok(state(1))
                    }
                }
                request.method == "GET" -> MockResponse().setResponseCode(404)
                else -> {
                    posts++
                    val id = Json.parseToJsonElement(request.body.readUtf8()).jsonObject.getValue("requestId").jsonPrimitive.content
                    ok(grant(id, session))
                }
            }
        }
        assertTrue(repository(store).recoverSession().isFailure)
        val adopted = requireNotNull(store.snapshot())
        assertEquals(session, adopted.sessionId)
        assertTrue(repository(store).recoverSession().isSuccess)
        assertEquals(adopted, store.snapshot())
        assertEquals(1, posts)
        assertEquals(5, server.requestCount)
    }

    @Test fun existingGrantDoesNotHideAnUnresolvedRecoveryOperation() = runTest {
        val store = store()
        val bound = store.bindAuthenticatedDriver("driver-A")
        val first = store.pendingRecovery(0, 7, bound)
        val generation = store.adoptGrant(first.requestId, UUID.randomUUID().toString(), 1, bound)
        val pending = store.pendingRecovery(1, 7, generation)
        val replacement = UUID.randomUUID().toString()
        var posts = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/driver/state" -> ok(state(if (posts == 0) 1 else 2))
                request.method == "GET" -> {
                    assertEquals("/driver/session-recoveries/${pending.requestId}", request.path)
                    MockResponse().setResponseCode(404)
                }
                else -> {
                    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    assertEquals(pending.requestId, body.getValue("requestId").jsonPrimitive.content)
                    assertEquals("1", body.getValue("expectedEpoch").jsonPrimitive.content)
                    posts++
                    ok(grant(pending.requestId, replacement, 2))
                }
            }
        }
        assertTrue(repository(store).recoverSession().isSuccess)
        assertEquals(1, posts)
        assertEquals(replacement, store.snapshot()!!.sessionId)
    }

    @Test fun staleStateResponseAfterLogoutCannotRebindOrPost() = runTest {
        val store = store()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                entered.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                return ok(state())
            }
        }
        try {
            val result = async(Dispatchers.Default) { repository(store).goOffline() }
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            store.invalidate()
            release.countDown()
            assertTrue(result.await().isFailure)
            assertNull(store.snapshot())
            assertEquals(1L, store.currentGeneration())
            assertEquals(1, server.requestCount)
        } finally { release.countDown() }
    }

    @Test fun staleGrantResponseAfterLogoutIsNotAdopted() = runTest {
        val store = store()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/driver/state" -> ok(state())
                request.method == "GET" -> MockResponse().setResponseCode(404)
                else -> {
                    val id = Json.parseToJsonElement(request.body.readUtf8()).jsonObject.getValue("requestId").jsonPrimitive.content
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    ok(grant(id, UUID.randomUUID().toString()))
                }
            }
        }
        try {
            val result = async(Dispatchers.Default) { repository(store).recoverSession() }
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            store.invalidate()
            release.countDown()
            assertTrue(result.await().isFailure)
            assertNull(store.snapshot())
            assertEquals(3, server.requestCount)
        } finally { release.countDown() }
    }

    @Test fun lookupRetiredGrantNeverAdoptsAndAuthenticationFailureNeverDispatchesRecovery() = runTest {
        val store = store()
        server.enqueue(ok(state(2)))
        server.enqueue(MockResponse().setResponseCode(409).setBody("""{"code":"SESSION_RETIRED"}"""))
        assertTrue(repository(store).recoverSession().isFailure)
        assertNull(store.snapshot())
        assertEquals(2, server.requestCount)
        server.enqueue(MockResponse().setResponseCode(401))
        assertTrue(repository(store).recoverSession().isFailure)
        assertEquals(3, server.requestCount)
    }

    @Test fun returningAccountReconcilesCommittedOperationWithoutAnotherRotation() = runTest {
        val store = store()
        val a = store.bindAuthenticatedDriver("driver-A")
        val committed = store.pendingRecovery(1, 7, a)
        store.invalidate()
        val b = store.bindAuthenticatedDriver("driver-B", store.currentGeneration())
        assertNull(store.pendingRecoveryOrNull(b))
        store.pendingRecovery(8, 10, b)
        store.invalidate()
        val session = UUID.randomUUID().toString()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/driver/state" -> ok(state(2))
                "/driver/session-recoveries/${committed.requestId}" -> ok(grant(committed.requestId, session, 2))
                else -> MockResponse().setResponseCode(500)
            }
        }
        assertTrue(repository(store).recoverSession().isSuccess)
        assertEquals(3, server.requestCount)
        repeat(3) { assertEquals("GET", server.takeRequest().method) }
        assertEquals(session, store.snapshot()!!.sessionId)
        assertEquals(2L, store.snapshot()!!.epoch)
    }

    @Test fun reconstructedRepositoryBindsPersistedGrantFromOrdinaryReadWithoutRecovery() = runTest {
        val file = File(tempFolder.newFolder(), "grant.preferences_pb")
        val original = store(file)
        val initial = original.bindAuthenticatedDriver("driver-A")
        val operation = original.pendingRecovery(2, 6, initial)
        val session = UUID.randomUUID().toString()
        val generation = original.adoptGrant(operation.requestId, session, 3, initial)
        original.nextCommandIdentity(generation)
        val scope = scopes.last()
        scope.cancel()
        scope.coroutineContext[Job]!!.join()
        val restarted = store(file)
        assertTrue(runCatching { restarted.nextCommandIdentity(generation) }.isFailure)
        server.enqueue(ok(state(3)))
        assertTrue(repository(restarted).getDriverState().isSuccess)
        val next = restarted.nextCommandIdentity(generation)
        assertEquals(session, next.sessionId)
        assertEquals(3L, next.epoch)
        assertEquals(1L, next.sequenceNo)
        assertEquals(1, server.requestCount)
        assertEquals("/driver/state", server.takeRequest().path)
    }

    // --- D1: durable pending GoOffline identity terminalization ---

    private data class CommandWire(
        val sessionId: String,
        val sequenceNo: Long,
        val messageId: String,
        val epoch: Long
    )

    private fun commandWire(request: RecordedRequest): CommandWire {
        val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
        return CommandWire(
            sessionId = body.getValue("deviceSessionId").jsonPrimitive.content,
            sequenceNo = body.getValue("sequenceNo").jsonPrimitive.content.toLong(),
            messageId = body.getValue("messageId").jsonPrimitive.content,
            epoch = body.getValue("sessionEpoch").jsonPrimitive.content.toLong()
        )
    }

    private fun statusBody(status: String, version: Int = 7, epoch: Long = 1) =
        """{"driverId":"driver-A","status":"$status","version":$version,"sessionEpoch":$epoch}"""

    private fun staleCommand(reason: String) =
        MockResponse().setResponseCode(409).setBody("""{"code":"STALE_COMMAND","message":"$reason"}""")

    private suspend fun grant(
        store: DriverLifecycleSessionStore,
        driver: String = "driver-A",
        epoch: Long = 1
    ): Long {
        val bound = store.bindAuthenticatedDriver(driver)
        val operation = store.pendingRecovery(epoch - 1, 0, bound)
        return store.adoptGrant(operation.requestId, UUID.randomUUID().toString(), epoch, bound)
    }

    @Test fun acknowledgedNewerGoOnlineTerminalizesLostOfflineAndNextOfflineUsesNewerIdentity() = runTest {
        val store = store()
        val generation = grant(store)
        val session = requireNotNull(store.snapshot()).sessionId
        var status = "AVAILABLE"
        var lifecycleFence: Long? = null
        val offline = mutableListOf<CommandWire>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/driver/state" -> ok(statusBody(status))
                "/driver/go-offline" -> {
                    val body = commandWire(request)
                    offline += body
                    if (body.sequenceNo <= (lifecycleFence ?: -1L)) {
                        staleCommand("lifecycle-command-stale")
                    } else {
                        // The first request commits durably, then its response is lost.
                        lifecycleFence = body.sequenceNo
                        status = "OFFLINE"
                        if (offline.size == 1) {
                            MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                        } else {
                            ok(statusBody("OFFLINE", version = 8))
                        }
                    }
                }
                "/driver/go-online" -> {
                    val body = commandWire(request)
                    if (body.sequenceNo > (lifecycleFence ?: -1L) && body.sessionId == session) {
                        lifecycleFence = body.sequenceNo
                        status = "AVAILABLE"
                        ok(statusBody("AVAILABLE", version = 9))
                    } else {
                        staleCommand("same-session-sequence-not-new")
                    }
                }
                else -> MockResponse().setResponseCode(500)
            }
        }

        val repository = repository(store)
        assertTrue(repository.goOffline().isFailure)
        assertEquals(1, offline.size)
        val pending = offline.single()
        assertEquals(0L, pending.sequenceNo)

        // A canonical OFFLINE read is not proof that this command committed.
        val canonical = repository.getDriverState()
        assertTrue(canonical.isSuccess)
        assertEquals(DriverStatus.OFFLINE, canonical.getOrNull()!!.status)
        val stillPending = store.pendingOfflineCommand({ "must-not-mint" }, generation)
        assertEquals(
            "Canonical OFFLINE must not terminalize the unresolved command",
            pending.sequenceNo,
            stillPending.sequenceNo
        )
        assertEquals(pending.messageId, stillPending.messageId)

        // An explicit GoOnline allocates from the same shared monotonic allocator.
        val onlineIdentity = store.nextCommandIdentity(generation)
        assertTrue(onlineIdentity.sequenceNo > pending.sequenceNo)
        val online = repository.goOnline(
            latitude = 10.7,
            longitude = 106.6,
            capturedAt = Instant.now(),
            sequenceNo = onlineIdentity.sequenceNo,
            sessionEpoch = onlineIdentity.epoch,
            deviceSessionId = onlineIdentity.sessionId
        )
        assertTrue("Expected acknowledged GoOnline, got ${online.exceptionOrNull()}", online.isSuccess)

        // The later user intent is a NEW logical operation, not a retry of the lost tuple.
        val next = repository.goOffline()
        assertEquals(2, offline.size)
        val nextCommand = offline[1]
        assertTrue(
            "GoOffline must allocate above the acknowledged GoOnline ${onlineIdentity.sequenceNo} " +
                "and the superseded pending ${pending.sequenceNo}, got ${nextCommand.sequenceNo}",
            nextCommand.sequenceNo > onlineIdentity.sequenceNo && nextCommand.sequenceNo > pending.sequenceNo
        )
        assertNotEquals(
            "A new logical operation must mint a new messageId",
            pending.messageId,
            nextCommand.messageId
        )
        assertTrue("Backend fence must accept the new identity, got ${next.exceptionOrNull()}", next.isSuccess)
    }

    @Test fun definitiveStaleRejectionTerminalizesExactOfflineAndNextIntentClearsLocationHighWater() = runTest {
        val store = store()
        val generation = grant(store)
        var lifecycleFence: Long? = null
        var locationHighWater = -1L
        var committed = false
        val offline = mutableListOf<CommandWire>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/driver/state" -> ok(statusBody(if (committed) "OFFLINE" else "AVAILABLE"))
                "/driver/go-offline" -> {
                    val body = commandWire(request)
                    offline += body
                    if (offline.size == 1) {
                        // The request is lost before the server commits: outcome UNKNOWN.
                        MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                    } else if (body.sequenceNo <= maxOf(lifecycleFence ?: -1L, locationHighWater)) {
                        staleCommand("same-session-sequence-not-new")
                    } else {
                        lifecycleFence = body.sequenceNo
                        committed = true
                        ok(statusBody("OFFLINE", version = 8))
                    }
                }
                else -> MockResponse().setResponseCode(500)
            }
        }

        val repository = repository(store)
        // Unknown outcome: the server did not commit this first attempt.
        assertTrue(repository.goOffline().isFailure)
        assertEquals(1, offline.size)
        val pending = offline.single()

        // A location sample accepted above the pending identity advances the shared
        // allocator and the backend location high-water.
        val locationIdentity = store.nextCommandIdentity(generation)
        assertEquals(pending.sequenceNo + 1, locationIdentity.sequenceNo)
        locationHighWater = locationIdentity.sequenceNo

        // The manual retry of the old logical command is definitively rejected.
        val rejected = repository.goOffline()
        assertTrue(rejected.isFailure)
        assertEquals("Definitive rejection must not replay automatically", 2, offline.size)

        // A later explicit intent must obtain a fresh identity above the location high-water.
        val next = repository.goOffline()
        assertEquals(3, offline.size)
        val nextCommand = offline[2]
        assertTrue(
            "Next GoOffline must exceed the accepted location identity ${locationIdentity.sequenceNo}, " +
                "got ${nextCommand.sequenceNo}",
            nextCommand.sequenceNo > locationIdentity.sequenceNo
        )
        assertNotEquals(pending.messageId, nextCommand.messageId)
        assertTrue("Backend fence must accept the fresh identity, got ${next.exceptionOrNull()}", next.isSuccess)
    }

    @Test fun definitiveStateConflictTerminalizesExactOfflineAndAllowsLaterIntent() = runTest {
        val store = store()
        grant(store)
        var posts = 0
        var status = "AVAILABLE"
        val offline = mutableListOf<CommandWire>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/driver/state" -> ok(statusBody(status))
                "/driver/go-offline" -> {
                    val body = commandWire(request)
                    offline += body
                    when (++posts) {
                        1 -> MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                        2 -> {
                            status = "RESERVED"
                            MockResponse().setResponseCode(409)
                                .setBody(
                                    """{"code":"STATE_CONFLICT","message":"GoOffline is not legal from RESERVED."}"""
                                )
                        }
                        else -> {
                            status = "OFFLINE"
                            ok(statusBody("OFFLINE", version = 8))
                        }
                    }
                }
                else -> MockResponse().setResponseCode(500)
            }
        }

        val repository = repository(store)
        assertTrue(repository.goOffline().isFailure)
        val pending = offline.single()

        // The driver is assigned: the backend definitively rejects this command.
        assertTrue(repository.goOffline().isFailure)
        assertEquals("A definitive 409 must not trigger an automatic retry", 2, offline.size)

        // The assignment ends. A later explicit intent is a new logical operation.
        status = "AVAILABLE"
        val next = repository.goOffline()
        assertEquals(3, offline.size)
        assertTrue(
            "A rejected tuple must not be reused; got ${offline[2].sequenceNo}",
            offline[2].sequenceNo > pending.sequenceNo
        )
        assertNotEquals(pending.messageId, offline[2].messageId)
        assertTrue("Backend fence must accept the fresh identity, got ${next.exceptionOrNull()}", next.isSuccess)
    }

    @Test fun unknownOfflineOutcomePreservesExactIdentityAcrossCanonicalReadAndManualRetry() = runTest {
        val store = store()
        val generation = grant(store)
        var lifecycleFence: Long? = null
        val offline = mutableListOf<CommandWire>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/driver/state" -> ok(statusBody(if (lifecycleFence == null) "AVAILABLE" else "OFFLINE"))
                "/driver/go-offline" -> {
                    val body = commandWire(request)
                    offline += body
                    if (offline.size == 1) {
                        // Transport loss before the server committed: outcome UNKNOWN.
                        MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                    } else if (body.sequenceNo <= (lifecycleFence ?: -1L)) {
                        staleCommand("lifecycle-command-stale")
                    } else {
                        lifecycleFence = body.sequenceNo
                        ok(statusBody("OFFLINE", version = 8))
                    }
                }
                else -> MockResponse().setResponseCode(500)
            }
        }

        val repository = repository(store)
        assertTrue(repository.goOffline().isFailure)
        assertEquals(1, offline.size)
        val pending = offline.single()

        val canonical = repository.getDriverState()
        assertTrue(canonical.isSuccess)
        assertEquals(DriverStatus.AVAILABLE, canonical.getOrNull()!!.status)

        val retry = repository.goOffline()
        assertEquals("UNKNOWN must not trigger an automatic second request", 2, offline.size)
        assertEquals("A retry of the same unresolved operation must reuse its sequence", pending.sequenceNo, offline[1].sequenceNo)
        assertEquals("A retry of the same unresolved operation must reuse its messageId", pending.messageId, offline[1].messageId)
        assertTrue("Exact retry must be accepted, got ${retry.exceptionOrNull()}", retry.isSuccess)
    }

    @Test fun confirmedOfflineClearsExactPendingAndNextIntentAllocatesNewIdentity() = runTest {
        val store = store()
        grant(store)
        var lifecycleFence: Long? = null
        var status = "AVAILABLE"
        val offline = mutableListOf<CommandWire>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/driver/state" -> ok(statusBody(status))
                "/driver/go-offline" -> {
                    val body = commandWire(request)
                    offline += body
                    if (body.sequenceNo <= (lifecycleFence ?: -1L)) {
                        staleCommand("lifecycle-command-stale")
                    } else {
                        lifecycleFence = body.sequenceNo
                        status = "OFFLINE"
                        ok(statusBody("OFFLINE", version = 8))
                    }
                }
                else -> MockResponse().setResponseCode(500)
            }
        }

        val repository = repository(store)
        assertTrue(repository.goOffline().isSuccess)
        assertTrue(repository.goOffline().isSuccess)
        assertEquals(2, offline.size)
        assertEquals(0L, offline[0].sequenceNo)
        assertEquals(1L, offline[1].sequenceNo)
        assertNotEquals(offline[0].messageId, offline[1].messageId)
    }

    @Test fun ambiguous409DoesNotTerminalizeThePendingOfflineIdentity() = runTest {
        val store = store()
        grant(store)
        var posts = 0
        val offline = mutableListOf<CommandWire>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/driver/state" -> ok(statusBody("AVAILABLE"))
                "/driver/go-offline" -> {
                    val body = commandWire(request)
                    offline += body
                    when (++posts) {
                        1 -> MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                        2 -> MockResponse().setResponseCode(409)
                            .setBody("""{"code":"PROXY_CONFLICT","message":"unverified provenance"}""")
                        else -> ok(statusBody("OFFLINE", version = 8))
                    }
                }
                else -> MockResponse().setResponseCode(500)
            }
        }

        val repository = repository(store)
        assertTrue(repository.goOffline().isFailure)
        val pending = offline.single()
        assertTrue(repository.goOffline().isFailure)
        assertEquals("An ambiguous 409 must not trigger an automatic retry", 2, offline.size)

        val retry = repository.goOffline()
        assertEquals(3, offline.size)
        assertEquals("An unverified 409 must keep the exact sequence", pending.sequenceNo, offline[2].sequenceNo)
        assertEquals("An unverified 409 must keep the exact messageId", pending.messageId, offline[2].messageId)
        assertTrue("The exact retry must remain valid, got ${retry.exceptionOrNull()}", retry.isSuccess)
    }

    @Test fun unknownCommit503RetainsTheExactPendingOfflineIdentity() = runTest {
        val store = store()
        grant(store)
        var posts = 0
        val offline = mutableListOf<CommandWire>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/driver/state" -> ok(statusBody("AVAILABLE"))
                "/driver/go-offline" -> {
                    val body = commandWire(request)
                    offline += body
                    when (++posts) {
                        1 -> MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                        2 -> MockResponse().setResponseCode(503)
                            .setBody(
                                """{"code":"UNKNOWN_COMMIT","message":"may have committed",""" +
                                    """"retryDirective":"RECONCILE_EXISTING"}"""
                            )
                        else -> ok(statusBody("OFFLINE", version = 8))
                    }
                }
                else -> MockResponse().setResponseCode(500)
            }
        }

        val repository = repository(store)
        assertTrue(repository.goOffline().isFailure)
        val pending = offline.single()
        val unknown = repository.goOffline()
        assertTrue(unknown.isFailure)
        assertEquals("503 UNKNOWN_COMMIT must not trigger an automatic retry", 2, offline.size)

        val retry = repository.goOffline()
        assertEquals(3, offline.size)
        assertEquals("503 UNKNOWN_COMMIT must keep the exact sequence", pending.sequenceNo, offline[2].sequenceNo)
        assertEquals("503 UNKNOWN_COMMIT must keep the exact messageId", pending.messageId, offline[2].messageId)
        assertTrue("The exact retry must remain valid, got ${retry.exceptionOrNull()}", retry.isSuccess)
    }

    // ---- Explicit takeover vs automatic recovery ---------------------------------------
    // A lifecycle sequence fence written by a previous build is re-based ONLY by a real
    // server recovery (server sets lifecycle_sequence_no = -1). Automatic recovery may
    // short-circuit on a matching epoch; the explicit user action must not, or the Driver
    // is permanently unable to go online with no path forward in the UI.

    @Test fun automaticRecoveryShortCircuitsWhenThePersistedEpochAlreadyMatches() = runTest {
        val store = store()
        val session = UUID.randomUUID().toString()
        val recoveryPosts = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/driver/state" -> ok(state(recoveryPosts.size.toLong()))
                request.method == "GET" -> MockResponse().setResponseCode(404)
                request.path == "/driver/session-recoveries" -> {
                    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    val requestId = body.getValue("requestId").jsonPrimitive.content
                    recoveryPosts.add(requestId)
                    ok(grant(requestId, session, recoveryPosts.size.toLong()))
                }
                else -> MockResponse().setResponseCode(500)
            }
        }
        val repository = repository(store)

        assertTrue(repository.recoverSession().isSuccess)
        assertEquals("the first automatic attempt must perform a real recovery", 1, recoveryPosts.size)
        assertEquals(1L, store.snapshot()!!.epoch)

        // Second automatic attempt: the persisted epoch now equals the server's.
        assertTrue(repository.recoverSession().isSuccess)
        assertEquals(
            "automatic recovery must not rotate again on a matching epoch",
            1,
            recoveryPosts.size
        )
        assertEquals(1L, store.snapshot()!!.epoch)
    }

    @Test fun explicitRecoveryForcesATakeoverWhenThePersistedEpochAlreadyMatches() = runTest {
        val store = store()
        val session = UUID.randomUUID().toString()
        val expectedEpochs = mutableListOf<String>()
        var serverEpoch = 0L
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/driver/state" -> ok(state(serverEpoch))
                request.method == "GET" -> MockResponse().setResponseCode(404)
                request.path == "/driver/session-recoveries" -> {
                    val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
                    expectedEpochs.add(body.getValue("expectedEpoch").jsonPrimitive.content)
                    assertEquals("the CAS expectation must be the live server epoch",
                        serverEpoch.toString(), body.getValue("expectedEpoch").jsonPrimitive.content)
                    assertEquals("7", body.getValue("expectedVersion").jsonPrimitive.content)
                    val requestId = body.getValue("requestId").jsonPrimitive.content
                    serverEpoch += 1
                    ok(grant(requestId, session, serverEpoch))
                }
                else -> MockResponse().setResponseCode(500)
            }
        }
        val repository = repository(store)

        assertTrue(repository.recoverSession().isSuccess)
        assertEquals(listOf("0"), expectedEpochs)
        assertEquals(1L, store.snapshot()!!.epoch)

        // Same persisted epoch as the server: the short-circuit would return here without
        // asking, leaving a previous build's sequence fence in place forever.
        assertEquals(1L, store.snapshot()!!.epoch)
        assertTrue(
            "an explicit takeover must reach the server even on a matching epoch",
            repository.recoverSession(force = true).isSuccess
        )
        assertEquals("the explicit action must issue a second recovery", 2, expectedEpochs.size)
        assertEquals(listOf("0", "1"), expectedEpochs)
        assertEquals("the adopted epoch must advance", 2L, store.snapshot()!!.epoch)
    }

    @Test fun forcingReusesAnUnresolvedOperationInsteadOfCreatingAnother() = runTest {
        // Forcing must never mint a second takeover while an earlier operation is unresolved:
        // pendingRecovery reuses the stored request id, so the same operation is resolved.
        val store = store()
        val session = UUID.randomUUID().toString()
        var posts = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/driver/state" -> ok(state(0))
                request.method == "GET" -> MockResponse().setResponseCode(404)
                request.path == "/driver/session-recoveries" -> {
                    posts += 1
                    MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
                }
                else -> MockResponse().setResponseCode(500)
            }
        }

        // Lost response: the operation stays pending.
        assertTrue(repository(store).recoverSession(force = true).isFailure)
        assertEquals(1, posts)
        val pending = requireNotNull(store.pendingRecoveryOrNull(store.currentGeneration())) {
            "a lost response must keep the operation durable"
        }

        // A second forced attempt resolves the SAME operation instead of creating another.
        var serverEpoch = 0L
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/driver/state" -> ok(state(serverEpoch))
                request.path == "/driver/session-recoveries/${pending.requestId}" -> {
                    serverEpoch = 1
                    ok(grant(pending.requestId, session, 1))
                }
                else -> MockResponse().setResponseCode(500)
            }
        }
        assertTrue(repository(store).recoverSession(force = true).isSuccess)
        assertEquals("forcing must not create a second takeover", 1, posts)
        assertEquals(session, store.snapshot()!!.sessionId)
        assertEquals(1L, store.snapshot()!!.epoch)
    }
}
