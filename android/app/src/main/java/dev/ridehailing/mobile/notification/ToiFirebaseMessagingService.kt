package dev.ridehailing.mobile.notification

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dev.ridehailing.mobile.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process FCM token hand-off. The token is a secret: never log it, never
 * persist it in plain preferences, and never include it in analytics.
 */
object FirebasePushTokenStore {
    private val _token = MutableStateFlow<String?>(null)
    val token: StateFlow<String?> = _token.asStateFlow()

    fun update(value: String?) {
        _token.value = value?.takeIf { it.isNotBlank() }
    }
}

/**
 * Receives FCM registration/refresh events. FCM is a latency hint only; the
 * canonical Trip/Driver state is always refetched by the app.
 */
class ToiFirebaseMessagingService : FirebaseMessagingService() {
    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        if (dev.ridehailing.mobile.BuildConfig.DEBUG) {
            // Local QA topic so a Firebase smoke test can reach the debug app
            // without copying a token out of the device.
            com.google.firebase.messaging.FirebaseMessaging.getInstance()
                .subscribeToTopic("toi-demo")
        }
    }

    override fun onNewToken(token: String) {
        FirebasePushTokenStore.update(token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val notification = message.notification ?: return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(notification.title ?: "TỚI")
            .setContentText(notification.body ?: "Bạn có cập nhật chuyến đi.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
        NotificationManagerCompat.from(this).notify(
            (message.messageId ?: "toi").hashCode(),
            builder.build(),
        )
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Cập nhật chuyến đi",
                    NotificationManager.IMPORTANCE_HIGH,
                ),
            )
        }
    }

    private companion object {
        const val CHANNEL_ID = "toi_updates"
    }
}
