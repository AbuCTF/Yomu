package io.github.abuctf.yomu.library

import android.content.Context
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.R
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Damage
import io.github.abuctf.yomu.data.GATHER
import io.github.abuctf.yomu.data.Library
import io.github.abuctf.yomu.data.Root
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.Sort
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.Waiting
import io.github.abuctf.yomu.data.going
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.dayWords
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.downloads.readWords
import io.github.abuctf.yomu.downloads.rememberCanTellNews
import io.github.abuctf.yomu.look.BigText
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Chip
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.look.Cover
import io.github.abuctf.yomu.look.EDGE as MELTING
import io.github.abuctf.yomu.look.FittedText
import io.github.abuctf.yomu.look.GoesToTop
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LinkRow
import io.github.abuctf.yomu.look.LitBy
import io.github.abuctf.yomu.look.LookAt
import io.github.abuctf.yomu.look.Melting
import io.github.abuctf.yomu.look.NeedsYouMark
import io.github.abuctf.yomu.look.On
import io.github.abuctf.yomu.look.PickRow
import io.github.abuctf.yomu.look.PlaceLine
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.SheetTitle
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.TopEdge
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.comesIn
import io.github.abuctf.yomu.look.edge
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.fadeOf
import io.github.abuctf.yomu.look.focus
import io.github.abuctf.yomu.look.gap
import io.github.abuctf.yomu.look.grows
import io.github.abuctf.yomu.look.growsAlong
import io.github.abuctf.yomu.look.isLow
import io.github.abuctf.yomu.look.isLying
import io.github.abuctf.yomu.look.isWide
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.listEnd
import io.github.abuctf.yomu.look.melts
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.pictureHeight
import io.github.abuctf.yomu.look.press
import io.github.abuctf.yomu.look.rememberProgress
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.look.shaded
import io.github.abuctf.yomu.look.shorter
import io.github.abuctf.yomu.look.textRoom
import io.github.abuctf.yomu.look.whole
import io.github.abuctf.yomu.search.freeComics
import io.github.abuctf.yomu.settings.rememberBackup
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import yomu.comic.NaturalOrder
import yomu.source.SeriesKey

private enum class Filter(val aim: Aim? = null) { ALL, NEW, GATHERS(Aim.GATHERS), LATER(Aim.LATER), PAUSED(Aim.PAUSED), DROPPED(Aim.DROPPED), FINISHED }

private enum class Ask { NOTHING, SORT, ADD }

/** With fewer others than this the small library stays simple: larger covers, and nothing to filter. */
private const val FEW = 4

/** The comic at the top, and its chapter. [waits] is one that was read later and can't go on without internet. */
internal class Now(val row: SeriesRow, val next: ChapterRow, val waits: SeriesRow? = null)

/** What "Continue" goes on with: the comic read last that still has a chapter, or before anything was read the one that came last. Without internet one that is on this phone goes first, and one that stands still never does before the others. */
internal fun nowOf(shelf: List<SeriesRow>, nexts: Map<Long, ChapterRow>, isOnline: Boolean): Now? {
    val some = shelf.going().filter { it.series.id in nexts }
    fun SeriesRow.isHere() = nexts.getValue(series.id).chapter.state.let { it != State.AWAY && it != State.GONE }
    fun best(rows: List<SeriesRow>) = rows.firstOrNull { isOnline || it.isHere() }
    val read = some.filter { it.series.openedAt > 0 }.sortedByDescending { it.series.openedAt }
    val new = some.filter { it.series.openedAt == 0L }.sortedWith(Sort.ADDED.order())
    val row = best(read) ?: best(new) ?: read.firstOrNull() ?: new.firstOrNull() ?: return null
    return Now(row, nexts.getValue(row.series.id), read.firstOrNull()?.takeIf { it !== row })
}

/** Decides that once for as long as the screen is open, so that it never changes under a finger. Only the chapter goes on. */
private class Top(private val isOnline: Boolean) {
    private var last: Now? = null

    fun of(shelf: List<SeriesRow>, nexts: Map<Long, ChapterRow>): Now? {
        val row = shelf.firstOrNull { it.series.id == last?.row?.series?.id }
        val next = nexts[row?.series?.id]
        last = if (row != null && !row.aim.isStill && next != null) Now(row, next, last?.waits) else nowOf(shelf, nexts, isOnline)
        return last
    }
}

private fun Context.isOnline(): Boolean = getSystemService(ConnectivityManager::class.java).activeNetwork != null

/** The same for as long as somebody looks. */
@Composable
private fun rememberOnline(): Boolean {
    val context = LocalContext.current
    var isOnline by remember { mutableStateOf(context.isOnline()) }
    DisposableEffect(context) {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val heard = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                isOnline = true
            }

            override fun onLost(network: Network) {
                isOnline = false
            }
        }
        // It throws if an app asks for too many of these, and then it stays as it was.
        val isHeard = runCatching { manager.registerDefaultNetworkCallback(heard) }.isSuccess
        onDispose { if (isHeard) manager.unregisterNetworkCallback(heard) }
    }
    return isOnline
}

@Composable
fun LibraryScreen(graph: Graph, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit, onHistory: () -> Unit, onSettings: () -> Unit, onDiscover: () -> Unit, onSearch: () -> Unit, onServer: () -> Unit, onComic: (SeriesKey) -> Unit, onDownloads: () -> Unit, onMoveIn: () -> Unit, onNotice: (Notice) -> Unit) {
    val library = graph.library
    val loaded by graph.known.library.collectAsStateWithLifecycle()
    val folders by graph.known.lost.collectAsStateWithLifecycle()
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    val own = rememberSaveable(saver = OwnLists.Saver) { OwnLists() }
    var ask by remember { mutableStateOf(Ask.NOTHING) }
    val add = rememberAdd(graph, onSeries, onNotice)
    val list = rememberLazyGridState()
    GoesToTop(list)

    val (shelf, nexts) = loaded ?: return Box(Modifier.fillMaxSize().page())
    val safe = safeArea()
    if (shelf.isEmpty()) {
        EmptyLibrary(graph, safe, onDiscover, onAdd = { ask = Ask.ADD }, onHistory, onSettings, onNotice)
        AddSheet(add, onServer, isOpen = ask == Ask.ADD, onMoveIn) { ask = Ask.NOTHING }
        return
    }
    // Before that is known, nobody can say what is wrong with a file that isn't there.
    val lost = folders ?: return Box(Modifier.fillMaxSize().page())
    val lists = graph.known.lists.collectAsStateWithLifecycle().value ?: return Box(Modifier.fillMaxSize().page())

    val context = LocalContext.current
    val first = remember { Top(context.isOnline()) }
    val now = remember(shelf, nexts) { first.of(shelf, nexts) }
    val lastOpened = remember(shelf) { shelf.going().maxBy { it.series.openedAt } }
    LitBy((now?.row ?: lastOpened).series.light)
    val also = remember(shelf, nexts, now) { shelf.filter { it.series.openedAt > 0 && it.series.id in nexts && it !== now?.row && !it.aim.isStill }.sortedByDescending { it.series.openedAt } }
    val isFew = shelf.size <= FEW
    val hasFilters = !isFew || lists.isNotEmpty()
    val mine = lists.firstOrNull { it.id == own.chosen }
    // One that has nothing to show any more is only left when somebody comes back.
    remember { (if (shelf.any { filter.fits(it) }) filter else Filter.ALL).also { filter = it } }
    val shown = remember(shelf, filter, mine, hasFilters, prefs.sort) { shelf.filter { if (mine != null) it.series.key in mine.keys else !hasFilters || filter.fits(it) }.sortedWith(compareBy<SeriesRow> { it.aim == Aim.DROPPED }.then(prefs.sort.order())) }
    val side = LocalLayoutDirection.current
    val (start, end) = edge() + safe.calculateStartPadding(side) to edge() + safe.calculateEndPadding(side)
    val top = safe.calculateTopPadding()
    val hasLargeText = textRoom != TextRoom.USUAL
    val across = Across(isFew, hasLargeText)
    val isLarge = (isFew || hasLargeText) && LocalWindowInfo.current.containerDpSize.width < 600.dp
    // Where the title begins. When it gets near to the clock, the page comes in behind that.
    val titleTop = remember { mutableIntStateOf(0) }
    // The folder that the chapter at the top is in, if Yomu can't look into it.
    val away = now?.next?.chapter?.takeIf { it.state == State.GONE }?.let { one -> lost.firstOrNull { it.holds(one.place) } }
    Box(Modifier.fillMaxSize().page().semantics { paneTitle = "Library" }.readsThat(library)) {
        LazyVerticalGrid(across, Modifier.fillMaxSize().edges(list), list, PaddingValues(start = start, end = end, bottom = listEnd()), horizontalArrangement = Arrangement.spacedBy(gap())) {
            item(key = "top", span = { GridItemSpan(maxLineSpan) }, contentType = "top") {
                Column(Modifier.outdent(start, end)) {
                    Box {
                        key(now?.row?.series?.id) { if (now != null) Continue(graph, now, away, isFew, top, titleTop, onSeries, onRead, onDownloads, onNotice) else AllRead(graph, lastOpened, isFew, top, titleTop, onSeries, onDiscover) }
                        Row(Modifier.fillMaxWidth().padding(start = start, end = end, top = top + 8.dp), Arrangement.spacedBy(8.dp, Alignment.End)) {
                            RoundButton(Icons.search, "Search", onPicture = true, onClick = onSearch)
                            RoundButton(Icons.history, "History", onPicture = true, onClick = onHistory)
                            RoundButton(Icons.gear, "Settings", onPicture = true, onClick = onSettings)
                        }
                    }
                    if (!hasFilters) Spacer(Modifier.height(28.dp)) else {
                        if (also.isNotEmpty() && !isFew) {
                            Heading("Also reading", modifier = Modifier.padding(start = start, end = end, top = 24.dp, bottom = 12.dp))
                            LazyRow(contentPadding = PaddingValues(start = start, end = end), horizontalArrangement = Arrangement.spacedBy(gap())) {
                                items(also, key = { it.series.id }) { row ->
                                    val next = nexts.getValue(row.series.id)
                                    val spoken = listOfNotNull(row.series.title, next.chapter.lowLabel(), next.part?.takeIf { next.isStarted }?.let { "${Math.round(it * 100)} percent read" }).joinToString(", ")
                                    ComicRow(
                                        graph, row.series, row.mayCrop, listOfNotNull(next.chapter.label(), row.lastWords()).joinToString(", "), Modifier.animateItem(),
                                        part = (next.part ?: 0.0).toFloat().takeIf { next.isStarted } ?: 0f, small = true, spoken = spoken,
                                    ) { onRead(row.series.id, next.chapter.id) }
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = if (mine == null || shown.isEmpty()) 16.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
                            val chips = rememberScrollState()
                            // The chosen list stays in sight, also when it is new or stands somewhere else now. This is from where to where, counted from the side on which the row begins.
                            var stands by remember { mutableStateOf(0 to 0) }
                            val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                            val sizes by rememberUpdatedState(with(LocalDensity.current) { Triple(start.roundToPx(), MELTING.roundToPx(), 64.dp.roundToPx()) })
                            val order = listOf(lists.map { it.id }, mine?.id, LocalWindowInfo.current.containerDpSize.width, LocalDensity.current.fontScale)
                            // Whoever comes back to the library finds the row as they have left it.
                            val before = remember { arrayOf(order) }
                            LaunchedEffect(order) {
                                if (before[0] == order) return@LaunchedEffect
                                before[0] = order
                                if (mine == null) return@LaunchedEffect
                                withFrameNanos {}
                                // A phone that is turned gets its new sizes one after the other.
                                withTimeoutOrNull(1_000) {
                                    snapshotFlow { Triple(stands, sizes, chips.viewportSize) }.collectLatest { (stands, sizes, wide) ->
                                        val (first, near, far) = sizes
                                        // Only the row moves, and never the page. It isn't under the edge either, where it would melt away. Behind it is room for the sign of "New list", or only a sliver of that would show.
                                        val (from, to) = first + stands.first - near to first + stands.second + far
                                        if (from < chips.value) chips.animateScrollTo(from) else if (to > chips.value + wide) chips.animateScrollTo(minOf(from, to - wide))
                                    }
                                }
                            }
                            val placed = Modifier.onPlaced { at ->
                                val (left, right) = at.positionInParent().x.roundToInt().let { it to it + at.size.width }
                                val wide = at.parentLayoutCoordinates?.size?.width ?: 0
                                stands = if (isRtl) wide - right to wide - left else left to right
                            }
                            Row(Modifier.weight(1f).edges(end = { if (chips.canScrollForward) 1f else 0f }).horizontalScroll(chips).padding(start = start, end = 8.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
                                val word = @Composable { choice: Filter ->
                                    if (choice == Filter.ALL || choice == filter || shelf.any { choice.fits(it) }) Chip(choice.words(shelf), mine == null && filter == choice) {
                                        own.chosen = null
                                        filter = choice
                                    }
                                }
                                word(Filter.ALL)
                                word(Filter.NEW)
                                for (one in lists) key(one.id) { Chip(one.name, one == mine, Modifier.widthIn(max = 220.dp).then(if (one == mine) placed else Modifier)) { own.chosen = one.id } }
                                for (choice in Filter.entries) if (choice != Filter.ALL && choice != Filter.NEW) word(choice)
                                NewListButton { own.ask = OwnLists.Ask.NEW }
                            }
                            // Its sign ends where the covers do.
                            IconButton(Icons.sort, "Sort", Modifier.padding(end = end - 12.5.dp)) { ask = Ask.SORT }
                        }
                    }
                    // With nothing to show, the way to change it stands below the words that say so.
                    if (mine != null && shown.isNotEmpty()) ListLine(shown.size, Modifier.padding(start = start, end = end - 12.dp, bottom = 4.dp)) { own.ask = OwnLists.Ask.MORE }
                    Files(graph, shelf, lost, away, Modifier.padding(start = start, end = end), onSeries, onNotice)
                    DamageRow(graph, Modifier.padding(start = start, end = end, bottom = 16.dp))
                    BackRow(graph, Modifier.padding(start = start, end = end, bottom = 16.dp))
                }
            }
            items(shown, key = { it.series.id }, contentType = { "comic" }) { row ->
                SeriesCell(graph, row, nexts[row.series.id], isLarge, lost.isNotEmpty(), Modifier.animateItem().padding(bottom = 20.dp)) { onSeries(row.series.id) }
            }
            if (shown.isEmpty()) item(key = "none", span = { GridItemSpan(maxLineSpan) }) {
                if (mine == null) Text(filter.none, color = light.soft, modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp), align = TextAlign.Center)
                else Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
                    Text(if (mine.keys.isEmpty()) "Nothing is on this list yet" else awayWords(mine.keys.size), color = light.soft, align = TextAlign.Center)
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Button("Choose its comics", Modifier.wide(), kind = ButtonKind.QUIET) { own.ask = OwnLists.Ask.COMICS }
                        Box(Modifier.padding(top = 4.dp).heightIn(min = 48.dp).clip(Shapes.round).clickable(role = Role.Button) { own.ask = OwnLists.Ask.MORE }.padding(horizontal = 20.dp), Alignment.Center) { Text("Change the list", Type.chip) }
                    }
                }
            }
            if (shelf.size == 1) item(key = "free", span = { GridItemSpan(maxLineSpan) }) { FreeRow(graph, start, end, onComic) }
        }
        val density = LocalDensity.current
        TopEdge(top) { if (list.firstVisibleItemIndex > 0) 1f else list.firstVisibleItemScrollOffset.toFloat().let { scrolled -> with(density) { comesIn(top.toPx(), titleTop.intValue - scrolled, scrolled) } } }
    }

    ListsSheet(graph, own, lists, shelf, onNotice)
    Sheet(prefs.sort.takeIf { ask == Ask.SORT }, onGone = { ask = Ask.NOTHING }) { chosen ->
        Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup().padding(bottom = 24.dp)) {
            SheetTitle("Sort by")
            for (sort in SORTS) PickRow(sort.label, chosen == sort) {
                graph.settings.change { it.copy(sort = sort) }
                ask = Ask.NOTHING
            }
        }
    }
}

/** Three covers side by side on a phone, or two large ones if there are only a few or the text is large. On a tablet five and more. */
private class Across(private val isFew: Boolean, private val isLarge: Boolean) : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val room = availableSize.toDp()
        val count = if (room < 560.dp) (if (isFew || isLarge) 2 else 3) else if (isLarge) ((room + 8.dp) / 190.dp).toInt().coerceAtLeast(3) else ((room + 8.dp) / 150.dp).toInt().coerceIn(5, 8)
        val free = availableSize - spacing * (count - 1)
        return List(count) { free / count + if (it < free % count) 1 else 0 }
    }

    override fun equals(other: Any?) = other is Across && other.isFew == isFew && other.isLarge == isLarge
    override fun hashCode() = (if (isFew) 1 else 0) + if (isLarge) 2 else 0
}

/** Two covers across on a small phone, three on a usual one, five or more on a tablet. Large text needs wider ones. */
@Composable
internal fun coverWidth(): Dp = 104.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)

private fun Filter.words(shelf: List<SeriesRow>): String = when (this) {
    Filter.ALL -> "All ${shelf.size}"
    Filter.NEW -> shelf.count(::fits).let { if (it == 0) "New" else "New $it" }
    Filter.FINISHED -> "Finished"
    Filter.GATHERS, Filter.LATER, Filter.PAUSED, Filter.DROPPED -> aim!!.label
}

private val Filter.none get() = when (this) {
    Filter.ALL -> "Nothing here yet"
    Filter.NEW -> "No new chapters right now"
    Filter.GATHERS -> "No comic waits for $GATHER chapters right now"
    Filter.LATER -> "Nothing kept for later right now"
    Filter.PAUSED -> "No paused comics right now"
    Filter.DROPPED -> "No dropped comics right now"
    Filter.FINISHED -> "No finished comics right now"
}

private fun Filter.fits(row: SeriesRow): Boolean = when (this) {
    Filter.ALL -> true
    Filter.NEW -> row.fresh > 0
    Filter.FINISHED -> row.isAllRead
    Filter.GATHERS, Filter.LATER, Filter.PAUSED, Filter.DROPPED -> row.aim == aim
}

private val SeriesRow.isAllRead get() = total > 0 && read == total

/** The first is how it is until somebody picks another one. */
private val SORTS = listOf(Sort.ADDED, Sort.LAST_READ, Sort.TITLE, Sort.MOST_READY)

private val Sort.label get() = when (this) {
    Sort.LAST_READ -> "Last read"
    Sort.TITLE -> "Title"
    Sort.MOST_READY -> "Most ready to read"
    Sort.ADDED -> "Last added"
}

internal fun Sort.order(): Comparator<SeriesRow> {
    val plain = HashMap<String, String>()
    fun SeriesRow.plain() = plain.getOrPut(series.title) { series.title.plain() }
    val byTitle = Comparator<SeriesRow> { a, b -> NaturalOrder.compare(a.plain(), b.plain()) }.then { a, b -> NaturalOrder.compare(a.series.title, b.series.title) }
    return when (this) {
        Sort.LAST_READ -> compareByDescending<SeriesRow> { maxOf(it.series.openedAt, it.series.addedAt) }.then(byTitle)
        Sort.TITLE -> byTitle
        Sort.MOST_READY -> compareByDescending<SeriesRow> { it.ready }.then(byTitle)
        Sort.ADDED -> compareByDescending<SeriesRow> { it.series.addedAt }.then(byTitle)
    }
}

/** "Étoile" stands with E and not after "Zorro". Only Latin letters lose their marks, because in other scripts these are letters too. */
internal fun String.plain(): String = Normalizer.normalize(this, Normalizer.Form.NFD).replace(MARKS, "").map { OTHER_LETTERS[it] ?: "$it" }.joinToString("")

private val MARKS = Regex("[\\u0300-\\u036f]+")

/** Those that don't come apart by themselves. */
private val OTHER_LETTERS = mapOf('ł' to "l", 'Ł' to "L", 'ø' to "o", 'Ø' to "O", 'ı' to "i", 'đ' to "d", 'Đ' to "D", 'ß' to "ss", 'æ' to "ae", 'Æ' to "AE", 'œ' to "oe", 'Œ' to "OE")

/** What is going on in the folders that somebody has just picked, or that nothing was in the last one. */
@Composable
private fun folderWords(library: Library): String? {
    val picked by library.picked.collectAsStateWithLifecycle()
    val looking by library.looking.collectAsStateWithLifecycle()
    val nothing by library.foundNothingIn.collectAsStateWithLifecycle()
    val now = picked.firstOrNull()?.let { if ((looking ?: 0) == 0) "Looking through “$it”" else "Looking through “$it”, ${countWords(looking ?: 0, "file")} so far" }
    val next = picked.getOrNull(1)?.let { ". “$it” is next" }.orEmpty()
    return now?.let { it + next } ?: nothing?.let { "No comics in “$it”. Yomu looks for CBZ, ZIP and folders of pictures." }
}

/** The next touch says that somebody has seen that there was nothing in the folder. */
private fun Modifier.readsThat(library: Library): Modifier = pointerInput(library) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        library.foundNothingIn.value = null
    }
}

/** How the files on this phone get on: they are looked for, then looked at, and what can't be opened stays until somebody has seen to it. Of a folder that is [lost] nothing is broken, it only has to be picked again. The button at the top does that for the one that is [above]. */
@Composable
private fun Files(graph: Graph, shelf: List<SeriesRow>, lost: List<Root>, above: Root?, modifier: Modifier, onSeries: (Long) -> Unit, onNotice: (Notice) -> Unit) {
    val picked by graph.library.picked.collectAsStateWithLifecycle()
    val missed = if (shelf.any { it.gone > 0 }) lost else emptyList()
    for (root in missed) if (root != above) key(root.uri) { LostFolder(graph, root, onNotice, modifier.padding(bottom = 16.dp)) }
    // Its own row says that already.
    if (missed.none { it.name == picked.firstOrNull() }) folderWords(graph.library)?.let { Text(it, Type.small, light.soft, modifier.padding(bottom = 16.dp)) }
    val unchecked by graph.library.unchecked.collectAsStateWithLifecycle(0)
    var all by rememberSaveable { mutableIntStateOf(0) }
    var isLong by remember { mutableStateOf(false) }
    LaunchedEffect(unchecked) { all = if (unchecked == 0) 0 else maxOf(all, unchecked) }
    // One or two are done before anybody could read it.
    LaunchedEffect(unchecked > 0) {
        isLong = false
        if (unchecked > 0) delay(1000)
        isLong = unchecked > 0
    }
    if (isLong && all > 0) Column(modifier.padding(bottom = 16.dp)) {
        Text("Checking ${countWords(all, "file")}, ${all - unchecked} done. You can read already.", Type.small, light.soft)
        val at = rememberProgress(all, (all - unchecked) / all.toFloat())
        PlaceLine({ at.value }, Modifier.padding(top = 8.dp))
    }
    fun SeriesRow.broken() = if (lost.isEmpty()) broken else broken - gone
    val broken = shelf.filter { it.broken() > 0 }
    var shows by remember { mutableStateOf(false) }
    if (broken.isNotEmpty()) Row(
        modifier.padding(bottom = 12.dp).clip(Shapes.lowCard).clickable(role = Role.Button, onClickLabel = "Show them") { if (broken.size == 1) onSeries(broken.first().series.id) else shows = true }.heightIn(min = 48.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        NeedsYouMark(Modifier.size(20.dp), null)
        Text("${countWords(broken.sumOf { it.broken() }, "file")} can’t be opened", Type.small, modifier = Modifier.weight(1f, fill = false))
        Icon(Icons.right, size = 18.dp)
    }
    Sheet(broken.takeIf { shows && it.isNotEmpty() }, onGone = { shows = false }) { some ->
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            SheetTitle("These need you")
            for (row in some) LinkRow(row.series.title, more = "${countWords(row.broken(), "file")} can’t be opened") {
                shows = false
                onSeries(row.series.id)
            }
        }
    }
}

/** Comics that came from a backup file, or with Android from another phone. Nothing of them is downloaded without this tap. */
@Composable
private fun BackRow(graph: Graph, modifier: Modifier) {
    val waiting by graph.library.waiting.collectAsStateWithLifecycle()
    val now = waiting ?: return
    // It is one of the few questions that Yomu asks by itself, and waits for its turn.
    LaunchedEffect(now.why) { if (now.why == Waiting.MOVED && graph.asks.mayAsk(io.github.abuctf.yomu.Ask.MOVED)) graph.scope.launch { graph.library.tell(Waiting.MOVED_TOLD) } }
    if (now.why == Waiting.FROM_FILE || now.why == Waiting.MOVED_TOLD) TellingRow(now.words(), modifier, "Get the next chapters", onAction = { graph.scope.launch { graph.downloads.getNext() } }) { graph.scope.launch { graph.library.tell(null) } }
}

internal fun Waiting.words(): String = when {
    why != Waiting.FROM_FILE -> "Your comics are here, their chapters aren’t yet"
    ids.size == 1 -> "1 comic is back, its chapters aren’t yet"
    else -> "${ids.size} comics are back, their chapters aren’t yet"
}

@Composable
private fun DamageRow(graph: Graph, modifier: Modifier) {
    val damage by graph.keeper.damage.collectAsStateWithLifecycle()
    damage?.let { TellingRow(it.words(), modifier) { graph.keeper.damageSeen() } }
}

/** "Yomu’s list was damaged. This is how it was on Tuesday." */
internal fun Damage.words(now: Long = System.currentTimeMillis()): String {
    val day = from?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() } ?: return "Yomu’s list was damaged, and there was no copy of it yet. A backup file can bring it back."
    val ago = ChronoUnit.DAYS.between(day, Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate())
    return "Yomu’s list was damaged. This is how it was ${if (ago < 0) "some time ago" else if (ago == 0L) "earlier today" else if (ago < 7) "on ${day.format(DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH))}" else "on ${dayWords(from, now)}"}."
}

/** Something that Yomu says by itself. It stays until somebody has seen to it. */
@Composable
internal fun TellingRow(words: String, modifier: Modifier, action: String? = null, onAction: () -> Unit = {}, onClose: (() -> Unit)?) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).border(light.outline, light.line, Shapes.lowCard).padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
        Column(Modifier.weight(1f).align(Alignment.CenterVertically).padding(top = if (action == null) 8.dp else 13.dp, bottom = if (action == null) 8.dp else 0.dp)) {
            Text(words, Type.small)
            if (action != null) Box(Modifier.heightIn(min = 48.dp).clip(Shapes.lowCard).clickable(role = Role.Button, onClick = onAction), Alignment.CenterStart) { Text(action, Type.chip) }
        }
        if (onClose != null) IconButton(Icons.close, "Don’t show this again", onClick = onClose)
    }
}

/** What stands on its cover: new chapters, or what somebody means to do with it if that isn't simply to read it. */
internal fun SeriesRow.sign(): String? = when {
    fresh > 0 -> "$fresh new"
    aim == Aim.GATHERS && gathered > 0 -> if (gathered < GATHER) "$gathered of $GATHER" else "$gathered wait"
    aim != Aim.READING -> aim.label
    else -> null
}

/** What can be read of a comic right now, without internet. If a folder [isLost], that is said above all covers, and not once more for each comic. */
internal fun SeriesRow.words(isLost: Boolean = false): String = when {
    isAllRead -> if (here == 0) "Not on this phone" else "$here on this phone"
    // It would count up by itself otherwise.
    unchecked > 0 -> countWords(total, "chapter")
    ready > 0 -> "$ready ready to read"
    flawed > 0 -> "Pages missing"
    broken > 0 && away == 0 -> if (isLost && broken == gone) countWords(total, "chapter") else "Can’t be opened"
    total > 0 -> "Not on this phone"
    else -> "No chapters"
}

/** The chapter that somebody is in, on the page where they stopped. All below is lit by it. If its folder is [away], there is nothing to read before that was picked again. */
@Composable
private fun Continue(graph: Graph, now: Now, away: Root?, isFew: Boolean, top: Dp, titleTop: MutableIntState, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit, onDownloads: () -> Unit, onNotice: (Notice) -> Unit) {
    val (series, chapter) = now.row.series to now.next.chapter
    val found = graph.library.covers.found(series, now.row.mayCrop)
    // The comic is named once: large where its picture would be, below the title of its chapter, or in place of that.
    val isNamed = found != null && found.picture == null
    val title = chapter.title ?: if (isNamed) chapter.label() else series.title
    val small = when {
        chapter.title == null && isNamed -> null
        chapter.title == null -> chapter.label()
        isNamed -> chapter.label().takeIf { it != chapter.title }
        chapter.number == null && chapter.volume == null -> series.title
        else -> "${series.title}, ${chapter.lowLabel()}"
    }.let { listOfNotNull(it, now.row.lastWords() ?: now.next.readWords()?.replaceFirstChar { it.lowercase() }).joinToString(", ").ifEmpty { null } }
    Front(found, series.title, title, small, isFew, top, titleTop, onTitle = { onSeries(series.id) }) {
        val isOn = now.next.isStarted || now.row.read > 0
        val read = @Composable { words: String? -> Button(words ?: if (isOn) "Continue" else "Read ${chapter.lowLabel()}", Modifier.wide(), Icons.play) { onRead(series.id, chapter.id) } }
        if (away != null) PickAgain(graph, away, onNotice) else if (chapter.state != State.AWAY || rememberOnline()) read(null) else GetItLater(graph, now.next, onDownloads, onNotice, read)
        now.waits?.let { Text("${it.series.title} goes on when you’re online", Type.small, light.soft, Modifier.padding(top = 8.dp), align = TextAlign.Center) }
    }
}

/** The chapter isn't here and there is no internet, so the button says what it can do instead of opening an empty page. If there is something to read after all, that is the button to [read], with other words if it needs them. */
@Composable
private fun GetItLater(graph: Graph, next: ChapterRow, onDownloads: () -> Unit, onNotice: (Notice) -> Unit, read: @Composable (String?) -> Unit) {
    val (downloads, chapter) = graph.downloads to next.chapter
    // Right after the start nobody knows yet what is here of it.
    val all = downloads.calmStatus.collectAsStateWithLifecycle().value?.all
    // So the place is as high as the button that comes, also with large text.
        ?: return Box(Modifier.alpha(0f).clearAndSetSemantics {}) { Button("Get it when I’m online", Modifier.wide(), Icons.download) {} }
    if (!downloads.needsInternet(chapter)) return read(null)
    val step = nextStep(chapter, next.isStarted, all[chapter.download]?.takeIf { it.state == yomu.engine.State.WANTED }, isOffline = true)
    when (step.does) {
        Does.READ -> read(step.words)
        Does.WAIT -> Button(step.words, Modifier.wide(), kind = ButtonKind.QUIET, onClick = onDownloads)
        Does.GET -> Button(step.words, Modifier.wide(), Icons.download) {
            graph.scope.launch {
                downloads.get(chapter.seriesId, listOf(chapter))
                graph.background.tellOf(chapter.id, true)
                onNotice(Notice("Waiting for internet with 1 chapter", "Undo") {
                    graph.background.tellOf(chapter.id, false)
                    graph.scope.launch { downloads.remove(listOf(chapter)) }
                })
            }
        }
    }
}

/** "last read 4 December", if that is two weeks ago or more. */
private fun SeriesRow.lastWords(): String? {
    val at = series.openedAt.takeIf { it > 0 && it < System.currentTimeMillis() - TimeUnit.DAYS.toMillis(14) } ?: return null
    val day = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
    return "last read ${day.format(DateTimeFormatter.ofPattern(if (day.year == LocalDate.now().year) "d MMMM" else "d MMMM yyyy", Locale.ENGLISH))}"
}

/** Nothing is left to go on with. The comic that was read last keeps the place. */
@Composable
private fun AllRead(graph: Graph, last: SeriesRow, isFew: Boolean, top: Dp, titleTop: MutableIntState, onSeries: (Long) -> Unit, onDiscover: () -> Unit) {
    val found = graph.library.covers.found(last.series, last.mayCrop)
    val title = if (last.read == 0) "No chapters yet" else if (last.total == 1) "You’ve read it all" else "You’ve read all ${last.total} chapters"
    val origin by remember(last.series.id) { graph.library.origin(last.series.id) }.collectAsStateWithLifecycle(remember(last.series.id) { graph.known.origins.value?.firstOrNull { it.seriesId == last.series.id } })
    val comes = origin?.comesWords(last.aim, rememberCanTellNews(graph))
    val small = listOfNotNull(last.series.title.takeIf { found?.picture != null }, comes).joinToString(". ").ifEmpty { null }?.let { if (comes == null) it else "$it." }
    Front(found, last.series.title, title, small, isFew, top, titleTop, onTitle = { onSeries(last.series.id) }) { Button("Find something to read", Modifier.wide(), onClick = onDiscover) }
}

/** With a single comic there is room for more of them. */
@Composable
private fun FreeRow(graph: Graph, start: Dp, end: Dp, onComic: (SeriesKey) -> Unit) {
    val free = freeComics(graph).orEmpty().filter { !it.mature && it.mayCrop && it.scene != null }.take(8)
    if (free.isNotEmpty()) Column(Modifier.outdent(start, end)) {
        Heading("Free to read in Yomu", modifier = Modifier.padding(start = start, end = end, top = 8.dp, bottom = 12.dp))
        LazyRow(contentPadding = PaddingValues(start = start, end = end), horizontalArrangement = Arrangement.spacedBy(gap())) { items(free, key = { "${it.key}" }) { FreeCard(graph, it) { onComic(it.key) } } }
    }
}

/**
 * The picture at the top of the library, that melts into the page, and on it the [title] with one [small] line and the [rest]. All of
 * it stands at the lower end of the picture, which gets higher if larger text needs that. [titleTop] is told where the title begins.
 *
 * On a phone on its side the picture would only be a strip of its ornaments, with the button below the edge of the screen. So there it stands
 * beside the words. Half of a split screen can be as low as that and has no room for both.
 */
@Composable
private fun Front(found: Found?, name: String, title: String, small: String?, isFew: Boolean, top: Dp, titleTop: MutableIntState, onTitle: (() -> Unit)?, rest: @Composable ColumnScope.() -> Unit) {
    val screen = LocalWindowInfo.current.containerDpSize
    val beside = screen.width >= 600.dp && screen.width > screen.height && screen.height < 600.dp
    val more = ((screen.width - 360.dp) / 240.dp).coerceIn(0f, 1f)
    val high = if (isFew) pictureHeight(440.dp, low = 372.dp, lying = 240.dp) else pictureHeight(356.dp, low = 300.dp, lying = 240.dp)
    val fade = if (isFew) 207.dp + 113.dp * more else 160.dp + 87.dp * more
    val first = if (beside || isLying()) 46 else if (screen.width < 340.dp) 40 else if (screen.width >= 600.dp) 72 else if (isFew) 60 else 46
    var titleHeight by remember { mutableIntStateOf(0) }
    var solid by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    // What matters in it stands above the words. On a small phone it is looked for a little higher up in a tall one, or a face would be behind the three buttons.
    val isWide = found?.picture?.isWide == true
    val isLow = isLow()
    val seen = remember(beside, isWide, isLow, fade, top, density) {
        if (beside) Alignment.TopCenter else LookAt(y = if (isLow && !isWide) 0.33f else 0.38f).over { space ->
            with(density) {
                val high = if (isWide) space + solid else space
                val usual = minOf(0.4f * high, high - solid - 0.87f * fadeOf(high, solid.toFloat(), fade, titleHeight, isLow))
                // In a low picture that would be behind the three buttons at the top. Then it is in the middle between them and the title.
                maxOf(usual, ((top + 64.dp).toPx() + high - solid - titleHeight) / 2)
            }
        }
    }
    Layout({
        Box(propagateMinConstraints = true) {
            // A wide screen would leave only a strip of it, so there it ends before the edges.
            if (found?.picture != null) Image(
                found.picture, null, if (beside) Modifier.melts(0f, 72.dp) { 0f to 72.dp.toPx() } else Modifier.melts(0f, if (screen.width >= 840.dp) 80.dp else 0.dp) { solid.toFloat() to fadeOf(size.height, solid.toFloat(), fade, titleHeight, isLow) }.shaded().shorter { if (isWide) solid.toFloat() else 0f },
                alignment = seen, contentScale = ContentScale.Crop,
            )
        }
        Column(
            Modifier.clip(Shapes.card).then(if (onTitle == null) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = "Show its chapters", onClick = onTitle)).fillMaxWidth().padding(horizontal = EDGE),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BigText(title, Modifier.layout { text, limits -> text.measure(limits).let { titleHeight = it.height; layout(it.width, it.height) { it.place(0, 0) } } }, TITLES.filter { it <= first }, line = 0.915f)
            if (small != null) Text(small, Type.small, light.soft, Modifier.padding(top = 1.dp), lines = 2, align = TextAlign.Center)
        }
        Column(Modifier.fillMaxWidth().padding(start = EDGE, end = EDGE, top = 15.dp), horizontalAlignment = Alignment.CenterHorizontally, content = rest)
        // Beside the three buttons.
        Box(Modifier.padding(start = EDGE, end = if (beside) 0.dp else EDGE + 172.dp), propagateMinConstraints = true) { if (found != null && found.picture == null) FittedText(name, Modifier.clearAndSetSemantics {}, NAMES, light.lamp) }
    }, Modifier.fillMaxWidth()) { (behind, words, below, alone), limits ->
        val side = if (beside) 240.dp.roundToPx() else 0
        val loose = limits.copy(minWidth = 0, minHeight = 0, maxWidth = (limits.maxWidth - side).coerceAtLeast(0))
        val text = words.measure(loose)
        val rest = below.measure(loose)
        // Below the three buttons at the top.
        val lowest = (top + 64.dp).roundToPx()
        if (beside) {
            val total = maxOf((top + 240.dp).roundToPx(), lowest + text.height + rest.height + 8.dp.roundToPx())
            val at = maxOf(lowest, (total - text.height - rest.height) / 2)
            titleTop.intValue = at
            val picture = behind.measure(Constraints.fixed(side, total))
            val large = alone.measure(Constraints.fixed(side, total - lowest))
            return@Layout layout(limits.maxWidth, total) {
                picture.placeRelative(0, 0)
                large.placeRelative(0, lowest)
                text.placeRelative(side, at)
                rest.placeRelative(side, at + text.height)
            }
        }
        solid = text.height - titleHeight + rest.height + 13.dp.roundToPx()
        // One line of small text is what the picture has room for. With large text it needs more of it itself.
        val extra = maxOf(solid - 105.dp.roundToPx(), (48.dp * (fontScale - 1).coerceIn(0f, 0.5f)).roundToPx())
        val total = maxOf(high.roundToPx() + extra, lowest + text.height + rest.height)
        val at = total - rest.height - text.height
        titleTop.intValue = at
        val wide = if (screen.width >= 840.dp) minOf(limits.maxWidth, 840.dp.roundToPx()) else limits.maxWidth
        val picture = behind.measure(Constraints.fixed(wide, total))
        val nameTop = (top + 8.dp).roundToPx()
        val nameHigh = at - 8.dp.roundToPx() - nameTop
        val large = if (nameHigh >= 24.dp.roundToPx()) alone.measure(Constraints.fixed(limits.maxWidth, nameHigh)) else null
        layout(limits.maxWidth, total) {
            picture.place((limits.maxWidth - wide) / 2, 0)
            large?.place(0, nameTop)
            text.place(0, at)
            rest.place(0, at + text.height)
        }
    }
}

/** The sizes for the title of a chapter. */
private val TITLES = listOf(72, 60, 56, 46, 40, 36, 30)

@Composable
private fun SeriesCell(graph: Graph, row: SeriesRow, next: ChapterRow?, isLarge: Boolean, isLost: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val covers = graph.library.covers
    val picture = covers.picture(covers.cover(row.series.id), row.series.cover)
    val spoken = listOfNotNull(row.series.title, next?.chapter?.lowLabel() ?: "all read".takeIf { row.isAllRead }, row.words(isLost).ifEmpty { null }, row.sign()?.let { if (row.fresh > 0 || row.gathered == 0) it else if (row.gathered < GATHER) "$it new chapters are out" else "${row.gathered} new chapters wait for Wi-Fi" }).joinToString(", ")
    val touches = remember { MutableInteractionSource() }
    Column(modifier.clickable(touches, null, role = Role.Button, onClick = onClick).semantics { contentDescription = spoken }, Arrangement.spacedBy(8.dp)) {
        // Only what is new is as bright as that.
        val new = @Composable { place: Modifier ->
            val isNew = row.fresh > 0
            row.sign()?.let { Box(place.heightIn(min = 26.dp).background(if (isNew) light.text else light.solid, Shapes.round).border(1.dp, Color.Black.copy(alpha = 0.12f), Shapes.round).padding(horizontal = 10.dp, vertical = 3.dp)) { Text(it, Type.chip, if (isNew) light.onWhite else light.text, lines = 1) } }
        }
        Box(Modifier.fillMaxWidth().aspectRatio(2 / 3f).grows(row.series.title, if (row.mayCrop || picture == null) 12.dp else 0.dp, cover = true, comic = row.series.light)) {
            // One that may not be changed stands whole and alone.
            if (!row.mayCrop && picture != null) (picture.width / picture.height.toFloat()).let { shape ->
                Image(picture, null, Modifier.align(Alignment.BottomStart).aspectRatio(shape, matchHeightConstraintsFirst = shape < 2 / 3f).indication(touches, press(On.WHOLE, RectangleShape)).growsAlong().whole(picture))
            } else Cover(picture, row.series.title, Modifier.fillMaxSize().indication(touches, press(On.PICTURE, Shapes.cover)).then(if (picture == null) Modifier else Modifier.growsAlong()))
            if (row.mayCrop) new(Modifier.padding(6.dp))
        }
        if (!row.mayCrop) new(Modifier)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(row.series.title, if (isLarge) Type.name else Type.nameSmall, lines = 3, isName = true)
            val style = if (isLarge) Type.small else Type.tiny
            (next?.chapter?.label() ?: "All read".takeIf { row.isAllRead })?.let { Text(it, style, light.soft, lines = 2) }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (row.ready == 0 && row.unchecked == 0 && row.flawed + row.broken - (if (isLost) row.gone else 0) > 0) NeedsYouMark(Modifier.size(16.dp), null)
                Text(row.words(isLost), style, light.soft, lines = 2)
            }
        }
    }
}

/** Before the first comic is in it: something to look at, and the ways to begin. */
@Composable
private fun EmptyLibrary(graph: Graph, safe: PaddingValues, onDiscover: () -> Unit, onAdd: () -> Unit, onHistory: () -> Unit, onSettings: () -> Unit, onNotice: (Notice) -> Unit) {
    val waits = graph.known.placesWait.collectAsStateWithLifecycle().value ?: return Box(Modifier.fillMaxSize().page())
    LitBy(ComicLight.PEPPER_AND_CARROT)
    val backup = rememberBackup(graph, onNotice)
    val damage by graph.keeper.damage.collectAsStateWithLifecycle()
    val screen = LocalWindowInfo.current.containerDpSize
    val resources = LocalResources.current
    val picture by produceState<ImageBitmap?>(null, resources) { value = withContext(Dispatchers.IO) { BitmapFactory.decodeResource(resources, R.drawable.library_empty)?.asImageBitmap() } }
    val side = LocalLayoutDirection.current
    val top = safe.calculateTopPadding()
    // The buttons below it are in sight, wherever that is possible.
    val high = minOf(pictureHeight(520.dp, low = 400.dp, lying = 240.dp), maxOf(screen.height - 280.dp, 240.dp))
    val scroll = rememberScrollState()
    var titleHeight by remember { mutableIntStateOf(0) }
    var small by remember { mutableIntStateOf(0) }
    val folder = folderWords(graph.library)
    // Its comics come a moment after the folder was looked through. Until then nobody reads that nothing is here.
    var last by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(folder) { if (folder != null) last = folder else if (graph.library.isEmpty()) last = null }
    Box(Modifier.fillMaxSize().page().semantics { paneTitle = "Library" }.readsThat(graph.library)) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = 16.dp + safe.calculateBottomPadding()), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().heightIn(min = high), Alignment.BottomCenter) {
                Box(Modifier.matchParentSize(), Alignment.TopCenter) {
                    val solid = with(LocalDensity.current) { small.toDp() } + 40.dp
                    Melting(picture, high, Modifier.widthIn(max = 840.dp).fillMaxHeight(), solid, fade = 240.dp, sides = if (screen.width >= 840.dp) 80.dp else 0.dp, focus = LookAt(0.5f, 0.4f)) { titleHeight }
                }
                Column(Modifier.padding(start = EDGE, end = EDGE, top = top + 64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    BigText("Nothing here yet", Modifier.widthIn(max = 240.dp).onSizeChanged { titleHeight = it.height }, TITLES.filter { it <= if (isLying()) 46 else 60 }, line = 0.9f)
                    Text(folder ?: last ?: damage?.words() ?: if (waits) "Your places are back. Add your own comics, and they go on where you stopped." else "Whatever you read or download stays here.", color = light.soft, modifier = Modifier.padding(top = 12.dp).widthIn(max = 400.dp).onSizeChanged { small = it.height }, align = TextAlign.Center)
                }
            }
            Column(Modifier.padding(start = EDGE, end = EDGE, top = 20.dp), Arrangement.spacedBy(8.dp)) {
                val find = @Composable { kind: ButtonKind -> Button("Find something to read", Modifier.wide(), kind = kind, onClick = onDiscover) }
                // The words ask for it if somebody's places wait for their files.
                if (!waits) find(ButtonKind.MAIN)
                Button("Add your own comics", Modifier.wide(), kind = if (waits) ButtonKind.MAIN else ButtonKind.QUIET, onClick = onAdd)
                if (waits) find(ButtonKind.QUIET)
            }
            Box(Modifier.padding(top = 4.dp).heightIn(min = 48.dp).clip(Shapes.round).clickable(role = Role.Button, onClick = backup.bringBack).padding(horizontal = 20.dp), Alignment.Center) { Text("Bring back a backup file", Type.chip) }
        }
        Row(Modifier.align(Alignment.TopEnd).padding(top = top + 8.dp, end = edge() + safe.calculateEndPadding(side)), Arrangement.spacedBy(8.dp)) {
            // The history outlives its comics.
            RoundButton(Icons.history, "History", onPicture = true, onClick = onHistory)
            RoundButton(Icons.gear, "Settings", onPicture = true, onClick = onSettings)
        }
    }
}

/** Lets a row reach the edges of the screen from inside something that keeps so much away from them. */
private fun Modifier.outdent(start: Dp, end: Dp): Modifier = layout { measurable, constraints ->
    val wide = constraints.maxWidth + (start + end).roundToPx()
    val placeable = measurable.measure(constraints.copy(minWidth = wide, maxWidth = wide))
    layout(constraints.maxWidth, placeable.height) { placeable.placeRelative(-start.roundToPx(), 0) }
}
