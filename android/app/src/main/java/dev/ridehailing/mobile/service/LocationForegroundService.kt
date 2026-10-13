package dev.ridehailing.mobile.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.ridehailing.mobile.domain.location.LocationSample
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * Android Location Foreground Service (D-W04-05, docs/02 §7.2; F-05 production bridge).
 *
 * Production role (F-05): foreground-only lifecycle holder. The single
 * location collector is [dev.ridehailing.mobile.presentation.platform.tracking.DriverTrackingCoordinator]
 * (source → coordinator → uploader → backend). This service never creates a
 * second location client; it only holds the user-visible foreground
 * notification while authorized tracking runs, started/stopped from
 * [dev.ridehailing.mobile.navigation.RideHailingNavHost] observing tracking
 * state (foreground-eligible only, no background start).
 *
 * Rules:
 * - Declared with android:foregroundServiceType="location" in manifest.
 * - Promotes immediately to foreground upon start intent with ongoing user-visible notification.
 * - Stop intent deterministically removes foreground state.
 * - Safe exception handling for platform security/start rejections.
 * - Debug harness uses start/stop + isServiceRunning for platform verification;
 *   live samples in production flow through the coordinator, not this service.
 */
class LocationForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        when (action) {
            ACTION_STOP -> {
                stopTrackingService()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val sessionId = intent?.getStringExtra(EXTRA_SESSION_ID) ?: UUID.randomUUID().toString()
                startForegroundOnly(sessionId)
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        stopTrackingService()
        _isServiceRunning.value = false
    }

    private fun startForegroundOnly(sessionId: String) {
        val notification = buildForegroundNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            _isServiceRunning.value = true
            _lastCapturedSampleSession.value = sessionId
        } catch (_: SecurityException) {
            stopSelf()
            return
        } catch (_: Exception) {
            stopSelf()
            return
        }
    }

    private fun stopTrackingService() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
            // Safe cleanup
        }
        _isServiceRunning.value = false
        _latestLocation.value = null
        stopSelf()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Driver Location Tracking",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Ongoing location tracking for driver order dispatch."
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun buildForegroundNotification(): Notification {
        val stopIntent = Intent(this, LocationForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Driver Online Tracking Active")
            .setContentText("Recording driver location for ride dispatch.")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(
                android.R.drawable.ic_media_pause,
                "Stop Tracking",
                stopPendingIntent
            )
            .build()
    }

    companion object {
        const val CHANNEL_ID = "driver_location_tracking"
        const val NOTIFICATION_ID = 4001
        const val ACTION_START = "dev.ridehailing.mobile.service.START_TRACKING"
        const val ACTION_STOP = "dev.ridehailing.mobile.service.STOP_TRACKING"
        const val EXTRA_SESSION_ID = "extra_session_id"

        private val _isServiceRunning = MutableStateFlow(false)
        val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

        private val _lastCapturedSampleSession = MutableStateFlow<String?>(null)
        val lastCapturedSampleSession: StateFlow<String?> = _lastCapturedSampleSession.asStateFlow()

        private val _latestLocation = MutableStateFlow<LocationSample?>(null)
        val latestLocation: StateFlow<LocationSample?> = _latestLocation.asStateFlow()

        fun start(context: Context, sessionId: String = UUID.randomUUID().toString()) {
            val intent = Intent(context, LocationForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_SESSION_ID, sessionId)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, LocationForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
