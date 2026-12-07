package dev.ridehailing.mobile.data.auth

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.ridehailing.mobile.domain.auth.UserRole
import kotlinx.coroutines.flow.first
import java.time.Instant

/**
 * Persisted production session material.
 *
 * Only server-issued tokens and server-derived identity metadata are stored.
 * No password is ever persisted and no role is fabricated locally.
 */
data class AuthTokens(
    val accessToken: String,
    val refreshToken: String,
    val accessExpiresAt: Instant,
    val refreshExpiresAt: Instant,
    val accountId: String,
    val role: UserRole,
    val driverApproved: Boolean,
    val displayName: String? = null
) {
    fun isAccessExpired(now: Instant = Instant.now()): Boolean =
        !accessExpiresAt.isAfter(now)

    fun isRefreshExpired(now: Instant = Instant.now()): Boolean =
        !refreshExpiresAt.isAfter(now)
}

interface AuthTokenStore {
    suspend fun read(): AuthTokens?
    suspend fun save(tokens: AuthTokens)
    suspend fun clear()
}

/**
 * App-private DataStore protected by the OS application sandbox. The Android
 * Keystore / EncryptedSharedPreferences artifact is not part of the approved
 * dependency set, so this is the strongest storage available without a
 * release-level dependency change. Tokens never leave app-private storage and
 * are wiped on logout and on unrecoverable refresh failure.
 *
 * A failed read and an absent session both surface as null because the port has
 * one "no session" value, but they are operationally different: an absent
 * session is a signed-out device, while a failed read makes an authenticated
 * request leave with no `Authorization` header and the server answer 401. The
 * read failure therefore reports [AuthDiagnostics.STORE_READ_FAILED] - a fixed
 * code with no exception text, path or token material - so that state is
 * distinguishable on a device.
 */
class DataStoreAuthTokenStore(
    private val dataStore: DataStore<Preferences>,
    private val onDiagnostic: (String) -> Unit = AuthDiagnostics.defaultSink
) : AuthTokenStore {

    override suspend fun read(): AuthTokens? {
        val preferences = runCatching { dataStore.data.first() }.getOrElse {
            runCatching { onDiagnostic(AuthDiagnostics.STORE_READ_FAILED) }
            return null
        }
        val access = preferences[Keys.AccessToken] ?: return null
        val refresh = preferences[Keys.RefreshToken] ?: return null
        val accountId = preferences[Keys.AccountId] ?: return null
        val role = preferences[Keys.Role]?.let(::toUserRole) ?: return null
        val accessExpiry = preferences[Keys.AccessExpiresAt]?.parseInstant() ?: return null
        val refreshExpiry = preferences[Keys.RefreshExpiresAt]?.parseInstant() ?: return null
        return AuthTokens(
            accessToken = access,
            refreshToken = refresh,
            accessExpiresAt = accessExpiry,
            refreshExpiresAt = refreshExpiry,
            accountId = accountId,
            role = role,
            driverApproved = preferences[Keys.DriverApproved] == "true",
            displayName = preferences[Keys.DisplayName]
        )
    }

    override suspend fun save(tokens: AuthTokens) {
        dataStore.edit { preferences ->
            preferences[Keys.AccessToken] = tokens.accessToken
            preferences[Keys.RefreshToken] = tokens.refreshToken
            preferences[Keys.AccessExpiresAt] = tokens.accessExpiresAt.toString()
            preferences[Keys.RefreshExpiresAt] = tokens.refreshExpiresAt.toString()
            preferences[Keys.AccountId] = tokens.accountId
            preferences[Keys.Role] = tokens.role.name
            preferences[Keys.DriverApproved] = tokens.driverApproved.toString()
            if (tokens.displayName != null) {
                preferences[Keys.DisplayName] = tokens.displayName
            } else {
                preferences.remove(Keys.DisplayName)
            }
        }
    }

    override suspend fun clear() {
        dataStore.edit { it.clear() }
    }

    private object Keys {
        val AccessToken = stringPreferencesKey("auth_access_token")
        val RefreshToken = stringPreferencesKey("auth_refresh_token")
        val AccessExpiresAt = stringPreferencesKey("auth_access_expires_at")
        val RefreshExpiresAt = stringPreferencesKey("auth_refresh_expires_at")
        val AccountId = stringPreferencesKey("auth_account_id")
        val Role = stringPreferencesKey("auth_role")
        val DriverApproved = stringPreferencesKey("auth_driver_approved")
        val DisplayName = stringPreferencesKey("auth_display_name")
    }
}

/** In-memory store for tests and for callers without a Context. */
class InMemoryAuthTokenStore(initial: AuthTokens? = null) : AuthTokenStore {
    private var tokens: AuthTokens? = initial

    override suspend fun read(): AuthTokens? = tokens

    override suspend fun save(tokens: AuthTokens) {
        this.tokens = tokens
    }

    override suspend fun clear() {
        tokens = null
    }
}

internal val Context.authTokenDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "auth_tokens"
)

private fun toUserRole(value: String): UserRole? = when (value) {
    UserRole.RIDER.name -> UserRole.RIDER
    UserRole.DRIVER.name -> UserRole.DRIVER
    else -> null
}

private fun String.parseInstant(): Instant? =
    runCatching { Instant.parse(this) }.getOrNull()
