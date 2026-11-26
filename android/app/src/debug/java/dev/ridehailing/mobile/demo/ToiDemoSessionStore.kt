package dev.ridehailing.mobile.demo

import android.content.Context
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendSession

/**
 * Debug-only, app-private persistence for the TỚI demo backend session.
 *
 * The debug manifest exposes the demo from the launcher, so the activity must be
 * able to rebuild its backend session after the USB cable (and any `adb reverse`)
 * is gone. Values live in a private SharedPreferences file inside the debug APK's
 * sandbox and are never logged. This class exists only in the debug source set.
 *
 * Tokens are short-lived demo credentials, but they are still bearer
 * credentials: anyone with root, backup, or debug access to the app sandbox
 * could read them. Clear them with `clearSession=true` or uninstall the debug
 * app.
 */
internal class ToiDemoSessionStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    fun load(): ToiBackendSession? = ToiDemoSessionSnapshot(
        gateway = preferences.getString(KEY_GATEWAY, null).orEmpty(),
        riderToken = preferences.getString(KEY_RIDER_TOKEN, null).orEmpty(),
        driverToken = preferences.getString(KEY_DRIVER_TOKEN, null).orEmpty(),
        driverId = preferences.getString(KEY_DRIVER_ID, null).orEmpty(),
        driverSessionEpoch = preferences.getLong(KEY_DRIVER_SESSION_EPOCH, 0L),
        driverSessionId = preferences.getString(KEY_DRIVER_SESSION_ID, null).orEmpty(),
    ).toSession()

    fun save(session: ToiBackendSession) {
        preferences.edit()
            .putString(KEY_GATEWAY, session.gateway)
            .putString(KEY_RIDER_TOKEN, session.riderToken)
            .putString(KEY_DRIVER_TOKEN, session.driverToken)
            .putString(KEY_DRIVER_ID, session.driverId)
            .putLong(KEY_DRIVER_SESSION_EPOCH, session.driverSessionEpoch)
            .putString(KEY_DRIVER_SESSION_ID, session.driverSessionId)
            .apply()
    }

    fun clear() {
        preferences.edit().clear().apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "toi_demo_backend_session"
        const val KEY_GATEWAY = "gateway"
        const val KEY_RIDER_TOKEN = "rider_token"
        const val KEY_DRIVER_TOKEN = "driver_token"
        const val KEY_DRIVER_ID = "driver_id"
        const val KEY_DRIVER_SESSION_EPOCH = "driver_session_epoch"
        const val KEY_DRIVER_SESSION_ID = "driver_session_id"
    }
}

/** Raw values read from storage, validated by [toSession]. */
internal data class ToiDemoSessionSnapshot(
    val gateway: String,
    val riderToken: String,
    val driverToken: String,
    val driverId: String,
    val driverSessionEpoch: Long,
    val driverSessionId: String,
) {
    fun toSession(): ToiBackendSession? {
        if (gateway.isBlank() || riderToken.isBlank() || driverToken.isBlank()) {
            return null
        }
        return ToiBackendSession(
            gateway = gateway,
            riderToken = riderToken,
            driverToken = driverToken,
            driverId = driverId,
            driverSessionEpoch = driverSessionEpoch,
            driverSessionId = driverSessionId,
        )
    }
}

/** Intent extras that may override or replace the persisted session. */
internal data class ToiDemoLaunchOverrides(
    val gateway: String? = null,
    val riderToken: String? = null,
    val driverToken: String? = null,
    val driverId: String? = null,
    val driverSessionEpoch: Long? = null,
    val driverSessionId: String? = null,
    val clearSession: Boolean = false,
)

/**
 * Outcome of merging launch extras with the persisted session.
 *
 * [clearPersistedSession] and [persistSession] are storage side effects; the
 * Activity applies them in that order before composing the demo.
 */
internal data class ToiDemoLaunchResolution(
    val session: ToiBackendSession?,
    val clearPersistedSession: Boolean = false,
    val persistSession: Boolean = false,
)

/**
 * Pure launch policy, kept separate from Android so debug unit tests can cover
 * every path without a device.
 *
 * - `clearSession=true` always clears and stays local for this launch.
 * - Both explicit tokens replace the stored session (an omitted gateway reuses
 *   the stored gateway, then [defaultGateway]).
 * - With no explicit tokens the stored session is restored; explicit optional
 *   fields then override it.
 * - A partial token pair keeps the original local-demo behavior and leaves the
 *   stored session untouched.
 */
internal fun resolveToiDemoLaunch(
    persisted: ToiBackendSession?,
    overrides: ToiDemoLaunchOverrides,
    defaultGateway: String,
): ToiDemoLaunchResolution {
    if (overrides.clearSession) {
        return ToiDemoLaunchResolution(
            session = null,
            clearPersistedSession = true,
        )
    }

    val riderToken = overrides.riderToken.orEmpty()
    val driverToken = overrides.driverToken.orEmpty()
    val hasTokenOverride = riderToken.isNotBlank() || driverToken.isNotBlank()

    if (hasTokenOverride) {
        if (riderToken.isBlank() || driverToken.isBlank()) {
            return ToiDemoLaunchResolution(session = null)
        }
        val gateway = overrides.gateway?.takeIf { it.isNotBlank() }
            ?: persisted?.gateway?.takeIf { it.isNotBlank() }
            ?: defaultGateway
        return ToiDemoLaunchResolution(
            session = ToiBackendSession(
                gateway = gateway,
                riderToken = riderToken,
                driverToken = driverToken,
                driverId = overrides.driverId.orEmpty(),
                driverSessionEpoch = overrides.driverSessionEpoch ?: 0L,
                driverSessionId = overrides.driverSessionId.orEmpty(),
            ),
            persistSession = true,
        )
    }

    if (persisted == null) {
        return ToiDemoLaunchResolution(session = null)
    }

    val merged = persisted.copy(
        gateway = overrides.gateway?.takeIf { it.isNotBlank() } ?: persisted.gateway,
        driverId = overrides.driverId?.takeIf { it.isNotBlank() } ?: persisted.driverId,
        driverSessionEpoch = overrides.driverSessionEpoch ?: persisted.driverSessionEpoch,
        driverSessionId = overrides.driverSessionId?.takeIf { it.isNotBlank() }
            ?: persisted.driverSessionId,
    )
    return ToiDemoLaunchResolution(
        session = merged,
        persistSession = merged != persisted,
    )
}
