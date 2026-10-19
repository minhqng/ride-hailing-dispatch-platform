package dev.ridehailing.mobile.data.location

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import java.util.UUID
import okio.Path.Companion.toPath
import okio.FileSystem
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferencesSerializer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DriverLifecycleSessionStoreTest {
    @get:Rule val tempFolder = TemporaryFolder()
    private val scopes = mutableListOf<CoroutineScope>()
    @After fun tearDown() { scopes.forEach { it.cancel() } }
    private fun file() = File(tempFolder.newFolder(), "grant.preferences_pb")
    private fun store(file: File): DriverLifecycleSessionStore {
        val scope = CoroutineScope(Dispatchers.IO + Job())
        scopes.add(scope)
        return DriverLifecycleSessionStore(PreferenceDataStoreFactory.create(
            storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer, producePath = { file.absolutePath.toPath() }),
            scope = scope
        ))
    }
    private suspend fun grant(store: DriverLifecycleSessionStore, driver: String, epoch: Long = 1): Long {
        val generation = store.bindAuthenticatedDriver(driver)
        val operation = store.pendingRecovery(epoch - 1, 0, generation)
        return store.adoptGrant(operation.requestId, UUID.randomUUID().toString(), epoch, generation)
    }

    @Test fun bindNeverCreatesServerAuthority() = runTest {
        val store = store(file())
        store.bindAuthenticatedDriver("driver-A", 0)
        assertNull(store.snapshot())
        assertTrue(runCatching { store.nextCommandIdentity() }.isFailure)
        assertTrue(runCatching { store.pendingOfflineCommand({ "message" }) }.isFailure)
    }

    @Test fun serverGrantAndSequenceSurviveProcessRecreation() = runTest {
        val file = file()
        val original = store(file)
        val generation = grant(original, "driver-A", 9)
        val first = original.nextCommandIdentity(generation)
        val pending = original.pendingOfflineCommand({ "offline-1" }, generation)
        val snapshot = original.snapshot()
        scopes.forEach { it.cancel() }
        scopes.forEach { it.coroutineContext[Job]?.children?.toList()?.joinAll() }
        val restarted = store(file)
        assertTrue(runCatching { restarted.nextCommandIdentity() }.isFailure)
        assertEquals(generation, restarted.bindAuthenticatedDriver("driver-A", generation))
        assertEquals(snapshot, restarted.snapshot())
        assertEquals(pending, restarted.pendingOfflineCommand({ "must-not-use" }, generation))
        restarted.confirmOfflineCommand(pending)
        val next = restarted.nextCommandIdentity(generation)
        assertEquals(first.sessionId, next.sessionId)
        assertEquals(9L, next.epoch)
        assertEquals(2L, next.sequenceNo)
    }

    @Test fun pendingRecoveryKeepsOriginalIdentityAndExpectationsAcrossRestart() = runTest {
        val file = file()
        val original = store(file)
        val generation = original.bindAuthenticatedDriver("driver-A")
        val pending = original.pendingRecovery(5, 21, generation)
        scopes.forEach { it.cancel() }
        scopes.forEach { it.coroutineContext[Job]?.children?.toList()?.joinAll() }
        val restarted = store(file)
        restarted.bindAuthenticatedDriver("driver-A", generation)
        assertEquals(pending, restarted.pendingRecovery(8, 99, generation))
    }

    @Test fun logoutAndAccountSwitchFenceStaleBindingsAndGrantAdoption() = runTest {
        val store = store(file())
        val old = store.bindAuthenticatedDriver("driver-A", 0)
        val pending = store.pendingRecovery(0, 0, old)
        store.invalidate()
        assertTrue(runCatching { store.bindAuthenticatedDriver("driver-A", old) }.isFailure)
        assertTrue(runCatching { store.adoptGrant(pending.requestId, UUID.randomUUID().toString(), 1, old) }.isFailure)
        val current = store.bindAuthenticatedDriver("driver-B", store.currentGeneration())
        assertNull(store.snapshot())
        assertTrue(runCatching { store.nextCommandIdentity(old) }.isFailure)
        assertTrue(runCatching { store.nextCommandIdentity(current) }.isFailure)
    }

    @Test fun adoptionRetiresCollectorsAndCannotClearAnotherGrantOfflineIntent() = runTest {
        val store = store(file())
        val old = grant(store, "driver-A", 1)
        val stale = store.pendingOfflineCommand({ "old" }, old)
        val request = store.pendingRecovery(1, 4, old)
        val current = store.adoptGrant(request.requestId, UUID.randomUUID().toString(), 2, old)
        assertTrue(runCatching { store.nextCommandIdentity(old) }.isFailure)
        val pending = store.pendingOfflineCommand({ "new" }, current)
        store.confirmOfflineCommand(stale)
        assertEquals(pending, store.pendingOfflineCommand({ "unused" }, current))
        assertEquals(2L, pending.epoch)
        assertEquals(0L, pending.sequenceNo)
    }

    @Test fun adoptionRequiresMatchingOperationAndNewerServerEpoch() = runTest {
        val store = store(file())
        val generation = store.bindAuthenticatedDriver("driver-A")
        val request = store.pendingRecovery(5, 7, generation)
        assertTrue(runCatching { store.adoptGrant("wrong", UUID.randomUUID().toString(), 6, generation) }.isFailure)
        assertTrue(runCatching { store.adoptGrant(request.requestId, UUID.randomUUID().toString(), 5, generation) }.isFailure)
        assertNull(store.snapshot())
    }
}
