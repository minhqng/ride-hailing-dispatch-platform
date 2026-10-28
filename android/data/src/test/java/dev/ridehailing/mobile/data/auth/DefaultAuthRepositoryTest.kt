package dev.ridehailing.mobile.data.auth

import dev.ridehailing.mobile.domain.auth.SessionState
import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.IOException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultAuthRepositoryTest {

    @Test
    fun `default auth repository fails closed to unauthenticated session state`() = runTest {
        val repository = DefaultAuthRepository()
        val sessionState = repository.getSessionState()

        assertTrue(
            "Session state must be Unauthenticated while wire contract is pending",
            sessionState is SessionState.Unauthenticated
        )
    }

    @Test
    fun `login returns failure result with truthful service unavailable message`() = runTest {
        val repository = DefaultAuthRepository()
        val result = repository.login("user-123")

        assertTrue(result.isFailure)
        val exception = result.exceptionOrNull()
        assertTrue(exception?.message?.contains("unavailable") == true)
    }

    @Test
    fun `failed lifecycle persistence follows session clearing and can be retried`() = runTest {
        val persistence = object : DataStore<Preferences> {
            override val data = MutableStateFlow(emptyPreferences())
            var failWrites = false
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                if (failWrites) throw IOException("lifecycle persistence unavailable")
                return transform(data.value).also { data.value = it }
            }
        }
        val lifecycle = DriverLifecycleSessionStore(persistence)
        val oldGeneration = lifecycle.bindAuthenticatedDriver("driver-A")
        var invalidations = 0
        lifecycle.addInvalidationListener { invalidations++ }
        var sessionActive = true
        val storage = object : SessionStorage {
            override suspend fun hasSession() = sessionActive
            override suspend fun clearSession() { sessionActive = false }
        }
        val repository = DefaultAuthRepository(storage) { lifecycle.invalidate() }
        persistence.failWrites = true
        val failure = runCatching { repository.logout() }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertFalse(storage.hasSession())
        assertEquals("A failed write is not a successful lifecycle invalidation", 0, invalidations)
        assertTrue(repository.getSessionState() is SessionState.Unauthenticated)

        persistence.failWrites = false
        repository.logout()
        assertFalse(storage.hasSession())
        assertTrue(lifecycle.currentGeneration() > oldGeneration)
        assertEquals(1, invalidations)
        assertTrue(runCatching { lifecycle.bindAuthenticatedDriver("driver-A", oldGeneration) }.isFailure)
    }

    @Test
    fun `logout clears session in storage`() = runTest {
        var clearCalled = false
        val mockStorage = object : SessionStorage {
            override suspend fun hasSession(): Boolean = false
            override suspend fun clearSession() {
                clearCalled = true
            }
        }

        val repository = DefaultAuthRepository(mockStorage)
        repository.logout()

        assertTrue("logout must call clearSession", clearCalled)
    }

    @Test
    fun `logout clears session before lifecycle invalidation and device recovery hints`() = runTest {
        val events = mutableListOf<String>()
        val storage = object : SessionStorage {
            override suspend fun hasSession(): Boolean = false
            override suspend fun clearSession() {
                events.add("session")
            }
        }
        val repository = DefaultAuthRepository(
            storage,
            lifecycleInvalidation = { events.add("lifecycle") },
            localStateCleanup = { events.add("recovery") }
        )

        repository.logout()

        assertEquals(
            "Auth owns sign-out ordering: credentials first, then durable identity, then non-authoritative hints",
            listOf("session", "lifecycle", "recovery"),
            events
        )
    }

    @Test
    fun `failed recovery hint cleanup is surfaced but credentials stay cleared`() = runTest {
        var sessionActive = true
        var invalidations = 0
        val storage = object : SessionStorage {
            override suspend fun hasSession() = sessionActive
            override suspend fun clearSession() {
                sessionActive = false
            }
        }
        val repository = DefaultAuthRepository(
            storage,
            lifecycleInvalidation = { invalidations++ },
            localStateCleanup = { throw IOException("recovery preferences unavailable") }
        )

        val failure = runCatching { repository.logout() }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertFalse("Credentials must not survive a sign-out attempt", sessionActive)
        assertEquals("Durable identity invalidation still ran", 1, invalidations)
        assertTrue(repository.getSessionState() is SessionState.Unauthenticated)
    }

    @Test
    fun `failed lifecycle invalidation still clears recovery hints`() = runTest {
        var sessionActive = true
        var recoveryCleared = 0
        val storage = object : SessionStorage {
            override suspend fun hasSession() = sessionActive
            override suspend fun clearSession() {
                sessionActive = false
            }
        }
        val repository = DefaultAuthRepository(
            storage,
            lifecycleInvalidation = { throw IOException("lifecycle persistence unavailable") },
            localStateCleanup = { recoveryCleared++ }
        )

        val failure = runCatching { repository.logout() }.exceptionOrNull()

        assertTrue(failure is IOException)
        assertFalse(sessionActive)
        assertEquals(
            "Recovery hints are an independent leak surface and must still be cleared",
            1,
            recoveryCleared
        )
    }
}
