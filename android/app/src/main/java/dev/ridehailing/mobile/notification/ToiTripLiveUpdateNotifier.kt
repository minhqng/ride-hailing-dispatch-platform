package dev.ridehailing.mobile.notification

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.Uri
import androidx.annotation.RequiresApi
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import dev.ridehailing.mobile.R
import org.json.JSONObject

/**
 * Ongoing live-trip notification for the debug TỚI demo.
 *
 * Three layers, all silent and non-blocking:
 *  - Android 16+ (API 36): official [Notification.ProgressStyle] live update.
 *    The promotion request is sent on API 36.1+ only, because
 *    `setRequestPromotedOngoing` did not exist in the 36.0 platform jar.
 *  - Xiaomi HyperOS 3 Super Island: when the device reports the island feature,
 *    focus protocol >= 3 and `canShowFocus`, the notification also carries the
 *    official `miui.focus.param` / `miui.focus.pics` extras. Those extras are
 *    never attached on other OEMs.
 *  - API 26..35: a plain ongoing notification with a standard progress bar.
 *
 * Callers supply display strings only. This API deliberately has no field for
 * the pickup PIN or an auth token, and this class never logs either.
 */
object ToiTripLiveUpdateNotifier {
    const val CHANNEL_ID = "toi_trip_live"
    const val NOTIFICATION_ID = 0x701

    private const val TAG = "ToiTripLiveUpdate"
    private const val CHANNEL_NAME = "Chuyến TỚI đang hoạt động"
    private const val CHANNEL_DESCRIPTION =
        "Tiến trình chuyến đi đang hoạt động, không âm thanh hoặc rung."

    private const val BRAND_COLOR = 0xFF00A98F.toInt()
    private const val SEGMENT_APPROACH = 40
    private const val SEGMENT_RIDE = 60

    private const val FULL_SDK_36_1 = 3_600_001
    private const val MAX_FOCUS_JSON_BYTES = 3_072

    private const val FOCUS_PROVIDER_URI =
        "content://miui.statusbar.notification.public"
    private const val FOCUS_PROTOCOL_SETTING = "notification_focus_protocol"
    private const val ISLAND_FEATURE_PROPERTY = "persist.sys.feature.island"
    private const val EXTRA_FOCUS_PARAM = "miui.focus.param"
    private const val EXTRA_FOCUS_PICS = "miui.focus.pics"
    private const val PIC_ISLAND_ICON = "miui.focus.pic_island_icon"

    private const val SUPPORT_CACHE_MS = 60_000L
    @Volatile
    private var cachedSupport: Boolean? = null
    @Volatile
    private var cachedSupportAtMs = 0L

    /** The only trip states that keep an ongoing live update alive. */
    enum class Stage { Assigned, ArrivedPickup, InTrip }

    data class Update(
        val stage: Stage,
        val statusText: String?,
        val etaLabel: String?,
        val fareLabel: String?,
        val pickupLabel: String?,
        val dropoffLabel: String?,
        val contentIntent: PendingIntent?,
    )

    /**
     * Creates or updates the low-importance silent channel. Safe to call on
     * every process start; channel fields other than name/description are
     * immutable after creation, so a fresh install gets the intended settings.
     */
    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = CHANNEL_DESCRIPTION
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    /**
     * Probes Xiaomi Super Island support. This performs a ContentProvider call
     * that the vendor documents as potentially slow, so callers should invoke
     * it off the main thread. The result is cached for one minute.
     *
     * Logs exactly one boolean (`canShowFocus` + protocol + feature gate), never
     * notification text, tokens or the pickup PIN.
     */
    fun hyperIslandAvailable(context: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        val cached = cachedSupport
        if (cached != null && now - cachedSupportAtMs < SUPPORT_CACHE_MS) {
            return cached
        }
        val available = islandFeatureEnabled() != false &&
            focusProtocolVersion(context) >= 3 &&
            canShowFocus(context)
        cachedSupport = available
        cachedSupportAtMs = now
        Log.i(TAG, "HyperIsland focus available: $available")
        return available
    }

    /** Forces the next probe to re-read the vendor setting/provider. */
    fun invalidateHyperIslandCache() {
        cachedSupport = null
    }

    fun update(context: Context, update: Update, attachHyperIsland: Boolean) {
        ensureChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!canPost(context, manager)) return
        val notification = runCatching {
            build(context, update, attachHyperIsland)
        }.getOrNull() ?: return
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    fun cancel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.cancel(NOTIFICATION_ID)
    }

    private fun canPost(context: Context, manager: NotificationManager): Boolean {
        if (!manager.areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return true
    }

    private fun build(
        context: Context,
        update: Update,
        attachHyperIsland: Boolean,
    ): Notification {
        val stageLabel = stageLabel(update.stage)
        val detail = detailText(update, stageLabel)
        val route = routeText(update)
        val title = "TỚI · $stageLabel".take(80)
        val contentText = detail.ifBlank { route }
            .ifBlank { "Chuyến TỚI đang hoạt động" }
            .take(160)

        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setColor(BRAND_COLOR)
            .setContentTitle(title)
            .setContentText(contentText)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
        if (route.isNotBlank() && detail.isNotBlank()) {
            builder.setSubText(route.take(120))
        }
        update.contentIntent?.let(builder::setContentIntent)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
            builder.setStyle(progressStyle(context, update.stage))
            // Android 16 Live Updates short status text.
            builder.setShortCriticalText(shortStageLabel(update.stage))
            if (Build.VERSION.SDK_INT_FULL >= FULL_SDK_36_1) {
                // Added in API 36.1; calling it on 36.0 would throw.
                builder.setRequestPromotedOngoing(true)
            }
        } else {
            // Standard ongoing fallback below Android 16.
            builder.setProgress(100, stageProgress(update.stage), false)
        }

        if (attachHyperIsland) {
            attachFocusExtras(builder, context, stageLabel, detail, route)
        }
        return builder.build()
    }

    private fun stageLabel(stage: Stage): String = when (stage) {
        Stage.Assigned -> "Đang đến điểm đón"
        Stage.ArrivedPickup -> "Đã đến điểm đón"
        Stage.InTrip -> "Đang di chuyển"
    }

    private fun shortStageLabel(stage: Stage): String = when (stage) {
        Stage.Assigned -> "Đang đến"
        Stage.ArrivedPickup -> "Đã đến"
        Stage.InTrip -> "Đang đi"
    }

    private fun stageProgress(stage: Stage): Int = when (stage) {
        Stage.Assigned -> 10
        Stage.ArrivedPickup -> SEGMENT_APPROACH
        Stage.InTrip -> 70
    }

    private fun detailText(update: Update, stageLabel: String): String {
        val status = update.statusText
            ?.let(::clean)
            ?.takeIf { it.isNotBlank() && !it.equals(stageLabel, ignoreCase = true) }
        return listOfNotNull(
            status,
            update.etaLabel?.let(::clean)?.takeIf(String::isNotBlank),
            update.fareLabel?.let(::clean)?.takeIf(String::isNotBlank),
        ).joinToString(" · ").take(120)
    }

    private fun routeText(update: Update): String {
        val pickup = update.pickupLabel?.let(::clean)?.takeIf(String::isNotBlank)
        val dropoff = update.dropoffLabel?.let(::clean)?.takeIf(String::isNotBlank)
        if (pickup == null && dropoff == null) return ""
        if (pickup == null) return "Đến $dropoff".take(120)
        if (dropoff == null) return "Từ $pickup".take(120)
        return "$pickup → $dropoff".take(120)
    }

    private fun clean(value: String): String =
        value.replace('\n', ' ').replace('\r', ' ').trim()

    // ProgressStyle is API 36 (BAKLAVA). The only call site is inside the
    // build() branch guarded by SDK_INT >= BAKLAVA; the annotation teaches
    // lint that guard and keeps future unguarded callers flagged.
    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun applyProgressSegments(style: Notification.ProgressStyle): Notification.ProgressStyle =
        style
            .setStyledByProgress(true)
            .setProgressPoints(
                listOf(
                    Notification.ProgressStyle.Point(SEGMENT_APPROACH)
                        .setColor(BRAND_COLOR),
                    Notification.ProgressStyle.Point(SEGMENT_APPROACH + SEGMENT_RIDE)
                        .setColor(Color.rgb(14, 18, 32)),
                ),
            )
            .setProgressSegments(
                listOf(
                    Notification.ProgressStyle.Segment(SEGMENT_APPROACH)
                        .setColor(BRAND_COLOR),
                    Notification.ProgressStyle.Segment(SEGMENT_RIDE)
                        .setColor(Color.rgb(14, 18, 32)),
                ),
            )

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun progressStyle(context: Context, stage: Stage): Notification.ProgressStyle =
        applyProgressSegments(
            Notification.ProgressStyle()
                .setProgress(stageProgress(stage))
                .setProgressTrackerIcon(
                    Icon.createWithResource(
                        context,
                        android.R.drawable.ic_menu_mylocation,
                    ),
                ),
        )

    /**
     * Xiaomi HyperOS 3 focus/ Super Island extra. The JSON shape follows the
     * official `param_v2` taxi template; `miui.focus.pics` carries the app mark.
     * Only called when [hyperIslandAvailable] returned true.
     */
    private fun attachFocusExtras(
        builder: Notification.Builder,
        context: Context,
        stageLabel: String,
        detail: String,
        route: String,
    ) {
        val json = buildFocusJson(stageLabel, detail, route)
        if (json.toByteArray(Charsets.UTF_8).size > MAX_FOCUS_JSON_BYTES) return
        val pics = Bundle().apply {
            putParcelable(
                PIC_ISLAND_ICON,
                Icon.createWithResource(context, R.mipmap.ic_launcher),
            )
        }
        val extras = Bundle().apply {
            putString(EXTRA_FOCUS_PARAM, json)
            putBundle(EXTRA_FOCUS_PICS, pics)
        }
        builder.addExtras(extras)
    }

    private fun buildFocusJson(
        stageLabel: String,
        detail: String,
        route: String,
    ): String {
        val islandContent = detail.ifBlank { route }
            .ifBlank { stageLabel }
            .take(64)
        val baseContent = listOf(detail, route)
            .filter(String::isNotBlank)
            .joinToString(" · ")
            .ifBlank { stageLabel }
            .take(96)
        val ticker = listOf(stageLabel, detail)
            .filter(String::isNotBlank)
            .joinToString(" · ")
            .take(64)

        val textInfo = JSONObject()
            .put("frontTitle", "TỚI")
            .put("title", stageLabel.take(48))
            .put("content", islandContent)
            .put("useHighLight", true)
        val island = JSONObject()
            .put("islandProperty", 1)
            .put(
                "bigIslandArea",
                JSONObject().put(
                    "imageTextInfoLeft",
                    JSONObject()
                        .put("type", 1)
                        .put("textInfo", textInfo),
                ),
            )
            .put(
                "smallIslandArea",
                JSONObject().put(
                    "picInfo",
                    JSONObject()
                        .put("type", 1)
                        .put("pic", PIC_ISLAND_ICON),
                ),
            )
        val paramV2 = JSONObject()
            .put("protocol", 1)
            .put("business", "taxi")
            .put("enableFloat", true)
            .put("updatable", true)
            .put("ticker", ticker)
            .put("aodTitle", stageLabel.take(24))
            .put("param_island", island)
            .put(
                "baseInfo",
                JSONObject()
                    .put("title", "TỚI · ${stageLabel.take(40)}")
                    .put("content", baseContent)
                    .put("type", 2),
            )
        return JSONObject().put("param_v2", paramV2).toString()
    }

    private fun focusProtocolVersion(context: Context): Int = runCatching {
        Settings.System.getInt(
            context.contentResolver,
            FOCUS_PROTOCOL_SETTING,
            0,
        )
    }.getOrDefault(0)

    private fun canShowFocus(context: Context): Boolean = runCatching {
        val extras = Bundle().apply { putString("package", context.packageName) }
        context.contentResolver.call(
            Uri.parse(FOCUS_PROVIDER_URI),
            "canShowFocus",
            null,
            extras,
        )?.getBoolean("canShowFocus", false) ?: false
    }.getOrDefault(false)

    /**
     * `persist.sys.feature.island` is a gate, not the only signal: if reflection
     * is blocked by hidden-API policy, return null and let the focus protocol
     * plus [canShowFocus] decide. The provider is the authoritative permission.
     */
    private fun islandFeatureEnabled(): Boolean? = runCatching {
        val clazz = Class.forName("android.os.SystemProperties")
        val method = clazz.getDeclaredMethod(
            "getBoolean",
            String::class.java,
            Boolean::class.javaPrimitiveType,
        )
        method.invoke(null, ISLAND_FEATURE_PROPERTY, false) as? Boolean
    }.getOrNull()
}
