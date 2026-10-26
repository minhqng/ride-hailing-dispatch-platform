package dev.ridehailing.mobile.data.location

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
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


    @Test fun logoutKeepsPendingRecoveryIdentityForSameAccountRestart() = runTest {
        val file = file()
        val original = store(file)
        val generation = original.bindAuthenticatedDriver("driver-A")
        val pending = original.pendingRecovery(5, 21, generation)
        // Logout invalidates collectors but the SAME account's pending identity is durable.
        val loggedOutGeneration = original.invalidate()
        scopes.forEach { it.cancel() }
        scopes.forEach { it.coroutineContext[Job]?.children?.toList()?.joinAll() }
        val restarted = store(file)
        val reboundGeneration = restarted.bindAuthenticatedDriver("driver-A", loggedOutGeneration)
        val reconciled = restarted.pendingRecoveryOrNull(reboundGeneration)
        assertEquals(
            "Same-account rebind must reconcile the SAME durable server operation (no epoch re-rotation)",
            pending.requestId,
            reconciled?.requestId
        )
        assertEquals(5L, reconciled?.expectedEpoch)
        assertEquals(21, reconciled?.expectedVersion)
    }

    @Test fun accountSwitchExposesOnlyAuthenticatedOwnerPendingRecovery() = runTest {
        val store = store(file())
        val generation = store.bindAuthenticatedDriver("driver-A")
        val pending = store.pendingRecovery(5, 21, generation)
        val afterLogout = store.invalidate()
        // A different account must never reconcile driver-A's server operation.
        assertTrue(runCatching { store.bindAuthenticatedDriver("driver-B", generation) }.isFailure)
        store.bindAuthenticatedDriver("driver-B", afterLogout)
        assertNull(
            "Cross-account pending identity must be dropped with the rest of the binding",
            store.pendingRecoveryOrNull(store.currentGeneration())
        )
        // Rebinding the first account later must not resurrect the dropped identity.
        val firstAccountGeneration = store.invalidate()
        store.bindAuthenticatedDriver("driver-A", firstAccountGeneration)
        assertEquals(
            "Only its original owner may resume the retained operation",
            pending,
            store.pendingRecoveryOrNull(store.currentGeneration())
        )
    }


    @Test fun adoptionRetiresThePreviousEpochForSampleSuppression() = runTest {
        val store = store(file())
        val generation = store.bindAuthenticatedDriver("driver-A")
        val request = store.pendingRecovery(2, 1, generation)
        store.adoptGrant(request.requestId, UUID.randomUUID().toString(), 3, generation)
        assertEquals(
            "The pre-rotation epoch (the recovery prerequisite) must be remembered as retired",
            setOf(2L),
            store.retiredSessionEpochs()
        )
        assertEquals(3L, store.snapshot()?.epoch)
    }

    @Test fun reconcileServerEpochRecordsMismatchWithoutMutatingTheAdoptedGrant() = runTest {
        val store = store(file())
        val generation = store.bindAuthenticatedDriver("driver-A")
        val request = store.pendingRecovery(2, 1, generation)
        store.adoptGrant(request.requestId, UUID.randomUUID().toString(), 3, generation)

        // Matching epoch: authority agrees; no new retirement claimed. (Adoption
        // already retired the pre-rotation epoch 2 — see adoption test.)
        assertFalse(store.reconcileServerEpoch(3))
        assertEquals(setOf(2L), store.retiredSessionEpochs())
        // Non-positive epochs prove nothing (legacy wire) and must never claim rotation.
        assertFalse(store.reconcileServerEpoch(0))
        assertFalse(store.reconcileServerEpoch(-1))
        assertEquals(setOf(2L), store.retiredSessionEpochs())

        // Server rotated: record it, but never mutate the adopted grant itself —
        // only the recovery flow rotates the client session.
        assertTrue(store.reconcileServerEpoch(9))
        assertEquals(setOf(2L, 3L), store.retiredSessionEpochs())
        val after = store.snapshot()
        assertEquals(3L, after?.epoch)
        assertEquals("driver-A", after?.driverId)
    }

    @Test fun retireSessionEpochIsIdempotentAndIgnoresNonPositiveEpochs() = runTest {
        val store = store(file())
        store.bindAuthenticatedDriver("driver-A")
        store.retireSessionEpoch(9)
        store.retireSessionEpoch(9)
        store.retireSessionEpoch(0)
        assertEquals(setOf(9L), store.retiredSessionEpochs())
    }

    @Test fun retirementMemorySurvivesProcessRecreationAndLogoutForTheSameAccount() = runTest {
        val file = file()
        val original = store(file)
        val generation = grant(original, "driver-A", 3) // adopted epoch 3, retired prerotation 2
        val restarted1: DriverLifecycleSessionStore = run {
            scopes.forEach { it.cancel() }
            scopes.forEach { it.coroutineContext[Job]?.children?.toList()?.joinAll() }
            store(file)
        }
        assertTrue(restarted1.retiredSessionEpochs().contains(2L))
        assertEquals(generation, restarted1.bindAuthenticatedDriver("driver-A", generation))
        restarted1.retireSessionEpoch(11)
        val afterLogout = restarted1.invalidate()
        scopes.forEach { it.cancel() }
        scopes.forEach { it.coroutineContext[Job]?.children?.toList()?.joinAll() }
        val restarted2 = store(file)
        restarted2.bindAuthenticatedDriver("driver-A", afterLogout)
        assertEquals(
            "Retired-epoch memory must survive process recreation AND logout for the same account",
            setOf(2L, 11L),
            restarted2.retiredSessionEpochs()
        )
    }

    @Test fun accountSwitchDropsRetiredEpochMemory() = runTest {
        val store = store(file())
        grant(store, "driver-A", 3)
        store.retireSessionEpoch(11)
        val afterLogout = store.invalidate()
        store.bindAuthenticatedDriver("driver-B", afterLogout)
        assertTrue(
            "Another account's retirement memory is not this account's suppression authority",
            store.retiredSessionEpochs().isEmpty()
        )
    }

    @Test fun grantsAdapterExposesEpochAuthorityOnly() = runTest {
        val store = store(file())
        grant(store, "driver-A", 3)
        val grants = DriverLifecycleSessionGrants(store)
        assertEquals(3L, grants.persistedSessionEpoch())
        assertTrue(store.reconcileServerEpoch(7))
        assertEquals(setOf(2L, 3L), grants.retiredSessionEpochs())
        // Unbound stores expose no epoch at all (fresh install / legacy seam).
        val fresh = store(file())
        assertEquals(null, DriverLifecycleSessionGrants(fresh).persistedSessionEpoch())
    }

    @Test fun pendingRecoveryIsPartitionedAcrossRoundTripAccountSwitch() = runTest {
        val store = store(file())
        val a = store.bindAuthenticatedDriver("driver-A")
        val pendingA = store.pendingRecovery(2, 8, a)
        store.invalidate()
        val b = store.bindAuthenticatedDriver("driver-B", store.currentGeneration())
        assertNull(store.pendingRecoveryOrNull(b))
        val pendingB = store.pendingRecovery(4, 12, b)
        store.invalidate()
        val reboundA = store.bindAuthenticatedDriver("driver-A", store.currentGeneration())
        assertEquals(pendingA, store.pendingRecoveryOrNull(reboundA))
        store.adoptGrant(pendingA.requestId, UUID.randomUUID().toString(), 3, reboundA)
        store.invalidate()
        val reboundB = store.bindAuthenticatedDriver("driver-B", store.currentGeneration())
        assertEquals(pendingB, store.pendingRecoveryOrNull(reboundB))
    }

    @Test fun clearingPreferencesInProcessCannotReuseCallbackGeneration() = runTest {
        val scope = CoroutineScope(Dispatchers.IO + Job()).also { scopes.add(it) }
        val file = file()
        val preferences = PreferenceDataStoreFactory.create(
            storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer, producePath = { file.absolutePath.toPath() }),
            scope = scope)
        val store = DriverLifecycleSessionStore(preferences)
        val stale = grant(store, "driver-A")
        preferences.edit { it.clear() }
        assertTrue(runCatching { store.nextCommandIdentity(stale) }.isFailure)
        val fresh = store.currentGeneration()
        assertTrue(fresh > stale)
        assertTrue(runCatching { store.bindAuthenticatedDriver("driver-A", stale) }.isFailure)
        store.bindAuthenticatedDriver("driver-A", fresh)
        assertNull(store.snapshot())
    }

    @Test fun retiredAndUnresolvedGrantsCannotAllocateLocationIdentities() = runTest {
        val store = store(file())
        val current = grant(store, "driver-A", 3)
        store.reconcileServerEpoch(4, current)
        assertTrue(runCatching { store.nextCommandIdentity(current) }.isFailure)
        val request = store.pendingRecovery(4, 9, current)
        val adopted = store.adoptGrant(request.requestId, UUID.randomUUID().toString(), 5, current)
        store.pendingRecovery(5, 10, adopted)
        assertTrue(runCatching { store.nextCommandIdentity(adopted) }.isFailure)
    }

    @Test fun existingPendingReferenceInheritsItsAlreadyAuthenticatedOwnerBeforeLogout() = runTest {
        val scope = CoroutineScope(Dispatchers.IO + Job()).also { scopes.add(it) }
        val file = file()
        val preferences = PreferenceDataStoreFactory.create(
            storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer, producePath = { file.absolutePath.toPath() }),
            scope = scope)
        val requestId = UUID.randomUUID().toString()
        preferences.edit {
            it[stringPreferencesKey("lifecycle_driver_id")] = "driver-A"
            it[longPreferencesKey("lifecycle_generation")] = 1
            it[stringPreferencesKey("session_recovery_request")] = requestId
            it[longPreferencesKey("session_recovery_expected_epoch")] = 2
            it[longPreferencesKey("session_recovery_expected_version")] = 4
        }
        val store = DriverLifecycleSessionStore(preferences)
        store.bindAuthenticatedDriver("driver-A", 1)
        store.invalidate()
        store.bindAuthenticatedDriver("driver-B", store.currentGeneration())
        store.invalidate()
        val generation = store.bindAuthenticatedDriver("driver-A", store.currentGeneration())
        assertEquals(requestId, store.pendingRecoveryOrNull(generation)!!.requestId)
    }

    // --- D1: exact pending GoOffline terminalization CAS ---

    @Test fun supersessionRequiresStrictlyNewerOnlineAndTheExactOwnedTuple() = runTest {
        val store = store(file())
        val generation = grant(store, "driver-A", 1)
        val pending = store.pendingOfflineCommand({ "offline-0" }, generation)

        assertFalse(
            "A different messageId is a different logical operation",
            store.supersedeOfflineCommand(pending.copy(messageId = "other"), 1, "driver-A", generation)
        )
        assertFalse(
            "An online sequence equal to the pending sequence is not newer",
            store.supersedeOfflineCommand(pending, pending.sequenceNo, "driver-A", generation)
        )
        assertFalse(
            "Another owner cannot clear this pending tuple",
            store.supersedeOfflineCommand(pending, 1, "driver-B", generation)
        )
        assertFalse(
            "A stale lifecycle generation cannot clear this pending tuple",
            store.supersedeOfflineCommand(pending, 1, "driver-A", generation + 1)
        )
        assertEquals(pending, store.pendingOfflineOrNull(generation))

        assertTrue(store.supersedeOfflineCommand(pending, pending.sequenceNo + 1, "driver-A", generation))
        assertNull(store.pendingOfflineOrNull(generation))
    }

    @Test fun definitiveRejectionClearsOnlyTheExactTupleAndNewIntentAllocatesAgain() = runTest {
        val store = store(file())
        val generation = grant(store, "driver-A", 1)
        val pending = store.pendingOfflineCommand({ "offline-0" }, generation)

        assertFalse(
            "A different sequence is a different command identity",
            store.rejectOfflineCommand(pending.copy(sequenceNo = pending.sequenceNo + 9), "driver-A", generation)
        )
        assertEquals(pending, store.pendingOfflineOrNull(generation))

        assertTrue(store.rejectOfflineCommand(pending, "driver-A", generation))
        assertNull(store.pendingOfflineOrNull(generation))

        val next = store.pendingOfflineCommand({ "offline-next" }, generation)
        assertEquals(pending.sequenceNo + 1, next.sequenceNo)
        assertNotEquals(pending.messageId, next.messageId)
        assertEquals(1L, next.epoch)
    }

    @Test fun lateAccountTerminalizationCannotClearTheNewDriversPendingOffline() = runTest {
        val store = store(file())
        val generationA = grant(store, "driver-A", 1)
        val pendingA = store.pendingOfflineCommand({ "offline-a" }, generationA)

        val afterLogout = store.invalidate()
        val generationB = store.bindAuthenticatedDriver("driver-B", afterLogout)
        val operationB = store.pendingRecovery(0, 0, generationB)
        val grantB = store.adoptGrant(operationB.requestId, UUID.randomUUID().toString(), 1, generationB)
        val pendingB = store.pendingOfflineCommand({ "offline-b" }, grantB)

        assertFalse(
            "Driver A's stale supersession must not erase Driver B's pending command",
            store.supersedeOfflineCommand(pendingA, 99, "driver-A", generationA)
        )
        assertFalse(
            "Driver A's stale rejection must not erase Driver B's pending command",
            store.rejectOfflineCommand(pendingA, "driver-A", generationA)
        )
        assertFalse(
            "Mixing Driver A's tuple with Driver B's owner must not erase Driver B's pending command",
            store.rejectOfflineCommand(pendingA, "driver-B", grantB)
        )
        assertEquals(pendingB, store.pendingOfflineOrNull(grantB))
        assertEquals("driver-B", store.snapshot()!!.driverId)
    }

    @Test fun epochRotationMakesTheOldPendingInertWithoutTouchingTheNewGrantPending() = runTest {
        val store = store(file())
        val generation1 = grant(store, "driver-A", 1)
        val old = store.pendingOfflineCommand({ "old-offline" }, generation1)
        val recovery = store.pendingRecovery(1, 4, generation1)
        val generation2 = store.adoptGrant(recovery.requestId, UUID.randomUUID().toString(), 2, generation1)
        val current = store.pendingOfflineCommand({ "new-offline" }, generation2)

        assertFalse(store.supersedeOfflineCommand(old, 99, "driver-A", generation2))
        assertFalse(store.rejectOfflineCommand(old, "driver-A", generation2))
        assertEquals(current, store.pendingOfflineOrNull(generation2))
        assertEquals(2L, current.epoch)
        assertTrue(runCatching { store.nextCommandIdentity(generation1) }.isFailure)
    }

    @Test fun pendingTerminalizationSurvivesProcessRecreationAndKeepsSequenceMonotonic() = runTest {
        val file = file()
        val original = store(file)
        val generation = grant(original, "driver-A", 3)
        val pending = original.pendingOfflineCommand({ "offline-0" }, generation)
        val online = original.nextCommandIdentity(generation)

        scopes.forEach { it.cancel() }
        scopes.forEach { it.coroutineContext[Job]?.children?.toList()?.joinAll() }

        val restarted = store(file)
        restarted.bindAuthenticatedDriver("driver-A", generation)
        assertEquals(pending, restarted.pendingOfflineCommand({ "must-not-use" }, generation))
        assertFalse(
            "A stale generation cannot terminalize the durable tuple after restart",
            restarted.supersedeOfflineCommand(pending, online.sequenceNo, "driver-A", generation + 1)
        )
        assertTrue(restarted.supersedeOfflineCommand(pending, online.sequenceNo, "driver-A", generation))
        assertNull(restarted.pendingOfflineOrNull(generation))

        val next = restarted.nextCommandIdentity(generation)
        assertEquals(online.sequenceNo + 1, next.sequenceNo)
        assertEquals(3L, next.epoch)
    }
}
