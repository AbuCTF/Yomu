package io.github.abuctf.yomu.library

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.downloads.nearestOf
import io.github.abuctf.yomu.downloads.plainDigits
import io.github.abuctf.yomu.look.EDGE
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.On
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.band
import io.github.abuctf.yomu.look.comesIn
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.hasTwoSides
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.listEnd
import io.github.abuctf.yomu.look.now
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.press
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.look.textRoom
import io.github.abuctf.yomu.look.upTo
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import yomu.comic.numberLabel

/** Where somebody is in the list of a comic, and whether what was read is unfolded. */
@Stable
class PagePlace(val list: LazyGridState, unfolded: Boolean) {
    var isUnfolded by mutableStateOf(unfolded)

    /** How many items stand above the first chapter. */
    internal var lead = 0
    internal var shown: List<ChapterRow> = emptyList()

    /** The chapter that somebody went to by its number. It has an edge for a moment. */
    internal var marked by mutableStateOf<String?>(null)
    internal val mark = Animatable(0f)

    suspend fun goTo(row: ChapterRow) {
        if (shown.none { it.chapter.key == row.chapter.key }) {
            isUnfolded = true
            repeat(2) { withFrameNanos {} }
        }
        val at = shown.indexOfFirst { it.chapter.key == row.chapter.key }
        // Below the bar that stays.
        if (at >= 0) list.scrollToItem(at + lead, -above)
    }

    internal suspend fun mark(row: ChapterRow) {
        marked = row.chapter.key
        mark.snapTo(1f)
        mark.animateTo(0f, tween(600, delayMillis = 200))
        marked = null
    }

    internal var above = 0

    /** The buttons that come up from below don't hide the very chapter that was held. */
    suspend fun keepInSight(row: ChapterRow) {
        val at = shown.indexOfFirst { it.chapter.key == row.chapter.key } + lead
        val low = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == at }?.let { it.offset.y + it.size.height } ?: return
        repeat(2) { withFrameNanos {} }
        val over = low - list.layoutInfo.viewportEndOffset
        if (over > 0) list.animateScrollBy(over.toFloat())
    }

    /** Nobody has moved it yet, so it can be there before its chapters are. */
    internal val isAtTop get() = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0

    /** To the chapters, if they are out of sight. */
    suspend fun showChapters() {
        // What stands at the top may just be changing, and then it is higher or lower than before.
        repeat(2) { withFrameNanos {} }
        if (list.firstVisibleItemIndex < lead) list.animateScrollToItem(lead, -above)
    }

    /** What was hidden comes in below the bar and never above what somebody looks at, so with the bar at the top the list first stands there. */
    internal fun fold(isPast: Boolean) {
        isUnfolded = !isUnfolded
        if (isPast) list.requestScrollToItem(lead, -above)
    }
}

@Composable
fun rememberPagePlace(key: Any): PagePlace {
    val list = rememberLazyGridState()
    var unfolded by rememberSaveable(key) { mutableStateOf(false) }
    val place = remember(key, list) { PagePlace(list, unfolded) }
    unfolded = place.isUnfolded
    return place
}

/**
 * The page of a comic, whether it is in the library or not: its head, the bar that stays, and its chapters.
 *
 * The first [read] of the [rows] are folded away, because they were read. While somebody chooses, [chooser] lies over
 * what stands at the top, with [below] at the lower edge of the screen. [note] stands before the first chapter, and [foot] after the last one.
 * [near] is the chapter to go on with. If something of it was read, it [isStarted], and that can be known before the rows are.
 */
@Composable
fun ComicPage(
    art: Art, about: About, rows: List<ChapterRow>, place: PagePlace, read: Int, newestFirst: Boolean, onSort: (() -> Unit)?, near: ChapterRow?, onBack: () -> Unit, onMore: (() -> Unit)?,
    chooser: (@Composable () -> Unit)? = null, below: (@Composable (bottom: Dp) -> Unit)? = null, foot: (@Composable () -> Unit)? = null, empty: (@Composable () -> Unit)? = null,
    note: (@Composable () -> Unit)? = null, isStarted: Boolean = read > 0 || rows.any { it.isRead || it.isStarted }, leads: Leads = Leads(), buttons: @Composable () -> Unit, card: @Composable (ChapterRow, Modifier) -> Unit,
) {
    val safe = safeArea()
    val side = LocalLayoutDirection.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val list = place.list
    val (start, end) = safe.calculateStartPadding(side) to safe.calculateEndPadding(side)
    val top = safe.calculateTopPadding()
    val bottom = safe.calculateBottomPadding()
    val twoSides = hasTwoSides()
    val isWide = twoSides && LocalWindowInfo.current.containerDpSize.width >= 1168.dp
    val columns = if (isWide) 2 else 1
    val canFold = read > 0 && !newestFirst && read < rows.size
    val folded = if (canFold && !place.isUnfolded) read else 0
    val shown = remember(rows, newestFirst, folded) { if (newestFirst) rows.asReversed() else rows.drop(folded) }
    val hasBar = read > 0 && rows.isNotEmpty() || rows.size > MANY
    // One further than the head, the bar and the note.
    val lead = (if (twoSides) 0 else if (hasBar) 2 else 1) + if (note != null) 1 else 0
    place.lead = lead
    val was = rememberSaveable { intArrayOf(lead) }
    // The list itself would stay with the chapter that was the first one in sight. Who turns a tablet at the top wants to be at the top.
    SideEffect {
        if (was[0] == lead) return@SideEffect
        if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) list.requestScrollToItem(0)
        was[0] = lead
    }
    place.shown = shown
    val band = top + BAND
    val asked = rememberSaveable(saver = GoTo.Saver) { GoTo() }
    // Its words can need a second line.
    var chooserHigh by remember { mutableIntStateOf(0) }
    val pinned = with(density) { if (twoSides) 0 else if (chooser != null) maxOf(chooserHigh, (top + BAR_HEIGHT).roundToPx()) else (if (hasBar) band + BAR_HEIGHT else band).roundToPx() }
    place.above = pinned + with(density) { (if (asked.said != null && !twoSides) 32.dp else 14.dp).roundToPx() }
    // Only one of the two asks for something.
    LaunchedEffect(chooser != null) { if (chooser != null) asked.close() }
    // Whoever goes on by hand is where they want to be.
    LaunchedEffect(list, asked) { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) asked.close() } }
    LaunchedEffect(asked.typed, asked.isOpen) {
        if (!asked.isOpen || asked.typed.isEmpty()) return@LaunchedEffect
        delay(300)
        val numbers = rows.map { it.chapter.number }
        val at = nearestOf(numbers, asked.typed, near?.let(rows::indexOf)?.coerceAtLeast(0) ?: 0) ?: return@LaunchedEffect
        val isIt = numbers.all { it == null } || numbers[at] == numberLabel(asked.typed.replace(',', '.').trim('.'))
        asked.said = if (isIt) null else "There’s no chapter ${asked.typed}. ${if (at == numbers.indexOfLast { it != null }) "The last one is" else "This is"} ${numbers[at]}."
        withFrameNanos {}
        place.goTo(rows[at])
        place.mark(rows[at])
    }
    BackHandler(asked.isOpen) { asked.close() }

    val barAt = { list.layoutInfo.visibleItemsInfo.let { all -> all.firstOrNull { it.key == "bar" }?.offset?.y ?: if (all.isEmpty() || all.any { it.key == "head" }) null else -FAR } }
    val isPast = { barAt().let { it != null && it - with(density) { BAR_ABOVE.roundToPx() } <= with(density) { band.roundToPx() } } }
    val barWords = if (canFold) "${if (place.isUnfolded) "Hide" else "Show"} $read ${if (rows.take(read).all { it.isRead }) "read" else "earlier"}" else "Chapters"
    // A whole list that turns round goes for a moment and comes back in its new order.
    val order = remember { Animatable(1f) }
    val sort = onSort?.let {
        {
            scope.launch {
                order.animateTo(0f, tween(70))
                it()
                withFrameNanos {}
                if (twoSides) list.requestScrollToItem(0) else if (isPast()) list.requestScrollToItem(place.lead, -place.above)
                order.animateTo(1f, tween(130))
            }
            Unit
        }
    }
    val bar = @Composable {
        if (asked.isOpen) GoToField(asked) else Bar(
            barWords, if (canFold) place.isUnfolded else null, if (canFold) "Chapters. $read ${barWords.substringAfterLast(' ')} ones are ${if (place.isUnfolded) "shown" else "hidden"}" else null, newestFirst, onFold = { place.fold(!twoSides && isPast()) }, sort,
            onGoTo = {
                asked.open()
                scope.launch { place.showChapters() }
                Unit
            }.takeIf { rows.size > MANY && chooser == null },
        )
    }
    // Where the large name begins and ends in the head.
    var name by remember { mutableStateOf(IntRange.EMPTY) }
    val signs = @Composable { onPicture: Boolean, part: () -> Float ->
        Row(Modifier.fillMaxWidth().readFirst(-2f).padding(start = 16.dp, end = 16.dp, top = top + 8.dp), Arrangement.SpaceBetween) {
            RoundButton(Icons.back, "Back", onPicture = onPicture, onPage = part, onClick = onBack)
            if (onMore != null) RoundButton(Icons.more, "More", onPicture = onPicture, onPage = part, onClick = onMore)
        }
    }
    val head = @Composable { room: Dp? ->
        Box(Modifier.padding(bottom = if (room != null) 0.dp else if (!hasBar) 8.dp else if (about.isMature || about.words != null && !isStarted) 6.dp else 0.dp)) {
            ComicHead(art, about, isStarted, top, room = room, onName = { name = it }, leads = leads, buttons = buttons)
        }
    }
    val shape = Cards.of(rows).shape
    val chapters = @Composable { modifier: Modifier, padding: PaddingValues ->
        LazyVerticalGrid(GridCells.Fixed(columns), modifier, list, padding, verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!twoSides) item(key = "head", span = { GridItemSpan(maxLineSpan) }, contentType = "head") { head(null) }
            // Only the room for it. The bar itself stands above the list, so that it can stay.
            if (!twoSides && hasBar) item(key = "bar", span = { GridItemSpan(maxLineSpan) }, contentType = "bar") { Spacer(Modifier.closer(BAR_ABOVE, 8.dp).height(BAR_HEIGHT)) }
            if (note != null) item(key = "note", span = { GridItemSpan(maxLineSpan) }, contentType = "note") { Box(if (twoSides) Modifier else Modifier.padding(horizontal = 16.dp)) { note() } }
            items(shown, key = { "$newestFirst ${it.chapter.key}" }, contentType = { "chapter" }) { row ->
                val glides = !list.isScrollInProgress && !order.isRunning
                card(
                    row,
                    Modifier.animateItem(if (glides) tween(150) else null, if (glides) spring(0.9f, 700f, IntOffset.VisibilityThreshold) else null, if (glides) tween(90) else null)
                        .graphicsLayer { alpha = order.value }
                        .then(if (twoSides) Modifier else Modifier.padding(horizontal = 16.dp))
                        .then(if (place.marked == row.chapter.key) Modifier.whiteEdge(shape) { place.mark.value } else Modifier),
                )
            }
            if (empty != null) item(key = "empty", span = { GridItemSpan(maxLineSpan) }) { empty() }
            if (foot != null) item(key = "foot", span = { GridItemSpan(maxLineSpan) }) { foot() }
        }
    }
    val handle = remember(place) { Handle() }
    val room = Modifier.fillMaxSize().page().semantics { paneTitle = about.title }.padding(start = start, end = end)
    if (twoSides) Row(room) {
        val high = LocalWindowInfo.current.containerDpSize.height
        Box(Modifier.width(if (isWide) 480.dp else 360.dp).fillMaxHeight()) {
            val scroll = rememberScrollState()
            Box(Modifier.edges(scroll).verticalScroll(scroll).padding(bottom = bottom + 16.dp)) { head(high - bottom) }
            signs(true) { 0f }
        }
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Column(Modifier.padding(top = top + 8.dp, bottom = 8.dp).heightIn(min = BAR_HEIGHT), Arrangement.Center) { if (chooser != null) chooser() else bar() }
            Box(Modifier.weight(1f).takesHandle(handle, place, side == LayoutDirection.Rtl)) {
                chapters(Modifier.fillMaxSize().edges(list, top = true), PaddingValues(start = 16.dp, end = 16.dp, bottom = if (below == null) listEnd() else EDGE))
                HandleSign(handle, place, shown, 0.dp, 16.dp + bottom)
            }
            below?.invoke(bottom)
        }
    } else Column(room) {
        Box(Modifier.weight(1f).semantics { isTraversalGroup = true }.takesHandle(handle, place, side == LayoutDirection.Rtl), Alignment.TopCenter) {
            chapters(Modifier.fillMaxSize().widthIn(max = 840.dp).edges(bottom = { if (below != null && list.canScrollForward) 1f else 0f }), PaddingValues(bottom = if (below == null) listEnd() else EDGE))
            HandleSign(handle, place, shown, band + BAR_HEIGHT, 16.dp + bottom)
            if (chooser != null) {
                // The bar goes on standing where it is in the list, so nothing moves and nothing is missing when the choosing begins.
                if (hasBar) Box(Modifier.widthIn(max = 840.dp).fillMaxWidth().readFirst(-1f).offset { IntOffset(0, barAt()?.let { it - BAR_ABOVE.roundToPx() } ?: FAR) }) { bar() }
                Box(Modifier.fillMaxWidth().readFirst(-2f).band().onSizeChanged { chooserHigh = it.height }.padding(top = top).heightIn(min = BAR_HEIGHT), Alignment.CenterStart) { chooser() }
            } else {
                val scrolled = { if (list.firstVisibleItemIndex > 0) Float.MAX_VALUE else list.firstVisibleItemScrollOffset.toFloat() }
                val comes = { with(density) { if (list.firstVisibleItemIndex > 0) 1f else comesIn(band.toPx(), name.first - scrolled(), scrolled()) } }
                // With the bar in its place the page melts below that one instead.
                Box(Modifier.fillMaxWidth().height(band).band(comes))
                if (hasBar) Column(
                    Modifier.widthIn(max = 840.dp).fillMaxWidth().readFirst(-1f)
                        .offset { IntOffset(0, barAt()?.let { maxOf(it - BAR_ABOVE.roundToPx(), band.roundToPx()) } ?: (FAR)) }
                        .band { if (isPast()) 1f else 0f },
                ) { bar() }
                signs(true, comes)
                // On a phone on its side the large name stands between the two buttons itself.
                SmallName(about.title, top, { name.last > 0 && scrolled() >= maxOf(name.last - with(density) { band.toPx() }, name.last * 0.7f) }) { scope.launch { list.animateScrollToItem(0) } }
            }
        }
        below?.invoke(bottom)
    }
}

/** More chapters than this are too many to look through for one. */
private const val MANY = 12
private val BAND = 64.dp
private val BAR_HEIGHT = 56.dp
private val BAR_ABOVE = 4.dp

/** Below every screen, for what isn't in sight yet. */
private const val FAR = 100_000

/** Read aloud before the list that it lies over, and not after the last one of hundreds of chapters. The lowest [place] comes first. */
private fun Modifier.readFirst(place: Float) = semantics {
    isTraversalGroup = true
    traversalIndex = place
}

/** Goes a little into the space [above] and [below] it. */
private fun Modifier.closer(above: Dp, below: Dp) = layout { inner, limits ->
    val placed = inner.measure(limits)
    layout(placed.width, placed.height - (above + below).roundToPx()) { placed.place(0, -above.roundToPx()) }
}

private fun Modifier.whiteEdge(shape: Shape, part: () -> Float) = drawWithContent {
    drawContent()
    val wide = 2.dp.toPx()
    translate(wide / 2, wide / 2) { drawOutline(shape.createOutline(Size(size.width - wide, size.height - wide), layoutDirection, this), Color.White, part(), Stroke(wide)) }
}

/** The name once more, between the two buttons, when the large one is gone. A tap leads back to that. */
@Composable
private fun SmallName(title: String, top: Dp, isGone: () -> Boolean, onTop: () -> Unit) {
    val gone by remember { derivedStateOf(isGone) }
    val part = animateFloatAsState(if (gone) 1f else 0f, tween(if (gone) 150 else 100), label = "name")
    val isThere by remember { derivedStateOf { part.value > 0f } }
    if (isThere) Box(
        Modifier.fillMaxWidth().padding(start = 72.dp, end = 72.dp, top = top + 8.dp).height(48.dp).graphicsLayer { alpha = part.value }.clickable(null, null, onClickLabel = "Go to the top", onClick = onTop).clearAndSetSemantics {},
        Alignment.Center,
    ) { Text(title, Type.name.upTo(1.3f), lines = 1, align = TextAlign.Center) }
}

/** [isUnfolded] is null if there is nothing to unfold. Read aloud it is [spoken], which also says what is so now. */
@Composable
private fun Bar(words: String, isUnfolded: Boolean?, spoken: String?, newestFirst: Boolean, onFold: () -> Unit, onSort: (() -> Unit)?, onGoTo: (() -> Unit)?) {
    // "12 read" and the arrow say it too.
    val isTight = textRoom == TextRoom.HUGE || textRoom == TextRoom.LARGE && LocalWindowInfo.current.containerDpSize.width < 360.dp
    Row(Modifier.fillMaxWidth().heightIn(min = BAR_HEIGHT).padding(start = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (isUnfolded == null) Heading(words, modifier = Modifier.weight(1f).padding(start = 8.dp), lines = 1)
        else Box(Modifier.weight(1f)) {
            val turn = animateFloatAsState(if (isUnfolded) 180f else 0f, tween(200), label = "fold")
            Row(Modifier.clip(Shapes.round).clickable(null, press(On.ROW, Shapes.round), role = Role.Button, onClickLabel = if (isUnfolded) "Hide them" else "Show them", onClick = onFold).semantics { if (spoken != null) contentDescription = spoken }.heightIn(min = 48.dp).padding(horizontal = 8.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                Text(if (isTight) words.substringAfter(' ') else words, Type.chip, modifier = Modifier.weight(1f, fill = false), lines = 2)
                Icon(Icons.down, size = 20.dp, modifier = Modifier.graphicsLayer { rotationZ = turn.value })
            }
        }
        if (onGoTo != null) Box(Modifier.clip(Shapes.round).clickable(null, press(On.ROW, Shapes.round), role = Role.Button, onClickLabel = "Go to a chapter by its number", onClick = onGoTo).heightIn(min = 48.dp).padding(horizontal = 12.dp), Alignment.Center) { Text("Go to", Type.chip, lines = 1) }
        if (onSort != null) IconButton(Icons.sort, if (newestFirst) "Show the first chapter first" else "Show the newest chapter first", sign = Modifier.ink(end = 7.5.dp), onClick = onSort)
    }
}

/** The number that somebody wants to go to. */
@Stable
private class GoTo {
    var isOpen by mutableStateOf(false)
    var typed by mutableStateOf("")

    /** If there is no such chapter. */
    var said by mutableStateOf<String?>(null)

    fun open() {
        isOpen = true
        typed = ""
        said = null
    }

    fun close() {
        isOpen = false
        said = null
    }

    companion object {
        val Saver = listSaver<GoTo, Any>({ listOf(it.isOpen, it.typed) }, { from ->
            GoTo().apply {
                isOpen = from[0] as Boolean
                typed = from[1] as String
            }
        })
    }
}

/** The bar as a field for a number. The list goes along while somebody types. */
@Composable
private fun GoToField(asked: GoTo) {
    val light = light
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth().clip(Shapes.round).background(light.button).heightIn(min = 48.dp).padding(start = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Go to chapter", modifier = Modifier.clearAndSetSemantics {}, lines = 1)
        BasicTextField(
            asked.typed, { asked.typed = it.plainDigits().filter { c -> c.isDigit() || c == '.' || c == ',' }.take(6) },
            Modifier.weight(1f).padding(start = 10.dp).focusRequester(focus).semantics { contentDescription = "Go to chapter" },
            textStyle = Type.section.now().copy(color = light.lamp), singleLine = true, cursorBrush = SolidColor(light.lamp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Go), keyboardActions = KeyboardActions { asked.close() },
        )
        IconButton(Icons.close, "Close", onClick = asked::close)
    }
    asked.said?.let { Text(it, Type.small, light.soft, Modifier.padding(start = 36.dp, end = 16.dp, bottom = 6.dp).semantics { liveRegion = LiveRegionMode.Polite }) }
}

/** For a list of more than a hundred: something to hold on to, and while it is held it says where it is. */
@Stable
private class Handle {
    /** From 0 to 1, or null while nobody holds it. */
    var held by mutableStateOf<Float?>(null)
    var isThere by mutableStateOf(false)
    var track = 1f

    /** Where it stands in the box around the list, and how high it is. */
    var at = 0
    var high = 0
}

/** Takes a finger at the edge that moves up or down on the handle. A tap there still belongs to what is below it. */
private fun Modifier.takesHandle(handle: Handle, place: PagePlace, isRtl: Boolean) = pointerInput(handle, place, isRtl) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val x = if (isRtl) down.position.x else size.width - down.position.x
        val more = (72.dp.toPx() - handle.high) / 2
        if (!handle.isThere || x > 40.dp.toPx() || down.position.y < handle.at - more || down.position.y > handle.at + handle.high + more) return@awaitEachGesture
        var last = down.position.y
        while (true) {
            val finger = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id } ?: break
            if (!finger.pressed) break
            if (handle.held == null) {
                val by = finger.position - down.position
                if (abs(by.x) > viewConfiguration.touchSlop && abs(by.x) > abs(by.y)) return@awaitEachGesture
                if (abs(by.y) <= viewConfiguration.touchSlop) continue
                handle.held = place.part()
                last = finger.position.y
            }
            finger.consume()
            val to = ((handle.held ?: 0f) + (finger.position.y - last) / handle.track).coerceIn(0f, 1f)
            last = finger.position.y
            handle.held = to
            place.list.requestScrollToItem(place.lead + (to * (place.shown.size - 1)).roundToInt(), -place.above)
        }
        handle.held = null
    }
}

/** How far down its chapters the list is, from 0 to 1. */
private fun PagePlace.part(): Float {
    val visible = list.layoutInfo.visibleItemsInfo.count { it.contentType == "chapter" }
    return ((list.firstVisibleItemIndex - lead).coerceAtLeast(0) / (shown.size - visible).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
}

@Composable
private fun BoxScope.HandleSign(handle: Handle, place: PagePlace, shown: List<ChapterRow>, top: Dp, bottom: Dp) {
    if (shown.size <= 100) return
    val list = place.list
    LaunchedEffect(list.isScrollInProgress, handle.held == null) {
        if (list.isScrollInProgress || handle.held != null) handle.isThere = list.firstVisibleItemIndex >= place.lead
        else {
            delay(1500)
            handle.isThere = false
        }
    }
    DisposableEffect(handle) { onDispose { handle.isThere = false } }
    val seen = animateFloatAsState(if (handle.isThere) 1f else 0f, tween(100), label = "handle")
    val isThere by remember { derivedStateOf { seen.value > 0f } }
    if (!isThere) return
    Row(
        Modifier.align(Alignment.TopEnd).graphicsLayer { alpha = seen.value }.offset {
            val from = top.roundToPx()
            handle.high = 48.dp.roundToPx()
            // As far as there is room for it.
            handle.track = (list.layoutInfo.viewportSize.height - from - bottom.roundToPx() - handle.high).toFloat().coerceAtLeast(1f)
            handle.at = from + ((handle.held ?: place.part()) * handle.track).roundToInt()
            IntOffset(0, handle.at)
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        handle.held?.let { part ->
            val row = shown.getOrNull((part * (shown.size - 1)).roundToInt())
            if (row != null) Box(Modifier.padding(end = 66.dp).heightIn(min = 48.dp).clip(Shapes.round).background(light.text).padding(horizontal = 20.dp), Alignment.Center) { Text(row.chapter.label(), Type.strong, light.onWhite, lines = 1) }
        }
        Box(Modifier.size(6.dp, 48.dp).systemGestureExclusion().background(Color.White, RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp)))
    }
}
