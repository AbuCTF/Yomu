package io.github.abuctf.yomu.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.PageNotes
import io.github.abuctf.yomu.data.PageTrouble
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.data.picture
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
import io.github.abuctf.yomu.look.ReadingBar
import io.github.abuctf.yomu.look.ReadyMark
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.WaitingMark
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.reader.Sheet
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
fun SeriesScreen(graph: Graph, id: Long, onRead: (Long) -> Unit, onBack: () -> Unit, onGone: () -> Unit, onNotice: (Notice) -> Unit) {
    val library = graph.library
    val series by remember(id) { library.series(id) }.collectAsStateWithLifecycle(null)
    // Its files can be moved into another series while it is open here, or while a chapter of it is being read.
    LaunchedEffect(id) {
        library.series(id).first { it == null }
        onGone()
    }
    val loaded by produceState<List<ChapterRow>?>(null, id) { library.chapters(id).collect { value = it } }
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<ChapterRow?>(null) }
    val now = series
    val rows = loaded
    if (now == null || rows == null) return Box(Modifier.fillMaxSize().background(ink.ground))
    val next = rows.next()
    val shown = remember(rows, prefs.newestFirst) { if (prefs.newestFirst) rows.asReversed() else rows }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // Start at the chapter to read next, with the one before it still in view.
    LaunchedEffect(id) {
        val at = shown.indexOfFirst { it.chapter.id == next?.chapter?.id }
        if (at > 8) list.scrollToItem(at + HEAD_ITEMS - 1)
    }

    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val side = LocalLayoutDirection.current
    val edges = Modifier.padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side))
    BoxWithConstraints(Modifier.fillMaxSize().background(ink.ground)) {
        // Not on a phone that lies on its side: the head needs the height.
        val wide = maxWidth >= 840.dp && maxHeight >= 480.dp
        val head = @Composable { Head(graph, now, rows, next, onRead) }
        Column(edges) {
            TopBar(null, onBack, Modifier.padding(top = safe.calculateTopPadding())) { IconButton(Icons.more, "More", onClick = { menu = true }) }
            Row {
                if (wide) Column(Modifier.width(360.dp).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) { head() }
                LazyColumn(Modifier.weight(1f).widthIn(max = 720.dp), list, PaddingValues(bottom = 24.dp + safe.calculateBottomPadding())) {
                    if (!wide) item(key = "head") { head() }
                    item(key = "bar") {
                        Column {
                            if (!wide) Divider()
                            Row(Modifier.heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                                Heading(if (rows.size == 1) "1 chapter" else "${rows.size} chapters", modifier = Modifier.weight(1f))
                                if (rows.size > 12 && next != null) Button("Go to ${next.chapter.number ?: "next"}", kind = ButtonKind.QUIET, height = 40.dp) {
                                    scope.launch { list.animateScrollToItem((shown.indexOf(next) + if (wide) 1 else HEAD_ITEMS).coerceAtLeast(0)) }
                                }
                                IconButton(Icons.sort, if (prefs.newestFirst) "Show the first chapter first" else "Show the newest chapter first") { graph.settings.change { it.copy(newestFirst = !it.newestFirst) } }
                            }
                        }
                    }
                    items(shown, key = { it.chapter.id }) { row ->
                        ChapterLine(row, isHere = row.chapter.id == next?.chapter?.id, Modifier.animateItem(), onMore = { chosen = row }) { onRead(row.chapter.id) }
                    }
                }
            }
        }
    }

    if (menu) Sheet({ menu = false }) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Heading(now.title, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
            LinkRow("Mark all chapters as read") {
                menu = false
                graph.scope.launch { library.setRead(now, rows.filter { !it.isRead }.map { it.chapter }, true) }
            }
            LinkRow("Mark all chapters as not read", more = "Yomu forgets how far you were") {
                menu = false
                graph.scope.launch { library.setRead(now, rows.map { it.chapter }, false) }
            }
            LinkRow("Take it out of the library", more = "The files and your place in them stay") {
                menu = false
                graph.scope.launch { library.remove(id) }
                onBack()
                onNotice(Notice("${now.title} is out of the library", "Undo") { graph.scope.launch { library.putBack(id) } })
            }
        }
    }
    chosen?.let { row ->
        Sheet({ chosen = null }) {
            Column(Modifier.padding(bottom = 24.dp)) {
                Heading(row.chapter.label(), modifier = Modifier.padding(horizontal = 16.dp))
                Text(row.chapter.fileName, Type.small, ink.second, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                row.troubles().forEach { Text(it, Type.small, ink.needsYou, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
                val before = rows.take(rows.indexOf(row) + 1).filter { !it.isRead }
                LinkRow(if (row.isRead) "Mark as not read" else "Mark as read") {
                    chosen = null
                    graph.scope.launch { library.setRead(now, listOf(row.chapter), !row.isRead) }
                }
                if (before.size > 1) LinkRow("Mark everything up to here as read", more = "${before.size} chapters") {
                    chosen = null
                    graph.scope.launch { library.setRead(now, before.map { it.chapter }, true) }
                }
                if (row.chapter.state != State.READY) LinkRow("Look at its pages again") {
                    chosen = null
                    graph.scope.launch { library.lookAt(row.chapter.id) }
                }
            }
        }
    }
}

/** The head and the bar above the first chapter. */
private const val HEAD_ITEMS = 2

@Composable
private fun Head(graph: Graph, series: Series, rows: List<ChapterRow>, next: ChapterRow?, onRead: (Long) -> Unit) {
    val covers = graph.library.covers
    val read = rows.count { it.isRead }
    val ready = rows.count { !it.isRead && it.chapter.state == State.READY }
    val other = rows.size - read - ready
    Column {
        Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp), Alignment.Bottom) {
            Cover(covers.picture(covers.cover(series.id), series.cover), "", Modifier.width(104.dp).aspectRatio(2 / 3f))
            Column(Modifier.weight(1f)) {
                Heading(series.title, Type.screen, lines = 5)
                val bytes = rows.sumOf { it.chapter.bytes }
                if (bytes > 0) Text("${sizeWords(bytes)} on this phone", Type.small, ink.second, Modifier.padding(top = 8.dp))
            }
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp), Arrangement.spacedBy(12.dp)) {
            ReadingBar(read, ready, other, 12.dp)
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                Count(read, "read", ink.read, Modifier.weight(1f))
                Count(ready, "ready", ink.ready, Modifier.weight(1f))
                if (other > 0) Count(other, if (rows.any { it.chapter.state == State.NEW }) "being checked" else "not complete", null, Modifier.weight(1.4f))
            }
        }
        if (next != null) {
            val verb = if (next.isStarted) "Continue" else "Read"
            Button("$verb ${next.chapter.lowLabel()}", Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp), Icons.play, height = 56.dp) { onRead(next.chapter.id) }
        } else if (rows.isNotEmpty()) {
            Text("You have read every chapter you have", color = ink.second, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 16.dp))
        }
    }
}

@Composable
private fun Count(count: Int, label: String, fill: Color?, modifier: Modifier) {
    val shape = RoundedCornerShape(4.dp)
    Row(modifier, Arrangement.spacedBy(8.dp)) {
        Box(Modifier.padding(top = 8.dp).size(12.dp, 8.dp).then(if (fill != null) Modifier.background(fill, shape) else Modifier.border(1.dp, ink.read, shape)))
        Column {
            Text("$count", Type.strong)
            Text(label, Type.tiny, ink.second)
        }
    }
}

/** "The number, the name, and what about it." The same line in the series and in the reader. */
@Composable
fun ChapterLine(row: ChapterRow, isHere: Boolean, modifier: Modifier = Modifier, onMore: (() -> Unit)? = null, onClick: () -> Unit) {
    val chapter = row.chapter
    val color = if (row.isRead) ink.third else ink.ink
    Row(
        modifier.fillMaxWidth().background(if (isHere) ink.pressed.copy(alpha = 0.6f) else Color.Transparent)
            .combinedClickable(role = Role.Button, onLongClick = onMore, onLongClickLabel = "More about this chapter".takeIf { onMore != null }, onClick = onClick)
            .heightIn(min = 64.dp).padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterVertically,
    ) {
        if (chapter.number != null) Text(chapter.number, Type.strong, color, Modifier.widthIn(min = 32.dp))
        Column(Modifier.weight(1f)) {
            Text(chapter.title ?: chapter.label(), if (isHere) Type.strong else Type.body, color, lines = 2)
            val (words, wordColor) = row.words()
            Text(words, Type.small, wordColor ?: if (row.isRead) ink.third else ink.second, lines = 2)
        }
        Box(Modifier.size(48.dp), Alignment.Center) {
            when (chapter.state) {
                State.READY -> ReadyMark()
                State.NEW -> WaitingMark()
                State.AWAY -> Icon(Icons.download, "Not on this phone", ink.second)
                else -> NeedsYouMark()
            }
        }
    }
}

@Composable
private fun ChapterRow.words(): Pair<String, Color?> {
    val place = if (isRead) "Read" else if (isStarted) "${Math.round((part ?: 0.0) * 100)}% read" else null
    val pages = if (chapter.pages == 1) "1 page" else "${chapter.pages} pages"
    return when (chapter.state) {
        State.READY -> (place ?: pages) to null
        State.NEW -> (place ?: "Checking its pages") to null
        State.FLAWED -> listOfNotNull(place, troubles().firstOrNull()).joinToString(", ") to ink.needsYou
        State.BROKEN -> (if (chapter.pages == 0) "Can’t be opened" else "None of its pages can be shown") to ink.needsYou
        State.GONE -> "The file isn’t there any more" to ink.needsYou
        State.AWAY -> listOfNotNull(place, chapter.bytes.takeIf { it > 0 }?.let(::sizeWords)).joinToString(", ").ifEmpty { "Not on this phone" } to null
    }
}

/** What is wrong with a chapter, at most a few lines. */
internal fun ChapterRow.troubles(): List<String> {
    val notes = PageNotes.read(chapter.notes) ?: return listOf()
    val broken = notes.withIndex().filter { it.value.trouble != null && it.value.trouble != PageTrouble.FILE_ENDS }.map { (it.index + 1) to it.value.trouble!! }
    val ends = notes.lastOrNull()?.trouble == PageTrouble.FILE_ENDS
    return buildList {
        if (ends) add("The file is cut off after page ${notes.size - 1}")
        for ((what, pages) in broken.groupBy({ it.second.inShort() }, { it.first })) {
            val list = if (pages.size <= 3) pages.joinToString(", ") else "${pages.take(2).joinToString(", ")} and ${pages.size - 2} more"
            add(if (pages.size == 1) "Page $list ${what.first}" else "Pages $list ${what.second}")
        }
    }
}

/** For one page, and for more. */
private fun PageTrouble.inShort(): Pair<String, String> = when (this) {
    PageTrouble.MISSING -> "is missing" to "are missing"
    PageTrouble.TOO_LARGE -> "is too large for this phone" to "are too large for this phone"
    PageTrouble.NOT_SHOWN_HERE -> "can’t be shown on this phone" to "can’t be shown on this phone"
    else -> "is damaged" to "are damaged"
}

/** "340 MB", "5.9 GB" */
fun sizeWords(bytes: Long): String {
    val mb = bytes / 1_000_000.0
    return when {
        mb >= 1000 -> "%.1f GB".format(java.util.Locale.ROOT, mb / 1000)
        mb >= 10 -> "${Math.round(mb)} MB"
        mb >= 0.1 -> "%.1f MB".format(java.util.Locale.ROOT, mb)
        else -> "${(bytes / 1000).coerceAtLeast(1)} KB"
    }
}

/** Lets a row reach the edges of the screen from inside something that keeps [by] away from them. */
internal fun Modifier.outdent(by: Dp = 16.dp): Modifier = layout { measurable, constraints ->
    val more = by.roundToPx() * 2
    val placeable = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + more, maxWidth = constraints.maxWidth + more))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-more / 2, 0) }
}
