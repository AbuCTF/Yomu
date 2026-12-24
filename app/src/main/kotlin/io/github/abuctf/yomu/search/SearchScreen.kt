package io.github.abuctf.yomu.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.library.AddSheet
import io.github.abuctf.yomu.library.IconRow
import io.github.abuctf.yomu.library.coverWidth
import io.github.abuctf.yomu.library.rememberAdd
import io.github.abuctf.yomu.library.words
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Cover
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.ReadyMark
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.safeArea
import kotlinx.coroutines.launch
import yomu.source.Problem
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.sources.search.Failed
import yomu.sources.search.KnownTitle
import yomu.sources.search.NotHere
import yomu.sources.search.OwnTitles
import yomu.sources.search.SearchState
import yomu.sources.shelf.ShelfItem

@Composable
fun SearchScreen(graph: Graph, onSeries: (Long) -> Unit, onServer: (String?) -> Unit, onSource: (String) -> Unit, onComic: (SeriesKey) -> Unit, onKnown: () -> Unit, onStorage: () -> Unit, onNotice: (Notice) -> Unit) {
    val finder = graph.finder
    val words by finder.words.collectAsStateWithLifecycle()
    val state by finder.state.collectAsStateWithLifecycle()
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val shelf by remember { graph.library.shelf }.collectAsStateWithLifecycle(emptyList())
    val origins by remember { graph.downloads.origins }.collectAsStateWithLifecycle(emptyList())
    val servers = remember { graph.downloads.sources.servers }.collectAsStateWithLifecycle(null).value
    val opened by graph.downloads.sources.opened.collectAsStateWithLifecycle()
    val add = rememberAdd(graph, onSeries, onNotice)
    var adding by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    val free = freeComics(graph)
    val known = if (free == null) 0 else graph.shelf.elsewhere.collectAsStateWithLifecycle().value.size
    var genre by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(graph) {
        graph.downloads.start()
        graph.scope.launch { graph.shelf.refresh() }
    }
    fun look(source: String) {
        finder.forgetShelf()
        onSource(source)
    }

    val onPhone = remember(origins) { origins.mapTo(HashSet()) { SeriesKey(it.source, it.series) } }
    val safe = safeArea()
    val side = LocalLayoutDirection.current
    // As many covers side by side as in the library.
    val across = with(LocalDensity.current) { ((minOf(LocalWindowInfo.current.containerSize.width.toDp(), 720.dp) - 24.dp) / (coverWidth() + 8.dp)).toInt().coerceAtLeast(1) }
    Column(Modifier.fillMaxSize().background(ink.ground).padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side), top = safe.calculateTopPadding())) {
        // The best answer is at the top, wherever somebody was before.
        SearchField(words, { finder.type(it); list.requestScrollToItem(0) }, Modifier.widthIn(max = 720.dp).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp)) {
            focus.clearFocus()
            finder.go()
        }
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize(), list, PaddingValues(bottom = 24.dp + safe.calculateBottomPadding())) {
            if (words.isNotBlank()) {
                results(graph, state, words.trim(), shelf, origins, prefs.lookup, free.orEmpty(), onSeries, onServer, onComic)
            } else if (free != null && servers != null) { // Not before all is there. What comes later would push what is already shown out of sight.
                if (prefs.searches.isNotEmpty()) {
                    item(key = "recent") { Section("Recent", first = true) }
                    items(prefs.searches, key = { "s $it" }) { old ->
                        Row(
                            Modifier.animateItem().fillMaxWidth().clickable(role = Role.Button) {
                                focus.clearFocus()
                                finder.go(old)
                                list.requestScrollToItem(0)
                            }.heightIn(min = 48.dp).padding(start = 16.dp, end = 4.dp),
                            Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
                        ) {
                            Icon(Icons.clock, color = ink.third)
                            Text(old, modifier = Modifier.weight(1f), lines = 1)
                            IconButton(Icons.close, "Forget $old", color = ink.third) { finder.forget(old) }
                        }
                    }
                }
                // Said before the first search. Later it is at the end.
                if (prefs.lookup && prefs.searches.isEmpty()) item(key = "first") {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 4.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                        Text("What you type also goes to ${finder.lookupName}, for other names and official links", Type.small, ink.second, Modifier.weight(1f))
                        Button("Don’t ask", kind = ButtonKind.QUIET, height = 40.dp) { graph.settings.change { it.copy(lookup = false) } }
                    }
                }
                if (servers.isNotEmpty()) item(key = "look") { Section("Your servers", first = prefs.searches.isEmpty()) }
                items(servers, key = { "v ${it.id}" }) { server ->
                    // Right after the start nobody has looked yet, and then nothing is wrong with it.
                    val open = opened?.contains(server.id) != false
                    IconRow(Icons.server, server.name, if (open) "${server.kind.label}, ${server.host}" else "Sign in again", needsYou = !open) { if (open) look(server.id) else onServer(server.id) }
                }
                freeComics(graph, free, genre, across, onPhone, onGenre = { genre = it }, onOpen = onComic)
                if (known > 0) item(key = "known") { IconRow(Icons.link, "$known well-known titles", "What they are about, and where they are officially published", onClick = onKnown) }
                item(key = "have") { Section("Already have the files?") }
                item(key = "files") { IconRow(Icons.folder, "Open files on this phone", "CBZ, ZIP or a folder of images") { adding = true } }
                item(key = "server") { IconRow(Icons.server, "Connect your own server", "Komga, Kavita or an OPDS address") { onServer(null) } }
                item(key = "asks") { Asks(graph, prefs.lookup) }
            }
        }
    }
    if (adding) AddSheet(add) { adding = false }
    ChosenSheet(graph, onSeries, onServer, onStorage, onNotice)
}

/** Who gets to see what is typed here. Said before the first search, and where the search is. */
@Composable
private fun Asks(graph: Graph, on: Boolean) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp), Arrangement.spacedBy(8.dp)) {
        val name = graph.finder.lookupName
        Text(
            if (on) "Yomu looks on your servers and in comics that are free to copy. What you type also goes to $name, which knows the other names of a title and where it is published." else "Yomu looks on your servers, in comics that are free to copy and in its own list of well-known titles. $name isn’t asked.",
            Type.small, ink.second,
        )
        Button(if (on) "Don’t ask $name" else "Ask $name too", kind = ButtonKind.QUIET, height = 40.dp) { graph.settings.change { it.copy(lookup = !on) } }
    }
}

@Composable
private fun SearchField(words: String, onWords: (String) -> Unit, modifier: Modifier, onGo: () -> Unit) {
    BasicTextField(
        words, onWords, modifier.fillMaxWidth().semantics { contentDescription = "Search for a title" }, textStyle = Type.body.copy(color = ink.ink), singleLine = true, cursorBrush = SolidColor(ink.ink),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions { onGo() },
    ) { field ->
        Row(Modifier.clip(RoundedCornerShape(12.dp)).background(ink.pressed).heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Icon(Icons.search, color = ink.second)
            Box(Modifier.weight(1f)) {
                if (words.isEmpty()) Text("Search for a title", color = ink.second, modifier = Modifier.clearAndSetSemantics {}, lines = 1)
                field()
            }
            if (words.isNotEmpty()) IconButton(Icons.close, "Clear") { onWords("") }
        }
    }
}

@Composable
private fun Section(title: String, first: Boolean = false) = Heading(title, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = if (first) 12.dp else 28.dp, bottom = 12.dp))

private fun LazyListScope.results(
    graph: Graph, state: SearchState?, words: String, shelf: List<SeriesRow>, origins: List<Origin>, asks: Boolean, free: List<ShelfItem>, onSeries: (Long) -> Unit, onServer: (String?) -> Unit, onComic: (SeriesKey) -> Unit,
) {
    val byOrigin = origins.associateBy { it.source to it.series }
    val byId = shelf.associateBy { it.series.id }
    val over = origins.associate { it.seriesId to it.finished }
    // What is on the phone is there at the first letter, and without internet.
    val own = shelf.filter { it.series.title.contains(words, ignoreCase = true) }.sortedBy { !it.series.title.startsWith(words, ignoreCase = true) }
    // While somebody types, the answers to the letters before stay where they are.
    val found = state?.found.orEmpty()
    val had = found.mapNotNullTo(HashSet()) { hit -> hit.places.firstNotNullOfOrNull { byOrigin[it.card.key.source to it.card.key.series] }?.seriesId }
    items(own.filter { it.series.id !in had }, key = { "own ${it.series.id}" }) { row -> OwnRow(graph, row, "In your library", over[row.series.id], Modifier.animateItem()) { onSeries(row.series.id) } }
    items(found, key = { "f ${it.id}" }) { hit ->
        // Whoever has the most of it comes first. The sheet lets somebody choose another one.
        val places = hit.places.sortedByDescending { it.card.chapterCount ?: 0 }
        val mine = hit.places.firstNotNullOfOrNull { byOrigin[it.card.key.source to it.card.key.series] }?.let { byId[it.seriesId] }
        if (mine != null) {
            OwnRow(graph, mine, "In your library", over[mine.series.id], Modifier.animateItem()) { onSeries(mine.series.id) }
        } else {
            val names = places.map { it.sourceName }.distinct()
            val from = names.first() + if (names.size > 1) ", also on ${names.drop(1).joinToString(" and ")}" else ""
            val card = places.first().card
            // One that Yomu knows from the start has a page about it, with its license.
            val comic = free.firstOrNull { it.key == card.key }
            val open = if (comic == null || places.size > 1) null else ({ graph.finder.remember(); onComic(card.key) })
            OfferRow(graph, card, card.chapterCount, from, Modifier.animateItem(), comic, open) {
                graph.finder.remember()
                graph.finder.choose(card, places.map { it.card })
            }
        }
    }
    items(state?.failed.orEmpty(), key = { "x ${it.source}" }) { failed -> FailedCard(failed, Modifier.animateItem(), onSignIn = { onServer(failed.source) }) { graph.finder.go() } }
    val asking = state?.asking.orEmpty()
    if (asking.isNotEmpty() || state == null) item(key = "asking") {
        Text(if (asking.isEmpty()) "Searching" else "Asking ${asking.map { it.name }.distinct().joinToString(", ")}", Type.small, ink.second, Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
    }
    val elsewhere = state?.notHere.orEmpty().take(6)
    if (elsewhere.isNotEmpty()) {
        item(key = "elsewhere") {
            Column {
                Section(NotHere.MESSAGE)
                Text("Here is where it is officially published. These open in your browser.", Type.small, ink.second, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp))
            }
        }
        items(elsewhere, key = { "n ${it.title.id}" }) { ElsewhereRow(it.title, Modifier.animateItem()) }
    }
    if (state?.done == true && own.isEmpty() && found.isEmpty() && elsewhere.isEmpty() && state.failed.isEmpty()) {
        item(key = "none") {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 16.dp), Arrangement.spacedBy(8.dp)) {
                Heading("Nothing found for “${state.words}”", lines = 3)
                Text(if (state.words.length < 2) "Type at least two letters." else "Try fewer words, or the title in another language. Yomu only finds what is on your own servers or free to copy.", color = ink.second)
            }
        }
        item(key = "none server") { IconRow(Icons.server, "Connect your own server", "Komga, Kavita or an OPDS address") { onServer(null) } }
    }
    state?.credit?.takeIf { asks && it.isNotEmpty() && elsewhere.any { hit -> !OwnTitles.isOwn(hit.title) } }?.let { credit -> item(key = "credit") { Text(credit, Type.tiny, ink.third, Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) } }
}

@Composable
fun OfferRow(graph: Graph, card: SeriesCard, count: Int?, from: String?, modifier: Modifier = Modifier, comic: ShelfItem? = null, onOpen: (() -> Unit)? = null, onClick: () -> Unit) {
    ResultRow(graph.pictures.picture(card.cover ?: comic?.cover?.page), card.title, count?.let { chapterWords(it, card.finished) }, from, modifier, onOpen ?: onClick, comic) {
        Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(ink.pressed).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = "Download ${card.title}" }, Alignment.Center) { Icon(Icons.download) }
    }
}

@Composable
fun OwnRow(graph: Graph, row: SeriesRow, from: String, finished: Boolean?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val covers = graph.library.covers
    ResultRow(covers.picture(covers.cover(row.series.id), row.series.cover), row.series.title, chapterWords(row.total, finished), from, modifier, onClick) {
        Column(Modifier.width(56.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
            if (row.ready > 0) ReadyMark(description = null) else Icon(Icons.right, color = ink.third)
            if (row.ready > 0) Text("${row.ready} ready", Type.tiny, ink.ready, lines = 1)
        }
    }
}

internal fun chapterWords(count: Int, finished: Boolean?) = countWords(count, "chapter") + when (finished) {
    true -> ", finished"
    false -> ", ongoing"
    null -> ""
}

@Composable
private fun ResultRow(cover: ImageBitmap?, title: String, line: String?, from: String?, modifier: Modifier, onClick: () -> Unit, comic: ShelfItem? = null, end: @Composable () -> Unit) {
    Row(modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Cover(cover, "", Modifier.width(56.dp).aspectRatio(2 / 3f), whole = comic?.mayCrop == false, around = comic?.around)
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(title, Type.strong, lines = 2)
            if (line != null) Text(line, Type.small, ink.second, lines = 2)
            if (from != null) Text(from, Type.tiny, ink.third, lines = 2)
        }
        end()
    }
}

@Composable
private fun FailedCard(failed: Failed, modifier: Modifier, onSignIn: () -> Unit, onRetry: () -> Unit) {
    Row(modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ink.raised).padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        val signIn = failed.problem == Problem.SIGN_IN && failed.source != null
        Column(Modifier.weight(1f)) {
            Text(if (failed.problem == null) "${failed.name} didn’t answer" else failed.name, Type.chip)
            Text(if (failed.problem == null) "It is off, or the connection is slow" else failed.message, Type.small, ink.second)
        }
        Button(if (signIn) "Sign in" else "Retry", kind = ButtonKind.QUIET, side = 16.dp, onClick = if (signIn) onSignIn else onRetry)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ElsewhereRow(title: KnownTitle, modifier: Modifier = Modifier) {
    val browser = LocalUriHandler.current
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(2.dp)) {
        Text(title.title, Type.strong, lines = 2)
        title.original?.takeIf { it != title.title }?.let { Text(it, Type.small, ink.second, lines = 1) }
        title.line?.let { Text(it, Type.small, ink.second, lines = 3) }
        if (title.mature) Text("Not for children", Type.tiny, ink.third)
        // One link to each place, in the phone's language or else in English.
        val language = LocalConfiguration.current.locales[0].language
        val places = title.places.sortedBy { if (it.language?.substringBefore('-') == language) 0 else if (it.language?.startsWith("en") == true) 1 else 2 }.distinctBy { it.name }.take(4)
        if (places.isEmpty()) Text("No official link found", Type.small, ink.third)
        else FlowRow(Modifier.padding(top = 6.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
            for (place in places) Button(place.name, icon = Icons.link, kind = ButtonKind.QUIET, height = 40.dp) { browser.show(place.url) }
        }
    }
}
