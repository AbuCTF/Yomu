package io.github.abuctf.yomu.downloads

import androidx.room.withTransaction
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.DownloadedPage
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Library
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.Prefs
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.canDecode
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import yomu.comic.ImageSize
import yomu.comic.Shape
import yomu.comic.imageSize
import yomu.comic.seriesKey
import yomu.engine.Archive
import yomu.engine.Clock
import yomu.engine.Disk
import yomu.engine.Engine
import yomu.engine.Fetcher
import yomu.engine.Flaw
import yomu.engine.Label
import yomu.engine.Ledger
import yomu.engine.Net
import yomu.engine.Reply
import yomu.engine.Rest
import yomu.engine.Rules
import yomu.engine.State as Stage
import yomu.engine.Status
import yomu.source.ChapterKey
import yomu.source.ChapterList
import yomu.source.Layout
import yomu.source.PageRef
import yomu.source.Problem
import yomu.source.Series as OfferedSeries
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.source.SourceException

/** What a source has of a series, for someone to choose from. [here] are its chapters that need no download, by their names at the source. */
class Offer(val sourceName: String, val series: OfferedSeries, val list: ChapterList, val here: Set<ChapterKey>) {
    val key: SeriesKey get() = series.card.key
}

/** The parts of a phone that a test brings its own ones for. */
class Hardware(val net: StateFlow<Net>, val clock: Clock, val disk: Disk, val folder: File, val boot: Int, val fetcher: Fetcher, val rules: Rules = Rules())

/**
 * Brings the downloader together with the library.
 *
 * The downloader knows which pages of which chapter are on the phone. The library knows the series, their chapters and
 * what was read. A chapter is ready when the downloader has all of it, and Yomu has looked at every page of it after that.
 */
class Downloads(
    private val db: Db,
    private val library: Library,
    val sources: Sources,
    prefs: StateFlow<Prefs>,
    private val scope: CoroutineScope,
    private val hardware: Hardware,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.downloads()
    private val rows = db.library()
    private val clock = hardware.clock

    /** Someone said yes to mobile data this once. It ends when the phone is on another network. */
    val mobileOnce = MutableStateFlow(false)

    /** The downloader stays off a connection that costs something, so to say yes means to tell it that this one doesn't. */
    private val net: StateFlow<Net> = combine(hardware.net, prefs, mobileOnce) { net, chosen, once -> net.copy(metered = net.metered && chosen.onlyWifi && !once) }
        .stateIn(scope, SharingStarted.Eagerly, hardware.net.value.let { it.copy(metered = it.metered && prefs.value.onlyWifi) })

    val engine = Engine(
        disk = hardware.disk,
        ledger = object : Ledger {
            override fun all() = dao.notes().associate { it.key to it.value }
            override fun write(changes: Map<String, String?>) = dao.change(changes)
        },
        fetcher = hardware.fetcher,
        source = sources::get,
        net = net,
        settings = MutableStateFlow(yomu.engine.Settings(nextUpOnMobile = false)),
        clock = clock,
        boot = hardware.boot,
        canShow = { bytes -> imageSize(bytes)?.let { canDecode(bytes, it) } ?: false },
        openArchive = { path -> ComicArchive(File(hardware.folder, path)) },
        rules = hardware.rules,
        onError = { android.util.Log.w("Yomu", "the downloader: ${it.javaClass.simpleName}") },
    )

    val status: StateFlow<Map<ChapterKey, Status>> get() = engine.chapters

    fun origin(seriesId: Long): Flow<Origin?> = dao.originFlow(seriesId)
    val origins: Flow<List<Origin>> = dao.originsFlow()

    // Starting

    private val starting = Mutex()
    private var isStarted = false

    /** Everything below waits for this. Before it, nobody knows which servers there are. */
    private suspend fun ready() = starting.withLock {
        if (isStarted) return@withLock
        sources.load()
        engine.start()
        isStarted = true
        library.onBadDownload = { chapter -> scope.launch { quietly { repairOnce(chapter) } } }
        scope.launch { engine.chapters.collect(::follow) }
        scope.launch { dao.count().distinctUntilChanged().collect { quietly { dropStrangers() } } }
        scope.launch { hardware.net.collect { if (it.wifi || !it.online) mobileOnce.value = false } }
    }

    suspend fun start() = ready()

    /** Downloads for as long as somebody waits for it. See [Engine.work]. */
    suspend fun work(patienceMs: Long = Long.MAX_VALUE): Rest {
        ready()
        return engine.work(patienceMs)
    }

    // What the downloader says, written into the library

    /** What was here the last time, and of that what had nothing to repair. */
    private var here: Set<ChapterKey>? = null
    private var whole: Set<ChapterKey> = emptySet()

    private suspend fun follow(all: Map<ChapterKey, Status>) {
        val before = here
        val nowHere = all.filterValues { it.state == Stage.READY }
        val nowWhole = nowHere.filterValues { it.toFix == 0 }
        val arrived: Collection<ChapterKey>
        val left: Collection<String>
        if (before == null) {
            // At the start: whatever happened since the two last spoke.
            val known = dao.chapters()
            arrived = known.filter { it.state == State.AWAY || it.state == State.GONE }.mapNotNull { it.download }.filter { it in nowWhole }
            left = known.filter { it.state != State.AWAY && it.download !in nowHere }.map { it.place }
        } else {
            // One that was repaired is looked at again.
            arrived = nowWhole.keys - whole
            left = (before - nowHere.keys).map { it.place }
        }
        here = nowHere.keys
        whole = nowWhole.keys
        if (arrived.isEmpty() && left.isEmpty()) return
        db.withTransaction {
            for (key in arrived) dao.arrived(key.place, nowWhole.getValue(key).bytes)
            left.chunked(500).forEach { dao.left(it) }
        }
        if (arrived.isNotEmpty()) library.check()
    }

    /** What the library doesn't know any more: a file took the place of the chapter, or its source doesn't have it. */
    private suspend fun dropStrangers() {
        // In this order. A chapter is in the library before the downloader hears of it.
        val all = engine.chapters.value.keys
        val places = dao.places().toHashSet()
        val strangers = all.filter { it.place !in places }
        if (strangers.isNotEmpty()) engine.delete(strangers)
    }

    private val repaired = HashSet<ChapterKey>()

    /** All its pages were there, and then one couldn't be opened after all. The downloader gets it again, unless it knows that there is no better one. */
    private suspend fun repairOnce(chapter: Chapter) {
        val key = chapter.download ?: return
        val status = engine.chapters.value[key] ?: return
        if (status.gaps + status.flawed > 0 || !synchronized(repaired) { repaired.add(key) }) return
        engine.verify(listOf(key))
    }

    /** For the reader and for the look at every page. A page without a file isn't here yet, or never will be. */
    fun pages(place: String): List<DownloadedPage> = downloadAt(place)?.let(engine::pages).orEmpty().map { page ->
        DownloadedPage(page.path?.let { File(hardware.folder, it) }, if (page.width > 0 && page.height > 0) ImageSize(page.width, page.height) else null, isGone = page.flaw == Flaw.GONE)
    }

    /** What the downloader says about one chapter. Null if it doesn't know it. */
    fun progress(chapter: Chapter): Flow<Status?> = chapter.download.let { key -> status.map { it[key] }.distinctUntilChanged() }

    /** Bytes that are left on the phone. Not on the main thread. */
    fun free(): Long = hardware.disk.free()

    suspend fun signedIn(sourceId: String) {
        ready()
        engine.signedIn(sourceId)
    }

    // Choosing

    /** Asks the source what there is. Throws what a source throws. */
    suspend fun look(card: SeriesCard): Offer = withContext(Dispatchers.IO) {
        ready()
        val source = sources[card.key.source] ?: throw SourceException(Problem.SIGN_IN, "Sign in to this server again")
        val series = source.series(card.key).let { found ->
            // Some catalogs don't repeat the title, or the cover, when the series itself is opened.
            found.copy(card = found.card.copy(title = card.title.ifBlank { found.card.title }, cover = found.card.cover ?: card.cover))
        }
        if (!series.rights.mayDownload) throw SourceException(Problem.NOT_ALLOWED, "Its maker hasn’t said that it may be downloaded")
        val list = source.chapters(card.key) ?: ChapterList(emptyList())
        if (list.chapters.isEmpty()) throw SourceException(Problem.GONE, "There are no chapters to download")
        val known = dao.origin(card.key.source, card.key.series)?.seriesId ?: rows.seriesByKey(seriesKey(series.card.title))?.id
        val here = if (known == null) emptySet() else {
            val before = rows.chapters(known)
            val change = listing(known, before, list.chapters, 0)
            val after = (before.associateBy { it.id } + change.update.associateBy { it.id }).values + change.insert
            val away = after.filter { it.state == State.AWAY }.mapNotNullTo(HashSet()) { it.download }
            list.chapters.map { it.key }.filterTo(HashSet()) { it !in away }
        }
        Offer(source.name, series, list, here)
    }

    /** Puts the series into the library and starts to download what was chosen. Returns the id of the series. */
    suspend fun take(offer: Offer, keep: Keep, newToo: Boolean, picked: Set<ChapterKey> = emptySet()): Long = withContext(Dispatchers.IO) {
        ready()
        val id = db.withTransaction { save(offer, keep, newToo) }
        scope.launch { saveCover(id, offer.series.card.cover) }
        val away = rows.chapters(id).filter { it.state == State.AWAY }
        when (keep) {
            Keep.ALL -> get(id, unreadFirst(id, away))
            Keep.NEXT -> topUp(id)
            Keep.PICKED -> get(id, away.filter { it.download in picked })
        }
        id
    }

    private suspend fun save(offer: Offer, keep: Keep, newToo: Boolean): Long {
        val (key, series) = offer.key to offer.series
        val before = dao.origin(key.source, key.series)
        val id = before?.seriesId ?: homeOf(series.card.title, offer.sourceName)
        rows.hide(id, false)
        dao.save(
            Origin(
                id, key.source, key.series, offer.sourceName, series.authors.joinToString(", "), series.finished, series.rights.credit, series.rights.licenseUrl,
                keep, newToo, offer.list.marker, now(),
            ),
        )
        series.layout?.let { rows.guessShape(id, if (it == Layout.VERTICAL) Shape.STRIP else Shape.PAGES, it == Layout.RIGHT_TO_LEFT) }
        save(id, offer.list)
        return id
    }

    /** A series of this title that is only in files goes on with the source. Another source keeps to itself. */
    private suspend fun homeOf(title: String, sourceName: String): Long {
        val names = sequenceOf(title, "$title ($sourceName)") + generateSequence(2) { it + 1 }.map { "$title ($sourceName $it)" }
        for (name in names) {
            val there = rows.seriesByKey(seriesKey(name)) ?: return rows.insert(Series(key = seriesKey(name), title = name, addedAt = now()))
            if (dao.origin(there.id) == null) return there.id
        }
        error("names never end")
    }

    /** Returns the chapters that are new. */
    private suspend fun save(seriesId: Long, list: ChapterList): List<String> {
        val change = listing(seriesId, rows.chapters(seriesId), list.chapters, now())
        for (row in change.delete) rows.deleteChapter(row.id)
        if (change.update.isNotEmpty()) rows.update(change.update)
        if (change.insert.isNotEmpty()) rows.insert(change.insert)
        return change.insert.map { it.place }
    }

    private suspend fun saveCover(seriesId: Long, cover: PageRef?) {
        if (cover == null || rows.series(seriesId)?.coverOf == 0L) return
        val bytes = picture(cover) ?: return
        if (library.covers.saveCover(seriesId, bytes)) rows.coverChanged(seriesId, 0)
    }

    /** A small picture from a source, or null if it doesn't come. */
    suspend fun picture(ref: PageRef): ByteArray? = withContext(Dispatchers.IO) { (hardware.fetcher.get(ref) as? Reply.Body)?.bytes?.takeIf { it.size < 12 shl 20 } }

    /** Asks for chapters, in this order. */
    suspend fun get(seriesId: Long, chapters: List<Chapter>) {
        if (chapters.isEmpty()) return
        ready()
        val series = rows.series(seriesId) ?: return
        chapters.map { it.id }.chunked(500).forEach { dao.drop(it, false) }
        engine.add(chapters.mapNotNull { it.label(series) })
    }

    private suspend fun unreadFirst(seriesId: Long, chapters: List<Chapter>): List<Chapter> {
        val read = rows.chapterRows(seriesId).first().filter { it.isRead }.mapTo(HashSet()) { it.chapter.id }
        return chapters.sortedBy { it.id in read }
    }

    /** Sees to it that the next [AHEAD] chapters that aren't read yet are here, or on their way. */
    private suspend fun topUp(seriesId: Long) {
        val next = rows.chapterRows(seriesId).first().let { all -> all.drop(all.indexOfLast { it.isRead } + 1) }.filter { !it.isRead }.take(AHEAD).map { it.chapter }
        get(seriesId, next.filter { it.state == State.AWAY && !it.dropped && engine.chapters.value[it.download]?.state.let { stage -> stage == null || stage == Stage.MISSING } })
    }

    suspend fun choose(seriesId: Long, keep: Keep, newToo: Boolean) {
        dao.choose(seriesId, keep, newToo)
        val away = rows.chapters(seriesId).filter { it.state == State.AWAY }
        when (keep) {
            Keep.ALL -> get(seriesId, unreadFirst(seriesId, away))
            Keep.NEXT -> topUp(seriesId)
            Keep.PICKED -> {}
        }
    }

    // Reading

    /** Somebody opened this chapter. The next ones go before everything else, so that they are ready in time. */
    suspend fun reading(seriesId: Long, chapterId: Long) {
        val origin = dao.origin(seriesId) ?: return
        ready()
        val series = rows.series(seriesId) ?: return
        if (origin.keep == Keep.NEXT) topUp(seriesId)
        val after = rows.chapterRows(seriesId).first().dropWhile { it.chapter.id != chapterId }.drop(1).filter { !it.isRead }.take(NEXT_UP).map { it.chapter }
        val wanted = after.filter { row ->
            val stage = engine.chapters.value[row.download]?.state
            // Who picked chapters one by one doesn't get others by themselves.
            row.state == State.AWAY && (stage == Stage.WANTED || stage == null && !row.dropped && origin.keep != Keep.PICKED)
        }
        engine.nextUp(wanted.mapNotNull { it.label(series) })
    }

    /** The reader has it open. What is missing goes first, and what is there can be read already. "Only on Wi-Fi" holds for it as well. */
    suspend fun open(chapter: Chapter) {
        ready()
        val label = chapter.label(rows.series(chapter.seriesId) ?: return) ?: return
        dao.drop(listOf(chapter.id), false)
        engine.open(label, onMobile = false)
    }

    fun close(chapter: Chapter) {
        val key = chapter.download ?: return
        scope.launch { quietly { engine.close(key) } }
    }

    // New chapters

    private val looking = Mutex()

    /** Asks the sources for new chapters, each one at most every few hours unless someone wants to know [rightNow]. Returns how many there are. */
    suspend fun lookForNew(only: Long? = null, rightNow: Boolean = false): Int = looking.withLock {
        ready()
        var count = 0
        for (origin in dao.origins()) {
            if (only != null && origin.seriesId != only || !rightNow && now() - origin.lookedAt in 0 until LOOK_EVERY) continue
            if (rows.series(origin.seriesId)?.hidden != false) continue
            count += try {
                lookForNew(origin)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The server is off, or the phone offline. The next time, then.
                if (only != null) throw IOException("${origin.sourceName} didn’t answer")
                0
            }
        }
        count
    }

    private suspend fun lookForNew(origin: Origin): Int {
        val source = sources[origin.source] ?: return 0
        val line = hardware.net.value
        if (if (source.limits.local) !line.wifi else !line.online) throw IOException("offline")
        val list = withContext(Dispatchers.IO) { withTimeout(60_000) { source.chapters(SeriesKey(origin.source, origin.series), origin.marker) } }
        var new = emptyList<String>()
        db.withTransaction {
            // Someone may have chosen something else in the meantime.
            val latest = dao.origin(origin.seriesId) ?: return@withTransaction
            // Without a single chapter something is wrong over there. Nothing is thrown away because of that.
            if (list != null && list.chapters.isNotEmpty()) new = save(origin.seriesId, list)
            dao.save(latest.copy(lookedAt = now(), marker = if (list == null || list.chapters.isEmpty()) latest.marker else list.marker))
        }
        val latest = dao.origin(origin.seriesId) ?: return 0
        if (latest.newToo) when (latest.keep) {
            Keep.ALL -> get(origin.seriesId, new.chunked(500).flatMap { dao.chaptersAt(it) }.sortedBy { it.position })
            Keep.NEXT -> topUp(origin.seriesId)
            Keep.PICKED -> {}
        }
        return new.size
    }

    // Taking away

    /** Takes them off the phone, or out of the queue. What was read of them stays. */
    suspend fun remove(chapters: List<Chapter>) {
        ready()
        val downloads = chapters.filter { it.kind == Kind.DOWNLOAD }
        downloads.map { it.id }.chunked(500).forEach { dao.drop(it, true) }
        downloads.map { it.seriesId }.distinct().forEach { dao.forgetMarker(it) }
        engine.delete(downloads.mapNotNull { it.download })
    }

    private val _leaving = MutableStateFlow<Set<Long>>(emptySet())

    /** Chapters that are gone for whoever looks, and really gone once nobody can take that back any more. */
    val leaving: StateFlow<Set<Long>> = _leaving

    inner class Leaving(private val chapters: List<Chapter>) {
        private val ids = chapters.map { it.id }
        private var isOver = false

        init {
            _leaving.update { it + ids }
        }

        fun undo() = end {}
        fun finish() = end { scope.launch { quietly { remove(chapters) } } }

        private fun end(what: () -> Unit) {
            if (isOver) return
            isOver = true
            what()
            // The rows say so themselves a moment later.
            scope.launch {
                delay(1000)
                _leaving.update { it - ids.toSet() }
            }
        }
    }

    /** Takes them away as soon as [Leaving.finish] is called. If the app is closed before that, they stay. */
    fun removeSoon(chapters: List<Chapter>) = Leaving(chapters)

    /** Nothing more of this series is downloaded. What is here stays. Returns what was on its way. */
    suspend fun stop(seriesId: Long): List<Chapter> {
        ready()
        val waiting = rows.chapters(seriesId).filter { engine.chapters.value[it.download]?.state == Stage.WANTED }
        engine.delete(waiting.mapNotNull { it.download })
        return waiting
    }

    /** These come first, before everything that somebody isn't reading right now. */
    suspend fun first(seriesId: Long, chapters: List<Chapter>) {
        get(seriesId, chapters)
        engine.first(chapters.mapNotNull { it.download })
    }

    /** Somebody pressed Retry, and doesn't want to hear of any wait. */
    suspend fun retry(chapters: Collection<ChapterKey>) {
        ready()
        engine.retry(chapters)
    }

    suspend fun pause(yes: Boolean) {
        ready()
        engine.pause(yes)
    }

    /** Reads every page of it again, and gets what is damaged or missing. */
    suspend fun repair(chapter: Chapter) {
        ready()
        engine.verify(listOf(chapter.download ?: return))
    }

    private suspend fun quietly(block: suspend () -> Unit) = try {
        block()
    } catch (_: IOException) {
        // The phone is full. The downloader says so itself, where the downloads are.
    }

    companion object {
        /** "Keep the next 20 ready" */
        const val AHEAD = 20

        /** As many as go before everything else while someone reads. */
        const val NEXT_UP = 5
        private const val LOOK_EVERY = 6 * 3_600_000L
    }
}

internal fun Chapter.label(series: Series): Label? = download?.let { Label(it, series.title, title.orEmpty(), number) }

/** A chapter that came as one file. */
private class ComicArchive(file: File) : Archive {
    private val comic = yomu.sources.cbz.openComic(file)
    override val pages = comic.pages.map { it.name }

    /** Null for a page that is damaged in the file. */
    override fun read(index: Int): ByteArray? = try {
        comic.open(comic.pages[index]).use { it.readBytes() }
    } catch (_: java.util.zip.ZipException) {
        null
    } catch (_: java.io.EOFException) {
        null
    }

    override fun close() = comic.close()
}
