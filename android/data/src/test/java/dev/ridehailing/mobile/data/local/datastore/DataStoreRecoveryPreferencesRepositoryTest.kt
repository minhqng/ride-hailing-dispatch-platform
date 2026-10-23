package dev.ridehailing.mobile.data.local.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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
}
