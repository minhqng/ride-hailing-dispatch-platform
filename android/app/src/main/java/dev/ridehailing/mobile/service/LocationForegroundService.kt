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
import dev.ridehailing.mobile.RideHailingApp
import dev.ridehailing.mobile.data.location.AndroidLocationSource
import dev.ridehailing.mobile.domain.location.DriverLocationSource
import dev.ridehailing.mobile.domain.location.LocationSample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Android Location Foreground Service (D-W04-05, docs/02 §7.2).
 *
 * Rules:
 * - Declared with android:foregroundServiceType="location" in manifest.
 * - Promotes immediately to foreground upon start intent with ongoing user-visible notification.
 * - Stop intent deterministically halts tracking and removes foreground state.
 * - Obtains dependencies through explicit application composition root ([RideHailingApp.container]).
 * - Safe exception handling for platform security/start rejections.
 */
class LocationForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var trackingJob: Job? = null
    private var driverLocationSource: DriverLocationSource? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val app = application as? RideHailingApp
        driverLocationSource = app?.container?.driverLocationSource ?: AndroidLocationSource(this)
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
                startTrackingService(sessionId)
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        stopTrackingService()
        serviceScope.cancel()
        _isServiceRunning.value = false
    }

    private fun startTrackingService(sessionId: String) {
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
        } catch (_: SecurityException) {
            stopSelf()
            return
        } catch (_: Exception) {
            stopSelf()
            return
        }

        trackingJob?.cancel()
        trackingJob = serviceScope.launch {
            driverLocationSource?.updates()
                ?.catch {
                    // Sensor error handled safely without crashing service
                }
                ?.collect { sample ->
                    _lastCapturedSampleSession.value = sample.deviceSessionId
                    _latestLocation.value = sample
                }
        }
    }

    private fun stopTrackingService() {
        trackingJob?.cancel()
        trackingJob = null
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
