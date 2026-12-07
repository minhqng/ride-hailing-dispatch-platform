package dev.ridehailing.mobile.di

import android.content.Context
import dev.ridehailing.mobile.BuildConfig
import dev.ridehailing.mobile.data.auth.development.DevelopmentIdentityDemo
import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.di.DataModule
import dev.ridehailing.mobile.data.location.DriverLifecycleSessionGrants
import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import dev.ridehailing.mobile.data.notification.DeviceTokenRegistrar
import dev.ridehailing.mobile.data.notification.PushTokenRegistrationCoordinator
import dev.ridehailing.mobile.notification.FirebasePushTokenSource
import dev.ridehailing.mobile.notification.InstallationIdProvider
import dev.ridehailing.mobile.data.remote.client.NoOpRequestCredentialProvider
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.chat.ChatRepository
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverSessionGrants
import dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContextRepository
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferAuthority
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationServicesChecker
import dev.ridehailing.mobile.domain.membership.MembershipRepository
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.QuoteRepository
import dev.ridehailing.mobile.domain.trip.RouteRepository
import dev.ridehailing.mobile.domain.trip.ScheduledRideRepository
import dev.ridehailing.mobile.domain.trip.TripRepository
import dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingSession

/**
 * Application composition container for `:app` (docs/02 §2.3, docs/05D §7.2 D-W03-06).
 * Provides explicit composition root wiring for dependencies without service locator drift (REV-D-02).
 */
interface AppContainer {
    val sessionProvider: SessionProvider
    val authRepository: AuthRepository
    val tripRepository: TripRepository
    val routeRepository: RouteRepository
    val quoteRepository: QuoteRepository
    val scheduledRideRepository: ScheduledRideRepository
    val chatRepository: ChatRepository
    val membershipRepository: MembershipRepository
    val recoveryPreferencesRepository: RecoveryPreferencesRepository
    val transportConfig: TransportConfig
    val driverLocationSource: DriverLocationSource
    val driverLifecycleSessionStore: DriverLifecycleSessionStore
    val driverSessionGrants: DriverSessionGrants
    val locationServicesChecker: LocationServicesChecker
    val driverRepository: DriverRepository
    val driverLocationUploader: DriverLocationUploader
    val driverOfferRepository: DriverOfferRepository
    val driverOfferAuthority: DriverOfferAuthority? get() = null
    val deviceTokenRegistrar: DeviceTokenRegistrar? get() = null
    val pushTokenCoordinator: PushTokenRegistrationCoordinator? get() = null
    val driverAcceptCommands: dev.ridehailing.mobile.domain.driver.offer.DriverAcceptCommands? get() = null
    val driverAcceptContextRepository: dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContextRepository
        get() = dev.ridehailing.mobile.domain.driver.offer.DriverAcceptContextRepository { null }
    /**
     * Process-retained tracking authority. NavHost and every Driver ViewModel
     * must resolve the coordinator through this owner: Activity recreation
     * retains ViewModels but not the Compose composition, so a per-composition
     * coordinator would diverge from the surviving collector.
     */
    val driverTrackingSession: DriverTrackingSession
}

/**
 * Default implementation of [AppContainer] instantiated at application startup.
 * Depends strictly on :data abstractions/factories without directly importing Retrofit or OkHttp types.
 */
class DefaultAppContainer(
    context: Context,
    override val transportConfig: TransportConfig = TransportConfig()
) : AppContainer {
    // The durable lifecycle store is composed first: logout invalidation is
    // wired into the auth repository and the stores guard both the Driver
    // repository and the location source (D-W09-05). No production factory
    // may silently fall back to an in-memory identity.
    override val driverLifecycleSessionStore: DriverLifecycleSessionStore =
        DataModule.createDriverLifecycleSessionStore(context)
    override val driverSessionGrants: DriverSessionGrants =
        DriverLifecycleSessionGrants(driverLifecycleSessionStore)
    override val recoveryPreferencesRepository: RecoveryPreferencesRepository =
        DataModule.createRecoveryPreferencesRepository(context)

    /**
     * Development-only identity demo. It is constructed only for debug builds;
     * all other builds use the production Identity wiring below. The demo
     * password comes from an untracked Gradle property and is never a
     * production credential.
     */
    private val identityDemo = if (transportConfig.isDebug) {
        DevelopmentIdentityDemo.create(
            transportConfig = transportConfig,
            identityBaseUrl = BuildConfig.IDENTITY_BASE_URL,
            demoPassword = BuildConfig.IDENTITY_DEMO_PASSWORD,
            lifecycleSessionStore = driverLifecycleSessionStore,
            lifecycleInvalidation = { driverLifecycleSessionStore.invalidate() },
            localStateCleanup = { recoveryPreferencesRepository.clearAll() }
        )
    } else {
        null
    }

    /**
     * Production Identity wiring. The debug demo keeps its isolated session;
     * every other build uses the real Identity service and app-private token
     * storage. The authenticator refreshes once on a 401 for all gateway
     * repositories.
     */
    private val productionAuth = if (identityDemo == null) {
        DataModule.createProductionAuthRepository(
            context = context,
            config = transportConfig,
            identityBaseUrl = BuildConfig.IDENTITY_BASE_URL,
            lifecycleSessionStore = driverLifecycleSessionStore,
            recoveryPreferencesRepository = recoveryPreferencesRepository,
            preClearCleanup = { pushTokenCoordinator.unregister() }
        )
    } else {
        null
    }

    private val credentials = identityDemo?.credentialProvider
        ?: productionAuth?.credentialProvider
        ?: NoOpRequestCredentialProvider()

    private val authenticator = productionAuth?.authenticator

    override val authRepository: AuthRepository =
        identityDemo?.authRepository
            ?: productionAuth?.authRepository
            ?: DataModule.createAuthRepository(driverLifecycleSessionStore, recoveryPreferencesRepository)
    override val sessionProvider: SessionProvider = authRepository
    override val tripRepository: TripRepository =
        DataModule.createTripRepository(
            transportConfig,
            sessionProvider,
            credentials = credentials,
            authenticator = authenticator
        )
    override val routeRepository: RouteRepository =
        DataModule.createRouteRepository(
            transportConfig,
            credentials = credentials,
            authenticator = authenticator
        )
    override val quoteRepository: QuoteRepository =
        DataModule.createQuoteRepository(
            transportConfig,
            credentials = credentials,
            authenticator = authenticator
        )
    override val scheduledRideRepository: ScheduledRideRepository =
        DataModule.createScheduledRideRepository(
            transportConfig,
            credentials = credentials,
            authenticator = authenticator
        )
    override val chatRepository: ChatRepository =
        DataModule.createChatRepository(
            transportConfig,
            credentials = credentials,
            authenticator = authenticator
        )
    override val membershipRepository: MembershipRepository =
        DataModule.createMembershipRepository(
            transportConfig,
            credentials = credentials,
            authenticator = authenticator
        )
    override val driverLocationSource: DriverLocationSource =
        DataModule.createDriverLocationSource(context, driverLifecycleSessionStore)
    override val locationServicesChecker: LocationServicesChecker =
        DataModule.createLocationServicesChecker(context)
    override val driverRepository: DriverRepository =
        DataModule.createDriverRepository(
            transportConfig,
            driverLocationSource,
            driverLifecycleSessionStore,
            credentials = credentials,
            authenticator = authenticator
        )
    override val driverLocationUploader: DriverLocationUploader =
        DataModule.createDriverLocationUploader(
            transportConfig,
            sessionGrants = driverSessionGrants,
            credentials = credentials,
            authenticator = authenticator
        )
    override val driverOfferRepository: DriverOfferRepository =
        DataModule.createDriverOfferRepository(
            transportConfig,
            sessionProvider,
            driverLifecycleSessionStore,
            credentials = credentials,
            authenticator = authenticator,
            drivers = driverRepository
        )
    override val driverOfferAuthority: DriverOfferAuthority? =
        driverOfferRepository as? DriverOfferAuthority
    override val driverAcceptContextRepository: DriverAcceptContextRepository =
        (driverOfferRepository as? DriverAcceptContextRepository)
            ?: DriverAcceptContextRepository { null }
    override val deviceTokenRegistrar: DeviceTokenRegistrar =
        DataModule.createDeviceTokenRegistrar(transportConfig, credentials)
    /**
     * Process-retained token lifecycle. The installation id survives token
     * refreshes/process restarts; registration is idempotent in-process.
     */
    override val pushTokenCoordinator: PushTokenRegistrationCoordinator =
        PushTokenRegistrationCoordinator(
            installationId = InstallationIdProvider(context).id,
            tokenSource = FirebasePushTokenSource(),
            registrar = deviceTokenRegistrar
        )
    override val driverAcceptCommands = DataModule.createDriverAcceptCommands(
        context, transportConfig, sessionProvider, driverLifecycleSessionStore, driverRepository, tripRepository,
        credentials = credentials,
        authenticator = authenticator
    )
    override val driverTrackingSession: DriverTrackingSession =
        DriverTrackingSession(
            locationSource = driverLocationSource,
            uploader = driverLocationUploader,
            sessionGrants = driverSessionGrants
        )
}
