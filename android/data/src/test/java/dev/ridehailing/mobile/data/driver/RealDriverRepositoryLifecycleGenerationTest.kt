package dev.ridehailing.mobile.data.driver

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import java.io.File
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
}
