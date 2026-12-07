package dev.ridehailing.mobile.presentation.toi

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Continuous position of a map bottom sheet, expressed as a fraction between
 * its collapsed and expanded anchors.
 *
 * `0f` is collapsed (only [ToiSheet]'s peek height is visible), `1f` is the
 * expanded anchor. Sheets that genuinely benefit from a middle resting point
 * declare it through [anchors]; every other sheet keeps two anchors.
 *
 * The owner rejected the previous binary collapse/expand toggle: every drag
 * delta is written here, so the sheet edge tracks the finger frame by frame and
 * only release animates to an anchor. A running settle is cancelled as soon as
 * a new drag starts, so gestures may interrupt and resume.
 */
@Stable
class ToiSheetState internal constructor(
    initialFraction: Float,
    private val anchors: List<Float>,
) {
    private var position by mutableFloatStateOf(initialFraction.coerceIn(0f, 1f))
    private var settleJob: Job? = null

    /** Current anchor-space position; read by the sheet's layout phase. */
    val fraction: Float get() = position

    /** True only at the collapsed anchor. */
    val isCollapsed: Boolean get() = position <= anchors.first() + 0.001f

    /**
     * Applies a drag delta without animating, so intermediate offsets render
     * during the gesture. Any running settle yields to the new gesture.
     */
    fun dragBy(deltaFraction: Float) {
        cancelSettle()
        position = (position + deltaFraction).coerceIn(0f, 1f)
    }

    /** Absolute move without animation. */
    fun snapTo(fraction: Float) {
        cancelSettle()
        position = fraction.coerceIn(0f, 1f)
    }

    fun cancelSettle() {
        settleJob?.cancel()
        settleJob = null
    }

    /**
     * Settles after release. A fling above [minFlingPxPerSecond] wins over the
     * nearest-anchor rule; a slow release finishes the nearest travel.
     */
    fun settle(
        scope: CoroutineScope,
        velocityPxPerSecond: Float,
        rangePx: Float,
        minFlingPxPerSecond: Float,
    ) {
        val range = rangePx.coerceAtLeast(1f)
        // Screen Y grows downwards: an upward fling (negative) expands.
        val velocityFraction = -velocityPxPerSecond / range
        val minFlingFraction = minFlingPxPerSecond / range
        val target = when {
            velocityFraction >= minFlingFraction -> anchors.last()
            velocityFraction <= -minFlingFraction -> anchors.first()
            else -> anchors.minByOrNull { abs(it - position) } ?: position
        }
        cancelSettle()
        settleJob = scope.launch { animateTo(target, velocityFraction) }
    }

    suspend fun animateTo(target: Float, initialVelocity: Float = 0f) {
        val clamped = target.coerceIn(0f, 1f)
        val animatable = Animatable(position)
        animatable.animateTo(
            targetValue = clamped,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessMediumLow
            ),
            initialVelocity = initialVelocity
        ) {
            position = value
        }
        position = clamped
    }

    suspend fun expand() {
        cancelSettle()
        animateTo(anchors.last())
    }

    suspend fun collapse() {
        cancelSettle()
        animateTo(anchors.first())
    }

    suspend fun toggle() {
        if (isCollapsed) expand() else collapse()
    }

    companion object {
        internal val DEFAULT_ANCHORS = listOf(0f, 1f)

        /** Release speed that flings to the far anchor instead of the nearest. */
        const val MIN_FLING_DP_PER_SECOND = 320f

        val Saver: Saver<ToiSheetState, Float> = Saver(
            save = { it.fraction },
            restore = { ToiSheetState(it, DEFAULT_ANCHORS) }
        )
    }
}

/** Remembers the sheet position across configuration changes. */
@Composable
fun rememberToiSheetState(initiallyExpanded: Boolean = true): ToiSheetState =
    rememberSaveable(saver = ToiSheetState.Saver) {
        ToiSheetState(if (initiallyExpanded) 1f else 0f, ToiSheetState.DEFAULT_ANCHORS)
    }

/** Launches a toggle from a caller-owned scope (e.g. a navigation focus request). */
fun ToiSheetState.toggleIn(scope: CoroutineScope) {
    scope.launch { toggle() }
}

/**
 * Draggable grab area of a [ToiSheet].
 *
 * Deliberately a real 48 dp control: dragging is continuous, and one tap moves
 * to the other anchor for users who cannot drag. The accessibility label always
 * names the action the tap performs.
 */
@Composable
fun ToiSheetHandle(
    state: ToiSheetState,
    // Read at gesture time, never captured at composition: the sheet only
    // knows its travel after it has been measured once.
    rangePx: () -> Float,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val collapsed by remember { derivedStateOf { state.isCollapsed } }
    val minFlingPx = with(density) { ToiSheetState.MIN_FLING_DP_PER_SECOND.dp.toPx() }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .semantics {
                contentDescription = if (collapsed) "Mở rộng bảng" else "Thu gọn bảng"
                stateDescription = if (collapsed) "Bảng đang thu gọn" else "Bảng đang mở rộng"
            }
            .clickable(enabled = enabled, role = Role.Button) {
                scope.launch { state.toggle() }
            }
            .draggable(
                state = rememberDraggableState { delta ->
                    // Finger up (negative delta) grows the sheet.
                    state.dragBy(-delta / rangePx().coerceAtLeast(1f))
                },
                orientation = Orientation.Vertical,
                enabled = enabled,
                onDragStarted = { state.cancelSettle() },
                onDragStopped = { velocity ->
                    state.settle(scope, velocity, rangePx(), minFlingPx)
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(width = 42.dp, height = 4.dp)
                .background(ToiBrand.Line, CircleShape)
        )
    }
}

/**
 * Map bottom sheet whose height follows a continuous drag.
 *
 * Layout contract: the parent gives this composable a width; the sheet reports
 * only its peek→content slot height, so a map placed in the same Column with
 * `Modifier.weight(1f)` grows continuously while the sheet is dragged down. The
 * sheet content is always measured at its natural height (capped by
 * [maxHeight]) and the slot clips it, so text never reflows mid-gesture and the
 * handle stays under the finger.
 *
 * Sheet movement and content scrolling coordinate through nested scroll: while
 * the sheet is not fully open, an upward drag on the body opens the sheet first;
 * at the top of the body, a downward drag closes it instead of fighting the list.
 */
@Composable
fun ToiSheet(
    state: ToiSheetState,
    peekHeight: Dp,
    maxHeight: Dp,
    modifier: Modifier = Modifier,
    dragEnabled: Boolean = true,
    showHandle: Boolean = true,
    containerColor: Color = Color.White,
    contentColor: Color = ToiBrand.Navy,
    shape: Shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
    shadowElevation: Dp = 24.dp,
    contentPadding: PaddingValues = PaddingValues(start = 20.dp, end = 20.dp, bottom = 18.dp),
    contentSpacing: Dp = 14.dp,
    /** False when the caller owns its own scroll area plus a pinned footer. */
    scrollableBody: Boolean = true,
    resetKey: Any? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    // Plain holder, deliberately not snapshot state: it is written during the
    // layout pass and only read at gesture time, so it must not invalidate
    // composition/measure again.
    val rangeHolder = remember { floatArrayOf(1f) }
    LaunchedEffect(resetKey) { scrollState.scrollTo(0) }

    val nestedScrollConnection = remember(state, scrollState, dragEnabled) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!dragEnabled) return Offset.Zero
                // Opening the sheet takes priority over scrolling its body.
                if (available.y < 0f && state.fraction < 1f) {
                    state.dragBy(-available.y / rangeHolder[0].coerceAtLeast(1f))
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (!dragEnabled) return Offset.Zero
                // Body already at its top: a downward drag closes the sheet.
                if (available.y > 0f && !scrollState.canScrollBackward && state.fraction > 0f) {
                    scope.launch { state.collapse() }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }
        }
    }

    Layout(
        content = {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = shape,
                color = containerColor,
                contentColor = contentColor,
                shadowElevation = shadowElevation
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (showHandle) {
                        ToiSheetHandle(state = state, rangePx = { rangeHolder[0] }, enabled = dragEnabled)
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (scrollableBody) {
                                    Modifier
                                        .nestedScroll(nestedScrollConnection)
                                        .verticalScroll(scrollState)
                                } else {
                                    Modifier
                                }
                            )
                            .padding(contentPadding)
                            .padding(top = if (showHandle) 6.dp else 18.dp),
                        verticalArrangement = Arrangement.spacedBy(contentSpacing)
                    ) {
                        content()
                    }
                }
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .clipToBounds()
    ) { measurables, constraints ->
        val maxPx = with(density) { maxHeight.toPx() }.roundToInt()
            .coerceAtMost(constraints.maxHeight)
            .coerceAtLeast(0)
        val peekPx = with(density) { peekHeight.toPx() }.roundToInt().coerceIn(0, maxPx)
        val placeable = measurables.first().measure(
            Constraints(
                minWidth = constraints.minWidth,
                maxWidth = constraints.maxWidth,
                minHeight = 0,
                maxHeight = maxPx
            )
        )
        val contentPx = placeable.height.coerceIn(0, maxPx)
        val range = (contentPx - peekPx).coerceAtLeast(0)
        rangeHolder[0] = range.toFloat()
        val slot = (peekPx + range * state.fraction).roundToInt().coerceIn(0, constraints.maxHeight)
        layout(constraints.maxWidth, slot) {
            placeable.place(0, 0)
        }
    }
}
