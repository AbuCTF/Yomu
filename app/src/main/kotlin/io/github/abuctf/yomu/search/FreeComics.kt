package io.github.abuctf.yomu.search

import android.content.ActivityNotFoundException
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.Chip
import io.github.abuctf.yomu.look.Cover
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LinkRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.safeArea
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import yomu.source.SeriesKey
import yomu.sources.search.TitleKind
import yomu.sources.shelf.ShelfItem

/** The comics that Yomu knows from the start. Null for the moment that it takes to read the list. */
@Composable
fun freeComics(graph: Graph): List<ShelfItem>? {
    val items by produceState<List<ShelfItem>?>(null, graph) { withContext(Dispatchers.IO) { graph.shelf.items }.collect { value = it } }
    return items
}

/** Rows of covers, with the genres above them. [onPhone] are the ones that are in the library already. */
internal fun LazyListScope.comicGrid(graph: Graph, items: List<ShelfItem>, genre: String?, across: Int, onPhone: Set<SeriesKey>, onGenre: (String?) -> Unit, onOpen: (SeriesKey) -> Unit) {
    if (items.isEmpty()) return
    item(key = "free") {
        Column {
            Text("Their makers let everybody download and share them", Type.small, ink.second, Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp))
            val genres = remember(items) { items.flatMap { it.genres }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key } }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
                Chip("All ${items.size}", genre == null) { onGenre(null) }
                for (one in genres) Chip(one, genre == one) { onGenre(one) }
            }
        }
    }
    for (row in items.filter { genre == null || genre in it.genres }.chunked(across)) item(key = "c ${row.first().key.source} ${row.first().key.series}") {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp), Arrangement.spacedBy(8.dp)) {
            for (item in row) Column(Modifier.weight(1f).clickable(role = Role.Button) { onOpen(item.key) }) {
                ShelfCover(graph, item, Modifier.fillMaxWidth())
                Text(item.series.card.title, Type.strong, modifier = Modifier.padding(top = 8.dp), lines = 2)
                Text(if (item.key in onPhone) "In your library" else item.genres.firstOrNull().orEmpty(), Type.tiny, ink.second, lines = 1)
            }
            repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
}

/** Some licenses allow no changes. Then nothing is cut off. */
@Composable
internal fun ShelfCover(graph: Graph, item: ShelfItem, modifier: Modifier) =
    Cover(graph.pictures.picture(item.cover?.page), item.series.card.title, modifier.aspectRatio(2 / 3f), whole = !item.mayCrop)

/** Most licenses ask to say what was changed. One that allows no changes still allows a smaller copy. */
internal fun ShelfItem.changeWords() = if (mayCrop) "Pictures made smaller, cover cut to shape." else "Pictures made smaller."

/** One of them: what it is about, who made it, and what its license says. */
@Composable
fun ComicScreen(graph: Graph, key: SeriesKey, onSeries: (Long) -> Unit, onServer: (String?) -> Unit, onStorage: () -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit) {
    val items = freeComics(graph)
    val item = items?.firstOrNull { it.key == key }
    LaunchedEffect(items) { if (items != null && item == null) onBack() }
    val origins by remember { graph.downloads.origins }.collectAsStateWithLifecycle(emptyList())
    val mine = origins.firstOrNull { it.source == key.source && it.series == key.series }
    val browser = LocalUriHandler.current
    val safe = safeArea()
    val side = LocalLayoutDirection.current
    Column(Modifier.fillMaxSize().background(ink.ground).padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side), top = safe.calculateTopPadding())) {
        TopBar(null, onBack) {}
        if (item != null) Column(Modifier.widthIn(max = 720.dp).verticalScroll(rememberScrollState()).padding(bottom = 24.dp + safe.calculateBottomPadding())) {
            val series = item.series
            Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp), Alignment.Bottom) {
                ShelfCover(graph, item, Modifier.width(120.dp))
                Column(Modifier.weight(1f)) {
                    Heading(series.card.title, Type.screen, lines = 5)
                    Text(series.authors.joinToString(", "), Type.small, ink.second, Modifier.padding(top = 8.dp), lines = 3)
                    val count = series.card.chapterCount?.let { chapterWords(it, series.finished) } ?: when (series.finished) { true -> "Finished"; false -> "Ongoing"; null -> null }
                    if (count != null) Text(count, Type.small, ink.second)
                    item.chapterBytes?.let { Text("About ${sizeWords(it)}${if (series.card.chapterCount == 1) "" else " each"}", Type.small, ink.second) }
                }
            }
            Column(Modifier.padding(horizontal = 16.dp)) {
                if (mine != null) Button("Open", Modifier.fillMaxWidth().padding(top = 20.dp), Icons.play, height = 56.dp) { onSeries(mine.seriesId) }
                else Button("Download", Modifier.fillMaxWidth().padding(top = 20.dp), Icons.download, height = 56.dp) { graph.finder.choose(series.card, listOf(series.card)) }
                if (item.mature) MatureNote(Modifier.padding(top = 16.dp))
                (series.description ?: item.line)?.let { Text(it, modifier = Modifier.padding(top = 20.dp)) }
                Text(item.genres.joinToString(", "), Type.small, ink.second, Modifier.padding(top = 12.dp, bottom = 12.dp))
            }
            val rights = series.rights
            rights.licenseUrl?.let { page -> LinkRow("License", value = rights.license) { browser.show(page) } }
            series.webUrl?.let { page -> LinkRow("Its own site") { browser.show(page) } }
            rights.credit?.let { Text("$it. ${item.changeWords()}", Type.tiny, ink.third, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
        }
    }
    ChosenSheet(graph, onSeries, onServer, onStorage, onNotice)
}

/** Titles that many people look for and that only their publishers have: what they are about, and the way there. Nothing here can be downloaded. */
@Composable
fun KnownScreen(graph: Graph, onBack: () -> Unit) {
    // The list was read by the screen before, or is now.
    val titles = if (freeComics(graph) == null) null else graph.shelf.elsewhere.collectAsStateWithLifecycle().value
    var kind by rememberSaveable { mutableStateOf<TitleKind?>(null) }
    val safe = safeArea()
    val side = LocalLayoutDirection.current
    Column(Modifier.fillMaxSize().background(ink.ground).padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side), top = safe.calculateTopPadding())) {
        TopBar("Well-known titles", onBack) {}
        Column(Modifier.widthIn(max = 720.dp)) {
            Text("Yomu can’t download these. The buttons lead to where they are officially published.", Type.small, ink.second, Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
                Chip("All ${titles?.size ?: ""}", kind == null) { kind = null }
                for (one in TitleKind.entries.filter { one -> titles.orEmpty().any { it.kind == one } }) Chip(one.name.lowercase().replaceFirstChar(Char::uppercase), kind == one) { kind = one }
            }
            // Each kind begins at its top.
            key(kind) { LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp + safe.calculateBottomPadding())) {
                items(titles.orEmpty().filter { kind == null || it.kind == kind }, key = { it.id }) { ElsewhereRow(it) }
            } }
        }
    }
}

/** Said before somebody downloads it. */
@Composable
fun MatureNote(modifier: Modifier = Modifier) = Text("Not for children. It shows violence, war or other hard subjects.", Type.small, ink.second, modifier)

/** In the browser, if this phone has one. */
fun UriHandler.show(page: String) {
    try {
        openUri(page)
    } catch (_: IllegalArgumentException) {
    } catch (_: ActivityNotFoundException) {
    }
}
