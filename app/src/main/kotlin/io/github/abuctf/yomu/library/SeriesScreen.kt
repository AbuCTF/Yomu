package io.github.abuctf.yomu.library

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.downloads.Going
import io.github.abuctf.yomu.downloads.HowPage
import io.github.abuctf.yomu.downloads.HowState
import io.github.abuctf.yomu.downloads.Plan
import io.github.abuctf.yomu.downloads.Removal
import io.github.abuctf.yomu.downloads.RemovePage
import io.github.abuctf.yomu.downloads.Wish
import io.github.abuctf.yomu.downloads.asksWhich
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.downloads.removeWithUndo
import io.github.abuctf.yomu.downloads.sourceWords
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LitBy
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.even
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.search.begin
import io.github.abuctf.yomu.search.changeWords
import io.github.abuctf.yomu.search.freeComics
import io.github.abuctf.yomu.search.roomNow
import io.github.abuctf.yomu.search.shelfArt
import io.github.abuctf.yomu.search.shelfLight
import io.github.abuctf.yomu.search.show
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yomu.engine.Status
import yomu.engine.Why
import yomu.source.SourceException
import yomu.sources.shelf.ShelfItem

/** Where a comic comes from, once that is known. */
private class From(val origin: Origin?)

/** A comic that is in the library. */
@Composable
fun SeriesScreen(graph: Graph, id: Long, onRead: (Long) -> Unit, onStorage: () -> Unit, onServer: (String?) -> Unit, onBack: () -> Unit, onGone: () -> Unit, onNotice: (Notice) -> Unit, sheet: OpenSheet, place: PagePlace = rememberPagePlace(id), onDownloads: () -> Unit = {}) {
    val library = graph.library
    val series by remember(id) { library.series(id) }.collectAsStateWithLifecycle(null)
    // Its files can be moved into another series while it is open here, or while a chapter of it is being read.
    LaunchedEffect(id) {
        library.series(id).first { it == null }
        onGone()
    }
    val loaded by produceState<List<ChapterRow>?>(null, id) { library.chapters(id).collect { value = it } }
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val from by produceState<From?>(null, id) { library.origin(id).collect { value = From(it) } }
    val origin = from?.origin
    var ask by sheet::ask
    var isStarting by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<Long?>(null) }
    // The ones that were picked out of the list, or null as long as nobody does that.
    var picked by sheet::picked
    val now = series
    // Only the comics that Yomu knows from the start have a few words about them, and a picture that somebody has chosen.
    val known = freeComics(graph)?.firstOrNull { it.key.source == from?.origin?.source && it.key.series == from?.origin?.series }
    LitBy(known?.let { shelfLight(graph, it) } ?: now?.light)
    if (now == null || loaded == null || from == null) return Box(Modifier.fillMaxSize().page())
    // Nothing of the downloader is made for a series that only has files.
    val status = if (origin != null) graph.downloads.status.collectAsStateWithLifecycle().value else emptyMap()
    val leaving = if (origin != null) graph.downloads.leaving.collectAsStateWithLifecycle().value else emptySet()
    val rows = remember(loaded, leaving) { loaded.orEmpty().map { if (it.chapter.id in leaving) it.copy(chapter = it.chapter.copy(state = State.AWAY)) else it } }
    fun statusOf(row: ChapterRow): Status? = row.chapter.download?.let(status::get)?.takeIf { row.chapter.state == State.AWAY && it.state == yomu.engine.State.WANTED }
    val isLocal = origin?.let { graph.downloads.sources[it.source]?.limits?.local } == true
    val isOffline = if (origin != null) remember { graph.downloads.isOffline }.collectAsStateWithLifecycle(false).value else false
    /** Loose ones. They say nothing about what should happen with the others. */
    fun getSome(some: List<ChapterRow>) = begin(graph, Wish(some.mapNotNullTo(HashSet()) { it.chapter.download }, null, onMobile = false), isLocal, onNotice) { graph.downloads.begin(id, it.picked, null) }
    val start = { wish: Wish -> begin(graph, wish, isLocal, onNotice) { graph.downloads.begin(id, it.picked, it.choice, it.onMobile) } }
    val next = rows.next()
    // What is above the next one when the page is opened is folded away. It stays that way, so nothing moves while somebody reads on.
    val at = rememberSaveable(id) { rows.indexOf(next).coerceAtLeast(0) }
    val scope = rememberCoroutineScope()
    val usual = remember(rows) { Usual.of(rows) }
    val some = remember(rows, picked, status) { picked?.let { Handful(rows, it, usual) { row -> statusOf(row) != null } } }
    BackHandler(some != null) { picked = null }
    // What was chosen in a sheet is still there when it is opened again, but only as long as somebody stays here.
    DisposableEffect(sheet) { onDispose { if (!sheet.isOpen) sheet.how = HowState() } }
    var looking by remember { mutableStateOf<Looking?>(null) }
    fun look() {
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
        origin?.mayCrop == false && now.cover > 0 -> Art(Art.Kind.WHOLE, covers.picture(covers.cover(id), now.cover))
        chosenArt?.kind == Art.Kind.SCENE && chosenArt.picture != null -> chosenArt
        now.scene > 0 -> Art(Art.Kind.SCENE, covers.picture(covers.scene(id), now.scene))
        now.cover > 0 && chosenArt?.kind != Art.Kind.SCENE -> Art(Art.Kind.COVER, covers.picture(covers.cover(id), now.cover))
        else -> chosenArt ?: Art(Art.Kind.NONE)
    }
    val license = origin?.licenseUrl ?: known?.series?.rights?.licenseUrl
    val about = About(
        now.title, origin?.authors.orEmpty(),
        remember(rows, origin) { factWords(rows, origin?.finished, origin?.sourceName?.takeIf { license == null }) },
        license, known?.let { it.series.description ?: it.line }, known?.mature == true,
    )
    val open = { row: ChapterRow -> onRead(row.chapter.id) }
    val cards = remember(rows) { Cards.of(rows) }
    // The first of those that wait only for their turn.
    val nextUp = rows.firstOrNull { row -> statusOf(row).let { it != null && !it.active && it.why == null } }?.chapter?.id
    /** With only a few left there is nothing to choose, and they come at once. */
    fun getMore() {
        // A second tap would start it again, and take away the line with "Undo".
        if (!isStarting) scope.launch {
            isStarting = true
            try {
                val plan = Plan.of(origin ?: return@launch, rows, prefs.stayAhead, isLocal, ::statusOf)
                val free = withContext(Dispatchers.IO) { graph.downloads.free() } - graph.downloads.promised.first()
                when {
                    plan.chapters.all { it.here } -> onNotice(Notice("Every chapter is on this phone or on its way"))
                    plan.isFew(free) -> {
                        start(Wish(plan.left.mapNotNullTo(HashSet()) { it.key }, null, onMobile = false)).join()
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
    val getMore = if (origin != null && rows.any { it.chapter.kind == Kind.DOWNLOAD && it.chapter.state == State.AWAY }) ::getMore else null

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
                    getSome(some.away)
                },
                onRemove = {
                    picked = null
                    graph.scope.launch {
                        // What is still on its way only leaves the line.
                        val coming = some.coming.map { it.chapter }
                        if (coming.isNotEmpty()) graph.downloads.remove(coming)
                        removeWithUndo(graph, some.here.map { it.chapter }, onNotice, stopped = coming)
                    }
                },
                onRead = { yes ->
                    picked = null
                    graph.scope.launch {
                        library.setRead(now, some.rows.filter { it.isRead != yes }.map { it.chapter }, yes)
                        if (yes && origin != null) graph.downloads.readOn(id)
                    }
                },
                onMore = { chosen = some.rows.single().chapter.id },
            )
        },
        foot = { Foot(origin?.credit ?: known?.series?.rights?.credit, known?.series?.webUrl, known) },
        buttons = {
            if (next != null) ComicButtons(
                nextStep(next.chapter, next.isStarted, statusOf(next), isOffline && !isLocal), onDownload = getMore,
                onDo = { does ->
                    when (does) {
                        Does.READ -> open(next)
                        Does.GET -> getSome(listOf(next))
                        Does.WAIT -> onDownloads()
                    }
                },
            ) else if (rows.isNotEmpty()) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                // It opens at its top, and nothing is marked as unread.
                if (origin == null || origin.finished == true) Button("Read it again", Modifier.fillMaxWidth(), Icons.play) { open(rows.first()) }
                else {
                    Button("Look for new chapters", Modifier.fillMaxWidth(), Icons.again, onClick = ::look)
                    val words = looking?.words(origin.sourceName) ?: "You’re up to date. ${lookedWords(origin.lookedAt)}."
                    Text(words, Type.small, light.soft, Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, align = TextAlign.Center)
                }
            }
        },
    ) { row, modifier ->
        ChapterCard(
            row, cards, modifier, statusOf(row), isNextUp = row.chapter.id == nextUp, origin?.sourceName.orEmpty(), usual, picked?.contains(row.chapter.id),
            onGet = { getSome(listOf(row)) },
            onHelp = { why -> if (why == Why.SIGN_IN || why == Why.SOURCE_MISSING) onServer(origin?.source) else graph.scope.launch { graph.downloads.retry(listOfNotNull(row.chapter.download)) } },
            onHold = { hold(row) },
        ) {
            picked?.let { picked = it.turned(row) } ?: open(row)
        }
    }

    /** Who marks chapters as read is further on, and the next ones come. */
    suspend fun setRead(some: List<Chapter>, read: Boolean) {
        library.setRead(now, some, read)
        if (read && origin != null) graph.downloads.readOn(id)
    }
    fun choose(keep: Keep, ahead: Int?, newToo: Boolean) {
        val before = origin ?: return
        graph.scope.launch {
            val over = graph.downloads.choose(id, keep, newToo, ahead = ahead).gone
            if (over.isNotEmpty()) onNotice(Notice(if (over.size == 1) "${over.single().label()} won’t come" else "${over.size} chapters won’t come", "Undo") { graph.scope.launch { graph.downloads.goOn(before, over) } })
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
    // One sheet for everything. From one page of it to the next only what is in it changes.
    Sheet(shown, close, page = { it }) { page ->
        // These are only reached from "More", so that is where a step back leads.
        BackHandler(page.ask == More.KEEP || page.ask == More.READING || page.ask == More.UP_TO || page.ask == More.REMOVE) { ask = More.MORE }
        when (page.ask) {
            More.NOTHING -> {}
            More.MORE -> MorePage(
                now, origin, rows, coming.size, looking,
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
                        val waiting = graph.downloads.stop(id, forGood = true)
                        onNotice(Notice("Nothing more of ${now.title} is downloaded", "Undo") { graph.scope.launch { graph.downloads.goOn(before, waiting) } })
                    }
                },
                onTakeOut = {
                    close()
                    takeOut(graph, now, rows.filter { it.chapter.kind == Kind.DOWNLOAD && it.chapter.state != State.AWAY }.map { it.chapter }, origin, onNotice)
                    onBack()
                },
            )
            More.KEEP -> origin?.let { before ->
                KeepPage(
                    before, rows.size,
                    onKeep = { keep, ahead ->
                        close()
                        if (keep != before.keep || ahead != null && ahead != before.ahead) choose(keep, ahead, before.newToo)
                    },
                    onNewToo = { on -> graph.scope.launch { graph.downloads.followNew(id, on) } },
                )
            }
            More.READING -> ShapePage(now, onShape = { graph.scope.launch { library.chooseShape(id, it) } }, onDirection = { graph.scope.launch { library.chooseDirection(id, it) } })
            More.UP_TO -> UpToPage(
                rows,
                onRead = { some ->
                    close()
                    graph.scope.launch {
                        setRead(some.map { it.chapter }, true)
                        onNotice(Notice("${countWords(some.size, "chapter")} marked as read", "Undo") { graph.scope.launch { library.setBack(now, some) } })
                    }
                },
                onForget = {
                    close()
                    graph.scope.launch { setRead(rows.map { it.chapter }, false) }
                },
            )
            More.REMOVE -> RemovePage(rows, coming, staysAhead = origin != null && (origin.keep != Keep.PICKED || origin.newToo), sheet.going, onChoose = { sheet.going = it }, onClose = close, onRemove = { way ->
                close()
                graph.scope.launch { removeWay(graph, id, origin, way, onNotice) }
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
            More.CHAPTER -> rows.firstOrNull { it.chapter.id == page.chapter }?.let { row ->
                val chapter = row.chapter
                fun act(what: suspend () -> Unit) {
                    chosen = null
                    picked = null
                    graph.scope.launch { what() }
                }
                ChapterPage(
                    row, rows, isComing = chapter.id in coming, origin?.sourceName, onFirst = { act { graph.downloads.first(id, listOf(chapter)) } },
                    onRepair = {
                        act {
                            graph.downloads.repair(chapter)
                            chapter.download?.let { graph.downloads.retry(listOf(it)) }
                        }
                    },
                    onLook = { act { library.lookAt(chapter.id) } }, onUpTo = { some -> act { setRead(some.map { it.chapter }, true) } },
                )
            }
        }
    }
}

/** What the sheet of this page shows. */
private data class Shown(val ask: More, val chapter: Long? = null, val which: Boolean = false)

/** What the license of an open comic asks for, in full, and the place where it is at home. */
@Composable
internal fun Foot(credit: String?, site: String?, known: ShelfItem?) {
    val browser = LocalUriHandler.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
        for (words in listOfNotNull(credit, known?.changeWords())) Text(words.withLicenseInOnePiece(), Type.small.even, light.soft, Modifier.clearAndSetSemantics { text = AnnotatedString(words) }, align = TextAlign.Center)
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

/** Away at once, and off the phone when the line at the bottom is gone. */
internal suspend fun removeWay(graph: Graph, id: Long, from: Origin?, way: Removal, onNotice: (Notice) -> Unit) {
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
    val removed = Removed(way.rows.size, way.bytes, waiting.size) {
        going.undo()
        if (from != null && way.going != Going.READ) graph.downloads.goOn(from, waiting, after) else if (waiting.isNotEmpty()) graph.downloads.getBack(id, waiting)
    }
    onNotice(Notice(removed.words(), "Undo", onGone = going::finish, removed = removed))
}

internal enum class More { NOTHING, MORE, KEEP, READING, UP_TO, DOWNLOAD, REMOVE, CHAPTER }

/** Which sheet of a series is open, and what somebody has done in it. */
@Stable
class OpenSheet {
    internal var ask by mutableStateOf(More.NOTHING)
    internal var how by mutableStateOf(HowState())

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

