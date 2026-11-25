package dev.ridehailing.mobile.debug

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Surface
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import dev.ridehailing.mobile.presentation.driver.trip.PickupPinEntry

/**
 * Debug-only host for the isolated pickup PIN component. It exists to prove the
 * clear PIN does not survive process destruction; it never fabricates a
 * verification result or enables Start.
 */
class PickupPinPersistenceProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            RideHailingTheme {
                Surface {
                    PickupPinEntry(
                        expectedLength = 6,
                        onSubmit = { Log.i(TAG, "submit observed (value not logged)") }
                    )
                }
            }
        }
    }

    private companion object {
        const val TAG = "PickupPinProof"
    }
}
