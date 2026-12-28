package io.github.abuctf.yomu.search

import android.os.SystemClock
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.R
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.downloads.Wish
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.downloads.sourceWords
import io.github.abuctf.yomu.library.AddSheet
import io.github.abuctf.yomu.library.Does
import io.github.abuctf.yomu.library.NextStep
import io.github.abuctf.yomu.library.found
import io.github.abuctf.yomu.library.nextStep
import io.github.abuctf.yomu.library.rememberAdd
import io.github.abuctf.yomu.library.withLicenseInOnePiece
import io.github.abuctf.yomu.look.ArtCard
import io.github.abuctf.yomu.look.BLACK_MELT
import io.github.abuctf.yomu.look.BigText
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.look.GoesToTop
import io.github.abuctf.yomu.look.Group
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LinkRow
import io.github.abuctf.yomu.look.Lit
import io.github.abuctf.yomu.look.LitBy
import io.github.abuctf.yomu.look.LocalSide
import io.github.abuctf.yomu.look.LookAt
import io.github.abuctf.yomu.look.Melting
import io.github.abuctf.yomu.look.NAME_SIZES
import io.github.abuctf.yomu.look.On
import io.github.abuctf.yomu.look.Pictured
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.TopEdge
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.Wait
import io.github.abuctf.yomu.look.cardName
import io.github.abuctf.yomu.look.comesIn
import io.github.abuctf.yomu.look.edge
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.gap
import io.github.abuctf.yomu.look.grows
import io.github.abuctf.yomu.look.hasRail
import io.github.abuctf.yomu.look.isLying
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.listEnd
import io.github.abuctf.yomu.look.melt
import io.github.abuctf.yomu.look.meltsToEnd
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.pictureHeight
import io.github.abuctf.yomu.look.press
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.look.textRoom
import io.github.abuctf.yomu.look.waitWords
import java.io.IOException
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yomu.engine.State as Stage
import yomu.source.Permission
import yomu.source.SeriesKey
import yomu.source.SourceException
import yomu.sources.catalog.Listed
import yomu.sources.open.PARTNERS
import yomu.sources.shelf.ShelfItem

/** The comics to begin with, by their names in the list. Each has a large picture that may be cut, and they are as different from each other as they can be. */
private val FIRST = listOf("peppercarrot", "bound-by-law", "minifantasytheater", "order-of-tales", "3rd-voice")

/** The partner comics at the top of Discover. */
private val PARTNER_FIRST = listOf("thunderscans-chaebol", "asura-solo-leveling", "asura-overgeared", "mgeko-genius-actor", "thunderscans-demonic-emperor")

/** The comics at the top. For one that has gone from the list there is the next one with a picture like that. */
internal fun firstOf(items: List<ShelfItem>, preferred: List<String> = FIRST): List<ShelfItem> {
    val fit = items.filter { it.hasScene }
    val picked = preferred.mapNotNull { id -> fit.firstOrNull { it.id == id } }
    return (picked + (fit - picked.toSet()).sortedBy { it.mature }).take(preferred.size)
}

/** The rows of comics, from top to bottom. One with fewer than three comics is left out, and no comic is in two of them. */
internal fun rowsOf(items: List<ShelfItem>): List<Pair<String, List<ShelfItem>>> {
    val top = firstOf(items).toSet()
    val left = items.toMutableList()
    fun take(name: String, some: List<ShelfItem>, order: (List<ShelfItem>) -> List<ShelfItem>): Pair<String, List<ShelfItem>>? {
        if (some.size < 3) return null
        left.removeAll(some)
        return name to order(some)
    }
    // One chapter from start to end says little, but a whole book does.
    val finished = left.filter { it.series.finished == true && !it.isStrip && ((it.series.card.chapterCount ?: 0) > 1 || it.hasScene) }
    return listOfNotNull(
        take("Finished, start to end", finished.sortedWith(compareBy({ !it.hasScene }, { it.mature })).take(5), ::arranged),
        take("Long strips", left.filter { it.isStrip }.sortedWith(compareBy({ it.mature }, { !it.hasScene })), ::sideBySide),
        // What stands at the top was seen already.
        take("Page by page", left.filter { !it.isStrip }.sortedWith(compareBy({ it in top }, { it.mature })), ::sideBySide),
    )
}

/** Which partner site a comic is from, by where it is published, or by the source that serves it. */
private fun ShelfItem.partner(): String? = when {
    series.webUrl?.contains("thunderscans.com") == true -> "thunderscans"
    series.webUrl?.contains("mgeko.cc") == true -> "mgeko"
    series.webUrl?.contains("asurascans.com") == true -> "asurascans"
    series.webUrl?.let { "comix.li" in it || "comix.st" in it || "comix.ws" in it || "comix.to" in it } == true -> "comix"
    series.webUrl?.contains("mangafire.to") == true -> "mangafire"
    else -> key.source.takeIf { it in PARTNERS }
}

/** The rows of the partner comics, one for each partner site. Each title is in the row of its own site. */
internal fun partnerRowsOf(items: List<ShelfItem>): List<Pair<String, List<ShelfItem>>> = PARTNERS.mapNotNull { (id, name) ->
    items.filter { it.partner() == id }.takeIf { it.size >= 3 }?.let { "From $name" to it }
}

/** How far the colors of two pages are from each other, up to 180. Grey goes with all of them. */
private fun apart(a: ShelfItem, b: ShelfItem): Float {
    val (one, other) = a.known() to b.known()
    if (one.pageStrength == 0f || other.pageStrength == 0f) return 180f
    return abs(one.page - other.page).let { minOf(it, 360 - it) }
}

/** Its colors as the list has them. */
private fun ShelfItem.known(): ComicLight = ComicLight.picked(title) ?: light?.takeIf { it.rule == ComicLight.RULE }?.run { ComicLight(page, pageStrength, lamp, lampStrength) } ?: ComicLight.of(title)

/** Two pages with nearly the same color look like one when they touch. */
private const val CLOSE = 40

/**
 * Three to five cards that touch each other, in the order in which [Finished] takes them. The third of five, and of three, is the wide
 * one, which touches all others. So it is the one whose color is the furthest from theirs.
 */
private fun arranged(items: List<ShelfItem>): List<ShelfItem> {
    val touching = when (items.size) {
        5 -> listOf(0 to 1, 1 to 3, 3 to 4, 2 to 0, 2 to 1, 2 to 3, 2 to 4)
        4 -> listOf(0 to 1, 2 to 3, 0 to 2, 1 to 3)
        else -> listOf(0 to 1, 0 to 2, 1 to 2)
    }
    fun trouble(some: List<ShelfItem>) = touching.count { (a, b) -> apart(some[a], some[b]) < CLOSE } * 10 +
        (if (some[0].mature) 1000 else 0) + (if (items.size != 4 && !some[2].hasScene) 5 else 0) + (if (items.size > 3 && some[some.size - 2].mature) 1 else 0)
    return orders(items).minWith(compareBy({ trouble(it) }, { some -> if (some.size == 4) 0f else -(some - some[2]).minOf { apart(it, some[2]) } }))
}

private fun orders(items: List<ShelfItem>): List<List<ShelfItem>> = if (items.size < 2) listOf(items) else items.flatMap { one -> orders(items - one).map { listOf(one) + it } }

/** The same for a row. Each is the first of those left that goes with the one before it. What isn't for children is there, and isn't the first thing to see. */
private fun sideBySide(items: List<ShelfItem>): List<ShelfItem> {
    val left = items.toMutableList()
    val row = mutableListOf<ShelfItem>()
    while (left.isNotEmpty()) {
        val next = left.firstOrNull { if (row.isEmpty()) !it.mature else apart(row.last(), it) >= CLOSE } ?: left.first()
        left -= next
        row += next
    }
    return row
}

/** A comic from the library, and the chapter to go on with. */
internal data class ToReadOn(val row: SeriesRow, val next: ChapterRow)

/**
 * The comics from the library for the top of Discover: those with new chapters, the last to come first, and those that somebody is in the middle
 * of, the last one opened first. One with new chapters is only among those, and all of them are there, so that none is missed. Nobody goes on with one that stands still.
 */
internal fun toReadOn(rows: List<SeriesRow>, nexts: Map<Long, ChapterRow>): Pair<List<ToReadOn>, List<ToReadOn>> {
    val (new, others) = rows.filter { !it.aim.isStill }.mapNotNull { row -> nexts[row.series.id]?.let { ToReadOn(row, it) } }.partition { it.row.fresh > 0 }
    return new.sortedByDescending { it.row.freshAt } to others.filter { it.next.isStarted || it.row.read > 0 }.sortedByDescending { it.row.series.openedAt }.take(8)
}

/** What somebody can be in the mood for, as far as there is something for it. */
internal fun moodsOf(items: List<ShelfItem>): List<String> = MOODS.map { it.name }.filter { name -> items.any { name in it.moods } }

/** Something to read, for somebody who isn't looking for a certain title. The search opens from here. */
@Composable
fun DiscoverScreen(
    graph: Graph, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit, onSearch: () -> Unit, onServer: (String?) -> Unit, onStorage: () -> Unit, onComic: (SeriesKey) -> Unit,
    onPartner: (String?) -> Unit, onComics: (mood: String?) -> Unit, onFreeComics: () -> Unit, onNotice: (Notice) -> Unit,
) {
    val all = freeComics(graph)
    val onPhone = comicsOnPhone(graph)
    val library = graph.known.library.collectAsStateWithLifecycle().value
    val (new, begun) = remember(library) { library?.let { (rows, nexts) -> toReadOn(rows, nexts) } ?: (emptyList<ToReadOn>() to emptyList()) }
    val add = rememberAdd(graph, onSeries, onNotice)
    var adding by remember { mutableStateOf(false) }
    LaunchedEffect(graph) {
        graph.lists.begin()
        graph.scope.launch { graph.shelf.refresh() }
    }
    // Not before all is there. What comes later would push what is already shown out of sight.
    if (all == null) return Box(Modifier.fillMaxSize().page())
    val partners = remember(all) { all.filter { it.series.rights.permission == Permission.CREATOR_SAYS_YES } }
    // The overview is for the partner comics. The openly licensed free comics have a page of their own.
    val free = remember(all, partners) { partners.ifEmpty { all } }
    val shared = remember(all, partners) { if (partners.isEmpty()) emptyList() else all.filter { it.key !in partners.mapTo(HashSet()) { one -> one.key } } }
    val first = remember(free, partners) { firstOf(free, if (partners.isNotEmpty()) PARTNER_FIRST else FIRST) }
    val rows = remember(free, partners) { if (partners.isNotEmpty()) partnerRowsOf(free) else rowsOf(free) }
    val moods = remember(free) { moodsOf(free) }
    // Only looked up when somebody comes here. Nothing moves if the internet comes or goes meanwhile.
    val isAlone = remember { !graph.downloads.connection.value.online }
    val ready = remember(all, onPhone) { if (isAlone) all.filter { it.inside > 0 || onPhone[it.key] == true } else emptyList() }
    val list = rememberLazyListState()
    GoesToTop(list)
    val swipe = rememberPagerState { first.size }
    LitBy(first.map { key(it.key) { colorsOf(graph, it) } }) { swipe.currentPage + swipe.currentPageOffsetFraction }
    val safe = safeArea()
    val side = LocalLayoutDirection.current
    val top = safe.calculateTopPadding()
    val (edge, gap) = edge() to gap()
    val density = LocalDensity.current
    // How far down the name of the first comic begins.
    var name by remember { mutableIntStateOf(0) }
    Box(Modifier.fillMaxSize().page().semantics { paneTitle = "Discover" }.padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side))) {
        LazyColumn(Modifier.fillMaxSize().edges(list), list, PaddingValues(bottom = 24.dp + listEnd())) {
            item(key = "first") {
                if (first.isNotEmpty()) First(graph, first, swipe, top, onName = { name = it }, onSearch, onComic, onRead, onNotice)
                else SearchPill(onSearch, Modifier.fillMaxWidth().padding(top = top + 8.dp), onPicture = false)
            }
            // The marks above it need less room than a card.
            val below = if (first.size > 1) 28.dp else 32.dp
            val mine = listOf("New chapters" to new, "Continue reading" to begun).filter { (_, some) -> some.isNotEmpty() }
            mine.forEachIndexed { i, (name, some) ->
                item(key = name) {
                    Section(name, top = if (i == 0) below else 32.dp)
                    LazyRow(contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        items(some, key = { "${it.row.series.id}" }) { (row, next) ->
                            ContinueCard(graph, row, next, Modifier.size(156.dp, 212.dp)) { onRead(row.series.id, next.chapter.id) }
                        }
                    }
                }
            }
            // Without internet most of the others can't be opened. Whoever is here for the first time sees at once what can.
            if (ready.isNotEmpty()) item(key = "ready") {
                Section("Ready without internet", top = if (mine.isNotEmpty()) 32.dp else below, bottom = 4.dp)
                Text("The others come as soon as you’re online.", Type.small, light.soft, Modifier.padding(horizontal = edge))
                LazyRow(Modifier.padding(top = 12.dp), contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    items(ready, key = { "${it.key.source} ${it.key.series}" }) { item ->
                        NamedCover(graph, item, onPhone[item.key], coverWidth(), rows = true, line = if (onPhone[item.key] == true) "In your library" else "${countWords(item.inside, "chapter")} ready", onOpen = onComic)
                    }
                }
            }
            rows.forEachIndexed { i, (name, some) ->
                item(key = "row $name") {
                    Section(name, top = if (i == 0 && ready.isEmpty() && mine.isEmpty()) below else 32.dp)
                    // All cards of a row have the same shape, so that they end on one line. Mostly that is the one that fits its comics.
                    val isTall = some.count { it.isStrip } * 2 > some.size
                    if (i == 0 && name.startsWith("Finished")) Finished(graph, some, onPhone, onComic)
                    else LazyRow(contentPadding = PaddingValues(horizontal = edge), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        items(some, key = { "${it.key.source} ${it.key.series}" }) { item ->
                            if (isTall) ComicCard(graph, item, onPhone[item.key], Modifier.size(156.dp, 312.dp), cardName(24), tall = true, onOpen = onComic)
                            else NamedCover(graph, item, onPhone[item.key], coverWidth(), rows = true, onOpen = onComic)
                        }
                    }
                }
            }
            if (moods.size > 1) item(key = "moods") {
                Section("What are you in the mood for?")
                val across = if (isWide()) 4 else 2
                Column(Modifier.padding(horizontal = edge), Arrangement.spacedBy(gap)) {
                    for (row in MOODS.filter { it.name in moods }.chunked(across)) Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        for (mood in row) MoodCard(mood, Modifier.weight(1f)) { onComics(mood.name) }
                        repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            // Not all that there are, because the partners' own lists below have many more.
            if (free.isNotEmpty()) item(key = "all") { Wide(Modifier.padding(top = 16.dp)) { Button(if (partners.isNotEmpty()) "See our ${free.size} picks" else "See all ${free.size} comics", it, kind = ButtonKind.QUIET) { onComics(null) } } }
            item(key = "partners") {
                Section("Partner comics")
                val showsMature = graph.settings.prefs.collectAsStateWithLifecycle().value.showsMature
                // As many as somebody finds there.
                val sites = graph.lists.state.collectAsStateWithLifecycle().value?.sites.orEmpty().filter { it.isWhole }.associate { it.id to amount(if (showsMature) it.count else it.count - it.mature) }
                // A list, and not four more buttons among the others.
                Wide(at = Alignment.CenterStart) { CompositionLocalProvider(LocalSide provides 18.dp) { Group(it) {
                    // Not every partner has a list that can be kept here. They are named in the order of the rows below.
                    val listed = remember(graph) { graph.shelf.sources.filter { it is Listed }.sortedBy { PARTNERS.keys.indexOf(it.id) }.map { it.name } }
                    if (listed.isNotEmpty()) LinkRow("Filter and sort", more = "${listed.inWords()} in one list") { onPartner(null) }
                    for ((id, name) in PARTNERS) LinkRow(name, value = sites[id]) { onPartner(id) }
                } } }
            }
            if (shared.isNotEmpty()) item(key = "shared") {
                Section("Free comics", bottom = 4.dp)
                Text("Comics whose makers let everybody download and share them.", Type.small, light.soft, Modifier.padding(horizontal = edge))
                Wide(Modifier.padding(top = 12.dp)) { Button("See all ${shared.size} free comics", it, kind = ButtonKind.QUIET) { onFreeComics() } }
            }
            item(key = "own") { Wide(Modifier.padding(top = 32.dp)) { Button("Add your own comics", it, kind = ButtonKind.LINE) { adding = true } } }
        }
        // The clock and the signs of the phone stand on the picture. When that has gone up they need the page behind them, or nobody could read them on the cards.
        TopEdge(top) {
            val head = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "first" }
            if (head == null) 1f else density.comesIn(top.value * density.density, head.offset + name.toFloat(), -head.offset.toFloat())
        }
    }
    ChosenSheet(graph, onSeries, onServer, onStorage, onNotice)
    AddSheet(add, onServer = { onServer(null) }, isOpen = adding) { adding = false }
}

/** The next chapter of a comic from the library, in one of the rows at the top of Discover. */
@Composable
private fun ContinueCard(graph: Graph, row: SeriesRow, next: ChapterRow, modifier: Modifier, onClick: () -> Unit) {
    val series = row.series
    val found = graph.library.covers.found(series, row.mayCrop, box = DpSize(156.dp, 212.dp))
    val art = if (found != null && found.picture == null) null else Pictured(found?.picture)
    val part = next.part?.takeIf { it > 0.0 && it < 1.0 }?.let { ", ${(it * 100).roundToInt()}%" }.orEmpty()
    // There are only two lines. What is new has the first one to itself, or a long name of a chapter would push it out.
    ArtCard(series.title, if (row.fresh > 0) "${row.fresh} new\n${next.chapter.label()}" else next.chapter.label() + part, series.light, art, modifier, onClick = onClick)
}

/** Of a cover in a row. Its name below it needs more room when the text is large. */
@Composable
internal fun coverWidth() = Modifier.width(132.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.3f))

/** A button as wide as the screen. On a tablet it is as wide as on a phone and in the middle, and a card begins [at] the same place as the title above it. */
@Composable
private fun Wide(modifier: Modifier = Modifier, at: Alignment = Alignment.Center, button: @Composable (Modifier) -> Unit) = Box(modifier.fillMaxWidth().padding(horizontal = edge()), at) { button(Modifier.widthIn(max = 400.dp).fillMaxWidth()) }

/** Where the search opens. The field there has its sign and its words at the same place. */
@Composable
private fun SearchPill(onClick: () -> Unit, modifier: Modifier, onPicture: Boolean) {
    val light = light
    Box(modifier.padding(horizontal = 16.dp), Alignment.Center) {
        Row(
            Modifier.widthIn(max = 400.dp).fillMaxWidth().clip(Shapes.round).drawBehind { drawRect(if (onPicture) light.solid.copy(alpha = 0.95f) else light.button) }
                .clickable(null, press(On.DARK), role = Role.Button, onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 18.dp),
            Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
        ) {
            Icon(Icons.search)
            Text("Search for a title", lines = 1)
        }
    }
}

/**
 * One comic as large as the screen, and the others one swipe away. The picture, the name and the line about it go with the finger. The
 * buttons stay where they are and only change their colors, so that somebody can swipe, look and tap without searching for them.
 */
@Composable
private fun First(graph: Graph, items: List<ShelfItem>, swipe: PagerState, top: Dp, onName: (Int) -> Unit, onSearch: () -> Unit, onOpen: (SeriesKey) -> Unit, onRead: (Long, Long) -> Unit, onNotice: (Notice) -> Unit) {
    val density = LocalDensity.current
    val isWide = isWide()
    var words by remember(density, LocalWindowInfo.current.containerDpSize) { mutableIntStateOf(0) }
    var buttons by remember { mutableIntStateOf(with(density) { 56.dp.roundToPx() }) }
    val gap = if (isWide) 20.dp else 16.dp
    val foot = with(density) { buttons.toDp() } + gap
    val screen = LocalWindowInfo.current.containerDpSize.height
    // On a tablet on its side the first row below it would be out of sight.
    val usual = pictureHeight(590.dp, low = 460.dp, more = 700 / 590f, lying = 300.dp).let { if (isWide && !isLying()) minOf(it, maxOf(460.dp, screen - 200.dp)) else it }
    // With very large letters it is as high as they need, or they would stand on the search.
    val high = maxOf(usual, top + 76.dp + with(density) { words.toDp() } + foot)
    val marks = if (items.size > 1) gap + 6.dp else 0.dp
    // A swipe that begins on a button never reaches a pager beside it. So what lies over the pager takes every touch, and the pager only
    // shows the comics. If it got a touch as well, it would remember its direction and send the next slow swipe the wrong way.
    val stretch = rememberOverscrollEffect()
    val turn = ScrollableDefaults.reverseDirection(LocalLayoutDirection.current, Orientation.Horizontal, reverseScrolling = false)
    val fling = PagerDefaults.flingBehavior(swipe, snapAnimationSpec = spring(1f, 400f))
    // Whatever fills more than half of the screen is the one that all of it is for.
    val now = swipe.currentPage.coerceIn(items.indices)
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxWidth().height(high + marks).grows(items[now].title, corner = 0.dp)) {
        HorizontalPager(swipe, Modifier.fillMaxSize().clearAndSetSemantics {}, beyondViewportPageCount = 1, userScrollEnabled = false, key = { items[it].id.ifEmpty { items[it].key.toString() } }, overscrollEffect = stretch) { i ->
            FirstComic(graph, items[i], swipe, high, foot) {
                if (it > words) words = it
                if (i == swipe.currentPage) onName(with(density) { (high - foot).roundToPx() } - it)
            }
        }
        Box(
            Modifier.fillMaxSize().scrollable(swipe, Orientation.Horizontal, stretch, reverseDirection = turn, flingBehavior = fling)
                .clickable(null, indication = null, onClickLabel = "Open", role = Role.Button) { onOpen(items[swipe.currentPage].key) }
                .semantics {
                    fun turnTo(label: String, to: Int) = CustomAccessibilityAction(label) {
                        scope.launch { swipe.scrollToPage(to) }
                        true
                    }.takeIf { to in items.indices }
                    customActions = listOfNotNull(turnTo("Next comic", now + 1), turnTo("Previous comic", now - 1))
                },
        ) {
            // What the pager shows, for those who have it read aloud.
            Column(Modifier.align(Alignment.Center)) {
                Spacer(Modifier.semantics {
                    text = AnnotatedString(items[now].title)
                    heading()
                })
                if (items.size > 1) Spacer(Modifier.semantics { text = AnnotatedString("${now + 1} of ${items.size}") })
                Spacer(Modifier.semantics { text = AnnotatedString(items[now].about()) })
            }
            SearchPill(onSearch, Modifier.fillMaxWidth().padding(top = top + 8.dp), onPicture = true)
            Column(Modifier.align(Alignment.BottomEnd).fillMaxWidth(besidePicture()), Arrangement.spacedBy(gap), Alignment.CenterHorizontally) {
                Buttons(graph, items[now], Modifier.padding(horizontal = 16.dp).widthIn(max = 400.dp).onSizeChanged { buttons = it.height }, onRead, onOpen, onNotice)
                if (items.size > 1) Marks(swipe, items.size)
            }
        }
    }
}

private fun ShelfItem.about() = listOfNotNull(line, if (mature) "Not for children." else null).joinToString(" ")

/**
 * Who made it, and the license it is here under. Shown with the comic, as the license asks. A credit begins with the title, and that stands right
 * above in large letters, so here it goes on with what comes after it: "By Hana Seo, CC BY 4.0", or "By Nakdong Duck, © Thunderscans EN".
 */
private fun ShelfItem.byline(): String {
    val names = series.authors.filter { it.isNotBlank() }.joinToString(" & ")
    val by = names.takeIf { it.isNotEmpty() && !it.equals(series.publisher, ignoreCase = true) }?.let { "By $it" }
    val credit = series.rights.credit?.takeIf { it.isNotBlank() } ?: return by.orEmpty()
    val rest = credit.removePrefix(title).trimStart()
    return when {
        rest.startsWith("©") -> listOfNotNull(by, rest).joinToString(", ")
        rest.startsWith("by ") -> rest.replaceFirstChar { it.uppercase() }
        else -> listOfNotNull(by, credit).joinToString(", ")
    }.withLicenseInOnePiece()
}

/** How much of the width the words have. On a phone on its side the picture stands beside them, and anywhere else behind them. */
@Composable
private fun besidePicture() = if (isLying()) 0.6f else 1f

/** The part that goes with the finger: the picture, the name and the line about it. */
@Composable
private fun FirstComic(graph: Graph, item: ShelfItem, swipe: PagerState, high: Dp, foot: Dp, onWords: (Int) -> Unit) {
    val density = LocalDensity.current
    val isWide = isWide()
    val isLow = LocalWindowInfo.current.containerDpSize.height < 700.dp
    var name by remember { mutableIntStateOf(0) }
    var line by remember { mutableIntStateOf(0) }
    var credit by remember { mutableIntStateOf(0) }
    val art = graph.shelfPictures.pictured(item.scene, wide = true)
    val solid = maxOf(if (isWide) 130.dp else 120.dp, with(density) { (line + credit).toDp() } + foot)
    Box(Modifier.fillMaxSize()) {
        // As on the page of the comic, so that nothing stands on a face.
        if (isLying()) Box(Modifier.fillMaxWidth(0.45f)) { Melting(art?.picture, high, Modifier.seam(swipe), solid = 12.dp, fade = 96.dp, sides = 56.dp, focus = art?.focus ?: LookAt(), under = safeArea().calculateTopPadding() + 60.dp) }
        else Melting(art?.picture, high, Modifier.seam(swipe), solid = solid, fade = if (isWide) 330.dp else 270.dp, sides = if (hasRail()) 80.dp else 0.dp, focus = art?.focus ?: LookAt(), under = safeArea().calculateTopPadding() + 60.dp) { name }
        Box(Modifier.fillMaxWidth().height(high), Alignment.BottomEnd) {
            Column(Modifier.fillMaxWidth(besidePicture()).padding(bottom = foot).onSizeChanged { onWords(it.height) }, horizontalAlignment = Alignment.CenterHorizontally) {
                val sizes = if (isLying()) NAME_SIZES.drop(2) else if (art == null) ALONE.drop(if (isLow) 3 else 0) else if (isWide) listOf(104, 88) + NAME_SIZES else if (isLow) listOf(60) + NAME_SIZES.drop(1) else NAME_SIZES
                BigText(item.title, Modifier.padding(horizontal = 16.dp).onSizeChanged { name = it.height }, sizes, color = if (art == null) light.lamp else light.text)
                Text(item.about(), Type.body, light.text, Modifier.padding(horizontal = 24.dp).onSizeChanged { line = it.height }.padding(top = 6.dp), align = TextAlign.Center)
                val by = item.byline()
                if (by.isNotBlank()) Text(by, Type.small, light.soft, Modifier.padding(horizontal = 24.dp).onSizeChanged { credit = it.height }.padding(top = 6.dp), align = TextAlign.Center)
            }
        }
    }
}

/** While two pictures pass, each of them goes over into the page where they touch. A hard cut would run through the light that they share. */
@Composable
private fun Modifier.seam(swipe: PagerState): Modifier {
    val light = light
    return drawWithCache {
        val wide = 48.dp.toPx()
        val left = Brush.horizontalGradient(*BLACK_MELT, startX = 0f, endX = wide)
        val right = Brush.horizontalGradient(*BLACK_MELT, startX = size.width, endX = size.width - wide)
        onDrawWithContent {
            drawContent()
            val part = (abs(swipe.currentPageOffsetFraction) * 10).coerceAtMost(1f)
            if (part > 0f) {
                melt(left, light.page, Offset.Zero, Size(wide, size.height), part)
                melt(right, light.page, Offset(size.width - wide, 0f), Size(wide, size.height), part)
            }
        }
    }
}

/** For a name that stands in the place of the picture. */
private val ALONE = listOf(136, 112, 96, 84, 72, 64, 56, 46, 36, 30)

/** Somebody has tapped on the button of [comic], at [since]. */
private class Opening(val comic: SeriesKey, val does: Does, val since: Long = SystemClock.elapsedRealtime()) {
    var job: Job? = null

    /** Nothing opens any more for somebody who has gone on to something else. What only has to come still does. */
    fun callOff() {
        if (does != Does.GET) job?.cancel()
    }
}

/** What to do with the comic in front: read it at once, or choose what of it should be on this phone. */
@Composable
private fun Buttons(graph: Graph, item: ShelfItem, modifier: Modifier, onRead: (Long, Long) -> Unit, onOpen: (SeriesKey) -> Unit, onNotice: (Notice) -> Unit) {
    val origins = graph.known.origins.collectAsStateWithLifecycle().value
    val library = graph.known.library.collectAsStateWithLifecycle().value
    val mine = origins?.firstOrNull { it.source == item.key.source && it.series == item.key.series }?.seriesId
    val unread = library?.second?.get(mine)
    // Whoever has read all of it begins again, with the chapter that the button opens then.
    val first by remember(mine, unread == null) { if (mine == null || unread != null) flowOf(null) else graph.library.chapters(mine).map { it.firstOrNull() } }.collectAsStateWithLifecycle(null)
    val next = unread ?: first
    val key = next?.chapter?.download
    val waits by remember(key) { graph.downloads.status.map { all -> all[key]?.takeIf { it.state == Stage.WANTED } }.distinctUntilChanged() }.collectAsStateWithLifecycle(null)
    val connection by graph.downloads.connection.collectAsStateWithLifecycle()
    val isOffline = !connection.online && if (next == null) item.inside == 0 else graph.downloads.needsInternet(next.chapter)
    val step = when {
        // For the moment until somebody knows whether it was begun.
        origins == null || library == null -> NextStep(Does.READ, "Read", "Read")
        next != null -> nextStep(next.chapter, next.isStarted, waits, isOffline)
        isOffline -> NextStep(Does.GET, "Get it when I’m online", "Get it later")
        else -> NextStep(Does.READ, "Read chapter 1", "Read")
    }

    var opening by remember { mutableStateOf<Opening?>(null) }
    DisposableEffect(item.key, LocalInFront.current) { onDispose { opening?.callOff() } }
    // What was tapped last counts, here and below.
    fun open(does: Does) {
        opening?.callOff()
        graph.finder.drop()
        val now = Opening(item.key, does)
        opening = now
        now.job = graph.scope.launch {
            try {
                if (does == Does.GET) later(graph, item, onNotice) else nextOf(graph, item)?.let { (series, chapter) -> withContext(Dispatchers.Main) { onRead(series, chapter) } }
            } catch (e: SourceException) {
                onNotice(Notice("${item.title}: ${e.sourceWords().removeSuffix(".")}", "Try again") { open(does) })
            } catch (_: IOException) {
                onNotice(Notice("The chapters of ${item.title} didn’t come. Yomu needs the internet for them once.", "Try again") { open(does) })
            } finally {
                if (opening === now) opening = null
            }
        }
    }
    Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        // Mostly the reader is there before anybody could read anything else on it.
        val wait = opening?.takeIf { it.comic == item.key }?.let { waitWords(it.since) }
        val words = when (wait) {
            null, Wait.QUIET -> if (textRoom == TextRoom.HUGE) step.short else step.words
            Wait.ASKING -> "Getting the chapter"
            Wait.SLOW -> "Still getting it"
            Wait.LONG -> "Stop"
        }
        val isStop = wait == Wait.LONG
        // Once it says that it waits, it no longer looks as if a tap would do something.
        val isQuiet = step.does == Does.WAIT || wait != null && wait != Wait.QUIET
        Button(words, Modifier.weight(1f), Icons.play.takeIf { step.does == Does.READ && !isQuiet }, if (isQuiet) ButtonKind.QUIET else ButtonKind.MAIN, side = 16.dp) {
            if (isStop) opening?.job?.cancel() else if (wait == null) { if (step.does == Does.WAIT) onOpen(item.key) else open(step.does) }
        }
        RoundButton(Icons.download, "Download ${item.title}", size = 56.dp) {
            opening?.callOff()
            graph.finder.choose(item.series.card, listOf(item.series.card))
        }
    }
}

/** The next chapter comes as soon as there is internet, and a line at the bottom says so. */
private suspend fun later(graph: Graph, item: ShelfItem, onNotice: (Notice) -> Unit) {
    val offer = graph.downloads.look(item.series.card)
    val chapter = offer.list.chapters.getOrNull(offer.place) ?: offer.list.chapters.first()
    begin(graph, Wish(setOf(chapter.key), null, onMobile = false), isLocal = false, onNotice, item.title, tells = true) { graph.downloads.begin(offer, it.picked, null) }
}

/** The chapter to read next, with its series. If the comic isn't in the library, that is its first one, and only that one comes. */
private suspend fun nextOf(graph: Graph, item: ShelfItem): Pair<Long, Long>? {
    val downloads = graph.downloads
    val mine = downloads.origins.first().firstOrNull { it.source == item.key.source && it.series == item.key.series }?.seriesId
    val rows = if (mine == null) emptyList() else graph.library.chapters(mine).first()
    val next: ChapterRow? = rows.next() ?: rows.firstOrNull()
    // If it isn't here, the reader asks for it itself.
    if (mine != null && next != null) return mine to next.chapter.id
    val offer = downloads.look(item.series.card)
    // Once it is written down, all of it is, or the comic would be in the library with nothing on its way. Only the reader doesn't open any more.
    val begun = withContext(NonCancellable) { downloads.beginToRead(offer, offer.list.chapters.first().key) }
    // Not from what has begun. That leaves out what is here already.
    return graph.library.chaptersNow(begun.series).firstOrNull()?.let { begun.series to it.id }
}

/** Which of them it is. The long one goes along with the finger. */
@Composable
private fun Marks(swipe: PagerState, count: Int) {
    val light = light
    Canvas(Modifier.size((22 + 12 * (count - 1)).dp, 6.dp)) {
        val at = (swipe.currentPage + swipe.currentPageOffsetFraction).coerceIn(0f, count - 1f)
        var x = 0f
        for (i in 0 until count) {
            val part = (1 - abs(at - i)).coerceAtLeast(0f)
            val wide = (6 + 16 * part).dp.toPx()
            drawRoundRect(lerp(light.line, light.lamp, part), Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - x - wide else x, 0f), Size(wide, size.height), CornerRadius(size.height / 2))
            x += wide + 6.dp.toPx()
        }
    }
}

/** Finished comics as cards that touch: two, a wide one and two, and on a tablet three, and then the wide one with one beside it. */
@Composable
private fun Finished(graph: Graph, items: List<ShelfItem>, onPhone: Map<SeriesKey, Boolean>, onOpen: (SeriesKey) -> Unit) = BoxWithConstraints(Modifier.padding(horizontal = edge())) {
    val isWide = isWide()
    val gap = gap()
    val across = if (isWide && items.size != 4) 3 else 2
    val small = (maxWidth - gap * (across - 1)) / across
    val lines = when (items.size) {
        5 -> if (isWide) listOf(listOf(0, 1, 3), listOf(2, 4)) else listOf(listOf(0, 1), listOf(2), listOf(3, 4))
        4 -> listOf(listOf(0, 1), listOf(2, 3))
        else -> if (isWide) listOf(listOf(0, 1, 2)) else listOf(listOf(0, 1), listOf(2))
    }
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        for (line in lines) Row(Modifier.height(if (isWide) 300.dp else if (line.size == 1) 216.dp else 208.dp), Arrangement.spacedBy(gap)) {
            for (i in line) {
                val isLarge = line.size < across
                ComicCard(
                    graph, items[i], onPhone[items[i].key], Modifier.width(if (isLarge && i == line.first()) small * 2 + gap else small).fillMaxHeight(),
                    if (isLarge && i == line.first()) cardName(40) else if (isWide) cardName(34) else Type.card, wide = isLarge && i == line.first() || isWide, onOpen = onOpen,
                )
            }
        }
    }
}

/** [light] is that of the picture's quiet side, where the name stands. */
private class Mood(val name: String, val light: ComicLight, @DrawableRes val picture: Int)

private val MOODS = listOf(
    Mood("Funny", ComicLight(52f, .109f, 81f, .125f), R.drawable.mood_funny),
    Mood("Quiet", ComicLight(225f, .096f, 81f, .125f), R.drawable.mood_quiet),
    Mood("Dark", ComicLight(26f, .047f, 81f, .125f), R.drawable.mood_dark),
    Mood("Far away", ComicLight(287f, .097f, 81f, .125f), R.drawable.mood_far),
)

@Composable
private fun MoodCard(mood: Mood, modifier: Modifier, onClick: () -> Unit) = Lit(mood.light) {
    Box(modifier.height(96.dp).clip(Shapes.card).page().edge().clickable(null, press(On.PICTURE, Shapes.card), role = Role.Button, onClick = onClick)) {
        Image(ImageBitmap.imageResource(mood.picture), null, Modifier.align(Alignment.CenterEnd).fillMaxWidth(0.72f).wrapContentWidth(Alignment.End).width(120.dp).fillMaxHeight().meltsToEnd(0.75f, atStart = true), contentScale = ContentScale.Crop)
        Heading(mood.name, Type.card, modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 14.dp), isHeading = false)
    }
}
