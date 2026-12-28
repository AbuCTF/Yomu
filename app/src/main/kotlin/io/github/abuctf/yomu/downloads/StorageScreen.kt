package io.github.abuctf.yomu.downloads

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.Removed
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.Stored
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.library.ComicRow
import io.github.abuctf.yomu.library.EDGE
import io.github.abuctf.yomu.library.removeWay
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.library.wide
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Group
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LocalSide
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.SwitchRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.counting
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.listEnd
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.look.textRoom
import io.github.abuctf.yomu.look.upTo
import io.github.abuctf.yomu.reader.meltsBelow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** They are gone at once, and off the phone when the line at the bottom has left without "Undo". Those in [stopped] were still on their way and have left the queue already: "Undo" brings them back too. */
fun removeWithUndo(graph: Graph, chapters: List<Chapter>, onNotice: (Notice) -> Unit, stopped: List<Chapter> = emptyList()) {
    val going = if (chapters.isEmpty()) null else graph.downloads.removeSoon(chapters)
    // A second tap finds some of them gone already, and would count them twice.
    val gone = chapters.filter { going != null && it.id in going.ids }
    val all = gone + stopped
    if (all.isEmpty()) return
    val removed = Removed(gone.size, gone.sumOf { it.bytes }, stopped.size) {
        going?.undo()
        if (stopped.isNotEmpty()) graph.downloads.getBack(stopped.first().seriesId, stopped)
    }
    val words = all.singleOrNull()?.label()?.let { if (gone.isEmpty()) "$it won’t come" else "$it removed, ${sizeWords(removed.bytes)}" } ?: removed.words()
    onNotice(Notice(words, "Undo", onGone = { going?.finish() }, removed = removed))
}

/** The rows only say how large they are. What is removed is looked up when somebody asks for it. */
internal fun removeStored(graph: Graph, some: List<Stored>, onNotice: (Notice) -> Unit) = graph.scope.launch {
    removeWithUndo(graph, graph.downloads.chapters(some.map { it.id }), onNotice)
}

/** What the downloads take up, and the only place besides a comic where they are taken away. */
@Composable
fun StorageScreen(graph: Graph, onBack: () -> Unit, onNotice: (Notice) -> Unit) {
    val stored by remember { graph.library.stored }.collectAsStateWithLifecycle(null)
    val shelf by remember { graph.library.shelf }.collectAsStateWithLifecycle(null)
    val leaving by graph.downloads.leaving.collectAsStateWithLifecycle()
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    // A list of one or none, and null as long as nobody has looked.
    val made by remember { graph.downloads.madeRoom.map(::listOfNotNull) }.collectAsStateWithLifecycle(null)
    var chosen by rememberSaveable { mutableStateOf<Long?>(null) }
    var going by rememberSaveable { mutableStateOf<Going?>(null) }
    var showsOpened by remember { mutableStateOf(false) }
    val filesOff by filesLeaving.collectAsStateWithLifecycle()
    val all = stored?.filter { it.id !in leaving }
    val listed by produceState<List<Opened>?>(null, shelf, filesOff) { value = openedFiles(graph) }
    // A row goes with the tap, and not when the folder was looked through once more.
    val opened = listed?.filter { it.file !in filesOff }
    val free by produceState<Long?>(null, all?.size, filesOff) { value = withContext(Dispatchers.IO) { graph.downloads.free() } }

    val safe = safeArea()
    val direction = LocalLayoutDirection.current
    Column(Modifier.fillMaxSize().page().padding(start = safe.calculateStartPadding(direction), end = safe.calculateEndPadding(direction), top = safe.calculateTopPadding())) {
        TopBar("Storage", onBack)
        // All of it comes at once, or the rows would jump when the last of it is counted.
        val files = opened
        if (all == null || files == null || free == null || made == null) return@Column
        val comics = remember(all) { all.groupBy { it.series.id }.values.sortedByDescending { rows -> rows.sumOf { it.bytes } } }
        val read = all.filter { it.finished == true }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val side = maxOf(EDGE, (maxWidth - 640.dp) / 2)
            val list = rememberLazyListState()
            LazyColumn(Modifier.fillMaxSize().edges(list, top = true), list, PaddingValues(start = side, end = side, bottom = listEnd())) {
                item(key = "sum") {
                    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        if (all.isEmpty()) {
                            Says(if (files.isEmpty()) "Nothing to clear" else "No downloads", "Chapters you download are counted here. Your own files are never touched.")
                            free?.let { Text("${sizeWords(it)} free on this phone.", color = light.soft, modifier = Modifier.padding(top = 12.dp), align = TextAlign.Center) }
                        } else {
                            Sum(all.sumOf { it.bytes }, Modifier.padding(top = 10.dp))
                            Text(listOfNotNull("used by ${countWords(all.size, "chapter")}", free?.let { "${sizeWords(it)} free" }).joinToString(". ", postfix = "."), color = light.soft, modifier = Modifier.padding(top = 8.dp), align = TextAlign.Center)
                            if (read.isNotEmpty()) Button("Remove what I’ve read, frees ${sizeWords(read.sumOf { it.bytes })}", Modifier.padding(top = 16.dp).wide(), kind = ButtonKind.WHITE, side = 8.dp) { removeStored(graph, read, onNotice) }
                            Text(
                                if (read.isEmpty()) "None of these are read yet." else "${countWords(read.size, "chapter")}. You can undo this for 10 seconds.", Type.small, light.soft,
                                Modifier.padding(top = if (read.isEmpty()) 4.dp else 8.dp), align = TextAlign.Center,
                            )
                        }
                    }
                }
                if (all.isNotEmpty() || prefs.makesRoom) item(key = "room") {
                    Column(Modifier.animateItem().padding(bottom = 24.dp)) {
                        CompositionLocalProvider(LocalSide provides 18.dp) {
                            Group { SwitchRow("Make room by itself", prefs.makesRoom, more = "When less than 500 MB is free, Yomu removes the chapters you read longest ago. The last 3 of each comic stay.") { on -> graph.settings.change { it.copy(makesRoom = on) } } }
                        }
                        made?.firstOrNull()?.let { Text(it.words(), Type.small, light.soft, Modifier.fillMaxWidth().padding(top = 8.dp), align = TextAlign.Center) }
                    }
                }
                items(comics, key = { it.first().series.id }) { rows ->
                    val series = rows.first().series
                    val mayCrop = shelf?.firstOrNull { it.series.id == series.id }?.mayCrop != false
                    ComicRow(graph, series, mayCrop, rows.readWords(), Modifier.animateItem().padding(bottom = 8.dp), sizeWords(rows.sumOf { it.bytes })) {
                        // Here and not when it closes, because the sheet is still to be seen for a moment then.
                        going = null
                        chosen = series.id
                    }
                }
                if (files.isNotEmpty()) item(key = "opened") { OpenedRow(files, Modifier.animateItem().padding(bottom = 8.dp)) { showsOpened = true } }
                if (all.isNotEmpty() || files.isNotEmpty()) item(key = "foot") { Text(if (prefs.makesRoom) "Only chapters you’ve read are removed by themselves." else "Nothing is removed unless you ask.", Type.small, light.soft, Modifier.fillMaxWidth().padding(top = 16.dp), align = TextAlign.Center) }
            }
        }
    }
    // The same sheet as on the page of the comic. It comes up with everything that it says, or it would begin as an empty strip.
    val about = chosen?.let { id -> key(id) {
        val rows by remember { graph.library.chapters(id) }.collectAsStateWithLifecycle(null)
        val from by remember { graph.library.origin(id).map(::listOfNotNull) }.collectAsStateWithLifecycle(null)
        // The sheet covers the row that was tapped, so it says itself which comic it is about.
        val name = stored?.firstOrNull { it.series.id == id }?.series?.title
        // What was removed a moment ago is gone here too.
        rows?.takeIf { stored != null }?.let { all -> from?.let { Holds(id, name, all.map { row -> if (row.chapter.id in leaving) row.copy(chapter = row.chapter.copy(state = State.AWAY)) else row }, it.firstOrNull()) } }
    } }
    Sheet(about, onGone = { chosen = null }) { (id, name, all, origin) ->
        val calm by graph.downloads.calmStatus.collectAsStateWithLifecycle()
        val close = { chosen = null }
        val coming = all.filter { row -> row.chapter.download?.let { calm?.all?.get(it) }?.state == yomu.engine.State.WANTED }.mapTo(HashSet()) { it.chapter.id }
        RemovePage(all, coming, staysAhead = origin?.let { it.keep != Keep.PICKED || it.newToo } == true, at = going, name = name, onChoose = { going = it }, onClose = close, onRemove = { way ->
            // A second tap can come before the sheet has heard of the first one.
            if (chosen != null) {
                close()
                graph.scope.launch { removeWay(graph, id, graph.library.origin(id).first(), way, onNotice) }
            }
        })
    }
    OpenedSheet(opened?.takeIf { showsOpened && it.isNotEmpty() }, onClose = { showsOpened = false }) { some ->
        removeOpened(graph, some, onNotice)
        // Nothing is left to see in it. Open, it would come back with "Undo".
        if (listed?.all { it.file in filesLeaving.value } != false) showsOpened = false
    }
}

/** What Yomu has of a comic on this phone, for the sheet that removes some of it. */
private data class Holds(val series: Long, val name: String?, val rows: List<ChapterRow>, val origin: Origin?)

/** "Yomu removed 12 chapters you’d read, 140 MB, on 3 December." */
internal fun MadeRoom.words(now: Long = System.currentTimeMillis()): String = "Yomu removed ${countWords(count, "chapter")} you’d read, ${sizeWords(bytes)}, on ${dayWords(at, now)}."

/** "31 read, 25 to read" */
private fun List<Stored>.readWords(): String = count { it.finished == true }.let { read ->
    listOfNotNull(if (read > 0) "$read read" else null, if (size > read) "${size - read} to read" else null).joinToString(", ")
}

/** Digits have nothing below their line, and such large ones keep a lot of room there. What belongs to them comes nearer [by] so much. */
internal fun Modifier.closer(by: Dp) = layout { inner, room ->
    val placed = inner.measure(room)
    layout(placed.width, placed.height - by.roundToPx()) { placed.place(0, 0) }
}

/** A size as the one large thing on a screen. After something was removed it counts to where it is now. */
@Composable
private fun Sum(bytes: Long, modifier: Modifier) {
    val now by animateFloatAsState(bytes.toFloat(), tween(400), label = "sum")
    val words = sizeWords(if (now == bytes.toFloat()) bytes else now.toLong())
    Row(modifier.closer(17.dp).clearAndSetSemantics {
        contentDescription = sizeWords(bytes)
        heading()
    }, Arrangement.spacedBy(8.dp)) {
        Text(words.substringBefore(' '), Type.big.copy(fontSize = 112.sp, lineHeight = (96 / 112f).em).upTo(1.08f).counting(), light.lamp, Modifier.alignByBaseline(), lines = 1)
        Text(words.substringAfter(' '), Type.big.copy(fontSize = 46.sp, lineHeight = 1.em).upTo(1.08f), light.lamp, Modifier.alignByBaseline(), lines = 1)
    }
}

/** Not one comic, so it has no picture and no light of its own. */
@Composable
private fun OpenedRow(opened: List<Opened>, modifier: Modifier, onClick: () -> Unit) {
    val large = textRoom != TextRoom.USUAL
    val size = sizeWords(opened.sumOf { it.bytes })
    Row(modifier.fillMaxWidth().heightIn(min = 76.dp).clip(Shapes.card).background(light.card).clickable(role = Role.Button, onClick = onClick).padding(start = 18.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Opened from other apps", Type.name)
            Text(countWords(opened.size, "file"), Type.small, light.soft, Modifier.padding(top = 1.dp))
            if (large) Text(size, Type.chip, modifier = Modifier.padding(top = 2.dp))
        }
        if (!large) Text(size, Type.chip)
    }
}

@Composable
private fun OpenedSheet(now: List<Opened>?, onClose: () -> Unit, onRemove: (List<Opened>) -> Unit) = Sheet(now, onClose) { opened ->
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var isResting by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f, fill = false).meltsBelow(scroll).verticalScroll(scroll)) {
            Heading("Opened from other apps", modifier = Modifier.fillMaxWidth().padding(horizontal = EDGE), align = TextAlign.Center)
            Text("Yomu keeps a copy, because the other app only lends a file for a moment. Removing one doesn’t touch the original.", Type.small, light.soft, Modifier.fillMaxWidth().padding(start = EDGE, end = EDGE, top = 4.dp, bottom = 8.dp), align = TextAlign.Center)
            // The sign at the end of each brings its own room, and so it ends about where the button below does.
            for (one in opened) Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = EDGE), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(one.name, Type.name, lines = 2)
                    Text(sizeWords(one.bytes), Type.small, light.soft)
                }
                IconButton(Icons.bin, "Remove ${one.name}") {
                    // The next row comes to where the finger is, and a second tap of the same finger isn't meant for it.
                    if (!isResting) {
                        isResting = true
                        scope.launch {
                            delay(350)
                            isResting = false
                        }
                        onRemove(listOf(one))
                    }
                }
            }
        }
        Text("You can undo this for 10 seconds.", Type.small, light.soft, Modifier.fillMaxWidth().padding(start = EDGE, end = EDGE, top = 12.dp), align = TextAlign.Center)
        Button("Remove ${countWords(opened.size, "file")}, frees ${sizeWords(opened.sumOf { it.bytes })}", Modifier.align(Alignment.CenterHorizontally).padding(start = EDGE, end = EDGE, top = 8.dp, bottom = 16.dp).wide(), kind = ButtonKind.WHITE) { onRemove(opened) }
    }
}
