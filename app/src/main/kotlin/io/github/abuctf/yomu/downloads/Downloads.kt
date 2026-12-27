package io.github.abuctf.yomu.downloads

import android.database.sqlite.SQLiteException
import android.os.SystemClock
import androidx.room.withTransaction
import io.github.abuctf.yomu.Ask
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.DownloadedPage
import io.github.abuctf.yomu.data.GATHER
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Library
import io.github.abuctf.yomu.data.Note
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.Parting
import io.github.abuctf.yomu.data.Prefs
import io.github.abuctf.yomu.data.Purpose
import io.github.abuctf.yomu.data.ReadHere
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.Waiting
import io.github.abuctf.yomu.data.canDecode
import io.github.abuctf.yomu.data.details
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.data.place
import io.github.abuctf.yomu.data.unread
import io.github.abuctf.yomu.data.with
import io.github.abuctf.yomu.key
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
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
import yomu.engine.Half
import yomu.engine.Label
import yomu.engine.Lane
import yomu.engine.Ledger
import yomu.engine.Net
import yomu.engine.Reply
import yomu.engine.Rest
import yomu.engine.Rules
import yomu.engine.State as Stage
import yomu.engine.Status
import yomu.engine.Why
import yomu.engine.id
import yomu.source.ArchiveRef
import yomu.source.ChapterKey
import yomu.source.ChapterList
import yomu.source.Layout
import yomu.source.PageRef
import yomu.source.Problem
import yomu.source.Series as OfferedSeries
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.source.SourceException
import yomu.source.whole
import yomu.sources.catalog.Genres

/**
 * What a source has of a series, for someone to choose from. [here] are its chapters that need no download, by their names at the source, and [read] the ones that were read.
 * [place] is where somebody is in that list.
 * [home] is the series in the library if it is there already, and [before] what was chosen for it.
 */
class Offer(val sourceName: String, val series: OfferedSeries, val list: ChapterList, val here: Set<ChapterKey>, val read: Set<ChapterKey> = emptySet(), val place: Int = 0, val home: Long? = null, val before: Origin? = null) {
    val key: SeriesKey get() = series.card.key
}

/** What somebody has chosen for a whole series, next to the [count] chapters that come right now. If it isn't [isSeen], they weren't asked for anything but these, and the rest is from before. */
class Choice(val keep: Keep, val newToo: Boolean, val count: Int, val isSeen: Boolean = true)

/** What came of a choice for a whole series: the chapters that don't come any more, and the ones that come now and didn't before. Those that only [waited] for their comic to go on don't come then either. */
class Chosen(val gone: List<Chapter>, val added: List<Chapter>, val waited: List<Chapter> = emptyList())

/** What somebody means to do with the comic that is called [key], and which of its chapters are put aside because of it: by their ids, see [Chapter.aside]. */
class Meant internal constructor(internal val key: String, internal val purpose: Purpose?, internal val aside: Map<Long, Int>) {
    val aim: Aim get() = purpose?.aim ?: Aim.READING
}

/**
 * What [Downloads.aim] has changed: these are [gone] from the line, and others were [added]. Before it was as in [was]. [newToo] is null if it has nothing to do with whether new chapters come, or else what was chosen for that.
 * If the comic [waited] as in [Waiting], nothing of it comes before somebody asks for it.
 */
class Aimed(val seriesId: Long, val after: Aim, val gone: List<Chapter>, val added: List<Chapter>, internal val was: Meant, internal val newToo: Boolean?, internal val waited: Boolean)

/**
 * What a start has changed, so that it can be taken back: these [chapters] of [series], which wasn't in the library before if it [isNew].
 * [after] is what was stored if somebody chose for the whole series. [files] are useless files whose place a download has taken, as they were before.
 * So many chapters as [back] says were about to go, and only stay. [was] is what somebody meant to do with it before, and [aim] what they do since then.
 */
class Begun(
    val series: Long, val chapters: List<Chapter>, val isNew: Boolean,
    internal val before: Origin?, internal val after: Origin?, internal val dropped: List<Long>, internal val files: List<Chapter> = emptyList(), internal val isUnheardOf: Boolean = false,
    val back: Int = 0, internal val was: Meant, internal val aim: Aim,
)

/** The parts of a phone that a test brings its own ones for. */
class Hardware(
    val net: StateFlow<Net>, val clock: Clock, val disk: Disk, val folder: File, val boot: Int, val fetcher: Fetcher, val rules: Rules = Rules(), val reach: StateFlow<Reach> = MutableStateFlow(Reach.PROVEN),
)

/** Passes everything on, and says when something has [come]. The downloader itself only counts whole pages. */
private class Listening(private val real: Fetcher, private val come: () -> Unit) : Fetcher {
    private fun heard(arrived: (Long) -> Unit): (Long) -> Unit = { bytes ->
        if (bytes > 0) come()
        arrived(bytes)
    }

    override suspend fun get(page: PageRef, begun: Half, arrived: (Long) -> Unit): Reply = real.get(page, begun, heard(arrived))

    override suspend fun piece(file: ArchiveRef, at: Long, count: Int?, tag: String?, arrived: (Long) -> Unit, most: Long, write: (at: Long, bytes: ByteArray, count: Int) -> Unit): Reply =
        real.piece(file, at, count, tag, heard(arrived), most, write)
}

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
    private val prefs: StateFlow<Prefs>,
    private val scope: CoroutineScope,
    private val hardware: Hardware,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val dao = db.downloads()
    private val rows = db.library()
    private val clock = hardware.clock

    /** Someone said yes to mobile data this once. It ends when the phone is on another network, and outlasts a tunnel but not a flight. */
    val mobileOnce = MutableStateFlow(false)

    /** The downloader stays off a connection that costs something, so to say yes means to tell it that this one doesn't. */
    private val net: StateFlow<Net> = combine(hardware.net, prefs, mobileOnce, ::allowed).stateIn(scope, SharingStarted.Eagerly, allowed(hardware.net.value, prefs.value, false))

    /** The same, but [net] only hears of another network a moment later. A look for new chapters often begins just then. */
    private val netNow: Net get() = allowed(hardware.net.value, prefs.value, mobileOnce.value)

    private fun allowed(net: Net, chosen: Prefs, once: Boolean) = net.copy(metered = net.metered && chosen.onlyWifi && !once)

    /**
     * Chapters that have left the line, for as long as somebody can take that back. The downloader still has them, with their
     * pages and nearly in their places, and nobody else hears of them.
     */
    private val held = MutableStateFlow<Set<ChapterKey>>(emptySet())
    private val isOnlyHeld = MutableStateFlow(false)

    val engine = Engine(
        disk = hardware.disk,
        ledger = object : Ledger {
            override fun all() = dao.notes().associate { it.key to it.value }
            override fun write(changes: Map<String, String?>) = dao.change(changes)
        },
        fetcher = Listening(hardware.fetcher) { lastByteAt = clock.running() },
        source = sources::get,
        // With nothing left but what is held it would go on with that. Offline it does nothing and forgets nothing.
        net = combine(net, isOnlyHeld) { net, rests -> if (rests) net.copy(online = false) else net }.stateIn(scope, SharingStarted.Eagerly, net.value),
        settings = MutableStateFlow(yomu.engine.Settings(nextUpOnMobile = false)),
        clock = clock,
        boot = hardware.boot,
        canShow = { bytes -> imageSize(bytes)?.let { canDecode(bytes, it) } ?: false },
        openArchive = { path -> ComicArchive(File(hardware.folder, path)) },
        rules = hardware.rules,
        onError = { android.util.Log.w("Yomu", "the downloader: ${it.javaClass.simpleName}") },
    )

    private val _status = MutableStateFlow<Map<ChapterKey, Status>>(emptyMap())

    /** Every chapter that the downloader has or gets, as it says itself. That is for whoever acts on it. What is shown to somebody is [calmStatus]. */
    val status: StateFlow<Map<ChapterKey, Status>> = _status

    private val _calmStatus = MutableStateFlow<Calm?>(null)

    /** The same for screens, notes and the widget, without what comes and goes on a bad line. Null as long as nobody knows. */
    val calmStatus: StateFlow<Calm?> = _calmStatus

    @Volatile private var lastByteAt = 0L
    @Volatile private var promisedNow = 0L

    /** When somebody has asked to try again, and how often a screen was opened that wants to begin with the truth. */
    private val tappedAt = MutableStateFlow(0L)
    private val opened = MutableStateFlow(0)

    /** Somebody opens the app. What they see first is how it is now, and not what was shown a while ago. */
    fun showTruth() = opened.update { it + 1 }

    /** Follows [status], and looks again when some time without any news means something too. */
    private suspend fun keepCalm() {
        var last: Moment? = null
        var openedThen = opened.value
        // How long the phone has slept since it was started. Nobody has seen what was shown before that.
        fun slept() = SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()
        var sleptThen = slept()
        merge(status, net, tappedAt, opened).conflate().collectLatest {
            while (true) {
                if (opened.value != openedThen || slept() - sleptThen > SLEEP) last = null
                openedThen = opened.value
                sleptThen = slept()
                val now = calm(last, Heard(status.value, net.value, lastByteAt, tappedAt.value, clock.running(), clock.wall(), speed.value, promisedNow))
                last = now
                _calmStatus.value = now.shown
                delay((now.again ?: break) - clock.running())
            }
        }
    }

    /** Whoever has changed something calls this too, so that [status] is true as soon as they are done. */
    private fun show() = synchronized(_status) {
        val all = engine.chapters.value
        val hidden = held.value
        _status.value = if (hidden.isEmpty()) all else all - hidden
        isOnlyHeld.value = hidden.isNotEmpty() && all.none { (key, now) -> key !in hidden && (now.state == Stage.WANTED || now.toFix > 0) }
    }

    /** What the downloader does with a chapter, or null if it has nothing to do with it. */
    private fun stage(chapter: Chapter): Stage? = chapter.download?.takeIf { it !in held.value }?.let { engine.chapters.value[it]?.state }

    private fun isComing(chapter: Chapter) = stage(chapter) == Stage.WANTED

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
        quietly { finishLast() }
        show()
        _speed.value = dao.note(SPEED)?.toLongOrNull() ?: 0
        isStarted = true
        library.onBadDownload = { chapter -> scope.launch { quietly { repairOnce(chapter) } } }
        scope.launch { engine.chapters.collect { show() } }
        scope.launch { status.collect { quietly { follow(it) } } }
        scope.launch { dao.count().distinctUntilChanged().collect { quietly { dropStrangers() } } }
        scope.launch {
            var wasWifi = false
            var lostAt: Long? = null
            hardware.net.collect {
                // Looked at when the line is back, because a phone that sleeps counts nothing in the meantime.
                val wasAway = it.online && lostAt.let { at -> at != null && clock.running() - at > AWAY }
                // From Wi-Fi straight to mobile data there is no moment without a network.
                if (it.wifi || wasWifi || wasAway) mobileOnce.value = false
                lostAt = if (it.online) null else lostAt ?: clock.running()
                wasWifi = it.wifi
            }
        }
        scope.launch { mobileOnce.collect { if (it) tappedAt.value = clock.running() } }
        scope.launch { promised.collect { promisedNow = it } }
        scope.launch { hardware.reach.collect { isProven.value = false } }
        scope.launch { seeProof() }
        scope.launch(Dispatchers.Default) { keepCalm() }
        scope.launch { hardware.net.map { it.online }.distinctUntilChanged().collect { for (origin in dao.origins()) quietly { savePictures(origin) } } }
        scope.launch { parting.collectLatest { note(it) } }
        // Enough of them may have waited only for this.
        scope.launch { hardware.net.map { it.isFree }.distinctUntilChanged().collect { if (it) for (id in rows.gathering()) quietly { gather(id) } } }
        // The line stands still for want of room, and somebody has said what may go then. While something can still be taken back, [makeRoom] does nothing.
        scope.launch {
            combine(status.map { all -> all.values.any { it.why == Why.DISK_FULL } }, prefs.map { it.makesRoom }, parting.map { it.isEmpty() }) { full, on, quiet -> full && on && quiet }
                .distinctUntilChanged().collect { if (it) quietly { makeRoom(comesAgain()) } }
        }
        scope.launch { keepSpeed() }
        _passing.value = Passing.of(dao.note(PASSING))
        scope.launch { seeOff() }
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
            // At the start: whatever happened since the two last spoke. One that got more pages in that moment is larger now.
            val known = dao.chapters()
            arrived = known.filter { row -> nowWhole[row.download]?.let { row.state == State.AWAY || row.state == State.GONE || row.bytes != it.bytes } == true }.mapNotNull { it.download }
            left = known.filter { it.state != State.AWAY && it.download !in nowHere }.map { it.place }
        } else {
            // One that was repaired is looked at again. One that was only asked for more pages, and got none, is what it was.
            val back = nowWhole.keys - whole
            val known = back.filter { it in before }.map { it.place }.chunked(500).flatMap { dao.chaptersAt(it) }
            arrived = back - known.filter { it.state == State.READY && it.bytes == nowWhole[it.download]?.bytes }.mapNotNullTo(HashSet()) { it.download }
            left = (before - nowHere.keys).map { it.place }
        }
        // Android takes the library to a new phone, and leaves the pages behind. Then nothing comes by itself, because all of it at once can be a lot.
        val hasMoved = before == null && left.isNotEmpty() && nowHere.isEmpty() && left.all { place -> downloadAt(place)?.let { all[it] }?.state == Stage.MISSING }
        if (arrived.isNotEmpty() || left.isNotEmpty()) db.withTransaction {
            if (hasMoved) {
                dao.wait(dao.origins().mapTo(LinkedHashSet()) { it.seriesId }, Waiting.MOVED)
                dao.erase(Ask.MOVED.key)
            }
            for (key in arrived) dao.arrived(key.place, nowWhole.getValue(key).bytes)
            left.chunked(500).forEach { dao.left(it) }
        }
        // Not before it is written. On a full phone that can fail, and then the next word from the downloader tries again.
        here = nowHere.keys
        whole = nowWhole.keys
        // The first time also for those that had arrived when the app ended, and that nobody has looked at since.
        if (arrived.isNotEmpty() || before == null) library.check(tidy = before == null)
    }

    /** What the library doesn't know any more: a file took the place of the chapter, or its source doesn't have it. */
    private suspend fun dropStrangers() {
        // In this order. A chapter is in the library before the downloader hears of it.
        val all = engine.chapters.value.keys
        val places = dao.places().toHashSet()
        val strangers = all.filter { it.place !in places }
        if (strangers.isNotEmpty()) delete(strangers)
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
        DownloadedPage(page.path?.let { File(hardware.folder, it) }, if (page.width > 0 && page.height > 0) ImageSize(page.width, page.height) else null, isGone = page.path == null && page.flaw != null)
    }

    /** What the downloader says about one chapter. Null if it doesn't know it. */
    fun progress(chapter: Chapter): Flow<Status?> = chapter.download.let { key -> status.map { it[key] }.distinctUntilChanged() }

    /** The same as [waitsForWifi], for whoever only wants to know it now. */
    val hasToWait: Boolean get() = netNow.let { it.online && it.metered }

    /** There is only mobile data, and it isn't to be used. */
    val waitsForWifi: Flow<Boolean> = net.map { it.online && it.metered }.distinctUntilChanged()
    val isOffline: Flow<Boolean> = net.map { !it.online }.distinctUntilChanged()
    val isOnline: Flow<Boolean> = net.map { it.online }.distinctUntilChanged()

    /** Whether only the internet can bring [chapter]. What came with the app needs no connection at all, and a server at home only its own Wi-Fi. */
    fun needsInternet(chapter: Chapter): Boolean {
        val key = chapter.download ?: return false
        return sources[key.source]?.limits?.local != true && !isInside(key)
    }

    /**
     * Whether the network that there is now can bring this chapter, or will once there is one. It is about what the downloader looks at too: a server at home needs any Wi-Fi,
     * and everything else one that costs nothing, unless somebody has said yes to more.
     */
    fun canCome(key: ChapterKey): Boolean {
        val line = netNow
        return when {
            isInside(key) -> true
            sources[key.source]?.limits?.local == true && !line.leadsHome -> line.wifi
            line.online -> !line.metered || status.value[key]?.onMobile == true
            else -> !prefs.value.onlyWifi || mobileOnce.value || status.value[key]?.onMobile == true
        }
    }

    /** It came with the app. */
    fun isInside(key: ChapterKey): Boolean = sources[key.source]?.isInside(key) == true

    /** As the phone has it, whatever the settings allow. */
    val connection: StateFlow<Net> get() = hardware.net

    /** A page from the internet has come over the network that there is now. */
    private val isProven = MutableStateFlow(false)

    /**
     * How far the phone gets, for the words about it. Android needs a moment to find out about a new network, so until then it is only
     * one that nothing has come through yet. And on a slow line it can be wrong, but not about one that has brought a page.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val reach: StateFlow<Reach> = combine(hardware.reach, hardware.net, isProven) { reach, net, proven -> if (!net.online && reach != Reach.SIGN_IN) Reach.NONE else if (proven && reach == Reach.SILENT) Reach.PROVEN else reach }.transformLatest {
        if (it == Reach.SILENT) {
            emit(Reach.NONE)
            delay(FINDS_OUT)
        }
        emit(it)
    }.stateIn(scope, SharingStarted.Eagerly, Reach.NONE)

    private suspend fun seeProof() {
        var before = emptyMap<ChapterKey, Status>()
        status.collect { all ->
            if (hardware.reach.value == Reach.SILENT && all.any { (key, now) -> now.done > (before[key]?.done ?: now.done) && sources[key.source]?.let { !it.limits.local && !it.isInside(key) } == true }) isProven.value = true
            before = all
        }
    }

    /** Bytes that somebody has to free so that [bytes] more fit, rounded up to 10 MB. One that comes as a file of [largest] bytes is here twice while it is unpacked. */
    fun missing(bytes: Long, largest: Long, free: Long): Long = ((bytes + hardware.rules.spareDisk + largest - free).coerceAtLeast(0) + 9_999_999) / 10_000_000 * 10_000_000

    /** Bytes that are left on the phone. Not on the main thread. */
    fun free(): Long = hardware.disk.free()

    /** Bytes that everything in the line still takes up. A chapter of unknown size counts as much as the downloader thinks, and that is nothing before the first page has come. */
    val promised: Flow<Long> = combine(status, engine.pace, dao.sizesAway()) { all, pace, sizes ->
        val known = sizes.associate { it.place to it.bytes }
        val waiting = all.filterValues { it.state == Stage.WANTED }
        val (sized, others) = waiting.entries.partition { it.key.place in known }
        sized.sumOf { (key, now) -> (known.getValue(key.place) - now.bytes).coerceAtLeast(0) } + if (others.isEmpty()) 0 else pace.bytesLeft * others.size / (waiting.size + held.value.size)
    }

    private val _speed = MutableStateFlow(0L)

    /** Bytes in a second, as they come now or came the last time. 0 if nothing has ever come. */
    val speed: StateFlow<Long> = _speed

    private suspend fun keepSpeed() = engine.pace.map { it.bytesPerSecond }.filter { it > 0 }.distinctUntilChanged().conflate().collect { now ->
        _speed.value = now
        quietly { dao.write(listOf(Note(SPEED, now.toString()))) }
        // It changes with every page, and nobody needs each of them.
        delay(5000)
    }

    suspend fun signedIn(sourceId: String) {
        ready()
        tappedAt.value = clock.running()
        engine.signedIn(sourceId)
    }

    // Choosing

    /** Asks the source what there is. Throws what a source throws. */
    suspend fun look(card: SeriesCard): Offer = withContext(Dispatchers.IO) {
        ready()
        val source = sources[card.key.source] ?: throw SourceException(Problem.SIGN_IN, "Sign in to this server again")
        val (found, list) = source.whole(card.key)
        // Some catalogs don't repeat the title, or the cover, when the series itself is opened.
        val series = found.copy(card = found.card.copy(title = card.title.ifBlank { found.card.title }, cover = found.card.cover ?: card.cover))
        onSaid(card.key, series, list)
        // Only its own page may say what kind of comic it is, and every way to a comic leads through here.
        if (Genres.read(series.genres).barred) throw SourceException(Problem.NOT_ALLOWED, "This comic has no place in Yomu")
        if (!series.rights.mayDownload) throw SourceException(Problem.NOT_ALLOWED, "Its maker hasn’t said that it may be downloaded")
        if (list.chapters.isEmpty()) throw SourceException(Problem.GONE, "There are no chapters to download")
        val (name, home) = findHome(series.card.title, source.name)
        val known = dao.origin(card.key.source, card.key.series)?.seriesId ?: home
        val there = known?.let { rows.series(it) }
        // The rows that they are already, or would become.
        val after = listing(known ?: 0, if (known == null) emptyList() else rows.chapters(known), list.chapters, 0).offered
        // Somebody's places outlive the library. They count again as soon as the series is back in it.
        val progress = rows.progress(there?.key ?: seriesKey(name)).associateBy { it.chapterKey }
        // One that is listed twice has no row the second time.
        val read = after.map { it?.with(progress[it.key]) }
        val at = read.filterNotNull().let { it.getOrNull(it.place()) }
        val going = leaving.value
        fun which(what: (ChapterRow) -> Boolean) = list.chapters.indices.filter { i -> read[i]?.let(what) == true }.mapTo(HashSet()) { list.chapters[it].key }
        Offer(
            source.name, series, list, here = which { it.chapter.state != State.AWAY && it.chapter.id !in going }, read = which { it.isRead }, place = if (at == null) read.size else read.indexOf(at),
            home = there?.takeIf { !it.hidden }?.id, before = there?.takeIf { !it.hidden }?.let { dao.origin(it.id) },
        )
    }

    /** One after the other. So a second tap on the same button finds everything on its way already, and has begun nothing. */
    private val beginning = Mutex()

    /**
     * Puts the series into the library if it isn't there, and downloads the [picked] chapters. Without a [choice] nothing changes for the series, and a new one only gets these.
     * Somebody can say right away what they mean to do with it: with [Aim.LATER] and nothing picked it only stands there. If that is for [onlyNew] ones, a comic that is in the library already stays what it was.
     * What they have [said] about it before is for a new one too, and also for one that comes back. That is so from its first moment in the library on, whatever happens after that.
     */
    suspend fun begin(offer: Offer, picked: Set<ChapterKey>, choice: Choice?, onMobile: Boolean = false, aim: Aim? = null, onlyNew: Boolean = false, said: Purpose? = null): Begun = beginning.withLock { withContext(Dispatchers.IO) {
        ready()
        val before = dao.origin(offer.key.source, offer.key.series)
        val (name, home) = findHome(offer.series.card.title, offer.sourceName)
        val there = (before?.seriesId ?: home)?.let { rows.series(it) }
        val was = meant(there?.key ?: seriesKey(name), there?.id)
        val saved = written { db.withTransaction { save(offer).also { if (said != null && there?.hidden != false) rows.aim(it.series, said.aim, said.at) } } }
        // Never inside of the transaction. Whoever makes a picture at this moment holds the lock that this needs, and waits for the database.
        if (before?.mayCrop != false && dao.origin(saved.series)?.mayCrop == false) written { library.keepWhole(saved.series) }
        library.firstLight(saved.series, offer.series.card.cover)
        // Somebody's own files keep the cover that was made of them, unless nothing may be cut out of this comic.
        if (before != null || there?.coverOf == null || dao.origin(saved.series)?.mayCrop == false) scope.launch { quietly { saveCover(saved.series, offer.series.card.cover) } }
        dao.origin(saved.series)?.let { origin -> scope.launch { quietly { saveScene(origin) } } }
        settle(saved)
        val begun = begin(saved.series, picked, choice, onMobile, isNew = there?.hidden != false, before, was)
        val means = aim.takeIf { !onlyNew || begun.isNew }
        if (means != null) written { rows.aim(saved.series, means, now()) }
        Begun(begun.series, begun.chapters, begun.isNew, before, begun.after, begun.dropped, saved.files, isUnheardOf = there == null, begun.back, was, means ?: begun.aim)
    } }

    /** The same for a series in the library. Nothing that is here or on its way goes because of it. */
    suspend fun begin(seriesId: Long, picked: Set<ChapterKey>, choice: Choice?, onMobile: Boolean = false): Begun = beginning.withLock { withContext(Dispatchers.IO) {
        ready()
        begin(seriesId, picked, choice, onMobile, isNew = false, dao.origin(seriesId), meant(seriesId))
    } }

    private suspend fun begin(id: Long, picked: Set<ChapterKey>, choice: Choice?, onMobile: Boolean, isNew: Boolean, before: Origin?, was: Meant): Begun {
        val wanted = away(id).filter { it.download in picked && !isComing(it) }
        // One that somebody has just removed only stays.
        val chapters = wanted.filter { it.state == State.AWAY }
        val comesByItself = choice != null && choice.keep != Keep.PICKED
        val dropped = (if (comesByItself) (chapters + unread(id)).distinctBy { it.id } else chapters).filter { it.dropped }.mapTo(HashSet()) { it.id }
        get(id, wanted, onMobile)
        // The others that are about to go do so now. Otherwise they would be marked as removed later on, and stay away for good.
        val going = if (comesByItself) unread(id).filter { it.id in leaving.value } else emptyList()
        if (going.isNotEmpty()) {
            changing.withLock { removeNow(going) }
            stay(going.map { it.id })
            going.mapTo(dropped) { it.id }
        }
        val aim = rows.aim(id)
        // Whoever wants chapters to come by themselves goes on with it, and without new ones there is nothing to wait for. One that was put off stays that until they begin, and then it is as they have chosen here.
        val goesOn = choice != null && if (aim == Aim.GATHERS) !choice.newToo else choice.isSeen && (comesByItself || choice.newToo) && (aim == Aim.PAUSED || aim == Aim.DROPPED)
        if (choice != null) {
            val gone = going.mapTo(HashSet()) { it.id }
            val ahead = unread(id).takeWhile { it.state != State.AWAY && it.id !in gone || it.download in picked || isComing(it) }.size
            written {
                db.withTransaction {
                    dao.choose(id, choice.keep, choice.newToo)
                    dao.wish(id, choice.count)
                    // Also when [get] had nothing to do, because all that was picked is here already.
                    dao.waitNoMore(id)
                    if (choice.keep == Keep.NEXT) dao.ahead(id, ahead.coerceAtLeast(1))
                    // Or the ones that were removed once would never come by themselves again.
                    if (comesByItself) dropped.chunked(500).forEach { dao.drop(it, false) }
                    if (goesOn) goesOn(id)
                }
            }
            if (comesByItself) dao.origin(id)?.let { now -> keep(asked(now).map { it.id }) }
        }
        return Begun(id, chapters, isNew, before, after = if (choice != null) dao.origin(id) else null, dropped.toList(), back = wanted.size - chapters.size, was = was, aim = if (goesOn) Aim.READING else aim)
    }

    /** Everything is as it was before [begin]. What has arrived in the meantime goes too. */
    suspend fun takeBack(begun: Begun) {
        ready()
        changing.withLock {
            val before = begun.before
            val going = if (before == null) rows.chapters(begun.series) else begun.chapters
            delete(going.mapNotNull { it.download })
            stay(going.map { it.id })
            // Then its pictures or colors aren't the ones that its files had.
            val wasOther = before == null && dao.origin(begun.series)?.let { !it.mayCrop || library.listed(it) != null } == true
            written {
                db.withTransaction {
                    if (before == null) {
                        // The source came with it, and so did all the chapters that aren't files.
                        val now = rows.chapters(begun.series).associateBy { it.id }
                        rows.update(begun.files.filter { now[it.id]?.kind == Kind.DOWNLOAD })
                        dao.deleteDownloads(begun.series)
                        dao.forget(begun.series)
                    } else if (begun.after != null && dao.origin(begun.series)?.let { it.keep == begun.after.keep && it.newToo == begun.after.newToo && it.ahead == begun.after.ahead && it.wished == begun.after.wished } == true) {
                        // Only if nobody has chosen something else since.
                        dao.choose(begun.series, before.keep, before.newToo)
                        dao.ahead(begun.series, before.ahead)
                        dao.wish(begun.series, before.wished)
                    }
                    begun.dropped.chunked(500).forEach { dao.drop(it, true) }
                    if (rows.aim(begun.series) == begun.aim) meansAgain(begun.series, begun.was, going)
                }
            }
            if (wasOther) library.mayCut(begun.series)
        }
        // One that is only hidden would stay hidden when files of this title turn up later.
        if (begun.isUnheardOf && rows.deleteIfEmpty(begun.series) > 0) library.covers.forget(begun.series)
        else if (begun.isNew) library.remove(begun.series)
    }

    /** Somebody doesn't want to wait for Wi-Fi with these. */
    suspend fun useMobile(seriesId: Long, chapters: List<Chapter>) {
        tappedAt.value = clock.running()
        // That is about the network. One that somebody only reads still goes again.
        get(seriesId, chapters.filter { isComing(it) }, onMobile = true, isAnew = true, stays = false)
    }

    /** What isn't on the phone, or won't be in a moment. */
    private suspend fun away(seriesId: Long): List<Chapter> = leaving.value.let { going -> rows.chapters(seriesId).filter { it.state == State.AWAY || it.id in going } }

    /** What a list changed: the chapters that are [new], the ones that have another name at their source than before, and [files] that a download takes the place of. */
    private class Saved(val series: Long, val new: List<String>, val moved: Map<Long, ChapterKey>, val files: List<Chapter>)

    /** Tells the downloader. Never inside of a transaction, because it writes into the same database, and both would wait forever. */
    private suspend fun settle(saved: Saved) {
        val wanted = saved.moved.mapNotNull { (id, key) -> engine.chapters.value[key]?.takeIf { it.state == Stage.WANTED && key !in held.value }?.let { id to it.onMobile } }.toMap()
        if (wanted.isNotEmpty()) for ((yes, some) in rows.chapters(saved.series).filter { it.id in wanted }.groupBy { wanted.getValue(it.id) }) get(saved.series, some, yes)
        dropStrangers()
    }

    /** Nobody has chosen anything for a new series yet, so nothing more comes by itself. */
    private suspend fun save(offer: Offer): Saved {
        val (key, series) = offer.key to offer.series
        val before = dao.origin(key.source, key.series)
        val id = before?.seriesId ?: homeOf(series.card.title, offer.sourceName)
        // Who picks a few more chapters of a series that is followed doesn't want to end that.
        val follows = before?.takeIf { rows.series(id)?.hidden == false }
        // One that comes back into the library begins anew.
        if (rows.series(id)?.hidden == true) goesOn(id)
        rows.hide(id, false)
        dao.save(
            Origin(
                id, key.source, key.series, offer.sourceName, series.authors.joinToString(", "), series.finished, series.rights.credit, series.rights.licenseUrl,
                follows?.keep ?: Keep.PICKED, before?.ahead ?: AHEAD, follows?.newToo == true, follows?.wished,
                // One that is here may have more pages in this list, and only a look asks for those.
                offer.list.marker.takeIf { before == null }, now(), series.details().or(before?.details), follows?.tellNew == true,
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

    /** The name under which all is kept that somebody does with it, also before it is in the library and after it has left it. */
    suspend fun keyOf(offer: Offer): String {
        val (name, home) = findHome(offer.series.card.title, offer.sourceName)
        return (dao.origin(offer.key.source, offer.key.series)?.seriesId ?: home)?.let { rows.series(it) }?.key ?: seriesKey(name)
    }

    private suspend fun save(seriesId: Long, list: ChapterList): Saved {
        val before = rows.chapters(seriesId)
        val change = listing(seriesId, before, list.chapters, now())
        for (row in change.delete) rows.deleteChapter(row.id)
        if (change.update.isNotEmpty()) rows.update(change.update)
        if (change.insert.isNotEmpty()) rows.insert(change.insert)
        val old = before.associateBy { it.id }
        val moved = change.update.mapNotNull { row -> old[row.id]?.takeIf { it.place != row.place }?.download?.let { row.id to it } }.toMap()
        return Saved(seriesId, change.insert.map { it.place }, moved, change.update.mapNotNull { row -> old[row.id]?.takeIf { it.kind != Kind.DOWNLOAD && row.kind == Kind.DOWNLOAD } })
    }

    /** For everything that is in the library from before, and for what didn't come the last time. A cover that was made of somebody's own file stays. */
    private suspend fun savePictures(origin: Origin) {
        saveScene(origin)
        // One that came from a backup file has none yet.
        val of = rows.series(origin.seriesId)?.coverOf ?: return saveCover(origin.seriesId, null)
        if (of != 0L && rows.chapters(origin.seriesId).any { it.id == of && it.kind == Kind.DOWNLOAD }) saveCover(origin.seriesId, null)
    }

    private suspend fun saveCover(seriesId: Long, cover: PageRef?) {
        if (rows.series(seriesId)?.coverOf == 0L) return
        val listed = dao.origin(seriesId)?.let(library::listedCover)
        val bytes = listOfNotNull(listed, cover).firstNotNullOfOrNull { picture(it) } ?: return
        // It may be out of the library again by now.
        if (dao.origin(seriesId) != null) library.saveCover(seriesId, bytes, of = 0)
    }

    /** The large picture that the list of free comics has for it. If it doesn't come now, then the next time. */
    private suspend fun saveScene(origin: Origin) {
        val scene = library.missingScene(origin) ?: return
        library.saveScene(origin.seriesId, scene, picture(scene.page) ?: return)
    }

    /** A small picture from a source, or null if it doesn't come. */
    suspend fun picture(ref: PageRef): ByteArray? = withContext(Dispatchers.IO) { (hardware.fetcher.get(ref) as? Reply.Body)?.bytes?.takeIf { it.size < 12 shl 20 } }

    /** Asks for chapters, in this order. [onMobile] is for these only, and nothing changes about "Only on Wi-Fi". */
    suspend fun get(seriesId: Long, chapters: List<Chapter>, onMobile: Boolean = false) = get(seriesId, chapters, onMobile, isAnew = true)

    /** With [stays] they are here for good, also those that somebody had only opened to read. */
    private suspend fun get(seriesId: Long, chapters: List<Chapter>, onMobile: Boolean, isAnew: Boolean, stays: Boolean = true) {
        if (chapters.isEmpty()) return
        ready()
        val series = rows.series(seriesId) ?: return
        val ids = chapters.map { it.id }
        makeRoom(ids.toSet())
        // Somebody has asked for this comic, and it goes on as they had chosen.
        written { withContext(Dispatchers.IO) { dao.waitNoMore(seriesId) } }
        changing.withLock {
            stay(ids)
            if (stays) {
                pass { it - ids }
                onlyOpened -= ids.toSet()
            }
            written {
                ids.chunked(500).forEach { dao.drop(it, false) }
                // One that is still only here to be read waits for others or counts as removed, just as before.
                for (one in chapters) if (one.id in _passing.value) {
                    if (one.dropped) dao.drop(listOf(one.id), true)
                    if (one.aside != 0) dao.putAside(listOf(one.id), one.aside)
                }
            }
            if (isAnew) {
                // A yes to mobile data ends with the stop, unless that is taken back.
                val keys = chapters.mapNotNull { it.download }
                if (!onMobile) delete(keys.filter { it in held.value && engine.chapters.value[it]?.onMobile == true })
                saidYes = saidYes - keys.toSet()
            }
            backInLine(chapters)
            engine.add(chapters.mapNotNull { it.label(series) }, onMobile)
            if (held.value.isEmpty()) show() else rearrange {}
        }
    }

    /** Only one at a time takes chapters away or asks for them, so that the last word counts. */
    private val changing = Mutex()

    /** What was stopped, and could have come over mobile data. Only for whoever takes the stop back. */
    @Volatile private var saidYes: Set<ChapterKey> = emptySet()

    /** The downloader forgets them, and their pages go. */
    private suspend fun delete(keys: Collection<ChapterKey>) {
        saidYes = saidYes - keys.toSet() + keys.filter { engine.chapters.value[it]?.onMobile == true }
        engine.delete(keys)
        held.update { it - keys.toSet() }
        show()
    }

    /** The line with everything that is [held] in its old place. */
    private var order: List<ChapterKey> = emptyList()

    /** What the downloader has in its line, without what goes before all of that because somebody is reading it. */
    private fun line(): List<ChapterKey> = engine.chapters.value.entries.filter { it.value.state == Stage.WANTED && it.value.lane == Lane.BULK }.sortedBy { it.value.place }.map { it.key }

    /** Takes them out of the line. For as long as somebody can take that back, they keep their pages and their places. Those that [comeBack] do so when it is their turn, and the others are marked as removed. */
    private suspend fun hold(chapters: List<Chapter>, comeBack: Boolean) {
        if (chapters.isNotEmpty()) rearrange {
            parting.update { it + chapters.associate { chapter -> chapter.id to comeBack } }
            held.update { it + chapters.mapNotNull { chapter -> chapter.download } }
        }
    }

    /** Those of them that are only [held] are back where they were. */
    private suspend fun backInLine(chapters: List<Chapter>) {
        val back = chapters.mapNotNull { it.download }.filter { it in held.value }
        if (back.isNotEmpty()) rearrange { held.update { it - back.toSet() } }
    }

    /** What is held after this [change] goes behind all the others, or the downloader would go on with it. And what isn't held any more has its old place again. */
    private suspend fun rearrange(change: () -> Unit) {
        val seen = line().filter { it !in held.value }
        val known = seen.toHashSet() + held.value
        order = weave(seen, order.filter { it in known })
        change()
        show()
        val wanted = order.filter { it !in held.value }
        if (line().take(wanted.size) != wanted) engine.first(wanted)
    }

    /** Somebody didn't mean it, so they come in the same way as before. */
    suspend fun getBack(seriesId: Long, chapters: List<Chapter>) {
        val yes = saidYes
        for ((onMobile, some) in chapters.groupBy { it.download in yes }) get(seriesId, some, onMobile, isAnew = false, stays = false)
        growAgain(chapters)
    }

    /** Somebody wants them after all, before they were really gone. */
    private fun stay(ids: List<Long>) {
        parting.update { it - ids.toSet() }
        _leaving.update { it - ids.toSet() }
    }

    /** What is still to read, from where somebody is. */
    private suspend fun unread(seriesId: Long): List<Chapter> = rows.chapterRows(seriesId).first().unread().map { it.chapter }

    private suspend fun next(seriesId: Long, count: Int): List<Chapter> = unread(seriesId).take(count)

    /** Somebody has read on, so another one can come. */
    suspend fun readOn(seriesId: Long) {
        if (dao.origin(seriesId)?.keep != Keep.NEXT) return
        ready()
        topUp(seriesId)
    }

    /** Sees to it that the next chapters that aren't read yet are here, or on their way. What was removed only comes back if somebody has [asked] for it. */
    private suspend fun topUp(seriesId: Long, asked: Boolean = false) {
        val origin = dao.origin(seriesId) ?: return
        if (!rows.aim(seriesId).isStill) get(seriesId, missing(origin, asked))
    }

    private suspend fun missing(origin: Origin, asked: Boolean): List<Chapter> {
        val going = leaving.value
        val gathers = rows.aim(origin.seriesId) == Aim.GATHERS
        return next(origin.seriesId, origin.ahead).filter {
            val stage = stage(it)
            asked && it.id in going || it.state == State.AWAY && (asked || !it.dropped && !(gathers && it.aside != 0)) && (stage == null || stage == Stage.MISSING)
        }
    }

    /**
     * What was read and then removed comes back only with [again], for a button that has counted it.
     * Who wants fewer than before doesn't get the others any more: what the choice before had asked for, and what hasn't begun yet. [goOn] takes all of it back.
     */
    suspend fun choose(seriesId: Long, keep: Keep, newToo: Boolean, again: Boolean = false, ahead: Int? = null): Chosen {
        ready()
        val before = dao.origin(seriesId) ?: return Chosen(emptyList(), emptyList())
        val asked = asked(before)
        val aim = rows.aim(seriesId)
        // Those that were taken off the line come when it goes on, but not if nothing is to come by itself.
        val inLine = if (aim.isStill && keep == Keep.PICKED) asked.filter { it.wasInLine } else emptyList()
        val waited = if (inLine.isEmpty()) emptyList() else aside(seriesId).mapTo(HashSet()) { it.id }.let { ids -> inLine.filter { it.id in ids } }
        written {
            db.withTransaction {
                dao.choose(seriesId, keep, newToo)
                inLine.putAside(0)
                if (aim.isStill && keep != Keep.PICKED) goesOn(seriesId) else if (aim == Aim.READING) dao.noneAside(seriesId)
                if (ahead != null) dao.ahead(seriesId, ahead)
                dao.hasChosen(seriesId, numberOf(if (keep == Keep.NEXT) before.copy(keep = keep, ahead = ahead ?: before.ahead) else before))
                // Here and not only in [get], which has nothing to do for a comic that is read to its end.
                dao.waitNoMore(seriesId)
            }
        }
        val after = dao.origin(seriesId) ?: before
        val still = asked(after).mapTo(HashSet()) { it.id }
        // Some can be here already, only to be read.
        keep(still)
        val over = changing.withLock {
            // They aren't dropped: they come when it is their turn, or when somebody asks for them.
            asked.filter { it.id !in still && isComing(it) && engine.chapters.value[it.download]?.done == 0 }.also { hold(it, comeBack = true) }
        }
        val more = when (keep) {
            Keep.ALL -> {
                val going = leaving.value
                val read = rows.chapterRows(seriesId).first().filter { it.isRead }.mapTo(HashSet()) { it.chapter.id }
                away(seriesId).filter { again || it.id !in read || !it.dropped && it.id !in going }.sortedBy { it.id in read }
            }
            Keep.NEXT -> missing(after, asked = true)
            Keep.PICKED -> emptyList()
        }
        val added = more.filter { it.state == State.AWAY && !isComing(it) }
        get(seriesId, more)
        return Chosen(over, added, waited)
    }

    /** The chapters that come because of what was chosen for the whole series. Nobody asked for one of them by itself. */
    private suspend fun asked(origin: Origin): List<Chapter> = when (origin.keep) {
        Keep.ALL -> rows.chapters(origin.seriesId)
        Keep.NEXT -> next(origin.seriesId, origin.ahead)
        Keep.PICKED -> emptyList()
    }

    /**
     * Only for what comes from now on. Nothing starts because of it, unless the comic stood still: then it goes on. And without new chapters there is nothing to gather.
     * What that has changed is returned.
     */
    suspend fun followNew(seriesId: Long, yes: Boolean): Aimed? {
        val origin = dao.origin(seriesId) ?: return null
        if (rows.aim(seriesId).let { if (yes) it.isStill else it == Aim.GATHERS }) return aim(seriesId, Aim.READING, now(), newToo = yes)
        written {
            db.withTransaction {
                dao.choose(seriesId, origin.keep, yes)
                dao.hasChosen(seriesId, numberOf(origin))
                if (yes) dao.waitNoMore(seriesId)
                // Chapters that have got more pages meanwhile are only in the whole list.
                if (yes) dao.forgetMarker(seriesId)
            }
        }
        return null
    }

    // What somebody means to do with a comic

    /**
     * From now on [aim] says what of this comic comes by itself. Nothing that is on this phone goes because of it, and what somebody asks for comes all the same.
     * If it stands still, whatever hasn't begun leaves the line and is put aside. When it goes on, that comes again, together with the new chapters that came out in the meantime.
     * Null if nothing has changed.
     */
    suspend fun aim(seriesId: Long, aim: Aim, at: Long = now()): Aimed? {
        ready()
        // Who waits for new chapters wants to get them.
        return if (rows.aim(seriesId) == aim) null else aim(seriesId, aim, at, newToo = true.takeIf { aim == Aim.GATHERS })
    }

    private suspend fun aim(seriesId: Long, aim: Aim, at: Long, newToo: Boolean?): Aimed {
        ready()
        val was = meant(seriesId)
        val waited = seriesId in dao.waiting()
        val origin = dao.origin(seriesId)
        val chosen = newToo?.takeIf { origin != null && origin.newToo != it }
        val gone = changing.withLock {
            // Nobody gets anything out of half a chapter that was fetched for nothing.
            val waiting = if (!aim.isStill || was.aim.isStill) emptyList() else rows.chapters(seriesId).filter { isComing(it) && engine.chapters.value[it.download]?.done == 0 }
            val read = if (waiting.isEmpty()) emptySet() else rows.chapterRows(seriesId).first().filter { it.isRead }.mapTo(HashSet()) { it.chapter.id }
            written {
                db.withTransaction {
                    rows.aim(seriesId, aim, at)
                    // Whatever is there is from a time that is over, or nobody wants it any more.
                    if (was.aim == Aim.READING || newToo == false) dao.noneAside(seriesId)
                    for ((isRead, some) in waiting.groupBy { it.id in read }) some.putAside(if (isRead) Chapter.AGAIN else Chapter.IN_LINE)
                    if (chosen != null && origin != null) {
                        dao.choose(seriesId, origin.keep, chosen)
                        dao.hasChosen(seriesId, numberOf(origin))
                    }
                    if (!aim.isStill) {
                        dao.waitNoMore(seriesId)
                        // Chapters that have got more pages meanwhile are only in the whole list.
                        dao.forgetMarker(seriesId)
                    }
                }
            }
            waiting.also { hold(it, comeBack = true) }
        }
        return Aimed(seriesId, aim, gone, bring(seriesId), was, chosen, waited)
    }

    /** Somebody didn't mean that. What has arrived since then stays, and so does what they have chosen after it. */
    suspend fun takeBack(aimed: Aimed) {
        ready()
        val id = aimed.seriesId
        changing.withLock {
            if (rows.aim(id) != aimed.after) return
            val coming = aimed.added.filter { isComing(it) }
            delete(coming.mapNotNull { it.download })
            written {
                db.withTransaction {
                    if (aimed.newToo != null) dao.origin(id)?.let { dao.choose(id, it.keep, !aimed.newToo) }
                    meansAgain(id, aimed.was, coming)
                }
            }
        }
        // What stood in the line was asked for, but nothing else was. A comic that stood still may have been seen to in the meantime.
        val waits = aimed.waited && (!aimed.after.isStill || id in dao.waiting())
        getBack(id, aimed.gone)
        if (waits) written { withContext(Dispatchers.IO) { dao.waitAgain(id) } }
        // A look at its source can have found new ones since then. They come like any other, if new ones did before.
        if (aimed.was.aim == Aim.READING) if (aimed.newToo == true || waits) written { dao.noneAside(id) } else bring(id)
    }

    /** For whoever takes back what they change after this. */
    suspend fun meant(seriesId: Long): Meant = meant(rows.series(seriesId)?.key.orEmpty(), seriesId)

    private suspend fun meant(key: String, seriesId: Long?) = Meant(key, rows.purpose(key), if (seriesId == null) emptyMap() else rows.chapters(seriesId).filter { it.aside != 0 }.associate { it.id to it.aside })

    /** As it was, except for chapters that have come since then, or are asked for. Those that [leave] aren't here or asked for any more in a moment. Only inside of a transaction. */
    private suspend fun meansAgain(seriesId: Long, was: Meant, leave: List<Chapter>) {
        if (was.purpose == null) rows.forgetPurpose(was.key) else rows.savePurposes(listOf(was.purpose))
        if (was.aim == Aim.READING) return
        val going = leave.mapTo(HashSet()) { it.id }
        val away = rows.chapters(seriesId).filter { it.id in going || it.state == State.AWAY && !isComing(it) }.mapTo(HashSet()) { it.id }
        for ((aside, some) in was.aside.keys.filter { it in away }.groupBy(was.aside::getValue)) some.chunked(500).forEach { dao.putAside(it, aside) }
    }

    private suspend fun List<Chapter>.putAside(aside: Int) = map { it.id }.chunked(500).forEach { dao.putAside(it, aside) }

    /** And not only new in the meantime. See [Chapter.aside]. */
    private val Chapter.wasInLine: Boolean get() = aside == Chapter.IN_LINE || aside == Chapter.AGAIN

    /** It is read again because of something else that somebody has done. That says itself what comes now. */
    private suspend fun goesOn(seriesId: Long) {
        rows.aim(seriesId, Aim.READING, now())
        dao.noneAside(seriesId)
    }

    /**
     * Of a comic that doesn't stand still, what was put aside comes after all: first of all what was in the line. New ones may have to wait for each other,
     * and with [Keep.NEXT] they come when it is their turn. They don't if somebody has turned new ones off since then.
     */
    private suspend fun bring(seriesId: Long): List<Chapter> {
        val aim = rows.aim(seriesId)
        val origin = dao.origin(seriesId)
        if (aim.isStill || origin == null) return emptyList()
        val isNext = origin.keep == Keep.NEXT
        fun Chapter.comes() = wasInLine || aim == Aim.READING && !isNext && origin.newToo && aside != 0
        val aside = aside(seriesId).filter { it.comes() }
        keepOpened(seriesId) { it.comes() }
        if (aim == Aim.READING) written { dao.noneAside(seriesId) }
        val come = (aside + if (isNext) missing(origin, asked = false) else emptyList()).distinctBy { it.id }.filter { !isComing(it) }.sortedBy { it.position }
        get(seriesId, come)
        return come + gather(seriesId)
    }

    /** As soon as enough new chapters wait for each other, they come together. That can be a lot, so it is only over Wi-Fi. */
    private suspend fun gather(seriesId: Long): List<Chapter> {
        if (!hardware.net.value.isFree || rows.aim(seriesId) != Aim.GATHERS) return emptyList()
        val aside = aside(seriesId)
        if (aside.size < GATHER) return emptyList()
        keepOpened(seriesId) { it.aside != 0 }
        // They count as new from today on, and not from ten different days.
        written {
            db.withTransaction {
                for (row in aside) rows.isNew(row.id, now())
                dao.noneAside(seriesId)
            }
        }
        get(seriesId, aside)
        return aside
    }

    /** Somebody can have one of those that were put aside open right now, only to read it. If it [comes] with the others, it stays. One that they have read by now doesn't come, see [ChapterRow.isAside]. */
    private suspend fun keepOpened(seriesId: Long, comes: (Chapter) -> Boolean) =
        keep(rows.chapterRows(seriesId).first().filter { comes(it.chapter) && (!it.isRead || it.chapter.aside == Chapter.AGAIN) }.map { it.chapter.id })

    /** Of one comic there are enough of them, and all that they still wait for is Wi-Fi. */
    suspend fun hasGathered(): Boolean = rows.gathering().any { aside(it).size >= GATHER }

    /** What waits until this comic goes on, or for others. See [Chapter.aside]. */
    suspend fun aside(seriesId: Long): List<Chapter> = rows.chapterRows(seriesId).first().filter { it.isAside }.map { it.chapter }

    /**
     * For somebody who wants to choose each time whether a new chapter is downloaded. Nobody hears of a comic that stands still, so it goes on then.
     * What that has changed is returned.
     */
    suspend fun tellNew(seriesId: Long, yes: Boolean): Aimed? {
        ready()
        written { dao.tellNew(seriesId, yes) }
        return if (yes && rows.aim(seriesId).isStill) aim(seriesId, Aim.READING, now(), newToo = null) else null
    }

    /** Whoever turns something on or off for a series without a number has chosen this one. */
    private fun numberOf(origin: Origin) = if (origin.keep == Keep.NEXT) origin.ahead else prefs.value.stayAhead

    // Reading

    /** Somebody opened this chapter. The next ones go before everything else, so that they are ready in time. */
    suspend fun reading(seriesId: Long, chapterId: Long) {
        stay(listOf(chapterId))
        val origin = dao.origin(seriesId) ?: return
        ready()
        val series = rows.series(seriesId) ?: return
        if (origin.keep == Keep.NEXT) topUp(seriesId)
        val aim = rows.aim(seriesId)
        val after = rows.chapterRows(seriesId).first().dropWhile { it.chapter.id != chapterId }.drop(1).filter { !it.isRead }.take(NEXT_UP).map { it.chapter }
        // Whoever keeps none of what they read only needs the very next one, and that one passes as well.
        val passes = !origin.comesByItself(aim) && (chapterId in _passing.value || !prefs.value.keepsOpened)
        changing.withLock {
            val wanted = after.filterIndexed { i, row ->
                val stage = stage(row)
                row.state == State.AWAY && (stage == Stage.WANTED || stage == null && !aim.isStill && !(aim == Aim.GATHERS && row.aside != 0) && if (passes) i == 0 else !row.dropped)
            }
            val new = wanted.filter { stage(it) == null }.map { it.id }
            if (origin.keep == Keep.PICKED) onlyOpened += new
            if (passes) pass { it + new }
            stay(wanted.map { it.id })
            backInLine(wanted)
            engine.nextUp(wanted.mapNotNull { it.label(series) })
            show()
        }
    }

    /** Who has a chapter open. When a reader lets go of one, the next reader can have it already. */
    private val holders = HashMap<ChapterKey, HashSet<Any>>()

    /** The reader has it open, as [loaded]. What is missing goes first, from this [page] on, and what is there can be read already. "Only on Wi-Fi" holds for it as well. */
    suspend fun open(chapter: Chapter, loaded: Any, page: Int = 0) {
        val key = chapter.download ?: return
        synchronized(holders) { holders.getOrPut(key, ::HashSet) += loaded }
        ready()
        val label = chapter.label(rows.series(chapter.seriesId) ?: return) ?: return
        changing.withLock {
            stay(listOf(chapter.id))
            // Whoever only reads it gets it with the others all the same, once its comic goes on or there are enough of them. And one that was removed doesn't come back for good.
            if (chapter.id !in _passing.value) written { dao.drop(listOf(chapter.id), false) }
            // Who reads a chapter of it has asked for this comic, as in [get].
            if (chapter.state == State.AWAY) written { withContext(Dispatchers.IO) { dao.waitNoMore(chapter.seriesId) } }
            backInLine(listOf(chapter))
            if (page > 0) engine.want(key, page)
            engine.open(label, onMobile = false)
            show()
        }
        // It was closed before the downloader had heard that it is open.
        if (isFree(key)) engine.close(key)
    }

    /** Somebody has gone to this page of an open chapter, and it isn't here yet. So it comes next, and what lies before it comes last. */
    fun want(chapter: Chapter, page: Int) {
        val key = chapter.download ?: return
        scope.launch { quietly { if (!isFree(key)) engine.want(key, page) } }
    }

    /** What is here so far of a page that is on its way. */
    fun begun(chapter: Chapter, page: Int): Half? = chapter.download?.let { engine.begun(it, page) }

    private fun isFree(key: ChapterKey) = synchronized(holders) { key !in holders }

    fun close(chapter: Chapter, loaded: Any) {
        val key = chapter.download ?: return
        synchronized(holders) { holders[key]?.let { if (it.remove(loaded) && it.isEmpty()) holders -= key } }
        if (isFree(key)) scope.launch { quietly { if (isFree(key)) engine.close(key) } }
        moves.trySend(Unit)
    }

    // Reading without keeping

    private val _passing = MutableStateFlow(Passing())

    /** The chapters that go again by themselves after they were read. */
    val passing: StateFlow<Passing> = _passing
    private val changingPassing = Mutex()

    /** Only a test doesn't wait that long. */
    var passingStays = Passing.STAYS

    /** Those that are here or on their way only because somebody reads, since the app has started. For them the reader asks whether they stay. */
    val onlyOpened: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** Somebody has asked for it, and it isn't here yet. */
    suspend fun isAskedFor(chapter: Chapter): Boolean {
        ready()
        return isComing(chapter)
    }

    /** Rings when somebody has opened or left a chapter. */
    private val moves = Channel<Unit>(Channel.CONFLATED)

    private suspend fun pass(change: (Passing) -> Passing) = changingPassing.withLock {
        val now = change(_passing.value)
        if (now == _passing.value) return@withLock
        written { withContext(Dispatchers.IO) { dao.write(listOf(Note(PASSING, now.toString()))) } }
        _passing.value = now
        moves.trySend(Unit)
    }

    /** Puts a comic into the library because somebody wants to read this chapter of it. Nothing else of it comes, and it only stays if whatever they open does. */
    suspend fun beginToRead(offer: Offer, chapter: ChapterKey?): Begun = begin(offer, setOfNotNull(chapter), null).also { begun ->
        onlyOpened += begun.chapters.map { it.id }
        if (!prefs.value.keepsOpened) begun.chapters.forEach { letPass(it.id, isTheirs = true) }
    }

    /** Somebody opens this chapter to read it, and doesn't keep it. One that is here already or on its way stays what it is, unless it [isTheirs] because nobody but the reader has asked for it. */
    suspend fun letPass(chapterId: Long, isTheirs: Boolean = false) {
        ready()
        changing.withLock {
            val chapter = dao.chapters(listOf(chapterId)).firstOrNull() ?: return
            if (chapter.kind == Kind.DOWNLOAD && (isTheirs || chapter.state == State.AWAY && stage(chapter).let { it == null || it == Stage.MISSING })) pass { it + listOf(chapterId) }
        }
    }

    /** These stay on the phone after all, also one that goes in this very moment. */
    suspend fun keep(ids: Collection<Long>) {
        val passed = ids.filter { it in _passing.value }.ifEmpty { return }
        changing.withLock {
            pass { it - passed }
            written { passed.chunked(500).forEach { dao.drop(it, false) } }
        }
        for ((series, some) in chapters(passed).filter { stage(it) == null }.groupBy { it.seriesId }) get(series, some)
    }

    private suspend fun seeOff() {
        while (true) {
            var again: Long? = SEE_OFF_LATER
            quietly { again = letGoOfPassing() }
            withTimeoutOrNull(again ?: Long.MAX_VALUE) { moves.receive() }
        }
    }

    /** Those go that were left long enough ago. Returns after how many milliseconds there is something to do again. */
    private suspend fun letGoOfPassing(): Long? {
        if (_passing.value.left.isEmpty()) return null
        // One that is taken away here can't be opened in the same moment.
        changing.withLock {
            val all = dao.chapters(_passing.value.left.keys.toList()).associateBy { it.id }
            // What comes after the chapter that somebody has open is for later.
            val from = dao.chapters(readers.values.flatMap { it() }.distinct()).groupBy { it.seriesId }.mapValues { (_, some) -> some.minOf { it.position } }
            val look = _passing.value.look(
                now(), passingStays, isOpen = { id -> all[id]?.let { row -> row.download?.let { !isFree(it) } == true || from[row.seriesId].let { it != null && row.position >= it } } == true },
                isWhole = { id -> all[id]?.let { stage(it) == Stage.READY } == true },
            )
            // Nobody has removed them just now, so one that isn't read yet can still come by itself later on, unless it was removed before. One that is about to come stays, or it would be back at once.
            val again = HashSet<Long>()
            val due = HashSet<Long>()
            for ((seriesId, some) in look.go.mapNotNull { all[it] }.groupBy { it.seriesId }) {
                val origin = dao.origin(seriesId) ?: continue
                val unread = rows.chapterRows(seriesId).first().filter { !it.isRead }.mapTo(HashSet()) { it.chapter.id }
                val isStill = rows.aim(seriesId).isStill
                val next = if (origin.keep == Keep.NEXT && !isStill) next(seriesId, origin.ahead).mapTo(HashSet()) { it.id } else emptySet()
                for (one in some) if (one.id in unread && !one.dropped) {
                    if (one.aside != 0 || isStill || origin.keep == Keep.PICKED || origin.keep == Keep.NEXT && one.id !in next) again += one.id
                    else if (origin.keep == Keep.NEXT) due += one.id
                }
            }
            // There is no "Undo" for this, so they don't wait for one. Until then the downloader would go on with one that is still coming, before all others.
            val going = look.go.filter { it !in due }.mapNotNull { all[it] }
            if (going.isNotEmpty()) removeNow(going, comeBack = again)
            pass { now -> Passing(now.left.mapValues { (id, at) -> look.passing.left[id] ?: at }) - look.go }
            return look.again
        }
    }

    /** The readers that are open, and the chapters that each of them needs at this moment. */
    private val readers = ConcurrentHashMap<Any, () -> Collection<Long>>()

    /**
     * From now on [makeRoom] leaves alone what this [reader] [needs], and all that comes after it in the same comic, until [keepNoMoreFor] is called.
     * It asks every time, because a reader needs a chapter before it is open. Somebody's own files count as well: what comes after one can be a download.
     */
    fun keepFor(reader: Any, needs: () -> Collection<Long>) {
        readers[reader] = needs
        moves.trySend(Unit)
    }

    fun keepNoMoreFor(reader: Any) {
        readers.remove(reader)
        moves.trySend(Unit)
    }

    // New chapters

    private val looking = Mutex()

    /**
     * Asks the sources for new chapters, each one at most every few hours unless someone wants to know [rightNow].
     * Returns how many there are. Who wants to know it of [only] one series doesn't wait until all the others were asked, and it throws what its source throws.
     * With [justAsked] it leaves out every comic whose new chapters nobody has asked for, because each look costs a little mobile data.
     */
    suspend fun lookForNew(only: Long? = null, rightNow: Boolean = false, justAsked: Boolean = false): Int {
        ready()
        if (only == null) return looking.withLock { lookForAll(rightNow, justAsked) }
        if (rows.series(only)?.hidden != false) return 0
        val known = rows.chapters(only).mapTo(HashSet()) { it.id }
        lookForNew(dao.origin(only) ?: return 0)
        // The look at all of them can be at this one right now, and have its answer first.
        return rows.chapterRows(only).first().count { it.chapter.id !in known && !it.isRead }
    }

    /** Hears of new chapters that somebody wants to have or to know of, once the downloader has been asked for those that come by themselves. */
    var onNew: suspend (Origin, List<Chapter>) -> Unit = { _, _ -> }

    private suspend fun lookForAll(rightNow: Boolean, justAsked: Boolean): Int {
        var count = 0
        // Whoever doesn't answer for one series won't for the next one, and each time takes a while.
        val silent = HashSet<String>()
        // Nothing comes by itself for those that somebody has moved here, before that is asked for.
        val waiting = if (justAsked) dao.waiting() else emptySet()
        for (origin in dao.origins()) {
            val aim = rows.aim(origin.seriesId)
            val isAsked = !aim.isStill && (origin.tellNew || origin.newToo && origin.seriesId !in waiting)
            if (!rightNow && now() - origin.lookedAt in 0 until LOOK_EVERY || justAsked && !isAsked) continue
            if (rows.series(origin.seriesId)?.hidden != false || origin.source in silent || aim == Aim.DROPPED) continue
            count += try {
                lookForNew(origin).also { if (origin.details == null && !justAsked) learn(origin.seriesId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The server is off, or the phone offline. The next time, then.
                if (e is IOException) silent += origin.source
                0
            }
        }
        return count
    }

    /**
     * Asks the source of a comic what it says about it, and keeps that for a time without internet. One from the list inside the app has all of that there.
     * If nothing comes, it stays as it was, and nobody has to hear of that.
     */
    suspend fun learn(seriesId: Long) {
        ready()
        val origin = dao.origin(seriesId)?.takeIf { library.listed(it) == null } ?: return
        val source = sources[origin.source] ?: return
        val said = try {
            withTimeoutOrNull(LIST_MS) { withContext(Dispatchers.IO) { source.series(SeriesKey(origin.source, origin.series)).details() } } ?: return
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        quietly {
            db.withTransaction {
                // It may be out of the library by now, or have another source.
                val latest = dao.origin(seriesId)?.takeIf { it.source == origin.source && it.series == origin.series } ?: return@withTransaction
                said.or(latest.details).takeIf { it != latest.details }?.run { dao.details(seriesId, artist, publisher, status, description, genres, otherTitles) }
            }
        }
    }

    private suspend fun lookForNew(origin: Origin): Int {
        val source = sources[origin.source] ?: throw SourceException(Problem.SIGN_IN, "${origin.sourceName} isn’t connected any more")
        val line = hardware.net.value
        if (if (source.limits.local && !line.leadsHome) !line.wifi else !line.online) throw IOException("offline")
        // With the marker the source says nothing if its list is the same. But a file that is gone could come from it again, and for
        // chapters from an older Yomu nobody knows if the list still has them. An empty one asks for the whole list, and not for one
        // that the source may have kept from an earlier day.
        val marker = origin.marker.takeIf { rows.chapters(origin.seriesId).none { if (it.kind == Kind.DOWNLOAD) it.isListed == null else it.state == State.GONE || it.state == State.BROKEN } }
        var list: ChapterList? = null
        withTimeoutOrNull(LIST_MS) {
            list = withContext(Dispatchers.IO) { source.chapters(SeriesKey(origin.source, origin.series), marker.orEmpty()) }
            true
        } ?: throw IOException("too slow")
        val found = list?.takeIf { it.chapters.isNotEmpty() }
        if (found != null) onSaid(SeriesKey(origin.source, origin.series), null, found)
        val look = currentCoroutineContext().job
        // From here on the new ones are known, and no later look would find them again. So Android may end it only once they are asked for and told.
        return withContext(NonCancellable) { heard(origin, found, look) }
    }

    /** What a source has [found] is taken into the library, and what there is to do about it is done, also if somebody ends the [look]. Returns how many are new. */
    private suspend fun heard(origin: Origin, found: ChapterList?, look: Job): Int {
        val at = now()
        var saved: Saved? = null
        written {
            db.withTransaction {
                // Someone may have chosen something else in the meantime.
                val latest = dao.origin(origin.seriesId) ?: return@withTransaction
                // Without a single chapter something is wrong over there. Nothing is thrown away because of that.
                if (found != null) saved = save(origin.seriesId, found)
                // Until all of it was asked for, the marker stays empty. If the app ends before that, the next look gets the whole list once more.
                dao.save(latest.copy(lookedAt = at, marker = if (found == null) latest.marker else ""))
            }
        }
        saved?.let { settle(it) }
        val places = saved?.new.orEmpty().toHashSet()
        // One that was gone from the list for a while and is back isn't new to someone who has read it.
        val new = if (places.isEmpty()) emptyList() else rows.chapterRows(origin.seriesId).first().filter { it.chapter.place in places && !it.isRead }.map { it.chapter }
        val latest = dao.origin(origin.seriesId) ?: return 0
        val aim = rows.aim(origin.seriesId)
        val isWaiting = latest.seriesId in dao.waiting()
        val isFollowed = latest.newToo && !isWaiting
        // If the look ends in here, the marker stays empty, and the next one asks for these.
        val isAll = try {
            withContext(look) { getLonger(origin.seriesId, found.takeIf { isFollowed && !aim.isStill }) }
        } catch (_: CancellationException) {
            false
        }
        var together = emptyList<Chapter>()
        // This is the only place where new chapters come by themselves, so a comic that stands still does so here.
        if (isFollowed) {
            if (aim != Aim.READING) written { new.map { it.id }.chunked(500).forEach { dao.putAside(it, Chapter.NEW) } }
            if (aim == Aim.GATHERS) together = gather(origin.seriesId)
            if (latest.keep == Keep.NEXT) topUp(origin.seriesId) else if (aim == Aim.READING) get(origin.seriesId, new)
        }
        if (found != null && isAll) quietly { dao.hasAsked(origin.seriesId, found.marker, at) }
        // Whoever has skipped a part of it isn't told when that is back in the list. A comic that is back without its chapters can be told of as well, because nothing comes by that.
        val told = when {
            aim.isStill -> emptyList()
            // Those that wait for each other are told of when there are enough of them, and not one by one.
            isFollowed && aim == Aim.GATHERS -> together.ifEmpty { if (new.isEmpty()) emptyList() else aside(origin.seriesId).takeIf { it.size >= GATHER }.orEmpty() }
            isFollowed -> new
            latest.tellNew -> rows.chapterRows(origin.seriesId).first().unread().map { it.chapter }.filter { it.place in places }
            else -> emptyList()
        }
        if (told.isNotEmpty()) onNew(latest.copy(newToo = isFollowed), told)
        return new.size
    }

    /**
     * Some comics fill up their newest chapter bit by bit, under the same name. If one that is here has more pages in the new [list] than were saved, it comes again,
     * before the new chapters, and what is here stays until all of the longer one is. The downloader sees to it that a wrong number is only believed once, and again
     * when this chapter is another one at its source. What happens to the others in the list says nothing about it.
     * False if one that is about to go was left out. It can still be taken back, and then it is for the next look.
     */
    private suspend fun getLonger(seriesId: Long, list: ChapterList?): Boolean {
        val going = leaving.value
        val (aside, here) = rows.chapters(seriesId).mapNotNull { row -> row.download?.let { engine.chapters.value[it] }?.takeIf { it.state == Stage.READY }?.let { row to it } }.partition { (row) -> row.id in going }
        // The library doesn't know of it yet, because the app ended in the moment in which it came.
        val missed = here.filter { (row, now) -> now.toFix == 0 && row.bytes != now.bytes }
        if (missed.isNotEmpty()) {
            written { db.withTransaction { for ((row, now) in missed) dao.arrived(row.place, now.bytes) } }
            library.check(tidy = false)
        }
        val offered = list?.chapters.orEmpty().associateBy { it.key }
        fun List<Pair<Chapter, Status>>.longer() = mapNotNull { (row, now) -> offered[row.download]?.takeIf { (it.pageCount ?: 0) > now.total }?.let { row to it } }
        val longer = here.longer()
        val isAll = aside.longer().isEmpty()
        if (longer.isEmpty()) return isAll
        val series = rows.series(seriesId) ?: return isAll
        makeRoom(longer.mapTo(HashSet()) { it.first.id })
        changing.withLock {
            for ((row, now) in longer) row.label(series)?.let { engine.grow(it, now.pageCount ?: 0, mark = now.revision ?: now.bytes?.toString()) }
            show()
        }
        return isAll
    }

    /** What those of them that are here were to get on top doesn't come. Never through [hold], because that takes chapters off the phone. Returns the ones that waited for something. */
    private suspend fun stopGrowing(chapters: List<Chapter>): List<Chapter> {
        fun toFix(row: Chapter) = engine.chapters.value[row.download]?.takeIf { it.state == Stage.READY }?.toFix ?: 0
        // One that is about to go waits for nothing any more, and if somebody takes that back, it goes on as if nothing had been.
        val going = leaving.value
        val before = chapters.filter { it.id !in going }.associateWith(::toFix).filterValues { it > 0 }
        if (before.isEmpty()) return emptyList()
        engine.stay(before.keys.mapNotNull { it.download })
        show()
        // Damaged pages still come again.
        return before.filter { (row, count) -> toFix(row) < count }.keys.toList()
    }

    /** Somebody didn't mean that. */
    private suspend fun growAgain(chapters: List<Chapter>) = changing.withLock {
        engine.growAgain(chapters.mapNotNull { it.download })
        show()
    }

    // Taking away

    /** Takes them off the phone, or out of the line. What was read of them stays. Those that were in the line can be taken back with [getBack] for a while, with the pages that they had. */
    suspend fun remove(chapters: List<Chapter>) {
        ready()
        changing.withLock {
            val (coming, others) = chapters.partition { isComing(it) }
            if (others.isNotEmpty()) removeNow(others)
            if (coming.isNotEmpty()) removeNow(coming) { hold(it, comeBack = false) }
        }
    }

    /** Those in [comeBack] come again by themselves when it is their turn. */
    private suspend fun removeNow(chapters: List<Chapter>, comeBack: Set<Long> = emptySet(), go: suspend (List<Chapter>) -> Unit = { some -> delete(some.mapNotNull { it.download }) }) {
        val downloads = chapters.filter { it.kind == Kind.DOWNLOAD }
        suspend fun note() {
            downloads.map { it.id }.filter { it !in comeBack }.chunked(500).forEach { dao.drop(it, true) }
            downloads.map { it.seriesId }.distinct().forEach { dao.forgetMarker(it) }
        }
        try {
            note()
        } catch (_: SQLiteException) {
            // The phone is so full that not even this fits. Then the room comes first.
            delete(downloads.mapNotNull { it.download })
            return written { note() }
        }
        go(downloads)
    }

    // Comics that are back without their chapters

    /** The next chapters of all that [Library.waiting] is about, or [only] of these. Those whose server isn't connected stand in the line until it is, and the downloads say so. */
    suspend fun getNext(only: List<Long>? = null) {
        ready()
        val waiting = dao.waiting()
        // In the order in which somebody wants them.
        for (id in only?.filter { it in waiting } ?: waiting) {
            // Somebody has taken it out of the library since.
            if (rows.series(id)?.hidden != false) continue
            val origin = dao.origin(id) ?: continue
            val next = next(id, if (origin.keep == Keep.NEXT) origin.ahead else prefs.value.stayAhead).filter { it.state == State.AWAY }
            // Of one that stands still they come when it goes on.
            if (rows.aim(id).isStill) written { next.map { it.id }.chunked(500).forEach { dao.putAside(it, Chapter.IN_LINE) } } else get(id, next)
            // Of a comic that is read to its end nothing comes now, but its new chapters do from here on.
            written { withContext(Dispatchers.IO) { dao.waitNoMore(id) } }
        }
        if (only == null) library.tell(null)
    }

    /** What there is to see of a comic without a single chapter of it. */
    suspend fun dress(ids: Set<Long>) {
        ready()
        for (id in ids) quietly {
            val origin = dao.origin(id) ?: return@quietly
            if (!origin.mayCrop && rows.series(id)?.scene != -1) library.keepWhole(id)
            library.firstLight(id, library.listedCover(origin))
            savePictures(origin)
        }
    }

    // Making room by itself

    /** What it has removed the last time, for the one who wonders where a chapter is. */
    val madeRoom: Flow<MadeRoom?> = dao.noteFlow(MADE_ROOM).distinctUntilChanged().map(MadeRoom::of)

    /**
     * On a phone that is nearly full, chapters go that were read long ago. Only if somebody has switched that on, and [toMakeRoom] says which.
     * Called when a chapter was finished, when the line has stopped because the phone is full, and before others are asked for. Those are [wanted], and stay. So does what somebody is reading, with all that follows it, see [keepFor].
     */
    suspend fun makeRoom(wanted: Set<Long> = emptySet()): Unit = withContext(Dispatchers.IO) {
        if (!prefs.value.makesRoom) return@withContext
        ready()
        quietly {
            changing.withLock {
                val free = free()
                // As long as somebody can take something back, nobody knows how much room there will be.
                if (free >= NEARLY_FULL || parting.value.isNotEmpty()) return@withLock
                val unsure = library.ranAlone()
                val read = dao.readHere()
                val open = synchronized(holders) { holders.keys.toSet() }
                // Whoever reads a comic once more goes on to the next chapter, and that one was read long ago as well.
                val from = dao.chapters(readers.values.flatMap { it() }.distinct()).groupBy { it.seriesId }.mapValues { (_, some) -> some.minOf { it.position } }
                fun isAhead(row: ReadHere) = from[row.seriesId].let { it != null && row.position >= it }
                val time = now()
                // One that somebody has downloaded again was read long ago as well. This file is written when a chapter is whole.
                fun hasJustCome(row: ReadHere) = downloadAt(row.place)?.let { time - File(hardware.folder, "library/${it.id}/manifest.json").lastModified() in 0 until RECENT } == true
                // Its new pages are on their way, and then it isn't read any more.
                fun isChanging(row: ReadHere) = (downloadAt(row.place)?.let { engine.chapters.value[it]?.toFix } ?: 0) > 0
                // The bytes are counted, because a phone says a little later what is free.
                val going = read.filter { it.id !in wanted && it.id !in unsure && downloadAt(it.place) !in open && !isAhead(it) && sources[it.source] != null && !hasJustCome(it) && !isChanging(it) }.toMakeRoom(ROOM_AGAIN - free, time)
                if (going.isEmpty()) return@withLock
                removeNow(going.map { it.id }.chunked(500).flatMap { dao.chapters(it) })
                val made = MadeRoom(now(), going.size, going.sumOf { it.bytes })
                dao.write(listOf(Note(MADE_ROOM, (MadeRoom.of(dao.note(MADE_ROOM))?.and(made) ?: made).toString())))
            }
        }
    }

    /** All chapters of the comics that somebody gets once more after reading them. What has arrived of those was read long ago as well, and would be the first to go. */
    private suspend fun comesAgain(): Set<Long> = status.value.filterValues { it.state == Stage.WANTED }.keys.map { it.source to it.series }.distinct().flatMap { (source, series) ->
        val id = dao.origin(source, series)?.seriesId ?: return@flatMap emptyList()
        val all = rows.chapterRows(id).first()
        if (all.any { it.isRead && isComing(it.chapter) }) all.map { it.chapter.id } else emptyList()
    }.toSet()

    private val _leaving = MutableStateFlow<Set<Long>>(emptySet())

    /** Chapters that are gone for whoever looks, and really gone once nobody can take that back any more. */
    val leaving: StateFlow<Set<Long>> = _leaving

    /** Everything that goes as soon as nobody can take it back any more, from the phone or out of the line, and whether it comes again by itself. */
    private val parting = MutableStateFlow<Map<Long, Boolean>>(emptyMap())

    init {
        scope.launch { waitForUndo() }
    }

    /** The bar with "Undo" can go without a word, together with the screen it was on. The last removal counts, because those that follow each other share one bar, and so do files from other apps. */
    @OptIn(FlowPreview::class)
    private suspend fun waitForUndo() = merge(parting, filesLeaving).debounce(UNDO_MS).collect { undoIsOver() }

    /** As the library has them, whichever comics they are of. */
    suspend fun chapters(ids: Collection<Long>): List<Chapter> = ids.chunked(500).flatMap { dao.chapters(it) }

    /** The bar with "Undo" is gone, and now they go too. */
    fun undoIsOver() {
        if (parting.value.isNotEmpty()) finish(parting.value.keys)
    }

    private fun finish(ids: Set<Long>) = scope.launch {
        quietly {
            ready()
            changing.withLock { letGo(ids) }
        }
        // The rows say so themselves a moment later.
        delay(1000)
        _leaving.update { it - ids }
    }

    /** Without the ones that somebody has opened or asked for since. */
    private suspend fun letGo(ids: Set<Long>) {
        val going = parting.value.filterKeys { it in ids }
        if (going.isEmpty()) return
        removeNow(going.keys.chunked(500).flatMap { dao.chapters(it) }, comeBack = going.filterValues { it }.keys)
        parting.update { it - going.keys }
        onGone(going.filterValues { !it }.keys)
    }

    /** Hears of chapters that are out of the line or removed, once nobody can take that back any more. */
    var onGone: (Set<Long>) -> Unit = {}

    /** Hears what a source says about one comic. If only its chapters were asked for, there is no series. */
    var onSaid: (SeriesKey, OfferedSeries?, ChapterList) -> Unit = { _, _, _ -> }

    /** What was about to go when the app ended. */
    private suspend fun finishLast() {
        val last = dao.partings().associate { it.chapterId to it.comesBack }
        parting.update { last + it }
        letGo(last.keys)
    }

    /** Written down, so that the next start can finish it. A full phone has to hear it again and again, or that start would take away what somebody has kept. */
    private suspend fun note(going: Map<Long, Boolean>) {
        while (true) {
            try {
                return dao.part(going.map { (id, comesBack) -> Parting(id, comesBack) })
            } catch (_: SQLiteException) {
                delay(10_000)
            }
        }
    }

    /** So many chapters that are about to go. [ids] are without those that were so already, because whoever removed them first brings them back or lets them go. */
    inner class Leaving(val ids: List<Long>) {
        private val isOver = AtomicBoolean()

        fun undo() {
            if (isOver.compareAndSet(false, true)) stay(ids)
        }

        fun finish() {
            if (isOver.compareAndSet(false, true)) this@Downloads.finish(ids.toSet())
        }
    }

    /** Takes them away as soon as [Leaving.finish] is called, or at the next start if the app ends before that. Those in [comeBack] aren't gone for good: they come again when somebody has read on. */
    fun removeSoon(chapters: List<Chapter>, comeBack: Set<Long> = emptySet()): Leaving {
        val ids = chapters.map { it.id }
        parting.update { it + ids.associateWith { id -> id in comeBack } }
        val before = _leaving.getAndUpdate { it + ids }
        return Leaving(ids.filter { it !in before })
    }

    /**
     * Nothing of this series is further ahead than the next [count] chapters, or what somebody has just removed would come right back.
     * Nothing starts because of it. What was in the queue further on is returned, for [goOn].
     */
    suspend fun stayAtMost(seriesId: Long, count: Int): List<Chapter> {
        ready()
        val origin = dao.origin(seriesId) ?: return emptyList()
        changing.withLock {
            if (origin.keep != Keep.PICKED) written {
                db.withTransaction {
                    dao.choose(seriesId, Keep.NEXT, origin.newToo)
                    dao.ahead(seriesId, if (origin.keep == Keep.NEXT) minOf(origin.ahead, count) else count)
                }
            }
            val next = rows.chapterRows(seriesId).first().staying(count)
            val further = rows.chapters(seriesId).filter { it.id !in next }
            // Nor when it goes on, if it stands still.
            written { db.withTransaction { further.filter { it.wasInLine }.putAside(0) } }
            // They aren't dropped either: they come when it is their turn.
            return further.filter { isComing(it) }.also { hold(it, comeBack = true) }
        }
    }

    /** What is on its way of this series doesn't come. What is here stays, also a chapter that was to get more pages. With [forGood] nothing more comes by itself later on. Returns what was on its way. */
    suspend fun stop(seriesId: Long, forGood: Boolean = false): List<Chapter> {
        ready()
        changing.withLock {
            val all = rows.chapters(seriesId)
            val waiting = all.filter { isComing(it) }
            // Or the next look for new chapters would bring them back.
            written {
                db.withTransaction {
                    waiting.map { it.id }.chunked(500).forEach { dao.drop(it, true) }
                    if (forGood) {
                        dao.origin(seriesId)?.let { dao.hasChosen(seriesId, numberOf(it)) }
                        dao.choose(seriesId, Keep.PICKED, false)
                        // Without new ones there is nothing to wait for, and what waited doesn't come either.
                        if (rows.aim(seriesId) == Aim.GATHERS) rows.aim(seriesId, Aim.READING, now())
                        dao.noneAside(seriesId)
                    }
                }
            }
            hold(waiting, comeBack = false)
            return waiting + stopGrowing(all)
        }
    }

    /** Everything that hasn't arrived. What comes back is for [get], if somebody didn't mean it. */
    suspend fun stopAll(): List<Pair<Long, List<Chapter>>> = origins.first().map { it.seriesId to stop(it.seriesId) }.filter { it.second.isNotEmpty() }

    /** Takes back a [stop] for good or a choice: the [waiting] ones come again, and those that it has [added] don't. Whoever has chosen something else since [after] keeps that. [was] is what they meant to do with it before. */
    suspend fun goOn(before: Origin, waiting: List<Chapter>, after: Origin? = null, added: List<Chapter> = emptyList(), was: Meant? = null) {
        ready()
        changing.withLock {
            val isLatest = written {
                db.withTransaction {
                    val now = dao.origin(before.seriesId)
                    if (after != null && now != null && (now.keep != after.keep || now.newToo != after.newToo || now.ahead != after.ahead || now.wished != after.wished)) return@withTransaction false
                    dao.choose(before.seriesId, before.keep, before.newToo)
                    dao.ahead(before.seriesId, before.ahead)
                    dao.wish(before.seriesId, before.wished)
                    added.filter { it.dropped }.map { it.id }.chunked(500).forEach { dao.drop(it, true) }
                    if (was != null && rows.aim(before.seriesId).let { it == was.aim || it == Aim.READING }) meansAgain(before.seriesId, was, added)
                    true
                }
            }
            if (isLatest && added.isNotEmpty()) delete(added.mapNotNull { it.download })
        }
        getBack(before.seriesId, waiting)
    }

    /** These come first, before everything that somebody isn't reading right now. */
    suspend fun first(seriesId: Long, chapters: List<Chapter>) {
        get(seriesId, chapters)
        engine.first(chapters.mapNotNull { it.download })
    }

    /** Somebody pressed Retry, and doesn't want to hear of any wait. */
    suspend fun retry(chapters: Collection<ChapterKey>) {
        ready()
        tappedAt.value = clock.running()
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
        /** What stands in the library as long as nobody has chosen a number. */
        private const val AHEAD = 20

        /** The numbers to choose from. */
        val COUNTS = listOf(5, 10, 20, 50, 100)

        /** As many as go before everything else while someone reads. */
        const val NEXT_UP = 2
        private const val LOOK_EVERY = 6 * 3_600_000L

        /** After so long without a network somebody may be anywhere. */
        private const val AWAY = 10 * 60_000L

        /** A catalog on a slow server can have many pages. */
        private const val LIST_MS = 2 * 60_000L

        /** Longer than any bar with "Undo" stays, see [io.github.abuctf.yomu.Notice]. */
        const val UNDO_MS = 150_000L
        private const val SPEED = "speed"
        private const val PASSING = "passing"

        /** On a full phone nothing can be written down, and it is tried again. */
        private const val SEE_OFF_LATER = 60_000L
        private const val MADE_ROOM = "made room"

        /** The phone was asleep, and not only slow. */
        private const val SLEEP = 15_000L

        /** After so long Android has looked at a new network. */
        private const val FINDS_OUT = 10_000L
    }
}

/** Nobody has to pay for what comes over this one. */
private val Net.isFree get() = online && wifi && !metered

/** What isn't further ahead than the next [count] chapters, and the one that somebody is in the middle of, wherever that is. */
fun List<ChapterRow>.staying(count: Int): Set<Long> = (unread().take(count) + listOfNotNull(next())).mapTo(HashSet()) { it.chapter.id }

/** [now], and what only [before] has, each behind the one that it followed there. */
internal fun <T> weave(now: List<T>, before: List<T>): List<T> {
    val there = now.toHashSet()
    val all = now.toMutableList()
    var at = 0
    for (one in before) at = if (one in there) all.indexOf(one) + 1 else at.also { all.add(it, one) } + 1
    return all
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
