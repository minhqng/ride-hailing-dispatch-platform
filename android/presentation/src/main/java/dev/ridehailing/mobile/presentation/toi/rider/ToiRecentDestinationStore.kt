package dev.ridehailing.mobile.presentation.toi.rider

import android.content.Context
import java.util.Locale
import kotlin.math.abs
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** One real dropoff previously chosen by the rider. */
@Serializable
data class ToiRecentDestination(
    val label: String,
    val latitude: Double,
    val longitude: Double,
)

/**
 * Small app-private store for the last five chosen dropoffs. SharedPreferences
 * matches the debug demo's existing local storage; values are plain JSON and
 * never leave the device.
 */
class ToiRecentDestinationStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )
    private val json = Json { ignoreUnknownKeys = true }

    fun load(): List<ToiRecentDestination> {
        val raw = preferences.getString(KEY_DESTINATIONS, null) ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<ToiRecentDestination>>(raw)
        }.getOrDefault(emptyList())
            .filter { it.label.isNotBlank() && it.latitude.isFinite() && it.longitude.isFinite() }
            .distinctBy { it.samePlaceKey() }
            .take(MAX_DESTINATIONS)
    }

    /** Inserts newest first, dedupes label+coords and caps the list at five. */
    fun record(label: String, latitude: Double, longitude: Double): List<ToiRecentDestination> {
        val normalized = label.trim()
        if (normalized.isEmpty() || !latitude.isFinite() || !longitude.isFinite()) return load()
        val candidate = ToiRecentDestination(
            label = normalized,
            latitude = latitude,
            longitude = longitude,
        )
        val updated = (listOf(candidate) + load().filterNot { it.samePlaceAs(candidate) })
            .take(MAX_DESTINATIONS)
        preferences.edit()
            .putString(KEY_DESTINATIONS, json.encodeToString(updated))
            .apply()
        return updated
    }

    private fun ToiRecentDestination.samePlaceAs(other: ToiRecentDestination): Boolean =
        label.equals(other.label, ignoreCase = true) &&
            abs(latitude - other.latitude) < COORDINATE_EPSILON &&
            abs(longitude - other.longitude) < COORDINATE_EPSILON

    private fun ToiRecentDestination.samePlaceKey(): String =
        "${label.trim().lowercase(Locale.US)}|${latitude}|${longitude}"

    companion object {
        const val MAX_DESTINATIONS = 5
        private const val PREFERENCES_NAME = "toi_recent_destinations"
        private const val KEY_DESTINATIONS = "recent_destinations_v1"
        private const val COORDINATE_EPSILON = 1e-5
    }
}
