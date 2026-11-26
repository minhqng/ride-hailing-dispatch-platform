package dev.ridehailing.mobile.notification

import com.google.firebase.messaging.FirebaseMessaging
import dev.ridehailing.mobile.data.notification.PushTokenSource
import kotlinx.coroutines.tasks.await

/**
 * Real FCM token source. Returns null when Firebase is not configured or the
 * provider has not issued a token yet; registration then becomes a local no-op.
 * The token is never logged.
 */
class FirebasePushTokenSource : PushTokenSource {
    override suspend fun currentToken(): String? {
        FirebasePushTokenStore.token.value?.let { return it }
        return runCatching {
            FirebaseMessaging.getInstance().token.await()
        }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.also(FirebasePushTokenStore::update)
    }
}
