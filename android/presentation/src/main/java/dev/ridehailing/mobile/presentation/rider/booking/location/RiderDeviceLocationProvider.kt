package dev.ridehailing.mobile.presentation.rider.booking.location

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
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** One real device fix; coordinates are WGS84 degrees. */
data class RiderDeviceLocationFix(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Double? = null,
    val capturedAtMillis: Long = System.currentTimeMillis(),
) {
    val isValid: Boolean
        get() = latitude.isFinite() && longitude.isFinite() &&
            latitude in -90.0..90.0 && longitude in -180.0..180.0
}

enum class RiderDeviceLocationFailure { PermissionDenied, ProviderUnavailable, Timeout }

class RiderDeviceLocationException(
    val reason: RiderDeviceLocationFailure,
    override val message: String,
) : Exception(message)

/**
 * Production location seam for Rider pickup. The Android implementation reads
 * the real device fix; tests substitute a fake so no permission or sensor is
 * ever touched, and no fake point can enter the booking form.
 */
interface RiderDeviceLocationProvider {
    suspend fun currentLocation(
        timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS
    ): Result<RiderDeviceLocationFix>

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 8_000L
    }
}

/** True when either fine or coarse location has been granted. */
fun hasRiderLocationPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

/**
 * Uses Android [LocationManager]: waits up to [timeoutMillis] for one fresh
 * single update and otherwise falls back to the most recent last-known fix.
 * A missing permission, disabled provider or timeout fails explicitly so the
 * screen can show the truthful "Bật GPS" state instead of a fake pickup.
 */
class AndroidRiderDeviceLocationProvider(
    context: Context,
) : RiderDeviceLocationProvider {
    private val appContext = context.applicationContext

    override suspend fun currentLocation(timeoutMillis: Long): Result<RiderDeviceLocationFix> {
        if (!hasRiderLocationPermission(appContext)) {
            return Result.failure(
                RiderDeviceLocationException(
                    reason = RiderDeviceLocationFailure.PermissionDenied,
                    message = "Location permission is not granted.",
                )
            )
        }
        val manager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return Result.failure(
                RiderDeviceLocationException(
                    reason = RiderDeviceLocationFailure.ProviderUnavailable,
                    message = "LocationManager is unavailable.",
                )
            )

        val providers = locationProviders(manager)
        if (providers.isEmpty()) {
            return Result.failure(
                RiderDeviceLocationException(
                    reason = RiderDeviceLocationFailure.ProviderUnavailable,
                    message = "No location provider is enabled.",
                )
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
            Result.success(location.toRiderFix())
        } else {
            Result.failure(
                RiderDeviceLocationException(
                    reason = RiderDeviceLocationFailure.Timeout,
                    message = "No location fix within ${timeoutMillis}ms.",
                )
            )
        }
    }

    private fun locationProviders(manager: LocationManager): List<String> {
        val enabled = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { provider ->
                runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)
            }
        if (enabled.isNotEmpty()) return enabled
        return manager.getProviders(true)
            .filter { it == LocationManager.GPS_PROVIDER || it == LocationManager.NETWORK_PROVIDER }
    }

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
     * [hasRiderLocationPermission] before reaching this helper; the explicit
     * catches below keep a mid-flow permission revocation
     * ([SecurityException]) and an OEM unknown-provider rejection
     * ([IllegalArgumentException]) indistinguishable from "no fix", so the
     * screen keeps the truthful timeout state instead of crashing or
     * fabricating a pickup point.
     */
    @SuppressLint("MissingPermission") // gated by hasRiderLocationPermission in currentLocation; SecurityException is caught below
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

    private fun Location.toRiderFix(): RiderDeviceLocationFix = RiderDeviceLocationFix(
        latitude = latitude,
        longitude = longitude,
        accuracyMeters = if (hasAccuracy()) accuracy.toDouble() else null,
        capturedAtMillis = time.takeIf { it > 0L } ?: System.currentTimeMillis(),
    )
}
