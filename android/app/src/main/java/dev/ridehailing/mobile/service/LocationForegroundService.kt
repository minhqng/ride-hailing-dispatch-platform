package dev.ridehailing.mobile.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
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
import dev.ridehailing.mobile.domain.location.LocationSample
import dev.ridehailing.mobile.notification.DriverOfferBackgroundNotifier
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
 * P2: the notification carries no Stop action. A service-local stop cannot
 * reach the ViewModel-scoped coordinator, so a notification Stop button would
 * leave the collector Running while the UI/FGS claim stopped — a dishonest
 * state. In-app GoOffline is the single stop path (backend-first, then
 * coordinator stop, then FGS stop via NavHost).
 *
 * P3: START_NOT_STICKY with null/unknown-intent refusal. The collector and
 * upload buffer are process-local and W05 has no process-death recovery
 * (deferred to W09/W13); resurrecting a notification without a live
 * coordinator would be a ghost FGS with a fabricated session.
 *
 * Offer notifications (background discovery): while this service is alive, a
 * [DriverOfferBackgroundNotifier] polls the current-offer port only while the
 * authoritative Driver status can hold an offer and the app is not foreground.
 * Driver Home already polls in the foreground, so the service never duplicates
 * that work. The notifier is stopped and its notification removed with the
 * service (and therefore with GoOffline / tracking stop).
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

    /**
     * Background offer discovery is owned by the same foreground-service
     * lifetime as authorized tracking. It resolves its repositories from the
     * process-retained container; a non-production Application (test harness)
     * simply gets no offer notifier.
     */
    private var offerNotifier: DriverOfferBackgroundNotifier? = null

    private fun startOfferNotifier() {
        val app = application as? RideHailingApp ?: return
        val notifier = offerNotifier ?: DriverOfferBackgroundNotifier(
            context = this,
            driverOfferRepository = app.container.driverOfferRepository,
            driverRepository = app.container.driverRepository,
            isAppInForeground = { app.isAppInForeground }
        ).also { offerNotifier = it }
        notifier.start()
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopTrackingService()
            }
            ACTION_START -> {
                val sessionId = intent.getStringExtra(EXTRA_SESSION_ID) ?: UUID.randomUUID().toString()
                startForegroundOnly(sessionId)
            }
            // P3: null or unknown actions (including OS restart redelivery
            // without the original intent) never resurrect tracking UI.
            else -> { /* refuse: no live coordinator owns this session */ }
        }
        return START_NOT_STICKY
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
        } catch (error: Exception) {
            _startFailure.value = StartFailure(sessionId, error.message ?: "Foreground location execution was refused.")
            stopSelf()
            return
        }
        _isServiceRunning.value = true
        _lastCapturedSampleSession.value = sessionId
        // Offer notifications are additive: a notification-layer failure must
        // never take the authorized tracking service down with it.
        runCatching { startOfferNotifier() }
    }

    private fun stopTrackingService() {
        offerNotifier?.stop()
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
        // P2: intentionally no Stop action. See class KDoc.
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Driver Online Tracking Active")
            .setContentText("Recording driver location for ride dispatch.")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    companion object {
        data class StartFailure(val sessionId: String, val message: String)
        private val _startFailure = MutableStateFlow<StartFailure?>(null)
        val startFailure: StateFlow<StartFailure?> = _startFailure.asStateFlow()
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
            _startFailure.value = null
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
