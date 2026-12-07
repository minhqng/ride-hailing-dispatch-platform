package dev.ridehailing.mobile.demo

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import dev.ridehailing.mobile.notification.ToiTripLiveUpdateNotifier
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.toi.ToiDemoApp
import dev.ridehailing.mobile.presentation.toi.ToiDemoData
import dev.ridehailing.mobile.presentation.toi.ToiDemoScreen
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.ToiTripStage
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendSession
import dev.ridehailing.mobile.presentation.toi.routing.ToiRoutingMode
import dev.ridehailing.mobile.presentation.toi.seedToiDemo
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

/**
 * Debug-only TỚI UI demo. Launch with:
 * adb shell am start -n dev.ridehailing.mobile/.demo.ToiDemoActivity --es screen home
 * screen = home | search | booking | matching | trip | complete | history | promos |
 *          account | driver | driver-offer | driver-pickup | driver-trip |
 *          driver-complete | driver-trips | driver-income | driver-account
 *
 * Optional backend mode (both tokens required):
 * --es gateway http://10.0.2.2:8080
 * --es riderToken <Rider JWT>
 * --es driverToken <Driver JWT>
 * --es driverId driver-a
 * --es driverSessionEpoch 1
 * --es driverSessionId <session id>
 *
 * This is a debug build only. A launch with both tokens stores the resulting
 * session in app-private SharedPreferences. Later launches without those extras
 * (including the launcher alias "TỚI Demo", see src/debug/AndroidManifest.xml)
 * restore it, so the demo keeps working after USB and `adb reverse` are gone.
 * Explicit extras override stored values; optional fields supplied without
 * tokens (gateway, driverId, epoch, sessionId) update the stored session.
 *
 * Clear the stored session before launching the local demo:
 * adb shell am start -n dev.ridehailing.mobile/.demo.ToiDemoActivity \
 *     --ez clearSession true
 * `clearSession` wins over other extras for that launch. Uninstalling the debug
 * app also removes the store; there is intentionally no visible production
 * control.
 *
 * Routing defaults to the backend Gateway's `/routing` prefix, so the emulator
 * keeps 10.0.2.2 and a physical device launched with
 * `gateway=http://127.0.0.1:8080` routes through 127.0.0.1. Override explicitly:
 * --es routingBaseUrl http://127.0.0.1:8080/routing
 * --es routingMode gateway|local   (local targets direct Valhalla, no auth)
 *
 * Tokens are never logged. The debug store keeps them as plain text inside the
 * app's private sandbox (not encrypted), so treat the debug APK's data as
 * sensitive and clear it when the demo tokens are no longer needed.
 *
 * While an active trip is on screen, the Activity mirrors its stage into a
 * silent ongoing notification: Android 16 ProgressStyle where available, the
 * official Xiaomi HyperOS 3 focus/Super Island extras when the device permits
 * them, and a standard ongoing fallback elsewhere. The in-app island pill stays
 * the fallback if notifications are denied; the demo never blocks on that.
 */
// registerForActivityResult here is the androidx.activity ComponentActivity
// API (the project has no androidx.fragment dependency at all, so the
// InvalidFragmentVersionForActivityResult version lookup cannot succeed).
@SuppressLint("InvalidFragmentVersionForActivityResult")
class ToiDemoActivity : ComponentActivity() {
    /** Bumped on permission grants and onResume so a dropped first post retries. */
    private val liveUpdateRevision = mutableIntStateOf(0)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        // Never gates the demo. Denial only means the in-app pill is used.
        liveUpdateRevision.intValue += 1
    }

    private val liveUpdateContentIntent: PendingIntent by lazy {
        PendingIntent.getActivity(
            this,
            ToiTripLiveUpdateNotifier.NOTIFICATION_ID,
            Intent(this, ToiDemoActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val screen = intent.getStringExtra("screen")
        val routingBaseUrl = intent.getStringExtra("routingBaseUrl")
            ?.takeIf { it.isNotBlank() }
        val routingMode = when (
            intent.getStringExtra("routingMode")?.trim()?.lowercase(Locale.US)
        ) {
            "local", "valhalla", "localvalhalla", "local-valhalla" ->
                ToiRoutingMode.LocalValhalla
            else -> ToiRoutingMode.Gateway
        }
        val sessionStore = ToiDemoSessionStore(this)
        val launch = resolveToiDemoLaunch(
            persisted = sessionStore.load(),
            overrides = intent.toiLaunchOverrides(),
            defaultGateway = DEFAULT_GATEWAY,
        )
        if (launch.clearPersistedSession) {
            sessionStore.clear()
        }
        if (launch.persistSession) {
            launch.session?.let(sessionStore::save)
        }
        val backendSession = launch.session
        val liveUpdateContext = applicationContext
        ToiTripLiveUpdateNotifier.ensureChannel(this)
        requestNotificationPermissionIfNeeded()

        setContent {
            val coroutineScope = rememberCoroutineScope()
            val state = rememberToiDemoState(
                screen = screen,
                backendSession = backendSession,
                routingBaseUrl = routingBaseUrl,
                routingMode = routingMode,
                coroutineScope = coroutineScope,
            )
            LaunchedEffect(state, liveUpdateRevision.intValue) {
                snapshotFlow { state.toiLiveUpdate(liveUpdateContentIntent) }
                    .distinctUntilChanged()
                    .collect { update ->
                        if (update == null) {
                            ToiTripLiveUpdateNotifier.cancel(liveUpdateContext)
                        } else {
                            val hyperIsland = withContext(Dispatchers.IO) {
                                ToiTripLiveUpdateNotifier.hyperIslandAvailable(
                                    liveUpdateContext,
                                )
                            }
                            ToiTripLiveUpdateNotifier.update(
                                liveUpdateContext,
                                update,
                                hyperIsland,
                            )
                        }
                    }
            }
            RideHailingTheme(darkTheme = false) {
                ToiDemoApp(state = state)
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (hasNotificationPermission()) return
        runCatching {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /**
     * A trip notification can be requested before the POST_NOTIFICATIONS dialog
     * resolves, so re-post on every resume. This also re-probes Xiaomi's
     * canShowFocus after the user enables Focus notifications in Settings.
     */
    override fun onResume() {
        super.onResume()
        if (hasNotificationPermission()) {
            ToiTripLiveUpdateNotifier.invalidateHyperIslandCache()
            liveUpdateRevision.intValue += 1
        }
    }

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private companion object {
        const val DEFAULT_GATEWAY = "http://10.0.2.2:8080"
    }
}

private fun Intent.toiLaunchOverrides(): ToiDemoLaunchOverrides = ToiDemoLaunchOverrides(
    gateway = getStringExtra("gateway")?.takeIf { it.isNotBlank() },
    riderToken = getStringExtra("riderToken"),
    driverToken = getStringExtra("driverToken"),
    driverId = getStringExtra("driverId"),
    driverSessionEpoch = toiSessionEpochExtra(),
    driverSessionId = getStringExtra("driverSessionId"),
    clearSession = getBooleanExtra("clearSession", false) ||
        getStringExtra("clearSession")?.trim().equals("true", ignoreCase = true),
)

/** Accepts both `--el`/`--ez` numeric extras and the historical string form. */
private fun Intent.toiSessionEpochExtra(): Long? {
    if (!hasExtra("driverSessionEpoch")) {
        return null
    }
    return getLongExtra("driverSessionEpoch", -1L).takeIf { it >= 0L }
        ?: getStringExtra("driverSessionEpoch")?.toLongOrNull()?.takeIf { it >= 0L }
}

private val TOI_ACTIVE_TRIP_STAGES = setOf(
    ToiTripStage.DriverAssigned,
    ToiTripStage.ArrivedPickup,
    ToiTripStage.InTrip,
)

/**
 * Maps the visible screen + trip stage onto a live-update stage. Matching,
 * offers, histories and terminal screens deliberately map to null, which is
 * what cancels the ongoing notification.
 */
internal fun toiLiveStageFor(
    screen: ToiDemoScreen,
    tripStage: ToiTripStage,
): ToiTripLiveUpdateNotifier.Stage? {
    if (tripStage !in TOI_ACTIVE_TRIP_STAGES) return null
    val visibleTrip = when (screen) {
        ToiDemoScreen.ActiveTrip -> true
        ToiDemoScreen.DriverPickup -> tripStage != ToiTripStage.InTrip
        ToiDemoScreen.DriverInTrip -> tripStage == ToiTripStage.InTrip
        else -> false
    }
    if (!visibleTrip) return null
    return when (tripStage) {
        ToiTripStage.DriverAssigned -> ToiTripLiveUpdateNotifier.Stage.Assigned
        ToiTripStage.ArrivedPickup -> ToiTripLiveUpdateNotifier.Stage.ArrivedPickup
        ToiTripStage.InTrip -> ToiTripLiveUpdateNotifier.Stage.InTrip
        else -> null
    }
}

/**
 * Builds the notification model from display state only. The pickup PIN,
 * tokens and raw backend payloads are intentionally never read here.
 */
internal fun ToiDemoState.toiLiveUpdate(
    contentIntent: PendingIntent?,
): ToiTripLiveUpdateNotifier.Update? {
    val stage = toiLiveStageFor(screen, tripStage) ?: return null
    return ToiTripLiveUpdateNotifier.Update(
        stage = stage,
        statusText = backendStatus,
        etaLabel = when (tripStage) {
            ToiTripStage.DriverAssigned -> ToiDemoData.ETA
            ToiTripStage.ArrivedPickup -> "Đang chờ"
            ToiTripStage.InTrip -> "12 phút"
            else -> null
        },
        fareLabel = fareLabel,
        pickupLabel = driverPickupLabel,
        dropoffLabel = driverDropoffLabel,
        contentIntent = contentIntent,
    )
}

@androidx.compose.runtime.Composable
private fun rememberToiDemoState(
    screen: String?,
    backendSession: ToiBackendSession?,
    routingBaseUrl: String?,
    routingMode: ToiRoutingMode,
    coroutineScope: kotlinx.coroutines.CoroutineScope,
): ToiDemoState = androidx.compose.runtime.remember(
    backendSession,
    routingBaseUrl,
    routingMode,
) {
    ToiDemoState(
        backendSession = backendSession,
        routingBaseUrl = routingBaseUrl,
        routingMode = routingMode,
        scope = coroutineScope,
    ).also { seedToiDemo(it, screen) }
}
