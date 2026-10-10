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
import dev.ridehailing.mobile.domain.auth.AuthRepository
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
