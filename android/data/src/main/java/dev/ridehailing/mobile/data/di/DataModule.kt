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
import dev.ridehailing.mobile.data.remote.api.TripApiService
import dev.ridehailing.mobile.data.remote.client.HttpClientFactory
import dev.ridehailing.mobile.data.trip.FixtureTripRepository
import dev.ridehailing.mobile.data.trip.RealTripRepository
import dev.ridehailing.mobile.data.driver.FixtureDriverRepository
import dev.ridehailing.mobile.data.driver.UnavailableDriverRepository
import dev.ridehailing.mobile.data.location.FixtureDriverLocationUploader
import dev.ridehailing.mobile.data.location.UnavailableDriverLocationUploader
import dev.ridehailing.mobile.data.driver.offer.FixtureDriverOfferRepository
import dev.ridehailing.mobile.data.driver.offer.UnavailableDriverOfferRepository
import dev.ridehailing.mobile.domain.auth.AuthRepository
import dev.ridehailing.mobile.domain.driver.DriverLocationUploader
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationServicesChecker
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import dev.ridehailing.mobile.domain.trip.TripRepository

private val Context.recoveryPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "recovery_preferences"
)

/**
 * Data layer factory boundary (docs/02 §2.6).
 * Encapsulates concrete HTTP client, Retrofit, and DataStore creation so that
 * :app and :presentation do not import transport or network libraries directly.
 */
object DataModule {

    fun createAuthRepository(): AuthRepository {
        return DefaultAuthRepository()
    }

    fun createTripRepository(config: TransportConfig): TripRepository {
        // Only permit fixtures in explicit debug mode when configured (docs/05D §7.2 D-W03-06).
        // Release builds strictly require real repository wiring (ARCH-RH-004).
        return if (config.isDebug && config.useFixtures) {
            FixtureTripRepository()
        } else {
            val okHttpClient = HttpClientFactory.createOkHttpClient(config)
            val retrofit = HttpClientFactory.createRetrofit(config, okHttpClient)
            val tripApi = retrofit.create(TripApiService::class.java)
            RealTripRepository(tripApi)
        }
    }

    fun createDriverRepository(config: TransportConfig): DriverRepository {
        // Enforces ARCH-RH-004: Release builds never bind fixtures.
        // Binds UnavailableDriverRepository in release and normal debug while Member B wire contract is unmapped.
        return if (config.isDebug && config.useFixtures) {
            FixtureDriverRepository()
        } else {
            UnavailableDriverRepository()
        }
    }

    fun createDriverLocationUploader(config: TransportConfig): DriverLocationUploader {
        // Enforces ARCH-RH-004: Release builds never bind fixtures.
        // Binds UnavailableDriverLocationUploader in release and normal debug while Member B wire contract is unmapped.
        return if (config.isDebug && config.useFixtures) {
            FixtureDriverLocationUploader()
        } else {
            UnavailableDriverLocationUploader()
        }
    }

    fun createDriverOfferRepository(config: TransportConfig): DriverOfferRepository {
        // Enforces ARCH-RH-004: Release builds never bind fixtures.
        // Binds UnavailableDriverOfferRepository in release and normal debug while backend offer wire is unmapped.
        return if (config.isDebug && config.useFixtures) {
            FixtureDriverOfferRepository()
        } else {
            UnavailableDriverOfferRepository()
        }
    }

    fun createRecoveryPreferencesRepository(context: Context): RecoveryPreferencesRepository {
        return DataStoreRecoveryPreferencesRepository(context.recoveryPreferencesDataStore)
    }

    fun createLocationServicesChecker(context: Context): LocationServicesChecker {
        return AndroidLocationServicesChecker(context)
    }

    fun createDriverLocationSource(context: Context): DriverLocationSource {
        return AndroidLocationSource(context)
    }
}
