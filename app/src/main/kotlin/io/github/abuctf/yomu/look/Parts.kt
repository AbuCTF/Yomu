package io.github.abuctf.yomu.look

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** One that [isName] can go on in a new line after any of its words, and its last two aren't held together as in a sentence. */
@Composable
fun Text(
    text: String,
    style: TextStyle = Type.body,
    color: Color = light.text,
    modifier: Modifier = Modifier,
    lines: Int = Int.MAX_VALUE,
    align: TextAlign = TextAlign.Unspecified,
    least: Int = 1,
    isName: Boolean = false,
) {
    val shown = remember(text, isName) { if (isName) text.withUnits() else text.together() }
    if (align == TextAlign.Center && lines == Int.MAX_VALUE) return Middle(AnnotatedString(shown), style, color, modifier, AnnotatedString(text))
    val now = style.now().forName(text).let { if (isName && !text.isLatin()) it.copy(localeList = text.language()) else it }
        .copy(color = color, textAlign = align, lineBreak = if (align == TextAlign.Center) LineBreak.Heading else if (text.length > 48 && lines > 1) LineBreak.Paragraph else LineBreak.Simple)
    // The narrow letters of a name need wider spaces, as in a heading.
    val words = remember(shown, style) { if (style == Type.name || style == Type.nameSmall) spaced(shown, 0.08f) else AnnotatedString(shown) }
    BasicText(words, if (words.text == text) modifier else modifier.semantics { this.text = AnnotatedString(text) }, now, maxLines = lines, minLines = least, overflow = TextOverflow.Ellipsis)
}

/** Larger text on the phone makes it a little larger, and no more: it is large already, and stands above something. */
@Composable
fun Heading(text: String, style: TextStyle = Type.section, color: Color = light.text, modifier: Modifier = Modifier, lines: Int = 2, align: TextAlign = TextAlign.Unspecified, isHeading: Boolean = true) {
    // Its lines are about as long as each other anyway, so its last two words needn't be held together. Only narrow letters need wider spaces, and a small label has none.
    val spaced = remember(text, style) { if (style == Type.chip) AnnotatedString(text.withUnits()) else spaced(text.withUnits(), 0.08f) }
    val said = modifier.semantics {
        this.text = AnnotatedString(text)
        if (isHeading) heading()
    }
    BasicText(spaced, said, (if (style.fontSize.value > 20) style.upTo(1.2f) else style).now().forName(text).copy(color = color, textAlign = align, lineBreak = LineBreak.Heading), maxLines = lines, overflow = TextOverflow.Ellipsis)
}

enum class ButtonKind {
    /** The one thing on a screen that you most likely came for, so there is never a second one. */
    MAIN,
    QUIET,

    /** For what takes something away. */
    WHITE,

    /** Only an outline. */
    LINE;

    internal val on get() = when (this) {
        MAIN -> On.LAMP
        QUIET -> On.DARK
        WHITE -> On.WHITE
        LINE -> On.LINE
    }
}

@Composable
fun Button(
    label: String, modifier: Modifier = Modifier, icon: ImageVector? = null, kind: ButtonKind = ButtonKind.MAIN, height: Dp = 56.dp, side: Dp = 24.dp, style: TextStyle = if (height < 56.dp) Type.chip else Type.strong, onClick: () -> Unit,
) {
    // It can become another one while somebody looks at it.
    val isMain = animateFloatAsState(if (kind == ButtonKind.MAIN) 1f else 0f, tween(150), label = "main").value
    val (front, back) = when (kind) {
        ButtonKind.MAIN, ButtonKind.QUIET -> lerp(light.text, light.onLamp, isMain) to (if (isMain == 0f) light.button else if (isMain == 1f) light.lamp else lerp(light.solid, light.lamp, isMain))
        ButtonKind.WHITE -> light.onWhite to light.text
        ButtonKind.LINE -> light.text to Color.Transparent
    }
    Row(
        modifier
            .heightIn(min = height)
            .clip(Shapes.round)
            .background(back)
            .then(if (kind == ButtonKind.LINE) Modifier.border(light.outline, light.line, Shapes.round) else Modifier)
            .clickable(null, press(kind.on), role = Role.Button, onClick = onClick)
            .padding(horizontal = side, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Words on two lines take all the room there is, and would leave the sign alone at the edge.
        if (icon != null && textRoom != TextRoom.HUGE) Icon(icon, color = front, size = 20.dp)
        Text(label, style, front, lines = 2, align = TextAlign.Center)
    }
}

/** Keeps [gap] free above it, and takes no room at all while there is nothing in it. */
internal fun Modifier.below(gap: Dp) = layout { measurable, room ->
    val content = measurable.measure(room)
    val above = if (content.height == 0) 0 else gap.roundToPx()
    layout(content.width, content.height + above) { content.place(0, above) }
}

/** Only the sign, for a row or a bar. Where that has to reach the margin, [sign] moves it, see [ink]. */
@Composable
fun IconButton(icon: ImageVector, description: String, modifier: Modifier = Modifier, color: Color = light.text, enabled: Boolean = true, sign: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier.size(48.dp).clip(Shapes.round).clickable(null, press(On.ROW, Shapes.round), enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, if (enabled) color else color.copy(alpha = 0.4f), modifier = sign) }
}

/** A sign in a circle. [onPicture] lets a little of the picture through, until the page has come in behind it as far as [onPage] says, from 0 to 1. */
@Composable
fun RoundButton(icon: ImageVector, description: String, modifier: Modifier = Modifier, size: Dp = 48.dp, onPicture: Boolean = false, onPage: () -> Float = { 0f }, onClick: () -> Unit) {
    val light = light
    Box(
        modifier.size(size).clip(Shapes.round).drawBehind { drawRect(if (onPicture) light.solid.copy(alpha = 0.8f + 0.2f * onPage().coerceIn(0f, 1f)) else light.button) }.clickable(null, press(On.DARK), role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description) }
}

/** White comes in on what is chosen now, and goes from what was chosen before. No shape travels from one to the other. */
@Composable
internal fun Modifier.chosen(on: Boolean): Modifier {
    val light = light
    val part = animateFloatAsState(if (on) 1f else 0f, tween(120), label = "chosen")
    return drawBehind {
        drawRect(light.button, alpha = 1 - part.value)
        drawRect(light.text, alpha = part.value)
    }
}

/** What stands on it. */
@Composable
internal fun onChosen(on: Boolean): Color = animateColorAsState(if (on) light.onWhite else light.text, tween(120), label = "on chosen").value

/** One of several, of which one is chosen. */
@Composable
fun Chip(label: String, chosen: Boolean, modifier: Modifier = Modifier, side: Dp = 18.dp, onClick: () -> Unit) {
    Box(
        modifier
            // Also around a single digit.
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(Shapes.round)
            .chosen(chosen)
            .selectable(chosen, null, press(if (chosen) On.WHITE else On.DARK), role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = side),
        contentAlignment = Alignment.Center,
    ) { Text(label, Type.chip, onChosen(chosen), lines = 1) }
}

/** Two or three choices side by side. With [even] all have the same width, and larger letters unless [style] says otherwise. */
@Composable
fun <T> Choice(options: List<Triple<T, String, ImageVector?>>, chosen: T, modifier: Modifier = Modifier, even: Boolean = false, style: TextStyle = if (even) Type.strong else Type.chip, onChoose: (T) -> Unit) {
    Row(modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((value, label, icon) in options) {
            val on = value == chosen
            val front = onChosen(on)
            Row(
                Modifier
                    // A longer word gets more room, and a short one still enough to hit it.
                    .weight(if (even) 1f else maxOf(label.length, 7).toFloat())
                    .heightIn(min = 48.dp)
                    .clip(Shapes.round)
                    .chosen(on)
                    .selectable(on, null, press(if (on) On.WHITE else On.DARK), role = Role.RadioButton) { onChoose(value) }
                    .padding(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (icon != null) Icon(icon, color = front, size = 20.dp)
                BasicText(
                    label, style = style.now().copy(color = front, textAlign = TextAlign.Center), maxLines = 1,
                    autoSize = TextAutoSize.StepBased(minFontSize = Type.tiny.fontSize * 0.7f, maxFontSize = style.fontSize),
                )
            }
        }
    }
}

/** Settings that belong together. */
@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = Column(modifier.fillMaxWidth().clip(Shapes.card).background(light.card).padding(vertical = 4.dp), content = content)

/** How far in from the edge the rows of a list begin: 18 in a group, 16 in a sheet. */
val LocalSide = staticCompositionLocalOf { 16.dp }

/** The name of a row, and below it what is set there or what it does. All rows and choices in the app look like this. */
@Composable
private fun RowWords(label: String, more: String?, modifier: Modifier = Modifier) = Column(modifier, Arrangement.spacedBy(2.dp)) {
    Text(label, Type.name)
    if (more != null) Text(more, Type.small, light.soft)
}

/** At least 56 high, and 76 with a line below the name. */
@Composable
private fun Modifier.row(more: String?): Modifier = heightIn(min = if (more == null) 56.dp else 76.dp).padding(horizontal = LocalSide.current, vertical = 14.dp)

/** Among rows that have a sign it needs a [sign] too, so that all words begin at the same line. */
@Composable
fun SwitchRow(label: String, on: Boolean, modifier: Modifier = Modifier, more: String? = null, sign: ImageVector? = null, onChange: (Boolean) -> Unit) {
    val touch = rememberTouch()
    // It moves at once, and doesn't wait until the phone has kept it.
    var shown by remember(on) { mutableStateOf(on) }
    LaunchedEffect(shown, on) {
        delay(1_500)
        shown = on
    }
    Row(
        modifier.fillMaxWidth().toggleable(shown, role = Role.Switch) { to ->
            shown = to
            if (to) touch.on() else touch.off()
            onChange(to)
        }.row(more),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (sign != null) Icon(sign, modifier = Modifier.padding(end = 4.dp))
        RowWords(label, more, Modifier.weight(1f))
        Switch(shown)
    }
}

/** The knob, its size and the ground all move together. */
@Composable
private fun Switch(on: Boolean) {
    val light = light
    val at = animateFloatAsState(if (on) 1f else 0f, spring(0.9f, 1400f), label = "switch")
    Canvas(Modifier.size(52.dp, 32.dp)) {
        val part = at.value
        val line = 2.dp.toPx()
        val round = CornerRadius(size.height / 2)
        drawRoundRect(light.line, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), CornerRadius((size.height - line) / 2), Stroke(line), alpha = (1 - part).coerceIn(0f, 1f))
        drawRoundRect(light.lamp, Offset.Zero, size, round, alpha = part.coerceIn(0f, 1f))
        val x = (16 + 20 * part).dp.toPx()
        drawCircle(lerp(Color.White.copy(alpha = light.line.alpha), light.onLamp, part.coerceIn(0f, 1f)), (8 + 4 * part).dp.toPx(), Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - x else x, size.height / 2))
    }
}

/** A line that leads somewhere, with what is set there now. */
@Composable
fun LinkRow(label: String, modifier: Modifier = Modifier, value: String? = null, more: String? = null, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).row(more),
        // What is set there belongs to the arrow.
        horizontalArrangement = Arrangement.spacedBy(if (value == null) 12.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Below the name if the two don't fit side by side.
        if (value == null) RowWords(label, more, Modifier.weight(1f))
        else FlowRow(Modifier.weight(1f), Arrangement.SpaceBetween, Arrangement.spacedBy(2.dp), Alignment.CenterVertically) {
            RowWords(label, more, Modifier.padding(end = 12.dp))
            Text(value, Type.small, light.soft)
        }
        Icon(Icons.right, modifier = Modifier.ink(end = 7.5.dp))
    }
}

/** A choice in a list, with a ring that fills. */
@Composable
fun PickRow(label: String, chosen: Boolean, modifier: Modifier = Modifier, more: String? = null, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().selectable(chosen, role = Role.RadioButton, onClick = onClick).row(more),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // As wide as the sign of any other row in a sheet, so that all words begin at the same line.
        Box(Modifier.padding(horizontal = 2.dp).size(20.dp).border(if (chosen) 6.dp else 2.dp, if (chosen) light.lamp else light.line, Shapes.round))
        RowWords(label, more, Modifier.weight(1f))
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
    val light = light
    var isHeld by remember { mutableStateOf(false) }
    val knob = animateDpAsState(if (isHeld) 14.dp else 10.dp, tween(100), label = "knob")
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
                    isHeld = true
                    change(at(down.position.x))
                    horizontalDrag(down.id) {
                        change(at(it.position.x))
                        it.consume()
                    }
                    isHeld = false
                    done()
                }
            },
    ) {
        val edge = 10.dp.toPx()
        val thick = 6.dp.toPx()
        val at = edge + (size.width - 2 * edge) * value.coerceIn(0f, 1f)
        val top = (size.height - thick) / 2
        val round = CornerRadius(thick / 2)
        drawRoundRect(light.line, Offset(0f, top), Size(size.width, thick), round)
        drawRoundRect(light.lamp, Offset(0f, top), Size(at, thick), round)
        drawCircle(light.lamp, knob.value.toPx(), Offset(at, size.height / 2))
    }
}

/**
 * How far something has come, from 0 to 1. It glides to a new value and only ever goes forward, until the [key] is another one.
 * With [glides] off it is there at once, for a list that is being moved.
 */
@Composable
fun rememberProgress(key: Any?, value: Float, glides: Boolean = true): State<Float> = key(key) {
    val at = remember { Animatable(value) }
    LaunchedEffect(value, glides) {
        if (value > at.value) if (glides) at.animateTo(value, tween(400, easing = FastOutSlowInEasing)) else at.snapTo(value)
    }
    at.asState()
}

/** The one line for how far a chapter is read or has arrived. Its empty part can always be seen. White [waits], and the color of the lamp moves. */
@Composable
fun PlaceLine(part: () -> Float, modifier: Modifier = Modifier, waits: Boolean = false) {
    val (light, track) = light to track
    val white = animateFloatAsState(if (waits) 1f else 0f, tween(150), label = "waits")
    Box(modifier.fillMaxWidth().height(4.dp).drawBehind {
        val round = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = round)
        val now = part().coerceIn(0f, 1f)
        if (now <= 0f) return@drawBehind
        val wide = maxOf(size.height, size.width * now)
        drawRoundRect(lerp(light.lamp, Color.White, white.value), Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - wide else 0f, 0f), Size(wide, size.height), round)
    })
}

/** How much of a series is read, ready, and in need of something. The shapes differ too, not only the colors. */
@Composable
fun ReadingBar(read: Int, ready: Int, other: Int, height: Dp, modifier: Modifier = Modifier) {
    val (dark, jade) = light.line to light.lamp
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
    val fill = light.lamp
    val tick = light.onLamp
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
    val fill = light.text
    val sign = light.page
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
    val (line, fill) = light.line to light.lamp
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
    val line = light.soft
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
    val touches = remember { MutableInteractionSource() }
    val isOpen by touches.collectIsFocusedAsState()
    BasicTextField(
        value, onValue, modifier.fillMaxWidth().semantics { contentDescription = label }, textStyle = Type.body.now().copy(color = light.text), singleLine = true, cursorBrush = SolidColor(light.lamp), interactionSource = touches,
        keyboardOptions = keys, keyboardActions = KeyboardActions(onDone = { onDone() }, onGo = { onDone() }, onSearch = { onDone() }),
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
    ) { field ->
        Column(Modifier.clip(Shapes.card).background(light.button).then(if (isOpen) Modifier.border(2.dp, Color.White.copy(alpha = 0.9f), Shapes.card) else Modifier).heightIn(min = 64.dp).padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text(label, Type.tiny, light.soft, Modifier.clearAndSetSemantics {})
            Box {
                // Much paler than what is typed, or it looks like something that is there already.
                if (value.isEmpty() && hint.isNotEmpty()) Text(hint, color = light.text.copy(alpha = 0.65f), modifier = Modifier.clearAndSetSemantics {}, lines = 1)
                field()
            }
        }
    }
}

/** A tablet has more room for it, and a phone on its side has none to give away. */
@Composable
fun titleHeight(): Dp = LocalWindowInfo.current.containerDpSize.let { if (it.height < 480.dp) 56.dp else if (it.width >= 600.dp) 72.dp else 64.dp }

/** The title of a screen, in the middle, below the status bar. Whoever has the phone read to them hears it when the screen comes. */
@Composable
fun TopBar(title: String?, onBack: (() -> Unit)?, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Layout({
        Box { if (onBack != null) RoundButton(Icons.back, "Back", onClick = onBack) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = actions)
        Box { if (title != null) Heading(title, lines = 1) }
    }, modifier.semantics { if (!title.isNullOrEmpty()) paneTitle = title }.fillMaxWidth().heightIn(min = titleHeight()).padding(horizontal = edge())) { (back, more, name), room ->
        val loose = room.copy(minWidth = 0, minHeight = 0)
        val (start, end) = back.measure(loose) to more.measure(loose)
        // In the middle of the screen if there is room for it, and otherwise in the middle of what is left.
        val gap = 12.dp.roundToPx()
        val sides = listOf(start.width, end.width).map { if (it > 0) it + gap else 0 }
        val free = (room.maxWidth - sides.sum()).coerceAtLeast(0)
        val middle = name.measure(loose.copy(maxWidth = free))
        val height = maxOf(room.minHeight, start.height, end.height, middle.height)
        layout(room.maxWidth, height) {
            start.placeRelative(0, (height - start.height) / 2)
            end.placeRelative(room.maxWidth - end.width, (height - end.height) / 2)
            val x = if (onBack == null) 0 else ((room.maxWidth - middle.width) / 2).coerceIn(sides[0], maxOf(sides[0], room.maxWidth - sides[1] - middle.width))
            middle.placeRelative(x, (height - middle.height) / 2)
        }
    }
}

/** A cover, or the title on a plain ground while there is none. */
@Composable
fun Cover(picture: androidx.compose.ui.graphics.ImageBitmap?, title: String, modifier: Modifier = Modifier, shape: Shape = Shapes.cover, whole: Boolean = false) {
    Box(modifier.clip(shape).background(light.card), contentAlignment = Alignment.BottomStart) {
        if (picture != null) {
            val scale = if (whole) androidx.compose.ui.layout.ContentScale.Fit else androidx.compose.ui.layout.ContentScale.Crop
            androidx.compose.foundation.Image(picture, null, Modifier.matchParentSize().then(if (whole) Modifier else Modifier.dims()).whole(picture, scale = scale), contentScale = scale)
        } else {
            Text(title, Type.card, light.lamp, Modifier.padding(12.dp).clearAndSetSemantics {}, lines = 4)
        }
    }
}

/** A line of text at the bottom of the screen, with what can be done about it. The last of the [actions] is at the edge, below the thumb. */
@Composable
fun Toast(text: String, actions: List<Pair<String, () -> Unit>>, modifier: Modifier = Modifier) {
    val button = @Composable { label: String, onClick: () -> Unit ->
        Box(Modifier.heightIn(min = 48.dp).clip(Shapes.round).clickable(null, press(On.WHITE), role = Role.Button, onClick = onClick).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
            Text(label, Type.strong, light.onWhite)
        }
    }
    // Half of its height while it is one line, and never more than that.
    val shape = RoundedCornerShape(28.dp)
    val bar = modifier.widthIn(max = 560.dp).fillMaxWidth().shadow(8.dp, shape).background(light.text, shape).heightIn(min = 56.dp)
    // Very large words need all of the width, and the button stands below them.
    if (actions.isEmpty() || actions.size == 1 && (textRoom != TextRoom.HUGE || text.length < 30)) Row(bar.padding(start = 20.dp, end = if (actions.isEmpty()) 20.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Type.small, light.onWhite, Modifier.weight(1f).padding(vertical = 12.dp))
        for ((label, onClick) in actions) button(label, onClick)
    } else Column(bar.padding(start = 20.dp, end = 4.dp, top = 14.dp, bottom = 4.dp)) {
        Text(text, Type.small, light.onWhite, Modifier.padding(end = 16.dp))
        FlowRow(Modifier.fillMaxWidth(), Arrangement.End) { for ((label, onClick) in actions) button(label, onClick) }
    }
}

@Composable
fun Divider(modifier: Modifier = Modifier) = Box(modifier.fillMaxWidth().height(1.dp).background(light.line, RectangleShape))
