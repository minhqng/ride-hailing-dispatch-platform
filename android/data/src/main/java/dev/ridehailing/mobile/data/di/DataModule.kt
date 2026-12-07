package dev.ridehailing.mobile.data.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import dev.ridehailing.mobile.data.auth.AuthRefreshAuthenticator
import dev.ridehailing.mobile.data.auth.AuthSessionManager
import dev.ridehailing.mobile.data.auth.AuthorizationRefresher
import dev.ridehailing.mobile.data.auth.DataStoreAuthTokenStore
import dev.ridehailing.mobile.data.auth.ProductionAuthApi
import dev.ridehailing.mobile.data.auth.ProductionAuthRepository
import dev.ridehailing.mobile.data.auth.ProductionRequestCredentialProvider
import dev.ridehailing.mobile.data.auth.authTokenDataStore
import dev.ridehailing.mobile.data.auth.DefaultAuthRepository
import dev.ridehailing.mobile.data.chat.ChatApiService
import dev.ridehailing.mobile.data.chat.RealChatRepository
import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.local.datastore.DataStoreRecoveryPreferencesRepository
import dev.ridehailing.mobile.data.location.AndroidLocationServicesChecker
import dev.ridehailing.mobile.data.location.AndroidLocationSource
import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import dev.ridehailing.mobile.data.membership.MembershipApiService
import dev.ridehailing.mobile.data.membership.RealMembershipRepository
import dev.ridehailing.mobile.data.quote.QuoteApiService
import dev.ridehailing.mobile.data.quote.RealQuoteRepository
import dev.ridehailing.mobile.data.scheduled.RealScheduledRideRepository
import dev.ridehailing.mobile.data.scheduled.ScheduledRideApiService
import dev.ridehailing.mobile.data.remote.api.TripApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.routing.RealRouteRepository
import dev.ridehailing.mobile.data.routing.RoutingApiService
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
import dev.ridehailing.mobile.domain.chat.ChatRepository
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverSessionGrants
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationServicesChecker
import dev.ridehailing.mobile.domain.membership.MembershipRepository
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.QuoteRepository
import dev.ridehailing.mobile.domain.trip.RouteRepository
import dev.ridehailing.mobile.domain.trip.ScheduledRideRepository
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
            dev.ridehailing.mobile.data.remote.client.NoOpRequestCredentialProvider(),
        authenticator: AuthorizationRefresher? = null
    ): dev.ridehailing.mobile.domain.driver.offer.DriverAcceptCommands {
        val client = authenticatedClient(config, credentials, authenticator)
            .newBuilder().retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
        val api = HttpClientFactory.createRetrofit(config, client).create(DriverApiService::class.java)
        return dev.ridehailing.mobile.data.driver.offer.RealDriverAcceptCommands(
            api, dev.ridehailing.mobile.data.driver.offer.LifecycleDriverAcceptAuthority(sessionProvider, store, credentials),
            dev.ridehailing.mobile.data.driver.offer.DataStoreDriverAcceptAttemptStore(context.driverAcceptPreferencesDataStore),
            drivers, trips
        )
    }


    /**
     * Production Identity wiring. The same [AuthSessionManager] backs the
     * repository, the credential provider and the one-shot 401 authenticator,
     * so there is exactly one refresh owner for the process.
     */
    fun createProductionAuthRepository(
        context: Context,
        config: TransportConfig,
        identityBaseUrl: String,
        lifecycleSessionStore: DriverLifecycleSessionStore,
        recoveryPreferencesRepository: RecoveryPreferencesRepository? = null,
        preClearCleanup: (suspend () -> Unit)? = null
    ): ProductionAuthWiring {
        require(identityBaseUrl.startsWith("http://") || identityBaseUrl.startsWith("https://")) {
            "identityBaseUrl must be an absolute HTTP(S) URL."
        }
        val identityConfig = config.copy(gatewayBaseUrl = identityBaseUrl.trimEnd('/') + "/")
        // The auth calls themselves must not run through the refreshing client:
        // refresh/logout already own their Authorization header and a 401 there
        // is terminal, not a signal to rotate again.
        val authClient = HttpClientFactory.createOkHttpClient(identityConfig)
        val api = HttpClientFactory.createRetrofit(identityConfig, authClient)
            .create(ProductionAuthApi::class.java)
        val manager = AuthSessionManager(
            tokenStore = DataStoreAuthTokenStore(context.authTokenDataStore),
            api = api
        )
        return ProductionAuthWiring(
            authRepository = ProductionAuthRepository(
                api = api,
                manager = manager,
                lifecycleInvalidation = { lifecycleSessionStore.invalidate() },
                localStateCleanup = { recoveryPreferencesRepository?.clearAll() },
                preClearCleanup = preClearCleanup
            ),
            credentialProvider = ProductionRequestCredentialProvider(manager, lifecycleSessionStore),
            authenticator = AuthorizationRefresher(AuthRefreshAuthenticator(manager))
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
        credentials: RequestCredentialProvider = NoOpRequestCredentialProvider(),
        authenticator: AuthorizationRefresher? = null): TripRepository {
        // Only permit fixtures in explicit debug mode when configured (docs/05D §7.2 D-W03-06).
        // Release builds strictly require real repository wiring (ARCH-RH-004).
        return if (config.isDebug && config.useFixtures) {
            FixtureTripRepository()
        } else {
            val okHttpClient = authenticatedClient(config, credentials, authenticator)
            val retrofit = HttpClientFactory.createRetrofit(config, okHttpClient)
            val tripApi = retrofit.create(TripApiService::class.java)
            RealTripRepository(tripApi, {
                val state = sessionProvider?.getSessionState()
                state is dev.ridehailing.mobile.domain.auth.SessionState.Authenticated &&
                    state.role == dev.ridehailing.mobile.domain.auth.UserRole.DRIVER
            }, TripEventClient(
                okHttpClient,
                config.gatewayBaseUrl,
                readTimeoutSeconds = config.eventStreamReadTimeoutSeconds
            ))
        }
    }

    /**
     * Road routing through the authenticated Gateway Valhalla proxy. Uses the
     * same gateway base URL, credential provider, authenticator and Retrofit
     * stack as RealTripRepository; a routing failure stays a failure so the map
     * keeps its markers without drawing a straight-line fallback.
     */
    fun createRouteRepository(
        config: TransportConfig,
        credentials: RequestCredentialProvider = NoOpRequestCredentialProvider(),
        authenticator: AuthorizationRefresher? = null
    ): RouteRepository {
        val okHttpClient = authenticatedClient(config, credentials, authenticator)
        val retrofit = HttpClientFactory.createRetrofit(config, okHttpClient)
        return RealRouteRepository(retrofit.create(RoutingApiService::class.java))
    }

    /**
     * Rider quote pricing. Uses exactly the same gateway base URL, credential
     * provider, authenticator and Retrofit stack as RealTripRepository; quote
     * creation is an authenticated but non-mutating pricing read.
     */
    fun createQuoteRepository(
        config: TransportConfig,
        credentials: RequestCredentialProvider = NoOpRequestCredentialProvider(),
        authenticator: AuthorizationRefresher? = null
    ): QuoteRepository {
        val okHttpClient = authenticatedClient(config, credentials, authenticator)
        val retrofit = HttpClientFactory.createRetrofit(config, okHttpClient)
        return RealQuoteRepository(retrofit.create(QuoteApiService::class.java))
    }

    /**
     * Rider scheduled rides. Same authenticated gateway stack as the Trip
     * repository: creation/cancellation are mutating commands; the list read
     * carries only server-owned PENDING/DISPATCHED rows.
     */
    fun createScheduledRideRepository(
        config: TransportConfig,
        credentials: RequestCredentialProvider = NoOpRequestCredentialProvider(),
        authenticator: AuthorizationRefresher? = null
    ): ScheduledRideRepository {
        val okHttpClient = authenticatedClient(config, credentials, authenticator)
        val retrofit = HttpClientFactory.createRetrofit(config, okHttpClient)
        return RealScheduledRideRepository(retrofit.create(ScheduledRideApiService::class.java))
    }

    /**
     * Trip chat. Uses exactly the same gateway base URL, credential provider,
     * authenticator and Retrofit stack as the Trip repository. Reads, sends,
     * read receipts and unread counts are authorized by the authenticated
     * Rider/Driver session.
     */
    fun createChatRepository(
        config: TransportConfig,
        credentials: RequestCredentialProvider = NoOpRequestCredentialProvider(),
        authenticator: AuthorizationRefresher? = null
    ): ChatRepository {
        val okHttpClient = authenticatedClient(config, credentials, authenticator)
        val retrofit = HttpClientFactory.createRetrofit(config, okHttpClient)
        return RealChatRepository(retrofit.create(ChatApiService::class.java))
    }

    /**
     * Rider membership read. Uses the same gateway base URL, credential
     * provider, authenticator and Retrofit stack as the Trip repository; the
     * endpoint is read-only and carries Rider authorization.
     */
    fun createMembershipRepository(
        config: TransportConfig,
        credentials: RequestCredentialProvider = NoOpRequestCredentialProvider(),
        authenticator: AuthorizationRefresher? = null
    ): MembershipRepository {
        val okHttpClient = authenticatedClient(config, credentials, authenticator)
        val retrofit = HttpClientFactory.createRetrofit(config, okHttpClient)
        return RealMembershipRepository(retrofit.create(MembershipApiService::class.java))
    }

    fun createDriverRepository(
        config: TransportConfig,
        locationSource: DriverLocationSource? = null,
        lifecycleSessionStore: DriverLifecycleSessionStore? = null,
        credentials: RequestCredentialProvider = NoOpRequestCredentialProvider(),
        authenticator: AuthorizationRefresher? = null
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
        val okHttpClient = authenticatedClient(config, credentials, authenticator)
        val retrofit = HttpClientFactory.createRetrofit(config, okHttpClient)
        val driverApi = retrofit.create(DriverApiService::class.java)
        return RealDriverRepository(driverApi, locationSource, store)
    }

    fun createDriverLocationUploader(
        config: TransportConfig,
        sessionGrants: DriverSessionGrants? = null,
        credentials: RequestCredentialProvider = NoOpRequestCredentialProvider(),
        authenticator: AuthorizationRefresher? = null
    ): DriverLocationUploader {
        return if (config.isDebug && config.useFixtures) {
            FixtureDriverLocationUploader()
        } else {
            val okHttpClient = authenticatedClient(config, credentials, authenticator)
            val retrofit = HttpClientFactory.createRetrofit(config, okHttpClient)
            val driverApi = retrofit.create(DriverApiService::class.java)
            RealDriverLocationUploader(driverApi, sessionGrants = sessionGrants)
        }
    }

    fun createDriverOfferRepository(
        config: TransportConfig,
        sessionProvider: SessionProvider? = null,
        store: DriverLifecycleSessionStore? = null,
        credentials: RequestCredentialProvider = NoOpRequestCredentialProvider(),
        authenticator: AuthorizationRefresher? = null,
        drivers: DriverRepository? = null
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
        val okHttpClient = authenticatedClient(config, credentials, authenticator)
        val retrofit = HttpClientFactory.createRetrofit(config, okHttpClient)
        val driverApi = retrofit.create(DriverApiService::class.java)
        return RealDriverOfferRepository(
            api = driverApi,
            authority = LifecycleDriverAcceptAuthority(session, sessions, credentials),
            sessions = LifecycleDriverOfferSessionSource(sessions),
            ensureGrant = drivers?.let { repository ->
                {
                    repository.recoverSession().isSuccess && sessions.snapshot() != null
                }
            }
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

    private fun authenticatedClient(
        config: TransportConfig,
        credentials: RequestCredentialProvider,
        authenticator: AuthorizationRefresher?
    ): okhttp3.OkHttpClient {
        val base = HttpClientFactory.createOkHttpClient(config, credentialProvider = credentials)
        return if (authenticator == null) base
        else base.newBuilder().authenticator(authenticator.authenticator).build()
    }
}

/** Production Identity composition result. One refresh owner per process. */
class ProductionAuthWiring(
    val authRepository: AuthRepository,
    val credentialProvider: RequestCredentialProvider,
    val authenticator: AuthorizationRefresher
)
