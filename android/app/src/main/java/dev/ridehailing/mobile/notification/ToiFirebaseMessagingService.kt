package dev.ridehailing.mobile.notification

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dev.ridehailing.mobile.MainActivity
import dev.ridehailing.mobile.presentation.platform.notification.NotificationRoutingParseResult
import dev.ridehailing.mobile.presentation.platform.notification.NotificationRoutingPayloadParser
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
        val notification = message.notification
        val hint = if (notification == null) parseUpdate(message.data) ?: return else null
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        // Open the normal authenticated entry point. An FCM payload cannot
        // select an account, navigate to a resource or authorize a mutation.
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(notification?.title ?: "TỚI")
            .setContentText(notification?.body ?: hint?.body ?: "Bạn có cập nhật chuyến đi.")
            .setContentIntent(openApp)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
        NotificationManagerCompat.from(this).notify(
            (hint?.notificationId ?: message.messageId ?: "toi").hashCode(),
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

internal data class PushUpdate(val notificationId: String, val body: String)

// Match NotificationSignal.Data(). Never display free text, IDs or payment
// outcomes from data messages, including on a locked device.
internal fun parseUpdate(data: Map<String, String>): PushUpdate? {
    val hint = (NotificationRoutingPayloadParser.parse(data)
        as? NotificationRoutingParseResult.Accepted)?.hint ?: return null
    val id = hint.notificationId ?: return null
    if (!uuidPattern.matches(id) || !uuidPattern.matches(hint.resourceId) ||
        id == "00000000-0000-0000-0000-000000000000"
    ) return null
    return when (hint.resourceType to hint.eventType) {
        "Trip" to "TripChanged" -> PushUpdate(id, "Bạn có cập nhật chuyến đi.")
        "Payment" to "PaymentChanged" -> PushUpdate(id, "Bạn có cập nhật thanh toán.")
        else -> null
    }
}

private val uuidPattern = Regex("(?i)[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
