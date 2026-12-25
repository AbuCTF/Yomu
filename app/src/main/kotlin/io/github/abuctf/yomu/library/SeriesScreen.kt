package io.github.abuctf.yomu.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.PageNotes
import io.github.abuctf.yomu.data.PageTrouble
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.downloads.Counts
import io.github.abuctf.yomu.downloads.Downloads
import io.github.abuctf.yomu.downloads.Going
import io.github.abuctf.yomu.downloads.HowSheet
import io.github.abuctf.yomu.downloads.HowState
import io.github.abuctf.yomu.downloads.Plan
import io.github.abuctf.yomu.downloads.Removal
import io.github.abuctf.yomu.downloads.RemoveSheet
import io.github.abuctf.yomu.downloads.Wish
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.downloads.needsYou
import io.github.abuctf.yomu.downloads.pageWords
import io.github.abuctf.yomu.downloads.readWords
import io.github.abuctf.yomu.downloads.removeWithUndo
import io.github.abuctf.yomu.downloads.sourceWords
import io.github.abuctf.yomu.downloads.words
import io.github.abuctf.yomu.look.ArrivingMark
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Cover
import io.github.abuctf.yomu.look.Divider
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LinkRow
import io.github.abuctf.yomu.look.NeedsYouMark
import io.github.abuctf.yomu.look.PickRow
import io.github.abuctf.yomu.look.ReadingBar
import io.github.abuctf.yomu.look.ReadyMark
import io.github.abuctf.yomu.look.SwitchRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.WaitingMark
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.reader.Sheet
import io.github.abuctf.yomu.search.begin
import io.github.abuctf.yomu.search.roomNow
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yomu.engine.Status
import yomu.source.SourceException

@Composable
fun SeriesScreen(graph: Graph, id: Long, onRead: (Long) -> Unit, onStorage: () -> Unit, onBack: () -> Unit, onGone: () -> Unit, onNotice: (Notice) -> Unit, sheet: OpenSheet, isBeside: Boolean = false) {
    val library = graph.library
    val series by remember(id) { library.series(id) }.collectAsStateWithLifecycle(null)
    // Its files can be moved into another series while it is open here, or while a chapter of it is being read.
    LaunchedEffect(id) {
        library.series(id).first { it == null }
        onGone()
    }
    val loaded by produceState<List<ChapterRow>?>(null, id) { library.chapters(id).collect { value = it } }
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val origin by remember(id) { library.origin(id) }.collectAsStateWithLifecycle(null)
    var ask by sheet::ask
    var isStarting by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<Long?>(null) }
    // The ones that were picked out of the list, or null as long as nobody does that.
    var picked by sheet::picked
    val now = series
    val ground = if (isBeside) ink.raised else ink.ground
    if (now == null || loaded == null) return Box(Modifier.fillMaxSize().background(ground))
    // Nothing of the downloader is made for a series that only has files.
    val status = if (origin != null) graph.downloads.status.collectAsStateWithLifecycle().value else emptyMap()
    val leaving = if (origin != null) graph.downloads.leaving.collectAsStateWithLifecycle().value else emptySet()
    val rows = remember(loaded, leaving) { loaded.orEmpty().map { if (it.chapter.id in leaving) it.copy(chapter = it.chapter.copy(state = State.AWAY)) else it } }
    fun statusOf(row: ChapterRow): Status? = row.chapter.download?.let(status::get)?.takeIf { row.chapter.state == State.AWAY && it.state == yomu.engine.State.WANTED }
    val isLocal = origin?.let { graph.downloads.sources[it.source]?.limits?.local } == true
    val start = { wish: Wish -> begin(graph, wish, isLocal, onNotice) { graph.downloads.begin(id, it.picked, it.choice, it.onMobile) } }
    val next = rows.next()
    // A long series begins with the chapter before the next one. The others are one tap away, and nothing moves while somebody reads on.
    var all by rememberSaveable(id) { mutableStateOf(false) }
    val at = rememberSaveable(id) { rows.indexOf(next) }
    val hidden = if (all || prefs.newestFirst || at < 3) 0 else (at - 1).coerceAtMost(rows.size)
    val shown = remember(rows, prefs.newestFirst, hidden) { if (prefs.newestFirst) rows.asReversed() else rows.drop(hidden) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val some = remember(rows, picked, status) { picked?.let { Handful(rows, it) { row -> statusOf(row) != null } } }
    BackHandler(some != null) { picked = null }
    fun hold(row: ChapterRow) {
        val low = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == row.chapter.id }?.let { it.offset + it.size }
        picked = picked.orEmpty() + row.chapter.id
        // The buttons that come up from below don't hide the very one that was held.
        if (low != null) scope.launch {
            repeat(2) { withFrameNanos {} }
            val over = low - list.layoutInfo.viewportEndOffset
            if (over > 0) list.animateScrollBy(over.toFloat())
        }
    }

    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val side = LocalLayoutDirection.current
    // Next to the library everything around it is kept free already.
    val edges = if (isBeside) Modifier else Modifier.padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side))
    BoxWithConstraints(Modifier.fillMaxSize().background(ground)) {
        val wide = maxWidth >= 600.dp && LocalDensity.current.fontScale <= 1.5f
        val edge = if (wide) 32.dp else 16.dp
        val open = { row: ChapterRow -> onRead(row.chapter.id) }
        val more = @Composable { IconButton(Icons.more, "More", onClick = { ask = More.MORE }) }
        Column(edges) {
            val top = if (isBeside) Modifier else Modifier.padding(top = safe.calculateTopPadding())
            if (some != null) PickedBar(some, onFill = { picked = some.rows.mapTo(HashSet()) { it.chapter.id } + some.gap.map { it.chapter.id } }, onClose = { picked = null }, top)
            else if (!isBeside) TopBar(null, onBack, top) { more() }
            LazyColumn(Modifier.weight(1f).fillMaxWidth().widthIn(max = if (isBeside) Dp.Unspecified else 840.dp), list, PaddingValues(bottom = 24.dp + if (some == null || some.rows.isEmpty()) safe.calculateBottomPadding() else 0.dp)) {
                item(key = "head") {
                    Head(graph, now, origin, rows, next, next?.let(::statusOf), wide, more.takeIf { isBeside }, onOpen = { open(it) }, onDownload = {
                        // A second tap would start it again, and take away the line with "Undo".
                        if (!isStarting) scope.launch {
                            isStarting = true
                            try {
                                val plan = Plan.of(origin ?: return@launch, rows, prefs.stayAhead, isLocal, ::statusOf)
                                val free = withContext(Dispatchers.IO) { graph.downloads.free() } - graph.downloads.engine.pace.value.bytesLeft
                                when {
                                    plan.chapters.all { it.here } -> onNotice(Notice("Every chapter is on this phone or on its way"))
                                    plan.isFew(free) -> {
                                        start(Wish(plan.left.mapNotNullTo(HashSet()) { it.key }, null, onMobile = false)).join()
                                        delay(1000)
                                    }
                                    else -> {
                                        sheet.how = HowState()
                                        ask = More.DOWNLOAD
                                    }
                                }
                            } finally {
                                isStarting = false
                            }
                        }
                    }, onKeep = { ask = More.KEEP })
                }
                item(key = "bar") {
                    Column {
                        Divider()
                        Row(Modifier.heightIn(min = 56.dp).padding(start = edge, end = edge - 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Heading(if (rows.size == 1) "1 chapter" else "${rows.size} chapters", modifier = Modifier.weight(1f))
                            if (rows.size > 12 && next != null) Button("Go to ${next.chapter.number ?: "next"}", kind = ButtonKind.QUIET, height = 40.dp) {
                                scope.launch {
                                    // It can be further up than where the list begins, once somebody has marked chapters as not read.
                                    val place = shown.indexOf(next)
                                    if (place < 0) all = true
                                    list.animateScrollToItem(if (place < 0) rows.indexOf(next) + HEAD_ITEMS else place + HEAD_ITEMS + if (hidden > 0) 1 else 0)
                                }
                            }
                            IconButton(Icons.sort, if (prefs.newestFirst) "Show the first chapter first" else "Show the newest chapter first") { graph.settings.change { it.copy(newestFirst = !it.newestFirst) } }
                        }
                    }
                }
                if (hidden > 0) item(key = "earlier") {
                    Box(Modifier.animateItem().fillMaxWidth().clickable(role = Role.Button) { all = true }.heightIn(min = 48.dp).padding(horizontal = edge), Alignment.CenterStart) {
                        Text("Show ${countWords(hidden, "earlier chapter")}", Type.small, ink.second)
                    }
                }
                items(shown, key = { it.chapter.id }) { row ->
                    ChapterLine(row, isHere = row.chapter.id == next?.chapter?.id, Modifier.animateItem(), statusOf(row), origin?.sourceName.orEmpty(), onMore = { chosen = row.chapter.id }, onGet = { graph.scope.launch { graph.downloads.get(id, listOf(row.chapter)) } }, edge = edge, here = if (isBeside) Color.Transparent else ink.raised, picked = picked?.contains(row.chapter.id), onHold = { hold(row) }) {
                        val now = picked
                        if (now == null) open(row) else picked = if (row.chapter.id in now) now - row.chapter.id else now + row.chapter.id
                    }
                }
            }
            if (some != null) PickedButtons(
                some, safe.calculateBottomPadding(),
                onGet = {
                    picked = null
                    begin(graph, Wish(some.away.mapNotNullTo(HashSet()) { it.chapter.download }, null, onMobile = false), isLocal, onNotice) { graph.downloads.begin(id, it.picked, null) }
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
            )
        }
    }

    val downloads = rows.filter { it.chapter.kind == Kind.DOWNLOAD }
    /** Away at once, and off the phone when the line at the bottom is gone. */
    fun remove(some: List<ChapterRow>) = removeWithUndo(graph, some.map { it.chapter }, onNotice)
    /** Who marks chapters as read is further on, and the next ones come. */
    suspend fun setRead(some: List<Chapter>, read: Boolean) {
        library.setRead(now, some, read)
        if (read && origin != null) graph.downloads.readOn(id)
    }
    fun choose(keep: Keep, ahead: Int?, newToo: Boolean) {
        val before = origin ?: return
        graph.scope.launch {
            val over = graph.downloads.choose(id, keep, newToo, ahead = ahead)
            if (over.isNotEmpty()) onNotice(Notice(if (over.size == 1) "${over.single().label()} is out of the queue" else "${over.size} chapters are out of the queue", "Undo") { graph.scope.launch { graph.downloads.goOn(before, over) } })
        }
    }
    when (ask) {
        More.NOTHING -> {}
        More.MORE -> Sheet({ ask = More.NOTHING }) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                Heading(now.title, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                val from = origin
                if (from != null) {
                    LinkRow("Look for new chapters") {
                        ask = More.NOTHING
                        graph.scope.launch {
                            onNotice(
                                Notice(
                                    try {
                                        when (val count = graph.downloads.lookForNew(only = id, rightNow = true)) {
                                            0 -> "No new chapters"
                                            else -> countWords(count, "new chapter")
                                        }
                                    } catch (e: SourceException) {
                                        e.sourceWords()
                                    } catch (_: IOException) {
                                        "${from.sourceName} didn’t answer"
                                    },
                                ),
                            )
                        }
                    }
                    val here = downloads.filter { it.chapter.state != State.AWAY }
                    if (here.isNotEmpty()) LinkRow("Remove from this phone", more = "${countWords(here.size, "chapter")}, ${sizeWords(here.sumOf { it.chapter.bytes })}") {
                        sheet.going = null
                        ask = More.REMOVE
                    }
                    if (rows.any { statusOf(it) != null }) LinkRow("Stop its downloads", more = "What is here stays") {
                        ask = More.NOTHING
                        graph.scope.launch {
                            val waiting = graph.downloads.stop(id, forGood = true)
                            onNotice(Notice("Nothing more of ${now.title} is downloaded", "Undo") { graph.scope.launch { graph.downloads.goOn(from, waiting) } })
                        }
                    }
                }
                LinkRow("Choose chapters", more = "Or hold one in the list") {
                    ask = More.NOTHING
                    picked = emptySet()
                }
                LinkRow("Mark all chapters as read") {
                    ask = More.NOTHING
                    graph.scope.launch { setRead(rows.filter { !it.isRead }.map { it.chapter }, true) }
                }
                LinkRow("Mark all chapters as not read", more = "Yomu forgets how far you were") {
                    ask = More.NOTHING
                    graph.scope.launch { setRead(rows.map { it.chapter }, false) }
                }
                val here = downloads.filter { it.chapter.state != State.AWAY }
                LinkRow("Take it out of the library", more = if (here.isEmpty()) "The files and your place in them stay" else "Its downloads go, ${sizeWords(here.sumOf { it.chapter.bytes })}. Your place stays") {
                    ask = More.NOTHING
                    graph.scope.launch {
                        val waiting = if (from != null) graph.downloads.stop(id) else emptyList()
                        val going = if (here.isEmpty()) null else graph.downloads.removeSoon(here.map { it.chapter })
                        library.remove(id)
                        onNotice(
                            Notice("${now.title} is out of the library", "Undo", onGone = { going?.finish() }) {
                                going?.undo()
                                graph.scope.launch {
                                    library.putBack(id)
                                    graph.downloads.getBack(id, waiting)
                                }
                            },
                        )
                    }
                    onBack()
                }
            }
        }
        More.KEEP -> origin?.let { from ->
            Sheet({ ask = More.NOTHING }) {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup().padding(bottom = 24.dp)) {
                    Heading("Stay ahead", modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                    for (keep in Keep.entries) {
                        PickRow(keep.words(from.ahead), from.keep == keep, more = keep.about) {
                            ask = More.NOTHING
                            if (keep != from.keep) choose(keep, null, from.newToo)
                        }
                        val counts = Downloads.COUNTS.filter { it < rows.size || it == from.ahead }
                        if (keep == Keep.NEXT && counts.size > 1) Counts(counts, from.ahead.takeIf { from.keep == Keep.NEXT }, start = 52.dp) { count ->
                            ask = More.NOTHING
                            if (from.keep != Keep.NEXT || count != from.ahead) choose(Keep.NEXT, count, from.newToo)
                        }
                    }
                    if (from.finished != true) SwitchRow("Get new chapters too", from.newToo, more = "When they come out") { on -> graph.scope.launch { graph.downloads.followNew(id, on) } }
                }
            }
        }
        More.REMOVE -> RemoveSheet(rows, sheet.going, onChoose = { sheet.going = it }, onClose = { ask = More.NOTHING }, onRemove = { way ->
            ask = More.NOTHING
            val from = origin
            graph.scope.launch {
                val going = graph.downloads.removeSoon(way.rows.map { it.chapter }, comeBack = if (way.going == Going.LATER) way.rows.filter { !it.isRead }.mapTo(HashSet()) { it.chapter.id } else emptySet())
                val waiting = try {
                    when (way.going) {
                        Going.READ -> emptyList()
                        Going.LATER -> graph.downloads.stayAtMost(id, Removal.STAY)
                        Going.EVERYTHING -> graph.downloads.stop(id)
                    }
                } catch (_: IOException) {
                    emptyList() // The phone is too full to write that down. What goes makes room, and can still be taken back.
                }
                val after = library.origin(id).first()
                onNotice(
                    Notice("${countWords(way.rows.size, "chapter")} removed, ${sizeWords(way.bytes)}", "Undo", onGone = going::finish) {
                        going.undo()
                        graph.scope.launch { if (from != null && way.going == Going.LATER) graph.downloads.goOn(from, waiting, after) else if (waiting.isNotEmpty()) graph.downloads.getBack(id, waiting) }
                    },
                )
            }
        })
        More.DOWNLOAD -> origin?.let { from ->
            val plan = remember(rows, from, status) { Plan.of(from, rows, prefs.stayAhead, isLocal, ::statusOf) }
            HowSheet(
                plan, roomNow(graph), prefs.useMobile, onUseMobile = { on -> graph.settings.change { it.copy(useMobile = on) } },
                onTake = {
                    ask = More.NOTHING
                    start(it)
                },
                onStorage = {
                    ask = More.NOTHING
                    onStorage()
                },
                onClose = { ask = More.NOTHING }, state = sheet.how,
            )
        }
    }
    rows.firstOrNull { it.chapter.id == chosen }?.let { row ->
        Sheet({ chosen = null }) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                val chapter = row.chapter
                val waits = statusOf(row)
                fun act(what: suspend () -> Unit) {
                    chosen = null
                    graph.scope.launch { what() }
                }
                Heading(chapter.label(), modifier = Modifier.padding(horizontal = 16.dp))
                val pages = chapter.pages.takeIf { it > 0 }?.let { countWords(it, "page") }
                Text((if (chapter.kind == Kind.DOWNLOAD) listOfNotNull(chapter.title, origin?.sourceName, pages) else listOfNotNull(chapter.fileName, pages)).joinToString(", "), Type.small, ink.second, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                row.troubles().forEach { Text(it, Type.small, ink.needsYou, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
                if (chapter.kind == Kind.DOWNLOAD) {
                    val size = chapter.bytes.takeIf { it > 0 }?.let(::sizeWords)
                    if (waits != null) {
                        LinkRow("Download it next") { act { graph.downloads.first(id, listOf(chapter)) } }
                        LinkRow("Don’t download it") { act { graph.downloads.remove(listOf(chapter)) } }
                    } else if (chapter.state == State.AWAY) LinkRow("Download it", more = size) { act { graph.downloads.get(id, listOf(chapter)) } }
                    else {
                        if (chapter.state != State.READY && chapter.state != State.NEW) LinkRow("Get the missing pages again") {
                            act {
                                graph.downloads.repair(chapter)
                                chapter.download?.let { graph.downloads.retry(listOf(it)) }
                            }
                        }
                        LinkRow("Remove it from this phone", more = size?.let { "Frees $it" }) {
                            chosen = null
                            remove(listOf(row))
                        }
                    }
                }
                val before = rows.take(rows.indexOf(row) + 1).filter { !it.isRead }
                LinkRow(if (row.isRead) "Mark as not read" else "Mark as read") { act { setRead(listOf(chapter), !row.isRead) } }
                if (before.size > 1) LinkRow("Mark everything up to here as read", more = "${before.size} chapters") { act { setRead(before.map { it.chapter }, true) } }
                if (chapter.state != State.READY && chapter.state != State.AWAY) LinkRow("Look at its pages again") { act { library.lookAt(chapter.id) } }
            }
        }
    }
}

internal enum class More { NOTHING, MORE, KEEP, DOWNLOAD, REMOVE }

/** Which sheet of a series is open, and what somebody has done in it. */
@Stable
class OpenSheet {
    internal var ask by mutableStateOf(More.NOTHING)
    internal var how by mutableStateOf(HowState())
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

/** [ahead] is how many of the next ones it is. */
private fun Keep.words(ahead: Int) = when (this) {
    Keep.ALL -> "All chapters"
    Keep.NEXT -> countWords(ahead, "chapter")
    Keep.PICKED -> "Off"
}

private val Keep.about get() = when (this) {
    Keep.ALL -> "In order, the unread ones first"
    Keep.NEXT -> "Finish one and the next one downloads"
    Keep.PICKED -> "Only the chapters you choose"
}

/** The head and the bar above the first chapter. */
private const val HEAD_ITEMS = 2

@Composable
private fun Head(
    graph: Graph, series: Series, origin: Origin?, rows: List<ChapterRow>, next: ChapterRow?, waits: Status?, wide: Boolean, more: (@Composable () -> Unit)?,
    onOpen: (ChapterRow) -> Unit, onDownload: () -> Unit, onKeep: () -> Unit,
) {
    val covers = graph.library.covers
    val read = rows.count { it.isRead }
    val ready = rows.count { !it.isRead && it.chapter.state == State.READY }
    val other = rows.size - read - ready
    val bytes = rows.sumOf { if (it.chapter.state == State.AWAY) 0 else it.chapter.bytes }
    val facts = listOfNotNull(
        origin?.authors?.ifEmpty { null },
        origin?.finished?.let { if (it) "Finished" else "Ongoing" },
        origin?.sourceName,
        // What downloads take up is in the storage screen. Files have nothing else to say here.
        if (origin == null && bytes > 0) "${sizeWords(bytes)} on this phone" else null,
    )
    val counts = @Composable { modifier: Modifier ->
        Column(modifier, Arrangement.spacedBy(12.dp)) {
            ReadingBar(read, ready, other, 12.dp)
            // As wide as their words, so that they fit side by side on a small phone. With large text each has its share, and wraps in it.
            val free = other > 0 && LocalDensity.current.fontScale <= 1.3f
            Row(Modifier.fillMaxWidth(), if (free) Arrangement.SpaceBetween else Arrangement.spacedBy(12.dp)) {
                Count(read, "read", ink.read, if (free) Modifier else Modifier.weight(1f))
                Count(ready, "ready", ink.ready, if (free) Modifier else Modifier.weight(1f))
                val away = rows.count { !it.isRead && it.chapter.state == State.AWAY }
                if (other > 0) Count(other, if (away == other) "not on this phone" else if (rows.any { it.chapter.state == State.NEW }) "being checked" else "not complete", null, if (free) Modifier else Modifier.weight(1.4f))
            }
        }
    }
    val buttons = @Composable { modifier: Modifier ->
        val canGetMore = origin != null && rows.any { it.chapter.kind == Kind.DOWNLOAD && it.chapter.state == State.AWAY }
        if (next != null) {
            Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                val chapter = next.chapter
                val away = chapter.state == State.AWAY
                val pages = waits?.takeIf { !it.inMegabytes }?.done ?: 0
                val label = if (pages > 0) "Read the ${countWords(pages, "page").removePrefix("1 ")} now" else if (waits != null) "${chapter.label()} is on its way" else if (away) "Download ${chapter.lowLabel()}" else "${if (next.isStarted) "Continue" else "Read"} ${chapter.lowLabel()}"
                Button(label, Modifier.weight(1f), if (away && pages == 0) Icons.download else Icons.play, if (waits != null && pages == 0) ButtonKind.QUIET else ButtonKind.MAIN, 56.dp) { onOpen(next) }
                if (canGetMore) Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(ink.pressed).clickable(role = Role.Button, onClick = onDownload), Alignment.Center) { Icon(Icons.download, "Download more of it") }
            }
        } else if (rows.isNotEmpty()) {
            Text("You have read every chapter you have", color = ink.second, modifier = modifier.padding(bottom = 8.dp))
        }
    }
    val edge = if (wide) 32.dp else 16.dp
    Column {
        if (wide) {
            Row(Modifier.padding(start = edge, end = edge, top = if (more != null) 32.dp else 8.dp, bottom = 24.dp), Arrangement.spacedBy(24.dp)) {
                Cover(covers.picture(covers.cover(series.id), series.cover), "", Modifier.width(160.dp).aspectRatio(2 / 3f))
                Column(Modifier.weight(1f)) {
                    Row {
                        Heading(series.title, Type.screen, modifier = Modifier.weight(1f).padding(top = 8.dp), lines = 3)
                        // As far out as the buttons that stand at the edge of a screen.
                        if (more != null) Box(Modifier.offset(x = 12.dp)) { more() }
                    }
                    if (facts.isNotEmpty()) Text(facts.joinToString(". "), Type.small, ink.second, Modifier.padding(top = 4.dp), lines = 3)
                    counts(Modifier.padding(top = 20.dp))
                    buttons(Modifier.padding(top = 20.dp))
                }
            }
        } else {
            Box(Modifier.padding(start = edge, end = edge, top = if (more != null) 16.dp else 0.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Cover(covers.picture(covers.cover(series.id), series.cover), "", Modifier.width(104.dp).aspectRatio(2 / 3f))
                    // In a panel there is no row above it for the button, so the words begin below that.
                    val above = if (more != null) 40.dp else 0.dp
                    Column(Modifier.weight(1f).padding(top = above).heightIn(min = 156.dp - above), Arrangement.Bottom) {
                        Heading(series.title, Type.screen, lines = 5)
                        Column(Modifier.padding(top = 8.dp)) { for (fact in facts) Text(fact, Type.small, ink.second, lines = 2) }
                    }
                }
                if (more != null) Box(Modifier.align(Alignment.TopEnd).offset(x = 12.dp, y = (-12).dp)) { more() }
            }
            counts(Modifier.padding(start = edge, end = edge, top = 24.dp))
            buttons(Modifier.padding(start = edge, end = edge, top = 20.dp, bottom = if (origin != null) 8.dp else 24.dp))
        }
        if (origin != null) {
            LinkRow("Stay ahead", Modifier.padding(horizontal = edge - 16.dp), value = origin.keep.words(origin.ahead), onClick = onKeep)
            // The license of an open comic asks for this line, and for the way to its text.
            val browser = LocalUriHandler.current
            origin.credit?.let { credit ->
                val page = origin.licenseUrl
                Text(credit, Type.tiny, ink.third, Modifier.fillMaxWidth().then(if (page != null) Modifier.clickable(role = Role.Button) { runCatching { browser.openUri(page) } } else Modifier).padding(start = edge, end = edge, top = 4.dp, bottom = 12.dp))
            }
        }
    }
}

@Composable
private fun Count(count: Int, label: String, fill: Color?, modifier: Modifier) {
    val shape = RoundedCornerShape(4.dp)
    Row(modifier, Arrangement.spacedBy(8.dp)) {
        Box(Modifier.alignBy { it.measuredHeight }.size(12.dp, 8.dp).then(if (fill != null) Modifier.background(fill, shape) else Modifier.border(1.dp, ink.read, shape)))
        Column(Modifier.alignByBaseline()) {
            Text("$count", Type.strong)
            Text(label, Type.tiny, ink.second)
        }
    }
}

/** "The number, the name, and what about it." The same line in the series and in the reader. The mark at its end gets the chapter if it isn't here, and otherwise opens what can be done with it. */
@Composable
fun ChapterLine(
    row: ChapterRow, isHere: Boolean, modifier: Modifier = Modifier, waits: Status? = null, sourceName: String = "",
    onMore: (() -> Unit)? = null, onGet: (() -> Unit)? = null, edge: Dp = 16.dp, here: Color = ink.raised, picked: Boolean? = null, onHold: (() -> Unit)? = null, onClick: () -> Unit,
) {
    val chapter = row.chapter
    val color = if (row.isRead) ink.third else ink.ink
    Row(
        modifier.fillMaxWidth().background(if (isHere || picked == true) here else Color.Transparent)
            .then(
                if (picked != null) Modifier.toggleable(picked, role = Role.Checkbox) { onClick() }
                else Modifier.combinedClickable(role = Role.Button, onLongClick = onHold ?: onMore, onLongClickLabel = (if (onHold != null) "Choose this chapter" else "More about this chapter").takeIf { onHold != null || onMore != null }, onClick = onClick),
            )
            .heightIn(min = 64.dp).padding(start = edge, end = edge - 4.dp, top = 8.dp, bottom = 8.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterVertically,
    ) {
        if (chapter.number != null) Text(chapter.number, Type.strong, color, Modifier.widthIn(min = 32.dp))
        Column(Modifier.weight(1f)) {
            Text(chapter.title ?: chapter.label(), if (row.isRead) Type.body else Type.strong, color, lines = 2)
            val (words, wordColor) = waits?.waitWords(sourceName) ?: row.words(isChoosing = picked != null)
            if (words.isNotEmpty()) Text(words, Type.small, wordColor ?: if (row.isRead) ink.third else ink.second, lines = 2)
        }
        if (picked != null) return@Row Box(Modifier.size(48.dp), Alignment.Center) { PickMark(picked) }
        val get = onGet.takeIf { chapter.state == State.AWAY && waits == null }
        val press = get ?: onMore
        val mark = if (press == null) Modifier else Modifier.clip(CircleShape).clickable(role = Role.Button, onClickLabel = "More about this chapter".takeIf { get == null }, onClick = press)
        Box(Modifier.size(48.dp).then(mark), Alignment.Center) {
            when (chapter.state) {
                State.READY -> ReadyMark()
                State.NEW -> WaitingMark()
                State.AWAY -> when {
                    waits == null -> Icon(Icons.download, if (get != null) "Download ${chapter.lowLabel()}" else "Not on this phone", if (get != null) ink.ink else ink.second)
                    waits.why?.needsYou == true -> NeedsYouMark()
                    (waits.active || waits.why == null) && waits.done > 0 && waits.total > 0 -> ArrivingMark(waits.done.toFloat() / waits.total, description = if (waits.active) "Downloading" else "In the queue")
                    else -> WaitingMark(description = if (waits.active) "Downloading" else "In the queue")
                }
                else -> NeedsYouMark()
            }
        }
    }
}

/** How far it is and what it waits for. */
@Composable
private fun Status.waitWords(sourceName: String): Pair<String, Color?> {
    val pages = pageWords()
    val why = why
    return when {
        active -> (pages ?: "Starting") to null
        why != null -> listOfNotNull(why.words(sourceName, until), pages.takeIf { done > 0 }).joinToString(", ") to ink.needsYou.takeIf { why.needsYou }
        done > 0 -> "$pages, in the queue" to null
        else -> "In the queue" to null
    }
}

/** [isChoosing] hides the marks at the end of the line, so then the words say what is here. */
@Composable
private fun ChapterRow.words(isChoosing: Boolean): Pair<String, Color?> {
    val place = readWords()
    return when (chapter.state) {
        State.READY -> (if (place == null) "On this phone, ${countWords(chapter.pages, "page")}" else if (isChoosing) "$place, on this phone" else place) to null
        State.NEW -> (place ?: "Checking its pages") to null
        State.FLAWED -> listOfNotNull(place, troubles().firstOrNull()).joinToString(", ") to ink.needsYou
        State.BROKEN -> (if (chapter.pages == 0) "Can’t be opened" else "None of its pages can be shown") to ink.needsYou
        State.GONE -> "The file isn’t there any more" to ink.needsYou
        State.AWAY -> {
            val size = if (chapter.bytes > 0) sizeWords(chapter.bytes) else if (chapter.pages > 0) countWords(chapter.pages, "page") else null
            when {
                size != null -> listOfNotNull(place, "$size to download").joinToString(", ")
                place == null -> "Not on this phone"
                else -> if (isChoosing) "$place, not on this phone" else place
            } to null
        }
    }
}

/** What is wrong with a chapter, at most a few lines. */
internal fun ChapterRow.troubles(): List<String> = chapter.troubles()

internal fun Chapter.troubles(): List<String> {
    val notes = PageNotes.read(notes) ?: return listOf()
    val broken = notes.withIndex().filter { it.value.trouble != null && it.value.trouble != PageTrouble.FILE_ENDS }.map { (it.index + 1) to it.value.trouble!! }
    val ends = notes.lastOrNull()?.trouble == PageTrouble.FILE_ENDS
    return buildList {
        if (ends) add("The file is cut off after page ${notes.size - 1}")
        for ((what, pages) in broken.groupBy({ it.second.inShort() }, { it.first })) {
            val list = if (pages.size <= 3) pages.joinToString(", ") else "${pages.take(2).joinToString(", ")} and ${pages.size - 2} more"
            add(if (pages.size == 1) "Page $list ${what.first}" else "Pages $list ${what.second}")
        }
    }
}

/** For one page, and for more. */
private fun PageTrouble.inShort(): Pair<String, String> = when (this) {
    PageTrouble.MISSING -> "is missing" to "are missing"
    PageTrouble.TOO_LARGE -> "is too large for this phone" to "are too large for this phone"
    PageTrouble.NOT_SHOWN_HERE -> "can’t be shown on this phone" to "can’t be shown on this phone"
    else -> "is damaged" to "are damaged"
}

/** "340 MB", "5.9 GB", "38 GB" */
fun sizeWords(bytes: Long): String {
    val mb = bytes / 1_000_000.0
    return when {
        mb >= 9_950 -> "${Math.round(mb / 1000)} GB"
        mb >= 1000 -> "%.1f GB".format(java.util.Locale.ROOT, mb / 1000).replace(".0 ", " ")
        mb >= 10 -> "${Math.round(mb)} MB"
        mb >= 0.1 -> "%.1f MB".format(java.util.Locale.ROOT, mb).replace(".0 ", " ")
        else -> "${(bytes / 1000).coerceAtLeast(1)} KB"
    }
}

/** Lets a row reach the edges of the screen from inside something that keeps [by] away from them. */
internal fun Modifier.outdent(by: Dp = 16.dp): Modifier = layout { measurable, constraints ->
    val more = by.roundToPx() * 2
    val placeable = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + more, maxWidth = constraints.maxWidth + more))
    layout(constraints.maxWidth, placeable.height) { placeable.place(-more / 2, 0) }
}
