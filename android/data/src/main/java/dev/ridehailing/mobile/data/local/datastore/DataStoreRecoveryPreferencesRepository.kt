package dev.ridehailing.mobile.data.local.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.ridehailing.mobile.domain.recovery.RecoveryPreferencesRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

/**
 * Jetpack DataStore implementation of [RecoveryPreferencesRepository] (D-W03-07, docs/02 §2.6).
 *
 * Invariant enforcement:
 * - [KEY_ACTIVE_TRIP_ID] is a recovery pointer only, not a substitute for authoritative server Trip state.
 * - [KEY_LAST_ROLE] is non-authoritative presentation/tab hint only; it never grants permission or bypasses server role.
 * - Strictly avoids storing passwords, clear Pickup PINs, or sensitive session credentials.
 */
class DataStoreRecoveryPreferencesRepository(
    private val dataStore: DataStore<Preferences>
) : RecoveryPreferencesRepository {

    override val activeTripId: Flow<String?> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences -> preferences[KEY_ACTIVE_TRIP_ID] }

    override val lastRole: Flow<String?> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences -> preferences[KEY_LAST_ROLE] }

    override val safeUiPreference: Flow<String?> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences -> preferences[KEY_SAFE_UI_PREFERENCE] }

    override suspend fun setActiveTripId(tripId: String?) {
        dataStore.edit { preferences ->
            if (tripId != null) {
                preferences[KEY_ACTIVE_TRIP_ID] = tripId
            } else {
                preferences.remove(KEY_ACTIVE_TRIP_ID)
            }
        }
    }

    override suspend fun setLastRole(role: String?) {
        dataStore.edit { preferences ->
            if (role != null) {
                preferences[KEY_LAST_ROLE] = role
            } else {
                preferences.remove(KEY_LAST_ROLE)
            }
        }
    }

    override suspend fun setSafeUiPreference(preference: String?) {
        dataStore.edit { preferences ->
            if (preference != null) {
                preferences[KEY_SAFE_UI_PREFERENCE] = preference
            } else {
                preferences.remove(KEY_SAFE_UI_PREFERENCE)
            }
        }
    }

    override suspend fun clearActiveTripId() {
        dataStore.edit { preferences ->
            preferences.remove(KEY_ACTIVE_TRIP_ID)
        }
    }

    override suspend fun clearActiveTripIdIfMatches(expectedTripId: String): Boolean {
        var cleared = false
        dataStore.edit { preferences ->
            if (preferences[KEY_ACTIVE_TRIP_ID] == expectedTripId) {
                preferences.remove(KEY_ACTIVE_TRIP_ID)
                cleared = true
            }
        }
        return cleared
    }

    override suspend fun clearAll() {
        dataStore.edit { preferences ->
            preferences.clear()
        }
    }

    companion object {
        val KEY_ACTIVE_TRIP_ID = stringPreferencesKey("recovery_active_trip_id")
        val KEY_LAST_ROLE = stringPreferencesKey("recovery_last_role")
        val KEY_SAFE_UI_PREFERENCE = stringPreferencesKey("safe_ui_preference")
    }
}
