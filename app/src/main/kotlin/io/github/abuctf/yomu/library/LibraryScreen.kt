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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.getValue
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
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.Chip
import io.github.abuctf.yomu.look.Cover
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LinkRow
import io.github.abuctf.yomu.look.PickRow
import io.github.abuctf.yomu.look.ReadingBar
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.reader.Sheet
import kotlinx.coroutines.launch
import yomu.comic.NaturalOrder

private enum class Filter { ALL, READY, STARTED, FINISHED }

private enum class Ask { NOTHING, SORT, ADD }

@Composable
fun LibraryScreen(graph: Graph, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit, onSettings: () -> Unit, onNotice: (Notice) -> Unit) {
    val library = graph.library
    val scope = rememberCoroutineScope()
    val loaded by produceState<List<SeriesRow>?>(null) { library.shelf.collect { value = it } }
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val looking by library.looking.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var ask by remember { mutableStateOf(Ask.NOTHING) }

    fun tell(added: Added) = onNotice(
        when (added) {
            is Added.Done -> Notice(added.words(), "Open".takeIf { added.series.size == 1 }) { onSeries(added.firstSeries) }
            is Added.Nothing -> Notice(if (!added.whole) "That folder is still loading. Yomu looks again the next time you open it." else if (added.other > 0) "Those are CBR or other files that Yomu can’t read. Save them as CBZ first." else "No comics there. Yomu reads CBZ, ZIP and folders of pictures.")
            Added.TooMany -> Notice("Too many files for Android to keep open for one app. Pick the folder they are in instead.")
            Added.NoAccess -> Notice("Android didn’t give Yomu access to that. Try picking it again.")
        },
    )
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) graph.scope.launch { tell(library.addFolder(uri)) } }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) graph.scope.launch { tell(library.addFiles(uris)) } }
    // File managers don't agree on a type for CBZ. Some know none, so anything can be picked, and Yomu says so if it can't be read.
    val add = AddActions(folder = { runCatching { pickFolder.launch(null) }.onFailure { onNotice(NO_PICKER) } }, files = { runCatching { pickFiles.launch(arrayOf("*/*")) }.onFailure { onNotice(NO_PICKER) } })

    val shelf = loaded ?: return Box(Modifier.fillMaxSize().background(ink.ground))
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    if (shelf.isEmpty()) {
        EmptyLibrary(looking, safe, add, onSettings)
        return
    }

    val shown = remember(shelf, filter, prefs.sort) { shelf.filter(filter::fits).sortedWith(prefs.sort.order()) }
    val last = shelf.filter { it.series.openedAt > 0 }.maxByOrNull { it.series.openedAt }
    val side = LocalLayoutDirection.current
    LazyVerticalGrid(
        columns = GridCells.Adaptive(coverWidth()),
        modifier = Modifier.fillMaxSize().background(ink.ground),
        contentPadding = PaddingValues(start = 16.dp + safe.calculateStartPadding(side), end = 16.dp + safe.calculateEndPadding(side), top = safe.calculateTopPadding(), bottom = 24.dp + safe.calculateBottomPadding()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(key = "top", span = { GridItemSpan(maxLineSpan) }) {
            Column {
                TopBar("Library", null, Modifier.outdent()) {
                    IconButton(Icons.add, "Add comics", onClick = { ask = Ask.ADD })
                    IconButton(Icons.sort, "Sort", onClick = { ask = Ask.SORT })
                    IconButton(Icons.sliders, "Settings", onClick = onSettings)
                }
                if (last != null) ContinueCard(graph, last, onSeries, onRead)
                Row(Modifier.outdent().horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 12.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
                    for (choice in Filter.entries) {
                        val count = shelf.count(choice::fits)
                        if (count > 0 || choice == Filter.ALL || choice == filter) Chip("${choice.label} $count", filter == choice) { filter = choice }
                    }
                }
                looking?.let { Text(if (it == 0) "Looking through the folder" else "Looking through the folder, $it files so far", Type.small, ink.second, Modifier.padding(top = 8.dp)) }
            }
        }
        items(shown, key = { it.series.id }) { row -> SeriesCell(graph, row, Modifier.animateItem()) { onSeries(row.series.id) } }
        if (shown.isEmpty()) item(key = "none", span = { GridItemSpan(maxLineSpan) }) { Text(filter.none, color = ink.second) }
    }

    when (ask) {
        Ask.NOTHING -> {}
        Ask.SORT -> Sheet({ ask = Ask.NOTHING }) {
            Column(Modifier.selectableGroup().padding(bottom = 24.dp)) {
                Heading("Sort by", modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                for (sort in Sort.entries) PickRow(sort.label, prefs.sort == sort) {
                    graph.settings.change { it.copy(sort = sort) }
                    ask = Ask.NOTHING
                }
            }
        }
        Ask.ADD -> Sheet({ ask = Ask.NOTHING }) {
            Column(Modifier.padding(bottom = 24.dp)) {
                Heading("Add comics", modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                AddRows(add) { ask = Ask.NOTHING }
            }
        }
    }
}

private val NO_PICKER = Notice("This phone has no app to pick files with. Install a file manager first.")

/** Two covers across on a small phone, three on a usual one, five or more on a tablet. Large text needs wider ones. */
@Composable
private fun coverWidth(): Dp {
    val window = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    return (if (window >= 600.dp) 136.dp else 104.dp) * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
}

private class AddActions(val folder: () -> Unit, val files: () -> Unit)

private fun Added.Done.words(): String {
    val chapters = if (newChapters == 1) "1 new chapter" else "$newChapters new chapters"
    val name = if (series.size == 1) series.first() else "${series.size} series"
    val more = if (whole) "" else ". The folder is still loading, and Yomu looks again the next time you open it"
    return (if (newChapters == 0) "$name ${if (series.size == 1) "was" else "were"} already in your library" else "$name, $chapters") + more
}

private val Filter.label get() = when (this) {
    Filter.ALL -> "All"
    Filter.READY -> "Ready"
    Filter.STARTED -> "Started"
    Filter.FINISHED -> "Finished"
}

private val Filter.none get() = when (this) {
    Filter.ALL -> "Nothing here yet"
    Filter.READY -> "No series has a chapter that is ready and not read yet"
    Filter.STARTED -> "No series is started and not finished"
    Filter.FINISHED -> "No series is read to its end yet"
}

private fun Filter.fits(row: SeriesRow): Boolean = when (this) {
    Filter.ALL -> true
    Filter.READY -> row.ready > 0
    Filter.STARTED -> row.read < row.total && (row.read > 0 || row.series.openedAt > 0)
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
    else -> "No chapters"
}

@Composable
private fun ContinueCard(graph: Graph, row: SeriesRow, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit) {
    val chapters by remember(row.series.id) { graph.library.chapters(row.series.id) }.collectAsStateWithLifecycle(emptyList<ChapterRow>())
    val next = chapters.next()
    val covers = graph.library.covers
    val saved by covers.scenes.collectAsStateWithLifecycle()
    val scene = covers.picture(covers.scene(row.series.id), saved)
    val cover = covers.picture(covers.cover(row.series.id), row.series.cover)
    Column(
        Modifier.widthIn(max = 560.dp).clip(RoundedCornerShape(12.dp)).background(ink.raised).clickable(role = Role.Button) { onSeries(row.series.id) },
    ) {
        Cover(scene ?: cover, "", Modifier.fillMaxWidth().aspectRatio(328 / 151f), RoundedCornerShape(0.dp))
        ReadingBar(row.read, row.ready, row.total - row.read - row.ready, 6.dp, Modifier.padding(top = 2.dp))
        val words = @Composable { modifier: Modifier ->
            Column(modifier) {
                Heading(row.series.title, lines = 2)
                Text(next?.let { "${it.chapter.label()}${it.partWords()}" } ?: "All ${row.total} chapters read", Type.small, ink.second, lines = 2)
            }
        }
        val button = @Composable { modifier: Modifier ->
            if (next != null) Button(if (next.isStarted || row.read > 0) "Continue" else "Read", modifier) { onRead(row.series.id, next.chapter.id) }
        }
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

private fun ChapterRow.partWords() = if (isStarted) ", ${Math.round((part ?: 0.0) * 100)}% read" else ""

@Composable
private fun SeriesCell(graph: Graph, row: SeriesRow, modifier: Modifier, onClick: () -> Unit) {
    val covers = graph.library.covers
    Column(modifier.clip(RoundedCornerShape(8.dp)).combinedClickable(role = Role.Button, onClick = onClick), Arrangement.spacedBy(8.dp)) {
        Cover(covers.picture(covers.cover(row.series.id), row.series.cover), row.series.title, Modifier.fillMaxWidth().aspectRatio(2 / 3f))
        ReadingBar(row.read, row.ready, row.total - row.read - row.ready, 4.dp)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(row.series.title, Type.cover, lines = 2)
            val color = if (row.ready > 0) ink.ready else if (row.flawed + row.broken > 0 && row.unchecked == 0) ink.needsYou else ink.second
            Text(row.words(), Type.tiny, color)
        }
    }
}

@Composable
private fun EmptyLibrary(looking: Int?, safe: PaddingValues, add: AddActions, onSettings: () -> Unit) {
    val side = LocalLayoutDirection.current
    Column(
        Modifier.fillMaxSize().background(ink.ground).verticalScroll(rememberScrollState())
            .padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side), top = safe.calculateTopPadding(), bottom = 24.dp + safe.calculateBottomPadding()),
    ) {
        TopBar("Library", null) { IconButton(Icons.sliders, "Settings", onClick = onSettings) }
        Column(Modifier.widthIn(max = 560.dp).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(Modifier.clearAndSetSemantics {}, Arrangement.spacedBy(8.dp)) {
                val line = ink.read
                repeat(3) {
                    Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(2 / 3f).drawBehind {
                                val dash = 5.dp.toPx()
                                drawRoundRect(line, cornerRadius = CornerRadius(8.dp.toPx()), style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash))))
                            },
                        )
                        ReadingBar(0, 0, 0, 4.dp)
                    }
                }
            }
            Heading("Find something to read", Type.screen, modifier = Modifier.padding(top = 32.dp), lines = 3)
            Text(
                if (looking == null) "Pick the comics that are on this phone. Yomu checks every page, so when it says Ready, nothing is missing."
                else if (looking == 0) "Looking through the folder" else "Looking through the folder, $looking files so far",
                color = ink.second, modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
            )
            Button("Pick a folder", Modifier.fillMaxWidth(), Icons.folder, height = 56.dp, onClick = add.folder)
        }
        Column(Modifier.widthIn(max = 560.dp)) { AddRow(Icons.file, "Pick single files", "CBZ or ZIP", add.files) }
    }
}

@Composable
private fun AddRows(add: AddActions, onDone: () -> Unit) {
    AddRow(Icons.folder, "Pick a folder", "One series or a whole shelf. New chapters in it show up by themselves") {
        onDone()
        add.folder()
    }
    AddRow(Icons.file, "Pick single files", "CBZ or ZIP") {
        onDone()
        add.files()
    }
}

@Composable
private fun AddRow(icon: ImageVector, title: String, more: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(ink.pressed), Alignment.Center) { Icon(icon) }
        Column(Modifier.weight(1f)) {
            Text(title, Type.strong)
            Text(more, Type.small, ink.second)
        }
        Icon(Icons.right, color = ink.third)
    }
}
