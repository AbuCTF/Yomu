package io.github.abuctf.yomu.search

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.look.BigText
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Chip
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LitByPoster
import io.github.abuctf.yomu.look.Poster
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.isLying
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.safeArea
import yomu.source.SeriesKey
import yomu.sources.search.KnownTitle
import yomu.sources.search.TitleKind
import yomu.sources.shelf.ShelfItem

/**
 * The titles as a wall: rows of [least] and of one more take turns. The order is the one of the list, but a title waits a little
 * if it would touch another one of the same color, or if one of its words is too long for a narrow place.
 */
internal fun wallOf(titles: List<KnownTitle>, least: Int = 2): List<List<KnownTitle>> {
    val left = titles.toMutableList()
    val rows = mutableListOf<List<KnownTitle>>()
    while (left.isNotEmpty()) {
        val across = if (rows.size % 2 == 0) least else least + 1
        val above = rows.lastOrNull().orEmpty()
        val row = mutableListOf<KnownTitle>()
        while (row.size < across && left.isNotEmpty()) {
            val i = row.size
            // Those above it reach from one edge to the other as well, only in other steps.
            val touching = above.filterIndexed { j, _ -> j * across < (i + 1) * above.size && i * above.size < (j + 1) * across } + listOfNotNull(row.lastOrNull())
            val colors = touching.mapTo(HashSet()) { ComicLight.posterOf(it.title) }
            fun fits(title: KnownTitle) = across == least || title.title.length <= 24 && title.title.split(' ').all { it.length <= 10 }
            val next = left.take(AHEAD).let { some -> some.firstOrNull { ComicLight.posterOf(it.title) !in colors && fits(it) } ?: some.firstOrNull(::fits) ?: some.first() }
            left -= next
            row += next
        }
        rows += row
    }
    return rows
}

/** How far a title can move up in the wall. */
private const val AHEAD = 12

@Composable
internal fun tilesAcross(): Int = LocalWindowInfo.current.containerDpSize.width.let { if (it >= 840.dp) 4 else if (it >= 600.dp) 3 else 2 }

/** One [row] of the wall, the one at [i]. Fewer than its others have, and it is filled up with nothing. */
@Composable
internal fun WallRow(row: List<KnownTitle>, i: Int, onOpen: (KnownTitle) -> Unit) {
    val across = tilesAcross() + i % 2
    val language = LocalConfiguration.current.locales[0].language
    Row(Modifier.fillMaxWidth().padding(horizontal = edge()).height(HEIGHTS[i % HEIGHTS.size]), Arrangement.spacedBy(gap())) {
        for (title in row) Poster(title.title, title.placesFor(language).firstOrNull()?.name, Modifier.weight(1f).fillMaxHeight(), side = if (i % 2 == 0) 14.dp else 10.dp) { onOpen(title) }
        repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
    }
}

private val HEIGHTS = listOf(164.dp, 140.dp, 172.dp, 140.dp)

/** Titles that many people look for and that only their publishers have. Nothing here can be downloaded, and a tap says where to read it. */
@Composable
fun KnownScreen(graph: Graph, onOpen: (String) -> Unit, onSearch: () -> Unit, onBack: () -> Unit) {
    // The list was read by the screen before, or is now.
    if (freeComics(graph) == null) return Box(Modifier.fillMaxSize().page())
    val titles by graph.shelf.elsewhere.collectAsStateWithLifecycle()
    var kind by rememberSaveable { mutableStateOf<TitleKind?>(null) }
    val list = rememberLazyListState()
    val across = tilesAcross()
    val wall = remember(titles, kind, across) { wallOf(titles.filter { kind == null || it.kind == kind }, across) }
    WallScreen(kind?.word ?: "${titles.size} popular titles", "Yomu can’t download these. A tap shows where to read them.", list, onBack, onSearch, chips = {
        for (one in listOf(null) + TitleKind.entries.filter { one -> titles.any { it.kind == one } }) Chip(one?.word ?: "All", kind == one) {
            kind = one
            list.requestScrollToItem(0)
        }
    }) {
        itemsIndexed(wall, key = { _, row -> row.first().id }) { i, row -> WallRow(row, i) { onOpen(it.id) } }
    }
}

private val TitleKind.word get() = name.lowercase().replaceFirstChar(Char::uppercase)

/** A title that only its publisher has: what it is about, where to read it, and what is like it and can be downloaded. */
@Composable
fun TitleScreen(graph: Graph, id: String, onComic: (SeriesKey) -> Unit, onBack: () -> Unit) {
    val items = freeComics(graph)
    val title = if (items == null) null else graph.shelf.elsewhere.collectAsStateWithLifecycle().value.firstOrNull { it.id == id }
    LaunchedEffect(items, title) { if (items != null && title == null) onBack() }
    val onPhone = comicsOnPhone(graph)
    val connection by graph.downloads.connection.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val safe = safeArea()
    val side = LocalLayoutDirection.current
    if (title != null) LitByPoster(title.title)
    val color = light.page
    Column(Modifier.fillMaxSize().page().semantics { if (title != null) paneTitle = title.title }.padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side), top = safe.calculateTopPadding())) {
        // On a phone on its side the name stands beside the way back. Below it, the button would be out of sight.
        val isLying = isLying()
        Row(Modifier.padding(horizontal = edge(), vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icons.back, "Back", onClick = onBack)
            if (isLying && title != null) BigText(title.title, Modifier.weight(1f).padding(start = 16.dp, end = 64.dp), listOf(56, 46, 38, 30), line = 0.88f, lines = 2)
        }
        val scroll = rememberScrollState()
        if (title != null) Column(Modifier.fillMaxWidth().edges(scroll).verticalScroll(scroll).padding(top = if (isLying) 0.dp else 24.dp, bottom = 24.dp + safe.calculateBottomPadding()), horizontalAlignment = Alignment.CenterHorizontally) {
            if (!isLying) BigText(title.title, Modifier.widthIn(max = 720.dp).padding(horizontal = 16.dp), TITLE_SIZES, line = 0.88f, lines = 3)
            val about = listOfNotNull(title.line ?: title.description, if (title.mature) "Not for children." else null).joinToString(" ")
            if (about.isNotEmpty()) Text(about, Type.body, modifier = Modifier.padding(horizontal = 24.dp).padding(top = 14.dp).widthIn(max = 440.dp), align = TextAlign.Center)
            val places = title.placesFor(LocalConfiguration.current.locales[0].language)
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp).widthIn(max = 400.dp), Arrangement.spacedBy(8.dp)) {
                places.forEachIndexed { i, place -> Button("Read on ${place.name}", Modifier.fillMaxWidth(), kind = if (i == 0) ButtonKind.MAIN else ButtonKind.QUIET) {
                    graph.finder.opened(title.id)
                    context.openOfficial(place.url, color)
                } }
            }
            if (!connection.online) Text("You’re offline, so the page won’t open right now.", Type.small, light.soft, Modifier.padding(horizontal = 24.dp).padding(top = 8.dp), align = TextAlign.Center)
            Text(whyNot(places.map { it.name }), Type.small, light.soft, Modifier.padding(horizontal = 24.dp).padding(top = 12.dp).widthIn(max = 340.dp), align = TextAlign.Center)
            val like = remember(items, title) { likeIt(title, items.orEmpty()) }
            // Below what stands in the middle, they do so too where the screen is wider than they are.
            if (like.isNotEmpty()) Column(Modifier.fillMaxWidth(), horizontalAlignment = if (isWide()) Alignment.CenterHorizontally else Alignment.Start) {
                Section("Like this, and yours to download", top = 36.dp)
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = edge()), Arrangement.spacedBy(gap())) {
                    for (item in like) ComicCard(graph, item, onPhone[item.key], Modifier.size(140.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.3f), 196.dp), onOpen = onComic)
                }
            }
        }
    }
}

/** The largest in which the name needs three lines at most. The last three are for names as long as a sentence. */
private val TITLE_SIZES = listOf(104, 96, 84, 76, 64, 56, 46, 38, 30)

private fun whyNot(places: List<String>) =
    if (places.size == 1) "${places.first()} publishes it and doesn’t allow downloads, so Yomu only opens their page."
    else "${places.dropLast(1).joinToString(", ")} and ${places.last()} publish it and don’t allow downloads, so Yomu only opens their pages."

/** At most three, those with the most in common first. Of two with as much, the one with a picture says more. */
internal fun likeIt(title: KnownTitle, items: List<ShelfItem>): List<ShelfItem> =
    items.map { item -> item to item.genres.count { it in title.genres } }.filter { it.second > 0 && (title.mature || !it.first.mature) }.sortedWith(compareBy({ -it.second }, { !it.first.hasScene })).take(3).map { it.first }

/** One link to each place, in the phone's [language] or else in English. */
internal fun KnownTitle.placesFor(language: String) =
    places.sortedBy { if (it.language?.substringBefore('-') == language) 0 else if (it.language?.startsWith("en") == true) 1 else 2 }.distinctBy { it.name }.take(4)
