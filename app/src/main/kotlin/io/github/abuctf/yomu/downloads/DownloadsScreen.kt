package io.github.abuctf.yomu.downloads

import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State as Live
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.background.Beat
import io.github.abuctf.yomu.background.stepMaker
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.DownloadedPage
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.Stored
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.library.Cards
import io.github.abuctf.yomu.library.ChapterCard
import io.github.abuctf.yomu.library.ComicRow
import io.github.abuctf.yomu.library.EDGE
import io.github.abuctf.yomu.library.FreeCard
import io.github.abuctf.yomu.library.HereCard
import io.github.abuctf.yomu.library.Usual
import io.github.abuctf.yomu.library.lineWords
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.library.wide
import io.github.abuctf.yomu.look.BigText
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.look.GoesToTop
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.Lit
import io.github.abuctf.yomu.look.LitBy
import io.github.abuctf.yomu.look.NeedsYouMark
import io.github.abuctf.yomu.look.PlaceLine
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Touch
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.below
import io.github.abuctf.yomu.look.counting
import io.github.abuctf.yomu.look.dims
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.isLying
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.listEnd
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.rememberProgress
import io.github.abuctf.yomu.look.rememberTouch
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.look.upTo
import io.github.abuctf.yomu.search.freeComics
import io.github.abuctf.yomu.search.openOfficial
import io.github.abuctf.yomu.search.picture
import java.io.File
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import yomu.engine.Lane
import yomu.engine.State
import yomu.engine.Status
import yomu.engine.Why
import yomu.source.ChapterKey
import yomu.source.SeriesKey

/** The waiting chapters of one series, or those of them that need somebody for the same reason. */
class Waiting(val chapters: List<Status>) {
    val first = chapters.first()
    val key = first.label.key.run { "$source\n$series" }
    val trouble: Why? = first.why?.takeIf { it.needsYou }

    /** "Chapters 59 to 77", or how many if they have no numbers. [total] is how many the series has. */
    fun words(total: Int = 0): String {
        val numbers = chapters.mapNotNull { it.label.number }
        return when {
            chapters.size == 1 -> first.words()
            chapters.size == total -> "All ${countWords(total, "chapter")}"
            numbers.size == chapters.size && isOneRun(numbers) -> "Chapters ${numbers.first()} to ${numbers.last()}"
            else -> countWords(chapters.size, "chapter")
        }
    }

    private fun isOneRun(numbers: List<String>): Boolean = numbers.zipWithNext { a, b -> (b.toBigDecimalOrNull() ?: return false) - (a.toBigDecimalOrNull() ?: return false) }.all { it.signum() > 0 && it <= java.math.BigDecimal.ONE }
}

internal fun Status.words() = label.number?.let { "Chapter $it" } ?: label.chapterTitle.ifEmpty { "Chapter" }

/** The queue as someone reads it: what runs now, then a line for each series, and what is stuck at its end. */
class Queue(all: Collection<Status>, first: Status? = null) {
    private val waiting = all.filter { it.state == State.WANTED || it.toFix > 0 }.sortedWith(compareBy({ it.lane }, { it.place }))
    val now: Status? = first?.takeIf { it.why?.needsYou != true } ?: waiting.firstOrNull { it.active } ?: waiting.firstOrNull { it.why?.needsYou != true }
    private val rest = waiting.filter { it !== now }
    val next: List<Waiting> = rest.filter { it.why?.needsYou != true }.groupBy { it.label.source to it.label.series }.values.map(::Waiting)
    val stuck: List<Waiting> = rest.filter { it.why?.needsYou == true }.groupBy { Triple(it.label.source, it.label.series, it.why) }.values.map(::Waiting)
    val isEmpty get() = waiting.isEmpty()

    /** All of it that comes without anybody's help, one after the other. */
    val coming: List<Status> = waiting.filter { it.why?.needsYou != true }
}

/** What is shown at one moment, and all that has to be counted for it. With many hundred chapters in the line that is no work for the thread that draws. */
private class Now(val calm: Calm) {
    val queue = Queue(calm.all.values, calm.now)

    /** One chapter for each reason that a source has. One that only stands behind another has no reason of its own. */
    val held = queue.coming.filter { it.why != null }.distinctBy { it.why to it.label.source }
    val here = calm.all.values.mapNotNullTo(HashSet()) { status -> status.label.key.takeIf { status.isHere } }
}

private val Status.isHere get() = state == State.READY && toFix == 0

/** One chapter that is still to come, with what the library knows of it. [bytes] is a guess unless it [isKnown], and 0 if nobody can guess. */
private class Coming(val status: Status, val chapter: ChapterRow, val comic: SeriesRow, val bytes: Long, val isKnown: Boolean) {
    val id = idOf(status)

    /** Bytes that still have to come. */
    fun left(): Long = status.bytesLeft() ?: bytes
}

private fun idOf(status: Status) = status.label.key.run { "n $source\n$series\n$chapter" }

@Composable
fun DownloadsScreen(
    graph: Graph, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit, onDiscover: () -> Unit, onComic: (SeriesKey) -> Unit, onServer: (String?) -> Unit, onStorage: () -> Unit,
    onSettings: () -> Unit, onKeepGoing: () -> Unit, onNight: () -> Unit, onNotice: (Notice) -> Unit,
) {
    val has by graph.hasDownloads.collectAsStateWithLifecycle(null)
    val shelf by graph.known.comics.collectAsStateWithLifecycle()
    val stored by remember { graph.library.stored }.collectAsStateWithLifecycle(null)
    val (comics, here) = (shelf ?: return Box(Modifier.fillMaxSize().page())) to (stored ?: return Box(Modifier.fillMaxSize().page()))
    when (has) {
        null -> Box(Modifier.fillMaxSize().page())
        // The downloader isn't even made as long as nobody needs it.
        false -> Frame(onSettings, comics.lastRead()) { side -> nothingYet(graph, side, onDiscover, onComic) }
        true -> Filled(graph, comics, here, onSeries, onRead, onDiscover, onComic, onServer, onStorage, onSettings, onKeepGoing, onNight, onNotice)
    }
}

/** Without anything on its way, the screen has the light of the comic that was read last. */
private fun List<SeriesRow>.lastRead(): ComicLight = maxByOrNull { maxOf(it.series.openedAt, it.series.addedAt) }?.series?.light ?: ComicLight.PEPPER_AND_CARROT

/** The name of the screen with its buttons, and all else below it. On a tablet that stands in the middle, [side] away from the edges. */
@Composable
private fun Frame(onSettings: () -> Unit, light: ComicLight?, list: LazyListState = rememberLazyListState(), paused: Boolean? = null, onPause: () -> Unit = {}, modifier: Modifier = Modifier, content: LazyListScope.(side: Dp) -> Unit) {
    LitBy(light)
    val safe = safeArea()
    val direction = LocalLayoutDirection.current
    GoesToTop(list)
    BoxWithConstraints(modifier.fillMaxSize().page().semantics { paneTitle = "Downloads" }.padding(start = safe.calculateStartPadding(direction), end = safe.calculateEndPadding(direction))) {
        val side = maxOf(EDGE, (maxWidth - 640.dp) / 2)
        Column(Modifier.fillMaxSize().padding(top = safe.calculateTopPadding() + 8.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = side), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Heading("Downloads", modifier = Modifier.weight(1f), lines = 1)
                if (paused != null) RoundButton(if (paused) Icons.play else Icons.pause, if (paused) "Go on" else "Pause", onClick = onPause)
                RoundButton(Icons.gear, "Settings", onClick = onSettings)
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().edges(list, top = true), list, PaddingValues(bottom = listEnd())) { content(side) }
        }
    }
}

@Composable
private fun Filled(
    graph: Graph, shelf: List<SeriesRow>, stored: List<Stored>, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit, onDiscover: () -> Unit, onComic: (SeriesKey) -> Unit, onServer: (String?) -> Unit,
    onStorage: () -> Unit, onSettings: () -> Unit, onKeepGoing: () -> Unit, onNight: () -> Unit, onNotice: (Notice) -> Unit,
) {
    val downloads = graph.downloads
    LaunchedEffect(downloads) {
        downloads.start()
        downloads.showTruth()
    }
    // Nobody can read more than four changes in a second.
    val shown = remember(downloads) {
        downloads.calmStatus.filterNotNull().transform {
            emit(Now(it))
            delay(250)
        }.flowOn(Dispatchers.Default)
    }.collectAsStateWithLifecycle(remember(downloads) { downloads.calmStatus.value?.let(::Now) })
    // Before it has started, the downloader knows of nothing, and that isn't the same as nothing to do.
    val current = shown.value ?: return Box(Modifier.fillMaxSize().page())
    val (calm, queue) = current.calm to current.queue
    val paused by downloads.engine.paused.collectAsStateWithLifecycle()
    val reach by downloads.reach.collectAsStateWithLifecycle()
    val origins by remember { downloads.origins }.collectAsStateWithLifecycle(emptyList())
    val leaving by downloads.leaving.collectAsStateWithLifecycle()
    val beat = graph.background.beat
    val stop by beat.stopped.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    val touch = rememberTouch()
    val moving = remember(list, touch) { Moving(list, graph.scope, touch) }
    val finger = remember { Finger() }
    val now = handedOver(shown, queue.now, moving, finger)
    // Once all of it is here, nobody needs to know any more what held it up.
    LaunchedEffect(queue.isEmpty) { if (queue.isEmpty) beat.stopped.value = null }
    // The hand feels it when the last one has come while somebody looks. What was stopped or taken out isn't here.
    var last by remember { mutableStateOf(queue.now?.label?.key) }
    LaunchedEffect(queue.now?.label?.key) {
        if (queue.isEmpty && calm.all[last]?.state == State.READY) touch.done()
        last = queue.now?.label?.key
    }

    val byKey = remember(origins, shelf) { shelf.associateBy { it.series.id }.let { rows -> origins.associate { SeriesKey(it.source, it.series) to (it to rows[it.seriesId]) } } }
    fun of(status: Status) = byKey[SeriesKey(status.label.source, status.label.series)]
    fun nameOf(status: Status) = graph.routeTo(status.label.source, of(status)?.first?.sourceName ?: "The source").name
    val chapters = chaptersOf(graph, remember(queue, now, byKey) { (queue.coming + listOfNotNull(now)).mapNotNullTo(HashSet()) { of(it)?.second?.series?.id } })
    fun lineOf(one: Status): Coming? {
        val comic = of(one)?.second ?: return null
        val row = chapters.rows[one.label.key] ?: return null
        return Coming(one, row, comic, row.chapter.bytes.takeIf { it > 0 } ?: chapters.usual[comic.series.id]?.of(row.chapter) ?: 0, row.chapter.bytes > 0)
    }
    val lines = remember(queue, chapters, byKey) { queue.coming.mapNotNull(::lineOf) }

    val latest by rememberUpdatedState(lines)
    // The hand's order stays until the downloader has the same, or a row would jump back for a moment.
    fun settle(ids: List<String>) = graph.scope.launch {
        downloads.engine.first(ids.mapNotNull { id -> latest.firstOrNull { it.id == id }?.status?.label?.key })
        withTimeoutOrNull(2000) { snapshotFlow { latest.map { it.id } }.first { now -> now.filter { it in ids } == ids.filter { it in now } } }
        if (moving.held == null) moving.order = null
    }
    moving.onDrop = ::settle
    val density = LocalDensity.current
    LaunchedEffect(moving, density) { moving.follow(density) }

    val gone = stored.filter { it.id !in leaving }
    val ready = shelf.filter { it.ready > 0 }.sortedWith(compareBy<SeriesRow> { it.aim == Aim.DROPPED }.thenByDescending { maxOf(it.series.openedAt, it.series.addedAt) })
    val why = now?.why?.takeIf { !now.active && !paused && it != Why.PAUSED }
    val free by produceState<Long?>(null, gone.size, why) { value = withContext(Dispatchers.IO) { downloads.free() } }
    val isMixed = remember(current, reach, byKey) { current.held.mapNotNullTo(HashSet()) { graph.trouble(it, nameOf(it), reach = reach)?.title }.size > 1 }
    val load = if (now == null || why == null) null else {
        // One that has all its pages has nothing left, and that is known as well.
        val left = if (lines.any { it.status.bytesLeft() == null && it.bytes == 0L }) 0L else lines.sumOf { it.left() }
        val largest = queue.coming.maxOfOrNull { if (it.inMegabytes) it.total * 1_000_000L else 0 } ?: 0
        // What somebody has just removed is still there for as long as they can take that back.
        val room = free?.let { it + stored.sumOf { one -> if (one.id in leaving) one.bytes else 0 } }
        val count = if (graph.routeTo(now.label.source, "").isHome) queue.coming.count { it.label.source == now.label.source } else queue.coming.size
        Load(count, left, now.pageWords().takeIf { now.done > 0 }, if (left == 0L || room == null) 0 else downloads.missing(left, largest, room))
    }
    val trouble = if (now == null || load == null) null else graph.trouble(now, nameOf(now), load, reach)
    // A break of a few seconds is nothing that a whole screen has to speak of, and it names a cause only if that is the cause for all of them.
    val isLong = why == Why.DISK_FULL || now?.until.let { until -> until == null || until > System.currentTimeMillis() + 60_000 }
    val isCurrent = now != null && now.label.key == calm.now?.label?.key && now.active && !paused
    val next = when {
        now == null && queue.isEmpty -> Top.Done
        now == null -> Top.NeedsYou(queue.stuck.sumOf { it.chapters.size })
        trouble != null && isLong && !isMixed -> Top.Waits(now, trouble, load?.missing.takeIf { why == Why.DISK_FULL })
        stop != null && !paused -> Top.Stopped(stop!!)
        else -> Top.Arrives(now, lineOf(now), if (paused) null else trouble?.line ?: calm.going.words.takeIf { isCurrent }, calm.left.takeIf { isCurrent && calm.going == Stand.GOING }, nameOf(now))
    }
    val top = steady(next, list, finger)
    val isCalm = top is Top.Arrives
    val atTop = (top as? Top.Arrives)?.status?.label?.key
    val rest = remember(lines, atTop) { if (atTop == null) lines else lines.filter { it.status.label.key != atTop } }
    // What somebody reads or is about to read comes first, whatever the hand says.
    val (movable, first) = remember(rest) { rest.partition { it.status.lane == Lane.BULK } }

    Spoken(
        shown, stuck = queue.stuck.firstOrNull()?.let { "${it.words(of(it.first)?.second?.total ?: 0)} ${if (it.chapters.size == 1) "needs" else "need"} you. ${graph.trouble(it.first, nameOf(it.first))?.line.orEmpty()}" },
        trouble = (next as? Top.Waits)?.trouble?.title,
    )
    Frame(onSettings, (now ?: queue.stuck.firstOrNull()?.first)?.let { of(it)?.second?.series?.light } ?: shelf.lastRead(), list, paused.takeIf { isCalm }, onPause = { graph.scope.launch { downloads.pause(!paused) } }, Modifier.pointerInput(finger) { finger.follow(this) }) { side ->
        val edges = Modifier.padding(horizontal = side)
        if (top is Top.Done) return@Frame if (gone.isEmpty()) nothingYet(graph, side, onDiscover, onComic) else allHere(graph, side, gone, shelf, origins, free, onSeries)
        item(key = "top") {
            // The name, the pages and the line belong together, so they change together.
            AnimatedContent(top, edges.fillMaxWidth(), { fadeIn(tween(130, delayMillis = 70)) togetherWith fadeOut(tween(70)) }, label = "top", contentKey = { it.key }) { one ->
                when (one) {
                    is Top.Arrives -> Arriving(graph, one, paused, Modifier.fillMaxWidth(), onSeries, onRead)
                    is Top.NeedsYou -> Says("${countWords(one.count, "chapter")} ${if (one.count == 1) "needs" else "need"} you", "Everything else is here.", Modifier.fillMaxWidth())
                    is Top.Waits -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        // Then all that Yomu has wouldn’t be enough.
                        val areOthers = one.missing != null && gone.sumOf { it.bytes } < one.missing
                        Says(one.trouble.title, if (areOthers) "Other apps fill this phone. ${one.trouble.words}" else one.trouble.words)
                        Box(Modifier.below(20.dp).wide()) {
                            if (one.missing != null) MakeRoom(graph, one.missing, areOthers, gone, onStorage, onNotice) else PushOn(graph, one.now, onServer = onServer, onStorage = onStorage)
                        }
                    }
                    is Top.Stopped -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        val steps = if (stepMaker != null) "Three steps keep it going while you’re away." else "One step helps to keep it going while you’re away."
                        Says(if (one.stop.byUser) "The download was stopped" else "Your phone stopped the download", "It stopped at ${clockWords(one.stop.at)} and is downloading again now. Nothing is lost. $steps")
                        Button(if (stepMaker != null) "Show me the three steps" else "Show me the step", Modifier.padding(top = 20.dp).wide()) {
                            beat.stopped.value = null
                            onKeepGoing()
                        }
                        Button("Carry on while I watch", Modifier.padding(top = 8.dp).wide(), kind = ButtonKind.QUIET) {
                            beat.stopped.value = null
                            onNight()
                        }
                    }
                    Top.Done -> Unit
                }
            }
        }
        if (queue.stuck.isNotEmpty()) {
            if (now != null) item(key = "stuck") { Section("Needs you", countWords(queue.stuck.sumOf { it.chapters.size }, "chapter"), edges) } else item(key = "space") { Box(Modifier.padding(top = 12.dp)) }
            items(queue.stuck, key = { "x ${it.first.label.key}" }) { Stuck(graph, it, of(it.first)?.second ?: return@items, nameOf(it.first), isOnly = now == null && queue.stuck.size == 1, Modifier.animateItem().then(edges).padding(bottom = 8.dp), onSeries, onServer) }
        }
        if (!isCalm && ready.isNotEmpty()) item(key = "ready") {
            Column {
                Section("Read what’s on this phone", null, edges)
                Here(graph, ready, side, onRead)
            }
        }
        if (rest.isNotEmpty()) {
            val isStopped = top is Top.Stopped
            item(key = "next") { Section(if (isCalm) "Next" else if (isStopped) "Downloading again" else "Waiting", leftWords(rest, calm.allLeft.takeIf { !paused && (isCalm || isStopped) }, isCalm || isStopped), edges) }
            val nextUp = rest.firstOrNull { it.status.label.key != now?.label?.key }.takeIf { isStopped }
            val sorted = moving.sorted(movable)
            val ids = sorted.map { it.id }
            fun move(id: String, to: Int) = settle(ids.toMutableList().apply { add(to, removeAt(ids.indexOf(id))) })
            items(first + sorted, key = { it.id }) { one ->
                val at = ids.indexOf(one.id)
                val mayMove = isCalm && ids.size > 1 && at >= 0
                val chapter = one.chapter.chapter
                val actions = listOfNotNull(
                    ("Download it first" to { move(one.id, 0) }).takeIf { mayMove && at > 0 }, ("Move up" to { move(one.id, at - 1) }).takeIf { mayMove && at > 0 }, ("Move down" to { move(one.id, at + 1) }).takeIf { mayMove && at < ids.lastIndex },
                    // One that is saved and only gets a page again would be gone from the phone.
                    ("Don’t download it" to {
                        graph.scope.launch {
                            downloads.remove(listOf(chapter))
                            removeWithUndo(graph, emptyList(), onNotice, stopped = listOf(chapter))
                        }
                        Unit
                    }).takeIf { one.status.state == State.WANTED },
                ).map { (label, act) ->
                    CustomAccessibilityAction(label) {
                        act()
                        true
                    }
                }
                val sourceName = nameOf(one.status)
                // What holds up all of them alike is said once, at the top. While somebody reads further down, that can still be an older reason.
                val isSaid = (top as? Top.Waits)?.trouble?.title.let { it != null && it == trouble?.title }
                val waits = if (one.status.label.key == now?.label?.key && !isSaid || isMixed && one.status.why != null) graph.trouble(one.status, sourceName, reach = reach)?.line.orEmpty() else null
                Next(
                    one, waits, isNextUp = one === nextUp, sourceName, showsComic = one.comic.series.id != now?.let { of(it)?.second?.series?.id },
                    // The held one follows the finger and nothing else.
                    (if (moving.held == one.id) Modifier.zIndex(1f).graphicsLayer { translationY = moving.by } else Modifier.animateItem(placementSpec = spring(0.9f, 700f))).then(edges).padding(bottom = 8.dp).lifted(moving.held == one.id && moving.isDown)
                        .semantics { customActions = actions },
                    grip = if (mayMove) moving.grip(one.id, ids) else null,
                ) { onSeries(one.comic.series.id) }
            }
        }
        item(key = "stop") {
            // The rows of a list have room of their own below them, and the cards of what can be read have none.
            Column(edges.fillMaxWidth().padding(top = if (rest.isEmpty() && (queue.stuck.isEmpty() || !isCalm && ready.isNotEmpty())) 24.dp else 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Button("Stop all", Modifier.wide(), Icons.stop, ButtonKind.QUIET) {
                    graph.scope.launch {
                        val waiting = downloads.stopAll()
                        // A second tap finds nothing left to stop, and would take away the line with "Undo".
                        if (waiting.isNotEmpty()) onNotice(Notice("${countWords(waiting.sumOf { it.second.size }, "download")} stopped", "Undo") { graph.scope.launch { for ((id, some) in waiting) downloads.getBack(id, some) } })
                    }
                }
            }
        }
    }
}

/** What the top of the screen is about, and with that the order of all below. With the same [kind] only its numbers are others, and with the same [key] nothing fades. */
private sealed class Top(val kind: Any, val key: Any = kind) {
    /** Nothing is on its way. */
    data object Done : Top("done")

    /** A chapter with all that is known of it, so that one that goes keeps its own while the next one comes. [waits] is what it waits for, and [left] how long the rest of it takes. */
    class Arrives(val status: Status, val line: Coming?, val waits: String?, val left: Long?, val sourceName: String) : Top("arrives", status.label.key)

    /** The same holds up everything. Only on a full phone something is [missing], and that is how many bytes, or 0 if nobody knows. */
    class Waits(val now: Status, val trouble: Trouble, val missing: Long?) : Top(trouble.title)

    class Stopped(val stop: Beat.Stop) : Top("stopped")

    /** Nothing goes on by itself. */
    class NeedsYou(val count: Int) : Top("needs you")
}

/** Whether somebody touches the screen, or did so a moment ago. */
@Stable
private class Finger {
    var isDown by mutableStateOf(false)
    var wasHere by mutableStateOf(false)

    suspend fun follow(screen: PointerInputScope) = screen.awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, PointerEventPass.Initial)
        isDown = true
        wasHere = true
        try {
            while (awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }) {}
        } finally {
            isDown = false
        }
    }
}

/** What is at the top now, and since when. */
private class Shown(var top: Top) {
    var kind by mutableStateOf(top.kind)
    var since = 0L
}

/**
 * [next], as soon as nobody would lose their place by it: whoever reads further down or has a finger on the screen comes first. Then it
 * stays for four seconds, or nobody could read it on a bad line. What somebody has done themselves shows at once.
 */
@Composable
private fun steady(next: Top, list: LazyListState, finger: Finger): Top {
    val shown = remember { Shown(next) }
    if (shown.kind == next.kind) shown.top = next
    val latest by rememberUpdatedState(next)
    LaunchedEffect(next.kind) {
        if (shown.kind == latest.kind) return@LaunchedEffect
        val isUrgent = finger.wasHere || latest is Top.Done || (latest as? Top.Waits)?.trouble?.help.let { it == Help.SPACE || it == Help.SIGN_IN }
        if (!isUrgent) delay(shown.since + STAYS - withFrameMillis { it })
        // With nothing left on its way there is no place to lose, and "Stop all" stands at the end of the list.
        snapshotFlow { !finger.isDown && (latest is Top.Done || !list.canScrollBackward) }.first { it }
        if (latest is Top.Done) list.requestScrollToItem(0)
        shown.top = latest
        shown.kind = latest.kind
        shown.since = withFrameMillis { it }
    }
    LaunchedEffect(finger.isDown) {
        delay(1000)
        if (!finger.isDown) finger.wasHere = false
    }
    return shown.top
}

private const val STAYS = 4000L

/** Nothing comes, and nobody knows why. */
private val Stand.words: String? get() = when (this) {
    Stand.SLOW -> "slow right now"
    Stand.AGAIN -> "starting again"
    Stand.DONE, Stand.GOING, Stand.WAITING -> null
}

/** The way to more room that is enough. If [others] fill the phone, Yomu itself has too little to give. */
@Composable
private fun MakeRoom(graph: Graph, missing: Long, others: Boolean, stored: List<Stored>, onStorage: () -> Unit, onNotice: (Notice) -> Unit) {
    val context = LocalContext.current
    val read = stored.filter { it.finished == true }
    val frees = read.sumOf { it.bytes }
    if (others) Button("Open the phone’s storage", Modifier.fillMaxWidth()) { if (!context.openSettings(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) onStorage() }
    else if (missing in 1..frees) Button("Remove what I’ve read, frees ${sizeWords(frees)}", Modifier.fillMaxWidth(), kind = ButtonKind.WHITE, side = 8.dp) { removeStored(graph, read, onNotice) }
    else Button(Help.SPACE.words, Modifier.fillMaxWidth(), onClick = onStorage)
}

/**
 * The chapter at the top. When it is done it stays for half a second, so that its line is seen to reach the end. If several are done
 * in that time, only the last one comes. While a finger is on the screen or holds another chapter, the top waits too.
 */
@Composable
private fun handedOver(shown: Live<Now?>, first: Status?, moving: Moving, finger: Finger): Status? {
    val held by produceState(first, shown, moving, finger) {
        snapshotFlow { shown.value }.filterNotNull().collect { now ->
            val key = value?.label?.key
            if (key != null && now.queue.now?.label?.key != key) {
                val last = now.calm.all[key]
                if (last?.isHere == true) {
                    value = last
                    delay(500)
                }
                snapshotFlow { moving.held == null && !finger.isDown }.first { it }
            }
            value = shown.value?.queue?.now
        }
    }
    return held
}

/** For a screen reader, and only while this screen is open: what became of the downloads, in one sentence, and not more often than every ten seconds. Never the single pages. */
@Composable
private fun Spoken(shown: Live<Now?>, stuck: String?, trouble: String?) {
    var words by remember { mutableStateOf("") }
    val latest by rememberUpdatedState(stuck ?: trouble)
    LaunchedEffect(shown) {
        val done = snapshotFlow { shown.value }.filterNotNull().distinctUntilChanged { a, b -> a.here == b.here }
        var known: Set<ChapterKey> = done.first().here
        merge(done, snapshotFlow { latest }.map { null }).conflate().collect { news ->
            val new = news?.let { now -> (now.here - known).also { known = now.here }.mapNotNull(now.calm.all::get) }.orEmpty()
            val next = if (new.isEmpty()) latest else if (news?.calm?.going == Stand.DONE) "Everything is here" else "${new.last().words()} is on this phone"
            if (next == null || next == words) return@collect
            words = next
            delay(10_000)
        }
    }
    Box(Modifier.size(1.dp).semantics {
        liveRegion = LiveRegionMode.Polite
        contentDescription = words
    })
}

/** The chapters of the comics that wait, by the name that the downloader has for each, and how large a chapter of a comic usually is. */
private class Known(all: Map<Long, List<ChapterRow>>) {
    val rows = HashMap<ChapterKey, ChapterRow>().apply { for (some in all.values) for (row in some) row.chapter.download?.let { put(it, row) } }
    val usual = all.mapValues { Usual.of(it.value) }
}

/** All that is known of the chapters of these comics. Nothing for as long as nobody has looked. */
@Composable
private fun chaptersOf(graph: Graph, comics: Set<Long>): Known {
    val known by produceState(remember { Known(emptyMap()) }, comics) {
        if (comics.isEmpty()) value = Known(emptyMap()) else combine(comics.map { id -> graph.library.chapters(id).map { id to it } }) { Known(it.toMap()) }.flowOn(Dispatchers.Default).collect { value = it }
    }
    return known
}

/** What stands below it, and at the end of the line how much that is. Large text has no room for both on one line. */
@Composable
private fun Section(title: String, more: String?, modifier: Modifier) = FlowRow(modifier.fillMaxWidth().padding(top = 24.dp, bottom = 12.dp), Arrangement.SpaceBetween) {
    Heading(title, modifier = Modifier.padding(end = 12.dp).alignByBaseline())
    if (more != null) Text(more, Type.small, light.soft, Modifier.alignByBaseline())
}

/** One sentence that is large, and what else there is to say about it. A short one gets smaller until it fits on so many [lines]. */
@Composable
internal fun Says(title: String, words: String?, modifier: Modifier = Modifier, lines: Int? = null) = Column(modifier.padding(top = 17.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    BigText(title, Modifier.widthIn(max = 480.dp), if (isLying()) listOf(46, 40) else if (lines == 1) listOf(60, 56, 52, 46, 40) else listOf(60, 46, 40), line = 0.915f, lines = lines)
    if (words != null) Text(words, color = light.soft, modifier = Modifier.padding(top = 12.dp).widthIn(max = if (LocalWindowInfo.current.containerDpSize.width < 600.dp) 296.dp else 400.dp), align = TextAlign.Center)
}

/** How much the chapters are that are left, and how long all of it takes. A guess that rests on nothing is left out. */
private fun leftWords(lines: List<Coming>, left: Long?, hasSize: Boolean): String {
    val count = countWords(lines.size, "chapter")
    if (!hasSize || lines.any { it.bytes == 0L }) return count
    return if (left != null) "$count, ${timeWords(left)}" else "$count, ${if (lines.all { it.isKnown }) "" else "about "}${sizeWords(lines.sumOf { it.left() })}"
}

/** Comics with something to read right now. */
@Composable
internal fun Here(graph: Graph, ready: List<SeriesRow>, side: Dp, onRead: (Long, Long) -> Unit) =
    LazyRow(contentPadding = PaddingValues(horizontal = side), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(ready, key = { it.series.id }) { HereCard(graph, it, Modifier.animateItem(), onRead) } }

private fun LazyListScope.nothingYet(graph: Graph, side: Dp, onDiscover: () -> Unit, onComic: (SeriesKey) -> Unit) {
    item(key = "says") {
        Column(Modifier.fillMaxWidth().padding(horizontal = side), horizontalAlignment = Alignment.CenterHorizontally) {
            Says("No chapters yet", "Chapters you download arrive here and open without internet.", lines = 1)
            Button("Find something to read", Modifier.padding(top = 20.dp).wide(), onClick = onDiscover)
        }
    }
    item(key = "free") {
        val whole = freeComics(graph).orEmpty().filter { it.series.finished == true && !it.mature }.sortedByDescending { it.mayCrop && it.scene != null }.take(5)
        if (whole.isNotEmpty()) Column {
            Section("Finished, start to end", null, Modifier.padding(start = side, end = side, top = 8.dp))
            LazyRow(contentPadding = PaddingValues(horizontal = side), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(whole, key = { "${it.key}" }) { FreeCard(graph, it) { onComic(it.key) } } }
        }
    }
}

/** Nothing is on its way. The number says what there is to read, and then each comic what it takes up. */
private fun LazyListScope.allHere(graph: Graph, side: Dp, stored: List<Stored>, shelf: List<SeriesRow>, origins: List<Origin>, free: Long?, onSeries: (Long) -> Unit) {
    item(key = "count") {
        Column(Modifier.fillMaxWidth().padding(start = side, end = side, top = 17.dp, bottom = 25.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.semantics(mergeDescendants = true) { heading() }, horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${stored.size}", Type.big.copy(fontSize = 136.sp, lineHeight = (112 / 136f).em).upTo(1.08f).counting(), light.lamp, Modifier.closer(15.dp), lines = 1)
                BigText(if (stored.size == 1) "chapter on this phone" else "chapters on this phone", Modifier, listOf(34, 30), line = 1f, isHeading = false)
            }
            Text(listOfNotNull("${sizeWords(stored.sumOf { it.bytes })} used", free?.let { "${sizeWords(it)} free" }).joinToString(", ", if (stored.size == 1) "It opens without internet. " else "They open without internet. ", "."), Type.small, light.soft, Modifier.padding(top = 5.dp), align = TextAlign.Center)
        }
    }
    val comics = stored.groupBy { it.series.id }.values.sortedByDescending { rows -> rows.sumOf { it.bytes } }
    items(comics, key = { it.first().series.id }) { rows ->
        val series = rows.first().series
        val row = shelf.firstOrNull { it.series.id == series.id }
        val origin = origins.firstOrNull { it.seriesId == series.id }
        val words = if (origin?.keep == Keep.NEXT) "Stays ${origin.ahead} ahead" else if (rows.size > 1 && rows.size == row?.total) "All ${rows.size}" else countWords(rows.size, "chapter")
        ComicRow(graph, series, row?.mayCrop != false, words, Modifier.animateItem().padding(start = side, end = side, bottom = 8.dp), sizeWords(rows.sumOf { it.bytes })) { onSeries(series.id) }
    }
}

/** The chapter that is arriving, with its pages as they come. */
@Composable
private fun Arriving(graph: Graph, one: Top.Arrives, paused: Boolean, modifier: Modifier, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    val (now, line, why) = Triple(one.status, one.line, one.waits)
    val label = now.label
    val title = line?.chapter?.chapter?.title ?: label.chapterTitle.takeIf { it.isNotEmpty() && line == null }
    val left = one.left?.let(::timeWords)
    val open = if (line == null) Modifier else Modifier.clip(Shapes.card).clickable(role = Role.Button, onClickLabel = "Show its chapters") { onSeries(line.comic.series.id) }
    val state = listOfNotNull(if (paused) "paused" else why?.low(one.sourceName) ?: "arriving", now.pageWords(), left?.let { "$it left" }).joinToString(", ")
    Column(open.semantics(mergeDescendants = true) {
        stateDescription = state
        if (now.total > 0) progressBarRangeInfo = ProgressBarRangeInfo(now.done / now.total.toFloat(), 0f..1f)
    }.fillMaxWidth().padding(top = 17.dp, bottom = 9.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        BigText(title ?: label.seriesTitle, sizes = if (isLying() || LocalWindowInfo.current.containerDpSize.width < 340.dp) listOf(46, 40, 34, 30) else listOf(52, 46, 40, 34, 30), line = 0.9f)
        val chapter = line?.chapter?.chapter
        Text(if (title == null) chapter?.label() ?: now.words() else if (chapter == null || chapter.number == null && chapter.volume == null) label.seriesTitle else "${label.seriesTitle}, ${chapter.lowLabel()}", color = light.soft, modifier = Modifier.padding(top = 6.dp), align = TextAlign.Center)
    }
    Pages(graph, now, line, isMoving = !paused && why == null, Modifier.fillMaxWidth().padding(top = 8.dp), onRead)
    if (now.total > 0) {
        val at = rememberProgress(now.label.key, now.done / now.total.toFloat())
        PlaceLine({ at.value }, Modifier.padding(top = 16.dp).height(6.dp), waits = paused || why != null)
    }
    val words = listOfNotNull("Paused".takeIf { paused }, now.pageWords(), why?.let { if (now.pageWords() == null) it.replaceFirstChar(Char::uppercase) else it.low(one.sourceName) }, left?.let { "$it left" })
    // Said already, together with the name.
    Text(words.joinToString(", ").ifEmpty { "Starting" }, Type.small, light.soft, Modifier.padding(top = 7.dp).semantics { hideFromAccessibility() }, align = TextAlign.Center)
}

/** More pages than this don't all fit. Then it is the last ones that came, and the next ones. */
private const val MOST_TILES = 12

/** A tile for each page, and on it the page itself as soon as it was looked at. They can be read before the others are here. */
@Composable
private fun Pages(graph: Graph, now: Status, line: Coming?, isMoving: Boolean, modifier: Modifier, onRead: (Long, Long) -> Unit) {
    val key = now.label.key
    val mayCrop = line?.comic?.mayCrop != false
    val pages by produceState(emptyList<DownloadedPage>(), key, now.done, now.total, now.gaps) { value = withContext(Dispatchers.IO) { graph.downloads.pages(key.place) } }
    // A chapter that comes as one file has no pages before all of it is here.
    if (now.total == 0 || now.inMegabytes) return
    val at = (pages.indexOfFirst { it.file == null && !it.isGone }.takeIf { it >= 0 } ?: now.done).coerceAtMost(now.total - 1)
    val shown = if (now.total <= MOST_TILES) 0 until now.total else (at - 5).coerceIn(0, now.total - 8).let { it until it + 8 }
    val across = if (LocalWindowInfo.current.containerDpSize.width >= 600.dp) 8 else 4
    val read = if (line == null || now.done == 0) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = "Read them now") { onRead(line.comic.series.id, line.chapter.chapter.id) }
    Column(modifier.clip(Shapes.cover).then(read).clearAndSetSemantics { contentDescription = "${now.pageWords()} are here" }, Arrangement.spacedBy(8.dp)) {
        for (some in shown.chunked(across)) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            for (i in some) Page(i + 1, pages.getOrNull(i), mayCrop, isNow = i == at, isMoving, Modifier.weight(1f).aspectRatio(76 / 108f))
            repeat(across - some.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

@Composable
private fun Page(number: Int, page: DownloadedPage?, mayCrop: Boolean, isNow: Boolean, isMoving: Boolean, modifier: Modifier) {
    val file = page?.file
    val picture by produceState<ImageBitmap?>(null, file) { value = if (file == null || !mayCrop) null else withContext(Dispatchers.IO) { smallPage(file) } }
    val light = light
    // One that came before anybody looked stands there at once.
    val seen by animateFloatAsState(if (picture != null) 1f else 0f, tween(150), label = "page")
    val edge = if (!isNow) light.line else if (isMoving) light.lamp else light.text
    Box(
        modifier.clip(Shapes.cover).then(if (file != null) Modifier.background(light.card) else Modifier).then(if (seen < 1f) Modifier.border(if (isNow) 2.dp else light.outline, edge, Shapes.cover) else Modifier),
        if (file != null) Alignment.Center else Alignment.BottomCenter,
    ) {
        // Its source has lost it.
        if (page?.isGone == true && file == null) NeedsYouMark(Modifier.align(Alignment.Center), null)
        else if (seen < 1f) Text("$number", Type.number.upTo(1.2f), modifier = Modifier.padding(bottom = if (file == null) 3.dp else 0.dp), lines = 1)
        picture?.let { Image(it, null, Modifier.fillMaxSize().graphicsLayer { alpha = seen }.dims(), alignment = Alignment.TopCenter, contentScale = ContentScale.Crop) }
    }
}

/** The upper part of a page, not larger than its tile needs. Null if Android can't show it. */
private fun smallPage(file: File): ImageBitmap? = try {
    @Suppress("DEPRECATION")
    val region = requireNotNull(if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(file.path) else BitmapRegionDecoder.newInstance(file.path, false))
    val rows = minOf(region.height, region.width * 108 / 76)
    val options = BitmapFactory.Options().apply {
        inSampleSize = 1
        while (region.width / (inSampleSize * 2) >= 200) inSampleSize *= 2
    }
    region.decodeRegion(Rect(0, 0, region.width, rows), options).asImageBitmap().also { region.recycle() }
} catch (_: Exception) {
    null
} catch (_: OutOfMemoryError) {
    null
}

/** A chapter that waits for its turn, or for what it [waits] for. The one of another comic than the screen is about says so, and has the light of that one. */
@Composable
private fun Next(one: Coming, waits: String?, isNextUp: Boolean, sourceName: String, showsComic: Boolean, modifier: Modifier, grip: Modifier?, onClick: () -> Unit) {
    val chapter = one.chapter.chapter
    val size = one.bytes.takeIf { it > 0 }?.let { "${if (one.isKnown) "" else "about "}${sizeWords(it)}" } ?: if (chapter.pages > 0) countWords(chapter.pages, "page") else "in line"
    val words = if (waits != null) lineWords(one.chapter, one.status, sourceName, waitsFor = waits.ifEmpty { null }) else listOfNotNull(chapter.label().takeIf { chapter.title != null && chapter.title != it }, "next".takeIf { isNextUp }, one.status.pageWords()?.takeIf { one.status.done > 0 } ?: size).joinToString(", ").replaceFirstChar { it.uppercase() }
    val card = @Composable {
        ChapterCard(
            one.chapter, if (chapter.picture > 0) Cards.USUAL else Cards.PLAIN, modifier.then(if (showsComic) Modifier.clip(Shapes.card).page() else Modifier), waits = one.status,
            line = if (showsComic) "${one.comic.series.title}, ${words.low(sourceName)}" else words,
            // For a screen reader the row itself can be moved.
            trailing = grip?.let { held -> { Box(held.fillMaxHeight().width(56.dp).clearAndSetSemantics {}, Alignment.Center) { Icon(Icons.grip) } } },
            onClick = onClick,
        )
    }
    if (showsComic) Lit(one.comic.series.light) { card() } else card()
}

/** Something that only a person can put right, with the one button that does it. If it [isOnly] that, nothing else on the screen is as bright as this button. */
@Composable
private fun Stuck(graph: Graph, line: Waiting, row: SeriesRow, sourceName: String, isOnly: Boolean, modifier: Modifier, onSeries: (Long) -> Unit, onServer: (String?) -> Unit) {
    val why = line.trouble ?: return
    val one = line.first
    val context = LocalContext.current
    val color = light.page
    val kind = if (isOnly) ButtonKind.MAIN else ButtonKind.QUIET
    val help: (@Composable () -> Unit)? = when (trouble(why, Route(sourceName)).help) {
        Help.SIGN_IN -> { -> Button(Help.SIGN_IN.words, kind = kind, height = 48.dp, side = 16.dp) { onServer(one.label.source) } }
        Help.CONNECT -> { -> Button(Help.CONNECT.words, kind = kind, height = 48.dp, side = 16.dp) { onServer(one.label.source) } }
        Help.RETRY -> { ->
            val page = graph.pageElsewhere(one)
            // One below the other: the row measures its height before it knows where a line of buttons breaks.
            Column(Modifier.width(IntrinsicSize.Max), Arrangement.spacedBy(8.dp)) {
                // Of several that is the first one.
                if (page != null) Button(graph.elsewhereWords(one.label.source), Modifier.fillMaxWidth(), kind = kind, height = 48.dp, side = 16.dp) { context.openOfficial(page, color) }
                Button(Help.RETRY.words, Modifier.fillMaxWidth(), kind = if (page != null) ButtonKind.QUIET else kind, height = 48.dp, side = 16.dp) { graph.scope.launch { graph.downloads.retry(line.chapters.map { it.label.key }) } }
            }
        }
        else -> null
    }
    ComicRow(graph, row.series, row.mayCrop, line.stuckWords(row.total, sourceName), modifier, end = help) { onSeries(row.series.id) }
}

/** "Chapter 21, 2 pages didn’t come". The pages that did come are kept, so it says how many are missing, if anybody knows. */
internal fun Waiting.stuckWords(total: Int, sourceName: String): String {
    val (what, isOne) = words(total) to (chapters.size == 1)
    val site = sourceName.let { if (it == THE_SITE) "the site" else it }
    val lost = (if (first.toFix > 0) first.toFix else first.total - first.done).takeIf { isOne && !first.inMegabytes && it in 1..<first.total }
    return when (trouble) {
        Why.PAGE_REFUSED -> if (lost != null) "$what, ${countWords(lost, "page")} didn’t come" else "$what didn’t come"
        Why.PAGES_GONE -> "$what, $site doesn’t have ${if (lost != null) "$lost of its pages" else if (isOne) "it" else "them"} anymore"
        Why.NOT_ALLOWED -> "$what, $site won’t open ${if (isOne) "it" else "them"}"
        Why.FILE_DAMAGED -> "$what, the ${if (isOne) "file is" else "files are"} broken at $site"
        null -> what
        else -> "$what, ${trouble.words(sourceName).low(sourceName)}"
    }
}

/** A row that a finger has picked up: filled, with a bright edge, and a little larger. */
@Composable
private fun Modifier.lifted(isUp: Boolean): Modifier {
    val light = light
    val up by animateFloatAsState(if (isUp) 1f else 0f, tween(120), label = "lift")
    if (up == 0f) return this
    return graphicsLayer {
        scaleX = 1 + 0.02f * up
        scaleY = scaleX
    }.drawWithContent {
        val round = CornerRadius(20.dp.toPx())
        drawRoundRect(light.solid, cornerRadius = round, alpha = up)
        drawContent()
        drawRoundRect(light.text, Offset(1.dp.toPx(), 1.dp.toPx()), Size(size.width - 2.dp.toPx(), size.height - 2.dp.toPx()), CornerRadius(19.dp.toPx()), Stroke(2.dp.toPx()), alpha = 0.9f * up)
    }
}

/** Lets a finger take a chapter to another place. While it does, the order is that of the hand, and otherwise that of the downloader. */
@Stable
private class Moving(private val list: LazyListState, private val scope: CoroutineScope, private val touch: Touch) {
    /** Until it has come to rest in its place. */
    var held by mutableStateOf<String?>(null)
    var isDown by mutableStateOf(false)
    var by by mutableFloatStateOf(0f)
    var order by mutableStateOf<List<String>?>(null)
    var onDrop: (List<String>) -> Unit = {}
    private var landing: Job? = null

    fun sorted(lines: List<Coming>): List<Coming> = order?.let { ids -> lines.sortedBy { line -> ids.indexOf(line.id).let { if (it < 0) Int.MAX_VALUE else it } } } ?: lines

    /** It moves as soon as it is touched. */
    fun grip(id: String, ids: List<String>) = Modifier.pointerInput(id, ids.size) {
        awaitEachGesture {
            val down = awaitFirstDown()
            if (held != null && held != id) return@awaitEachGesture
            down.consume()
            landing?.cancel()
            val before = order ?: ids
            held = id
            isDown = true
            order = before
            touch.pickedUp()
            val isDone = drag(down.id) { change ->
                by += change.positionChange().y
                change.consume()
                swap()
            }
            letGo(if (isDone) order else before, before)
        }
    }

    private fun letGo(now: List<String>?, before: List<String>) {
        isDown = false
        order = now
        touch.putDown()
        landing = scope.launch(Dispatchers.Main) {
            animate(by, 0f, animationSpec = spring(0.9f, 700f)) { at, _ -> by = at }
            held = null
            if (now != null && now != before) onDrop(now) else order = null
        }
    }

    private val seen get() = list.layoutInfo.visibleItemsInfo

    /** One that is half covered makes room. */
    private fun swap() {
        val ids = order ?: return
        val mine = seen.firstOrNull { it.key == held } ?: return
        val at = ids.indexOf(mine.key)
        // What the list has drawn can be older than the order, and then it has to draw first.
        fun beside(to: Int) = ids.getOrNull(to)?.let { id -> seen.firstOrNull { it.key == id && it.index == mine.index + to - at } }
        val (above, below) = beside(at - 1) to beside(at + 1)
        val other = below?.takeIf { mine.offset + by + mine.size > it.offset + it.size / 2 } ?: above?.takeIf { mine.offset + by < it.offset + it.size / 2 } ?: return
        order = ids.toMutableList().apply { add(ids.indexOf(other.key), removeAt(at)) }
        touch.step()
        by += mine.offset - if (other === below) other.offset + other.size - mine.size else other.offset
        // The list would hold on to the first one it shows, and go along with it.
        if (list.firstVisibleItemIndex == mine.index || list.firstVisibleItemIndex == other.index) list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
    }

    /** Near the upper or lower edge of the screen the list comes along, faster the nearer it is. */
    suspend fun follow(density: Density) = with(density) {
        val (near, slow, fast) = Triple(72.dp.toPx(), 240.dp.toPx(), 900.dp.toPx())
        fun speed(): Float {
            val mine = seen.firstOrNull { it.key == held && isDown } ?: return 0f
            val room = list.layoutInfo.run { viewportStartOffset + beforeContentPadding to viewportEndOffset - afterContentPadding }
            val (over, under) = near - (mine.offset + by - room.first) to near - (room.second - mine.offset - mine.size - by)
            val into = (maxOf(over, under) / near).coerceIn(0f, 1f)
            return if (into == 0f) 0f else (slow + (fast - slow) * into) * if (over > under) -1 else 1
        }
        snapshotFlow { sign(speed()) }.collectLatest { way ->
            var last = 0L
            while (way != 0f) {
                val time = withFrameNanos { it }
                val moved = if (last == 0L) 0f else list.scrollBy(speed() * (time - last) / 1e9f)
                if (last != 0L && moved == 0f) break
                last = time
                by += moved
                swap()
            }
        }
    }
}

/** What is still to come of it, going by the pages that are here. */
internal fun Status.bytesLeft(): Long? = when {
    total == 0 || done == 0 -> null
    inMegabytes -> (total - done) * 1_000_000L
    else -> bytes / done * (total - done)
}

/** A cell for every page: filled when it was checked, with a bright edge while it arrives. More than [MOST] pages share cells. */
@Composable
fun PageGrid(done: Int, arriving: Int, total: Int, modifier: Modifier = Modifier, description: String = "$done of $total pages checked") {
    val cells = minOf(total, MOST)
    val lines = (cells + ACROSS - 1) / ACROSS
    val (fill, edge) = light.lamp to light.line
    Canvas(modifier.fillMaxWidth().height((lines * 24 - 4).dp).clearAndSetSemantics { contentDescription = description }) {
        val gap = 4.dp.toPx()
        val width = (size.width - gap * (ACROSS - 1)) / ACROSS
        val height = 20.dp.toPx()
        val round = CornerRadius(3.dp.toPx())
        val full = done * cells / total
        for (i in 0 until cells) {
            val at = Offset(i % ACROSS * (width + gap), i / ACROSS * (height + gap))
            when {
                i < full -> drawRoundRect(fill, at, Size(width, height), round)
                else -> {
                    val thick = if (i < full + arriving) 2.dp.toPx() else 1.dp.toPx()
                    drawRoundRect(if (i < full + arriving) fill else edge, at + Offset(thick / 2, thick / 2), Size(width - thick, height - thick), CornerRadius(3.dp.toPx() - thick / 2), Stroke(thick))
                }
            }
        }
    }
}

private const val ACROSS = 16
private const val MOST = 96
