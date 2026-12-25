package io.github.abuctf.yomu.look

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a finger is on. */
enum class On {
    /** A button in the color of the lamp. */
    LAMP,

    /** Something white: what is chosen, and what takes something away. */
    WHITE,

    /** Buttons that are darker than the page. */
    DARK,

    /** A picture, a cover, a chapter that is on this phone. */
    PICTURE,

    /** A picture that nothing may be laid over. */
    WHOLE,

    /** Only an outline. */
    LINE,

    /** A whole row, or a few words without a shape. */
    ROW,
}

/**
 * What a touch looks like, the same in the whole app: a little light over what is touched, and on most things an edge of light.
 * Nothing moves or changes its size. It is there at once, stays long enough to be seen after a quick tap, and then goes.
 */
@Immutable
data class Press(private val on: On, private val shape: Shape, private val light: Light) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = PressNode(interactionSource)

    private fun veil() = when (on) {
        On.LAMP -> light.onLamp.copy(alpha = 0.16f)
        On.WHITE -> light.onWhite.copy(alpha = 0.16f)
        On.PICTURE -> Color.White.copy(alpha = 0.1f)
        On.WHOLE -> Color.Transparent
        else -> Color.White.copy(alpha = 0.16f)
    }

    private fun DrawScope.edge(part: Float) = when (on) {
        On.DARK -> edge(2.dp, 0.9f * part)
        On.PICTURE, On.WHOLE -> edge(1.dp + 1.5.dp * part, 0.9f * part)
        On.LINE -> edge(1.5.dp, part)
        else -> Unit
    }

    /** Inside of the shape, because most of them are cut out along it. */
    private fun DrawScope.edge(wide: Dp, alpha: Float) {
        val line = wide.toPx()
        val outline = shape.createOutline(Size(size.width - line, size.height - line), layoutDirection, this)
        translate(line / 2, line / 2) { drawOutline(outline, Color.White, alpha, Stroke(line)) }
    }

    private inner class PressNode(private val touches: InteractionSource) : Modifier.Node(), DrawModifierNode, CompositionLocalConsumerModifierNode {
        private val part = Animatable(0f)
        private var hasFocus by mutableStateOf(false)

        override fun onAttach() {
            coroutineScope.launch {
                val held = ArrayList<PressInteraction.Press>()
                val focus = ArrayList<FocusInteraction.Focus>()
                var since = 0L
                var fade: Job? = null
                touches.interactions.collect { now ->
                    when (now) {
                        is PressInteraction.Press -> held += now
                        is PressInteraction.Release -> held -= now.press
                        is PressInteraction.Cancel -> held -= now.press
                        is FocusInteraction.Focus -> focus += now
                        is FocusInteraction.Unfocus -> focus -= now.focus
                    }
                    hasFocus = focus.isNotEmpty()
                    if (now is PressInteraction.Press) {
                        fade?.cancel()
                        since = SystemClock.uptimeMillis()
                        part.snapTo(1f)
                    } else if (held.isEmpty() && (now is PressInteraction.Release || now is PressInteraction.Cancel)) fade = launch {
                        delay(100 - (SystemClock.uptimeMillis() - since))
                        part.animateTo(0f, tween(180))
                    }
                }
            }
        }

        override fun ContentDrawScope.draw() {
            drawContent()
            val now = part.value
            if (now > 0f) {
                drawOutline(shape.createOutline(size, layoutDirection, this), veil(), now)
                edge(now)
            }
            // Only there with a keyboard or a remote. A touch takes it away.
            if (hasFocus && currentValueOf(LocalInputModeManager).inputMode == InputMode.Keyboard) {
                val line = 3.dp.toPx()
                fun ring(color: Color, inset: Float, wide: Float) {
                    val outline = shape.createOutline(Size(size.width - 2 * inset - wide, size.height - 2 * inset - wide), layoutDirection, this)
                    translate(inset + wide / 2, inset + wide / 2) { drawOutline(outline, color, style = Stroke(wide)) }
                }
                ring(Color.Black.copy(alpha = 0.4f), line, 1.dp.toPx())
                ring(Color.White, 0f, line)
            }
        }
    }
}

/** For `clickable(null, press(On.DARK), …)`. Whatever says nothing gets [On.ROW]. */
@Composable
fun press(on: On, shape: Shape = if (on == On.ROW) RectangleShape else Shapes.round): Press = Press(on, shape, light)
