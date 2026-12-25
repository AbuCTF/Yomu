package io.github.abuctf.yomu.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Added
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.Sort
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.downloads.readWords
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.Chip
import io.github.abuctf.yomu.look.Cover
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LinkRow
import io.github.abuctf.yomu.look.NeedsYouMark
import io.github.abuctf.yomu.look.PickRow
import io.github.abuctf.yomu.look.ReadingBar
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.hasTwoSides
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.reader.Sheet
import kotlinx.coroutines.launch
import yomu.comic.NaturalOrder

private enum class Filter { ALL, READY, NEW, FINISHED }

private enum class Ask { NOTHING, SORT, ADD }

@Composable
fun LibraryScreen(graph: Graph, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit, onSettings: () -> Unit, onDiscover: () -> Unit, onSearch: () -> Unit, onServer: () -> Unit, onNotice: (Notice) -> Unit, sheets: OpenSheets, onStorage: () -> Unit = {}, open: Long? = null, onBeside: (Long) -> Unit = {}) {
    if (!hasTwoSides()) return Shelf(graph, false, onSeries, onRead, onSettings, onDiscover, onSearch, onServer, onNotice)
    // On a tablet the series is next to the library: the one that was tapped, or the one that was read last.
    val shelf by remember { graph.library.shelf }.collectAsStateWithLifecycle(null)
    var tapped by rememberSaveable(open) { mutableStateOf(open) }
    val all = shelf ?: return Box(Modifier.fillMaxSize().background(ink.ground))
    val now = all.firstOrNull { it.series.id == tapped } ?: all.maxByOrNull { maxOf(it.series.openedAt, it.series.addedAt) }
    if (now == null) return Shelf(graph, false, onSeries, onRead, onSettings, onDiscover, onSearch, onServer, onNotice)
    Row {
        Box(Modifier.width(408.dp)) { Shelf(graph, true, onSeries = { tapped = it; onBeside(it) }, onRead, onSettings, onDiscover, onSearch, onServer, onNotice) }
        val safe = safeArea()
        val id = now.series.id
        LaunchedEffect(id) { sheets.only(id) }
        Box(Modifier.weight(1f).padding(top = maxOf(24.dp, safe.calculateTopPadding()), end = 24.dp + safe.calculateEndPadding(LocalLayoutDirection.current)).clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))) {
            key(id) { SeriesScreen(graph, id, onRead = { onRead(id, it) }, onStorage, onBack = {}, onGone = {}, onNotice, sheets.of(id), isBeside = true) }
        }
    }
}

/** The covers. [isBeside] a series there is less room, and no card to go on reading: that is what the series is for. */
@Composable
private fun Shelf(graph: Graph, isBeside: Boolean, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit, onSettings: () -> Unit, onDiscover: () -> Unit, onSearch: () -> Unit, onServer: () -> Unit, onNotice: (Notice) -> Unit) {
    val library = graph.library
    val scope = rememberCoroutineScope()
    val loaded by produceState<List<SeriesRow>?>(null) { library.shelf.collect { value = it } }
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val looking by library.looking.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var ask by remember { mutableStateOf(Ask.NOTHING) }

    val add = rememberAdd(graph, onSeries, onNotice)

    val shelf = loaded ?: return Box(Modifier.fillMaxSize().background(ink.ground))
    val safe = safeArea()
    if (shelf.isEmpty()) {
        EmptyLibrary(looking, safe, onDiscover, onServer, onFiles = { ask = Ask.ADD }, onSettings)
        if (ask == Ask.ADD) AddSheet(add) { ask = Ask.NOTHING }
        return
    }

    val shown = remember(shelf, filter, prefs.sort) { shelf.filter(filter::fits).sortedWith(prefs.sort.order()) }
    val last = shelf.filter { it.series.openedAt > 0 }.maxByOrNull { it.series.openedAt }
    val side = LocalLayoutDirection.current
    val isWide = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= 600.dp
    val edge = if (isWide) 24.dp else 16.dp
    LazyVerticalGrid(
        columns = GridCells.Adaptive(coverWidth()),
        modifier = Modifier.fillMaxSize().background(ink.ground),
        contentPadding = PaddingValues(start = edge + safe.calculateStartPadding(side), end = edge + if (isBeside) 0.dp else safe.calculateEndPadding(side), top = safe.calculateTopPadding(), bottom = 4.dp + safe.calculateBottomPadding()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "top", span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(bottom = 8.dp)) {
                TopBar("Library", null, Modifier.outdent(edge).padding(horizontal = edge - 16.dp)) {
                    IconButton(Icons.search, "Search", onClick = onSearch)
                    IconButton(Icons.sort, "Sort", onClick = { ask = Ask.SORT })
                    IconButton(Icons.sliders, "Settings", onClick = onSettings)
                }
                if (last != null && !isBeside) ContinueCard(graph, last, isWide, onSeries, onRead)
                Row(Modifier.outdent(edge).horizontalScroll(rememberScrollState()).padding(start = edge, end = edge, top = if (last != null && !isBeside) 12.dp else 0.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
                    for (choice in Filter.entries) {
                        Chip(if (choice == Filter.FINISHED) choice.label else "${choice.label} ${shelf.count(choice::fits)}", filter == choice) { filter = choice }
                    }
                }
                looking?.let { Text(if (it == 0) "Looking through the folder" else "Looking through the folder, $it files so far", Type.small, ink.second, Modifier.padding(top = 8.dp)) }
            }
        }
        items(shown, key = { it.series.id }) { row -> SeriesCell(graph, row, Modifier.animateItem().padding(bottom = 20.dp)) { onSeries(row.series.id) } }
        if (shown.isEmpty()) item(key = "none", span = { GridItemSpan(maxLineSpan) }) { Text(filter.none, color = ink.second) }
    }

    when (ask) {
        Ask.NOTHING -> {}
        Ask.SORT -> Sheet({ ask = Ask.NOTHING }) {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup().padding(bottom = 24.dp)) {
                Heading("Sort by", modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                for (sort in Sort.entries) PickRow(sort.label, prefs.sort == sort) {
                    graph.settings.change { it.copy(sort = sort) }
                    ask = Ask.NOTHING
                }
            }
        }
        Ask.ADD -> AddSheet(add) { ask = Ask.NOTHING }
    }
}

/** Two covers across on a small phone, three on a usual one, five or more on a tablet. Large text needs wider ones. */
@Composable
internal fun coverWidth(): Dp = 104.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)

private val Filter.label get() = when (this) {
    Filter.ALL -> "All"
    Filter.READY -> "Ready"
    Filter.NEW -> "New"
    Filter.FINISHED -> "Finished"
}

private val Filter.none get() = when (this) {
    Filter.ALL -> "Nothing here yet"
    Filter.READY -> "No series has a chapter that is ready and not read yet"
    Filter.NEW -> "No series has new chapters since you last read it"
    Filter.FINISHED -> "No series is read to its end yet"
}

private fun Filter.fits(row: SeriesRow): Boolean = when (this) {
    Filter.ALL -> true
    Filter.READY -> row.ready > 0
    Filter.NEW -> row.fresh > 0
    Filter.FINISHED -> row.total > 0 && row.read == row.total
}

private val Sort.label get() = when (this) {
    Sort.LAST_READ -> "Last read"
    Sort.TITLE -> "Title"
    Sort.MOST_READY -> "Most ready"
    Sort.ADDED -> "Last added"
}

private fun Sort.order(): Comparator<SeriesRow> {
    val byTitle = Comparator<SeriesRow> { a, b -> NaturalOrder.compare(a.series.title, b.series.title) }
    return when (this) {
        Sort.LAST_READ -> compareByDescending<SeriesRow> { maxOf(it.series.openedAt, it.series.addedAt) }.then(byTitle)
        Sort.TITLE -> byTitle
        Sort.MOST_READY -> compareByDescending<SeriesRow> { it.ready }.then(byTitle)
        Sort.ADDED -> compareByDescending<SeriesRow> { it.series.addedAt }.then(byTitle)
    }
}

/** What can be said about a series in two or three words. */
internal fun SeriesRow.words(): String = when {
    ready > 0 && read + ready == total -> if (total == 1) "Ready" else if (ready == 1) "Last one ready" else "All $ready ready"
    ready > 0 -> "$ready ready"
    total > 0 && read == total -> "All read"
    unchecked > 0 -> "Checking"
    flawed > 0 -> "Pages missing"
    broken > 0 -> "Can’t be opened"
    total > 0 -> "None ready"
    else -> "No chapters"
}

@Composable
private fun ContinueCard(graph: Graph, row: SeriesRow, isWide: Boolean, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit) {
    val chapters by remember(row.series.id) { graph.library.chapters(row.series.id) }.collectAsStateWithLifecycle(emptyList<ChapterRow>())
    val next = chapters.next()
    val covers = graph.library.covers
    val saved by covers.places.collectAsStateWithLifecycle()
    val scene = covers.picture(covers.place(row.series.id), saved)
    val cover = if (row.mayCrop) covers.picture(covers.cover(row.series.id), row.series.cover) else null
    val bar = @Composable { modifier: Modifier -> ReadingBar(row.read, row.ready, row.total - row.read - row.ready, 6.dp, modifier) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ink.raised).clickable(role = Role.Button) { onSeries(row.series.id) },
    ) {
        val words = @Composable { modifier: Modifier ->
            Column(modifier) {
                Heading(row.series.title, lines = 2)
                Text(next?.let { "${it.chapter.label()}${it.partWords()}" } ?: "All ${row.total} chapters read", Type.small, ink.second, lines = 2)
            }
        }
        val button = @Composable { modifier: Modifier ->
            if (next != null) Button(if (next.isStarted || row.read > 0) "Continue" else "Read", modifier) { onRead(row.series.id, next.chapter.id) }
        }
        if (isWide) {
            Row(Modifier.height(IntrinsicSize.Min)) {
                Cover(scene ?: cover, "", Modifier.width(254.dp).heightIn(min = 176.dp).fillMaxHeight(), RoundedCornerShape(0.dp))
                Column(Modifier.weight(1f).padding(start = 24.dp, top = 16.dp, end = 16.dp, bottom = 16.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
                    words(Modifier)
                    button(Modifier)
                }
            }
            bar(Modifier)
            return@Column
        }
        Cover(scene ?: cover, "", Modifier.fillMaxWidth().aspectRatio(328 / 151f), RoundedCornerShape(0.dp))
        bar(Modifier.padding(top = 2.dp))
        if (LocalDensity.current.fontScale > 1.3f) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
                words(Modifier)
                button(Modifier.fillMaxWidth())
            }
        } else {
            Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                words(Modifier.weight(1f))
                button(Modifier)
            }
        }
    }
}

private fun ChapterRow.partWords() = if (isStarted) ", ${readWords()}" else ""

@Composable
private fun SeriesCell(graph: Graph, row: SeriesRow, modifier: Modifier, onClick: () -> Unit) {
    val covers = graph.library.covers
    Column(modifier.clip(RoundedCornerShape(8.dp)).combinedClickable(role = Role.Button, onClick = onClick), Arrangement.spacedBy(8.dp)) {
        Cover(covers.picture(covers.cover(row.series.id), row.series.cover), row.series.title, Modifier.fillMaxWidth().aspectRatio(2 / 3f))
        ReadingBar(row.read, row.ready, row.total - row.read - row.ready, 4.dp)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(row.series.title, Type.cover, lines = 2)
            val color = if (row.ready > 0) ink.ready else if (row.flawed + row.broken > 0 && row.unchecked == 0) ink.needsYou else ink.second
            if (color == ink.needsYou) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                NeedsYouMark(Modifier.size(16.dp), null)
                Text(row.words(), Type.tiny, color)
            } else Text(row.words(), Type.tiny, color)
        }
    }
}

@Composable
private fun EmptyLibrary(looking: Int?, safe: PaddingValues, onDiscover: () -> Unit, onServer: () -> Unit, onFiles: () -> Unit, onSettings: () -> Unit) {
    val side = LocalLayoutDirection.current
    Column(
        Modifier.fillMaxSize().background(ink.ground).verticalScroll(rememberScrollState())
            .padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side), top = safe.calculateTopPadding(), bottom = 24.dp + safe.calculateBottomPadding()),
    ) {
        TopBar("Library", null) { IconButton(Icons.sliders, "Settings", onClick = onSettings) }
        Column(Modifier.widthIn(max = 560.dp).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp)) {
            Row(Modifier.clearAndSetSemantics {}, Arrangement.spacedBy(8.dp)) {
                val line = ink.read
                repeat(3) {
                    Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(2 / 3f).drawBehind {
                                val thick = 1.5.dp.toPx()
                                drawRoundRect(
                                    line, Offset(thick / 2, thick / 2), Size(size.width - thick, size.height - thick), CornerRadius(8.dp.toPx() - thick / 2),
                                    Stroke(thick, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), thick))),
                                )
                            },
                        )
                        ReadingBar(0, 0, 0, 4.dp)
                    }
                }
            }
            Heading("Nothing here yet", Type.screen, modifier = Modifier.padding(top = 32.dp), lines = 3)
            Text(
                if (looking == null) "Whatever you read or download stays here."
                else if (looking == 0) "Looking through the folder" else "Looking through the folder, $looking files so far",
                color = ink.second, modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
            )
            Button("Find something to read", Modifier.fillMaxWidth(), height = 56.dp, onClick = onDiscover)
        }
        Heading("Add your own comics", modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp))
        Column(Modifier.widthIn(max = 560.dp)) {
            IconRow(Icons.folder, "Open files on this phone", "CBZ, ZIP or a folder of images", onClick = onFiles)
            IconRow(Icons.server, "Connect your own server", "Komga, Kavita or an OPDS address", onClick = onServer)
        }
    }
}
