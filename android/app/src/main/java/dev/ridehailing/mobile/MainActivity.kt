package dev.ridehailing.mobile

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

/**
 * Single Activity entry point for the application.
 *
 * Keeps responsibilities strictly thin: enables edge-to-edge display
 * and delegates root UI rendering to [RideHailingRoot].
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            RideHailingRoot()
        }
    }
}
