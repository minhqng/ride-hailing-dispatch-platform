package dev.ridehailing.mobile.presentation.driver.trip

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import dev.ridehailing.mobile.presentation.designsystem.theme.RideHailingTheme
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/** Debug-only host; each Activity instance installs the unchanged PickupPinEntry component. */
class PickupPinRecreationTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val fixture = checkNotNull(PickupPinRecreationFixtures.current)
        fixture.activityCreations.incrementAndGet()
        setContent {
            RideHailingTheme {
                PickupPinEntry(
                    expectedLength = 6,
                    onSubmit = { fixture.submittedPins.add(it) }
                )
            }
        }
    }
}

/** In-memory test bridge only; submitted values are never logged or persisted. */
class PickupPinRecreationFixture {
    val activityCreations = AtomicInteger()
    val submittedPins = ConcurrentLinkedQueue<String>()
}

object PickupPinRecreationFixtures {
    @Volatile
    var current: PickupPinRecreationFixture? = null
}