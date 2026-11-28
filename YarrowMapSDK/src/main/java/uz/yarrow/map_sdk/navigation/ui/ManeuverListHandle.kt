// The affordance that says the instruction banner opens: a wide, flat chevron along the card's
// bottom edge, pointing down on the banner (it unrolls into the route's steps) and up on the
// maneuver panel (it rolls back into the banner), as the guidance card of Apple Maps carries a
// grabber where it extends. A moment after the banner first shows, the chevron nudges down twice,
// so the hint is noticed without a word (not with animations turned off). Port of the iOS SDK's
// Navigation/UI/ManeuverListHandle.swift.
//
// The cards also follow a pull: down on the banner opens the steps, up on the panel's heading or
// handle closes them (`tapAndPull`), like the sheet the handle makes them look like.

package uz.yarrow.map_sdk.navigation.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max

/** The chevron row at the bottom of the banner (down) and of the maneuver panel (up). */
internal object ManeuverListHandle {

    enum class Direction { DOWN, UP }

    /** Height of the row, chevron and margins included. */
    val height = 22.dp

    /** The drag distance (dp) after which a touch is a drag, never a tap. */
    const val MINIMUM_DRAG = 12f

    /** The pull (dp) that opens / closes. */
    const val PULL_THRESHOLD = 28f

    /**
     * Whether a drag that moved [translationX] / [translationY] and was released at [velocityY]
     * (dp/s) is a pull in [direction]: the finger (or half its flick, projected with UIKit's normal
     * deceleration over 0.5 s) went far enough that way, more vertically than sideways.
     */
    fun isPull(direction: Direction, translationX: Float, translationY: Float, velocityY: Float): Boolean {
        val sign = if (direction == Direction.DOWN) 1f else -1f
        val predictedY = translationY + velocityY * 0.5f
        val pull = max(translationY * sign, predictedY * sign * 0.5f)
        return pull > PULL_THRESHOLD && abs(translationX) < pull
    }
}

/**
 * The chevron row. Decorative to accessibility on the banner, whose instruction carries the "show
 * all maneuvers" action; the panel makes it a button of its own.
 *
 * @param nudgesOnAppear nudge the chevron a moment after it first appears.
 */
@Composable
internal fun ManeuverListHandle(
    direction: ManeuverListHandle.Direction,
    modifier: Modifier = Modifier,
    nudgesOnAppear: Boolean = false,
) {
    val colors = NavigationUIStyle.colors()
    val offset = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (!nudgesOnAppear || !areAnimationsEnabled()) return@LaunchedEffect
        // Two short dips in the chevron's direction, after the card has settled in.
        val target = if (direction == ManeuverListHandle.Direction.DOWN) 3f else -3f
        delay(1_200)
        repeat(2) {
            launch { offset.animateTo(target, tween(160, easing = EaseOut)) }
            delay(160)
            launch { offset.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = 385.5f)) }
            delay(420)
        }
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(ManeuverListHandle.height)
            .padding(bottom = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        // `chevron.compact.down` / `.up`: a flat chevron, 19.7 x 6.3 dp, drawn (icon sets have no
        // compact chevron).
        Canvas(
            Modifier
                .offset { IntOffset(0, offset.value.dp.roundToPx()) }
                .size(width = 19.7.dp, height = 16.dp),
        ) {
            val sign = if (direction == ManeuverListHandle.Direction.DOWN) 1f else -1f
            val halfWidth = 8.65.dp.toPx()
            val halfHeight = 1.95.dp.toPx() * sign
            val path = Path().apply {
                moveTo(center.x - halfWidth, center.y - halfHeight)
                lineTo(center.x, center.y + halfHeight)
                lineTo(center.x + halfWidth, center.y - halfHeight)
            }
            drawPath(path, colors.secondaryLabel, style = Stroke(2.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/**
 * A tap ([onTap], optional) and a vertical pull in [direction] ([onPull]) on the element: iOS's
 * tap gesture with the simultaneous pull. A touch that moved 12 dp is a drag and never a tap; a
 * tap a child consumed (a button inside the card) is not this element's.
 */
@Composable
internal fun Modifier.tapAndPull(
    direction: ManeuverListHandle.Direction,
    onTap: (() -> Unit)?,
    onPull: () -> Unit,
): Modifier {
    val tap by rememberUpdatedState(onTap)
    val pull by rememberUpdatedState(onPull)
    val hasTap = onTap != null
    return pointerInput(direction, hasTap) {
        val minimumDrag = ManeuverListHandle.MINIMUM_DRAG.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val tracker = VelocityTracker().apply { addPosition(down.uptimeMillis, down.position) }
            var dragging = false
            var last: PointerInputChange = down
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                tracker.addPosition(change.uptimeMillis, change.position)
                if (!dragging && (change.position - down.position).getDistance() >= minimumDrag) dragging = true
                if (dragging) change.consume()
                last = change
                if (!change.pressed) break
            }
            if (dragging) {
                val translation = last.position - down.position
                val velocity = tracker.calculateVelocity()
                val pulled = ManeuverListHandle.isPull(
                    direction,
                    translationX = translation.x.toDp().value,
                    translationY = translation.y.toDp().value,
                    velocityY = velocity.y.toDp().value,
                )
                if (pulled) pull()
            } else if (hasTap && !last.pressed && !last.isConsumed) {
                tap?.invoke()
            }
        }
    }
}
