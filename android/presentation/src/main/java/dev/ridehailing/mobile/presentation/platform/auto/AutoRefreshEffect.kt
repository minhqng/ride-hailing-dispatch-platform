package dev.ridehailing.mobile.presentation.platform.auto

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.time.Duration

/**
 * Lifecycle-aware polling loop for a Compose screen.
 *
 * The loop starts as soon as the composition is [enabled], [visible], and the
 * host lifecycle reaches [Lifecycle.State.STARTED]. [block] runs immediately
 * and then at least [interval] after each run *start*, so a run faster than
 * [interval] is followed by exactly [interval] of idle time and a run that
 * overruns it is followed immediately. Runs never overlap and never start
 * closer together than [interval]. The loop is cancelled when the lifecycle
 * drops below `STARTED`, when `enabled` or `visible` becomes false, when [key]
 * or [interval] changes, or when the composable leaves the composition.
 * Returning to the foreground (or re-enabling the screen) starts a fresh
 * immediate run.
 *
 * Use this for feeds without a push channel: home active-trip summary, trip
 * history, membership, earnings, and chat fallback. Prefer SSE/WebSocket
 * streams for live trip progress or chat whenever a healthy stream is
 * available; polling is the fallback and should not duplicate a stream.
 *
 * [key] identifies the current screen/trip. Change it when the viewed trip or
 * feed changes so the old loop cannot write into the new screen and backoff
 * starts clean. Pass `visible = false` for offscreen pager pages or overlays
 * that do not need updates; `STARTED` alone cannot detect those cases.
 *
 * Battery rules: use the longest interval the UI can tolerate (roughly 5s for
 * an active trip, 15-30s for history, membership, and earnings), keep a single
 * loop per feed, and let the lifecycle cancel it in the background. A failed
 * attempt backs off from 2s up to 30s and resets after a success.
 *
 * @param interval minimum period between run starts; must be positive.
 * @param enabled set false to pause polling without removing the composable.
 * @param visible set false for composed but not currently visible screens.
 * @param key stable screen/trip identity; changing it restarts the loop.
 * @param backoff retry policy used when [block] throws.
 * @param block refresh action. Throw to signal failure, return normally for
 *   success. It should cooperate with cancellation.
 */
@Composable
fun AutoRefreshEffect(
    interval: Duration,
    enabled: Boolean = true,
    visible: Boolean = true,
    key: Any? = Unit,
    backoff: AutoRefreshBackoff = AutoRefreshBackoff(),
    block: suspend () -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestBlock = rememberUpdatedState(block)
    val controller = remember(backoff) { AutoRefreshController(backoff = backoff) }

    // Covers disposal while STARTED. Key/interval changes are handled by the
    // cancellation below and must not call stop() after the replacement loop
    // has started.
    DisposableEffect(controller) {
        onDispose { controller.stop() }
    }

    LaunchedEffect(lifecycleOwner, enabled, visible, key, interval, backoff) {
        if (!autoRefreshShouldRun(enabled = enabled, visible = visible)) {
            return@LaunchedEffect
        }

        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            controller.start(
                scope = this,
                interval = interval,
                key = key
            ) {
                // Always run the latest lambda without restarting the loop on
                // every recomposition.
                latestBlock.value()
            }.join()
        }
    }
}

/**
 * Pure gating rule for [AutoRefreshEffect], split out so its disabled and
 * invisible behaviour can be tested without an Android lifecycle runtime.
 */
internal fun autoRefreshShouldRun(enabled: Boolean, visible: Boolean): Boolean =
    enabled && visible
