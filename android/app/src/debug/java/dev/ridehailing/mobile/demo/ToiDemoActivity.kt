package dev.ridehailing.mobile.demo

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
 * Routing defaults to the backend Gateway's `/routing` prefix, so the emulator
 * keeps 10.0.2.2 and a physical device launched with
 * `gateway=http://127.0.0.1:8080` routes through 127.0.0.1. Override explicitly:
 * --es routingBaseUrl http://127.0.0.1:8080/routing
 * --es routingMode gateway|local   (local targets direct Valhalla, no auth)
 *
 * Tokens are held only for this Activity process and are never logged.
 */
class ToiDemoActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val screen = intent.getStringExtra("screen")
        val gateway = intent.getStringExtra("gateway")
            ?.takeIf { it.isNotBlank() }
            ?: DEFAULT_GATEWAY
        val riderToken = intent.getStringExtra("riderToken").orEmpty()
        val driverToken = intent.getStringExtra("driverToken").orEmpty()
        val driverId = intent.getStringExtra("driverId").orEmpty()
        val sessionEpoch = intent.getLongExtra("driverSessionEpoch", -1L)
            .takeIf { it >= 0L }
            ?: intent.getStringExtra("driverSessionEpoch")?.toLongOrNull()
            ?: 0L
        val sessionId = intent.getStringExtra("driverSessionId").orEmpty()
        val routingBaseUrl = intent.getStringExtra("routingBaseUrl")
            ?.takeIf { it.isNotBlank() }
        val routingMode = when (
            intent.getStringExtra("routingMode")?.trim()?.lowercase(Locale.US)
        ) {
            "local", "valhalla", "localvalhalla", "local-valhalla" ->
                ToiRoutingMode.LocalValhalla
            else -> ToiRoutingMode.Gateway
        }
        val backendSession = if (riderToken.isNotBlank() && driverToken.isNotBlank()) {
            ToiBackendSession(
                gateway = gateway,
                riderToken = riderToken,
                driverToken = driverToken,
                driverId = driverId,
                driverSessionEpoch = sessionEpoch,
                driverSessionId = sessionId,
            )
        } else {
            null
        }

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
