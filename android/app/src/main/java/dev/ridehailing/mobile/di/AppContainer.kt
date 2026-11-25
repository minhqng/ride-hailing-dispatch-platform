package dev.ridehailing.mobile.di

import android.content.Context
import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.di.DataModule
import dev.ridehailing.mobile.data.location.DriverLifecycleSessionGrants
import dev.ridehailing.mobile.data.location.DriverLifecycleSessionStore
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverSessionGrants
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationServicesChecker
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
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
    val recoveryPreferencesRepository: RecoveryPreferencesRepository
    val transportConfig: TransportConfig
    val driverLocationSource: DriverLocationSource
    val driverLifecycleSessionStore: DriverLifecycleSessionStore
    val driverSessionGrants: DriverSessionGrants
    val locationServicesChecker: LocationServicesChecker
    val driverRepository: DriverRepository
    val driverLocationUploader: DriverLocationUploader
    val driverOfferRepository: DriverOfferRepository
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
    override val authRepository: AuthRepository =
        DataModule.createAuthRepository(driverLifecycleSessionStore, recoveryPreferencesRepository)
    override val sessionProvider: SessionProvider = authRepository
    override val tripRepository: TripRepository = DataModule.createTripRepository(transportConfig, sessionProvider)
    override val driverLocationSource: DriverLocationSource =
        DataModule.createDriverLocationSource(context, driverLifecycleSessionStore)
    override val locationServicesChecker: LocationServicesChecker =
        DataModule.createLocationServicesChecker(context)
    override val driverRepository: DriverRepository =
        DataModule.createDriverRepository(transportConfig, driverLocationSource, driverLifecycleSessionStore)
    override val driverLocationUploader: DriverLocationUploader =
        DataModule.createDriverLocationUploader(transportConfig, sessionGrants = driverSessionGrants)
    override val driverOfferRepository: DriverOfferRepository =
        DataModule.createDriverOfferRepository(transportConfig)
    override val driverAcceptCommands = DataModule.createDriverAcceptCommands(
        context, transportConfig, sessionProvider, driverLifecycleSessionStore, driverRepository, tripRepository
    )
    override val driverTrackingSession: DriverTrackingSession =
        DriverTrackingSession(
            locationSource = driverLocationSource,
            uploader = driverLocationUploader,
            sessionGrants = driverSessionGrants
        )
}
