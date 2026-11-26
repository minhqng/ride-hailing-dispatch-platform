package dev.ridehailing.mobile.data.notification

/**
 * Seam for binding this installation's push token to the Notification authority.
 *
 * Registration is keyed by an app-owned installation identifier, never by the user
 * account: the backend derives the Rider/Driver subject from the validated JWT
 * (backend Notification `PUT /notifications/installations/{installationId}`).
 */
interface DeviceTokenRegistrar {

    /** Registers or refreshes [token] for [installationId]. Idempotent by contract. */
    suspend fun register(installationId: String, token: String): Result<Unit>

    /** Deactivates this installation's registration. Idempotent by contract. */
    suspend fun unregister(installationId: String): Result<Unit>
}
