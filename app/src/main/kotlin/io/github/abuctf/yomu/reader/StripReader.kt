package io.github.abuctf.yomu.reader

import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Prefs
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.downloads.download
import kotlin.math.abs
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import yomu.comic.Place
import yomu.comic.Shape

/** How far a strip moves by itself in a second, in dp. */
internal val ROLL_SPEEDS = listOf(30f, 60f, 90f, 120f, 150f)

/** So long it goes on by itself while nobody touches the phone. */
private const val ROLLS_ALONE = 20 * 60_000L

/** So many seconds after the end of a chapter it goes on into the next one by itself. Long enough to see what comes, and to stop it. */
private const val COUNTS = 5

/** So many screens before somebody gets to the end of what is open, the next chapter is opened, and above them the one before. */
private const val NEAR = 3.0

/** What is so many screens above or below them goes. That is further than [NEAR], or it would come and go all the time. */
private const val FAR_ABOVE = 6.0
private const val FAR_BELOW = 7.0

/** What is open, and what has to be done about it. The first five only say that it is time to look again. With [mayArrive] a chapter that is on its way comes too. */
private data class Seams(
    val open: List<LoadedChapter>, val rows: List<ChapterRow>, val ahead: LoadedChapter?, val opened: Int, val hasCome: Boolean, val mayArrive: Boolean,
    val stay: List<LoadedChapter>, val isNearEnd: Boolean, val isNearStart: Boolean, val goesUp: Boolean, val isOld: Boolean,
)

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
    fun show() = state.show(partsOf(reader.open, now.flow, state.endsInView()))
    // Only a chapter that is all here has an end to pull at.
    SideEffect { state.mayPull = !prefs.flow && reader.open.lastOrNull()?.let { !it.isArriving && reader.next(it) != null } == true }

    val order = reader.order
    LaunchedEffect(order) {
        val at = order.chapter ?: return@LaunchedEffect
        show()
        state.goTo(at, order.place)
        reader.hasGone()
        reader.want(at, order.place.page)
    }
    LaunchedEffect(reader.open, reader.open.map { it.pages }, reader.open.lastOrNull()?.isArriving, prefs.flow) {
        // One can have come above the others. If none of them is in here, the order puts them there.
        if (state.parts.none { it is Part.OfPage && it.page.chapter in reader.open }) return@LaunchedEffect
        // The page that somebody waits for doesn't come in black. What says that it is coming stays until its picture is there, as the last chapter does until the next one is.
        withTimeoutOrNull(250) { pictures.ready(state.awaitedTiles()) }
        show()
    }
    // With this setting there is nothing between two chapters. One that is still on its way comes with its first page.
    LaunchedEffect(reader.ahead, reader.ahead?.pages?.isNotEmpty(), prefs.flow) { if (prefs.flow) reader.goOn() }
    // Without it the next chapter comes with a pull again, unless somebody is about to read it.
    LaunchedEffect(prefs.flow) {
        if (prefs.flow) return@LaunchedEffect
        val open = reader.open
        val at = open.indexOf(state.chapterInView())
        val far = open.indices.firstOrNull { at in 0..<it && (state.screensTo(open[it]) ?: 0.0) > 2 } ?: return@LaunchedEffect
        reader.keep(open.take(far), isNear = true)
    }
    DisposableEffect(state) {
        val mine: suspend (LoadedChapter, Place) -> Unit = { chapter, place -> pictures.ready(state.tilesOf(chapter, place, screens = 1.0)) }
        reader.getReady = mine
        val glides = { state.isGliding }
        reader.glides = glides
        onDispose {
            if (reader.getReady === mine) reader.getReady = null
            if (reader.glides === glides) reader.glides = { false }
        }
    }

    LaunchedEffect(state) {
        var hasWaited = false
        var view = state.view
        var layout = state.layout
        var moved = state.moved
        snapshotFlow { Triple(state.place()?.let { (at, place) -> Triple(at, place, state.progress(at)) }, state.chapterInView()?.let(state::hasSeenEnd), state.isShortOfPlace) }.collect { (here, seen, isShort) ->
            val (at, place, part) = here ?: return@collect
            if (state.view.height == 0) return@collect
            if (isShort) {
                hasWaited = true
                return@collect
            }
            val way = state.screensInto(at)
            // Pages that come in further up make the way there longer, and nobody has moved because of that. They can have moved as well since then, and only that counts.
            if (at === reader.current) {
                if (state.view != view || hasWaited) reader.turned(way) else if (state.layout !== layout) reader.turned(way - (state.moved - moved))
            }
            view = state.view
            layout = state.layout
            moved = state.moved
            // Whoever has jumped to a page that wasn't here yet lands there only now.
            if (hasWaited && reader.wayBack != null) reader.landed(way)
            hasWaited = false
            // They have moved to pages that were passed over, or to one that has only begun.
            if (at.pages.getOrNull(place.page)?.run { isLate || isPart } == true) reader.want(at, place.page)
            reader.isAt(at, place, part, hasSeenEnd = seen == true, way = way)
            if (!now.flow && way >= NEAR) reader.dropBefore(at)
        }
    }

    // While it moves by itself, the place is still above the page that it waits for, and nobody else would ask for that one.
    LaunchedEffect(state) { snapshotFlow { state.heldBy }.collect { if (it != null) reader.want(it.chapter, it.index) } }

    // The downloader says when there is something to read of the next chapter. Whoever only has files needs none.
    val mayArrive = prefs.flow || state.isAtRollEnd
    val coming = if (mayArrive) reader.open.lastOrNull()?.let(reader::next)?.chapter?.takeIf { it.state == State.AWAY && it.download != null } else null
    val hasCome by remember(coming?.id) { if (coming == null) flowOf(false) else around.graph.downloads.progress(coming).map { it?.isWorthALook == true }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)

    /** The open chapters that somebody can still come to soon. One whose files were removed goes as soon as it is out of sight, and with it whatever is beyond it. */
    fun staying(open: List<LoadedChapter>, at: Int): List<LoadedChapter> {
        fun to(i: Int) = state.screensTo(open[i]) ?: 0.0
        val first = (1..at).lastOrNull { to(it) < -FAR_ABOVE || to(it) < 0 && reader.isRemoved(open[it - 1]) } ?: 0
        val end = (at + 1..open.lastIndex).firstOrNull { it > at + 1 && to(it) > FAR_BELOW || to(it) > 1 && reader.isRemoved(open[it]) } ?: open.size
        return open.subList(first, end)
    }

    // Chapters come below and above before somebody gets there, and go once they are far away. Nothing on the screen moves because of it.
    LaunchedEffect(state) {
        snapshotFlow {
            val open = reader.open
            val at = open.indexOf(state.chapterInView())
            // What isn't in the strip yet comes first. And whoever waits for their page isn't anywhere yet.
            if (at < 0 || state.isShortOfPlace || open.any { state.screensTo(it) == null }) return@snapshotFlow null
            val (last, isLast) = open.last() to (at == open.lastIndex)
            val inView = state.endsInView()
            Seams(
                open, reader.rows, reader.ahead, reader.opened, hasCome, now.flow || state.isAtRollEnd, staying(open, at),
                isNearEnd = isLast && state.progress(last) >= 0.8 || (now.flow || isLast) && state.screensLeft(last) <= NEAR,
                isNearStart = now.flow && state.screensTo(open.first())!! >= -NEAR,
                goesUp = !state.forward,
                // It stayed what it was for as long as somebody saw it.
                isOld = open.size > 1 && state.parts.any { (if (now.flow) it is Part.End && it.chapter !== last else it is Part.Divider) && it !in inView },
            )
        }.collect { seams ->
            if (seams == null) return@collect
            reader.keep(seams.stay)
            if (seams.isNearEnd) reader.prepareNext(seams.mayArrive)
            if (seams.isNearStart) reader.prepareBefore(seams.goesUp)
            if (seams.isOld) show()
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

    /** It has moved by itself to the end. Once there is something to read in the next chapter, it counts and goes on, and in one endless strip there is nothing to count. False if it ends here. */
    suspend fun goesOn(): Boolean {
        val last = reader.open.lastOrNull()?.takeIf { !it.isArriving } ?: return false
        val news = if (reader.next(last)?.chapter?.state == State.AWAY) around.graph.downloads.status.map {} else flowOf(Unit)
        try {
            stage.goesOnIn = 0
            if (!combine(snapshotFlow { reader.opened to reader.comesAfter(last) }, news) { _, _ -> reader.comesAfter(last) }.filterNotNull().first()) return false
            if (now.flow) {
                snapshotFlow { state.isAtEnd }.first { !it }
                return true
            }
            for (left in COUNTS downTo 1) {
                stage.goesOnIn = left
                delay(1000)
            }
        } finally {
            stage.goesOnIn = null
        }
        return goOnFrom(last)
    }
    SideEffect { state.onRollEnd = { goesOn() } }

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

    SideEffect {
        state.onTouch = {
            val stroke = reader.touched(placeNow());
            { state.chapterInView()?.let { reader.raced(state.screensInto(it), stroke) } }
        }
    }

    fun jump(part: Float) {
        // A page can have come while its picture is still being made, see above. The strip has to reckon with it as well.
        show()
        val at = state.chapterInView() ?: return
        val hasWaited = state.isShortOfPlace
        val from = placeNow()
        val before = state.screensInto(at)
        val awaited = at.awaitedAt(part)
        if (awaited != null) {
            state.goTo(at, Place(awaited, 0.0), isTop = true)
            reader.want(at, awaited)
        } else {
            state.goTo(at, part / at.here)
        }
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
            if (touched == null) return@collectLatest
            reader.runsAlone()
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

            private val start = {
                stage.bars = false
                stage.hasRolled = false
                state.roll(ROLL_SPEEDS[now.rollSpeed])
            }
            private val isThrough by derivedStateOf { state.isAtEnd && reader.open.lastOrNull()?.let(reader::comesAfter) == false }
            override val roll get() = start.takeIf { !isThrough }

            override fun tryRoll() = state.tryRoll(ROLL_SPEEDS[now.rollSpeed])
            override fun picked(stops: Boolean): Picked? {
                if (stops && state.isRolling) state.stop()
                return state.picked()
            }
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
        onHold = stage::pick,
        voice = voiceOf(around, stage),
    ) { part ->
        when (part) {
            is Part.OfPage -> {
                // The same as below, for a page that others were loaded before.
                var isAll by remember { mutableStateOf(false) }
                val awaited = state.awaited?.takeIf { part.page.isLate && it in part.page.index..part.page.lateOnes().last().index }
                if (awaited != null) isAll = true
                if (isAll && part.page.isLate) ArrivingPanel(around, part.page.chapter, stage.night, awaited ?: state.awaited ?: part.page.index, with(density) { state.view.height.toDp() })
                else if (part.page.isPart) RestOfPage(around, part.page, stage.night, with(density) { state.restOf(part).toDp() })
                else PagePanel(around, stage, part.page, pictures)
            }
            is Part.Divider -> ChapterDivider(reader.rows.firstOrNull { it.chapter.id == part.next.chapter.id }?.chapter ?: part.next.chapter, stage.night)
            is Part.End -> EndPanel(around, stage, part.chapter, stage.night, isPulledFar = state.isPulledFar, mayPull = !prefs.flow && part.chapter === reader.open.lastOrNull(), isAlone = false) { goOnFrom(part.chapter) }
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
private fun LoadedChapter.awaitedAt(part: Float): Int? = (part * count).toInt().coerceAtMost(count - 1).takeIf { isComing(it) && (part > here || it < pages.size) }

/** Everything of the open chapters, from top to bottom. [flow] is without an end between them. What [stays] between two of them is on the screen, and doesn't turn into something else there. */
internal fun partsOf(open: List<LoadedChapter>, flow: Boolean, stays: List<Part> = emptyList()): List<Part> = buildList {
    open.forEachIndexed { i, chapter ->
        chapter.pages.forEach { add(Part.OfPage(it)) }
        val next = open.getOrNull(i + 1)
        add(
            if (chapter.isArriving) Part.Arriving(chapter)
            else if (next == null) Part.End(chapter)
            else stays.firstOrNull { it is Part.End && it.chapter === chapter || it is Part.Divider && it.next === next } ?: if (flow) Part.Divider(next) else Part.End(chapter),
        )
    }
}
