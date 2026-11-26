package dev.ridehailing.mobile.notification

import android.content.Context
import java.util.UUID

/** App-owned installation id; survives token refresh and process restarts. */
class InstallationIdProvider(context: Context) {
    private val prefs = context.getSharedPreferences("toi_demo_installation", Context.MODE_PRIVATE)

    val id: String
        get() = prefs.getString(KEY, null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString(KEY, it).apply()
        }

    private companion object {
        const val KEY = "installation_id"
    }
}
