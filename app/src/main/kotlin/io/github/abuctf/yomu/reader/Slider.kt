package io.github.abuctf.yomu.reader

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.track
import kotlin.math.abs

/** How far the middle of the knob stays away from the ends of the line. */
internal val SLIDER_EDGE = 11.dp

/**
 * A slider from 0 to 1. While a finger holds it, it is where the finger is, and [onMove] hears of that, with null at the end. Only [onDone]
 * says where it was let go. [value], [words] and [mark] are asked for when it is drawn, so it can move along with a page.
 *
 * [mark] is a place that is kept, and the knob catches near it. At [stop] the hand feels that this is as far as it goes. [step] is how
 * fine it is, and [places] how many there are between its ends for a screen reader. [backwards] is for books that are read from right to
 * left: the start is on the right. A screen reader and the arrow keys move it step by step, and [onStep] takes those.
 */
@Composable
internal fun Slider(
    value: () -> Float, description: String, words: (Float) -> String, modifier: Modifier = Modifier, backwards: Boolean = false, step: Float = 0f, places: () -> Int = { 0 },
    mark: () -> Float? = { null }, stop: Float? = null, onMove: (Float?) -> Unit = {}, onStep: ((Float) -> Unit)? = null, onDone: (Float) -> Unit,
) {
    val now by rememberUpdatedState(value)
    val say by rememberUpdatedState(words)
    val between by rememberUpdatedState(places)
    val kept by rememberUpdatedState(mark)
    val move by rememberUpdatedState(onMove)
    val done by rememberUpdatedState(onDone)
    val stepTo by rememberUpdatedState(onStep ?: onDone)
    val touches = remember { MutableInteractionSource() }
    val isChosen by touches.collectIsFocusedAsState()
    var held by remember { mutableStateOf<Float?>(null) }
    val knob by animateDpAsState(if (held != null) 14.dp else SLIDER_EDGE, tween(100), label = "knob")
    val hand = LocalHapticFeedback.current
    val (light, track) = light to track
    Canvas(
        modifier
            .height(48.dp)
            .onKeyEvent { press ->
                val way = if (press.key == Key.DirectionRight) 1 else if (press.key == Key.DirectionLeft) -1 else return@onKeyEvent false
                val ahead = if (backwards) -way else way
                // Where there are no places, in steps of five in a hundred.
                val to = between().let { if (it > 0) now() + ahead / (it + 1f) else Math.round(now() * 100 + ahead * 5) / 100f }
                if (press.type == KeyEventType.KeyDown) stepTo(to.coerceIn(0f, 1f))
                true
            }
            .focusable(interactionSource = touches)
            .clearAndSetSemantics {
                contentDescription = description
                stateDescription = say(now())
                progressBarRangeInfo = ProgressBarRangeInfo(now().coerceIn(0f, 1f), 0f..1f, between())
                setProgress { to ->
                    stepTo(to.coerceIn(0f, 1f))
                    true
                }
            }
            .graphicsLayer { scaleX = if (backwards) -1f else 1f }
            .pointerInput(step, stop) {
                val edge = SLIDER_EDGE.toPx()
                fun follow(x: Float) {
                    // Asked for each time: the phone may have been turned.
                    val long = size.width - 2 * edge
                    val near = kept()?.takeIf { abs(x - edge - long * it) <= 8.dp.toPx() }
                    val at = ((x - edge) / long).coerceIn(0f, 1f)
                    val to = near ?: if (step > 0f) Math.round(at / step) * step else at
                    if (held != null && held != to && (to == near || to == stop)) hand.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    held = to
                    move(to)
                }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    try {
                        follow(down.position.x)
                        val isLetGo = horizontalDrag(down.id) {
                            follow(it.position.x)
                            it.consume()
                        }
                        if (isLetGo) held?.let(done)
                    } finally {
                        held = null
                        move(null)
                    }
                }
            },
    ) {
        val edge = SLIDER_EDGE.toPx()
        val thick = 6.dp.toPx()
        fun place(part: Float) = edge + (size.width - 2 * edge) * part.coerceIn(0f, 1f)
        val at = place(held ?: now())
        val top = (size.height - thick) / 2
        val round = CornerRadius(thick / 2)
        drawRoundRect(track, Offset(0f, top), Size(size.width, thick), round)
        drawRoundRect(light.lamp, Offset(0f, top), Size(at, thick), round)
        kept()?.let {
            val (wide, high) = 4.dp.toPx() to 12.dp.toPx()
            drawRoundRect(light.text, Offset(place(it) - wide / 2, (size.height - high) / 2), Size(wide, high), CornerRadius(wide / 2))
        }
        drawCircle(light.lamp, knob.toPx(), Offset(at, size.height / 2))
        if (isChosen) drawCircle(light.text, knob.toPx() + 4.dp.toPx(), Offset(at, size.height / 2), style = Stroke(2.dp.toPx()))
    }
}
