package io.github.abuctf.yomu.reader

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Prefs
import io.github.abuctf.yomu.library.Cards
import io.github.abuctf.yomu.library.ChapterCard
import io.github.abuctf.yomu.library.Usual
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Choice
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LinkRow
import io.github.abuctf.yomu.look.Night
import io.github.abuctf.yomu.look.On
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.SheetTitle
import io.github.abuctf.yomu.look.Slider
import io.github.abuctf.yomu.look.SwitchRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Toast
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.counting
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.night
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.press
import io.github.abuctf.yomu.look.upTo
import yomu.comic.Shape

/** The bars get no wider than that, so that a thumb still reaches everything on a tablet. */
private val WIDEST = 520.dp
private val HIGH = 60.dp

/** The lower bar, and what is left free above it. */
internal val BAR_ROOM = HIGH + 8.dp

/** From the edge of a bar to where the slider begins: a button and a little more. */
private val BESIDE = 54.dp

/** How far everything stays away from the edges. The phone's own bars come and go in the reader, and nothing may move because of that. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun lowerEdge(): Dp = maxOf(28.dp, WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding() + 4.dp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun upperEdge(): Dp = WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding() + 4.dp

/** What the lower bar takes up above the phone's own one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun lowerBarRoom(): Dp = lowerEdge() + HIGH - WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding()

/** Beside a notch or a bar of the phone, on a phone that lies on its side. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Modifier.besideNotch() = windowInsetsPadding(WindowInsets.displayCutout.union(WindowInsets.navigationBarsIgnoringVisibility).only(WindowInsetsSides.Horizontal))

/** Fully round, in the color of the comic, and at night as dark as [night] says. A tap beside its buttons is not a tap on the page. */
@Composable
private fun Bar(night: Night, modifier: Modifier, spread: Arrangement.Horizontal = Arrangement.Start, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.besideNotch().padding(horizontal = 12.dp).widthIn(max = WIDEST).fillMaxWidth().clip(Shapes.round).night(night, SOME).page().pointerInput(Unit) { detectTapGestures {} }.heightIn(min = HIGH).padding(horizontal = 6.dp),
        spread, Alignment.CenterVertically,
    ) { content() }
}

/** Darker at the upper and the lower edge, so that the clock and the signs of the phone can be read on any page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EdgeShade(modifier: Modifier = Modifier) {
    val top = WindowInsets.statusBarsIgnoringVisibility.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBarsIgnoringVisibility.asPaddingValues().calculateBottomPadding()
    Box(
        modifier.fillMaxSize().drawWithCache {
            val dark = Color.Black.copy(alpha = 0.45f)
            fun shade(bar: Dp, from: Float, way: Int): Pair<Brush, Size> {
                val high = maxOf(84.dp, bar + 36.dp).toPx()
                return Brush.verticalGradient(0f to dark, bar.toPx() / high to dark, 1f to dark.copy(alpha = 0f), startY = from, endY = from + way * high) to Size(size.width, high)
            }
            val (above, high) = shade(top, 0f, 1)
            val (below, low) = shade(bottom, size.height, -1)
            onDrawBehind {
                drawRect(above, size = high)
                drawRect(below, Offset(0f, size.height - low.height), low)
            }
        },
    )
}

/** [more] says where in the comic that is. It changes while the page moves, so only that line is written again. */
@Composable
internal fun ReaderTopBar(title: String, more: () -> String, night: Night, modifier: Modifier = Modifier, onBack: () -> Unit, onChapters: () -> Unit, onReading: (() -> Unit)?) {
    Bar(night, modifier.padding(top = upperEdge())) {
        IconButton(Icons.back, "Back to the comic", onClick = onBack)
        Column(Modifier.weight(1f).padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)) {
            Heading(title, Type.name.upTo(1.3f), lines = 1)
            val words by remember(more) { derivedStateOf(more) }
            Text(words, Type.small.upTo(1.3f).counting(), light.soft, lines = 1)
        }
        IconButton(Icons.chapters, "Chapters", onClick = onChapters)
        if (onReading != null) IconButton(Icons.sliders, "Reading settings", onClick = onReading)
    }
}

/** Read from right to left, all of it is the other way around. [mark] is the place from before a jump. */
@Composable
internal fun ReaderBottomBar(
    below: () -> Below?, backwards: Boolean, mark: () -> Float?, night: Night, modifier: Modifier = Modifier, onSeek: (Float?) -> Unit, onStep: (Float) -> Unit, onDone: (Float) -> Unit,
    onPrevious: (() -> Unit)?, onNext: (() -> Unit)?,
) {
    Bar(night, modifier.padding(bottom = lowerEdge())) {
        val back = @Composable { icon: ImageVector -> Beside(icon, "Previous chapter", onPrevious) }
        val on = @Composable { icon: ImageVector -> Beside(icon, "Next chapter", onNext) }
        if (backwards) on(Icons.previous) else back(Icons.previous)
        Slider(
            { below()?.where?.part ?: 0f }, "Place in the chapter", { below()?.words(it).orEmpty() }, Modifier.weight(1f), backwards, places = { below()?.places ?: 0 },
            mark = mark, onMove = onSeek, onStep = onStep, onDone = onDone,
        )
        if (backwards) back(Icons.next) else on(Icons.next)
    }
}

/** It stays where it is when there is no such chapter, so that the slider has the same place in each. */
@Composable
private fun Beside(icon: ImageVector, description: String, onClick: (() -> Unit)?) = IconButton(icon, description, enabled = onClick != null) { onClick?.invoke() }

/** What stands right above the lower bar, one thing at a time. */
@Composable
private fun Modifier.aboveBar(): Modifier = padding(bottom = lowerEdge() + BAR_ROOM)

/** For a button right on the pages. They are behind it, and a quiet button lets them through. The line and the shadow keep it apart from the buttons of a panel, which have the same color. */
@Composable
private fun Modifier.floats(night: Night): Modifier = shadow(8.dp, Shapes.round).night(night, SOME).background(light.page).border(light.outline, light.line, Shapes.round)

/** Leads to the place from before a jump, as long as nobody has begun to read where they landed. With [hasRoll] it leaves room for [RollButton]. */
@Composable
internal fun BackButton(words: String, night: Night, hasRoll: Boolean, modifier: Modifier = Modifier, onHigh: (Dp) -> Unit = {}, onClick: () -> Unit) {
    val density = LocalDensity.current
    Box(modifier.aboveBar().besideNotch().padding(horizontal = 12.dp).widthIn(max = WIDEST).fillMaxWidth().padding(end = if (hasRoll) 56.dp else 0.dp)) {
        Button("Back to $words", Modifier.onSizeChanged { onHigh(with(density) { it.height.toDp() }) }.floats(night), kind = ButtonKind.QUIET, height = 48.dp, side = 20.dp, onClick = onClick)
    }
}

/** Lets a strip move by itself. It stands at the right, level with [BackButton], and beside that one it has only its sign. */
@Composable
internal fun RollButton(isSmall: Boolean, night: Night, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.aboveBar().besideNotch().padding(horizontal = 12.dp).widthIn(max = WIDEST).fillMaxWidth(), Alignment.CenterEnd) {
        val floats = Modifier.floats(night)
        if (isSmall) RoundButton(Icons.play, "Auto-scroll", floats, onClick = onClick) else Button("Auto-scroll", floats, Icons.play, ButtonKind.QUIET, height = 48.dp, side = 20.dp, onClick = onClick)
    }
}

/** Another chapter is being opened, and the pages stay until it is there. It looks like every other message, only that at night it is as dark as [night] says. It stands [over] what is at the lower edge, and makes room when more comes there. */
@Composable
internal fun OpeningBar(words: String, night: Night, over: Dp, modifier: Modifier = Modifier) {
    val dark = Modifier.drawWithCache {
        // Without its shadow, or it would be darker around the corners.
        val round = Path().apply { addRoundRect(RoundRect(size.toRect(), CornerRadius(28.dp.toPx()))) }
        onDrawWithContent {
            drawContent()
            clipPath(round) { night(night, SOME) }
        }
    }
    val above by animateDpAsState(over, spring(0.9f, 700f), label = "above")
    // As room below it, because what lies outside of its own place is cut off while it fades.
    Toast(words, emptyList(), modifier.padding(bottom = (lowerEdge() + above).coerceAtLeast(0.dp)).besideNotch().padding(horizontal = 12.dp).widthIn(max = WIDEST).then(dark).semantics { liveRegion = LiveRegionMode.Polite })
}

/** For a strip that has just moved by itself: it goes on, and slower or faster if somebody wants that. [speed] is one of [ROLL_SPEEDS]. */
@Composable
internal fun RollBar(speed: Int, night: Night, modifier: Modifier = Modifier, onSpeed: (Int) -> Unit, onGoOn: () -> Unit) {
    Bar(night, modifier.aboveBar(), Arrangement.SpaceBetween) {
        Pace(Icons.minus, "Slower", speed > 0) { onSpeed(speed - 1) }
        Button("Go on", Modifier.widthIn(min = 138.dp), Icons.play, height = 48.dp, side = 20.dp, style = Type.strong, onClick = onGoOn)
        Pace(Icons.add, "Faster", speed < ROLL_SPEEDS.lastIndex) { onSpeed(speed + 1) }
    }
}

@Composable
private fun Pace(icon: ImageVector, description: String, isOn: Boolean, onClick: () -> Unit) {
    val light = light
    Box(Modifier.size(48.dp).clip(Shapes.round).drawBehind { drawRect(light.button) }.clickable(null, press(On.DARK), isOn, role = Role.Button, onClick = onClick), Alignment.Center) {
        Icon(icon, description, if (isOn) light.text else light.text.copy(alpha = 0.4f))
    }
}

/** A small picture of the place where somebody would land who lets go of the slider now. It stands above the finger. [missing] is what is still on its way there. */
@Composable
internal fun Landing(part: () -> Float, backwards: Boolean, wide: Boolean, missing: String?, night: Night, modifier: Modifier = Modifier, draw: DrawScope.() -> Unit) {
    val (width, height) = (if (wide) 192.dp else 96.dp) to 144.dp
    val light = light
    val at by rememberUpdatedState(part)
    Box(
        modifier.aboveBar().besideNotch().padding(horizontal = 12.dp).widthIn(max = WIDEST).fillMaxWidth()
            .layout { measurable, room ->
                val small = measurable.measure(room.copy(minWidth = 0))
                val (from, edge) = BESIDE.toPx() to SLIDER_EDGE.toPx()
                val along = at().coerceIn(0f, 1f).let { if (backwards) 1 - it else it }
                val knob = from + edge + (room.maxWidth - 2 * (from + edge)) * along
                layout(room.maxWidth, small.height) { small.place((knob - small.width / 2).toInt().coerceIn(0, maxOf(0, room.maxWidth - small.width)), 0) }
            }
            .size(width, height).clip(Shapes.cover).night(night, SOME).drawBehind { drawRect(light.page) }.drawBehind { if (missing == null) draw() }.drawWithContent {
                drawContent()
                val line = 3.dp.toPx()
                drawRoundRect(
                    light.lamp, Offset(line / 2, line / 2), Size(size.width - line, size.height - line),
                    CornerRadius(12.dp.toPx() - line / 2), Stroke(line),
                )
            },
        Alignment.Center,
    ) { if (missing != null) Text(missing, Type.small, modifier = Modifier.padding(horizontal = 10.dp), align = TextAlign.Center) }
}

/** A sheet from the bottom, in the light of whatever opened it. [scrim] is how dark the screen behind it gets. */
@Composable
fun Sheet(onClose: () -> Unit, scrim: Float = 0.5f, content: @Composable () -> Unit) {
    Sheet(Unit, onClose, scrim) { content() }
}

/** There is more below than fits: it goes under in the color of the page, instead of ending in the middle of a letter. */
@Composable
fun Modifier.meltsBelow(scroll: ScrollableState): Modifier = edges(scroll)

/**
 * [onRoll] begins to move a strip by itself, and [onPage] asks what to do with the page that is on the screen. [stays] says if a chapter that was only opened stays on the phone, and is
 * null for one that was downloaded.
 */
@Composable
internal fun ReadingChoices(
    shape: Shape, rightToLeft: Boolean, prefs: Prefs, stage: Stage, onShape: (Shape) -> Unit, onDirection: (Boolean) -> Unit, onPrefs: ((Prefs) -> Prefs) -> Unit, onRoll: (() -> Unit)?, onPage: (() -> Unit)?,
    stays: Boolean?, onStay: (Boolean) -> Unit,
) {
    val night = stage.night
    val scroll = rememberScrollState()
    // They keep their room, or the row under the finger would move.
    val leaves = Modifier.graphicsLayer { alpha = stage.others }
    Column(Modifier.edges(bottom = { if (scroll.canScrollForward) stage.others else 0f }).verticalScroll(scroll).padding(bottom = 20.dp)) {
        Column(leaves) {
            SheetTitle("Reading settings")
            if (stays != null) SwitchRow("Keep this chapter", stays, more = if (stays) "It stays on this phone" else "It’s removed a few minutes after you close it", onChange = onStay)
            Part("For this comic", if (stays == null) 8.dp else 16.dp)
            Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(6.dp)) {
                Choice(listOf(Triple(Shape.STRIP, "Long strip", null), Triple(Shape.PAGES, "Page by page", null)), shape, even = true, onChoose = onShape)
                if (shape == Shape.PAGES) Choice(listOf(Triple(false, "Left to right", null), Triple(true, "Right to left", null)), rightToLeft, even = true, onChoose = onDirection)
            }
            if (onRoll != null) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                    Text("Auto-scroll", Type.name)
                    Text("A tap on the page stops it", Type.small, light.soft)
                }
                Button("Start", icon = Icons.play, kind = ButtonKind.QUIET, height = 48.dp, style = Type.strong, onClick = onRoll)
            }
            if (onPage != null) LinkRow("Save or share this page", Modifier.padding(top = 4.dp), more = "Or hold a finger on it", onClick = onPage)
            Part("For every comic", if (onPage != null) 16.dp else 24.dp)
        }
        JudgeRow(stage, Judged.BRIGHTNESS, "Brightness", night.light, stop = 1f, "As bright as the phone", { night.light = it }) { to -> onPrefs { it.copy(light = to) } }
        JudgeRow(stage, Judged.WARMTH, "Warmth", night.warmth, stop = 0f, "Warmth off", { night.warmth = it }) { to -> onPrefs { it.copy(warmth = to) } }
        Column(leaves) {
            if (shape == Shape.PAGES) SwitchRow("Two pages", prefs.twoPages, more = if (fitsTwoPages()) "Side by side, like an open book" else "Shows when the screen is wide enough") { on -> onPrefs { it.copy(twoPages = on) } }
            SwitchRow(if (shape == Shape.STRIP) "Tap to move down" else "Tap the sides to turn the page", prefs.tapToMove, more = if (prefs.tapToMove) "A tap in the middle shows the controls" else "Off: a tap only shows the controls") { on -> onPrefs { it.copy(tapToMove = on) } }
            // Pages have a place of their own between two chapters, and nothing goes past it by itself.
            if (shape == Shape.STRIP) SwitchRow("One endless strip", prefs.flow, more = "One chapter runs into the next") { on -> onPrefs { it.copy(flow = on) } }
            SwitchRow("Keep the screen on", prefs.keepScreenOn, more = "For 5 minutes after your last touch") { on -> onPrefs { it.copy(keepScreenOn = on) } }
            SwitchRow("Don’t rotate the screen", prefs.stayUpright) { on -> onPrefs { it.copy(stayUpright = on) } }
        }
    }
}

@Composable
private fun Part(name: String, above: Dp) = Heading(name, Type.chip, light.soft, Modifier.padding(start = 16.dp, end = 16.dp, top = above, bottom = 8.dp))

/**
 * The page changes with the finger, and [onDone] keeps it. [stop] is the end at which nothing is changed, and [end] says so. As long as a
 * finger is on it, this is all that is left of the sheet, at the same spot, and the value stands in place of the [label].
 */
@Composable
private fun JudgeRow(stage: Stage, what: Judged, label: String, value: Float, stop: Float, end: String, onMove: (Float) -> Unit, onDone: (Float) -> Unit) {
    val light = light
    val isChosen = stage.judged == what
    Row(
        Modifier.graphicsLayer { alpha = if (isChosen) 1f else stage.others }.fillMaxWidth().padding(horizontal = 6.dp).clip(Shapes.round)
            // What makes the sheet darker at night leaves with it, and this row stays as dark as it was.
            .night(stage.night, SOME) { if (isChosen) 1 - stage.others else 0f }
            .drawBehind { if (isChosen) drawRect(light.page) }.heightIn(min = 52.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.widthIn(min = 136.dp).clearAndSetSemantics {}, Alignment.CenterStart) {
            Text(label, Type.name, modifier = Modifier.graphicsLayer { alpha = if (isChosen) stage.others else 1f }.padding(end = 16.dp), lines = 1)
            if (isChosen) Box(Modifier.matchParentSize().graphicsLayer { alpha = 1 - stage.others }.padding(start = 10.dp, end = 4.dp), Alignment.CenterStart) {
                Text(if (value == stop) end else "$label ${percent(value)}", if (end.length > 16 && value == stop) Type.small else Type.name, modifier = Modifier.wrapContentHeight(unbounded = true), lines = 2)
            }
        }
        Slider({ value }, label, { if (it == stop) end else percent(it) }, Modifier.weight(1f), step = 0.01f, stop = stop, onMove = { to ->
            stage.judges(what.takeIf { to != null })
            if (to != null) onMove(to)
        }) { to ->
            onMove(to)
            onDone(to)
        }
    }
}

@Composable
fun ChapterPicker(rows: List<ChapterRow>, now: Long?, onPick: (ChapterRow) -> Unit) {
    val at = rows.indexOfFirst { it.chapter.id == now }.coerceAtLeast(0)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = (at - 2).coerceAtLeast(0))
    Column {
        Heading(if (rows.size == 1) "1 chapter" else "${rows.size} chapters", modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp), align = TextAlign.Center)
        val cards = remember(rows) { Cards.of(rows) }
        val usual = remember(rows) { Usual.of(rows) }
        LazyColumn(Modifier.meltsBelow(list), list, PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(rows, key = { it.chapter.id }) { row ->
                // A ring around the one that is open.
                ChapterCard(row, cards, if (row.chapter.id == now) Modifier.border(2.dp, light.text, cards.shape) else Modifier, usual = usual) { onPick(row) }
            }
        }
    }
}
