package dev.ridehailing.mobile

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.core.okio.OkioStorage
import okio.FileSystem
import okio.Path.Companion.toPath
import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.di.DataModule
import dev.ridehailing.mobile.data.driver.FixtureDriverRepository
import dev.ridehailing.mobile.data.driver.RealDriverRepository
import dev.ridehailing.mobile.data.driver.offer.FixtureDriverOfferRepository
import dev.ridehailing.mobile.data.driver.offer.RealDriverOfferRepository
import dev.ridehailing.mobile.data.driver.offer.UnavailableDriverOfferRepository
import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import dev.ridehailing.mobile.data.location.FixtureDriverLocationUploader
import dev.ridehailing.mobile.data.location.RealDriverLocationUploader
import dev.ridehailing.mobile.data.trip.FixtureTripRepository
import dev.ridehailing.mobile.data.trip.RealTripRepository
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AppContainerWiringTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val dataStoreScopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        dataStoreScopes.forEach { it.cancel() }
        dataStoreScopes.clear()
    }

    /**
     * Real file-backed preferences; Okio provides atomic replacement on the host JVM as well as Android.
     */
    private fun createLifecycleStore(): DriverLifecycleSessionStore {
        val scope = CoroutineScope(Dispatchers.IO + Job())
        dataStoreScopes.add(scope)
        val file = File(tempFolder.newFolder(), "wiring_${System.nanoTime()}.preferences_pb")
        return DriverLifecycleSessionStore(
            PreferenceDataStoreFactory.create(
                storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer, producePath = { file.absolutePath.toPath() }),
                scope = scope
            )
        )
    }

    @Test
    fun `debug build with useFixtures true binds FixtureTripRepository`() {
        val config = TransportConfig(
            isDebug = true,
            useFixtures = true
        )
        val repository = DataModule.createTripRepository(config)
        assertTrue(
            "Debug build with useFixtures=true should bind FixtureTripRepository",
            repository is FixtureTripRepository
        )
    }

    @Test
    fun `debug build with useFixtures false binds RealTripRepository`() {
        val config = TransportConfig(
            gatewayBaseUrl = "http://10.0.2.2:8080/",
            isDebug = true,
            useFixtures = false
        )
        val repository = DataModule.createTripRepository(config)
        assertTrue(
            "Debug build with useFixtures=false should bind RealTripRepository",
            repository is RealTripRepository
        )
    }

    @Test
    fun `release build NEVER binds FixtureTripRepository even if useFixtures is true`() {
        // Enforces ARCH-RH-004 / D-W03-06: release builds must never accidentally ship with fixtures
        val config = TransportConfig(
            gatewayBaseUrl = "http://10.0.2.2:8080/",
            isDebug = false,
            useFixtures = true
        )
        val repository = DataModule.createTripRepository(config)
        assertTrue(
            "Release builds must strictly bind RealTripRepository and ignore useFixtures=true",
            repository is RealTripRepository
        )
    }

    @Test
    fun `auth repository provides fail-closed session contract`() = runTest {
        val authRepo = DataModule.createAuthRepository(createLifecycleStore())
        assertNotNull(authRepo)
        val sessionState = authRepo.getSessionState()
        assertTrue(
            "Auth repository must fail closed to Unauthenticated",
            sessionState is dev.ridehailing.mobile.domain.auth.SessionState.Unauthenticated
        )
    }

    @Test
    fun `logout invalidates the durable driver lifecycle generation`() = runTest {
        // D-W09-05: logout hooks must invalidate the durable lifecycle
        // generation so stale account callbacks cannot mint a new command
        // identity for the next authenticated account.
        val store = createLifecycleStore()
        store.bindAuthenticatedDriver("driver-A")
        assertEquals(1L, store.currentGeneration())
        val authRepo = DataModule.createAuthRepository(store)
        authRepo.logout()
        assertEquals(2L, store.currentGeneration())
        val failure = assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking { store.nextCommandIdentity() }
        }
        assertTrue(
            "Stale identity acquisition after logout must fail closed.",
            failure.message?.contains("No authenticated Driver lifecycle session is bound") == true
        )
    }

    @Test
    fun `logout clears device global recovery hints through the single auth owner`() = runTest {
        // N18: recovery pointers/role hints are not account-scoped. They must
        // be cleared by logout so a later account can never observe the
        // previous account's recovery state.
        var cleared = 0
        val recovery = object : RecoveryPreferencesRepository {
            override val activeTripId: Flow<String?> = MutableStateFlow("trip-old-account")
            override val lastRole: Flow<String?> = MutableStateFlow("RIDER")
            override val safeUiPreference: Flow<String?> = MutableStateFlow("HOME")
            override suspend fun setActiveTripId(tripId: String?) {}
            override suspend fun setLastRole(role: String?) {}
            override suspend fun setSafeUiPreference(preference: String?) {}
            override suspend fun clearActiveTripId() {}
            override suspend fun clearAll() {
                cleared++
            }
        }
        val authRepo = DataModule.createAuthRepository(createLifecycleStore(), recovery)

        authRepo.logout()

        assertEquals("Sign-out must clear recovery hints exactly once", 1, cleared)
    }

    @Test
    fun `transportConfig constructor defaults to isDebug false for fail-closed security`() {
        val config = TransportConfig()
        org.junit.Assert.assertFalse(
            "TransportConfig must fail closed with isDebug == false by default",
            config.isDebug
        )
    }

    @Test
    fun `default TransportConfig binds RealTripRepository by default`() {
        val defaultConfig = TransportConfig()
        val repository = DataModule.createTripRepository(defaultConfig)
        assertTrue(
            "Default TransportConfig must strictly bind RealTripRepository without fixtures",
            repository is RealTripRepository
        )
    }

    @Test
    fun `custom TransportConfig preserves explicit isDebug setting`() {
        val debugConfig = TransportConfig(isDebug = true)
        assertTrue("Explicit isDebug=true must be preserved", debugConfig.isDebug)

        val releaseConfig = TransportConfig(isDebug = false)
        org.junit.Assert.assertFalse("Explicit isDebug=false must be preserved", releaseConfig.isDebug)
    }

    @Test
    fun `debug build with useFixtures true binds FixtureDriverRepository and FixtureDriverLocationUploader`() {
        val config = TransportConfig(
            isDebug = true,
            useFixtures = true
        )
        val driverRepo = DataModule.createDriverRepository(config)
        val uploader = DataModule.createDriverLocationUploader(config)
        val offerRepo = DataModule.createDriverOfferRepository(config)
        assertTrue(
            "Debug build with useFixtures=true should bind FixtureDriverRepository",
            driverRepo is FixtureDriverRepository
        )
        assertTrue(
            "Debug build with useFixtures=true should bind FixtureDriverLocationUploader",
            uploader is FixtureDriverLocationUploader
        )
        assertTrue(
            "Debug build with useFixtures=true should bind FixtureDriverOfferRepository",
            offerRepo is FixtureDriverOfferRepository
        )
    }

    @Test
    fun `debug build with useFixtures false binds RealDriverRepository and RealDriverLocationUploader`() {
        val config = TransportConfig(
            gatewayBaseUrl = "http://10.0.2.2:8080/",
            isDebug = true,
            useFixtures = false
        )
        val store = createLifecycleStore()
        val session = DataModule.createAuthRepository(store)
        val driverRepo = DataModule.createDriverRepository(
            config,
            lifecycleSessionStore = store
        )
        val uploader = DataModule.createDriverLocationUploader(config)
        val offerRepo = DataModule.createDriverOfferRepository(
            config,
            sessionProvider = session,
            store = store
        )
        assertTrue(
            "Debug build with useFixtures=false should bind RealDriverRepository now that the W05 Driver HTTP seam is mapped",
            driverRepo is RealDriverRepository
        )
        assertTrue(
            "Debug build with useFixtures=false should bind RealDriverLocationUploader now that the W05 telemetry route is mapped",
            uploader is RealDriverLocationUploader
        )
        assertTrue(
            "Debug build with useFixtures=false should bind RealDriverOfferRepository now that the offer wire is mapped",
            offerRepo is RealDriverOfferRepository
        )
    }

    @Test
    fun `release build NEVER binds fixtures even if useFixtures is true`() {
        // Enforces ARCH-RH-004: release builds must never accidentally ship with fixtures
        val config = TransportConfig(
            isDebug = false,
            useFixtures = true
        )
        val store = createLifecycleStore()
        val session = DataModule.createAuthRepository(store)
        val driverRepo = DataModule.createDriverRepository(
            config,
            lifecycleSessionStore = store
        )
        val uploader = DataModule.createDriverLocationUploader(config)
        val offerRepo = DataModule.createDriverOfferRepository(
            config,
            sessionProvider = session,
            store = store
        )
        assertTrue(
            "Release builds must strictly bind RealDriverRepository and ignore useFixtures=true",
            driverRepo is RealDriverRepository
        )
        assertTrue(
            "Release builds must strictly bind RealDriverLocationUploader and ignore useFixtures=true",
            uploader is RealDriverLocationUploader
        )
        assertTrue(
            "Release builds must strictly bind RealDriverOfferRepository and ignore useFixtures=true",
            offerRepo is RealDriverOfferRepository
        )
    }

    @Test
    fun `default TransportConfig binds real driver repository and uploader by default`() {
        val defaultConfig = TransportConfig()
        val store = createLifecycleStore()
        val session = DataModule.createAuthRepository(store)
        val driverRepo = DataModule.createDriverRepository(
            defaultConfig,
            lifecycleSessionStore = store
        )
        val uploader = DataModule.createDriverLocationUploader(defaultConfig)
        val offerRepo = DataModule.createDriverOfferRepository(
            defaultConfig,
            sessionProvider = session,
            store = store
        )
        assertTrue(
            "Default TransportConfig must bind RealDriverRepository now that the W05 Driver HTTP seam is mapped",
            driverRepo is RealDriverRepository
        )
        assertTrue(
            "Default TransportConfig must bind RealDriverLocationUploader now that the W05 telemetry route is mapped",
            uploader is RealDriverLocationUploader
        )
        assertTrue(
            "Default TransportConfig must bind RealDriverOfferRepository now that the offer wire is mapped",
            offerRepo is RealDriverOfferRepository
        )
    }

    @Test
    fun `production driver repository factory without durable lifecycle store fails closed`() {
        // D-W09-05: real-transport production wiring must never silently fall
        // back to an in-memory sequence counter; a missing durable store is a
        // wiring error, not a feature.
        val config = TransportConfig(gatewayBaseUrl = "http://10.0.2.2:8080/")
        val failure = assertThrows(IllegalStateException::class.java) {
            DataModule.createDriverRepository(
                config,
                locationSource = null,
                lifecycleSessionStore = null
            )
        }
        assertTrue(
            failure.message?.contains("durable DriverLifecycleSessionStore") == true
        )
    }

    @Test
    fun `production driver location source factory without durable lifecycle store fails closed`() {
        // D-W09-05: the same durable-store requirement holds for the real
        // location source; a null store would mint per-sample identities in
        // memory without any invalidation boundary.
        val failure = assertThrows(IllegalStateException::class.java) {
            DataModule.createDriverLocationSource(
                android.content.ContextWrapper(null),
                lifecycleSessionStore = null
            )
        }
        assertTrue(
            failure.message?.contains("durable DriverLifecycleSessionStore") == true
        )
    }

    @Test
    fun `AppContainer interface declares driverOfferRepository property`() {
        val hasDriverOfferRepo = AppContainer::class.java.methods.any {
            it.name == "getDriverOfferRepository"
        }
        assertTrue("AppContainer must expose driverOfferRepository", hasDriverOfferRepo)
    }
}
