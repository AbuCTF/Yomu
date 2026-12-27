package io.github.abuctf.yomu.reader

import androidx.compose.animation.core.spring
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.data.Prefs
import io.github.abuctf.yomu.look.night
import io.github.abuctf.yomu.look.page
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import yomu.comic.Place
import yomu.comic.Shape

/** The comic page by page, or two at a time. */
@Composable
internal fun BookReader(around: Around, stage: Stage, keys: Keys, prefs: Prefs, pictures: Pictures, chapter: LoadedChapter) {
    val reader = around.reader
    val wanted = prefs.twoPages && fitsTwoPages()
    var two by remember(chapter) { mutableStateOf(wanted) }
    // The page to stay at when the phone turns. One past the last is the panel after it, and in a chapter that is on its way also a page that isn't here yet.
    val stay = remember(chapter) { mutableStateOf<Int?>(null) }
    LaunchedEffect(wanted) {
        if (two != wanted) {
            reader.stayHere(stay.value)
            two = wanted
        }
    }
    // For each chapter its own pager, or the last page of this one could count for the next.
    key(chapter, two) { Book(around, stage, keys, prefs, pictures, chapter, two, stay) }
}

@Composable
private fun Book(around: Around, stage: Stage, keys: Keys, prefs: Prefs, pictures: Pictures, chapter: LoadedChapter, two: Boolean, stay: MutableState<Int?>) {
    val reader = around.reader
    val scope = rememberCoroutineScope()
    val decay = splineBasedDecay<Float>(LocalDensity.current)
    val zooms = remember { Zooms(scope, decay) }
    val now by rememberUpdatedState(prefs)
    val order = reader.order
    val rightToLeft = reader.series?.rightToLeft == true
    val spreads by remember { derivedStateOf { spreadsOf(chapter.pages, two, chapter.count) } }
    // The first page of the next chapter lies behind the end of this one already.
    val after by remember { derivedStateOf { reader.ahead?.takeIf { !chapter.isArriving && reader.next(chapter)?.chapter?.id == it.chapter.id }?.let { spreadsOf(it.pages, two, it.count).firstOrNull() } } }

    // After the last page comes a place for what follows, unless the half beside that page is still free for it.
    fun lastPlace() = if (spreads.lastOrNull()?.hasRoom == true) spreads.size - 1 else spreads.size
    fun placeOf(page: Int) = if (page >= chapter.pages.size) lastPlace() else spreads.indexOfLast { it.first <= page }.coerceAtLeast(0)
    val pager = rememberPagerState(initialPage = placeOf(order.place.page)) { lastPlace() + if (after == null) 1 else 2 }
    fun missing(page: Int) = page.takeIf(chapter::isComing)
    // The page somebody comes back to, as long as it isn't here. It ends when they turn a page themselves.
    var awaited by remember { mutableStateOf(missing(order.place.page)) }

    // While a tap or a key turns the page, the pager takes no touch, or the next tap would be lost on it.
    var turns by remember { mutableIntStateOf(0) }
    var turning by remember { mutableStateOf<Job?>(null) }
    var aim by remember { mutableIntStateOf(0) }

    /** On from the panel at the end of the chapter. */
    fun goOn() {
        val next = reader.next(chapter)?.chapter?.takeIf { !chapter.isArriving } ?: return
        // Tapped once more, because it takes a while.
        if (reader.nowOpening?.chapter?.id == next.id) return
        reader.leavesFromEnd(turned = 1)
        stage.readsOn()
        reader.read(next.id)
    }

    fun turn(forward: Boolean, screens: Float = 0.8f, isHeld: Boolean = false) {
        awaited = null
        stage.readsOn()
        val from = if (turning?.isActive == true) aim else pager.currentPage
        if (turning?.isActive != true && spreads.getOrNull(from)?.let { zooms[it].step(if (forward) screens else -screens) } == true) return
        val to = from + if (forward) 1 else -1
        if (to < 0 || isHeld && to > lastPlace()) return
        if (to >= pager.pageCount) return goOn()
        if (!forward) spreads.getOrNull(to)?.let { zooms[it].goToFoot() }
        turning?.cancel()
        aim = to
        turning = scope.launch {
            turns++
            try {
                // Only the last one of several is to be seen.
                if (pager.currentPage != from || pager.currentPageOffsetFraction != 0f) pager.scrollToPage(from)
                pager.animateScrollToPage(to, animationSpec = spring(stiffness = 500f, visibilityThreshold = 1f))
            } finally {
                turns--
            }
        }
    }

    // A strip can leave more than one of them open, and a book has only this one and the one behind its end.
    LaunchedEffect(chapter) { reader.keep(listOf(chapter), isNear = true) }
    LaunchedEffect(order) {
        reader.hasGone()
        val page = order.place.page
        awaited = missing(page)
        pager.scrollToPage(placeOf(page))
    }
    LaunchedEffect(awaited) {
        val page = awaited ?: return@LaunchedEffect
        reader.want(chapter, page)
        snapshotFlow { chapter.pages to chapter.isArriving }.collect {
            pager.scrollToPage(placeOf(page))
            awaited = missing(page)
        }
    }
    LaunchedEffect(pager) { snapshotFlow { awaited }.collect { if (it != null) stay.value = it } }
    LaunchedEffect(pager) {
        pager.interactionSource.interactions.collect {
            if (it !is DragInteraction.Start) return@collect
            awaited = null
            stage.readsOn()
        }
    }
    LaunchedEffect(chapter) {
        var reading: Int? = null
        // A page can also change under the reader: the announcement turns into the page itself.
        snapshotFlow { Triple(pager.settledPage, spreads, chapter.isArriving).takeIf { awaited == null } }.collect { now ->
            val (at, all, isArriving) = now ?: return@collect
            if (at >= all.size) stay.value = chapter.pages.size
            // The place after the last page that is here belongs to one that isn't.
            if (isArriving && at >= all.size) return@collect
            if (at > all.size) return@collect goOn()
            // One that came late was wide enough for two, so the pages after it lie beside others now. Whoever reads one of those stays with it.
            val lost = reading?.takeIf { page -> at < all.size && all.none { it.first == page } }
            if (lost != null) {
                reading = null
                pager.scrollToPage(placeOf(lost))
            }
            val spread = all.getOrNull(if (lost != null) placeOf(lost) else at.coerceAtMost(all.size - 1)) ?: return@collect
            reading = spread.first
            // The second of two pages stays the one to come back to, for as long as both are on the screen.
            if (at < all.size && stay.value !in spread.first..spread.last) stay.value = spread.first
            val last = all.last().last
            spread.pages.firstOrNull { it.isLate || it.isPart }?.let { reader.want(chapter, it.index) }
            reader.isAt(chapter, Place(spread.first, 0.0), if (last <= 0) 1.0 else spread.last.toDouble() / last, hasSeenEnd = at >= all.size - 1 && !isArriving, way = spread.first.toDouble())
            reader.save()
            if (last - spread.last <= 3 || spread.last >= 0.8 * last) reader.prepareNext()
        }
    }
    // The first page of a chapter is on the screen as soon as the chapter is.
    DisposableEffect(pager) {
        val mine: suspend (LoadedChapter, Place) -> Unit = { next, place -> spreadsOf(next.pages, two, next.count).lastOrNull { it.first <= place.page }?.let { pictures.ready(firstTiles(it, pager.layoutInfo.viewportSize)) } }
        reader.getReady = mine
        onDispose { if (reader.getReady === mine) reader.getReady = null }
    }

    var lastHeld by remember { mutableStateOf(0L) }
    MoveWithKeys(keys, chapter) { press ->
        when (press.move) {
            Move.CHAPTER -> (if (press.forward) reader.next() else reader.previous())?.let { reader.read(it.chapter.id) }
            Move.EDGE -> stage.below?.seek(if (press.forward) 1f else 0f)
            else -> {
                // A key that is held turns four pages in a second.
                if (press.isHeld && press.at - lastHeld < 250) return@MoveWithKeys true
                lastHeld = press.at
                turn(if (press.move == Move.SIDE) press.forward != rightToLeft else press.forward, if (press.move == Move.LITTLE) 0.25f else 0.8f, press.isHeld)
            }
        }
        true
    }

    val mine = remember(pager) {
        object : Below {
            private var sought by mutableStateOf<Float?>(null)
            private fun last() = chapter.count - 1
            private fun spreadNow() = spreads.getOrNull(pager.currentPage) ?: spreads.lastOrNull()?.takeIf { !chapter.isArriving }
            private fun pageAt(part: Float) = Math.round(part * last())
            private fun spreadAt(part: Float) = pageAt(part).takeIf { it < chapter.pages.size }?.let { spreads.getOrNull(placeOf(it)) }
            val soughtNow get() = sought?.let(::spreadAt)
            override val where: Where
                get() {
                    val spread = spreadNow()
                    val page = spread?.last ?: chapter.pages.size.coerceAtMost(last())
                    return Where(if (last() <= 0) 1f else page / last().toFloat(), spread?.lowWords() ?: "page ${page + 1} of ${chapter.count}")
                }

            override fun words(part: Float) = spreadAt(part)?.lowWords() ?: "page ${pageAt(part) + 1} of ${chapter.count}"
            override fun seek(part: Float) {
                val page = pageAt(part)
                val before = spreadNow()
                val from = before?.let { WayBack(chapter.chapter.id, Place(it.first, 0.0), where.part, "page ${it.first + 1}") }
                awaited = missing(page)
                turning?.cancel()
                scope.launch { pager.scrollToPage(placeOf(page)) }
                // One that isn't here yet has its place already.
                val to = missing(page) ?: spreads.getOrNull(placeOf(page))?.first ?: return
                // A short way needs no way back, but the end of a chapter that was only looked at isn't read either.
                if (before != null && abs(to - before.first) > 1) reader.landed(to.toDouble(), from)
                else if (to != before?.first && (to == last() || to == spreads.lastOrNull()?.first)) reader.landed(to.toDouble())
            }

            override fun step(part: Float) {
                val now = spreadNow()
                val page = pageAt(part)
                // The first of two pages is on the screen already.
                seek(if (now != null && last() > 0 && page >= now.first && page < now.last) (now.first - 1).coerceAtLeast(0) / last().toFloat() else part)
            }

            override fun look(part: Float?) {
                sought = part
            }

            override fun isWide(part: Float) = spreadAt(part).let { it != null && it.pages.size > 1 && it.size != null }
            override fun missing(part: Float) = missing(pageAt(part))?.let { "Page ${it + 1} is coming" }
            override val places get() = (chapter.count - 2).coerceAtLeast(0)
            override fun picked(stops: Boolean) = spreads.getOrNull(pager.currentPage)?.pieces?.firstNotNullOfOrNull { zooms[it].picked(it, reader.series?.rightToLeft == true) }
            override fun DrawScope.small(part: Float) {
                spreadAt(part)?.let { drawSmall(it, reader.series?.rightToLeft == true, pictures) }
            }
        }
    }
    SideEffect { stage.below = mine }

    PagesView(
        pager, chapter, spreads, after, zooms, pictures, stage.night, rightToLeft, Modifier.fillMaxSize(), mayDrag = turns == 0, sought = { mine.soughtNow },
        zone = { at, size -> zoneAt(at, size, Shape.PAGES, now.tapToMove && !stage.bars) },
        waits = { !stage.bars },
        onTap = { right -> if (right != null) turn(right != rightToLeft) else stage.toggle() },
        onZoom = { stage.bars = false },
        onMoved = stage::readsOn,
        onHold = stage::pick,
        voice = voiceOf(around, stage),
        panel = { page -> PagePanel(around, stage, page, pictures, isAlone = true) },
        end = {
            Column(Modifier.fillMaxSize().page().night(stage.night, 0.5f).verticalScroll(rememberScrollState()), Arrangement.Center, Alignment.CenterHorizontally) {
                Box(Modifier.widthIn(max = 600.dp)) {
                    if (chapter.isArriving) ArrivingPanel(around, chapter, night = null, awaited) else EndPanel(around, stage, chapter, night = null, isPulledFar = false, mayPull = false, isAlone = true, onNext = ::goOn)
                }
            }
        },
    )
}

private fun Spread.lowWords() = words().replaceFirstChar { it.lowercase() }
