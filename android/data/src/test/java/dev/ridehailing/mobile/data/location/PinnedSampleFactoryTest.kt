package dev.ridehailing.mobile.data.location

import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.PreferencesSerializer
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Reproduces the session-recovery fencing defect at its exact site.
 *
 * `DriverLifecycleSessionStore.adoptGrant()` advances `GENERATION` on purpose —
 * its own comment says "Fence collectors still carrying the retired grant".
 * A collector only pins that generation once, at start, so after a recovery
 * every fix it receives fails identity allocation and disappears before the
 * coordinator or the uploader ever sees it. These tests drive the real store
 * and the real slot-factory used by `AndroidLocationSource`, and prove:
 *
 *  - a pinned collector mints under its own generation,
 *  - adoption advances the generation and the pinned collector silently stops,
 *  - the reason is reported instead of vanishing,
 *  - a **restarted** collector (the intended counterpart of the fence) mints
 *    again under the adopted grant, while the retired one stays fenced.
 */
class PinnedSampleFactoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    private fun store(): DriverLifecycleSessionStore {
        val scope = CoroutineScope(Dispatchers.IO + Job())
        scopes.add(scope)
        val file = File(tempFolder.newFolder(), "grant.preferences_pb")
        return DriverLifecycleSessionStore(
            PreferenceDataStoreFactory.create(
                storage = OkioStorage(
                    FileSystem.SYSTEM,
                    PreferencesSerializer,
                    producePath = { file.absolutePath.toPath() }
                ),
                scope = scope
            )
        )
    }

    private suspend fun grant(
        store: DriverLifecycleSessionStore,
        driver: String = "driver-A",
        epoch: Long = 1L
    ): Long {
        val generation = store.bindAuthenticatedDriver(driver)
        val operation = store.pendingRecovery(epoch - 1, 0, generation)
        return store.adoptGrant(operation.requestId, UUID.randomUUID().toString(), epoch, generation)
    }

    private fun factory(
        store: DriverLifecycleSessionStore,
        pinnedGeneration: Long,
        rejected: MutableList<String>
    ) = PinnedSampleFactory(
        lifecycleSessionStore = store,
        fallbackSessionId = "collector-session",
        startGeneration = pinnedGeneration,
        idGenerator = { UUID.randomUUID().toString() },
        onSampleRejected = { reason -> rejected += reason }
    )

    @Test
    fun `collector pinned to the current generation mints samples`() = runTest {
        val store = store()
        val generation = grant(store)
        val rejected = mutableListOf<String>()

        val sample = factory(store, generation, rejected).create(
            latitude = 20.980438,
            longitude = 105.787170,
            capturedAt = 1_700_000_000_000L,
            accuracy = 6f
        )

        assertNotNull("A collector on the current generation must mint a sample", sample)
        assertEquals(1L, sample!!.sessionEpoch)
        assertEquals("driver grant session id is used", store.snapshot()!!.sessionId, sample.deviceSessionId)
        assertTrue("no rejection may be reported", rejected.isEmpty())
    }

    @Test
    fun `grant adoption advances the generation and the running collector stops minting`() = runTest {
        val store = store()
        val pinnedGeneration = grant(store, epoch = 1L)
        val rejected = mutableListOf<String>()
        val collector = factory(store, pinnedGeneration, rejected)

        assertNotNull(collector.create(20.98, 105.78, 1_700_000_000_000L, 5f))

        // Session recovery adopts a strictly newer grant while the collector is
        // alive: the store advances GENERATION and retires the previous epoch.
        val operation = store.pendingRecovery(1, 0, pinnedGeneration)
        val adoptedGeneration = store.adoptGrant(
            operation.requestId,
            UUID.randomUUID().toString(),
            epoch = 2L,
            expectedGeneration = pinnedGeneration
        )
        assertEquals("adoption must advance the lifecycle generation", pinnedGeneration + 1, adoptedGeneration)

        val rejectedAfterAdoption = collector.create(20.9805, 105.7801, 1_700_000_005_000L, 5f)

        assertNull(
            "The collector pinned to the retired generation must not mint identity any more",
            rejectedAfterAdoption
        )
        assertEquals("exactly one skip is reported", 1, rejected.size)
        assertTrue(
            "The skip reason must name the lifecycle generation fence, got: ${rejected.single()}",
            rejected.single().contains("generation", ignoreCase = true)
        )
    }

    @Test
    fun `a collector restarted after adoption mints under the new grant`() = runTest {
        val store = store()
        val pinnedGeneration = grant(store, epoch = 1L)
        val fencedCollector = factory(store, pinnedGeneration, mutableListOf())

        val operation = store.pendingRecovery(1, 0, pinnedGeneration)
        store.adoptGrant(operation.requestId, UUID.randomUUID().toString(), epoch = 2L, expectedGeneration = pinnedGeneration)

        // This is what a restarted collector does: pin the generation it
        // observes now (DriverTrackingCoordinator.restartTracking).
        val restartedGeneration = store.currentGeneration()
        assertTrue("the restarted collector must pin the adopted generation", restartedGeneration > pinnedGeneration)

        val restartedRejections = mutableListOf<String>()
        val sample = factory(store, restartedGeneration, restartedRejections).create(
            latitude = 20.9810,
            longitude = 105.7810,
            capturedAt = 1_700_000_010_000L,
            accuracy = 5f
        )

        assertNotNull("A collector restarted after adoption must mint again", sample)
        assertEquals(2L, sample!!.sessionEpoch)
        assertTrue(restartedRejections.isEmpty())

        // The fence itself is untouched: the retired collector stays silent.
        assertNull(fencedCollector.create(20.9811, 105.7811, 1_700_000_015_000L, 5f))
    }

    @Test
    fun `an unresolved recovery request blocks minting and names itself as the reason`() = runTest {
        val store = store()
        val generation = grant(store, epoch = 1L)
        val rejected = mutableListOf<String>()
        val collector = factory(store, generation, rejected)

        // A recovery operation was persisted but its outcome was never
        // confirmed (unknown outcome retried by the user): the store refuses
        // to allocate identity until it resolves.
        val pending = store.pendingRecovery(1, 0, generation)
        assertNull("a pending recovery request must block identity allocation", collector.create(20.98, 105.78, 1_700_000_000_000L, 5f))
        assertEquals(1, rejected.size)
        assertTrue(
            "The reason must distinguish an unresolved recovery from a generation fence, got: ${rejected.single()}",
            rejected.single().contains("unresolved", ignoreCase = true)
        )

        // Resolving that exact operation without any grant change (a definitive
        // rejection path clears the request and retires the epoch elsewhere)
        // unblocks the SAME collector: the pin was never the problem here.
        store.clearRecovery(pending.requestId, generation)
        val sample = collector.create(20.9805, 105.7801, 1_700_000_005_000L, 5f)
        assertNotNull("resolving the recovery request must restore minting", sample)
        assertEquals(1L, sample!!.sessionEpoch)
    }

    @Test
    fun `a missing grant is reported as its own reason`() = runTest {
        val store = store()
        // Authenticated, but no grant has ever been adopted: no epoch, no session.
        val generation = store.bindAuthenticatedDriver("driver-A")
        val rejected = mutableListOf<String>()
        val collector = factory(store, generation, rejected)

        assertNull(collector.create(20.98, 105.78, 1_700_000_000_000L, 5f))
        val reason = rejected.single()
        assertTrue(
            "The reason must name the missing grant, got: $reason",
            reason.contains("grant is missing or not adopted", ignoreCase = true)
        )
    }

    @Test
    fun `a retired grant epoch is reported as its own reason`() = runTest {
        val store = store()
        val generation = grant(store, epoch = 1L)
        val rejected = mutableListOf<String>()
        val collector = factory(store, generation, rejected)

        // A canonical read reports a newer server epoch: the persisted epoch is
        // retired without the collector's generation moving, so this is NOT the
        // generation fence and must not be reported as one.
        assertTrue(store.reconcileServerEpoch(2L, generation))
        assertEquals("the generation must not move on reconcile", generation, store.currentGeneration())

        assertNull(collector.create(20.98, 105.78, 1_700_000_000_000L, 5f))
        val reason = rejected.single()
        assertTrue("The reason must name the retired epoch, got: $reason", reason.contains("retired", ignoreCase = true))
        assertTrue("The reason must not blame the generation fence, got: $reason", !reason.contains("generation fence"))
    }

    @Test
    fun `adopted grant admits uploads for new epoch samples and rejects retired ones`() = runTest {
        val store = store()
        val pinnedGeneration = grant(store, epoch = 1L)
        val collector = factory(store, pinnedGeneration, mutableListOf())
        val retiredSample = collector.create(20.98, 105.78, 1_700_000_000_000L, 5f)!!

        val operation = store.pendingRecovery(1, 0, pinnedGeneration)
        store.adoptGrant(operation.requestId, UUID.randomUUID().toString(), epoch = 2L, expectedGeneration = pinnedGeneration)

        val restarted = factory(store, store.currentGeneration(), mutableListOf())
        val freshSample = restarted.create(20.9810, 105.7810, 1_700_000_010_000L, 5f)!!

        val grants = DriverLifecycleSessionGrants(store)
        assertTrue(
            "A sample minted under the adopted grant must remain uploadable",
            grants.canUpload(freshSample)
        )
        assertFalse(
            "A sample carrying the retired epoch must stay suppressed",
            grants.canUpload(retiredSample)
        )
    }
}
