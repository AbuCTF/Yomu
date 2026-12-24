package io.github.abuctf.yomu.downloads

import android.database.sqlite.SQLiteException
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
import java.util.concurrent.atomic.AtomicBoolean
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
import kotlinx.coroutines.withTimeoutOrNull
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
        scope.launch { engine.chapters.collect { quietly { follow(it) } } }
        scope.launch { dao.count().distinctUntilChanged().collect { quietly { dropStrangers() } } }
        scope.launch { hardware.net.collect { if (it.wifi || !it.online) mobileOnce.value = false } }
    }

    suspend fun start() = ready()

    /** Downloads for as long as somebody waits for it. See [Engine.work]. */
    suspend fun work(patienceMs: Long = Long.MAX_VALUE, giveUpMs: Long = hardware.rules.giveUp): Rest {
        ready()
        return engine.work(patienceMs, giveUpMs)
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
        if (arrived.isNotEmpty() || left.isNotEmpty()) db.withTransaction {
            for (key in arrived) dao.arrived(key.place, nowWhole.getValue(key).bytes)
            left.chunked(500).forEach { dao.left(it) }
        }
        // Not before it is written. On a full phone that can fail, and then the next word from the downloader tries again.
        here = nowHere.keys
        whole = nowWhole.keys
        // The first time also for those that had arrived when the app ended, and that nobody has looked at since.
        if (arrived.isNotEmpty() || before == null) library.check()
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
        val known = dao.origin(card.key.source, card.key.series)?.seriesId ?: findHome(series.card.title, source.name).second
        val here = if (known == null) emptySet() else {
            val before = rows.chapters(known)
            val change = listing(known, before, list.chapters, 0)
            val after = (before.associateBy { it.id } + change.update.associateBy { it.id }).values + change.insert
            val going = leaving.value
            val away = after.filter { it.state == State.AWAY || it.id in going }.mapNotNullTo(HashSet()) { it.download }
            list.chapters.map { it.key }.filterTo(HashSet()) { it !in away }
        }
        Offer(source.name, series, list, here)
    }

    /** Puts the series into the library and starts to download what was chosen. Returns the id of the series. */
    suspend fun take(offer: Offer, keep: Keep, newToo: Boolean, picked: Set<ChapterKey> = emptySet(), ahead: Int = AHEAD): Long = withContext(Dispatchers.IO) {
        ready()
        val saved = written { db.withTransaction { save(offer, keep, ahead, newToo) } }
        val id = saved.series
        scope.launch { quietly { saveCover(id, offer.series.card.cover) } }
        settle(saved)
        when (keep) {
            Keep.ALL -> get(id, unreadFirst(id, away(id)))
            Keep.NEXT -> topUp(id, asked = true)
            Keep.PICKED -> get(id, away(id).filter { it.download in picked })
        }
        id
    }

    /** What isn't on the phone, or won't be in a moment. */
    private suspend fun away(seriesId: Long): List<Chapter> = leaving.value.let { going -> rows.chapters(seriesId).filter { it.state == State.AWAY || it.id in going } }

    /** What a list changed: the chapters that are [new], and the ones that have another name at their source than before. */
    private class Saved(val series: Long, val new: List<String>, val moved: Map<Long, ChapterKey>)

    /** Tells the downloader. Never inside of a transaction, because it writes into the same database, and both would wait forever. */
    private suspend fun settle(saved: Saved) {
        val wanted = saved.moved.filterValues { engine.chapters.value[it]?.state == Stage.WANTED }
        if (wanted.isNotEmpty()) get(saved.series, rows.chapters(saved.series).filter { it.id in wanted })
        dropStrangers()
    }

    private suspend fun save(offer: Offer, keep: Keep, ahead: Int, newToo: Boolean): Saved {
        val (key, series) = offer.key to offer.series
        val before = dao.origin(key.source, key.series)
        val id = before?.seriesId ?: homeOf(series.card.title, offer.sourceName)
        // Who picks a few more chapters of a series that is followed doesn't want to end that.
        val goesOn = keep == Keep.PICKED && before != null && rows.series(id)?.hidden == false
        rows.hide(id, false)
        dao.save(
            Origin(
                id, key.source, key.series, offer.sourceName, series.authors.joinToString(", "), series.finished, series.rights.credit, series.rights.licenseUrl,
                if (goesOn) before.keep else keep, if (goesOn || keep != Keep.NEXT) before?.ahead ?: ahead else ahead, if (goesOn) before.newToo else newToo, offer.list.marker, now(),
            ),
        )
        series.layout?.let { rows.guessShape(id, if (it == Layout.VERTICAL) Shape.STRIP else Shape.PAGES, it == Layout.RIGHT_TO_LEFT) }
        return save(id, offer.list)
    }

    /** A series of this title that is only in files goes on with the source. Another source keeps to itself. */
    private suspend fun homeOf(title: String, sourceName: String): Long = findHome(title, sourceName).let { (name, id) -> id ?: rows.insert(Series(key = seriesKey(name), title = name, addedAt = now())) }

    /** Under which name, and in which series if there is one already. */
    private suspend fun findHome(title: String, sourceName: String): Pair<String, Long?> {
        val names = sequenceOf(title, "$title ($sourceName)") + generateSequence(2) { it + 1 }.map { "$title ($sourceName $it)" }
        for (name in names) {
            val there = rows.seriesByKey(seriesKey(name)) ?: return name to null
            if (dao.origin(there.id) == null) return name to there.id
        }
        error("names never end")
    }

    private suspend fun save(seriesId: Long, list: ChapterList): Saved {
        val before = rows.chapters(seriesId)
        val change = listing(seriesId, before, list.chapters, now())
        for (row in change.delete) rows.deleteChapter(row.id)
        if (change.update.isNotEmpty()) rows.update(change.update)
        if (change.insert.isNotEmpty()) rows.insert(change.insert)
        val old = before.associateBy { it.id }
        val moved = change.update.mapNotNull { row -> old[row.id]?.takeIf { it.place != row.place }?.download?.let { row.id to it } }.toMap()
        return Saved(seriesId, change.insert.map { it.place }, moved)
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
        val ids = chapters.map { it.id }
        changing.withLock {
            stay(ids)
            written { ids.chunked(500).forEach { dao.drop(it, false) } }
            engine.add(chapters.mapNotNull { it.label(series) })
        }
    }

    /** Only one at a time takes chapters away or asks for them, so that the last word counts. */
    private val changing = Mutex()

    /** Somebody wants them after all, before they were really gone. */
    private fun stay(ids: List<Long>) = _leaving.update { it - ids.toSet() }

    private suspend fun unreadFirst(seriesId: Long, chapters: List<Chapter>): List<Chapter> {
        val read = rows.chapterRows(seriesId).first().filter { it.isRead }.mapTo(HashSet()) { it.chapter.id }
        return chapters.sortedBy { it.id in read }
    }

    /** The next [count] chapters after the last one that was read. */
    private suspend fun next(seriesId: Long, count: Int): List<Chapter> =
        rows.chapterRows(seriesId).first().let { all -> all.drop(all.indexOfLast { it.isRead } + 1) }.filter { !it.isRead }.take(count).map { it.chapter }

    /** Sees to it that the next chapters that aren't read yet are here, or on their way. What was removed only comes back if somebody has [asked] for it. */
    private suspend fun topUp(seriesId: Long, asked: Boolean = false) {
        val origin = dao.origin(seriesId) ?: return
        val going = leaving.value
        get(
            seriesId,
            next(seriesId, origin.ahead).filter {
                val stage = engine.chapters.value[it.download]?.state
                asked && it.id in going || it.state == State.AWAY && (asked || !it.dropped) && (stage == null || stage == Stage.MISSING)
            },
        )
    }

    /**
     * What was read and then removed comes back only with [again], for a button that has counted it.
     * Who wants fewer than before doesn't get the others any more: what the choice before had asked for, and what hasn't begun yet, is returned and doesn't come.
     */
    suspend fun choose(seriesId: Long, keep: Keep, newToo: Boolean, again: Boolean = false, ahead: Int? = null): List<Chapter> {
        ready()
        val before = dao.origin(seriesId) ?: return emptyList()
        val asked = asked(before)
        written {
            db.withTransaction {
                dao.choose(seriesId, keep, newToo)
                if (ahead != null) dao.ahead(seriesId, ahead)
            }
        }
        val still = dao.origin(seriesId)?.let { asked(it) }.orEmpty().mapTo(HashSet()) { it.id }
        val over = changing.withLock {
            // They aren't dropped: they come when it is their turn, or when somebody asks for them.
            asked.filter { it.id !in still && engine.chapters.value[it.download]?.let { now -> now.state == Stage.WANTED && now.done == 0 } == true }.also { all -> engine.delete(all.mapNotNull { it.download }) }
        }
        when (keep) {
            Keep.ALL -> {
                val going = leaving.value
                val read = rows.chapterRows(seriesId).first().filter { it.isRead }.mapTo(HashSet()) { it.chapter.id }
                get(seriesId, away(seriesId).filter { again || it.id !in read || !it.dropped && it.id !in going }.sortedBy { it.id in read })
            }
            Keep.NEXT -> topUp(seriesId, asked = true)
            Keep.PICKED -> {}
        }
        return over
    }

    /** The chapters that come because of what was chosen for the whole series. Nobody asked for one of them by itself. */
    private suspend fun asked(origin: Origin): List<Chapter> = when (origin.keep) {
        Keep.ALL -> rows.chapters(origin.seriesId)
        Keep.NEXT -> next(origin.seriesId, origin.ahead)
        Keep.PICKED -> emptyList()
    }

    /** Only for what comes from now on. Nothing starts because of it. */
    suspend fun followNew(seriesId: Long, yes: Boolean) {
        val origin = dao.origin(seriesId) ?: return
        written { dao.choose(seriesId, origin.keep, yes) }
    }

    // Reading

    /** Somebody opened this chapter. The next ones go before everything else, so that they are ready in time. */
    suspend fun reading(seriesId: Long, chapterId: Long) {
        stay(listOf(chapterId))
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

    /** Who has a chapter open. When a reader lets go of one, the next reader can have it already. */
    private val holders = HashMap<ChapterKey, HashSet<Any>>()

    /** The reader has it open, as [loaded]. What is missing goes first, and what is there can be read already. "Only on Wi-Fi" holds for it as well. */
    suspend fun open(chapter: Chapter, loaded: Any) {
        val key = chapter.download ?: return
        synchronized(holders) { holders.getOrPut(key, ::HashSet) += loaded }
        ready()
        val label = chapter.label(rows.series(chapter.seriesId) ?: return) ?: return
        changing.withLock {
            stay(listOf(chapter.id))
            written { dao.drop(listOf(chapter.id), false) }
            engine.open(label, onMobile = false)
        }
        // It was closed before the downloader had heard that it is open.
        if (isFree(key)) engine.close(key)
    }

    private fun isFree(key: ChapterKey) = synchronized(holders) { key !in holders }

    fun close(chapter: Chapter, loaded: Any) {
        val key = chapter.download ?: return
        synchronized(holders) { holders[key]?.let { if (it.remove(loaded) && it.isEmpty()) holders -= key } }
        if (isFree(key)) scope.launch { quietly { if (isFree(key)) engine.close(key) } }
    }

    // New chapters

    private val looking = Mutex()

    /**
     * Asks the sources for new chapters, each one at most every few hours unless someone wants to know [rightNow].
     * Returns how many there are. For [only] one series it throws what its source throws.
     */
    suspend fun lookForNew(only: Long? = null, rightNow: Boolean = false): Int = looking.withLock {
        ready()
        var count = 0
        // Whoever doesn't answer for one series won't for the next one, and each time takes a while.
        val silent = HashSet<String>()
        for (origin in dao.origins()) {
            if (only != null && origin.seriesId != only || !rightNow && now() - origin.lookedAt in 0 until LOOK_EVERY) continue
            if (rows.series(origin.seriesId)?.hidden != false || origin.source in silent) continue
            count += try {
                lookForNew(origin)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (only != null) throw e
                // The server is off, or the phone offline. The next time, then.
                if (e is IOException) silent += origin.source
                0
            }
        }
        count
    }

    private suspend fun lookForNew(origin: Origin): Int {
        val source = sources[origin.source] ?: throw SourceException(Problem.SIGN_IN, "${origin.sourceName} isn’t connected any more")
        val line = hardware.net.value
        if (if (source.limits.local) !line.wifi else !line.online) throw IOException("offline")
        // With the marker the source says nothing if its list is the same. But a file that is gone could come from it again.
        val marker = origin.marker.takeIf { rows.chapters(origin.seriesId).none { it.kind != Kind.DOWNLOAD && (it.state == State.GONE || it.state == State.BROKEN) } }
        var list: ChapterList? = null
        withTimeoutOrNull(LIST_MS) {
            list = withContext(Dispatchers.IO) { source.chapters(SeriesKey(origin.source, origin.series), marker) }
            true
        } ?: throw IOException("too slow")
        val found = list?.takeIf { it.chapters.isNotEmpty() }
        var saved: Saved? = null
        written {
            db.withTransaction {
                // Someone may have chosen something else in the meantime.
                val latest = dao.origin(origin.seriesId) ?: return@withTransaction
                // Without a single chapter something is wrong over there. Nothing is thrown away because of that.
                if (found != null) saved = save(origin.seriesId, found)
                dao.save(latest.copy(lookedAt = now(), marker = if (found == null) latest.marker else found.marker))
            }
        }
        saved?.let { settle(it) }
        val places = saved?.new.orEmpty().toHashSet()
        // One that was gone from the list for a while and is back isn't new to someone who has read it.
        val new = if (places.isEmpty()) emptyList() else rows.chapterRows(origin.seriesId).first().filter { it.chapter.place in places && !it.isRead }.map { it.chapter }
        val latest = dao.origin(origin.seriesId) ?: return 0
        if (latest.newToo) when (latest.keep) {
            Keep.ALL -> get(origin.seriesId, new)
            Keep.NEXT -> topUp(origin.seriesId)
            Keep.PICKED -> {}
        }
        return new.size
    }

    // Taking away

    /** Takes them off the phone, or out of the queue. What was read of them stays. */
    suspend fun remove(chapters: List<Chapter>) {
        ready()
        changing.withLock { removeNow(chapters) }
    }

    private suspend fun removeNow(chapters: List<Chapter>) {
        val downloads = chapters.filter { it.kind == Kind.DOWNLOAD }
        suspend fun note() {
            downloads.map { it.id }.chunked(500).forEach { dao.drop(it, true) }
            downloads.map { it.seriesId }.distinct().forEach { dao.forgetMarker(it) }
        }
        val keys = downloads.mapNotNull { it.download }
        try {
            note()
        } catch (_: SQLiteException) {
            // The phone is so full that not even this fits. Then the room comes first.
            engine.delete(keys)
            return written { note() }
        }
        engine.delete(keys)
    }

    private val _leaving = MutableStateFlow<Set<Long>>(emptySet())

    /** Chapters that are gone for whoever looks, and really gone once nobody can take that back any more. */
    val leaving: StateFlow<Set<Long>> = _leaving

    inner class Leaving(private val chapters: List<Chapter>) {
        private val ids = chapters.map { it.id }
        private val isOver = AtomicBoolean()

        init {
            _leaving.update { it + ids }
            // The line with "Undo" can go without a word, together with the screen it was on.
            scope.launch {
                delay(UNDO_MS)
                finish()
            }
        }

        fun undo() {
            if (isOver.compareAndSet(false, true)) stay(ids)
        }

        fun finish() {
            if (!isOver.compareAndSet(false, true)) return
            scope.launch {
                quietly {
                    ready()
                    // Without the ones that somebody has opened or asked for since.
                    changing.withLock { removeNow(chapters.filter { it.id in leaving.value }) }
                }
                // The rows say so themselves a moment later.
                delay(1000)
                stay(ids)
            }
        }
    }

    /** Takes them away as soon as [Leaving.finish] is called. If the app is closed before that, they stay. */
    fun removeSoon(chapters: List<Chapter>) = Leaving(chapters)

    /** What is on its way of this series doesn't come. What is here stays. With [forGood] nothing more comes by itself later on. Returns what was on its way. */
    suspend fun stop(seriesId: Long, forGood: Boolean = false): List<Chapter> {
        ready()
        changing.withLock {
            val waiting = rows.chapters(seriesId).filter { engine.chapters.value[it.download]?.state == Stage.WANTED }
            // Or the next look for new chapters would bring them back.
            written {
                waiting.map { it.id }.chunked(500).forEach { dao.drop(it, true) }
                if (forGood) dao.choose(seriesId, Keep.PICKED, false)
            }
            engine.delete(waiting.mapNotNull { it.download })
            return waiting
        }
    }

    /** Everything that hasn't arrived. What comes back is for [get], if somebody didn't mean it. */
    suspend fun stopAll(): List<Pair<Long, List<Chapter>>> = origins.first().map { it.seriesId to stop(it.seriesId) }.filter { it.second.isNotEmpty() }

    /** Takes back a [stop] for good, or that somebody has chosen fewer. */
    suspend fun goOn(before: Origin, waiting: List<Chapter>) {
        written {
            db.withTransaction {
                dao.choose(before.seriesId, before.keep, before.newToo)
                dao.ahead(before.seriesId, before.ahead)
            }
        }
        get(before.seriesId, waiting)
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
    } catch (_: SQLiteException) {
        // The same, said by the database.
    }

    /** The database has its own word for a full phone, and everybody else says [IOException]. */
    private suspend fun <T> written(block: suspend () -> T): T = try {
        block()
    } catch (e: SQLiteException) {
        throw IOException(e)
    }

    companion object {
        /** "Keep the next 20 ready", as long as nobody has chosen another number. */
        const val AHEAD = 20

        /** The numbers to choose from. */
        val COUNTS = listOf(5, 10, 20, 50, 100)

        /** As many as go before everything else while someone reads. */
        const val NEXT_UP = 5
        private const val LOOK_EVERY = 6 * 3_600_000L

        /** A catalog on a slow server can have many pages. */
        private const val LIST_MS = 2 * 60_000L

        /** Longer than any line at the bottom stays. */
        const val UNDO_MS = 30_000L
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
