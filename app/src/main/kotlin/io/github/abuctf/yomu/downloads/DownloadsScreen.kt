package io.github.abuctf.yomu.downloads

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.background.Beat
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Cover
import io.github.abuctf.yomu.look.Divider
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LinkRow
import io.github.abuctf.yomu.look.NeedsYouMark
import io.github.abuctf.yomu.look.SwitchRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.reader.Sheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yomu.engine.Pace
import yomu.engine.State
import yomu.engine.Status
import yomu.engine.Why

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
}

@Composable
fun DownloadsScreen(graph: Graph, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit, onSearch: () -> Unit, onServer: (String?) -> Unit, onStorage: () -> Unit, onKeepGoing: () -> Unit, onNight: () -> Unit, onNotice: (Notice) -> Unit) {
    val has by graph.hasDownloads.collectAsStateWithLifecycle(null)
    val shelf by remember { graph.library.shelf }.collectAsStateWithLifecycle(emptyList())
    val safe = safeArea()
    val side = LocalLayoutDirection.current
    val edges = PaddingValues(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side), top = safe.calculateTopPadding(), bottom = 24.dp + safe.calculateBottomPadding())
    if (has != true) {
        Column(Modifier.fillMaxSize().background(ink.ground).padding(edges)) {
            TopBar("Downloads", null)
            if (has == false) Column(Modifier.widthIn(max = 560.dp).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Nothing is downloading. Find something, and it comes in the background, one chapter after the other.", color = ink.second, modifier = Modifier.padding(bottom = 24.dp))
                Button("Search for a title", Modifier.fillMaxWidth(), Icons.search, height = 56.dp, onClick = onSearch)
            }
        }
        return
    }
    val downloads = graph.downloads
    val status by downloads.status.collectAsStateWithLifecycle()
    val pace by downloads.engine.pace.collectAsStateWithLifecycle()
    val paused by downloads.engine.paused.collectAsStateWithLifecycle()
    val origins by remember { downloads.origins }.collectAsStateWithLifecycle(emptyList())
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val stopped by graph.background.beat.stopped.collectAsStateWithLifecycle()
    val queue = remember(status) { Queue(status.values) }
    val byKey = remember(origins, shelf) { origins.associate { "${it.source}\n${it.series}" to (it to shelf.firstOrNull { row -> row.series.id == it.seriesId }) } }
    var menu by remember { mutableStateOf(false) }
    fun nameOf(status: Status) = byKey["${status.label.source}\n${status.label.series}"]?.first?.sourceName ?: "The source"

    val ready = shelf.filter { it.ready > 0 }.sortedByDescending { maxOf(it.series.openedAt, it.series.addedAt) }
    fun LazyListScope.readyNow() {
        if (ready.isEmpty()) return
        item(key = "ready") {
            Column {
                Section("Ready now")
                Text("${countWords(ready.sumOf { it.ready }, "chapter")} to read without internet", Type.small, ink.second, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp))
            }
        }
        items(ready, key = { "r ${it.series.id}" }) { ReadyLine(graph, it, Modifier.animateItem().widthIn(max = 720.dp), onSeries, onRead) }
    }

    LazyColumn(Modifier.fillMaxSize().background(ink.ground), contentPadding = edges) {
        item(key = "top") { TopBar("Downloads", null) { IconButton(Icons.more, "More") { menu = true } } }
        val now = queue.now
        stopped?.let { stop ->
            item(key = "stopped") {
                Stopped(stop, isGoingOn = now?.active == true, onHelp = onKeepGoing) { graph.background.beat.stopped.value = null }
            }
        }
        item(key = "now") {
            Column(Modifier.widthIn(max = 720.dp).padding(horizontal = 16.dp)) {
                if (now == null) Text(if (queue.isEmpty) "Everything you asked for is here." else "What is missing needs you.", color = ink.second, modifier = Modifier.padding(vertical = 8.dp))
                else NowCard(graph, now, byKey[Waiting(listOf(now)).key]?.second, nameOf(now), pace, paused)
            }
        }
        // The dark screen is what this turns on, and leaving it turns it off again. So here it is always off.
        if (stopped != null && now?.active == true) item(key = "night") {
            SwitchRow("Finish with the screen on", false, Modifier.widthIn(max = 720.dp).padding(top = 8.dp), more = "Dims the screen and keeps going") { onNight() }
        }
        // Nothing in the queue can move without internet, and reading is all there is to do.
        val offline = now != null && !now.active && !paused && now.why == Why.NO_CONNECTION
        if (offline) readyNow()
        if (queue.next.isNotEmpty()) {
            item(key = "next") { Section("Next, in this order") }
            item(key = "lines") { Lines(graph, queue.next, byKey, pace, Modifier.widthIn(max = 720.dp), onSeries) }
        }
        if (queue.stuck.isNotEmpty()) {
            if (queue.next.isEmpty() && now != null) item(key = "stuck") { Section("Needs you") }
            items(queue.stuck, key = { "x ${it.first.label.key}" }) { StuckLine(graph, it, byKey[it.key]?.second, nameOf(it.first), Modifier.animateItem().widthIn(max = 720.dp), onSeries, onServer) }
        }
        item(key = "wifi") {
            Column(Modifier.widthIn(max = 720.dp).padding(top = 8.dp)) {
                Divider(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp))
                SwitchRow("Only on Wi-Fi", prefs.onlyWifi) { on -> graph.settings.change { it.copy(onlyWifi = on) } }
            }
        }
        if (!offline) readyNow()
    }

    if (menu) Sheet({ menu = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Heading("Downloads", modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
            LinkRow("Storage", more = "What the downloads take up, and what you can remove") {
                menu = false
                onStorage()
            }
            if (!queue.isEmpty) LinkRow(if (paused) "Go on" else "Pause everything") {
                menu = false
                graph.scope.launch { downloads.pause(!paused) }
            }
            if (!queue.isEmpty) LinkRow("Try everything again now", more = "Without waiting for the next time") {
                menu = false
                graph.scope.launch { downloads.retry(status.filterValues { it.state == State.WANTED || it.toFix > 0 }.keys) }
            }
            if (!queue.isEmpty) LinkRow("Cancel everything", more = "Chapters that are ready stay") {
                menu = false
                graph.scope.launch {
                    val waiting = downloads.stopAll()
                    onNotice(Notice("${countWords(waiting.sumOf { it.second.size }, "download")} cancelled", "Undo") { graph.scope.launch { for ((id, chapters) in waiting) downloads.getBack(id, chapters) } })
                }
            }
        }
    }
}

@Composable
private fun Section(title: String) = Heading(title, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp))

/** Some phones end what Android allows. Then it says what helps, and only then. */
@Composable
private fun Stopped(stop: Beat.Stop, isGoingOn: Boolean, onHelp: () -> Unit, onClose: () -> Unit) {
    Column(Modifier.widthIn(max = 720.dp).padding(start = 16.dp, end = 16.dp, bottom = 8.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ink.raised).padding(start = 16.dp, bottom = 16.dp)) {
        Row {
            Row(Modifier.weight(1f).padding(top = 16.dp), Arrangement.spacedBy(12.dp)) {
                NeedsYouMark(description = null)
                Column(Modifier.weight(1f)) {
                    Heading(if (stop.byUser) "The download was stopped at ${clockWords(stop.at)}" else "Your phone paused this at ${clockWords(stop.at)}", Type.strong, lines = 3)
                    Text(if (isGoingOn) "Nothing was lost. It’s downloading again now." else "Nothing was lost.", Type.small, ink.second)
                }
            }
            IconButton(Icons.close, "Close", color = ink.third, onClick = onClose)
        }
        Button("Stop this happening", Modifier.padding(top = 16.dp, end = 16.dp).fillMaxWidth(), kind = ButtonKind.QUIET, onClick = onHelp)
    }
}

/** The chapter that is arriving, with every one of its pages. */
@Composable
private fun NowCard(graph: Graph, now: Status, row: SeriesRow?, sourceName: String, pace: Pace, paused: Boolean) {
    val covers = graph.library.covers
    val why = now.why.takeIf { !now.active && !paused && it != Why.PAUSED }
    val large = LocalDensity.current.fontScale > 1.3f
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ink.raised).padding(16.dp), Arrangement.spacedBy(16.dp)) {
        if (why != null) Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(16.dp)) {
            Icon(if (why == Why.NO_CONNECTION || why == Why.NEEDS_WIFI) Icons.offline else Icons.clock)
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                Heading(why.words(sourceName, now.until), lines = 3)
                val on = when (why) {
                    Why.NO_CONNECTION -> "It carries on by itself when you’re back."
                    Why.DISK_FULL -> "It carries on once there is room."
                    else -> "It carries on by itself."
                }
                Text("${now.words()}${now.pageWords()?.takeIf { now.done > 0 }?.let { " is kept at $it" } ?: " comes next"}. $on", Type.small, ink.second)
            }
        } else {
            val cover = @Composable { Cover(row?.let { covers.picture(covers.cover(it.series.id), it.series.cover) }, "", Modifier.width(48.dp).aspectRatio(2 / 3f), RoundedCornerShape(6.dp)) }
            val words = @Composable { modifier: Modifier ->
                Column(modifier) {
                    Text(now.label.seriesTitle, Type.small, ink.second, lines = if (large) 3 else 1)
                    Heading(now.words(), lines = 2)
                    val left = now.bytesLeft()?.takeIf { pace.bytesPerSecond > 0 }?.let { timeWords(it * 1000 / pace.bytesPerSecond) }
                    Text(if (paused) "Paused" else if (left != null) "${if (left.startsWith("less")) "L${left.drop(1)}" else "About $left"} left" else "Starting", Type.small, ink.second)
                }
            }
            val push = @Composable {
                Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(ink.pressed).clickable(role = Role.Button) { graph.scope.launch { graph.downloads.pause(!paused) } }, Alignment.Center) {
                    Icon(if (paused) Icons.play else Icons.pause, if (paused) "Go on" else "Pause downloads")
                }
            }
            if (large) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    cover()
                    push()
                }
                words(Modifier)
            } else Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                cover()
                words(Modifier.weight(1f))
                push()
            }
        }
        if (now.pageWords() != null) Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (now.total == 0) Unit else if (now.inMegabytes) PageGrid(now.done, 0, now.total, Modifier, "${now.pageWords()} are here") else PageGrid(now.done, if (now.active) 2 else 0, now.total)
            // Where it waits, the words above say how many there are.
            if (why == null) Row {
                Text(if (now.inMegabytes) "${now.pageWords()}, all its pages in one file" else "${now.pageWords()} checked", Type.small, modifier = Modifier.weight(1f))
                if (!large && now.active && pace.bytesPerSecond > 0) Text("${sizeWords(pace.bytesPerSecond)}/s", Type.small, ink.second)
            }
        }
        if (!paused) PushOn(graph, now, paused = false)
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
    val (fill, edge) = ink.ready to ink.read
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

private val LINE = 80.dp

/** The waiting series. A line can be pulled to another place, and with TalkBack moved up. */
@Composable
private fun Lines(graph: Graph, lines: List<Waiting>, rows: Map<String, Pair<Origin, SeriesRow?>>, pace: Pace, modifier: Modifier, onSeries: (Long) -> Unit) {
    val large = LocalDensity.current.fontScale > 1.3f
    // With large text the lines aren't all as high as each other.
    val heights = remember { HashMap<String, Int>() }
    var held by remember { mutableStateOf<String?>(null) }
    var by by remember { mutableFloatStateOf(0f) }
    var order by remember { mutableStateOf<List<String>?>(null) }
    // While one is held the order is the hand's, and otherwise that of the downloader.
    val shown = order?.let { keys -> lines.sortedBy { line -> keys.indexOf(line.key).let { if (it < 0) Int.MAX_VALUE else it } } } ?: lines
    val latest by rememberUpdatedState(shown)
    fun settle(keys: List<String>) = graph.scope.launch {
        graph.downloads.engine.first(keys.flatMap { key -> latest.firstOrNull { it.key == key }?.chapters.orEmpty() }.map { it.label.key })
        order = null
    }
    Column(modifier) {
        for (line in shown) androidx.compose.runtime.key(line.key) {
            val (origin, row) = rows[line.key] ?: (null to null)
            val covers = graph.library.covers
            // Going by what the source says about the sizes. Without that nobody can know.
            val bytes by produceState<Long?>(null, line.key, line.chapters.size, row == null) {
                if (origin != null && row != null) value = withContext(Dispatchers.Default) {
                    val keys = line.chapters.mapTo(HashSet()) { it.label.key }
                    Plan.of(origin, graph.library.chapters(row.series.id).first(), stayAhead = 1) { null }.run { bytes(chapters.filter { it.key in keys }) }
                }
            }
            val isHeld = held == line.key
            Row(
                Modifier.fillMaxWidth().zIndex(if (isHeld) 1f else 0f).graphicsLayer { translationY = if (isHeld) by else 0f }.background(if (isHeld) ink.pressed else ink.ground)
                    .clickable(role = Role.Button) { row?.let { onSeries(it.series.id) } }
                    .onSizeChanged { heights[line.key] = it.height }.heightIn(min = LINE).padding(start = 16.dp, end = 4.dp, top = if (large) 12.dp else 8.dp, bottom = if (large) 12.dp else 8.dp),
                Arrangement.spacedBy(16.dp), if (large) Alignment.Top else Alignment.CenterVertically,
            ) {
                Cover(row?.let { covers.picture(covers.cover(it.series.id), it.series.cover) }, "", Modifier.width(40.dp).aspectRatio(2 / 3f), RoundedCornerShape(6.dp))
                Column(Modifier.weight(1f)) {
                    Text(line.first.label.seriesTitle, Type.strong, lines = if (large) 3 else 1)
                    val why = line.first.why?.takeIf { it != Why.PAUSED && it != Why.NO_CONNECTION && it != Why.NEEDS_WIFI && it != Why.DISK_FULL }
                    val time = bytes?.takeIf { why == null && pace.bytesPerSecond > 0 }?.let { timeWords(it * 1000 / pace.bytesPerSecond) }?.let { if (it.startsWith("less")) it else "about $it" }
                    Text(listOfNotNull(line.words(row?.total ?: 0), why?.words("Its source", line.first.until), time).joinToString(", "), Type.small, ink.second, lines = if (large) 4 else 2)
                }
                if (shown.size > 1) Box(
                    Modifier.size(48.dp).clearAndSetSemantics {
                        contentDescription = "Move ${line.first.label.seriesTitle}"
                        customActions = listOf(
                            CustomAccessibilityAction("Download it first") {
                                settle(listOf(line.key) + latest.map { it.key }.filter { it != line.key })
                                true
                            },
                        )
                    }.pointerInput(line.key) {
                        detectDragGestures(
                            onDragStart = {
                                held = line.key
                                by = 0f
                                order = latest.map { it.key }
                            },
                            onDragEnd = {
                                held = null
                                order?.let(::settle)
                            },
                            onDragCancel = {
                                held = null
                                order = null
                            },
                        ) { change, drag ->
                            change.consume()
                            by += drag.y
                            var keys = order ?: return@detectDragGestures
                            while (true) {
                                val at = keys.indexOf(line.key)
                                val to = if (by > 0) at + 1 else at - 1
                                val step = keys.getOrNull(to)?.let { heights[it] } ?: break
                                if (Math.abs(by) <= step / 2f) break
                                keys = keys.toMutableList().apply { add(to, removeAt(at)) }
                                by -= if (to > at) step else -step
                            }
                            order = keys
                        }
                    },
                    Alignment.Center,
                ) { Icon(Icons.grip, color = ink.third) }
            }
        }
    }
}

/** Something that only a person can put right, with the one button that does it. */
@Composable
private fun StuckLine(graph: Graph, line: Waiting, row: SeriesRow?, sourceName: String, modifier: Modifier, onSeries: (Long) -> Unit, onServer: (String?) -> Unit) {
    val covers = graph.library.covers
    val why = line.trouble ?: return
    val large = LocalDensity.current.fontScale > 1.3f
    val help = @Composable { wide: Modifier ->
        when (why) {
            Why.SIGN_IN, Why.SOURCE_MISSING -> Button("Sign in", wide, kind = ButtonKind.QUIET, side = 16.dp) { onServer(line.first.label.source) }
            Why.NOT_ALLOWED -> NeedsYouMark(description = null)
            else -> Button("Retry", wide, kind = ButtonKind.QUIET, side = 16.dp) { graph.scope.launch { graph.downloads.retry(line.chapters.map { it.label.key }) } }
        }
    }
    // The pages that did arrive are kept, so it says how many didn't.
    val one = line.first
    val lost = if (one.toFix > 0) one.toFix else one.total - one.done
    val isCounted = line.chapters.size == 1 && (why == Why.PAGE_REFUSED || why == Why.PAGES_GONE) && !one.inMegabytes && one.total > 0 && lost > 0
    val what = if (isCounted) "${countWords(lost, "page")} didn’t arrive${againWords(one.until)}" else why.words(sourceName, one.until)
    Column(modifier.fillMaxWidth().clickable(role = Role.Button) { row?.let { onSeries(it.series.id) } }.heightIn(min = LINE).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = if (large) Alignment.Top else Alignment.CenterVertically) {
            Cover(row?.let { covers.picture(covers.cover(it.series.id), it.series.cover) }, "", Modifier.width(40.dp).aspectRatio(2 / 3f), RoundedCornerShape(6.dp))
            Column(Modifier.weight(1f)) {
                Text(one.label.seriesTitle, Type.strong, lines = if (large) 3 else 1)
                Text("${line.words(row?.total ?: 0)}: $what", Type.small, ink.needsYou, lines = if (large) Int.MAX_VALUE else 4)
            }
            if (!large) help(Modifier)
        }
        if (large) help(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun ReadyLine(graph: Graph, row: SeriesRow, modifier: Modifier, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit) {
    val covers = graph.library.covers
    val chapters by remember(row.series.id) { graph.library.chapters(row.series.id) }.collectAsStateWithLifecycle(emptyList())
    val next = chapters.next()?.takeIf { it.chapter.state != io.github.abuctf.yomu.data.State.AWAY } ?: chapters.firstOrNull { !it.isRead && it.chapter.state == io.github.abuctf.yomu.data.State.READY }
    Row(modifier.fillMaxWidth().clickable(role = Role.Button) { onSeries(row.series.id) }.heightIn(min = LINE).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Cover(covers.picture(covers.cover(row.series.id), row.series.cover), "", Modifier.width(40.dp).aspectRatio(2 / 3f), RoundedCornerShape(6.dp))
        Column(Modifier.weight(1f)) {
            Text(row.series.title, Type.strong, lines = if (LocalDensity.current.fontScale > 1.3f) 3 else 1)
            Text(listOfNotNull(next?.chapter?.label(), "${row.ready} ready").joinToString(", "), Type.small, ink.second, lines = 2)
        }
        if (next != null) Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(ink.pressed).clickable(role = Role.Button) { onRead(row.series.id, next.chapter.id) }, Alignment.Center) { Icon(Icons.play, "Read ${next.chapter.label()} of ${row.series.title}") }
    }
}
