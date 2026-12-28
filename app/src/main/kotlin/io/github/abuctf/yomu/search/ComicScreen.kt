package io.github.abuctf.yomu.search

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.downloads.Offer
import io.github.abuctf.yomu.downloads.Wish
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.downloads.rows
import io.github.abuctf.yomu.downloads.sourceWords
import io.github.abuctf.yomu.library.About
import io.github.abuctf.yomu.library.Art
import io.github.abuctf.yomu.library.Cards
import io.github.abuctf.yomu.library.ChapterCard
import io.github.abuctf.yomu.library.ComicButtons
import io.github.abuctf.yomu.library.ComicPage
import io.github.abuctf.yomu.library.Does
import io.github.abuctf.yomu.library.Foot
import io.github.abuctf.yomu.library.Handful
import io.github.abuctf.yomu.library.Leads
import io.github.abuctf.yomu.library.Loaded
import io.github.abuctf.yomu.library.More
import io.github.abuctf.yomu.library.NewMorePage
import io.github.abuctf.yomu.library.NextStep
import io.github.abuctf.yomu.library.OpenSheets
import io.github.abuctf.yomu.library.PagePlace
import io.github.abuctf.yomu.library.PickedBar
import io.github.abuctf.yomu.library.PickedButtons
import io.github.abuctf.yomu.library.SeriesScreen
import io.github.abuctf.yomu.library.Usual
import io.github.abuctf.yomu.library.keepForLater
import io.github.abuctf.yomu.library.keepForLists
import io.github.abuctf.yomu.library.nextStep
import io.github.abuctf.yomu.library.rememberPagePlace
import io.github.abuctf.yomu.library.turned
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.look.LitBy
import io.github.abuctf.yomu.look.LookAt
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Wait
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.look.waitWords
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import yomu.source.PageRef
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.source.SourceException
import yomu.sources.shelf.Picture
import yomu.sources.shelf.ShelfItem

/** Most licenses ask to say what was changed. One that allows no changes still allows a smaller copy. */
internal fun ShelfItem.changeWords() = if (mayCrop && (cover ?: scene) != null) "Pictures made smaller, cover cut to shape." else "Pictures made smaller."

/** What the list of Yomu has to show of a comic. */
@Composable
internal fun shelfArt(graph: Graph, item: ShelfItem, pictures: SourcePictures = graph.shelfPictures): Art = when {
    !item.mayCrop && item.cover != null -> (item.scene ?: item.cover)?.page.let { page -> Art(Art.Kind.WHOLE, pictures.atOnce(page), page?.width?.let { w -> page.height?.let { h -> w / h.toFloat() } }) }
    item.mayCrop && item.scene != null -> Art(Art.Kind.SCENE, pictures.atOnce(item.scene?.page), focus = item.scene?.run { LookAt(focusX, focusY) } ?: LookAt())
    item.cover != null -> Art(Art.Kind.COVER, pictures.atOnce(item.cover?.page))
    else -> Art(Art.Kind.NONE)
}

/** The large one, and until that is there the small one from the card that somebody came from. */
@Composable
private fun SourcePictures.atOnce(page: PageRef?): ImageBitmap? = picture(page, wide = true) ?: page?.let { inMemory(it) }

/** The light of a comic from the list, or null for as long as it takes to look at its cover. */
@Composable
internal fun shelfLight(graph: Graph, item: ShelfItem, pictures: SourcePictures = graph.shelfPictures): ComicLight? {
    val title = item.series.card.title
    val cover = (item.scene ?: item.cover)?.page
    val made = item.light?.takeIf { it.rule == ComicLight.RULE }?.run { ComicLight(page, pageStrength, lamp, lampStrength) }
    // A newer list can have a rule that this version doesn't know yet.
    val light by produceState(ComicLight.picked(title) ?: made ?: cover?.let(pictures::knownLight), item.key) { if (value == null) value = cover?.let { pictures.light(it) } ?: ComicLight.of(title) }
    return light
}

/** One of the comics that Yomu knows from the start. It is the same page before and after it is in the library, and only looking at it doesn't put it there. */
@Composable
fun ComicScreen(graph: Graph, key: SeriesKey, onRead: (Long, Long) -> Unit, onSeries: (Long) -> Unit, onServer: (String?) -> Unit, onStorage: () -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit, sheets: OpenSheets, onDownloads: () -> Unit, onGenre: (String) -> Unit = {}, onComic: (SeriesKey) -> Unit = {}) {
    val items = freeComics(graph)
    val item = items?.firstOrNull { it.key == key }
    val origins by remember { graph.downloads.origins }.collectAsStateWithLifecycle(remember { graph.known.origins.value })
    val found = origins?.firstOrNull { it.source == key.source && it.series == key.series }
    // Its own page has its chapters in its first frame, or the list would be empty for a moment.
    var complete by remember { mutableStateOf(found?.seriesId) }
    var wasNew by remember { mutableStateOf(false) }
    if (origins != null && found == null) SideEffect { wasNew = true }
    LaunchedEffect(found?.seriesId) {
        found?.seriesId?.let { id ->
            sheets.of(id).run { if (loaded == null) loaded = withContext(Dispatchers.Default) { Loaded(graph.library.chapters(id).first()) } }
            // With what comes next in it. The two are asked for one after the other.
            withTimeoutOrNull(500) { graph.known.library.first { all -> all?.first?.firstOrNull { it.series.id == id }?.let { it.read >= it.total || id in all.second } == true } }
        }
        complete = found?.seriesId
    }
    val mine = found?.takeIf { !wasNew || it.seriesId == complete }
    // The same place in the list, whatever becomes of the comic meanwhile.
    val place = rememberPagePlace(key.toString())
    // In the library it has a page of its own, and there its lists are open then. Whoever has gone somewhere else meanwhile doesn't find them open later on.
    val scope = rememberCoroutineScope()
    val onLists = { id: Long -> scope.launch { sheets.of(id).ask = More.LISTS }; Unit }
    if (mine != null) SeriesScreen(graph, mine.seriesId, onRead = { onRead(mine.seriesId, it) }, onStorage, onServer, onBack, onGone = {}, onNotice, sheets.of(mine.seriesId), place, onDownloads, onGenre, onComic)
    else if (item != null && origins != null) NewComic(graph, item, place, onLists, onRead, onSeries, onServer, onStorage, onBack, onNotice, onGenre, onComic)
    else if (items != null && origins != null) LiveComic(graph, key, place, onLists, onRead, onSeries, onServer, onStorage, onBack, onNotice, onGenre, onComic)
    else Box(Modifier.fillMaxSize().page())
    // It leaves while the comic is already in the library, so it belongs to neither of the two.
    ChosenSheet(graph, onSeries, onServer, onStorage, onNotice, of = key)
}

/** What came of asking the source for the chapters. */
private class Asked(val offer: Offer?, val trouble: String?)

/** In place of the chapters, for as long as they aren't known. Read aloud as it changes. */
@Composable
private fun InPlace(words: String, button: String?, onClick: () -> Unit) = Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp), Arrangement.spacedBy(20.dp), Alignment.CenterHorizontally) {
    Text(words, color = light.soft, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, align = TextAlign.Center)
    if (button != null) Button(button, kind = ButtonKind.QUIET, side = 32.dp, onClick = onClick)
}

/** One that isn't in Yomu's own list: its page is made from what its source says about it. */
@Composable
private fun LiveComic(graph: Graph, key: SeriesKey, place: PagePlace, onLists: (Long) -> Unit, onRead: (Long, Long) -> Unit, onSeries: (Long) -> Unit, onServer: (String?) -> Unit, onStorage: () -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit, onGenre: (String) -> Unit, onComic: (SeriesKey) -> Unit) {
    var tries by remember { mutableIntStateOf(0) }
    val since = remember(tries) { SystemClock.elapsedRealtime() }
    val name = graph.downloads.sources[key.source]?.name ?: "Its site"
    val asked by produceState<Asked?>(null, key, tries) {
        value = null
        value = try {
            Asked(graph.downloads.look(SeriesCard(key, "")), null)
        } catch (e: SourceException) {
            Asked(null, e.sourceWords())
        } catch (_: IOException) {
            Asked(null, "$name didn’t answer")
        }
    }
    val offer = asked?.offer
    if (offer != null) {
        val item = remember(offer) { liveItem(offer) }
        NewComic(graph, item, place, onLists, onRead, onSeries, onServer, onStorage, onBack, onNotice, onGenre, onComic, initial = asked, live = true)
    } else {
        Column(Modifier.fillMaxSize().page().padding(safeArea())) {
            TopBar(name, onBack) {}
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                val trouble = asked?.trouble
                if (trouble != null) InPlace("$trouble.", "Try again") { tries++ }
                else when (val wait = waitWords(since)) {
                    Wait.QUIET -> {}
                    Wait.ASKING -> InPlace("Asking $name for the comic", null) {}
                    else -> InPlace("$name is slow to answer.", "Try again".takeIf { wait == Wait.LONG }) { tries++ }
                }
            }
        }
    }
}

/** What a source says about one of its comics, in the shape that the page of a comic uses. */
private fun liveItem(offer: Offer): ShelfItem = ShelfItem(
    series = offer.series,
    line = offer.series.description,
    genres = offer.series.genres,
    cover = offer.series.card.cover?.let(::Picture),
    chapterBytes = offer.list.chapters.mapNotNull { it.bytes }.takeIf { it.isNotEmpty() }?.let { all -> all.sum() / all.size },
    id = "",
)

@Composable
private fun NewComic(graph: Graph, item: ShelfItem, place: PagePlace, onLists: (Long) -> Unit, onRead: (Long, Long) -> Unit, onSeries: (Long) -> Unit, onServer: (String?) -> Unit, onStorage: () -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit, onGenre: (String) -> Unit, onComic: (SeriesKey) -> Unit, initial: Asked? = null, live: Boolean = false) {
    val series = item.series
    val pictures = if (live) graph.pictures else graph.shelfPictures
    LitBy(shelfLight(graph, item, pictures))
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    var tries by remember { mutableIntStateOf(0) }
    val since = remember(tries) { SystemClock.elapsedRealtime() }
    val name = graph.downloads.sources[item.key.source]?.name ?: "Its site"
    val asked by produceState<Asked?>(initial.takeIf { tries == 0 }, item.key, tries) {
        if (tries == 0 && initial != null) return@produceState
        value = null
        value = try {
            Asked(graph.downloads.look(series.card), null)
        } catch (e: SourceException) {
            Asked(null, e.sourceWords())
        } catch (_: IOException) {
            // Before that, the sources may not have been there yet.
            Asked(null, "${graph.downloads.sources[item.key.source]?.name ?: "Its site"} didn’t answer")
        }
    }
    val offer = asked?.offer
    val around = aroundOf(graph, item.key, series.card.title, item.genres, item.mature)
    var asksSimilar by remember { mutableStateOf(false) }
    val rows = remember(offer) { offer?.rows().orEmpty() }
    val at = offer?.place?.coerceIn(0, (rows.size - 1).coerceAtLeast(0)) ?: 0
    var isStarting by remember { mutableStateOf(false) }
    var asksMore by rememberSaveable { mutableStateOf(false) }
    var picked by remember { mutableStateOf<Set<Long>?>(null) }
    val isLocal = graph.downloads.sources[item.key.source]?.limits?.local == true
    val isOffline = remember { graph.downloads.isOffline }.collectAsStateWithLifecycle(false).value

    /** Somebody wants to read, and the chapters aren't known yet. It opens as soon as they are, unless they have changed their mind. */
    var isWanted by rememberSaveable { mutableStateOf(false) }

    /** Somebody wants to read, and hasn't tapped on anything else since. */
    var opens by remember { mutableStateOf(false) }

    /** What was tapped last counts. Whoever goes on to something else doesn't want the reader to open over it. */
    fun callOff() {
        isWanted = false
        opens = false
    }

    /** Puts the comic into the library with this one chapter, and nothing else comes by itself. */
    fun read(row: ChapterRow) {
        val from = offer ?: return
        val wanted = row.chapter.download
        if (isStarting) return
        isStarting = true
        opens = true
        graph.finder.drop()
        graph.scope.launch {
            try {
                val begun = graph.downloads.beginToRead(from, wanted)
                // One that is here already wasn't begun, but it can be read all the same.
                val chapter = begun.chapters.firstOrNull() ?: graph.library.chapters(begun.series).first().firstOrNull { it.chapter.key == row.chapter.key }?.chapter
                if (chapter != null) withContext(Dispatchers.Main) { if (opens) onRead(begun.series, chapter.id) }
            } finally {
                isStarting = false
            }
        }
    }

    val count = if (rows.isNotEmpty()) rows.size else series.card.chapterCount
    val newest = around.newest(offer?.list?.chapters?.mapNotNull { it.published }?.maxOrNull(), series.finished)
    val facts = when {
        count == null -> when (series.finished) { true -> "Finished."; false -> "New chapters now and then."; null -> "" }
        series.finished == true -> "${countWords(count, "chapter")}, finished."
        // The table below says that it may have stopped.
        newest.size > 1 -> "${countWords(count, "chapter")}."
        else -> "${countWords(count, "chapter")}. New ones now and then."
    }
    val usual = remember(rows) { Usual(item.chapterBytes ?: 0, 0) }
    val next = rows.getOrNull(at)
    LaunchedEffect(asked) {
        if (asked == null || !isWanted) return@LaunchedEffect
        isWanted = false
        if (next != null) read(next)
    }
    val scope = rememberCoroutineScope()
    val browser = LocalUriHandler.current
    val some = remember(rows, picked) { picked?.let { Handful(rows, it, usual) { false } } }
    BackHandler(some != null) { picked = null }
    fun get(some: List<ChapterRow>, tells: Boolean = false) = offer?.let { from -> begin(graph, Wish(some.mapNotNullTo(HashSet()) { it.chapter.download }, null, onMobile = false), isLocal, onNotice, tells = tells) { graph.downloads.begin(from, it.picked, null) } }
    ComicPage(
        shelfArt(graph, item, pictures), About(series.card.title, series.authors.joinToString(", "), facts, series.rights.licenseUrl, series.description ?: item.line, around.isMature, artist = series.artist, publisher = series.publisher, status = series.status, genres = around.genres, otherTitles = series.card.otherTitles, open = around.open, newest = newest), rows, place, read = at, prefs.newestFirst,
        onSort = { graph.settings.change { it.copy(newestFirst = !it.newestFirst) } }.takeIf { rows.size > 1 }, near = next, onBack,
        onMore = {
            callOff()
            asksMore = true
        },
        chooser = if (some == null) null else { { PickedBar(some, onFill = { picked = some.rows.mapTo(HashSet()) { it.chapter.id } + some.gap.map { it.chapter.id } }, onClose = { picked = null }) } },
        below = if (some == null || some.away.isEmpty()) null else { bottom ->
            PickedButtons(some, bottom, onGet = {
                picked = null
                get(some.away)
            })
        },
        empty = if (offer != null) null else { {
            val trouble = asked?.trouble
            if (trouble != null) InPlace("$trouble.", "Try again") { tries++ }
            else when (val wait = waitWords(since)) {
                Wait.QUIET -> {}
                Wait.ASKING -> InPlace("Asking $name for the chapters", null) {}
                else -> InPlace("$name is slow to answer.", "Try again".takeIf { wait == Wait.LONG }) { tries++ }
            }
        } },
        foot = if (asked == null) null else { {
            Column {
                SimilarRow(graph, around.similar) {
                    callOff()
                    onComic(it)
                }
                Foot(series.rights.credit, series.webUrl, item)
            }
        } },
        leads = Leads({ genre ->
            callOff()
            onGenre(genre)
        }, if (around.hasSimilar) ({
            callOff()
            asksSimilar = true
        }) else null),
        buttons = {
            ComicButtons(
                next?.let { nextStep(it.chapter, isStarted = false, isOffline = isOffline && graph.downloads.needsInternet(it.chapter)) } ?: if (isWanted) NextStep(Does.WAIT, "Getting chapter 1", "Getting it") else NextStep(Does.READ, "Read chapter 1", "Read"),
                onDo = { does ->
                    if (next != null) if (does == Does.GET) get(listOf(next), tells = true) else read(next)
                    else {
                        // A second tap calls it off.
                        isWanted = !isWanted
                        if (isWanted) graph.finder.drop()
                        if (isWanted && asked != null) tries++
                    }
                },
                onDownload = {
                    callOff()
                    graph.finder.choose(series.card, listOf(series.card), offer)
                },
                atOnce = next == null,
            )
        },
    ) { row, modifier ->
        ChapterCard(
            row, Cards.of(rows), modifier, usual = usual, picked = picked?.contains(row.chapter.id), onGet = { get(listOf(row)) },
            onHold = {
                picked = picked.orEmpty() + row.chapter.id
                scope.launch { place.keepInSight(row) }
            },
            does = "Read",
            acts = { listOf("Download this chapter" to { get(listOf(row)); Unit }, "Choose this chapter" to { picked = picked.orEmpty() + row.chapter.id }) },
        ) { picked?.let { picked = it.turned(row) } ?: read(row) }
    }
    SimilarSheet(graph, around.similar, asksSimilar, onOpen = {
        asksSimilar = false
        onComic(it)
    }) { asksSimilar = false }
    Sheet(Unit.takeIf { asksMore }, onGone = { asksMore = false }) { NewMorePage(
        series.card.title, isThere = offer?.home != null,
        onChoose = {
            asksMore = false
            picked = emptySet()
            scope.launch { place.showChapters() }
        },
        onLater = offer?.let {
            {
                asksMore = false
                keepForLater(graph, it, onNotice)
            }
        },
        onList = offer?.let {
            {
                asksMore = false
                keepForLists(graph, it, onNotice, onLists)
            }
        },
        onSite = series.webUrl?.let { { browser.show(it) } }, onLicense = series.rights.licenseUrl?.let { { browser.show(it) } },
    ) }
}
