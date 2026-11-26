package dev.ridehailing.mobile.data.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import dev.ridehailing.mobile.data.auth.DefaultAuthRepository
import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.local.datastore.DataStoreRecoveryPreferencesRepository
import dev.ridehailing.mobile.data.location.AndroidLocationServicesChecker
import dev.ridehailing.mobile.data.location.AndroidLocationSource
import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import dev.ridehailing.mobile.data.remote.api.TripApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.trip.FixtureTripRepository
import dev.ridehailing.mobile.data.trip.RealTripRepository
import dev.ridehailing.mobile.data.trip.TripEventClient
import dev.ridehailing.mobile.data.driver.FixtureDriverRepository
import dev.ridehailing.mobile.data.driver.RealDriverRepository
import dev.ridehailing.mobile.data.driver.UnavailableDriverRepository
import dev.ridehailing.mobile.data.location.FixtureDriverLocationUploader
import dev.ridehailing.mobile.data.location.RealDriverLocationUploader
import dev.ridehailing.mobile.data.location.UnavailableDriverLocationUploader
import dev.ridehailing.mobile.data.remote.api.DriverApiService
import dev.ridehailing.mobile.data.driver.offer.FixtureDriverOfferRepository
import dev.ridehailing.mobile.data.driver.offer.LifecycleDriverAcceptAuthority
import dev.ridehailing.mobile.data.driver.offer.LifecycleDriverOfferSessionSource
import dev.ridehailing.mobile.data.driver.offer.RealDriverOfferRepository
import dev.ridehailing.mobile.data.driver.offer.UnavailableDriverOfferRepository
import dev.ridehailing.mobile.data.notification.DeviceTokenRegistrar
import dev.ridehailing.mobile.data.notification.HttpDeviceTokenRegistrar
import dev.ridehailing.mobile.data.remote.client.NoOpRequestCredentialProvider
import dev.ridehailing.mobile.data.remote.client.RequestCredentialProvider
import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverSessionGrants
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationServicesChecker
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository

private val Context.recoveryPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "recovery_preferences"
)
private val Context.driverLifecyclePreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "driver_lifecycle_session"
)
private val Context.driverAcceptPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(name = "driver_accept")

/**
 * Data layer factory boundary (docs/02 §2.6).
 * Encapsulates concrete HTTP client, Retrofit, and DataStore creation so that
 * :app and :presentation do not import transport or network libraries directly.
 */
object DataModule {
    fun createDriverAcceptCommands(
        context: Context,
        config: TransportConfig,
        sessionProvider: dev.ridehailing.mobile.domain.auth.SessionProvider,
        store: DriverLifecycleSessionStore,
        drivers: DriverRepository,
        trips: TripRepository,
        credentials: dev.ridehailing.mobile.data.remote.client.RequestCredentialProvider =
            dev.ridehailing.mobile.data.remote.client.NoOpRequestCredentialProvider()
    ): dev.ridehailing.mobile.domain.driver.offer.DriverAcceptCommands {
        val client = HttpClientFactory.createOkHttpClient(config, credentialProvider = credentials).newBuilder().retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
        val api = HttpClientFactory.createRetrofit(config, client).create(DriverApiService::class.java)
        return dev.ridehailing.mobile.data.driver.offer.RealDriverAcceptCommands(
            api, dev.ridehailing.mobile.data.driver.offer.LifecycleDriverAcceptAuthority(sessionProvider, store, credentials),
            dev.ridehailing.mobile.data.driver.offer.DataStoreDriverAcceptAttemptStore(context.driverAcceptPreferencesDataStore),
            drivers, trips
        )
    }


    fun createAuthRepository(
        lifecycleSessionStore: DriverLifecycleSessionStore,
        recoveryPreferencesRepository: RecoveryPreferencesRepository? = null
    ): AuthRepository {
        // Logout must invalidate the durable Driver lifecycle generation
        // (D-W09-05): stale account callbacks may not acquire a new command
        // identity after an account switch. Wiring is mandatory so the
        // invalidation hook cannot be silently dropped in production.
        // Recovery/presentation hints are device-global, not account-scoped;
        // the auth owner clears them so a later account never observes the
        // previous account's recovery pointer or role hint.
        return DefaultAuthRepository(
            lifecycleInvalidation = { lifecycleSessionStore.invalidate() },
            localStateCleanup = { recoveryPreferencesRepository?.clearAll() }
        )
    }

    fun createTripRepository(config: TransportConfig,
        sessionProvider: SessionProvider? = null,
        credentials: RequestCredentialProvider = NoOpRequestCredentialProvider()): TripRepository {
        // Only permit fixtures in explicit debug mode when configured (docs/05D §7.2 D-W03-06).
        // Release builds strictly require real repository wiring (ARCH-RH-004).
        return if (config.isDebug && config.useFixtures) {
            FixtureTripRepository()
        } else {
            val okHttpClient = HttpClientFactory.createOkHttpClient(config, credentialProvider = credentials)
            val retrofit = HttpClientFactory.createRetrofit(config, okHttpClient)
            val tripApi = retrofit.create(TripApiService::class.java)
            RealTripRepository(tripApi, {
                val state = sessionProvider?.getSessionState()
                state is dev.ridehailing.mobile.domain.auth.SessionState.Authenticated &&
                    state.role == dev.ridehailing.mobile.domain.auth.UserRole.DRIVER
            }, TripEventClient(okHttpClient, config.gatewayBaseUrl))
        }
    }

    fun createDriverRepository(
        config: TransportConfig,
        locationSource: DriverLocationSource? = null,
        lifecycleSessionStore: DriverLifecycleSessionStore? = null,
        credentials: RequestCredentialProvider = NoOpRequestCredentialProvider()
    ): DriverRepository {
        // Enforces ARCH-RH-004: Release builds never bind fixtures.
        // The W05 Driver HTTP seam is mapped, so production binds the real
        // repository; Unavailable* adapters are retained for explicit
        // fallback only and are no longer the default.
        if (config.isDebug && config.useFixtures) {
            return FixtureDriverRepository()
        }
        // D-W09-05: production driver commands must allocate session and
        // sequence identities from the durable DataStore-backed session
        // store. A null store would silently fall back to an in-memory
        // counter that resets on process restart; production wiring must
        // pass the durable store instead of inheriting that fallback.
        val store = lifecycleSessionStore
            ?: throw IllegalStateException(
                "Production driver repository requires a durable DriverLifecycleSessionStore."
            )
        val okHttpClient = HttpClientFactory.createOkHttpClient(config, credentialProvider = credentials)
        val retrofit = HttpClientFactory.createRetrofit(config, okHttpClient)
        val driverApi = retrofit.create(DriverApiService::class.java)
        return RealDriverRepository(driverApi, locationSource, store)
    }

    fun createDriverLocationUploader(
        config: TransportConfig,
        sessionGrants: DriverSessionGrants? = null,
        credentials: RequestCredentialProvider = NoOpRequestCredentialProvider()
    ): DriverLocationUploader {
        return if (config.isDebug && config.useFixtures) {
            FixtureDriverLocationUploader()
        } else {
            val okHttpClient = HttpClientFactory.createOkHttpClient(config, credentialProvider = credentials)
            val retrofit = HttpClientFactory.createRetrofit(config, okHttpClient)
            val driverApi = retrofit.create(DriverApiService::class.java)
            RealDriverLocationUploader(driverApi, sessionGrants = sessionGrants)
        }
    }

    fun createDriverOfferRepository(
        config: TransportConfig,
        sessionProvider: SessionProvider? = null,
        store: DriverLifecycleSessionStore? = null,
        credentials: RequestCredentialProvider = NoOpRequestCredentialProvider()
    ): DriverOfferRepository {
        // Fixtures remain debug-only; the production current-offer wire is now
        // mapped, so release and normal debug bind the real repository.
        if (config.isDebug && config.useFixtures) {
            return FixtureDriverOfferRepository()
        }
        val sessions = store
            ?: throw IllegalStateException(
                "Production Driver offer repository requires a durable DriverLifecycleSessionStore."
            )
        val session = sessionProvider
            ?: throw IllegalStateException(
                "Production Driver offer repository requires a SessionProvider."
            )
        val okHttpClient = HttpClientFactory.createOkHttpClient(config, credentialProvider = credentials)
        val retrofit = HttpClientFactory.createRetrofit(config, okHttpClient)
        val driverApi = retrofit.create(DriverApiService::class.java)
        return RealDriverOfferRepository(
            api = driverApi,
            authority = LifecycleDriverAcceptAuthority(session, sessions, credentials),
            sessions = LifecycleDriverOfferSessionSource(sessions)
        )
    }

    fun createDeviceTokenRegistrar(
        config: TransportConfig,
        credentials: RequestCredentialProvider = NoOpRequestCredentialProvider()
    ): DeviceTokenRegistrar = HttpDeviceTokenRegistrar(config, credentials)

    fun createRecoveryPreferencesRepository(context: Context): RecoveryPreferencesRepository {
        return DataStoreRecoveryPreferencesRepository(context.recoveryPreferencesDataStore)
    }

    fun createLocationServicesChecker(context: Context): LocationServicesChecker {
        return AndroidLocationServicesChecker(context)
    }

    fun createDriverLifecycleSessionStore(context: Context): DriverLifecycleSessionStore {
        return DriverLifecycleSessionStore(context.driverLifecyclePreferencesDataStore)
    }

    fun createDriverLocationSource(
        context: Context,
        lifecycleSessionStore: DriverLifecycleSessionStore? = null
    ): DriverLocationSource {
        // D-W09-05: production location minting must allocate identities
        // from the durable store so a stale account callback can never mint
        // the new account's session or sequence. A null store would silently
        // fall back to an in-memory per-sample counter; production wiring
        // must pass the durable store.
        val store = lifecycleSessionStore
            ?: throw IllegalStateException(
                "Production driver location source requires a durable DriverLifecycleSessionStore."
            )
        return AndroidLocationSource(context, store)
    }
}
