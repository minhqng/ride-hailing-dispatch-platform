package dev.ridehailing.mobile.data.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationCaptureConfig
import dev.ridehailing.mobile.domain.location.LocationSample
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Concrete Android adapter implementing [DriverLocationSource] (D-W04-04).
 *
 * Rules:
 * - Uses single platform [LocationManager] stack; zero Google Play Services dependency.
 * - Inspects granted permissions and enabled providers with deterministic fallback:
 *   - Fine permission granted: prefers GPS -> Network -> Passive.
 *   - Coarse-only permission granted: prefers Network -> Passive (never selects GPS).
 *   - No location permission granted: returns no provider / closes flow deterministically.
 * - Stable [deviceSessionId] generated per active tracking session flow.
 * - Monotonic [sequenceNo] incremented per valid location sample.
 * - Validates coordinate ranges before emission.
 * - Handles missing permissions and exceptions gracefully without crashing.
 */
class AndroidLocationSource(
    private val context: Context,
    private val lifecycleSessionStore: DriverLifecycleSessionStore? = null,
    private val idGenerator: () -> String = { UUID.randomUUID().toString() },
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
    private val hasPermission: (permission: String) -> Boolean = { permission ->
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    },
    private val locationManagerProvider: () -> LocationManager? = {
        context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    },
    private val enabledProvidersProvider: (LocationManager) -> List<String> = { manager ->
        try {
            manager.getProviders(true)
        } catch (_: Exception) {
            emptyList()
        }
    },
    private val locationUpdateRegistrar: (
        locationManager: LocationManager,
        provider: String,
        config: LocationCaptureConfig,
        listener: LocationListener
    ) -> Unit = ::defaultRegisterUpdates,
    private val locationUpdateRemover: (
        locationManager: LocationManager,
        listener: LocationListener
    ) -> Unit = { manager, listener ->
        manager.removeUpdates(listener)
    }
) : DriverLocationSource {

    companion object {
        @SuppressLint("MissingPermission")
        private fun defaultRegisterUpdates(
            manager: LocationManager,
            provider: String,
            config: LocationCaptureConfig,
            listener: LocationListener
        ) {
            val looper = Looper.getMainLooper() ?: Looper.myLooper()
            manager.requestLocationUpdates(
                provider,
                config.intervalMillis,
                config.minDistanceMeters,
                listener,
                looper
            )
        }
    }

    @SuppressLint("MissingPermission")
    override fun updates(config: LocationCaptureConfig): Flow<LocationSample> = callbackFlow {
        val locationManager = locationManagerProvider()
        if (locationManager == null) {
            close()
            return@callbackFlow
        }

        val hasFine = hasPermission(Manifest.permission.ACCESS_FINE_LOCATION)
        val hasCoarse = hasPermission(Manifest.permission.ACCESS_COARSE_LOCATION)

        if (!hasFine && !hasCoarse) {
            // Neither fine nor coarse permission granted
            close()
            return@callbackFlow
        }

        val enabledProviders = enabledProvidersProvider(locationManager)

        val provider = selectBestProvider(
            enabledProviders = enabledProviders,
            hasFineLocation = hasFine,
            hasCoarseLocation = hasCoarse
        )

        if (provider != null) {
            val sessionId = idGenerator()
            var sequenceNo = 0L
            // The collector pins the durable lifecycle generation observed at
            // start (D-W09-05): after a logout or account switch the store's
            // generation advances, so this collector's subsequent callbacks
            // can no longer mint identities and a restarted collector for the
            // new account is required. Legacy store-less adapters mint local
            // identities as before.
            val startGeneration = if (lifecycleSessionStore != null) {
                try {
                    lifecycleSessionStore.currentGeneration()
                } catch (_: Exception) {
                    close()
                    return@callbackFlow
                }
            } else {
                null
            }

            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    val lat = location.latitude
                    val lon = location.longitude
                    // Validate coordinate bounds before creating domain model
                    if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || lat.isNaN() || lon.isNaN()) {
                        return
                    }

                    val capturedAt = if (location.time > 0L) location.time else timeProvider()
                    val accuracy = if (location.hasAccuracy() && location.accuracy >= 0f) {
                        location.accuracy
                    } else {
                        null
                    }

                    // The shared store serializes allocation across the initial
                    // GoOnline collector, restarted tracking collectors and
                    // GoOffline. A superseded generation (invalidated scope)
                    // fails the allocation and the sample is skipped rather
                    // than appearing under the new account's session; legacy
                    // test adapters retain local identities.
                    launch {
                        val identity = try {
                            lifecycleSessionStore?.nextCommandIdentity(expectedGeneration = startGeneration)
                                ?: DriverLifecycleSessionStore.CommandIdentity(sessionId, sequenceNo++)
                        } catch (_: Exception) {
                            return@launch
                        }
                        val sample = try {
                            LocationSample(
                                messageId = idGenerator(),
                                deviceSessionId = identity.sessionId,
                                sequenceNo = identity.sequenceNo,
                                latitude = lat,
                                longitude = lon,
                                capturedAt = capturedAt,
                                accuracyMeters = accuracy,
                                sessionEpoch = identity.epoch
                            )
                        } catch (_: IllegalArgumentException) {
                            null
                        }
                        if (sample != null) trySend(sample)
                    }
                }

                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) = Unit
            }

            try {
                locationUpdateRegistrar(locationManager, provider, config, listener)
            } catch (_: SecurityException) {
                close()
                return@callbackFlow
            } catch (_: Exception) {
                close()
                return@callbackFlow
            }

            awaitClose {
                try {
                    locationUpdateRemover(locationManager, listener)
                } catch (_: Exception) {
                    // Safe cleanup
                }
            }
        } else {
            // No compatible enabled providers available
            close()
            return@callbackFlow
        }
    }

    internal fun selectBestProvider(
        enabledProviders: List<String>,
        hasFineLocation: Boolean,
        hasCoarseLocation: Boolean
    ): String? {
        if (!hasFineLocation && !hasCoarseLocation) {
            return null
        }
        return when {
            hasFineLocation && enabledProviders.contains(LocationManager.GPS_PROVIDER) -> {
                LocationManager.GPS_PROVIDER
            }
            enabledProviders.contains(LocationManager.NETWORK_PROVIDER) -> {
                LocationManager.NETWORK_PROVIDER
            }
            enabledProviders.contains(LocationManager.PASSIVE_PROVIDER) -> {
                LocationManager.PASSIVE_PROVIDER
            }
            hasFineLocation && enabledProviders.isNotEmpty() -> {
                enabledProviders.first()
            }
            else -> null
        }
    }
}
