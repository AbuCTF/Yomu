package io.github.abuctf.yomu.downloads

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.Stored
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Cover
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.LinkRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.reader.Sheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** They are gone at once, and off the phone when the line at the bottom has left without "Undo". */
fun removeWithUndo(graph: Graph, chapters: List<Chapter>, onNotice: (Notice) -> Unit) {
    if (chapters.isEmpty()) return
    val going = graph.downloads.removeSoon(chapters)
    val what = chapters.singleOrNull()?.label() ?: countWords(chapters.size, "chapter")
    onNotice(Notice("$what removed, ${sizeWords(chapters.sumOf { it.bytes })}", "Undo", onGone = going::finish) { going.undo() })
}

/** What the downloads take up, and the only place besides a series where they are taken away. */
@Composable
fun StorageScreen(graph: Graph, onBack: () -> Unit, onNotice: (Notice) -> Unit) {
    val stored by remember { graph.library.stored }.collectAsStateWithLifecycle(null)
    val leaving by graph.downloads.leaving.collectAsStateWithLifecycle()
    var chosen by remember { mutableStateOf<Long?>(null) }
    val all = stored?.filter { it.id !in leaving }
    val free by produceState<Long?>(null, all?.size) { value = withContext(Dispatchers.IO) { graph.downloads.free() } }

    /** The rows say how large they are. What is removed is looked up when it is asked for. */
    fun remove(some: List<Stored>) = graph.scope.launch {
        val ids = some.mapTo(HashSet()) { it.id }
        removeWithUndo(graph, some.map { it.series.id }.distinct().flatMap { graph.library.chaptersNow(it) }.filter { it.id in ids }, onNotice)
    }

    val safe = safeArea()
    val side = LocalLayoutDirection.current
    Column(Modifier.fillMaxSize().background(ink.ground).padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side), top = safe.calculateTopPadding())) {
        TopBar("Storage", onBack)
        if (all == null) return@Column
        val series = all.groupBy { it.series.id }.values.sortedByDescending { rows -> rows.sumOf { it.bytes } }
        val read = all.filter { it.finished == true }
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp + safe.calculateBottomPadding())) {
            item(key = "sum") {
                Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)) {
                    Heading(sizeWords(all.sumOf { it.bytes }), Type.screen)
                    Text(listOfNotNull("in ${countWords(all.size, "downloaded chapter")}", free?.let { "${sizeWords(it)} free" }).joinToString(", "), color = ink.second)
                }
            }
            if (all.isNotEmpty()) item(key = "read") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(12.dp)).background(ink.raised).padding(16.dp), Arrangement.spacedBy(4.dp)) {
                    Text(if (read.isEmpty()) "Nothing you have read is still here" else "${countWords(read.size, "chapter")} you have read", Type.strong)
                    Text("Nothing is removed unless you do it here or in the series. Your place always stays.", Type.small, ink.second)
                    if (read.isNotEmpty()) Button("Remove them, frees ${sizeWords(read.sumOf { it.bytes })}", Modifier.fillMaxWidth().padding(top = 12.dp), kind = ButtonKind.QUIET) { remove(read) }
                }
            }
            if (series.isNotEmpty()) item(key = "by") { Heading("Largest first", modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp)) }
            val most = series.firstOrNull()?.sumOf { it.bytes } ?: 0
            items(series, key = { it.first().series.id }) { rows -> StoredRow(graph, rows.first().series, rows, most, Modifier.animateItem()) { chosen = rows.first().series.id } }
            if (all.isEmpty()) item(key = "none") { Text("Nothing is downloaded. Files that you picked yourself are yours, and Yomu neither counts nor removes them.", color = ink.second, modifier = Modifier.padding(horizontal = 16.dp)) }
        }
    }
    val rows = all?.filter { it.series.id == chosen }.orEmpty()
    if (rows.isNotEmpty()) Sheet({ chosen = null }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Heading(rows.first().series.title, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
            val read = rows.filter { it.finished == true }
            if (read.isNotEmpty() && read.size < rows.size) LinkRow("Remove what you have read", more = "${countWords(read.size, "chapter")}, frees ${sizeWords(read.sumOf { it.bytes })}") {
                chosen = null
                remove(read)
            }
            LinkRow(if (rows.size == 1) "Remove its chapter" else "Remove all ${rows.size} chapters", more = "Frees ${sizeWords(rows.sumOf { it.bytes })}. It stays in your library, and so does your place") {
                chosen = null
                remove(rows)
            }
        }
    }
}

@Composable
private fun StoredRow(graph: Graph, series: Series, rows: List<Stored>, most: Long, modifier: Modifier, onClick: () -> Unit) {
    val covers = graph.library.covers
    val bytes = rows.sumOf { it.bytes }
    val read = rows.count { it.finished == true }
    Row(modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 80.dp).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Cover(covers.picture(covers.cover(series.id), series.cover), "", Modifier.width(40.dp).aspectRatio(2 / 3f), RoundedCornerShape(6.dp))
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(series.title, Type.strong, modifier = Modifier.weight(1f), lines = 1)
                Text(sizeWords(bytes), Type.small, ink.second)
            }
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(ink.line)) {
                Box(Modifier.fillMaxWidth(if (most > 0) bytes.toFloat() / most else 0f).height(4.dp).background(ink.second))
            }
            Text(countWords(rows.size, "chapter") + if (read > 0) ", $read read" else "", Type.small, ink.second)
        }
    }
}
