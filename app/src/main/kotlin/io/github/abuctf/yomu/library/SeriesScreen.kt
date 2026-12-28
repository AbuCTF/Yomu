package io.github.abuctf.yomu.library

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.Removed
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.downloads.Going
import io.github.abuctf.yomu.downloads.Help
import io.github.abuctf.yomu.downloads.HowPage
import io.github.abuctf.yomu.downloads.HowState
import io.github.abuctf.yomu.downloads.Plan
import io.github.abuctf.yomu.downloads.Reach
import io.github.abuctf.yomu.downloads.Removal
import io.github.abuctf.yomu.downloads.RemovePage
import io.github.abuctf.yomu.downloads.Wish
import io.github.abuctf.yomu.downloads.asksWhich
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.downloads.elsewhereWords
import io.github.abuctf.yomu.downloads.needsYou
import io.github.abuctf.yomu.downloads.pageElsewhere
import io.github.abuctf.yomu.downloads.rememberAskForNotes
import io.github.abuctf.yomu.downloads.rememberCanTellNews
import io.github.abuctf.yomu.downloads.rememberMayAskForNotes
import io.github.abuctf.yomu.downloads.removeWithUndo
import io.github.abuctf.yomu.downloads.sourceWords
import io.github.abuctf.yomu.downloads.timeWords
import io.github.abuctf.yomu.downloads.trouble
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LitBy
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.Wait
import io.github.abuctf.yomu.look.even
import io.github.abuctf.yomu.look.held
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.textRoom
import io.github.abuctf.yomu.search.SimilarRow
import io.github.abuctf.yomu.search.SimilarSheet
import io.github.abuctf.yomu.search.aroundOf
import io.github.abuctf.yomu.search.begin
import io.github.abuctf.yomu.search.changeWords
import io.github.abuctf.yomu.search.freeComics
import io.github.abuctf.yomu.search.openOfficial
import io.github.abuctf.yomu.search.roomNow
import io.github.abuctf.yomu.search.shelfArt
import io.github.abuctf.yomu.search.shelfLight
import io.github.abuctf.yomu.search.show
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yomu.engine.Status
import yomu.engine.Why
import yomu.source.ChapterKey
import yomu.source.SeriesKey
import yomu.source.SourceException
import yomu.sources.shelf.ShelfItem

/** The chapters of a comic, and what the downloader calls them, by their id. Reading hundreds of these names takes a while, so it is done once and not for each page that arrives. */
internal class Loaded(val rows: List<ChapterRow>) {
    val keys: Map<Long, ChapterKey> = HashMap<Long, ChapterKey>().apply { for (row in rows) row.chapter.download?.let { put(row.chapter.id, it) } }
}

/** Where a comic comes from, once that is known. */
private class From(val origin: Origin?)

/** What the library knows of a comic before anybody opens it. With that its page is complete in its first frame, and only the list of its chapters follows. */
internal class Seed(val row: SeriesRow, val next: ChapterRow?, val origin: Origin?) {
    val isStarted get() = row.read > 0 || next?.isStarted == true

    /** The same as [factWords] as far as that goes, and always as many sentences, so that nothing below them moves. */
    fun facts(from: String?): String {
        val count = listOfNotNull(countWords(row.total, "chapter"), "finished".takeIf { origin?.finished == true }, from?.let { "from $it" }).joinToString(", ")
        return when {
            origin == null -> "$count."
            row.ready < 2 -> if (origin.finished == true || from != null) "$count." else "$count. New ones now and then."
            row.ready == row.total -> "$count. All are ready to read."
            else -> "$count. ${row.ready} of them are ready to read."
        }
    }

    companion object {
        fun of(graph: Graph, id: Long): Seed? {
            val (rows, nexts) = graph.known.library.value ?: return null
            val origins = graph.known.origins.value ?: return null
            return rows.firstOrNull { it.series.id == id }?.let { row -> Seed(row, nexts[id], origins.firstOrNull { it.seriesId == id }) }
        }
    }
}

/** A list from the last visit, with what the library knows by now. Whatever was read since then is marked, if it is clear which chapters that must be. */
internal fun List<ChapterRow>.asOf(seed: Seed): List<ChapterRow> {
    val at = if (seed.next == null) size else indexOfFirst { it.chapter.id == seed.next.chapter.id }
    val some = take(at.coerceAtLeast(0)).count { !it.isRead }
    return if (some == 0 || count { it.isRead } + some != seed.row.read) this else mapIndexed { i, row -> if (i < at) row.copy(finished = true) else row }
}

/** The chapters before the first one that somebody has read, if none of them was ever opened and they are more than a slip. They were read somewhere else, most likely. */
internal fun List<ChapterRow>.readElsewhere(): List<ChapterRow>? = indexOfFirst { it.isRead }.takeIf { it >= 3 }?.let(::take)?.takeIf { some -> some.none { it.isStarted } }

/** "Chapters 1 to 186 aren’t marked as read", or only how many if they aren't counted through. */
internal fun elsewhereWords(some: List<ChapterRow>, all: List<ChapterRow>): String =
    "${rangeWords(some.map { it.chapter }, all)?.let { "Chapters $it" } ?: "${some.size} earlier chapters"} aren’t marked as read"

/** A comic that is in the library. */
@Composable
fun SeriesScreen(graph: Graph, id: Long, onRead: (Long) -> Unit, onStorage: () -> Unit, onServer: (String?) -> Unit, onBack: () -> Unit, onGone: () -> Unit, onNotice: (Notice) -> Unit, sheet: OpenSheet, place: PagePlace = rememberPagePlace(id), onDownloads: () -> Unit = {}, onGenre: (String) -> Unit = {}, onComic: (SeriesKey) -> Unit = {}) {
    val library = graph.library
    val context = LocalContext.current
    val seed = remember(id) { Seed.of(graph, id) }
    val series by remember(id) { library.series(id) }.collectAsStateWithLifecycle(seed?.row?.series)
    // Its files can be moved into another series while it is open here, or while a chapter of it is being read.
    LaunchedEffect(id) {
        library.series(id).first { it == null }
        onGone()
    }
    // Who comes back from a chapter finds the list where it was. So it begins with what it was then, until the library has said what is so now.
    // At the top it can begin without its list, and does that if the chapter to go on with has only come since then.
    val wasAtTop = remember(place) { place.isAtTop }
    val before = remember(id) { sheet.loaded?.takeIf { !wasAtTop || seed?.next == null || it.rows.any { row -> row.chapter.id == seed.next.chapter.id } } }
    var isNew by remember(id) { mutableStateOf(false) }
    val loaded by produceState(before, id) {
        library.chapters(id).map(::Loaded).flowOn(Dispatchers.Default).collect {
            value = it
            sheet.loaded = it
            isNew = true
        }
    }
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val from by produceState(seed?.let { From(it.origin) }, id) { library.origin(id).collect { value = From(it) } }
    val origin = from?.origin
    val aim by remember(id) { library.aim(id) }.collectAsStateWithLifecycle(seed?.row?.aim ?: Aim.READING)
    val time by remember(id) { library.timeIn(id) }.collectAsStateWithLifecycle(seed?.row?.time ?: 0L)
    val lists = graph.known.lists.collectAsStateWithLifecycle().value.orEmpty()
    var ask by sheet::ask
    var isStarting by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<Long?>(null) }
    // The ones that were picked out of the list, or null as long as nobody does that.
    var picked by sheet::picked
    val now = series
    // Only the comics that Yomu knows from the start have a few words about them, and a picture that somebody has chosen.
    val known = freeComics(graph)?.firstOrNull { it.key.source == from?.origin?.source && it.key.series == from?.origin?.series }
    // For one from anywhere else its source is asked, and what it said the last time is there at once, without internet too.
    val told = origin?.details.takeIf { known == null }
    val isOnline = graph.downloads.connection.collectAsStateWithLifecycle().value.online
    LaunchedEffect(origin?.source, origin?.series, isOnline) { if (origin != null && isOnline) graph.downloads.learn(id) }
    LitBy(known?.let { shelfLight(graph, it) } ?: now?.light)
    if (now == null || from == null || loaded == null && (seed == null || !wasAtTop)) return Box(Modifier.fillMaxSize().page())
    val early = seed?.takeIf { loaded == null }
    // Nothing of the downloader is made for a series that only has files.
    val status = if (origin != null) graph.downloads.calmStatus.collectAsStateWithLifecycle().value?.all ?: remember { graph.downloads.status.value } else emptyMap()
    val leaving = if (origin != null) graph.downloads.leaving.collectAsStateWithLifecycle().value else emptySet()
    val rows = remember(loaded, leaving) { loaded?.rows.orEmpty().map { if (it.chapter.id in leaving) it.copy(chapter = it.chapter.copy(state = State.AWAY)) else it }.let { if (isNew || seed == null) it else it.asOf(seed) } }
    fun statusIn(all: Map<ChapterKey, Status>, row: ChapterRow): Status? = if (row.chapter.state != State.AWAY) null else loaded?.keys?.get(row.chapter.id)?.let(all::get)?.takeIf { it.state == yomu.engine.State.WANTED }
    fun statusOf(row: ChapterRow): Status? = statusIn(status, row)
    val isLocal = origin?.let { graph.downloads.sources[it.source]?.limits?.local } == true
    // Who only has files needs no downloader.
    val reach = if (origin != null) graph.downloads.reach.collectAsStateWithLifecycle().value else Reach.NONE
    val isOffline = if (origin != null) remember { graph.downloads.isOffline }.collectAsStateWithLifecycle(false).value else false
    fun List<ChapterRow>.keys() = mapNotNullTo(HashSet()) { it.chapter.download }
    /** Loose ones. They say nothing about what should happen with the others. */
    fun getSome(some: List<ChapterRow>, tells: Boolean = false, here: List<ChapterRow> = emptyList()) = begin(graph, Wish(some.keys(), null, onMobile = false, here.keys()), isLocal, onNotice, tells = tells) { graph.downloads.begin(id, it.all, null) }
    val start = { wish: Wish -> begin(graph, wish, isLocal, onNotice) { graph.downloads.begin(id, it.all, it.choice, it.onMobile) } }
    // The library knows it already, whatever the list was the last time. Unless the comic has only just come into it, and what is next in it hasn't yet.
    val next = if (seed != null && !isNew && (seed.next != null || loaded == null || seed.row.read >= seed.row.total)) seed.next else rows.next()
    // What is above the next one when the page is opened is folded away. It stays that way, so nothing moves while somebody reads on.
    // It is a place in the order and no number of rows, because some of them can be taken out of the list.
    val folded = rememberSaveable(id) { intArrayOf(-1) }
    if (folded[0] < 0 && isNew) folded[0] = next?.chapter?.position ?: 0
    val at = if (folded[0] < 0) rows.indexOfFirst { it.chapter.id == next?.chapter?.id }.coerceAtLeast(0) else rows.count { it.chapter.position < folded[0] }
    val scope = rememberCoroutineScope()
    val usual = remember(rows) { Usual.of(rows) }
    val some = remember(rows, picked, status) { picked?.let { Handful(rows, it, usual) { row -> statusOf(row) != null } } }
    BackHandler(some != null) { picked = null }
    // What was chosen in a sheet is still there when it is opened again, but only as long as somebody stays here.
    DisposableEffect(sheet) { onDispose { if (!sheet.isOpen) sheet.how = HowState() } }
    var looking by remember { mutableStateOf<Looking?>(null) }
    fun look() {
        // A second tap would only ask the same once more. After a long while it is the way out.
        if (looking?.let { it.answer == null && SystemClock.elapsedRealtime() - it.since < Wait.LONG.from } == true) return
        val now = Looking(SystemClock.elapsedRealtime())
        looking = now
        graph.scope.launch { lookNow(graph, id, origin?.sourceName.orEmpty(), isOffline).let { if (looking === now) looking = Looking(now.since, it) } }
    }
    fun hold(row: ChapterRow) {
        picked = picked.orEmpty() + row.chapter.id
        scope.launch { place.keepInSight(row) }
    }
    val chosenArt = known?.let { shelfArt(graph, it) }
    val covers = library.covers
    val art = when {
        // Until it is read, the list of comics knows its shape, so that the name below it doesn't move.
        origin?.mayCrop == false && now.cover > 0 -> covers.picture(covers.cover(id), now.cover).let { Art(Art.Kind.WHOLE, it ?: chosenArt?.picture, chosenArt?.shape.takeIf { _ -> it == null }) }
        chosenArt?.kind == Art.Kind.SCENE && chosenArt.picture != null -> chosenArt
        // The page had its cover before the first chapter came, and it keeps that. A picture out of the pages would take its place while somebody looks.
        now.scene > 0 && (chosenArt?.kind != Art.Kind.COVER || now.cover <= 0 && chosenArt.picture == null) -> Art(Art.Kind.SCENE, covers.picture(covers.scene(id), now.scene))
        now.cover > 0 && chosenArt?.kind != Art.Kind.SCENE -> Art(Art.Kind.COVER, covers.picture(covers.cover(id), now.cover) ?: chosenArt?.picture)
        else -> chosenArt ?: Art(Art.Kind.NONE)
    }
    val license = origin?.licenseUrl ?: known?.series?.rights?.licenseUrl
    // New ones don't come any more if somebody has turned them off since.
    val waiting = remember(rows, origin?.newToo) { rows.count { it.isAside && (it.chapter.aside != Chapter.NEW || origin?.newToo != false) } }
    val around = aroundOf(graph, origin?.let { SeriesKey(it.source, it.series) }, now.title, known?.genres ?: told?.allGenres().orEmpty(), known?.mature == true)
    var asksSimilar by remember { mutableStateOf(false) }
    val about = About(
        now.title, origin?.makers?.takeIf { it.isNotEmpty() } ?: known?.series?.authors?.joinToString(", ").orEmpty(),
        remember(rows, early, origin, license, aim, time) {
            val facts = origin?.sourceName?.takeIf { license == null }.let { from -> early?.facts(from) ?: factWords(rows, origin?.finished, from) }
            val gathered = early?.row?.gathered ?: waiting
            listOfNotNull(facts, aim.factWords(gathered), "You’ve read it for ${timeWords(time)}.".takeIf { time >= 60_000 }).joinToString(" ")
        },
        license, known?.let { it.series.description ?: it.line } ?: told?.description, around.isMature,
        artist = if (known != null) known.series.artist else told?.artist,
        // A free comic is credited with its author and its license, and says no more here than it did before it was downloaded.
        publisher = (if (known != null) known.series.publisher else told?.publisher) ?: origin?.sourceName?.takeIf { license == null || licenseName(license) == "License" },
        status = if (known != null) known.series.status else told?.status,
        genres = around.genres,
        otherTitles = known?.series?.card?.otherTitles ?: told?.allTitles().orEmpty(),
        open = around.open,
        newest = around.newest(null, origin?.finished),
    )
    val open = { row: ChapterRow -> onRead(row.chapter.id) }
    val passing by graph.downloads.passing.collectAsStateWithLifecycle()

    /** To read it, and not to keep it. */
    fun openOnly(row: ChapterRow) {
        graph.scope.launch {
            graph.downloads.letPass(row.chapter.id)
            withContext(Dispatchers.Main) { open(row) }
        }
    }
    val cards = remember(rows) { Cards.of(rows) }
    // The first of those that wait only for their turn.
    val nextUp = rows.firstOrNull { row -> statusOf(row).let { it != null && !it.active && it.why == null } }?.chapter?.id
    /** With only a few left there is nothing to choose, and they come at once. */
    fun getMore() {
        // A second tap would start it again, and take away the line with "Undo".
        if (!isStarting) scope.launch {
            isStarting = true
            try {
                // What is on its way right now, and not what is shown of it.
                val truth = graph.downloads.status.value
                val plan = Plan.of(origin ?: return@launch, rows, prefs.stayAhead, isLocal) { statusIn(truth, it) }
                val free = withContext(Dispatchers.IO) { graph.downloads.free() } - graph.downloads.promised.first()
                when {
                    plan.chapters.all { it.here } -> {
                        onNotice(Notice("Every chapter is on this phone or on its way"))
                        graph.downloads.keep(rows.map { it.chapter.id })
                    }
                    plan.isFew(free) -> {
                        start(Wish(plan.left.mapNotNullTo(HashSet()) { it.key }, null, onMobile = false, plan.hereAmong(plan.left.size))).join()
                        delay(1000)
                    }
                    else -> {
                        if (sheet.isTaken) sheet.how = HowState()
                        sheet.isTaken = false
                        ask = More.DOWNLOAD
                    }
                }
            } finally {
                isStarting = false
            }
        }
    }
    // Somebody was faster than the list of the chapters. It isn't lost, it only takes a moment longer.
    var wantsMore by remember(id) { mutableStateOf(false) }
    LaunchedEffect(wantsMore, early == null) {
        if (!wantsMore || early != null) return@LaunchedEffect
        wantsMore = false
        getMore()
    }
    val getMore = if (origin != null && (if (early != null) early.row.away > 0 else rows.any { it.chapter.kind == Kind.DOWNLOAD && it.chapter.state == State.AWAY })) ({ if (early == null) getMore() else wantsMore = true }) else null

    /** Who marks chapters as read is further on, and the next ones come. */
    suspend fun setRead(some: List<Chapter>, read: Boolean) {
        library.setRead(now, some, read)
        if (read && origin != null) graph.downloads.readOn(id)
    }
    /** The same with a line that says so, and a way back. All of [some] are changed by it. */
    suspend fun mark(some: List<ChapterRow>, read: Boolean) {
        setRead(some.map { it.chapter }, read)
        onNotice(Notice("${some.singleOrNull()?.chapter?.label() ?: "${some.size} chapters"} marked as ${if (read) "read" else "not read"}", "Undo") { graph.scope.launch { library.setBack(now, some) } })
    }
    /** What is still on its way only leaves the line. */
    suspend fun drop(coming: List<Chapter>, here: List<Chapter> = emptyList()) {
        if (coming.isNotEmpty()) graph.downloads.remove(coming)
        removeWithUndo(graph, here, onNotice, stopped = coming)
    }
    fun help(row: ChapterRow, why: Why) {
        if (why == Why.SIGN_IN || why == Why.SOURCE_MISSING) onServer(origin?.source) else graph.scope.launch { graph.downloads.retry(listOfNotNull(row.chapter.download)) }
    }
    /** The buttons of a row, and what is behind holding it, for whoever has the page read aloud. */
    fun acts(row: ChapterRow): List<Pair<String, () -> Unit>> = buildList {
        val status = statusOf(row)
        val why = status?.why?.takeIf { it.needsYou && !status.active }
        if (why != null) add((if (why == Why.SIGN_IN) Help.SIGN_IN else if (why == Why.SOURCE_MISSING) Help.CONNECT else Help.RETRY).words to { help(row, why) })
        if (status != null) add("Don’t download it" to { graph.scope.launch { drop(listOf(row.chapter)) }; Unit })
        else if (row.chapter.kind == Kind.DOWNLOAD && row.chapter.state == State.AWAY) {
            add("Download this chapter" to { getSome(listOf(row)); Unit })
            add("Read it without keeping it" to { openOnly(row) })
        }
        if (row.chapter.id in passing) add("Keep it on this phone" to { graph.scope.launch { graph.downloads.keep(listOf(row.chapter.id)) }; Unit })
        add((if (row.isRead) "Mark as not read" else "Mark as read") to { graph.scope.launch { mark(listOf(row), !row.isRead) }; Unit })
        add("Choose this chapter" to { hold(row) })
        add("More about this chapter" to { chosen = row.chapter.id })
    }
    // It is there when the page opens or not at all, and stays until somebody has answered or opens one of them after all.
    val elsewhere = remember(id, isNew) { rows.readElsewhere().orEmpty().mapTo(HashSet()) { it.chapter.id } }
    var hasAnswered by remember(id) { mutableStateOf(false) }
    val earlier = if (elsewhere.isEmpty() || hasAnswered || now.earlierAsked) null else rows.filter { it.chapter.id in elsewhere }.takeIf { some -> some.isNotEmpty() && some.none { it.isRead || it.isStarted } }
    fun answer(some: List<ChapterRow>?) {
        hasAnswered = true
        graph.scope.launch {
            library.earlierAsked(id)
            // Nothing is downloaded for that, and nothing goes.
            if (some == null) return@launch
            library.setRead(now, some.map { it.chapter }, true)
            onNotice(Notice("${countWords(some.size, "chapter")} marked as read", "Undo") { graph.scope.launch { library.setBack(now, some) } })
        }
    }

    // Android has taken the folder away. If the next chapter is in it, there is nothing to read before it was picked again.
    val folders by graph.known.lost.collectAsStateWithLifecycle()
    val lost = remember(rows, next, folders) {
        val gone = (rows + listOfNotNull(next)).map { it.chapter }.filter { it.kind != Kind.DOWNLOAD && it.state == State.GONE }
        folders?.firstOrNull { root -> gone.any { it.place.startsWith(root.uri + "/document/") } }
    }
    val still = aim.stillWords(origin, wait = waiting > 0)
    val isGone = next?.chapter?.state == State.GONE
    val isLost = lost != null && isGone
    // Their files were deleted, as far as anybody knows. What is in a lost folder comes back with it, and a source can bring anything again.
    val deleted = remember(rows, folders, origin) {
        folders?.takeIf { origin == null }?.let { all -> rows.map { it.chapter }.filter { one -> one.kind != Kind.DOWNLOAD && one.state == State.GONE && all.none { one.place.startsWith(it.uri + "/document/") } } }.orEmpty().mapTo(HashSet()) { it.id }
    }
    fun takeOutComic() {
        takeOut(graph, now, rows.filter { it.chapter.kind == Kind.DOWNLOAD && it.chapter.state != State.AWAY }.map { it.chapter }, origin, onNotice)
        onBack()
    }
    /** Only out of the list. A comic with nothing left in it goes as a whole. */
    fun takeOutOfList(some: List<ChapterRow>) {
        if (some.size == rows.size) takeOutComic() else graph.scope.launch { forget(graph, some.map { it.chapter }, onNotice) }
    }

    ComicPage(
        art, about, rows, place, read = at, prefs.newestFirst, onSort = { graph.settings.change { it.copy(newestFirst = !it.newestFirst) } }.takeIf { rows.size > 1 }, near = next, onBack,
        onMore = {
            looking = null
            ask = More.MORE
        },
        chooser = if (some == null) null else { { PickedBar(some, onFill = { picked = some.rows.mapTo(HashSet()) { it.chapter.id } + some.gap.map { it.chapter.id } }, onClose = { picked = null }) } },
        below = if (some == null || some.rows.isEmpty()) null else { bottom ->
            PickedButtons(
                some, bottom,
                onGet = {
                    picked = null
                    getSome(some.away, here = some.here + some.coming)
                },
                onRemove = {
                    picked = null
                    graph.scope.launch { drop(some.coming.map { it.chapter }, some.here.map { it.chapter }) }
                },
                onRead = { yes ->
                    picked = null
                    graph.scope.launch { mark(some.rows.filter { it.isRead != yes }, yes) }
                },
                onMore = { chosen = some.rows.single().chapter.id },
                gone = some.rows.count { it.chapter.id in deleted },
                onTakeOut = {
                    // A second tap would find nothing any more, and take away the line with "Undo".
                    if (picked != null) {
                        picked = null
                        takeOutOfList(some.rows.filter { it.chapter.id in deleted })
                    }
                },
            )
        },
        foot = if (early != null) null else { {
            Column {
                SimilarRow(graph, around.similar, onComic)
                Foot(origin?.credit ?: known?.series?.rights?.credit, known?.series?.webUrl, known)
            }
        } },
        note = when {
            lost != null && !isLost -> { { LostFolder(graph, lost, onNotice) } }
            still != null -> { { TellingRow(still, Modifier, "Go on", onAction = { setAim(graph, now, origin, aim, Aim.READING, onNotice) }, onClose = null) } }
            earlier != null -> { { Elsewhere(elsewhereWords(earlier, rows), onMark = { answer(earlier) }, onClose = { answer(null) }) } }
            else -> null
        },
        isStarted = early?.isStarted ?: (at > 0 || rows.any { it.isRead || it.isStarted }),
        leads = Leads(onGenre, if (around.hasSimilar) ({ asksSimilar = true }) else null),
        buttons = {
            if (isLost) PickAgain(graph, lost, onNotice)
            // Nobody knows yet whether there is anything to read.
            else if (isGone && folders == null) Spacer(Modifier.height(56.dp))
            else if (next != null) ComicButtons(
                nextStep(next.chapter, next.isStarted, statusOf(next), isOffline && graph.downloads.needsInternet(next.chapter)), onDownload = getMore,
                onDo = { does ->
                    when (does) {
                        Does.READ -> open(next)
                        Does.GET -> getSome(listOf(next), tells = true)
                        Does.WAIT -> onDownloads()
                    }
                },
            ) else if (rows.isNotEmpty() || early != null || origin != null) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val isEmpty = rows.isEmpty() && early == null
                // It opens at its top, and nothing is marked as unread.
                if (origin == null || origin.finished == true && !isEmpty) Button("Read it again", Modifier.fillMaxWidth(), Icons.play) { if (early != null) scope.launch { library.chaptersNow(id).firstOrNull()?.let { onRead(it.id) } } else rows.firstOrNull()?.let(open) }
                else {
                    Button(if (isEmpty) "Look for its chapters" else "Look for new chapters", Modifier.fillMaxWidth(), Icons.again, onClick = ::look)
                    val words = looking?.words(origin.sourceName) ?: if (isEmpty) "Its chapters aren’t here yet." else "You’re up to date. ${lookedWords(origin.lookedAt)}."
                    Text(words, Type.small, light.soft, Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, align = TextAlign.Center)
                }
            }
        },
    ) { row, modifier ->
        ChapterCard(
            row, cards, modifier, statusOf(row), isNextUp = row.chapter.id == nextUp, origin?.sourceName.orEmpty(), usual, picked?.contains(row.chapter.id), waitsFor = statusOf(row)?.let { graph.trouble(it, origin?.sourceName.orEmpty(), reach = reach) }?.line?.replace("won’t open this chapter", "won’t open it"),
            onGet = { getSome(listOf(row)) }, onHelp = { help(row, it) }, onHold = { hold(row) }, does = "Read", acts = { acts(row) },
            isLost = row.chapter.state == State.GONE && folders?.any { it.holds(row.chapter.place) } != false, passes = row.chapter.id in passing,
        ) {
            picked?.let { picked = it.turned(row) } ?: open(row)
        }
    }

    SimilarSheet(graph, around.similar, asksSimilar, onOpen = {
        asksSimilar = false
        onComic(it)
    }) { asksSimilar = false }

    fun choose(keep: Keep, ahead: Int?, newToo: Boolean) {
        val before = origin ?: return
        graph.scope.launch {
            val meant = graph.downloads.meant(id)
            val chosen = graph.downloads.choose(id, keep, newToo, ahead = ahead)
            val over = chosen.gone + chosen.waited
            if (over.isNotEmpty()) onNotice(Notice(if (over.size == 1) "${over.single().label()} won’t come" else "${over.size} chapters won’t come", "Undo") { graph.scope.launch { graph.downloads.goOn(before, chosen.gone, was = meant) } })
        }
    }
    val close = {
        ask = More.NOTHING
        chosen = null
    }
    val coming = rows.filter { statusOf(it) != null }.mapTo(HashSet()) { it.chapter.id }
    val plan = if (ask == More.DOWNLOAD && origin != null) remember(rows, origin, status) { Plan.of(origin, rows, prefs.stayAhead, isLocal, ::statusOf) } else null
    val shown = when {
        rows.any { it.chapter.id == chosen } -> Shown(More.CHAPTER, chosen)
        ask == More.NOTHING || ask == More.CHAPTER || origin == null && (ask == More.KEEP || ask == More.DOWNLOAD) -> null
        else -> Shown(ask, which = plan.asksWhich(sheet.how))
    }
    val mayAskForNotes = rememberMayAskForNotes(graph)
    val hear = rememberAskForNotes(graph, { graph.background.notes.canTellNews }) { tellNew(graph, now, origin?.tellNew == true, onNotice) }
    val canTell = rememberCanTellNews(graph)
    // One sheet for everything. From one page of it to the next only what is in it changes.
    Sheet(shown, close, page = { it }) { page ->
        // These are only reached from "More", so that is where a step back leads.
        BackHandler(page.ask == More.AIM || page.ask == More.LISTS || page.ask == More.KEEP || page.ask == More.READING || page.ask == More.UP_TO || page.ask == More.REMOVE) { ask = More.MORE }
        when (page.ask) {
            More.NOTHING -> {}
            More.MORE -> MorePage(
                now, aim, lists, origin, rows, coming.size, looking,
                onAsk = {
                    sheet.going = null
                    ask = it
                },
                onChoose = {
                    close()
                    picked = emptySet()
                    scope.launch { place.showChapters() }
                },
                onLook = ::look,
                onStop = {
                    close()
                    val before = origin
                    if (before != null) graph.scope.launch {
                        val meant = graph.downloads.meant(id)
                        val gone = graph.downloads.stop(id, forGood = true)
                        onNotice(Notice("Nothing more of ${now.title} is downloaded", "Undo") { graph.scope.launch { graph.downloads.goOn(before, gone, was = meant) } })
                    }
                },
                onTakeOut = {
                    // A second tap would take away the line with "Undo", and the chapters with it.
                    if (ask == More.MORE) {
                        close()
                        takeOutComic()
                    }
                },
            )
            More.AIM -> AimPage(aim, origin) {
                close()
                setAim(graph, now, origin, aim, it, onNotice)
            }
            // It stays open, because a comic can be on several of them.
            More.LISTS -> ListsPage(
                now, lists,
                onPut = { list, on -> graph.scope.launch { if (on) library.putOn(list.id, listOf(now.key)) else library.takeOff(list.id, now.key) } },
                onNew = { name -> graph.scope.launch { library.newList(name)?.let { library.putOn(it, listOf(now.key)) } } },
            )
            More.KEEP -> origin?.let { before ->
                KeepPage(
                    // Without a note there is nothing that could tell it, and of a comic that stands still nobody hears. So the switch is off until that is different.
                    before.copy(tellNew = before.tellNew && canTell && !aim.isStill), rows.size,
                    onKeep = { keep, ahead ->
                        close()
                        if (keep != before.keep || ahead != null && ahead != before.ahead) choose(keep, ahead, before.newToo)
                    },
                    onNewToo = { on ->
                        followNew(graph, now, on, onNotice)
                        if (on) mayAskForNotes()
                    },
                    onTellNew = { on -> if (on) hear() else graph.scope.launch { graph.downloads.tellNew(id, false) } },
                )
            }
            More.READING -> ShapePage(now, onShape = { graph.scope.launch { library.chooseShape(id, it) } }, onDirection = { graph.scope.launch { library.chooseDirection(id, it) } })
            More.UP_TO -> UpToPage(
                rows,
                onRead = { some ->
                    close()
                    graph.scope.launch { mark(some, true) }
                },
                onForget = {
                    // A second tap would find nothing to bring back any more.
                    if (ask == More.UP_TO) {
                        close()
                        graph.scope.launch {
                            // As the library has them now. The others have no place to lose, and may get one before somebody taps on "Undo".
                            val before = library.chapters(id).first().filter { it.readAt != null }
                            setRead(before.map { it.chapter }, false)
                            onNotice(Notice("${now.title} begins again", "Undo") { graph.scope.launch { library.setBack(now, before) } })
                        }
                    }
                },
            )
            More.REMOVE -> RemovePage(rows, coming, staysAhead = origin != null && (origin.keep != Keep.PICKED || origin.newToo), sheet.going, onChoose = { sheet.going = it }, onClose = close, onRemove = { way ->
                // A second tap can come before the sheet has heard of the first one.
                if (ask == More.REMOVE) {
                    close()
                    graph.scope.launch { removeWay(graph, id, origin, way, onNotice) }
                }
            })
            More.DOWNLOAD -> HowPage(
                page.which, plan, roomNow(graph), prefs.useMobile, onUseMobile = { on -> graph.settings.change { it.copy(useMobile = on) } }, state = sheet.how,
                onTake = {
                    // A second tap can come before the sheet has heard of the first one.
                    if (ask == More.DOWNLOAD) {
                        close()
                        sheet.isTaken = true
                        start(it)
                    }
                },
                onStorage = {
                    close()
                    onStorage()
                },
            )
            // One that is taken out of the list leaves before its sheet does.
            More.CHAPTER -> held(rows.firstOrNull { it.chapter.id == page.chapter })?.let { row ->
                val chapter = row.chapter
                fun act(what: suspend () -> Unit) {
                    chosen = null
                    picked = null
                    graph.scope.launch { what() }
                }
                val color = light.page
                ChapterPage(
                    row, rows, isComing = chapter.id in coming, passes = chapter.id in passing, origin?.sourceName,
                    elsewhere = statusOf(row)?.let { status -> graph.pageElsewhere(status)?.let { page -> graph.elsewhereWords(status.label.source) to { context.openOfficial(page, color) } } },
                    onFirst = { act { graph.downloads.first(id, listOf(chapter)) } },
                    onOpen = {
                        if (chosen == chapter.id) {
                            chosen = null
                            picked = null
                            openOnly(row)
                        }
                    },
                    onKeep = { act { graph.downloads.keep(listOf(chapter.id)) } },
                    onRepair = {
                        act {
                            graph.downloads.repair(chapter)
                            chapter.download?.let { graph.downloads.retry(listOf(it)) }
                        }
                    },
                    onLook = { act { library.lookAt(chapter.id) } }, onUpTo = { some -> act { mark(some, true) } },
                    onTakeOut = if (chapter.id !in deleted) null else {
                        {
                            // As with the button for several of them.
                            if (chosen == chapter.id) {
                                chosen = null
                                picked = null
                                takeOutOfList(listOf(row))
                            }
                        }
                    },
                )
            }
        }
    }
}

/** For somebody who began in the middle: one tap for all that they have read somewhere else. */
@Composable
private fun Elsewhere(words: String, onMark: () -> Unit, onClose: () -> Unit) {
    val isLarge = textRoom != TextRoom.USUAL
    val mark = @Composable { Box(Modifier.clip(Shapes.round).clickable(role = Role.Button, onClick = onMark).heightIn(min = 48.dp).padding(horizontal = 12.dp), Alignment.Center) { Text("Mark them", Type.chip, lines = 1) } }
    Column(Modifier.fillMaxWidth().border(light.outline, light.line, Shapes.lowCard).padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(words, Type.small, modifier = Modifier.weight(1f).padding(vertical = 4.dp))
            if (!isLarge) mark()
            IconButton(Icons.close, "Leave them as they are", onClick = onClose)
        }
        if (isLarge) Box(Modifier.offset(x = (-12).dp)) { mark() }
    }
}

/** What the sheet of this page shows. */
private data class Shown(val ask: More, val chapter: Long? = null, val which: Boolean = false)

/** What the license of an open comic asks for, in full, and the place where it is at home. */
@Composable
internal fun Foot(credit: String?, site: String?, known: ShelfItem?) {
    val browser = LocalUriHandler.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
        for (words in listOfNotNull(credit, known?.changeWords())) Text(known?.series?.authors.orEmpty().fold(words.withLicenseInOnePiece()) { all, name -> all.replace(name, name.asOneName()) }, Type.small.even, light.soft, Modifier.clearAndSetSemantics { text = AnnotatedString(words) }, align = TextAlign.Center)
        if (site != null) Box(Modifier.clip(Shapes.round).clickable(role = Role.Button) { browser.show(site) }.heightIn(min = 48.dp).padding(horizontal = 16.dp), Alignment.Center) { Text("Its own site", Type.chip) }
    }
}

private suspend fun lookNow(graph: Graph, id: Long, sourceName: String, isOffline: Boolean): String = try {
    if (isOffline) "No internet right now"
    else when (val count = graph.downloads.lookForNew(only = id, rightNow = true)) {
        0 -> "No new chapters. ${lookedWords(System.currentTimeMillis())}"
        else -> countWords(count, "new chapter")
    }
} catch (e: SourceException) {
    e.sourceWords()
} catch (_: IOException) {
    "$sourceName didn’t answer"
}

private fun takeOut(graph: Graph, series: Series, here: List<Chapter>, origin: Origin?, onNotice: (Notice) -> Unit) = graph.scope.launch {
    val waiting = if (origin != null) graph.downloads.stop(series.id) else emptyList()
    val going = if (here.isEmpty()) null else graph.downloads.removeSoon(here)
    graph.library.remove(series.id)
    onNotice(
        Notice("${series.title} is out of the library", "Undo", onGone = { going?.finish() }) {
            going?.undo()
            graph.scope.launch {
                graph.library.putBack(series.id)
                graph.downloads.getBack(series.id, waiting)
            }
        },
    )
}

/** Chapters whose files were deleted leave the list of their comic. What may only be away for now stays in it. */
private suspend fun forget(graph: Graph, some: List<Chapter>, onNotice: (Notice) -> Unit, sure: Boolean = false) {
    val gone = graph.library.forget(some, sure)
    val stay = some.size - gone.size
    fun words(all: List<Chapter>) = all.singleOrNull()?.label() ?: "${all.size} chapters"
    if (gone.isEmpty()) onNotice(Notice("${words(some)} ${if (stay == 1) "stays. Its file" else "stay. Their files"} may only be away for now, such as on a memory card that is out.", "Take ${if (stay == 1) "it" else "them"} out".takeIf { !sure }) { graph.scope.launch { forget(graph, some, onNotice, sure = true) } })
    else onNotice(Notice("${words(gone)} ${if (gone.size == 1) "is" else "are"} out of the list${if (stay > 0) ", and $stay may only be away for now" else ""}", "Undo") { graph.scope.launch { graph.library.bringBack(gone) } })
}

/** Away at once, and off the phone when the line at the bottom is gone. */
internal suspend fun removeWay(graph: Graph, id: Long, from: Origin?, way: Removal, onNotice: (Notice) -> Unit) {
    val meant = if (from == null) null else graph.downloads.meant(id)
    val aside = if (from == null) 0 else graph.downloads.aside(id).size
    val going = graph.downloads.removeSoon(way.rows.map { it.chapter }, comeBack = if (way.going == Going.LATER) way.rows.filter { !it.isRead }.mapTo(HashSet()) { it.chapter.id } else emptySet())
    val waiting = try {
        when (way.going) {
            Going.READ -> emptyList()
            Going.LATER -> graph.downloads.stayAtMost(id, Removal.STAY)
            // Or the next chapter that somebody finishes would bring one that is far ahead.
            Going.EVERYTHING -> graph.downloads.stop(id, forGood = true)
        }
    } catch (_: IOException) {
        emptyList() // The phone is too full to write that down. What goes makes room, and can still be taken back.
    }
    val after = graph.library.origin(id).first()
    // Those that would have come once somebody goes on don't come either.
    val fewer = if (from == null) 0 else (aside - graph.downloads.aside(id).size).coerceAtLeast(0)
    val removed = Removed(way.rows.size, way.bytes, waiting.size + fewer) {
        going.undo()
        if (from != null && way.going != Going.READ) graph.downloads.goOn(from, waiting, after, was = meant) else if (waiting.isNotEmpty()) graph.downloads.getBack(id, waiting)
    }
    onNotice(Notice(removed.words(), "Undo", onGone = going::finish, removed = removed))
}

internal enum class More { NOTHING, MORE, AIM, LISTS, KEEP, READING, UP_TO, DOWNLOAD, REMOVE, CHAPTER }

/** Which sheet of a series is open, and what somebody has done in it. */
@Stable
class OpenSheet {
    internal var ask by mutableStateOf(More.NOTHING)
    internal var how by mutableStateOf(HowState())

    /** The chapters as they were the last time that somebody was here. */
    internal var loaded: Loaded? = null

    /** What was chosen in [how] is on its way, so the next time begins anew. Not before that, because the sheet still shows it while it leaves. */
    internal var isTaken = false
    internal var picked by mutableStateOf<Set<Long>?>(null)
    internal var going by mutableStateOf<Going?>(null)
    internal val isOpen get() = ask != More.NOTHING || picked != null

    internal fun save(): List<Any?> = listOf(ask.name, picked?.toLongArray(), going?.name) + how.save()

    internal fun restore(from: List<Any?>) {
        ask = More.valueOf(from[0] as String)
        picked = (from[1] as LongArray?)?.toSet()
        going = (from[2] as String?)?.let(Going::valueOf)
        how.restore(from.drop(3))
    }
}

/** The ones of all series. A tablet that is turned builds the page of a series somewhere else, and these stay. */
@Stable
class OpenSheets {
    private val all = HashMap<Long, OpenSheet>()

    fun of(series: Long): OpenSheet = all.getOrPut(series) { OpenSheet() }

    /** Whoever goes to another series is done with the one before. Otherwise that one would come back when the tablet is turned. */
    fun only(series: Long) = all.keys.retainAll { it == series }

    /** The series that somebody is choosing something for. */
    fun open(): Long? = all.entries.firstOrNull { it.value.isOpen }?.key

    companion object {
        val Saver = listSaver<OpenSheets, Any?>(
            { sheets -> sheets.all.filterValues { it.isOpen }.map { (series, sheet) -> ArrayList<Any?>().apply { add(series); addAll(sheet.save()) } } },
            { saved -> OpenSheets().apply { for (one in saved) (one as List<*>).let { of(it[0] as Long).restore(it.drop(1)) } } },
        )
    }
}

