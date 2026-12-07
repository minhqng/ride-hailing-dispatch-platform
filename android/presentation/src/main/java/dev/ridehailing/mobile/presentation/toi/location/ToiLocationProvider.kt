package dev.ridehailing.mobile.presentation.toi.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** One device fix; coordinates are WGS84 degrees. */
data class ToiLocationFix(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Double? = null,
    val capturedAtMillis: Long = System.currentTimeMillis(),
) {
    val isValid: Boolean
        get() = latitude.isFinite() && longitude.isFinite() &&
            latitude in -90.0..90.0 && longitude in -180.0..180.0
}

enum class ToiLocationFailure { PermissionDenied, ProviderUnavailable, Timeout }

class ToiLocationException(
    val reason: ToiLocationFailure,
    override val message: String,
) : Exception(message)

/**
 * Location seam. [AndroidToiLocationProvider] is the device implementation;
 * tests pass a fake so no permission or sensor is touched.
 */
interface ToiLocationProvider {
    suspend fun currentLocation(timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS): Result<ToiLocationFix>

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 8_000L
    }
}

/** True when either fine or coarse location has been granted. */
fun hasToiLocationPermission(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED ||
        context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

/**
 * Uses Android [LocationManager]: waits up to [timeoutMillis] for one fresh
 * single update and otherwise falls back to the most recent last-known fix.
 * Must be called while the runtime location permission is granted.
 */
class AndroidToiLocationProvider(
    context: Context,
) : ToiLocationProvider {
    private val appContext = context.applicationContext

    override suspend fun currentLocation(timeoutMillis: Long): Result<ToiLocationFix> {
        if (!hasToiLocationPermission(appContext)) {
            return Result.failure(
                ToiLocationException(
                    reason = ToiLocationFailure.PermissionDenied,
                    message = "Location permission is not granted.",
                ),
            )
        }
        val manager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return Result.failure(
                ToiLocationException(
                    reason = ToiLocationFailure.ProviderUnavailable,
                    message = "LocationManager is unavailable.",
                ),
            )

        val providers = locationProviders(manager)
        if (providers.isEmpty()) {
            return Result.failure(
                ToiLocationException(
                    reason = ToiLocationFailure.ProviderUnavailable,
                    message = "No location provider is enabled.",
                ),
            )
        }

        val fresh = withTimeoutOrNull(timeoutMillis.coerceAtLeast(1_000L)) {
            for (provider in providers) {
                val location = requestSingleUpdate(manager, provider)
                if (location != null) return@withTimeoutOrNull location
            }
            null
        }
        val location = fresh ?: providers
            .mapNotNull { provider -> lastKnownLocationOrNull(manager, provider) }
            .maxByOrNull { it.time }

        return if (location != null) {
            Result.success(location.toToiLocationFix())
        } else {
            Result.failure(
                ToiLocationException(
                    reason = ToiLocationFailure.Timeout,
                    message = "No location fix within ${timeoutMillis}ms.",
                ),
            )
        }
    }

    private fun locationProviders(manager: LocationManager): List<String> {
        val enabled = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { provider -> runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false) }
        if (enabled.isNotEmpty()) return enabled
        return manager.getProviders(true)
            .filter { it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER }
    }

    // Mirrors the rider provider: currentLocation gates on
    // hasToiLocationPermission before any call reaches this helper.
    @SuppressLint("MissingPermission")
    private suspend fun requestSingleUpdate(
        manager: LocationManager,
        provider: String,
    ): Location? = suspendCancellableCoroutine { continuation ->
        var resumed = false
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (!resumed && continuation.isActive) {
                    resumed = true
                    continuation.resume(location)
                }
            }

            override fun onProviderDisabled(provider: String) {
                if (!resumed && continuation.isActive) {
                    resumed = true
                    continuation.resume(null)
                }
            }

            override fun onProviderEnabled(provider: String) = Unit

            @Deprecated("Deprecated by Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }

        val requested = runCatching {
            manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
        }
        if (requested.isFailure) {
            if (!resumed && continuation.isActive) {
                resumed = true
                continuation.resume(null)
            }
            return@suspendCancellableCoroutine
        }
        continuation.invokeOnCancellation {
            runCatching { manager.removeUpdates(listener) }
        }
    }

    /**
     * Last-known fallback. [currentLocation] already gates on
     * [hasToiLocationPermission] before reaching this helper; the explicit
     * catches below keep a mid-flow permission revocation
     * ([SecurityException]) and an OEM unknown-provider rejection
     * ([IllegalArgumentException]) indistinguishable from "no fix", so the
     * screen keeps the truthful timeout state instead of crashing or
     * fabricating a location.
     */
    @SuppressLint("MissingPermission") // gated by hasToiLocationPermission in currentLocation; SecurityException is caught below
    private fun lastKnownLocationOrNull(
        manager: LocationManager,
        provider: String,
    ): Location? = try {
        manager.getLastKnownLocation(provider)
    } catch (e: SecurityException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun Location.toToiLocationFix(): ToiLocationFix = ToiLocationFix(
        latitude = latitude,
        longitude = longitude,
        accuracyMeters = if (hasAccuracy()) accuracy.toDouble() else null,
        capturedAtMillis = time.takeIf { it > 0L } ?: System.currentTimeMillis(),
    )
}
