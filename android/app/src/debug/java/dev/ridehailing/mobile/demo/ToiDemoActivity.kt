package dev.ridehailing.mobile.demo

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.rememberCoroutineScope
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.toi.ToiDemoApp
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.backend.ToiBackendSession
import dev.ridehailing.mobile.presentation.toi.routing.ToiRoutingMode
import dev.ridehailing.mobile.presentation.toi.seedToiDemo
import java.util.Locale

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
 */
class ToiDemoActivity : ComponentActivity() {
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

        setContent {
            val coroutineScope = rememberCoroutineScope()
            val state = rememberToiDemoState(
                screen = screen,
                backendSession = backendSession,
                routingBaseUrl = routingBaseUrl,
                routingMode = routingMode,
                coroutineScope = coroutineScope,
            )
            RideHailingTheme(darkTheme = false) {
                ToiDemoApp(state = state)
            }
        }
    }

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
