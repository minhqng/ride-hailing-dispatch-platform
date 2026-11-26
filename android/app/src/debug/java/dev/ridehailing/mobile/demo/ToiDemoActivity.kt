package dev.ridehailing.mobile.demo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.toi.ToiDemoApp
import dev.ridehailing.mobile.presentation.toi.ToiDemoState
import dev.ridehailing.mobile.presentation.toi.seedToiDemo

/**
 * Debug-only TỚI UI demo. Launch with:
 * adb shell am start -n dev.ridehailing.mobile/.demo.ToiDemoActivity --es screen home
 * screen = home | search | booking | matching | trip | complete | history | promos |
 *          account | driver | driver-offer | driver-pickup | driver-trip |
 *          driver-complete | driver-trips | driver-income | driver-account
 */
class ToiDemoActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val screen = intent.getStringExtra("screen")
        setContent {
            val state = rememberToiDemoState(screen)
            RideHailingTheme(darkTheme = false) {
                ToiDemoApp(state = state)
            }
        }
    }
}

@androidx.compose.runtime.Composable
private fun rememberToiDemoState(screen: String?): ToiDemoState =
    androidx.compose.runtime.remember {
        ToiDemoState().also { seedToiDemo(it, screen) }
    }
