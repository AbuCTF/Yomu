package io.github.abuctf.yomu.downloads

import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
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
import io.github.abuctf.yomu.background.stepMaker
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
import io.github.abuctf.yomu.look.counting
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import yomu.engine.Lane
import yomu.engine.Pace
import yomu.engine.State
import yomu.engine.Status
import yomu.engine.Why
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
class Queue(all: Collection<Status>) {
    private val waiting = all.filter { it.state == State.WANTED || it.toFix > 0 }.sortedWith(compareBy({ it.lane }, { it.place }))
    val now: Status? = waiting.firstOrNull { it.active } ?: waiting.firstOrNull { it.why?.needsYou != true }
    private val rest = waiting.filter { it !== now }
    val next: List<Waiting> = rest.filter { it.why?.needsYou != true }.groupBy { it.label.source to it.label.series }.values.map(::Waiting)
    val stuck: List<Waiting> = rest.filter { it.why?.needsYou == true }.groupBy { Triple(it.label.source, it.label.series, it.why) }.values.map(::Waiting)
    val isEmpty get() = waiting.isEmpty()

    /** All of it that comes without anybody's help, one after the other. */
    val coming: List<Status> = waiting.filter { it.why?.needsYou != true }
}

/** One chapter that is still to come, with what the library knows of it. [bytes] is a guess unless it [isKnown], and 0 if nobody can guess. */
private class Coming(val status: Status, val chapter: ChapterRow, val comic: SeriesRow, val bytes: Long, val isKnown: Boolean) {
    val id = idOf(status)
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
private fun Frame(onSettings: () -> Unit, light: ComicLight?, list: LazyListState = rememberLazyListState(), paused: Boolean? = null, onPause: () -> Unit = {}, content: LazyListScope.(side: Dp) -> Unit) {
    LitBy(light)
    val safe = safeArea()
    val direction = LocalLayoutDirection.current
    GoesToTop(list)
    BoxWithConstraints(Modifier.fillMaxSize().page().padding(start = safe.calculateStartPadding(direction), end = safe.calculateEndPadding(direction))) {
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
    // Before it has started, the downloader knows of nothing, and that isn't the same as nothing to do.
    val isStarted by produceState(remember { downloads.status.value.isNotEmpty() }) {
        downloads.start()
        value = true
    }
    if (!isStarted) return Box(Modifier.fillMaxSize().page())
    val status by downloads.status.collectAsStateWithLifecycle()
    val pace by downloads.engine.pace.collectAsStateWithLifecycle()
    val paused by downloads.engine.paused.collectAsStateWithLifecycle()
    val origins by remember { downloads.origins }.collectAsStateWithLifecycle(emptyList())
    val leaving by downloads.leaving.collectAsStateWithLifecycle()
    val beat = graph.background.beat
    val stop by beat.stopped.collectAsStateWithLifecycle()
    val queue = remember(status) { Queue(status.values) }
    val list = rememberLazyListState()
    val touch = rememberTouch()
    val moving = remember(list, touch) { Moving(list, graph.scope, touch) }
    val now = handedOver(graph, moving)
    // Once all of it is here, nobody needs to know any more what held it up.
    LaunchedEffect(queue.isEmpty) { if (queue.isEmpty) beat.stopped.value = null }
    // The hand feels it when the last one has come while somebody looks. What was stopped or taken out isn't here.
    var last by remember { mutableStateOf(queue.now?.label?.key) }
    LaunchedEffect(queue.now?.label?.key) {
        if (queue.isEmpty && status[last]?.state == State.READY) touch.done()
        last = queue.now?.label?.key
    }

    val byKey = remember(origins, shelf) { origins.associate { "${it.source}\n${it.series}" to (it to shelf.firstOrNull { row -> row.series.id == it.seriesId }) } }
    fun of(status: Status) = byKey["${status.label.source}\n${status.label.series}"]
    fun nameOf(status: Status) = of(status)?.first?.sourceName ?: "The source"
    val chapters = chaptersOf(graph, (queue.coming + listOfNotNull(now)).mapNotNullTo(HashSet()) { of(it)?.second?.series?.id })
    val known = remember(chapters) { chapters.values.flatten().associateBy { it.chapter.download } }
    val usual = remember(chapters) { chapters.mapValues { Usual.of(it.value) } }
    fun lineOf(one: Status): Coming? {
        val comic = of(one)?.second ?: return null
        val row = known[one.label.key] ?: return null
        return Coming(one, row, comic, row.chapter.bytes.takeIf { it > 0 } ?: usual[comic.series.id]?.of(row.chapter) ?: 0, row.chapter.bytes > 0)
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

    val why = now?.why?.takeIf { !now.active && !paused && it != Why.PAUSED }
    // One that only stands behind another has no reason of its own.
    val isMixed = queue.coming.mapNotNullTo(HashSet()) { it.why }.size > 1
    // A break of a few seconds is nothing that a whole screen has to speak of, and it names a cause only if that is the cause for all of them.
    val trouble = why?.takeIf { !isMixed && now.until.let { until -> until == null || until > System.currentTimeMillis() + 60_000 } }
    val asked = stop?.takeIf { now != null && trouble == null && !paused }
    val gone = stored.filter { it.id !in leaving }
    val isEmpty = now == null && queue.isEmpty
    val ready = shelf.filter { it.ready > 0 }.sortedByDescending { maxOf(it.series.openedAt, it.series.addedAt) }
    val free by produceState<Long?>(null, gone.size) { value = withContext(Dispatchers.IO) { downloads.free() } }

    Spoken(graph, stuck = queue.stuck.firstOrNull()?.let { "${it.words(of(it.first)?.second?.total ?: 0)} ${if (it.chapters.size == 1) "needs" else "need"} you. ${it.trouble?.words(nameOf(it.first)).orEmpty()}" }, trouble = trouble?.words(nameOf(now)))
    Frame(onSettings, (now ?: queue.stuck.firstOrNull()?.first)?.let { of(it)?.second?.series?.light } ?: shelf.lastRead(), list, paused.takeIf { now != null && trouble == null }, onPause = { graph.scope.launch { downloads.pause(!paused) } }) { side ->
        val edges = Modifier.padding(horizontal = side)
        when {
            isEmpty && gone.isEmpty() -> return@Frame nothingYet(graph, side, onDiscover, onComic)
            isEmpty -> return@Frame allHere(graph, side, gone, shelf, origins, free, onSeries)
            now == null -> item(key = "says") { queue.stuck.sumOf { it.chapters.size }.let { Says("${countWords(it, "chapter")} ${if (it == 1) "needs" else "need"} you", "Everything else is here.", edges.fillMaxWidth()) } }
            trouble != null -> item(key = "says") {
                Column(edges.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    trouble.says(nameOf(now), now.until).let { (title, words) -> Says(title, words) }
                    if (trouble == Why.DISK_FULL) Button("Open Storage", Modifier.padding(top = 20.dp).wide(), onClick = onStorage)
                    Box(Modifier.padding(top = if (trouble == Why.DISK_FULL) 8.dp else 20.dp).wide()) { PushOn(graph, now, paused = false) }
                }
            }
            asked != null -> item(key = "says") {
                Column(edges.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    val steps = if (stepMaker != null) "Three steps keep it going while you’re away." else "One step helps to keep it going while you’re away."
                    Says(if (asked.byUser) "The download was stopped" else "Your phone stopped the download", "It stopped at ${clockWords(asked.at)} and is downloading again now. Nothing is lost. $steps")
                    Button(if (stepMaker != null) "Show me the three steps" else "Show me the step", Modifier.padding(top = 20.dp).wide()) {
                        beat.stopped.value = null
                        onKeepGoing()
                    }
                    Button("Carry on while I watch", Modifier.padding(top = 8.dp).wide(), kind = ButtonKind.QUIET) {
                        beat.stopped.value = null
                        onNight()
                    }
                }
            }
            else -> item(key = "now") {
                val latest = Arrives(now, lineOf(now), if (paused) null else why?.words(nameOf(now), now.until))
                // The name, the pages and the line belong together, so they change together.
                AnimatedContent(latest, edges.fillMaxWidth(), { fadeIn(tween(130, delayMillis = 70)) togetherWith fadeOut(tween(70)) }, label = "chapter", contentKey = { it.status.label.key }) {
                    Arriving(graph, it.status, it.line, it.why, pace, paused, Modifier.fillMaxWidth(), onSeries, onRead)
                }
            }
        }
        if (queue.stuck.isNotEmpty()) {
            if (now != null) item(key = "stuck") { Section("Needs you", countWords(queue.stuck.sumOf { it.chapters.size }, "chapter"), edges) } else item(key = "space") { Box(Modifier.padding(top = 12.dp)) }
            items(queue.stuck, key = { "x ${it.first.label.key}" }) { Stuck(graph, it, byKey[it.key]?.second ?: return@items, nameOf(it.first), Modifier.animateItem().then(edges).padding(bottom = 8.dp), onSeries, onServer) }
        }
        val isCalm = now != null && trouble == null && asked == null
        if (!isCalm && ready.isNotEmpty()) item(key = "ready") {
            Column {
                Section("Read what’s on this phone", null, edges)
                Here(graph, ready, side, onRead)
            }
        }
        val rest = if (isCalm) lines.filter { it.status.label.key != now.label.key } else lines
        if (rest.isNotEmpty()) {
            item(key = "next") { Section(if (isCalm) "Next" else if (asked != null) "Downloading again" else "Waiting", leftWords(rest, now.takeIf { asked != null }, pace.bytesPerSecond.takeIf { !paused && trouble == null } ?: 0, isCalm || asked != null), edges) }
            val nextUp = rest.firstOrNull { it.status !== now }.takeIf { asked != null }
            // What somebody reads or is about to read comes first, whatever the hand says.
            val (free, first) = rest.partition { it.status.lane == Lane.BULK }
            val sorted = moving.sorted(free)
            val ids = sorted.map { it.id }
            fun move(id: String, to: Int) = settle(ids.toMutableList().apply { add(to, removeAt(ids.indexOf(id))) })
            items(first + sorted, key = { it.id }) { one ->
                val at = ids.indexOf(one.id)
                val mayMove = isCalm && ids.size > 1 && at >= 0
                val chapter = one.chapter.chapter
                val actions = listOfNotNull(
                    ("Download it first" to { move(one.id, 0) }).takeIf { mayMove && at > 0 }, ("Move up" to { move(one.id, at - 1) }).takeIf { mayMove && at > 0 }, ("Move down" to { move(one.id, at + 1) }).takeIf { mayMove && at < ids.lastIndex },
                    "Don’t download it" to {
                        graph.scope.launch {
                            downloads.remove(listOf(chapter))
                            removeWithUndo(graph, emptyList(), onNotice, stopped = listOf(chapter))
                        }
                    },
                ).map { (label, act) ->
                    CustomAccessibilityAction(label) {
                        act()
                        true
                    }
                }
                Next(
                    one, saysWhy = one.status === now || isMixed && one.status.why != null, isNextUp = one === nextUp, sourceName = nameOf(one.status), showsComic = one.comic.series.id != now?.let { of(it)?.second?.series?.id },
                    // The held one follows the finger and nothing else.
                    (if (moving.held == one.id) Modifier.zIndex(1f).graphicsLayer { translationY = moving.by } else Modifier.animateItem(placementSpec = spring(0.9f, 700f))).then(edges).padding(bottom = 8.dp).lifted(moving.held == one.id && moving.isDown)
                        .semantics { customActions = actions },
                    grip = if (mayMove) moving.grip(one.id, ids) else null,
                ) { onSeries(one.comic.series.id) }
            }
        }
        item(key = "stop") {
            Column(edges.fillMaxWidth().padding(top = if (rest.isEmpty() && queue.stuck.isEmpty()) 24.dp else 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Button("Stop all", Modifier.wide(), Icons.stop, ButtonKind.QUIET) {
                    graph.scope.launch {
                        val waiting = downloads.stopAll()
                        onNotice(Notice("${countWords(waiting.sumOf { it.second.size }, "download")} stopped", "Undo") { graph.scope.launch { for ((id, some) in waiting) downloads.getBack(id, some) } })
                    }
                }
            }
        }
    }
}

/** The chapter at the top with all that is known of it, so that one that goes keeps its own while the next one comes. */
private class Arrives(val status: Status, val line: Coming?, val why: String?)

/**
 * The chapter at the top. When it is done it stays for half a second, so that its line is seen to reach the end. If several are done
 * in that time, only the last one comes. While a finger holds another chapter, the top waits too.
 */
@Composable
private fun handedOver(graph: Graph, moving: Moving): Status? {
    val status = graph.downloads.status
    val shown by produceState(remember { Queue(status.value.values).now }, graph, moving) {
        status.collect { all ->
            val key = value?.label?.key
            if (key != null && Queue(all.values).now?.label?.key != key) {
                val last = all[key]
                if (last != null && last.state == State.READY && last.toFix == 0) {
                    value = last
                    delay(500)
                }
                snapshotFlow { moving.held }.first { it == null }
            }
            value = Queue(status.value.values).now
        }
    }
    return shown
}

/** For a screen reader, and only while this screen is open: what became of the downloads, in one sentence, and not more often than every ten seconds. Never the single pages. */
@Composable
private fun Spoken(graph: Graph, stuck: String?, trouble: String?) {
    var words by remember { mutableStateOf("") }
    val latest by rememberUpdatedState(stuck ?: trouble)
    LaunchedEffect(graph) {
        val done = graph.downloads.status.map { all -> all.values.filter { it.state == State.READY && it.toFix == 0 }.mapTo(HashSet()) { it.label.key } to all }.distinctUntilChanged { a, b -> a.first == b.first }
        var known = done.first().first
        merge(done.map { it }, snapshotFlow { latest }.map { null }).conflate().collect { news ->
            val new = news?.let { (keys, all) -> (keys - known).also { known = keys }.mapNotNull(all::get) }.orEmpty()
            val next = if (new.isEmpty()) latest else if (Queue(graph.downloads.status.value.values).isEmpty) "Everything is here" else "${new.last().words()} is on this phone"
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

/** The chapters of these comics, by the comic. Empty for as long as nobody has looked. */
@Composable
private fun chaptersOf(graph: Graph, comics: Set<Long>): Map<Long, List<ChapterRow>> {
    val rows by produceState(emptyMap<Long, List<ChapterRow>>(), comics) {
        if (comics.isEmpty()) value = emptyMap() else combine(comics.map { id -> graph.library.chapters(id).map { id to it } }) { it.toMap() }.flowOn(Dispatchers.Default).collect { value = it }
    }
    return rows
}

/** What stands below it, and at the end of the line how much that is. Large text has no room for both on one line. */
@Composable
private fun Section(title: String, more: String?, modifier: Modifier) = FlowRow(modifier.fillMaxWidth().padding(top = 24.dp, bottom = 12.dp), Arrangement.SpaceBetween) {
    Heading(title, modifier = Modifier.padding(end = 12.dp).alignByBaseline())
    if (more != null) Text(more, Type.small, light.soft, Modifier.alignByBaseline())
}

/** One sentence that is large, and what else there is to say about it. */
@Composable
internal fun Says(title: String, words: String, modifier: Modifier = Modifier) = Column(modifier.padding(top = 17.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    BigText(title, Modifier.widthIn(max = 480.dp), if (isLying()) listOf(46, 40) else listOf(60, 46, 40), line = 0.915f)
    Text(words, color = light.soft, modifier = Modifier.padding(top = 8.dp).widthIn(max = if (LocalWindowInfo.current.containerDpSize.width < 600.dp) 296.dp else 400.dp), align = TextAlign.Center)
}

/** What became of the downloads, in one sentence, and how they go on. Waiting is no failure, and nobody has to do anything about most of it. */
private fun Why.says(sourceName: String, until: Long?): Pair<String, String> = when (this) {
    Why.NO_CONNECTION -> "No internet right now" to "It carries on by itself when you’re back. Nothing is lost."
    Why.NEEDS_WIFI -> "Waiting for Wi-Fi" to "It carries on by itself on Wi-Fi. Nothing is lost."
    Why.DISK_FULL -> "Not enough space" to "It carries on by itself when there is room. Nothing is lost."
    Why.DAILY_LIMIT -> "Enough mobile data for today" to "It carries on tomorrow, or on Wi-Fi. Nothing is lost."
    else -> words(sourceName).substringBefore(". ") to "${if (until == null) "It tries again by itself." else "It tries again at ${clockWords(until)}."} Nothing is lost."
}

/** How much the chapters are that are left, and how long they take. A guess that rests on nothing is left out. */
private fun leftWords(lines: List<Coming>, now: Status?, speed: Long, hasSize: Boolean): String {
    val count = countWords(lines.size, "chapter")
    if (!hasSize || lines.any { it.bytes == 0L }) return count
    // Of the one that has begun only the rest.
    val bytes = lines.sumOf { if (it.status === now) now.bytesLeft() ?: it.bytes else it.bytes }
    return if (speed > 0) "$count, ${timeWords(bytes * 1000 / speed)}" else "$count, ${if (lines.all { it.isKnown }) "" else "about "}${sizeWords(bytes)}"
}

/** Comics with something to read right now. */
@Composable
internal fun Here(graph: Graph, ready: List<SeriesRow>, side: Dp, onRead: (Long, Long) -> Unit) =
    LazyRow(contentPadding = PaddingValues(horizontal = side), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(ready, key = { it.series.id }) { HereCard(graph, it, Modifier.animateItem(), onRead) } }

private fun LazyListScope.nothingYet(graph: Graph, side: Dp, onDiscover: () -> Unit, onComic: (SeriesKey) -> Unit) {
    item(key = "says") {
        Column(Modifier.fillMaxWidth().padding(horizontal = side), horizontalAlignment = Alignment.CenterHorizontally) {
            Says("No chapters yet", "Chapters you download arrive here and open without internet.")
            Button("Find something to read", Modifier.padding(top = 20.dp).wide(), onClick = onDiscover)
        }
    }
    item(key = "free") {
        val whole = freeComics(graph).orEmpty().filter { it.series.finished == true && !it.mature }.sortedByDescending { it.mayCrop && it.scene != null }.take(5)
        if (whole.isNotEmpty()) Column {
            Section("Finished, start to end", null, Modifier.padding(start = side, end = side, top = 16.dp))
            LazyRow(contentPadding = PaddingValues(horizontal = side), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(whole, key = { "${it.key}" }) { FreeCard(graph, it) { onComic(it.key) } } }
        }
    }
}

/** Nothing is on its way. The number says what there is to read, and then each comic what it takes up. */
private fun LazyListScope.allHere(graph: Graph, side: Dp, stored: List<Stored>, shelf: List<SeriesRow>, origins: List<Origin>, free: Long?, onSeries: (Long) -> Unit) {
    item(key = "count") {
        Column(Modifier.fillMaxWidth().padding(start = side, end = side, top = 17.dp, bottom = 25.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.semantics(mergeDescendants = true) { heading() }, horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${stored.size}", Type.big.copy(fontSize = 136.sp, lineHeight = (112 / 136f).em).upTo(1.08f).counting(), light.lamp, lines = 1)
                BigText(if (stored.size == 1) "chapter on this phone" else "chapters on this phone", Modifier.padding(top = 7.dp), listOf(34, 30), line = 1f, isHeading = false)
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

/** The chapter that is arriving, with its pages as they come. [why] is what it waits for right now. */
@Composable
private fun Arriving(graph: Graph, now: Status, line: Coming?, why: String?, pace: Pace, paused: Boolean, modifier: Modifier, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
    val label = now.label
    val title = line?.chapter?.chapter?.title ?: label.chapterTitle.takeIf { it.isNotEmpty() && line == null }
    val left = now.bytesLeft()?.takeIf { pace.bytesPerSecond > 0 && !paused && why == null }?.let { timeWords(it * 1000 / pace.bytesPerSecond) }
    val open = if (line == null) Modifier else Modifier.clip(Shapes.card).clickable(role = Role.Button, onClickLabel = "Show its chapters") { onSeries(line.comic.series.id) }
    val state = listOfNotNull(if (paused) "paused" else why?.low(line?.comic?.series?.title) ?: "arriving", now.pageWords(), left?.let { "$it left" }).joinToString(", ")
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
    val words = listOfNotNull("Paused".takeIf { paused }, now.pageWords(), why?.let { if (now.pageWords() == null) it else it.low(line?.comic?.series?.title) }, left?.let { "$it left" })
    // Said already, together with the name.
    Text(words.joinToString(", ").ifEmpty { "Starting" }, Type.small, light.soft, Modifier.padding(top = 7.dp).semantics { hideFromAccessibility() }, align = TextAlign.Center)
}

/** In the middle of a sentence, except for a name. */
private fun String.low(name: String?) = if (name != null && startsWith(name)) this else replaceFirstChar { it.lowercase() }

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
        picture?.let { Image(it, null, Modifier.fillMaxSize().graphicsLayer { alpha = seen }, alignment = Alignment.TopCenter, contentScale = ContentScale.Crop) }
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

/** A chapter that waits for its turn. The one of another comic than the screen is about says so, and has the light of that one. */
@Composable
private fun Next(one: Coming, saysWhy: Boolean, isNextUp: Boolean, sourceName: String, showsComic: Boolean, modifier: Modifier, grip: Modifier?, onClick: () -> Unit) {
    val chapter = one.chapter.chapter
    // What holds up all of them alike is said once, at the top.
    val size = one.bytes.takeIf { it > 0 }?.let { "${if (one.isKnown) "" else "about "}${sizeWords(it)}" } ?: if (chapter.pages > 0) countWords(chapter.pages, "page") else "in line"
    val words = if (saysWhy) lineWords(one.chapter, one.status, sourceName) else listOfNotNull(chapter.label().takeIf { chapter.title != null && chapter.title != it }, "next".takeIf { isNextUp }, size).joinToString(", ").replaceFirstChar { it.uppercase() }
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

/** Something that only a person can put right, with the one button that does it. */
@Composable
private fun Stuck(graph: Graph, line: Waiting, row: SeriesRow, sourceName: String, modifier: Modifier, onSeries: (Long) -> Unit, onServer: (String?) -> Unit) {
    val why = line.trouble ?: return
    // The pages that did arrive are kept, so it says how many didn't.
    val one = line.first
    val lost = if (one.toFix > 0) one.toFix else one.total - one.done
    val isCounted = line.chapters.size == 1 && (why == Why.PAGE_REFUSED || why == Why.PAGES_GONE) && !one.inMegabytes && one.total > 0 && lost > 0
    val what = if (isCounted) "${countWords(lost, "page")} didn’t arrive${againWords(one.until)}" else why.words(sourceName, one.until).low(sourceName)
    val help: (@Composable () -> Unit)? = when (why) {
        Why.NOT_ALLOWED -> null
        Why.SIGN_IN, Why.SOURCE_MISSING -> { -> Button("Sign in", kind = ButtonKind.QUIET, height = 48.dp, side = 16.dp) { onServer(one.label.source) } }
        else -> { -> Button("Try again", kind = ButtonKind.QUIET, height = 48.dp, side = 16.dp) { graph.scope.launch { graph.downloads.retry(line.chapters.map { it.label.key }) } } }
    }
    ComicRow(graph, row.series, row.mayCrop, "${line.words(row.total)}, $what", modifier, end = help) { onSeries(row.series.id) }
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
