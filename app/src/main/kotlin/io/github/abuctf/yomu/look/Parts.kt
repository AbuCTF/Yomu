package io.github.abuctf.yomu.look

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

@Composable
fun Text(
    text: String,
    style: TextStyle = Type.body,
    color: Color = ink.ink,
    modifier: Modifier = Modifier,
    lines: Int = Int.MAX_VALUE,
    align: TextAlign = TextAlign.Unspecified,
    least: Int = 1,
) {
    BasicText(text, modifier, style.copy(color = color, textAlign = align), maxLines = lines, minLines = least, overflow = TextOverflow.Ellipsis)
}

@Composable
fun Heading(text: String, style: TextStyle = Type.title, color: Color = ink.ink, modifier: Modifier = Modifier, lines: Int = 2) {
    Text(text, style, color, modifier.semantics { heading() }, lines)
}

enum class ButtonKind { MAIN, QUIET }

/** One [ButtonKind.MAIN] button on a screen at most: the thing you most likely came for. */
@Composable
fun Button(label: String, modifier: Modifier = Modifier, icon: ImageVector? = null, kind: ButtonKind = ButtonKind.MAIN, height: Dp = 48.dp, side: Dp = if (height < 48.dp) 12.dp else 20.dp, onClick: () -> Unit) {
    val front = if (kind == ButtonKind.MAIN) ink.onInk else ink.ink
    Row(
        modifier
            .heightIn(min = height)
            .clip(RoundedCornerShape(if (height < 48.dp) 8.dp else 12.dp))
            .background(if (kind == ButtonKind.MAIN) ink.ink else ink.pressed)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = if (icon != null) side - 4.dp else side, end = side, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, color = front, size = 20.dp)
        Text(label, Type.strong, front, lines = 2, align = TextAlign.Center)
    }
}

@Composable
fun IconButton(icon: ImageVector, description: String, modifier: Modifier = Modifier, color: Color = ink.ink, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier.size(48.dp).clip(CircleShape).clickable(enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, if (enabled) color else ink.line) }
}

@Composable
fun Chip(label: String, chosen: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier
            // 32 high to look at, 48 high to hit.
            .padding(vertical = 8.dp)
            .heightIn(min = 32.dp)
            .clip(shape)
            .background(if (chosen) ink.ink else Color.Transparent)
            .border(1.dp, if (chosen) ink.ink else ink.line, shape)
            .selectable(chosen, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(label, Type.chip, if (chosen) ink.ground else ink.ink, lines = 1) }
}

/** Two or three choices side by side. */
@Composable
fun <T> Choice(options: List<Triple<T, String, ImageVector?>>, chosen: T, modifier: Modifier = Modifier, ground: Color = ink.raised, onChoose: (T) -> Unit) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ground).padding(4.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for ((value, label, icon) in options) {
            val on = value == chosen
            val front = if (on) ink.ground else ink.ink
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (on) ink.ink else Color.Transparent)
                    .selectable(on, role = Role.RadioButton) { onChoose(value) }
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icon != null) Icon(icon, color = front, size = 20.dp)
                BasicText(
                    label, style = Type.chip.copy(color = front, textAlign = TextAlign.Center), maxLines = 1,
                    autoSize = TextAutoSize.StepBased(minFontSize = Type.tiny.fontSize * 0.7f, maxFontSize = Type.chip.fontSize),
                )
            }
        }
    }
}

@Composable
fun SwitchRow(label: String, on: Boolean, modifier: Modifier = Modifier, more: String? = null, onChange: (Boolean) -> Unit) {
    Row(
        modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label)
            if (more != null) Text(more, Type.small, ink.second)
        }
        val at by animateDpAsState(if (on) 20.dp else 0.dp, label = "switch")
        val fill by animateColorAsState(if (on) ink.ink else Color.Transparent, label = "switch")
        Box(
            Modifier.size(52.dp, 32.dp).clip(CircleShape).background(fill).border(2.dp, if (on) ink.ink else ink.third, CircleShape).padding(4.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(Modifier.offset(x = at).size(24.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(if (on) 24.dp else 16.dp).clip(CircleShape).background(if (on) ink.ground else ink.third))
            }
        }
    }
}

/** A line that leads somewhere, with what is set there now. */
@Composable
fun LinkRow(label: String, modifier: Modifier = Modifier, value: String? = null, more: String? = null, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label)
            if (more != null) Text(more, Type.small, ink.second)
        }
        if (value != null) Text(value, Type.body, ink.second, Modifier.widthIn(max = 160.dp), lines = 2, align = TextAlign.End)
        Icon(Icons.right, color = ink.third)
    }
}

/** A choice in a list, with a ring that fills. */
@Composable
fun PickRow(label: String, chosen: Boolean, modifier: Modifier = Modifier, more: String? = null, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().selectable(chosen, role = Role.RadioButton, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(20.dp).border(if (chosen) 6.dp else 2.dp, if (chosen) ink.ink else ink.third, CircleShape))
        Column(Modifier.weight(1f)) {
            Text(label)
            if (more != null) Text(more, Type.small, ink.second)
        }
    }
}

/**
 * A slider from 0 to 1. [backwards] is for books that are read from right to left: the start is on the right.
 * [steps] is the number of places it can stand on, 0 for any.
 */
@Composable
fun Slider(value: Float, onChange: (Float) -> Unit, description: String, state: String, modifier: Modifier = Modifier, backwards: Boolean = false, onDone: () -> Unit = {}) {
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    val line = ink.line
    val front = ink.ink
    Canvas(
        modifier
            .height(48.dp)
            .clearAndSetSemantics {
                contentDescription = description
                stateDescription = state
                progressBarRangeInfo = ProgressBarRangeInfo(value, 0f..1f)
                setProgress { to ->
                    change(to.coerceIn(0f, 1f))
                    done()
                    true
                }
            }
            .graphicsLayer { scaleX = if (backwards) -1f else 1f }
            .pointerInput(Unit) {
                val edge = 10.dp.toPx()
                fun at(x: Float) = ((x - edge) / (size.width - 2 * edge)).coerceIn(0f, 1f)
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    change(at(down.position.x))
                    horizontalDrag(down.id) {
                        change(at(it.position.x))
                        it.consume()
                    }
                    done()
                }
            },
    ) {
        val edge = 10.dp.toPx()
        val thick = 6.dp.toPx()
        val at = edge + (size.width - 2 * edge) * value.coerceIn(0f, 1f)
        val top = (size.height - thick) / 2
        val round = CornerRadius(thick / 2)
        drawRoundRect(line, Offset(0f, top), Size(size.width, thick), round)
        drawRoundRect(front, Offset(0f, top), Size(at, thick), round)
        drawCircle(front, edge, Offset(at, size.height / 2))
    }
}

/** How much of a series is read, ready, and in need of something. The shapes differ too, not only the colors. */
@Composable
fun ReadingBar(read: Int, ready: Int, other: Int, height: Dp, modifier: Modifier = Modifier) {
    val (dark, jade) = ink.read to ink.ready
    Canvas(modifier.fillMaxWidth().height(height).clearAndSetSemantics { contentDescription = "$read read, $ready ready, $other not ready" }) {
        val all = listOf(read to dark, ready to jade, other to null).filter { it.first > 0 }.ifEmpty { listOf(1 to null) }
        // One chapter of two hundred still has to be seen. The longest piece gives what that takes.
        val free = size.width - 2.dp.toPx() * (all.size - 1)
        val least = minOf(size.height, free / all.size)
        val wide = all.map { (count) -> maxOf(least, free * count / all.sumOf { it.first }) }.toFloatArray()
        wide.indices.maxBy { wide[it] }.let { wide[it] += free - wide.sum() }
        var x = 0f
        all.forEachIndexed { i, (_, fill) ->
            val left = if (layoutDirection == LayoutDirection.Rtl) size.width - x - wide[i] else x
            val round = CornerRadius(size.height / 2)
            val line = 1.dp.toPx()
            if (fill != null) drawRoundRect(fill, Offset(left, 0f), Size(wide[i], size.height), round)
            else drawRoundRect(dark, Offset(left + line / 2, line / 2), Size(wide[i] - line, size.height - line), CornerRadius((size.height - line) / 2), Stroke(line))
            x += wide[i] + 2.dp.toPx()
        }
    }
}

/** Jade, with a tick: every page is here and whole. */
@Composable
fun ReadyMark(modifier: Modifier = Modifier, description: String? = "Ready") {
    val fill = ink.ready
    val tick = ink.onReady
    Mark(modifier, description) {
        drawCircle(fill, size.width * 10 / 24)
        val u = size.width / 24
        drawLine(tick, Offset(7.6f * u, 12.3f * u), Offset(10.6f * u, 15.3f * u), 2.2f * u, StrokeCap.Round)
        drawLine(tick, Offset(10.6f * u, 15.3f * u), Offset(16.4f * u, 9f * u), 2.2f * u, StrokeCap.Round)
    }
}

/** Orange, with an exclamation mark: something to look at. */
@Composable
fun NeedsYouMark(modifier: Modifier = Modifier, description: String? = "Needs you") {
    val fill = ink.needsYou
    val sign = ink.ground
    Mark(modifier, description) {
        drawCircle(fill, size.width * 10 / 24)
        val u = size.width / 24
        drawLine(sign, Offset(12 * u, 6.8f * u), Offset(12 * u, 12.8f * u), 2.4f * u, StrokeCap.Round)
        drawLine(sign, Offset(12 * u, 16.5f * u), Offset(12 * u, 16.51f * u), 2.4f * u, StrokeCap.Round)
    }
}

/** A ring that fills while the pages arrive. */
@Composable
fun ArrivingMark(part: Float, modifier: Modifier = Modifier, description: String? = "Downloading") {
    val (line, fill) = ink.line to ink.ready
    Mark(modifier, description) {
        val thick = 2.5f * size.width / 24
        val edge = 3 * size.width / 24
        val box = Size(size.width - 2 * edge, size.height - 2 * edge)
        drawArc(line, 0f, 360f, false, Offset(edge, edge), box, style = Stroke(thick))
        drawArc(fill, -90f, 360f * part.coerceIn(0f, 1f), false, Offset(edge, edge), box, style = Stroke(thick))
    }
}

/** A hollow ring: still being looked at. */
@Composable
fun WaitingMark(modifier: Modifier = Modifier, description: String? = "Being checked") {
    val line = ink.third
    Mark(modifier, description) { drawCircle(line, size.width * 9 / 24, style = Stroke(1.8f * size.width / 24)) }
}

@Composable
private fun Mark(modifier: Modifier, description: String?, draw: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit) {
    Canvas(modifier.size(24.dp).clearAndSetSemantics { if (description != null) contentDescription = description }) { draw() }
}

/** A box to type into. [label] stays above it, so that nobody has to remember what belongs there. */
@Composable
fun Field(
    value: String, onValue: (String) -> Unit, label: String, modifier: Modifier = Modifier, hint: String = "", secret: Boolean = false,
    keys: KeyboardOptions = KeyboardOptions.Default, onDone: () -> Unit = {},
) {
    BasicTextField(
        value, onValue, modifier.fillMaxWidth().semantics { contentDescription = label }, textStyle = Type.body.copy(color = ink.ink), singleLine = true, cursorBrush = SolidColor(ink.ink),
        keyboardOptions = keys, keyboardActions = KeyboardActions(onDone = { onDone() }, onGo = { onDone() }, onSearch = { onDone() }),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
    ) { field ->
        Column(Modifier.clip(RoundedCornerShape(12.dp)).background(ink.pressed).heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(label, Type.tiny, ink.second, Modifier.clearAndSetSemantics {})
            Box {
                if (value.isEmpty() && hint.isNotEmpty()) Text(hint, color = ink.third, modifier = Modifier.clearAndSetSemantics {}, lines = 1)
                field()
            }
        }
    }
}

/** A tablet has more room for it, and a phone on its side has none to give away. */
@Composable
fun titleHeight(): Dp = LocalWindowInfo.current.containerDpSize.let { if (it.height < 480.dp) 56.dp else if (it.width >= 600.dp) 72.dp else 64.dp }

/** The title row of a screen, below the status bar. */
@Composable
fun TopBar(title: String?, onBack: (() -> Unit)?, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().heightIn(min = titleHeight()).padding(start = if (onBack == null) 16.dp else 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(Icons.back, "Back", onClick = onBack)
        Box(Modifier.weight(1f)) { if (title != null) Heading(title, Type.screen, lines = 1) }
        actions()
    }
}

/** A cover, or the title on a plain ground while there is none. */
@Composable
fun Cover(picture: androidx.compose.ui.graphics.ImageBitmap?, title: String, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(8.dp), whole: Boolean = false) {
    Box(modifier.clip(shape).background(ink.raised), contentAlignment = Alignment.BottomStart) {
        if (picture != null) {
            androidx.compose.foundation.Image(picture, null, Modifier.matchParentSize(), contentScale = if (whole) androidx.compose.ui.layout.ContentScale.Fit else androidx.compose.ui.layout.ContentScale.Crop)
        } else {
            Text(title, Type.cover, ink.third, Modifier.padding(12.dp).clearAndSetSemantics {}, lines = 4)
        }
    }
}

/** A line of text at the bottom of the screen, with what can be done about it. The last of the [actions] is at the edge, below the thumb. */
@Composable
fun Toast(text: String, actions: List<Pair<String, () -> Unit>>, modifier: Modifier = Modifier) {
    val button = @Composable { label: String, onClick: () -> Unit ->
        Box(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            Text(label, Type.strong, ink.ground)
        }
    }
    val bar = modifier.widthIn(max = 560.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ink.ink).heightIn(min = 56.dp)
    if (actions.size < 2) Row(bar.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Type.small, ink.ground, Modifier.weight(1f).padding(vertical = 12.dp))
        for ((label, onClick) in actions) button(label, onClick)
    } else Column(bar.padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 4.dp)) {
        Text(text, Type.small, ink.ground, Modifier.padding(end = 12.dp))
        FlowRow(Modifier.fillMaxWidth(), Arrangement.End) { for ((label, onClick) in actions) button(label, onClick) }
    }
}

@Composable
fun Divider(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(1.dp).background(ink.line, RectangleShape))
