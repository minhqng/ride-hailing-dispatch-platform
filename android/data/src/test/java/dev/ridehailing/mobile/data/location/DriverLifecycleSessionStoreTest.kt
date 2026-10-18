package dev.ridehailing.mobile.data.location

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Driver lifecycle session store proofs (W7-RR-01 A1-A6).
 *
 * Every run binds through a real file-backed [androidx.datastore.core.DataStore]
 * (PreferenceDataStoreFactory on a temporary folder), never an in-memory stub,
 * and allocates under runTest coroutine scheduling - no Thread.sleep anywhere.
 * A "recreate" cancels the prior store's coroutine scope (the process-restart
 * boundary), then opens a brand-new DataStore instance over the same persisted
 * file; DataStore enforces one active instance per file per process.
 */
class DriverLifecycleSessionStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        scopes.clear()
    }

    private fun storeOver(file: File): DriverLifecycleSessionStore {
        val scope = CoroutineScope(Dispatchers.IO + Job())
        scopes.add(scope)
        return DriverLifecycleSessionStore(
            PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
        )
    }

    private fun newFile(): File = File(tempFolder.newFolder(), "lifecycle_${System.nanoTime()}.preferences_pb")

    /** Recreate = prior scope dies (process restart), new instance over same file. */
    private fun recreate(file: File): DriverLifecycleSessionStore {
        scopes.forEach { it.cancel() }
        runBlocking {
            scopes.forEach { scope -> scope.coroutineContext[Job]?.children?.toList()?.joinAll() }
        }
        scopes.clear()
        return storeOver(file)
    }

    private fun assertFailsWith(expectedMessagePart: String, block: () -> Unit): IllegalStateException {
        try {
            block()
        } catch (e: IllegalStateException) {
            assertTrue(
                "Expected '$expectedMessagePart' in failure, got: ${e.message}",
                e.message?.contains(expectedMessagePart) == true
            )
            return e
        }
        fail("Expected IllegalStateException containing '$expectedMessagePart'.")
        throw AssertionError("unreachable")
    }

    /** A1: durable identity survives a process recreate and never repeats a sequence. */
    @Test
    fun `A1 bind and allocated identity persist across store recreate`() = runTest {
        val file = newFile()
        val store = storeOver(file)
        val generation = store.bindAuthenticatedDriver("driver-A")
        assertEquals(1L, generation)
        val first = store.nextCommandIdentity()
        val second = store.nextCommandIdentity()
        assertEquals(0L, first.sequenceNo)
        assertEquals(1L, second.sequenceNo)
        assertEquals(first.sessionId, second.sessionId)

        val snapshotBefore = store.snapshot()
        val rebooted = recreate(file)

        // A brand-new process cannot mint from the disk-persisted identity
        // until authority rebinds the store: allocation fails closed first.
        assertFailsWith("No authenticated Driver lifecycle session is bound") {
            runBlocking { rebooted.nextCommandIdentity() }
        }

        // The same server-reported driver rebinds without a generation bump
        // and arms the durable identity again: same session, sequence resumes.
        val reboundGeneration = rebooted.bindAuthenticatedDriver("driver-A")
        assertEquals(1L, reboundGeneration)
        val snapshotAfter = rebooted.snapshot()
        val third = rebooted.nextCommandIdentity(expectedGeneration = reboundGeneration)

        assertNotNull(snapshotAfter)
        assertEquals(snapshotBefore!!.driverId, snapshotAfter!!.driverId)
        assertEquals(snapshotBefore.sessionId, snapshotAfter.sessionId)
        assertEquals(2L, snapshotAfter.nextSequence)
        assertEquals(1L, snapshotAfter.generation)
        assertEquals(first.sessionId, third.sessionId)
        assertEquals(2L, third.sequenceNo)
    }

    /** A2: pending offline command survives recreate and reuses the exact retry identity. */
    @Test
    fun `A2 pending offline command survives recreate and reuses same retry identity`() = runTest {
        val file = newFile()
        val store = storeOver(file)
        store.bindAuthenticatedDriver("driver-A")
        val pending = store.pendingOfflineCommand({ "offline-message-1" })
        assertEquals(0L, pending.sequenceNo)
        assertEquals("offline-message-1", pending.messageId)

        val rebooted = recreate(file)
        rebooted.bindAuthenticatedDriver("driver-A")
        val retried = rebooted.pendingOfflineCommand({ "offline-message-2" })

        assertEquals(pending.sessionId, retried.sessionId)
        assertEquals(pending.sequenceNo, retried.sequenceNo)
        assertEquals(pending.messageId, retried.messageId)

        rebooted.confirmOfflineCommand(retried)
        val next = rebooted.pendingOfflineCommand({ "offline-message-3" })
        assertEquals(pending.sequenceNo + 1L, next.sequenceNo)
        assertEquals("offline-message-3", next.messageId)
    }

    /** A3: account switch A->B advances the generation, mints a fresh session and resets the sequence. */
    @Test
    fun `A3 account switch advances generation and mints fresh session`() = runTest {
        val store = storeOver(newFile())
        val generationA = store.bindAuthenticatedDriver("driver-A")
        val sessionA = store.nextCommandIdentity().sessionId
        store.pendingOfflineCommand({ "empty" }) // leave pending intent on A

        val generationB = store.bindAuthenticatedDriver("driver-B")
        val snapshot = store.snapshot()

        assertEquals(1L, generationA)
        assertEquals(2L, generationB)
        assertNotEquals(generationA, generationB)
        assertNotNull(snapshot)
        assertEquals("driver-B", snapshot!!.driverId)
        assertNotEquals(sessionA, snapshot.sessionId)
        assertEquals(0L, snapshot.nextSequence)
        // A's account-scoped pending intent must not leak into B's identity space.
        val pendingB = store.pendingOfflineCommand({ "driver-B-message" })
        assertEquals(snapshot.sessionId, pendingB.sessionId)
        assertEquals(0L, pendingB.sequenceNo)
    }

    /** A4: a callback holding a superseded generation can never mint the new account's identity. */
    @Test
    fun `A4 stale generation callback cannot acquire new account identity`() = runTest {
        val store = storeOver(newFile())
        val staleBeforeBind = 0L
        val generationA = store.bindAuthenticatedDriver("driver-A") // durable generation 1

        // A mint under the current generation succeeds.
        assertNotNull(store.nextCommandIdentity(expectedGeneration = generationA))

        // A pre-bind holder is stale the moment any account bound.
        assertFailsWith("stale callback must not acquire") {
            runBlocking {
                store.nextCommandIdentity(expectedGeneration = staleBeforeBind)
            }
        }

        // Account switch: A's collector holder must not mint under B, either
        // from the identity path or the pending offline path.
        store.bindAuthenticatedDriver("driver-B") // durable generation 2
        val generationB = store.currentGeneration()
        assertFailsWith("stale callback must not acquire") {
            runBlocking {
                store.nextCommandIdentity(expectedGeneration = generationA)
            }
        }
        assertFailsWith("stale callback must not acquire") {
            runBlocking {
                store.pendingOfflineCommand({ "x" }, expectedGeneration = generationA)
            }
        }

        // B still allocates under its own current generation, and the stale
        // attempts consumed none of B's identities: this is the first mint
        // under B's fresh session.
        val minted = store.nextCommandIdentity(expectedGeneration = generationB)
        assertEquals(0L, minted.sequenceNo)

        // The durable view is account-scoped after the switch.
        val snapshot = store.snapshot()
        assertEquals("driver-B", snapshot!!.driverId)
        assertEquals(generationB, snapshot.generation)
    }

    /** A5: logout invalidation is durable: identity gone, allocation refused, generation advanced. */
    @Test
    fun `A5 logout invalidation clears identity and blocks allocation across recreate`() = runTest {
        val file = newFile()
        val store = storeOver(file)
        store.bindAuthenticatedDriver("driver-A")
        assertEquals(0L, store.nextCommandIdentity().sequenceNo)
        val invalidatedGeneration = store.invalidate()

        // Durable invalidation: no snapshot, no allocation, generation advanced.
        assertEquals(2L, invalidatedGeneration)
        assertNull(store.snapshot())
        assertFailsWith("No authenticated Driver lifecycle session is bound") {
            runBlocking { store.nextCommandIdentity() }
        }
        assertFailsWith("No authenticated Driver lifecycle session is bound") {
            runBlocking { store.pendingOfflineCommand({ "x" }) }
        }

        // A stale post-invalidate holder (captured = pre-invalidate generation 1)
        // stays fenced even after a later same-account rebind re-binds fresh.
        val rebooted = recreate(file)
        assertEquals(2L, rebooted.currentGeneration())
        val rebound = rebooted.bindAuthenticatedDriver("driver-A")
        assertEquals(3L, rebound)
        assertFailsWith("stale callback must not acquire") {
            runBlocking { rebooted.nextCommandIdentity(expectedGeneration = 1L) }
        }

        // The freshly rebound identity is usable with its own generation.
        val fresh = rebooted.nextCommandIdentity(expectedGeneration = rebound)
        assertEquals(0L, fresh.sequenceNo)
        assertNotNull(fresh.sessionId)
    }

    /** A6: a stale confirm after account switch is inert and cannot clear the new account's intent. */
    @Test
    fun `A6 stale confirm after account switch is inert for the new account`() = runTest {
        val store = storeOver(newFile())
        store.bindAuthenticatedDriver("driver-A")
        val pendingA = store.pendingOfflineCommand({ "message-A" })

        store.bindAuthenticatedDriver("driver-B")
        val pendingB = store.pendingOfflineCommand({ "message-B" })

        // The stale A confirm targets the exact old tuple and must not clear B's intent.
        store.confirmOfflineCommand(pendingA)
        val still = store.pendingOfflineCommand({ "message-B-2" })
        assertEquals(pendingB.sessionId, still.sessionId)
        assertEquals(pendingB.sequenceNo, still.sequenceNo)
        assertEquals(pendingB.messageId, still.messageId)

        // The current holder can still confirm its own pending command.
        store.confirmOfflineCommand(pendingB)
        val afterConfirm = store.pendingOfflineCommand({ "message-B-3" })
        assertEquals(pendingB.sequenceNo + 1L, afterConfirm.sequenceNo)
    }
}
