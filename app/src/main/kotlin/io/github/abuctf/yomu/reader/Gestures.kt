package io.github.abuctf.yomu.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * One finger moves, two fingers make it larger, a tap is a tap and two are two.
 *
 * [mayDrag] can turn a movement down at its start. Then it is left to whatever is around this, such as turning the page.
 * [onDown] stops what is still gliding and says if something was: such a touch is a stop, not a tap.
 */
internal suspend fun PointerInputScope.readGestures(
    onDrag: (Offset) -> Unit,
    onZoom: (factor: Float, around: Offset, pan: Offset) -> Unit,
    onLetGo: (Velocity) -> Unit,
    onDown: () -> Boolean,
    onTap: (Offset) -> Unit,
    onDoubleTap: (Offset) -> Unit,
    mayDrag: (Offset) -> Boolean = { true },
) = coroutineScope {
    var lastTap: Pair<Long, Offset>? = null
    var waitingTap: Job? = null

    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        // Someone else's button. It can still turn out to be the start of a drag.
        val onButton = down.isConsumed
        val stopped = onDown()
        val tracker = VelocityTracker().apply { addPointerInputChange(down) }
        var travel = Offset.Zero
        var dragging = false
        var zooming = false
        var leftAlone = false

        while (true) {
            val event = awaitPointerEvent()
            val fingers = event.changes.filter { it.pressed }
            if (fingers.isEmpty()) {
                val up = event.changes.first()
                if (dragging) {
                    tracker.addPointerInputChange(up)
                    onLetGo(tracker.calculateVelocity())
                } else if (!zooming && !leftAlone && !onButton && !stopped && !up.isConsumed) {
                    val before = lastTap
                    if (before != null && up.uptimeMillis - before.first < viewConfiguration.doubleTapTimeoutMillis && (up.position - before.second).getDistance() < viewConfiguration.touchSlop * 6) {
                        waitingTap?.cancel()
                        lastTap = null
                        onDoubleTap(up.position)
                    } else {
                        lastTap = up.uptimeMillis to up.position
                        waitingTap = launch {
                            delay(viewConfiguration.doubleTapTimeoutMillis)
                            onTap(up.position)
                        }
                    }
                } else if (zooming) {
                    onLetGo(Velocity.Zero)
                }
                break
            }
            if (leftAlone) continue
            if (fingers.size > 1) {
                val around = event.calculateCentroid(useCurrent = false)
                if (around != Offset.Unspecified) onZoom(event.calculateZoom(), around, event.calculatePan())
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
                continue
            }
            tracker.addPointerInputChange(finger)
            val moved = finger.positionChange()
            if (dragging || zooming) {
                // After zooming, the finger that stays down goes on moving it.
                dragging = true
                onDrag(moved)
                finger.consume()
                continue
            }
            travel += moved
            val distance = travel.getDistance()
            if (distance > viewConfiguration.touchSlop) {
                if (!mayDrag(travel)) {
                    leftAlone = true
                    continue
                }
                dragging = true
                onDrag(travel * ((distance - viewConfiguration.touchSlop) / distance))
                finger.consume()
            }
        }
    }
}
