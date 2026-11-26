package dev.ridehailing.mobile.data.notification

/**
 * Seam for the platform push provider (FCM in production).
 *
 * This package deliberately references no Firebase type: the production
 * adapter is a `FirebaseMessagingService` bridge added only when the Firebase
 * project and `google-services.json` exist. [FakePushTokenSource] covers
 * debug/local and test use in the meantime.
 */
interface PushTokenSource {

    /**
     * Latest provider token, or `null` while the provider has not issued one
     * (not configured, not yet ready, or registration disabled).
     *
     * Implementations must not log the token and must return promptly.
     */
    suspend fun currentToken(): String?
}
