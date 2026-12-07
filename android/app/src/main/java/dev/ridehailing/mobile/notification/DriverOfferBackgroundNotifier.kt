package dev.ridehailing.mobile.notification

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import dev.ridehailing.mobile.MainActivity
import dev.ridehailing.mobile.domain.driver.DriverRepository
import dev.ridehailing.mobile.domain.driver.DriverStatus
import dev.ridehailing.mobile.domain.driver.offer.DriverOfferRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/** Stable identity for the Driver offer notification and its deep link. */
object DriverOfferNotification {
    const val CHANNEL_ID = "driver_offers"
    const val NOTIFICATION_ID = 4102
    const val EXTRA_OFFER_TRIP_ID = "offerTripId"
    const val REQUEST_CODE = 4102
}

/**
 * Background current-offer discovery for an online Driver whose app is not in
 * the foreground.
 *
 * Owned by [dev.ridehailing.mobile.service.LocationForegroundService], which
 * already runs only while authorized tracking is active. While the
 * authoritative Driver status can hold an offer (AVAILABLE, plus RESERVED —
 * the server reserves the Driver *before* Trip exposes the offer, so RESERVED
 * is the actual offer window; Home uses the same rule), this polls
 * [DriverOfferRepository.getCurrentOffer] every five seconds with a
 * single-flight guard. When the app is in the foreground, Home owns discovery:
 * this loop issues no network calls.
 *
 * Rules:
 * - Only a repository-provided trip id can produce a notification. The payload
 *   carries no fare or distance, so neither is rendered; no value is invented.
 * - One offer identity is alerted at most once. A notification is withdrawn
 *   when a successful query reports no offer, when the Driver status is no
 *   longer offer-eligible, when the app becomes foreground, or when the
 *   service stops. A failed status/offer read never proves absence, so it does
 *   not withdraw the notification.
 * - Every notification opens MainActivity with [DriverOfferNotification.EXTRA_OFFER_TRIP_ID];
 *   the navigation host routes it to the existing `DriverOffer(tripId)`.
 */
class DriverOfferBackgroundNotifier(
    private val context: Context,
    private val driverOfferRepository: DriverOfferRepository,
    private val driverRepository: DriverRepository,
    private val isAppInForeground: () -> Boolean,
    private val eligiblePollIntervalMs: Long = 5_000L,
    private val ineligiblePollIntervalMs: Long = 15_000L
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pollLock = Mutex()
    private val stateLock = Any()

    private var pollJob: Job? = null
    private var running = false

    /** Last server-confirmed current offer identity, notification or not. */
    private var currentOfferId: String? = null

    /** Offer identity of the notification currently posted, if any. */
    private var activeNotificationId: String? = null

    /** Offer identities already alerted in this service lifetime. */
    private val notifiedOfferIds = LinkedHashSet<String>()

    fun start() {
        synchronized(stateLock) {
            if (running) return
            running = true
            ensureChannel()
            pollJob = scope.launch {
                while (isActive) {
                    val nextDelay = try {
                        pollOnce()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        ineligiblePollIntervalMs
                    }
                    delay(nextDelay)
                }
            }
        }
    }

    fun stop() {
        val job = synchronized(stateLock) {
            running = false
            currentOfferId = null
            activeNotificationId = null
            cancelNotification()
            pollJob.also { pollJob = null }
        }
        job?.cancel()
    }

    /**
     * One discovery pass. Returns the delay before the next pass. The status
     * read gates the offer read, so an ON_TRIP/OFFLINE Driver never keeps
     * polling the offer surface (only the cheaper status check runs, at a
     * reduced cadence).
     */
    private suspend fun pollOnce(): Long {
        if (!isRunning()) return ineligiblePollIntervalMs
        if (isAppInForeground()) {
            synchronized(stateLock) {
                if (running) dismissNotificationForForeground()
            }
            return eligiblePollIntervalMs
        }
        if (!pollLock.tryLock()) return 1_000L
        try {
            val stateResult = try {
                driverRepository.getDriverState()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return eligiblePollIntervalMs
            }
            val driverState = stateResult.getOrNull() ?: return eligiblePollIntervalMs
            if (!driverState.status.canHoldBackgroundOffer()) {
                synchronized(stateLock) {
                    if (running) forgetCurrentOffer()
                }
                return ineligiblePollIntervalMs
            }

            val offerResult = try {
                driverOfferRepository.getCurrentOffer()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return eligiblePollIntervalMs
            }
            if (offerResult.isFailure) return eligiblePollIntervalMs
            val offer = offerResult.getOrNull()

            synchronized(stateLock) {
                if (running) {
                    if (offer == null) {
                        forgetCurrentOffer()
                    } else {
                        applyCurrentOffer(offer.tripId)
                    }
                }
            }
            return eligiblePollIntervalMs
        } finally {
            pollLock.unlock()
        }
    }

    private fun isRunning(): Boolean = synchronized(stateLock) { running }

    private fun applyCurrentOffer(tripId: String) {
        if (currentOfferId != null && currentOfferId != tripId) {
            // A different offer replaced the old one without an observed
            // absence. Retire the old alert so this replacement can alert.
            activeNotificationId?.let { previous ->
                if (previous != tripId) {
                    cancelNotification()
                    activeNotificationId = null
                    notifiedOfferIds.remove(previous)
                }
            }
        }
        currentOfferId = tripId
        if (activeNotificationId == tripId) return
        if (!notifiedOfferIds.add(tripId)) return
        if (postOfferNotification(tripId)) {
            activeNotificationId = tripId
        } else {
            // Permission/notification failure: do not claim this offer was
            // alerted, so a later grant while the same offer is current can
            // still surface it.
            notifiedOfferIds.remove(tripId)
        }
    }

    private fun forgetCurrentOffer() {
        currentOfferId?.let { notifiedOfferIds.remove(it) }
        currentOfferId = null
        if (activeNotificationId != null) {
            activeNotificationId = null
            cancelNotification()
        }
    }

    private fun dismissNotificationForForeground() {
        if (activeNotificationId == null) return
        activeNotificationId = null
        cancelNotification()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(DriverOfferNotification.CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            DriverOfferNotification.CHANNEL_ID,
            "Chuyến mới",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Thông báo chuyến mới cho tài xế đang trực tuyến."
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION), null)
            enableVibration(true)
            setVibrationPattern(longArrayOf(0L, 250L, 250L, 250L))
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            setShowBadge(true)
        }
        manager.createNotificationChannel(channel)
    }

    @SuppressLint("MissingPermission")
    private fun postOfferNotification(tripId: String): Boolean {
        // The app may have come foreground while the status/offer reads were
        // in flight. Home owns discovery then; do not pop a notification over
        // the visible app.
        if (isAppInForeground()) return false
        if (!canPostNotifications()) return false
        val contentIntent = PendingIntent.getActivity(
            context,
            DriverOfferNotification.REQUEST_CODE,
            Intent(context, MainActivity::class.java).apply {
                putExtra(DriverOfferNotification.EXTRA_OFFER_TRIP_ID, tripId)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        // The offer payload carries identity only: no fare/distance is
        // available here, so the body never fabricates one.
        val notification = runCatching {
            NotificationCompat.Builder(
                context,
                DriverOfferNotification.CHANNEL_ID
            )
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("Chuyến mới")
                .setContentText("Bạn có chuyến mới đang chờ. Nhấn để xem chi tiết.")
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_EVENT)
                .setDefaults(NotificationCompat.DEFAULT_ALL)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .build()
        }.getOrNull() ?: return false
        return runCatching {
            NotificationManagerCompat.from(context)
                .notify(DriverOfferNotification.NOTIFICATION_ID, notification)
        }.isSuccess
    }

    private fun cancelNotification() {
        runCatching {
            NotificationManagerCompat.from(context)
                .cancel(DriverOfferNotification.NOTIFICATION_ID)
        }
    }

    private fun canPostNotifications(): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return true
    }

    /**
     * AVAILABLE plus RESERVED, exactly the window in which the backend can
     * expose a current offer. Accepting moves the Driver to RESERVED and
     * resolves the offer, which clears the notification on the next successful
     * query.
     */
    private fun DriverStatus.canHoldBackgroundOffer(): Boolean =
        this == DriverStatus.AVAILABLE || this == DriverStatus.RESERVED
}
