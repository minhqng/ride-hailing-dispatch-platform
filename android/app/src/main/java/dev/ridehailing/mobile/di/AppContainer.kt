package dev.ridehailing.mobile.di

import android.content.Context
import dev.ridehailing.mobile.data.config.TransportConfig
import dev.ridehailing.mobile.data.di.DataModule
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.auth.SessionProvider
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationServicesChecker
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository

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
    val locationServicesChecker: LocationServicesChecker
    val driverRepository: DriverRepository
    val driverLocationUploader: DriverLocationUploader
    val driverOfferRepository: DriverOfferRepository
}

/**
 * Default implementation of [AppContainer] instantiated at application startup.
 * Depends strictly on :data abstractions/factories without directly importing Retrofit or OkHttp types.
 */
class DefaultAppContainer(
    context: Context,
    override val transportConfig: TransportConfig = TransportConfig()
) : AppContainer {
    override val authRepository: AuthRepository = DataModule.createAuthRepository()
    override val sessionProvider: SessionProvider = authRepository
    override val tripRepository: TripRepository = DataModule.createTripRepository(transportConfig)
    override val recoveryPreferencesRepository: RecoveryPreferencesRepository =
        DataModule.createRecoveryPreferencesRepository(context)
    override val driverLocationSource: DriverLocationSource =
        DataModule.createDriverLocationSource(context)
    override val locationServicesChecker: LocationServicesChecker =
        DataModule.createLocationServicesChecker(context)
    override val driverRepository: DriverRepository =
        DataModule.createDriverRepository(transportConfig, driverLocationSource)
    override val driverLocationUploader: DriverLocationUploader =
        DataModule.createDriverLocationUploader(transportConfig)
    override val driverOfferRepository: DriverOfferRepository =
        DataModule.createDriverOfferRepository(transportConfig)
}
