package io.github.abuctf.yomu.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** So long somebody has to come down with the second tap. */
private const val SECOND_TAP = 150L

/** A finger that rests longer than this holds the phone, and has not tapped. */
private const val REST = 400L

/** And so long one has to rest that is meant. Whoever reads often has a thumb on the page for a moment before it moves. */
private const val HOLD = 600L

/** Slower than this, something that is stopped has nearly come to rest by itself. */
private val STOPS = 40.dp

/**
 * One finger moves, two fingers make it larger, a tap is a tap and two are two.
 *
 * A tap counts as the finger lifts. Only where a second one would make the page larger, which [mayZoom] says, and as long as [waits] is
 * true, it waits a moment for that one. [mayDrag] can turn a movement down at its start. Then it is left to whatever is around this,
 * such as turning the page. [onDown] stops what is still moving and says how fast that was, because such a touch is a stop and not a tap.
 * Or it says 0 and lets it go on, and then only a drag takes over.
 * With [keepsUpright] a stroke that goes nearly straight up or down doesn't move anything to the side.
 * [onHold] is for a finger that rests on something that stands still, and says whether that did anything. Then whatever this finger does until it is gone means nothing.
 */
internal suspend fun PointerInputScope.readGestures(
    onDrag: (Offset) -> Unit,
    onZoom: (factor: Float, around: Offset, pan: Offset) -> Unit,
    onLetGo: (Velocity) -> Unit,
    onDown: (Offset) -> Float,
    onTap: (Offset) -> Unit,
    onDoubleTap: (Offset) -> Unit,
    mayZoom: (Offset) -> Boolean,
    waits: () -> Boolean,
    mayDrag: (Offset) -> Boolean = { true },
    keepsUpright: () -> Boolean = { false },
    onHold: (Offset) -> Boolean = { false },
) = coroutineScope {
    var lastTap: Pair<Long, Offset>? = null
    var waitingTap: Job? = null

    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        waitingTap?.cancel()
        // Someone else's button. It can still turn out to be the start of a drag.
        val onButton = down.isConsumed
        val stopped = onDown(down.position) > STOPS.toPx()
        val tracker = VelocityTracker().apply { addPointerInputChange(down) }
        var travel = Offset.Zero
        var dragging = false
        var zooming = false
        var leftAlone = false
        // How far the two fingers were from each other when the second one came, and whether they have meant to make it larger since then.
        var spread = 0f
        var isLarger = false
        var firstLifted = 0L
        var isUpright = false
        var aside = 0f
        var mayHold = !onButton && !stopped
        var last = down.uptimeMillis

        while (true) {
            val event = if (!mayHold) awaitPointerEvent() else withTimeoutOrNull(maxOf(1, down.uptimeMillis + maxOf(HOLD, viewConfiguration.longPressTimeoutMillis) - last)) { awaitPointerEvent() }
            if (event == null) {
                mayHold = false
                if (!onHold(down.position)) continue
                lastTap = null
                onLetGo(Velocity.Zero)
                do {
                    val rest = awaitPointerEvent()
                    rest.changes.forEach { it.consume() }
                } while (rest.changes.any { it.pressed })
                break
            }
            last = event.changes.first().uptimeMillis
            val fingers = event.changes.filter { it.pressed }
            if (fingers.isEmpty()) {
                val up = event.changes.first()
                if (dragging) {
                    tracker.addPointerInputChange(up)
                    // Two fingers never lift at the same time, and what the second one does in between is no stroke.
                    val most = viewConfiguration.maximumFlingVelocity
                    onLetGo(if (zooming && up.uptimeMillis - firstLifted < 100) Velocity.Zero else tracker.calculateVelocity(Velocity(most, most)))
                } else onLetGo(Velocity.Zero)
                if (!dragging && !zooming && !leftAlone && !onButton && !stopped && !up.isConsumed && up.uptimeMillis - down.uptimeMillis <= maxOf(REST, viewConfiguration.longPressTimeoutMillis)) {
                    val at = up.position
                    val before = lastTap
                    lastTap = null
                    if (mayZoom(at) && before != null && up.uptimeMillis - before.first < viewConfiguration.doubleTapTimeoutMillis && (at - before.second).getDistance() < 48.dp.toPx()) onDoubleTap(at)
                    else {
                        if (mayZoom(at)) lastTap = up.uptimeMillis to at
                        if (!mayZoom(at) || !waits()) onTap(at) else waitingTap = launch {
                            delay(SECOND_TAP)
                            onTap(at)
                        }
                    }
                }
                break
            }
            if (leftAlone) continue
            if (fingers.size > 1) {
                mayHold = false
                val around = event.calculateCentroid(useCurrent = false)
                val apart = event.calculateCentroidSize(useCurrent = true) * 2
                if (spread == 0f) spread = apart
                // Two fingers are never quite still, so a little is not enough.
                if (abs(apart - spread) > maxOf(16.dp.toPx(), spread * 0.05f)) isLarger = true
                if (around != Offset.Unspecified) onZoom(if (isLarger) event.calculateZoom() else 1f, around, event.calculatePan())
                event.changes.forEach { it.consume() }
                zooming = true
                dragging = false
                tracker.resetTracking()
                continue
            }
            val finger = fingers.first()
            if (finger.isConsumed && !dragging) {
                // Something on the strip, such as a slider, took this movement.
                leftAlone = true
                mayHold = false
                continue
            }
            tracker.addPointerInputChange(finger)
            val moved = finger.positionChange()
            if (dragging || zooming) {
                // After zooming, the finger that stays down goes on moving it.
                if (!dragging) firstLifted = finger.uptimeMillis
                dragging = true
                aside += moved.x
                if (abs(aside) > 32.dp.toPx()) isUpright = false
                onDrag(if (isUpright) Offset(0f, moved.y) else moved)
                finger.consume()
                continue
            }
            travel += moved
            val distance = travel.getDistance()
            if (distance > viewConfiguration.touchSlop) {
                mayHold = false
                if (!mayDrag(travel)) {
                    leftAlone = true
                    continue
                }
                dragging = true
                aside = travel.x
                // Within 30 degrees.
                isUpright = keepsUpright() && abs(travel.x) < abs(travel.y) * 0.577f
                (travel * ((distance - viewConfiguration.touchSlop) / distance)).let { onDrag(if (isUpright) Offset(0f, it.y) else it) }
                finger.consume()
            }
        }
    }
}
