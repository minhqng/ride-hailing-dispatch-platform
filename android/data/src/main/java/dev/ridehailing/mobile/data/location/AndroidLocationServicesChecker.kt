package dev.ridehailing.mobile.data.location

import android.content.Context
import android.location.LocationManager
import androidx.core.location.LocationManagerCompat
import dev.ridehailing.mobile.domain.location.LocationServicesChecker

/**
 * Concrete Android implementation of [LocationServicesChecker] (D-W04-03).
 * Uses [LocationManagerCompat.isLocationEnabled] to determine if system location services
 * are enabled across minSdk 26 to API 36.
 */
class AndroidLocationServicesChecker(
    private val context: Context,
    private val locationManagerProvider: () -> LocationManager? = {
        context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    }
) : LocationServicesChecker {

    override suspend fun isLocationEnabled(): Boolean {
        val locationManager = locationManagerProvider() ?: return false
        return LocationManagerCompat.isLocationEnabled(locationManager)
    }
}
