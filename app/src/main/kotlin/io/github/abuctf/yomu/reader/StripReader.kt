package io.github.abuctf.yomu.reader

import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.Prefs
import io.github.abuctf.yomu.data.lowLabel
import kotlin.math.abs
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.withTimeoutOrNull
import yomu.comic.Place
import yomu.comic.Shape

/** How far a strip moves by itself in a second, in dp. */
internal val ROLL_SPEEDS = listOf(30f, 60f, 90f, 120f, 150f)

/** So long it goes on by itself while nobody touches the phone. */
private const val ROLLS_ALONE = 20 * 60_000L

/** The comic as one long strip. */
@OptIn(FlowPreview::class)
@Composable
internal fun StripReader(around: Around, stage: Stage, keys: Keys, prefs: Prefs, pictures: Pictures) {
    val reader = around.reader
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val decay = splineBasedDecay<Float>(density)
    val state = remember(reader) { StripState(scope, decay, with(density) { 320.dp.roundToPx() }, density.density) }
    val now by rememberUpdatedState(prefs)
    fun show() = state.show(partsOf(reader.open, now.flow))
    // Only a chapter that is all here has an end to pull at.
    SideEffect { state.mayPull = !prefs.flow && reader.open.lastOrNull()?.let { !it.isArriving && reader.next(it) != null } == true }

    val order = reader.order
    LaunchedEffect(order) {
        val at = order.chapter ?: return@LaunchedEffect
        show()
        state.goTo(at, order.place)
    }
    LaunchedEffect(reader.open, reader.open.map { it.pages }, reader.open.lastOrNull()?.isArriving, prefs.flow) {
        if (state.parts.none { it is Part.OfPage && it.page.chapter === reader.open.firstOrNull() }) return@LaunchedEffect
        // The page that somebody waits for doesn't come in black. What says that it is coming stays until its picture is there, as the last chapter does until the next one is.
        withTimeoutOrNull(250) { pictures.ready(state.awaitedTiles()) }
        show()
    }
    // With this setting there is nothing between two chapters.
    LaunchedEffect(reader.ahead, prefs.flow) { if (prefs.flow) reader.goOn() }
    DisposableEffect(state) {
        val mine: suspend (LoadedChapter, Place) -> Unit = { chapter, place -> pictures.ready(state.tilesOf(chapter, place, screens = 1.0)) }
        reader.getReady = mine
        state.onRaced = { state.chapterInView()?.let { reader.landed(state.screensInto(it)) } }
        onDispose { if (reader.getReady === mine) reader.getReady = null }
    }

    LaunchedEffect(state) {
        var hasWaited = false
        snapshotFlow { Triple(state.place()?.let { (at, place) -> Triple(at, place, state.progress(at)) }, state.chapterInView()?.let(state::hasSeenEnd), state.isShortOfPlace) }.collect { (now, seen, isShort) ->
            val (at, place, part) = now ?: return@collect
            if (state.view.height == 0) return@collect
            if (isShort) {
                hasWaited = true
                return@collect
            }
            // Whoever has jumped to a page that wasn't here yet lands there only now.
            if (hasWaited && reader.wayBack != null) reader.landed(state.screensInto(at))
            hasWaited = false
            reader.isAt(at, place, part, hasSeenEnd = seen == true, way = state.screensInto(at))
            if (at === reader.open.lastOrNull() && (part >= 0.8 || state.screensLeft(at) <= 3)) reader.prepareNext()
            if (state.screensInto(at) >= 3) reader.dropBefore(at)
        }
    }
    LaunchedEffect(state) { snapshotFlow { state.place() to state.chapterInView()?.let(state::hasSeenEnd) }.debounce(700).collect { reader.save() } }

    /** On from the panel at the end of a chapter, as fast as the finger was. False if the next one has to be opened first. */
    fun goOnFrom(chapter: LoadedChapter?, velocity: Float = 0f): Boolean {
        val next = chapter?.takeIf { !it.isArriving }?.let(reader::next)?.chapter ?: return false
        // Its last pages have come in this very moment, and nobody has seen them yet.
        if (state.parts.none { it is Part.End && it.chapter === chapter }) return false
        reader.leavesFromEnd()
        stage.readsOn()
        val below = reader.open.getOrNull(reader.open.indexOf(chapter) + 1) ?: if (reader.ahead?.chapter?.id == next.id) reader.goOn() else null
        if (below == null) {
            reader.read(next.id)
            return false
        }
        show()
        state.goOnInto(below, velocity)
        return true
    }

    fun step(screens: Float) {
        stage.readsOn()
        if (!state.step(screens) && screens > 0) goOnFrom(reader.open.lastOrNull())
    }

    /** Where somebody is, for a way back. With [name] it says in which chapter that is. */
    fun placeNow(name: Boolean = false): WayBack? {
        val (at, place) = state.place() ?: return null
        val part = state.partOf(at).toFloat()
        return WayBack(at.chapter.id, state.awaitedPlace ?: place, part, if (name) "${at.chapter.lowLabel()}, ${percent(part)}" else percent(part))
    }

    fun jump(part: Float) {
        // A page can have come while its picture is still being made, see above. The strip has to reckon with it as well.
        show()
        val at = state.chapterInView() ?: return
        val hasWaited = state.isShortOfPlace
        val from = placeNow()
        val before = state.screensInto(at)
        val awaited = at.awaitedAt(part)
        if (awaited != null) state.goTo(at, Place(awaited, 0.0), isTop = true) else state.goTo(at, part / at.here)
        val way = state.screensInto(at)
        // A short way needs no way back, but the end of a chapter that was only looked at isn't read either. To a page that isn't here yet it is a long one, and so is the way from there.
        if (awaited != null || hasWaited || abs(way - before) > 1) reader.landed(way, from) else if (way != before && state.hasSeenEnd(at)) reader.landed(way)
    }

    MoveWithKeys(keys, state, onLift = state::letGoOfKey) { press ->
        when (press.move) {
            Move.SCREEN, Move.LITTLE -> if (press.isHeld) state.holdKey(press.forward) else step((if (press.move == Move.LITTLE) 0.25f else 0.8f) * if (press.forward) 1 else -1)
            Move.CHAPTER -> (if (press.forward) reader.next() else reader.previous())?.let { reader.read(it.chapter.id) }
            Move.EDGE -> jump(if (press.forward) 1f else 0f)
            Move.SIDE -> return@MoveWithKeys false
        }
        true
    }
    // Enter and a screen reader can open the controls without a finger on the strip.
    LaunchedEffect(state, stage.bars) { if (stage.bars) state.stop() }

    LaunchedEffect(state) { snapshotFlow { state.isRolling }.collect { stage.isRolling = it } }
    DisposableEffect(state) { onDispose { stage.isRolling = false } }
    // Whoever doesn't touch the phone for a long time isn't there anymore. The way back leads to where they were then.
    LaunchedEffect(state) {
        snapshotFlow { if (state.isRolling) stage.touchedAt else null }.collectLatest { touched ->
            reader.runsAlone(touched != null)
            if (touched == null) return@collectLatest
            val from = placeNow(name = true)
            delay(ROLLS_ALONE)
            state.endRoll {
                state.chapterInView()?.let { reader.ranAlone(state.screensInto(it), from) }
                stage.bars = true
            }
        }
    }

    val mine = remember(state) {
        object : Below {
            private fun chapter() = state.sought?.first ?: state.chapterInView()
            override val where get() = (chapter()?.let(state::partOf) ?: 0.0).toFloat().let { Where(it, percent(it)) }
            override fun words(part: Float) = percent(part)
            override fun seek(part: Float) = jump(part)

            /** A page that isn't here is gone to as a whole, and in a short chapter one step is less than that. */
            override fun step(part: Float) {
                val at = chapter()
                val page = state.awaited
                if (at == null || page == null || at.awaitedAt(part) != page) return jump(part)
                val next = if (part > state.partOf(at)) page + 1 else page - 1
                if (next in 0 until at.count) jump((next + 0.5f) / at.count)
            }

            override fun look(part: Float?) {
                state.sought = if (part == null) null else chapter()?.let { it to part / it.here }
            }

            override fun missing(part: Float) = chapter()?.awaitedAt(part)?.let { "Page ${it + 1} is coming" }
            override fun DrawScope.small(part: Float) {
                chapter()?.let { drawSmall(state, it, part / it.here, pictures) }
            }

            override val roll = {
                stage.bars = false
                stage.hasRolled = false
                state.roll(ROLL_SPEEDS[now.rollSpeed])
            }

            override fun tryRoll() = state.tryRoll(ROLL_SPEEDS[now.rollSpeed])
        }
    }
    SideEffect { stage.below = mine }

    StripView(
        state, pictures, stage.night, Modifier.fillMaxSize(), ahead = { reader.ahead },
        zone = { at, size -> zoneAt(at, size, Shape.STRIP, now.tapToMove && !stage.bars) },
        waits = { !stage.bars && !state.isRolling },
        onTap = { zone ->
            if (state.isRolling) {
                state.stop()
                stage.bars = true
                stage.hasRolled = true
            } else if (zone != null) step(if (zone) 0.8f else -0.8f) else stage.toggle()
        },
        onZoom = { stage.bars = false },
        onMoved = stage::readsOn,
        onPulledFar = { velocity -> goOnFrom(reader.open.lastOrNull(), velocity) },
        voice = voiceOf(reader, stage),
    ) { part ->
        when (part) {
            is Part.OfPage -> PagePanel(around, stage, part.page, pictures)
            is Part.Divider -> ChapterDivider(reader.rows.firstOrNull { it.chapter.id == part.next.chapter.id }?.chapter ?: part.next.chapter, stage.night)
            is Part.End -> EndPanel(around, stage, part.chapter, stage.night, isPulledFar = state.isPulledFar, mayPull = !prefs.flow, isAlone = false) { goOnFrom(part.chapter) }
            is Part.Arriving -> {
                // Whoever waits for a page sees nothing else, as in a book. It stays that high when they go back from it, or it would jump under the finger.
                var isAll by remember { mutableStateOf(false) }
                val awaited = state.awaited
                if (awaited != null) isAll = true
                ArrivingPanel(around, part.chapter, stage.night, awaited, if (isAll) with(density) { state.view.height.toDp() } else 320.dp)
            }
        }
    }
}

internal fun percent(part: Float) = "${Math.round(part * 100)}%"

/** The page at [part] of a chapter, counted from 0, if it isn't here yet. */
private fun LoadedChapter.awaitedAt(part: Float): Int? = (part * count).toInt().coerceAtMost(count - 1).takeIf { isArriving && part > here && it >= pages.size }

/** Everything of the open chapters, from top to bottom. [flow] is without an end between them. */
private fun partsOf(open: List<LoadedChapter>, flow: Boolean): List<Part> = buildList {
    open.forEachIndexed { i, chapter ->
        chapter.pages.forEach { add(Part.OfPage(it)) }
        val next = open.getOrNull(i + 1)
        add(if (chapter.isArriving) Part.Arriving(chapter) else if (next != null && flow) Part.Divider(next) else Part.End(chapter))
    }
}
