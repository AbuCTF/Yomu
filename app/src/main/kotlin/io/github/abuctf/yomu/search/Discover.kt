package io.github.abuctf.yomu.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.library.AddSheet
import io.github.abuctf.yomu.library.IconRow
import io.github.abuctf.yomu.library.coverWidth
import io.github.abuctf.yomu.library.rememberAdd
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Chip
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.safeArea
import kotlinx.coroutines.launch
import yomu.source.Layout
import yomu.source.SeriesKey
import yomu.sources.search.KnownTitle
import yomu.sources.shelf.ShelfItem

/** The rows of comics, from top to bottom. One with fewer than three comics is left out, and no comic is in two of them. */
internal fun rowsOf(items: List<ShelfItem>): List<Pair<String, List<ShelfItem>>> {
    // What isn't for children is there, and isn't the first thing to see.
    val left = items.sortedBy { it.mature }.toMutableList()
    fun take(name: String, most: Int = Int.MAX_VALUE, which: (ShelfItem) -> Boolean): Pair<String, List<ShelfItem>>? {
        val some = left.filter(which).take(most)
        if (some.size < 3) return null
        left.removeAll(some)
        return name to some
    }
    val isStrip = { item: ShelfItem -> item.series.layout == Layout.VERTICAL }
    return listOfNotNull(
        // One chapter from start to end says little.
        take("Finished, start to end", most = 5) { it.series.finished == true && !isStrip(it) && (it.series.card.chapterCount ?: 0) > 1 },
        take("Long strips", which = isStrip),
        take("Page by page") { !isStrip(it) },
    )
}

/** Something to read, for somebody who isn't looking for a certain title. The search opens from here. */
@Composable
fun DiscoverScreen(graph: Graph, onSeries: (Long) -> Unit, onSearch: () -> Unit, onServer: () -> Unit, onComic: (SeriesKey) -> Unit, onComics: () -> Unit, onKnown: (String?) -> Unit, onNotice: (Notice) -> Unit) {
    val origins by remember { graph.downloads.origins }.collectAsStateWithLifecycle(emptyList())
    val onPhone = remember(origins) { origins.mapTo(HashSet()) { SeriesKey(it.source, it.series) } }
    val free = freeComics(graph)
    val known = if (free == null) emptyList() else graph.shelf.elsewhere.collectAsStateWithLifecycle().value
    val add = rememberAdd(graph, onSeries, onNotice)
    var adding by remember { mutableStateOf(false) }
    var mood by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(graph) { graph.scope.launch { graph.shelf.refresh() } }
    val safe = safeArea()
    val side = LocalLayoutDirection.current
    Column(Modifier.fillMaxSize().background(ink.ground).padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side), top = safe.calculateTopPadding())) {
        Row(
            Modifier.widthIn(max = 720.dp).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ink.pressed)
                .clickable(role = Role.Button, onClick = onSearch).heightIn(min = 56.dp).padding(horizontal = 16.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            Icon(Icons.search, color = ink.second)
            Text("Search for a title", color = ink.second, lines = 1)
        }
        // Not before all is there. What comes later would push what is already shown out of sight.
        if (free != null) LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp + safe.calculateBottomPadding())) {
            discover(graph, free, known, mood, onPhone, onMood = { mood = it }, onOpen = onComic, onAll = onComics, onKnown = onKnown)
            item(key = "have") { Section("Add your own comics", first = free.isEmpty()) }
            item(key = "files") { IconRow(Icons.folder, "Open files on this phone", "CBZ, ZIP or a folder of images") { adding = true } }
            item(key = "server") { IconRow(Icons.server, "Connect your own server", "Komga, Kavita or an OPDS address", onClick = onServer) }
        }
    }
    if (adding) AddSheet(add) { adding = false }
}

/** The rows: comics that are free to copy, by what they are like, and the names of the well-known ones. */
@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.discover(
    graph: Graph, items: List<ShelfItem>, known: List<KnownTitle>, mood: String?, onPhone: Set<SeriesKey>,
    onMood: (String?) -> Unit, onOpen: (SeriesKey) -> Unit, onAll: () -> Unit, onKnown: (String?) -> Unit,
) {
    val rows = rowsOf(items)
    rows.forEachIndexed { i, (name, some) ->
        item(key = "row $name") {
            Column {
                Section(name, first = i == 0)
                Covers(graph, some, onPhone, onOpen)
            }
        }
    }
    val moods = items.flatMap { it.moods }.distinct().sortedBy { MOODS.indexOf(it) }
    if (moods.size > 1) item(key = "moods") {
        Column {
            Section("What are you in the mood for?")
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
                for (one in moods) Chip(one, one == mood) { onMood(one.takeIf { it != mood }) }
            }
            // Each mood begins at its first comic.
            if (mood != null) key(mood) { Covers(graph, items.filter { mood in it.moods }, onPhone, onOpen, Modifier.padding(top = 12.dp)) }
        }
    }
    if (items.isNotEmpty()) item(key = "all") { Button("See all ${items.size} comics", Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 24.dp), kind = ButtonKind.QUIET, height = 56.dp, onClick = onAll) }
    if (known.isNotEmpty()) item(key = "known") {
        Column {
            Section("Popular, on their official sites")
            Text("Yomu can’t download these. A tap shows where to read them.", Type.small, ink.second, Modifier.padding(horizontal = 16.dp))
            FlowRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                for (title in known.take(8)) Button(title.title, kind = ButtonKind.QUIET) { onKnown(title.id) }
            }
            Button("See all ${known.size} titles", Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp), kind = ButtonKind.QUIET, height = 56.dp) { onKnown(null) }
        }
    }
}

private val MOODS = listOf("Funny", "Quiet", "Dark", "Far away")

/** Covers side by side, with the next one looking in from the edge. */
@Composable
private fun Covers(graph: Graph, items: List<ShelfItem>, onPhone: Set<SeriesKey>, onOpen: (SeriesKey) -> Unit, modifier: Modifier = Modifier) {
    val wide = 142.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.3f)
    LazyRow(modifier, contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(items, key = { "${it.key.source} ${it.key.series}" }) { item ->
            Column(Modifier.width(wide).clickable(role = Role.Button) { onOpen(item.key) }) {
                ShelfCover(graph, item, Modifier.fillMaxWidth())
                Box(Modifier.padding(top = 8.dp)) {
                    // Room for a title of two lines, whether one is in sight or not. Otherwise the page below jumps while the covers are swiped.
                    Column(Modifier.clearAndSetSemantics {}) {
                        Text("", Type.strong, lines = 2, least = 2)
                        Text("", Type.tiny)
                    }
                    Column {
                        Text(item.series.card.title, Type.strong, lines = 2)
                        val count = item.series.card.chapterCount
                        Text(if (item.key in onPhone) "In your library" else if (count != null) chapterWords(count, null) else item.genres.firstOrNull().orEmpty(), Type.tiny, ink.second, lines = 1)
                    }
                }
            }
        }
    }
}

/** All of them, by genre. */
@Composable
fun ComicsScreen(graph: Graph, onOpen: (SeriesKey) -> Unit, onBack: () -> Unit) {
    val items = freeComics(graph).orEmpty()
    val origins by remember { graph.downloads.origins }.collectAsStateWithLifecycle(emptyList())
    val onPhone = remember(origins) { origins.mapTo(HashSet()) { SeriesKey(it.source, it.series) } }
    var genre by rememberSaveable { mutableStateOf<String?>(null) }
    val safe = safeArea()
    val side = LocalLayoutDirection.current
    // As many covers side by side as in the library.
    val across = with(LocalDensity.current) { ((minOf(LocalWindowInfo.current.containerSize.width.toDp(), 720.dp) - 24.dp) / (coverWidth() + 8.dp)).toInt().coerceAtLeast(1) }
    Column(Modifier.fillMaxSize().background(ink.ground).padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side), top = safe.calculateTopPadding())) {
        TopBar("All comics", onBack) {}
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp + safe.calculateBottomPadding())) {
            comicGrid(graph, items, genre, across, onPhone, onGenre = { genre = it }, onOpen = onOpen)
        }
    }
}

/** A title that only its publisher has: what it is about, where to read it, and what is like it and can be downloaded. */
@Composable
fun TitleScreen(graph: Graph, id: String, onComic: (SeriesKey) -> Unit, onBack: () -> Unit) {
    val items = freeComics(graph)
    val title = if (items == null) null else graph.shelf.elsewhere.collectAsStateWithLifecycle().value.firstOrNull { it.id == id }
    LaunchedEffect(items, title) { if (items != null && title == null) onBack() }
    val origins by remember { graph.downloads.origins }.collectAsStateWithLifecycle(emptyList())
    val onPhone = remember(origins) { origins.mapTo(HashSet()) { SeriesKey(it.source, it.series) } }
    val browser = LocalUriHandler.current
    val safe = safeArea()
    val side = LocalLayoutDirection.current
    Column(Modifier.fillMaxSize().background(ink.ground).padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side), top = safe.calculateTopPadding())) {
        TopBar(null, onBack) {}
        if (title != null) Column(Modifier.widthIn(max = 720.dp).verticalScroll(rememberScrollState()).padding(bottom = 24.dp + safe.calculateBottomPadding())) {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Heading(title.title, Type.screen, lines = 5)
                val facts = listOfNotNull(title.kind?.name?.lowercase()?.replaceFirstChar(Char::uppercase), when (title.finished) { true -> "finished"; false -> "ongoing"; null -> null })
                if (title.authors.isNotEmpty()) Text(title.authors.joinToString(", "), Type.small, ink.second, Modifier.padding(top = 8.dp), lines = 3)
                if (facts.isNotEmpty()) Text(facts.joinToString(", "), Type.small, ink.second)
                Column(Modifier.padding(top = 20.dp), Arrangement.spacedBy(8.dp)) {
                    title.placesFor(LocalConfiguration.current.locales[0].language).forEachIndexed { i, place ->
                        Button("Read on ${place.name}", Modifier.fillMaxWidth(), Icons.link, if (i == 0) ButtonKind.MAIN else ButtonKind.QUIET, 56.dp) { browser.show(place.url) }
                    }
                }
                Text("Yomu can’t download it, because only its publisher may hand it out.", Type.small, ink.second, Modifier.padding(top = 12.dp))
                if (title.mature) MatureNote(Modifier.padding(top = 16.dp))
                (title.description ?: title.line)?.let { Text(it, modifier = Modifier.padding(top = 20.dp)) }
                if (title.genres.isNotEmpty()) Text(title.genres.joinToString(", "), Type.small, ink.second, Modifier.padding(top = 12.dp))
            }
            val like = remember(items, title) { likeIt(title, items.orEmpty()) }
            if (like.isNotEmpty()) {
                Section("Like it, and you can download these")
                Covers(graph, like, onPhone, onComic)
            }
        }
    }
}

/** At most three, those with the most in common first. */
internal fun likeIt(title: KnownTitle, items: List<ShelfItem>): List<ShelfItem> =
    items.map { item -> item to item.genres.count { it in title.genres } }.filter { it.second > 0 && (title.mature || !it.first.mature) }.sortedByDescending { it.second }.take(3).map { it.first }
