package dev.ridehailing.mobile.data.driver

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Real-HTTP lifecycle generation proofs for the Driver repository
 * (W7-RR-01 A7–A8). Nothing under test is mocked: production
 * [HttpClientFactory]/Retrofit stack, [RealDriverRepository], and a real
 * file-backed [DriverLifecycleSessionStore]; only the backend responses are
 * scripted, mirroring `DriverEndpoints.cs` envelopes verbatim.
 */
class RealDriverRepositoryLifecycleGenerationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dataStoreScopes = mutableListOf<CoroutineScope>()
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        dataStoreScopes.forEach { it.cancel() }
        dataStoreScopes.clear()
    }

    private fun lifecycleStore(): DriverLifecycleSessionStore {
        val scope = CoroutineScope(Dispatchers.IO + Job())
        dataStoreScopes.add(scope)
        val file = File(tempFolder.newFolder(), "lifecycle_${System.nanoTime()}.preferences_pb")
        return DriverLifecycleSessionStore(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
        )
    }

    private fun repository(store: DriverLifecycleSessionStore): RealDriverRepository {
        val config = TransportConfig(
            gatewayBaseUrl = server.url("/").toString(),
            isDebug = false,
            connectTimeoutSeconds = 5,
            readTimeoutSeconds = 5,
            writeTimeoutSeconds = 5
        )
        val client = HttpClientFactory.createOkHttpClient(config)
        val retrofit = HttpClientFactory.createRetrofit(config, client)
        return RealDriverRepository(retrofit.create(DriverApiService::class.java), null, store)
    }

    private fun stateBody(
        driverId: String,
        status: String,
        version: Int
    ): String = """
        {
          "driverId": "$driverId",
          "status": "$status",
          "version": $version,
          "currentTripId": null,
          "currentReservationId": null
        }
    """.trimIndent()

    private fun sessionOf(body: String): String {
        val key = "\"deviceSessionId\":\""
        val start = body.indexOf(key) + key.length
        return body.substring(start, body.indexOf('"', start))
    }

    /** A7: an account switch sends the newly bound driver session and restarts the sequence. */
    @Test
    fun `A7 account switch sends the newly bound driver session and restarts sequence`() = runTest {
        val store = lifecycleStore()
        val repository = repository(store)
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(stateBody("driver-1", "AVAILABLE", 1))
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(stateBody("driver-1", "OFFLINE", 2))
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(stateBody("driver-2", "AVAILABLE", 3))
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(stateBody("driver-2", "OFFLINE", 4))
        )

        assertTrue(repository.goOffline().isSuccess)
        assertTrue(repository.goOffline().isSuccess)

        val stateA = server.takeRequest()
        val offlineA = server.takeRequest()
        val stateB = server.takeRequest()
        val offlineB = server.takeRequest()

        assertEquals("/driver/state", stateA.path)
        assertEquals("/driver/go-offline", offlineA.path)
        assertEquals("/driver/state", stateB.path)
        assertEquals("/driver/go-offline", offlineB.path)

        val bodyA = offlineA.body.readUtf8()
        val bodyB = offlineB.body.readUtf8()
        val sessionA = sessionOf(bodyA)
        val sessionB = sessionOf(bodyB)

        // The pre-switch command carries session A at its own sequence…
        assertTrue(sessionA.isNotBlank())
        assertTrue(bodyA.contains("\"sequenceNo\":0"))
        // …and the post-switch command must carry a fresh bound session, not
        // A's: the store rebound under a new durable generation, and each
        // account command starts its own session at sequence 0.
        assertNotEquals(sessionA, sessionB)
        assertTrue(bodyB.contains("\"sequenceNo\":0"))

        val snapshot = store.snapshot()
        assertEquals("driver-2", snapshot!!.driverId)
        assertEquals(2L, snapshot.generation)
        assertEquals(sessionB, snapshot.sessionId)
        assertEquals(1L, snapshot.nextSequence)
    }

    /** A8: after logout invalidation, a resumed offline command cannot reuse the pre-logout session. */
    @Test
    fun `A8 logout invalidation forces a fresh session for resumed offline command`() = runTest {
        val store = lifecycleStore()
        val repository = repository(store)
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(stateBody("driver-1", "AVAILABLE", 1))
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(stateBody("driver-1", "OFFLINE", 2))
        )

        assertTrue(repository.goOffline().isSuccess)
        server.takeRequest()
        val firstOffline = server.takeRequest()
        val firstBody = firstOffline.body.readUtf8()
        val firstSession = sessionOf(firstBody)
        // The observer's command was minted for the pre-logout session at sequence 0.
        assertTrue(firstBody.contains("\"sequenceNo\":0"))

        // Production logout hook clears the session and invalidates local
        // recovery identity (docs/00 §524). Any offline command sent after it
        // must rebind from the server-reported authority, minting a fresh
        // session under an advanced durable generation — it must not resume
        // the pre-logout session, and it must not skip the state fetch.
        store.invalidate()
        val generationAfterLogout = store.currentGeneration()
        assertEquals(2L, generationAfterLogout)

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(stateBody("driver-1", "AVAILABLE", 3))
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(stateBody("driver-1", "OFFLINE", 4))
        )
        assertTrue(repository.goOffline().isSuccess)
        val stateBefore = server.takeRequest()
        val resumedOffline = server.takeRequest()
        assertEquals("/driver/state", stateBefore.path)
        assertEquals("/driver/go-offline", resumedOffline.path)

        val resumedBody = resumedOffline.body.readUtf8()
        val secondSession = sessionOf(resumedBody)
        assertNotEquals(firstSession, secondSession)
        assertTrue(resumedBody.contains("\"sequenceNo\":0"))

        val snapshot = store.snapshot()
        assertEquals("driver-1", snapshot!!.driverId)
        assertEquals(3L, snapshot.generation)
        assertEquals(1L, snapshot.nextSequence)
        // The pre-logout session continues to exist only as a stale identity:
        // the durable store's current session is the post-logout one.
        assertNotEquals(firstSession, snapshot.sessionId)
    }
}
