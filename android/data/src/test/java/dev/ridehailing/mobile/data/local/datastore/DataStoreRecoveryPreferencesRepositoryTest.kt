package dev.ridehailing.mobile.data.local.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.emptyPreferences
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okio.FileSystem
import okio.Path.Companion.toOkioPath

class DataStoreRecoveryPreferencesRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class InMemoryDataStore(
        initial: Preferences = emptyPreferences()
    ) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        override val data: Flow<Preferences> = state.asStateFlow()

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val updated = transform(state.value)
            state.value = updated
            return updated
        }
    }

    private lateinit var memoryDataStore: InMemoryDataStore
    private lateinit var repository: DataStoreRecoveryPreferencesRepository

    @Before
    fun setUp() {
        memoryDataStore = InMemoryDataStore()
        repository = DataStoreRecoveryPreferencesRepository(memoryDataStore)
    }

    @Test
    fun `initially preferences are null`() = runTest {
        assertNull(repository.activeTripId.first())
        assertNull(repository.lastRole.first())
        assertNull(repository.safeUiPreference.first())
    }

    @Test
    fun `setActiveTripId stores and updates recovery pointer`() = runTest {
        repository.setActiveTripId("trip-abc-123")
        assertEquals("trip-abc-123", repository.activeTripId.first())

        repository.clearActiveTripId()
        assertNull(repository.activeTripId.first())
    }

    @Test
    fun `clearActiveTripIdIfMatches clears only the expected recovery identity`() = runTest {
        repository.setActiveTripId("trip-expected")

        assertTrue(repository.clearActiveTripIdIfMatches("trip-expected"))
        assertNull(repository.activeTripId.first())
    }

    @Test
    fun `clearActiveTripIdIfMatches preserves a newer recovery identity`() = runTest {
        repository.setActiveTripId("trip-newer")

        assertFalse(repository.clearActiveTripIdIfMatches("trip-stale"))
        assertEquals("trip-newer", repository.activeTripId.first())
    }

    @Test
    fun `clearActiveTripIdIfMatches is a no-op when no marker exists`() = runTest {
        assertFalse(repository.clearActiveTripIdIfMatches("trip-absent"))
        assertNull(repository.activeTripId.first())
    }

    @Test
    fun `setLastRole stores presentation hint without asserting auth capability`() = runTest {
        repository.setLastRole("DRIVER")
        assertEquals("DRIVER", repository.lastRole.first())

        repository.setLastRole(null)
        assertNull(repository.lastRole.first())
    }

    @Test
    fun `setSafeUiPreference stores client display settings`() = runTest {
        repository.setSafeUiPreference("HIGH_CONTRAST")
        assertEquals("HIGH_CONTRAST", repository.safeUiPreference.first())
    }

    @Test
    fun `clearAll clears all persisted preferences`() = runTest {
        repository.setActiveTripId("trip-to-clear")
        repository.setLastRole("RIDER")
        repository.setSafeUiPreference("DARK_THEME")

        repository.clearAll()

        assertNull(repository.activeTripId.first())
        assertNull(repository.lastRole.first())
        assertNull(repository.safeUiPreference.first())
    }

    @Test
    fun `file backed datastore writes and reads initial preference without error`() = runTest {
        val testScope = CoroutineScope(Dispatchers.IO + Job())
        try {
            val file = File(tempFolder.newFolder(), "test_file_datastore.preferences_pb")
            val realDataStore = PreferenceDataStoreFactory.create(
                scope = testScope,
                produceFile = { file }
            )
            val fileRepo = DataStoreRecoveryPreferencesRepository(realDataStore)

            assertNull(fileRepo.activeTripId.first())
            fileRepo.setActiveTripId("trip-file-123")
            assertEquals("trip-file-123", fileRepo.activeTripId.first())
        } finally {
            testScope.cancel()
        }
    }

    // ------------------------------------------------------------------
    // Each file-backed scenario owns a unique file and joins its store scope
    // before temporary-file cleanup. Release gates coordinate readiness only;
    // they do not impose an internal DataStore transaction order.
    // ------------------------------------------------------------------

    /**
     * Invariant checker shared by the single race and bounded stress tests. A violation
     * proves the observed behavior could NOT come from an honest identity
     * compare-and-clear racing an unconditional newer write (v1 -> v2).
     */
    private fun casRaceViolations(results: List<Boolean>, finalMarker: String?): List<String> {
        val problems = mutableListOf<String>()
        val successfulClears = results.count { it }
        if (successfulClears > 1) {
            problems.add("more than one CAS(v1) succeeded without any legal restore of v1: $results")
        }
        if (finalMarker != "v2") {
            problems.add("final persisted marker must be v2 after the unconditional write; was $finalMarker")
        }
        if (results.size != 2) {
            problems.add("expected exactly two CAS(v1) operations, saw ${results.size}")
        }
        return problems
    }

    /**
     * One fully awaited race episode per fresh store: two CAS(v1) calls and
     * one unconditional WRITE(v2), all released together. Returns the
     * invariant-checker violations of every iteration so the same loop serves
     * the single-shot test and supplemental bounded stress test. Finite runs
     * do not exhaust all possible transaction interleavings.
     */
    private suspend fun runStaleClearRacesWithNewerWriter(iterations: Int): List<List<String>> = withTimeout(60_000) {
        val violationsPerIteration = mutableListOf<List<String>>()
        repeat(iterations) {
            val testScope = CoroutineScope(Dispatchers.IO + Job())
            try {
                val file = File(tempFolder.newFolder(), "cas_race_${System.nanoTime()}.preferences_pb")
                val repo = DataStoreRecoveryPreferencesRepository(
                    fileBackedStore(testScope, file)
                )

                repo.setLastRole("RIDER")
                repo.setActiveTripId("v1")

                val started = CountDownLatch(3)
                val gate = CompletableDeferred<Unit>()
                val casOne = testScope.async {
                    started.countDown()
                    gate.await()
                    repo.clearActiveTripIdIfMatches("v1")
                }
                val casTwo = testScope.async {
                    started.countDown()
                    gate.await()
                    repo.clearActiveTripIdIfMatches("v1")
                }
                val write = testScope.async {
                    started.countDown()
                    gate.await()
                    repo.setActiveTripId("v2")
                    "write-complete"
                }

                assertTrue("all three operations must reach the release gate", started.await(20, TimeUnit.SECONDS))
                gate.complete(Unit)
                val casResults = listOf(
                    withTimeout(30_000) { casOne.await() },
                    withTimeout(30_000) { casTwo.await() }
                )
                withTimeout(30_000) { write.await() }

                val finalMarker = repo.activeTripId.first()
                val violations = casRaceViolations(casResults, finalMarker).toMutableList()
                if (repo.lastRole.first() != "RIDER") {
                    violations.add("unrelated preference loss: lastRole was overwritten by the race")
                }
                violationsPerIteration.add(violations)
            } finally {
                cancelAndJoinStore(testScope)
            }
        }
        violationsPerIteration
    }

    @Test
    fun `file backed CAS preserves stale pointer against persisted newer marker`() = runBlocking {
        withTimeout(30_000) {
            val testScope = CoroutineScope(Dispatchers.IO + Job())
            try {
                val file = File(tempFolder.newFolder(), "cas_stale_pointer.preferences_pb")
                val realDataStore = fileBackedStore(testScope, file)
                val fileRepo = DataStoreRecoveryPreferencesRepository(realDataStore)

                fileRepo.setLastRole("RIDER")
                fileRepo.setActiveTripId("v1")
                // Awaited, ordered write: v2 is durably persisted before any CAS runs.
                fileRepo.setActiveTripId("v2")

                val casOne = async { fileRepo.clearActiveTripIdIfMatches("v1") }
                val casTwo = async { fileRepo.clearActiveTripIdIfMatches("v1") }
                val casResults = listOf(casOne.await(), casTwo.await())

                assertTrue("a persisted v2 marker must reject both stale clears: $casResults", casResults.all { !it })
                assertEquals("v2", fileRepo.activeTripId.first())
                assertEquals("RIDER", fileRepo.lastRole.first())
            } finally {
                cancelAndJoinStore(testScope)
            }
        }
    }

    @Test
    fun `file backed CAS permits exactly one contending clear of the live marker`() = runBlocking {
        withTimeout(30_000) {
            val testScope = CoroutineScope(Dispatchers.IO + Job())
            try {
                val file = File(tempFolder.newFolder(), "cas_contending_clears.preferences_pb")
                val realDataStore = fileBackedStore(testScope, file)
                val fileRepo = DataStoreRecoveryPreferencesRepository(realDataStore)

                fileRepo.setLastRole("RIDER")
                fileRepo.setActiveTripId("v1")

                val started = CountDownLatch(2)
                val gate = CompletableDeferred<Unit>()
                val casOne = testScope.async {
                    started.countDown()
                    gate.await()
                    fileRepo.clearActiveTripIdIfMatches("v1")
                }
                val casTwo = testScope.async {
                    started.countDown()
                    gate.await()
                    fileRepo.clearActiveTripIdIfMatches("v1")
                }
                assertTrue("both contending clears must reach the release gate", started.await(20, TimeUnit.SECONDS))
                gate.complete(Unit)

                val casResults = listOf(
                    withTimeout(30_000) { casOne.await() },
                    withTimeout(30_000) { casTwo.await() }
                )

                assertEquals("exactly one contending CAS(v1) may succeed: $casResults", 1, casResults.count { it })
                val finalMarker = fileRepo.activeTripId.first()
                assertNull("after the single successful clear no marker may remain", finalMarker)
                assertEquals(emptyList<String>(), contendingClearViolations(casResults, finalMarker))
                assertEquals("RIDER", fileRepo.lastRole.first())
            } finally {
                cancelAndJoinStore(testScope)
            }
        }
    }

    @Test
    fun `file backed CAS race with newer writer keeps the newer marker`() = runBlocking {
        val violations = runStaleClearRacesWithNewerWriter(iterations = 1).single()
        assertEquals(
            "production file-backed CAS must satisfy the shared race invariants: $violations",
            emptyList<String>(),
            violations
        )
    }

    @Test
    fun `file backed CAS race stress keeps newer marker across fresh stores`() = runBlocking {
        val violationsPerIteration = runStaleClearRacesWithNewerWriter(iterations = 6)
        violationsPerIteration.forEachIndexed { index, violations ->
            assertEquals(
                "fresh-store stress iteration $index must satisfy the shared race invariants: $violations",
                emptyList<String>(),
                violations
            )
        }
    }

    /**
     * Negative control: a deliberately incorrect conditional-clear that
     * ignores the expected identity is rejected by the same contending-clear
     * checker used for production. This validates double-success detection,
     * not the writer-race checker.
     */
    @Test
    fun `invariant checker detects an unconditional clear oracle`() = runBlocking {
        withTimeout(30_000) {
            val testScope = CoroutineScope(Dispatchers.IO + Job())
            val wrongCasScope = CoroutineScope(Dispatchers.IO + Job())
            try {
                val file = File(tempFolder.newFolder(), "cas_negative_control.preferences_pb")
                val faultyRepo = UnconditionallyClearingCasRepository(
                    DataStoreRecoveryPreferencesRepository(
                        fileBackedStore(wrongCasScope, file)
                    )
                )
                faultyRepo.setLastRole("RIDER")
                faultyRepo.setActiveTripId("v1")

                val started = CountDownLatch(2)
                val gate = CompletableDeferred<Unit>()
                val casOne = testScope.async {
                    started.countDown()
                    gate.await()
                    faultyRepo.clearActiveTripIdIfMatches("v1")
                }
                val casTwo = testScope.async {
                    started.countDown()
                    gate.await()
                    faultyRepo.clearActiveTripIdIfMatches("v1")
                }
                assertTrue(started.await(20, TimeUnit.SECONDS))
                gate.complete(Unit)
                val casResults = listOf(
                    withTimeout(30_000) { casOne.await() },
                    withTimeout(30_000) { casTwo.await() }
                )

                val contendingViolations = contendingClearViolations(casResults, faultyRepo.activeTripId.first())
                assertEquals(listOf(true, true), casResults)
                assertTrue(
                    "the unconditionally-clearing oracle must fail the contending-clear invariant: $contendingViolations",
                    contendingViolations.isNotEmpty()
                )
            } finally {
                try {
                    cancelAndJoinStore(testScope)
                } finally {
                    cancelAndJoinStore(wrongCasScope)
                }
            }
        }
    }

    private fun contendingClearViolations(results: List<Boolean>, finalMarker: String?): List<String> {
        val problems = mutableListOf<String>()
        if (results.count { it } != 1) {
            problems.add("contending clears must produce exactly one success; saw $results")
        }
        if (results.size != 2 || finalMarker != null) {
            problems.add("two completed clears must leave no marker; saw $results and $finalMarker")
        }
        return problems
    }

    private suspend fun cancelAndJoinStore(scope: CoroutineScope) {
        withContext(NonCancellable) {
            withTimeout(10_000) {
                scope.coroutineContext[Job]!!.cancelAndJoin()
            }
        }
    }

    private fun fileBackedStore(scope: CoroutineScope, file: File): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            // The Android FileStorage fallback uses File.renameTo on a plain JVM,
            // which cannot replace an existing file on Windows. Real Okio storage
            // keeps these host tests file-backed without replacing repository logic.
            storage = OkioStorage(
                fileSystem = FileSystem.SYSTEM,
                serializer = PreferencesSerializer,
                producePath = { file.toOkioPath() }
            ),
            scope = scope
        )

    /**
     * Test-local deliberately incorrect CAS implementation (negative control).
     * It delegates every honest operation to a real file-backed repository and
     * ONLY overrides the conditional clear to ignore the expected identity.
     * Never used as production behavior.
     */
    private class UnconditionallyClearingCasRepository(
        private val delegate: DataStoreRecoveryPreferencesRepository
    ) : RecoveryPreferencesRepository by delegate {
        override suspend fun clearActiveTripIdIfMatches(expectedTripId: String): Boolean {
            delegate.clearActiveTripId()
            return true
        }
    }
}
