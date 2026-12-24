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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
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
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.data.label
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
import kotlinx.coroutines.launch
import yomu.engine.Pace
import yomu.engine.State
import yomu.engine.Status
import yomu.engine.Why

/** The waiting chapters of one series that follow each other in the queue, or one that needs somebody. */
class Waiting(val chapters: List<Status>) {
    val first = chapters.first()
    val key = first.label.key.run { "$source\n$series" }
    val trouble: Why? = first.why?.takeIf { it.needsYou }

    /** "Chapters 59 to 77", or how many if they have no numbers. */
    fun words(): String {
        val numbers = chapters.mapNotNull { it.label.number }
        return when {
            chapters.size == 1 -> first.words()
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
    val stuck: List<Waiting> = rest.filter { it.why?.needsYou == true }.map { Waiting(listOf(it)) }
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
    val once by downloads.mobileOnce.collectAsStateWithLifecycle()
    val stoppedAt by graph.background.beat.stoppedAt.collectAsStateWithLifecycle()
    val queue = remember(status) { Queue(status.values) }
    val byKey = remember(origins, shelf) { origins.associate { "${it.source}\n${it.series}" to (it to shelf.firstOrNull { row -> row.series.id == it.seriesId }) } }
    var menu by remember { mutableStateOf(false) }
    fun nameOf(status: Status) = byKey["${status.label.source}\n${status.label.series}"]?.first?.sourceName ?: "The source"

    LazyColumn(Modifier.fillMaxSize().background(ink.ground), contentPadding = edges) {
        item(key = "top") { TopBar("Downloads", null) { IconButton(Icons.more, "More") { menu = true } } }
        val now = queue.now
        stoppedAt?.let { at ->
            item(key = "stopped") {
                Stopped(at, isGoingOn = now?.active == true, onHelp = onKeepGoing, onNight = onNight) { graph.background.beat.stoppedAt.value = null }
            }
        }
        item(key = "now") {
            Column(Modifier.widthIn(max = 720.dp).padding(horizontal = 16.dp)) {
                if (now == null) Text(if (queue.isEmpty) "Everything you asked for is here." else "The rest needs you.", color = ink.second, modifier = Modifier.padding(vertical = 8.dp))
                else NowCard(graph, now, byKey[Waiting(listOf(now)).key]?.second, nameOf(now), pace, paused, once, prefs.onlyWifi)
            }
        }
        if (queue.stuck.isNotEmpty()) {
            item(key = "stuck") { Section("Needs you") }
            items(queue.stuck, key = { "x ${it.first.label.key}" }) { StuckLine(graph, it, byKey[it.key]?.second, nameOf(it.first), Modifier.animateItem().widthIn(max = 720.dp), onSeries, onServer) }
        }
        if (queue.next.isNotEmpty()) {
            item(key = "next") { Section("Next, in this order") }
            item(key = "lines") {
                Lines(graph, queue.next, byKey.mapValues { it.value.second }, pace, Modifier.widthIn(max = 720.dp), onSeries)
            }
        }
        item(key = "wifi") {
            Column(Modifier.widthIn(max = 720.dp).padding(top = 8.dp)) {
                Divider(Modifier.padding(horizontal = 16.dp))
                SwitchRow("Only on Wi-Fi", prefs.onlyWifi) { on -> graph.settings.change { it.copy(onlyWifi = on) } }
            }
        }
        val ready = shelf.filter { it.ready > 0 }.sortedByDescending { maxOf(it.series.openedAt, it.series.addedAt) }
        if (ready.isNotEmpty()) {
            item(key = "ready") {
                Column {
                    Section("Ready now")
                    Text("${countWords(ready.sumOf { it.ready }, "chapter")} to read without internet", Type.small, ink.second, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp))
                }
            }
            items(ready, key = { "r ${it.series.id}" }) { ReadyLine(graph, it, Modifier.animateItem().widthIn(max = 720.dp), onSeries, onRead) }
        }
    }

    if (menu) Sheet({ menu = false }) {
        Column(Modifier.padding(bottom = 24.dp)) {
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
                    val waiting = origins.map { it.seriesId to downloads.stop(it.seriesId) }.filter { it.second.isNotEmpty() }
                    onNotice(Notice("${countWords(waiting.sumOf { it.second.size }, "download")} cancelled", "Undo") { graph.scope.launch { for ((id, chapters) in waiting) downloads.get(id, chapters) } })
                }
            }
        }
    }
}

@Composable
private fun Section(title: String) = Heading(title, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp))

/** Some phones end what Android allows. Then it says what helps, and only then. */
@Composable
private fun Stopped(at: Long, isGoingOn: Boolean, onHelp: () -> Unit, onNight: () -> Unit, onClose: () -> Unit) {
    Column(Modifier.widthIn(max = 720.dp).padding(start = 16.dp, end = 16.dp, bottom = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ink.raised).padding(start = 16.dp, bottom = 16.dp)) {
        Row {
            Column(Modifier.weight(1f).padding(top = 16.dp), Arrangement.spacedBy(4.dp)) {
                Heading("Your phone stopped this at ${clockWords(at)}", lines = 3)
                Text(if (isGoingOn) "Nothing was lost. It’s downloading again now." else "Nothing was lost.", Type.small, ink.second)
            }
            IconButton(Icons.close, "Close", color = ink.third, onClick = onClose)
        }
        Column(Modifier.padding(top = 16.dp, end = 16.dp), Arrangement.spacedBy(8.dp)) {
            Button("Stop this happening", Modifier.fillMaxWidth(), kind = ButtonKind.QUIET, onClick = onHelp)
            if (isGoingOn) Button("Finish with the screen on", Modifier.fillMaxWidth(), kind = ButtonKind.QUIET, onClick = onNight)
        }
    }
}

/** The chapter that is arriving, with every one of its pages. */
@Composable
private fun NowCard(graph: Graph, now: Status, row: SeriesRow?, sourceName: String, pace: Pace, paused: Boolean, once: Boolean, onlyWifi: Boolean) {
    val covers = graph.library.covers
    val why = now.why.takeIf { !now.active }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ink.raised).padding(16.dp), Arrangement.spacedBy(16.dp)) {
        if (why != null && !paused && why != Why.PAUSED) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(if (why == Why.NO_CONNECTION || why == Why.NEEDS_WIFI) Icons.offline else Icons.clock)
            Column(Modifier.weight(1f)) {
                Heading(why.words(sourceName, now.until), lines = 3)
                Text("${now.words()}${now.pageWords()?.takeIf { now.done > 0 }?.let { " is kept at $it" } ?: " comes next"}. It carries on by itself.", Type.small, ink.second)
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(row?.let { covers.picture(covers.cover(it.series.id), it.series.cover) }, "", Modifier.width(48.dp).aspectRatio(2 / 3f), RoundedCornerShape(6.dp))
            Column(Modifier.weight(1f)) {
                Text(now.label.seriesTitle, Type.small, ink.second, lines = 1)
                Heading(now.words(), lines = 2)
                val left = now.bytesLeft()?.takeIf { pace.bytesPerSecond > 0 }?.let { timeWords(it * 1000 / pace.bytesPerSecond) }
                Text(if (paused) "Paused" else if (left != null) "${if (left.startsWith("less")) "L${left.drop(1)}" else "About $left"} left" else "Starting", Type.small, ink.second)
            }
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(ink.pressed).clickable(role = Role.Button) { graph.scope.launch { graph.downloads.pause(!paused) } }, Alignment.Center) {
                Icon(if (paused) Icons.play else Icons.pause, if (paused) "Go on" else "Pause downloads")
            }
        }
        if (now.total > 0) {
            if (now.inMegabytes) PageGrid(now.done, 0, now.total, Modifier, "${now.pageWords()} are here") else PageGrid(now.done, if (now.active) 2 else 0, now.total)
            Row {
                Text(if (now.inMegabytes) "${now.pageWords()}, all its pages in one file" else "${now.pageWords()} checked", Type.small, ink.second, Modifier.weight(1f))
                if (now.active && pace.bytesPerSecond > 0) Text("${sizeWords(pace.bytesPerSecond)}/s", Type.small, ink.second)
            }
        }
        if (why == Why.NEEDS_WIFI && onlyWifi && !once) Button("Use mobile data once", Modifier.fillMaxWidth(), kind = ButtonKind.QUIET) { graph.downloads.mobileOnce.value = true }
        if (why == Why.SERVER_BUSY || why == Why.SERVER_NOT_REACHABLE || why == Why.LINE_TOO_BAD || why == Why.DISK_ERROR) {
            Button("Try now", Modifier.fillMaxWidth(), kind = ButtonKind.QUIET) { graph.scope.launch { graph.downloads.retry(listOf(now.label.key)) } }
        }
    }
}

/** What is still to come of it, going by the pages that are here. */
private fun Status.bytesLeft(): Long? = when {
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
                    drawRoundRect(if (i < full + arriving) fill else edge, at + Offset(thick / 2, thick / 2), Size(width - thick, height - thick), round, Stroke(thick))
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
private fun Lines(graph: Graph, lines: List<Waiting>, rows: Map<String, SeriesRow?>, pace: Pace, modifier: Modifier, onSeries: (Long) -> Unit) {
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
            val row = rows[line.key]
            val covers = graph.library.covers
            val isHeld = held == line.key
            Row(
                Modifier.fillMaxWidth().zIndex(if (isHeld) 1f else 0f).graphicsLayer { translationY = if (isHeld) by else 0f }.background(if (isHeld) ink.pressed else ink.ground)
                    .clickable(role = Role.Button) { row?.let { onSeries(it.series.id) } }.height(LINE).padding(start = 16.dp, end = 4.dp),
                Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
            ) {
                Cover(row?.let { covers.picture(covers.cover(it.series.id), it.series.cover) }, "", Modifier.width(40.dp).aspectRatio(2 / 3f), RoundedCornerShape(6.dp))
                Column(Modifier.weight(1f)) {
                    Text(line.first.label.seriesTitle, Type.strong, lines = 1)
                    val why = line.first.why?.takeIf { it != Why.PAUSED && it != Why.NO_CONNECTION && it != Why.NEEDS_WIFI }
                    Text(listOfNotNull(line.words(), why?.words("Its source", line.first.until)).joinToString(", "), Type.small, ink.second, lines = 2)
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
                        val step = LINE.toPx()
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
                            val keys = order ?: return@detectDragGestures
                            val at = keys.indexOf(line.key)
                            val to = (at + Math.round(by / step)).coerceIn(0, keys.size - 1)
                            if (to != at) {
                                order = keys.toMutableList().apply { add(to, removeAt(at)) }
                                by -= (to - at) * step
                            }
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
    Row(modifier.fillMaxWidth().clickable(role = Role.Button) { row?.let { onSeries(it.series.id) } }.heightIn(min = LINE).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Cover(row?.let { covers.picture(covers.cover(it.series.id), it.series.cover) }, "", Modifier.width(40.dp).aspectRatio(2 / 3f), RoundedCornerShape(6.dp))
        val why = line.trouble ?: return@Row
        Column(Modifier.weight(1f)) {
            Text(line.first.label.seriesTitle, Type.strong, lines = 1)
            Text("${line.words()}: ${why.words(sourceName, line.first.until)}", Type.small, ink.needsYou, lines = 4)
        }
        when (why) {
            Why.SIGN_IN, Why.SOURCE_MISSING -> Button("Sign in", kind = ButtonKind.QUIET) { onServer(line.first.label.source.takeIf { why == Why.SIGN_IN }) }
            Why.NOT_ALLOWED -> NeedsYouMark(description = null)
            else -> Button("Retry", kind = ButtonKind.QUIET) { graph.scope.launch { graph.downloads.retry(line.chapters.map { it.label.key }) } }
        }
    }
}

@Composable
private fun ReadyLine(graph: Graph, row: SeriesRow, modifier: Modifier, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit) {
    val covers = graph.library.covers
    val chapters by remember(row.series.id) { graph.library.chapters(row.series.id) }.collectAsStateWithLifecycle(emptyList())
    val next = chapters.next()?.takeIf { it.chapter.state != io.github.abuctf.yomu.data.State.AWAY } ?: chapters.firstOrNull { !it.isRead && it.chapter.state == io.github.abuctf.yomu.data.State.READY }
    Row(modifier.fillMaxWidth().clickable(role = Role.Button) { onSeries(row.series.id) }.heightIn(min = LINE).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Cover(covers.picture(covers.cover(row.series.id), row.series.cover), "", Modifier.width(40.dp).aspectRatio(2 / 3f), RoundedCornerShape(6.dp))
        Column(Modifier.weight(1f)) {
            Text(row.series.title, Type.strong, lines = 1)
            Text(listOfNotNull(next?.chapter?.label(), "${row.ready} ready").joinToString(", "), Type.small, ink.second, lines = 1)
        }
        if (next != null) Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(ink.pressed).clickable(role = Role.Button) { onRead(row.series.id, next.chapter.id) }, Alignment.Center) { Icon(Icons.play, "Read ${next.chapter.label()} of ${row.series.title}") }
    }
}
