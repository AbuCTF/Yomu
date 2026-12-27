package yomu.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import yomu.source.ArchiveRef
import yomu.source.ArchiveSource
import yomu.source.ChapterKey
import yomu.source.OtherFile
import yomu.source.PageRef
import yomu.source.PageSource
import yomu.source.Problem
import yomu.source.SourceException
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.pow
import kotlin.random.Random

interface Clock {
    /** Milliseconds since the phone started, counting sleep. Android: SystemClock.elapsedRealtime(). */
    fun running(): Long

    /** The time of day. Waits that must survive a restart are kept in this. */
    fun wall(): Long

    /** Where the user is, to know when the day of the mobile data limit ends. */
    fun zone(): ZoneId = ZoneId.systemDefault()
}

/** [tunnel] is a VPN. */
data class Net(val online: Boolean, val metered: Boolean = false, val wifi: Boolean = true, val tunnel: Boolean = false) {
    /** Away from any Wi-Fi, but a tunnel may lead to a server at home. Then that one is like all others, also in what it costs. */
    val leadsHome: Boolean get() = tunnel && !wifi
}

data class Settings(
    /** Null until the user has been asked. Read-ahead stays off mobile data until then. */
    val nextUpOnMobile: Boolean? = null,
    val mobileBytesPerDay: Long = 200L shl 20,
)

/** Every number the queue goes by. Times are in milliseconds. */
data class Rules(
    val atOnce: Int = 2,
    /** A page that takes longer than this brings it down to one at a time. */
    val slowPage: Long = 15_000,
    val quickPage: Long = 5_000,
    val tries: Int = 6,
    val cuts: Int = 20,
    val firstWait: Long = 2_000,
    val longestWait: Long = 30_000,
    val asideFirst: Long = 3_600_000,
    val asideLongest: Long = 24 * 3_600_000L,
    /** This many different pages refused in a row means the chapter, and then the source, is at fault. */
    val inARow: Int = 5,
    val pauseFirst: Long = 300_000,
    val pauseLongest: Long = 3_600_000,
    val busyFirst: Long = 60_000,
    /** After this long without anything arriving, a host with a patience may go. */
    val giveUp: Long = 900_000,
    val comeBack: Long = 1_800_000,
    val gaps: Int = 3,
    val sameBrokenAfter: Long = 24 * 3_600_000L,
    /** The engine looks up this often while pages are arriving. */
    val beat: Long = 5_000,
    val listWithin: Long = 120_000,
    /** So many requests of one chapter without any answer, and another chapter gets a turn. */
    val silences: Int = 5,
    /** A request that has got nothing for this long keeps on waiting, but others may go ahead of it. */
    val quiet: Long = 12_000,
    /** So many later pages of the same chapter are here, so this request has got lost. */
    val overtaken: Int = 3,
    /** A look that comes this much too late means the phone froze the app. */
    val frozen: Long = 15_000,
    /** It looks this often while nothing is. Android's timers stand still while the phone sleeps. */
    val look: Long = 60_000,
    val spareDisk: Long = 200L shl 20,
    val repeats: Int = 3,
    /** A chapter that comes as one file is fetched in pieces of this size, so that a cut costs one piece. With less than a 64th of it more, a cut has brought nothing. */
    val piece: Int = 1 shl 20,
    /** When a file that comes in one go is cut, this much lost data weighs as much as one more cut. */
    val cutWeighs: Long = 16L shl 20,
)

/** A CBZ or ZIP file that has arrived. The app connects this to openComic in the sources module. */
interface Archive : AutoCloseable {
    /** Names of the pages, in reading order. */
    val pages: List<String>

    /** One page, or null if it is damaged. An IOException means trouble with the disk. */
    fun read(index: Int): ByteArray?
}

/** One chapter, as a screen needs it. */
data class Status(
    val label: Label,
    val state: State,
    /** Pages that are here. For a saved chapter that grows, this, [total] and [bytes] say how far the longer version is, as soon as its list is known. */
    val done: Int,
    /** 0 until it is known. */
    val total: Int,
    /** The chapter comes as one file, and [done] and [total] count megabytes for now. */
    val inMegabytes: Boolean = false,
    val active: Boolean = false,
    val why: Why? = null,
    /** Time of day when it goes on by itself, if that is known. */
    val until: Long? = null,
    val bytes: Long = 0,
    val gaps: Int = 0,
    val flawed: Int = 0,
    val toFix: Int = 0,
    /** What comes first: by lane, and then by place. */
    val lane: Lane = Lane.BULK,
    val place: Long = 0,
    /** Somebody has agreed to use mobile data for it. */
    val onMobile: Boolean = false,
)

/** A page as the reader needs it. [path] is relative to the engine's folder; null means there is nothing to show yet, or ever if there is a [flaw]. */
data class Shown(val path: String?, val width: Int, val height: Int, val flaw: Flaw?)

/** Nothing can be done right now, for these reasons. [until] is the time of day to try again, or null if only something outside can change it. */
data class Rest(val until: Long?, val whys: Set<Why> = emptySet())

data class Pace(val bytesPerSecond: Long = 0, val pagesLeft: Int = 0, val bytesLeft: Long = 0, val lastProgress: Long = 0) {
    val msLeft get() = if (bytesPerSecond > 0) bytesLeft * 1000 / bytesPerSecond else null
}

/**
 * Downloads chapters, one at a time, and keeps them whole. There must be only one per app.
 *
 * It does nothing by itself: whoever can keep the app alive calls [work], and it runs for as long as somebody does.
 * All of its own state lives on [dispatcher], which must run one thing at a time.
 */
class Engine(
    private val disk: Disk,
    ledger: Ledger,
    private val fetcher: Fetcher,
    private val source: (String) -> PageSource?,
    private val net: StateFlow<Net>,
    private val settings: StateFlow<Settings>,
    private val clock: Clock,
    /** Changes with every restart of the phone. Android: Settings.Global.BOOT_COUNT. */
    boot: Int,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    /** Whether this phone can show the picture. Android: decode it very small. */
    private val canShow: (ByteArray) -> Boolean = { true },
    /** Opens the CBZ at this path, relative to the engine's folder. Throws anything but an IOException if it is not one. */
    private val openArchive: ((path: String) -> Archive)? = null,
    private val rules: Rules = Rules(),
    private val random: Random = Random.Default,
    /** Something that should not happen, for the log. The engine waits a minute and goes on. */
    private val onError: (Exception) -> Unit = {},
    off: Store.Off = Store.Off(),
) {
    private val book = Book(ledger)
    private val store = Store(disk, book, boot, rules.piece, off, clock::running)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private val _chapters = MutableStateFlow<Map<ChapterKey, Status>>(emptyMap())
    private val _rest = MutableStateFlow<Rest?>(null)
    private val _pace = MutableStateFlow(Pace())
    private val _paused = MutableStateFlow(false)
    val chapters: StateFlow<Map<ChapterKey, Status>> = _chapters.asStateFlow()
    val rest: StateFlow<Rest?> = _rest.asStateFlow()
    val pace: StateFlow<Pace> = _pace.asStateFlow()
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    private val _started = MutableStateFlow(false)
    /** Until this is true, an empty [chapters] says nothing. */
    val started: StateFlow<Boolean> = _started.asStateFlow()

    // ---- What the app calls -------------------------------------------------------------------------------------

    /** Puts right whatever the last stop left behind. Call it when the app starts; the other calls do it if you forget. */
    suspend fun start() = on { }

    /** Asks for chapters, in this order. [onMobile] means the user has agreed to use mobile data for them. */
    suspend fun add(chapters: List<Label>, onMobile: Boolean = false) = on {
        var place = (book.rows.values.maxOfOrNull { it.place } ?: 0) + 1
        book.put(chapters.associate { it.key.id to ask(it, Lane.BULK, place++, onMobile) })
    }

    /** The next few unread chapters of what is being read. They go before everything but an open chapter. */
    suspend fun nextUp(chapters: List<Label>) = on {
        val ids = chapters.map { it.key.id }.toSet()
        val before = book.rows.filter { (id, r) -> r.lane == Lane.NEXT_UP && r.state == State.WANTED && id !in ids && r.place < LATER }.mapValues { (_, r) -> r.copy(place = r.place + LATER) }
        // Nobody asked for these by hand, so a chapter whose files were removed stays removed.
        book.put(before + chapters.withIndex().filter { book.rows[it.value.key.id]?.state != State.MISSING }.associate { (i, label) -> label.key.id to ask(label, Lane.NEXT_UP, i.toLong(), false) })
    }

    private fun ask(label: Label, lane: Lane, place: Long, onMobile: Boolean): Row {
        val id = label.key.id
        if (book.rows[id]?.state.let { it == State.DELETED || it == State.MISSING }) store.delete(id) // whatever is left of it
        val row = book.rows[id] ?: return Row(label, State.WANTED, lane, place, onMobile, inside = isInside(label.key) == true)
        if (row.state == State.READY) return row.copy(label = label)
        val sooner = lane < row.lane || lane == row.lane && lane == Lane.NEXT_UP
        return row.copy(label = label, lane = if (sooner) lane else row.lane, place = if (sooner) place else row.place, onMobile = row.onMobile || onMobile)
    }

    /**
     * The source lists this saved chapter with so many [pages] now, because some comics fill up their newest chapter bit by bit. If that is more than are here,
     * the longer one is fetched behind all others, and the saved one stays until it is whole. A source can promise more than it has, so it is asked only once
     * for each [mark], which is best what the list says about this chapter alone. A chapter that comes as one file does not grow: all of it would have to come again, for a number that is often wrong.
     */
    suspend fun grow(label: Label, pages: Int, mark: String?) = on {
        val id = label.key.id; val promise = "$pages $mark"
        val row = book.rows[id]?.takeIf { it.state == State.READY && it.packed == null && pages > it.pages && it.grown != promise } ?: return@on
        val new = row.copy(label = label, grown = promise, fix = row.fix + row.pages, onMobile = false) // a yes to mobile data was for what it had then
        book.put(id, if (row.busy) new else new.copy(lane = Lane.BULK, place = (book.rows.values.maxOfOrNull { it.place } ?: 0) + 1).again())
        lists[id]?.stale = true // for one that is growing already, and has more again
    }

    /** What these saved chapters were to get on top isn't wanted. They stay as they are, and the same promise isn't believed again. */
    suspend fun stay(keys: Collection<ChapterKey>) = on { for (key in keys) if (book.rows[key.id]?.grows == true) stays(key.id) }

    /** Somebody takes a [stay] back. What was promised to each of them stands in its row, so this also holds after a restart. */
    suspend fun growAgain(keys: Collection<ChapterKey>) = on {
        for (key in keys) {
            val row = book.rows[key.id]?.takeIf { it.state == State.READY && it.packed == null && !it.grows && (it.grown?.substringBefore(' ')?.toIntOrNull() ?: 0) > it.pages } ?: continue
            val new = row.copy(fix = row.fix + row.pages, onMobile = false)
            book.put(key.id, if (row.busy) new else new.copy(lane = Lane.BULK, place = (book.rows.values.maxOfOrNull { it.place } ?: 0) + 1).again())
        }
    }

    /** Somebody is looking at this chapter. If it is not whole, it goes first, and what is there can already be read. [onMobile] as in [add]. */
    suspend fun open(label: Label, onMobile: Boolean = true) = on {
        val id = label.key.id
        store.reading += id
        store.glance(id)
        if (book.rows[id]?.state == State.WANTED) store.attempt { check(id) }
        val row = book.rows[id]?.takeIf { it.state == State.WANTED || it.state == State.READY } ?: ask(label, Lane.OPENED, 0, onMobile)
        val isWhole = row.fix == setOf(row.pages) // whoever has it open now sees the old version, so the new pages come when it is their turn, and on Wi-Fi
        book.put(id, if (row.needsWork && !isWhole) row.copy(lane = Lane.OPENED, place = 0, onMobile = row.onMobile || onMobile && !row.grows).again() else row)
        forgetWaits(id); forgetLine(id)
        if (book.rows.getValue(id).from == label.source && book.sources[label.source]?.why == Why.LINE_TOO_BAD) book.put(label.source, SourceRow())
    }

    /** Somebody waits for this page of the open chapter, because they have jumped to it. It comes next, then those after it, and what lies before it comes last. */
    suspend fun want(key: ChapterKey, page: Int) = on { wanted = key.id to page; pageWait -= key.id to page }

    suspend fun close(key: ChapterKey) = on {
        val id = key.id
        store.reading -= id
        val row = book.rows[id] ?: return@on
        if (wanted?.first == id) wanted = null
        coming.keys.removeAll { it.first == id && flights.none { f -> f.id == id && f.index == it.second } }
        if (row.lane == Lane.OPENED) book.put(id, row.copy(lane = Lane.NEXT_UP))
        if (row.state == State.READY && !row.busy) store.attempt { store.sweep(id) } // a repair that waits may have pages in there
    }

    /** Puts these waiting chapters before all others that wait in bulk, in this order. */
    suspend fun first(keys: List<ChapterKey>) = on {
        val rows = keys.mapNotNull { k -> book.rows[k.id]?.takeIf { it.state == State.WANTED }?.let { k.id to it } }
        val top = (book.rows.values.filter { it.state == State.WANTED }.minOfOrNull { it.place } ?: 0) - rows.size
        book.put(rows.withIndex().associate { (i, r) -> r.first to r.second.copy(place = top + i).again() }); for ((id, _) in rows) blamed -= id
    }

    /** Cancels or deletes. A page that is still on its way is thrown away. */
    suspend fun delete(keys: Collection<ChapterKey>) = on {
        val ids = keys.map { it.id }
        for (id in ids) { land(id); forgetFile(id); lists -= id; blamed -= id; badPages -= id; own -= id; checked -= id; forgetWaits(id); forgetLine(id) }
        try { store.markDeleted(ids) } catch (_: IOException) { // most likely no room for even that, so make some first
            for (id in ids) store.attempt { store.clear(id) }; store.markDeleted(ids)
        }
        publish() // it counts from here on, and the rest is tidying up
        for (id in ids) if (store.isDeleted(id)) { try { store.clear(id) } catch (_: IOException) { continue }; yield() }
        book.forget(ids.filter { store.isDeleted(it) && !store.left(it) })
    }

    /** Reads every byte of these chapters again and fetches what is bad or missing. */
    suspend fun verify(keys: Collection<ChapterKey>) = on {
        var failed: IOException? = null
        for (key in keys) {
            try { store.verify(key.id, gapsToo = true) } catch (e: IOException) { failed = e; continue } // the others can still be checked
            book.rows[key.id]?.let { if (it.state == State.READY) book.put(key.id, it.again()) }
            publish(); yield()
        }
        failed?.let { throw it }
    }

    /** The user does not want to wait: forget every pause of these chapters and of their sources. */
    suspend fun retry(keys: Collection<ChapterKey>) = on {
        diskWait = 0; diskWaits = 0
        for (key in keys) {
            book.rows[key.id]?.let { book.put(key.id, it.again().copy(packed = it.packed?.copy(useless = null))) }; forgetWaits(key.id); forgetLine(key.id); blamed -= key.id
            if (book.rows[key.id]?.inside != true && book.sources[key.source] != null) book.put(key.source, SourceRow())
        }
    }

    /** The user has signed in again. */
    suspend fun signedIn(source: String) = on {
        for ((id, l) in lists) if (book.rows[id]?.from == source) l.stale = true // its addresses may hold the old key
        book.sources[source]?.let { book.put(source, it.copy(why = Why.SERVER_BUSY)) } // a wait the server asked for still counts
    }

    /** Stops everything except the chapter somebody has open. Remembered until it is taken back. */
    suspend fun pause(yes: Boolean) = on { book.note("paused", if (yes) "yes" else "no"); _paused.value = yes }

    /**
     * What to show for a chapter, whole or not. Reads a small file, so not on the main thread.
     * Ask again whenever [chapters] changes: a page can move when its chapter becomes whole or is repaired.
     */
    fun pages(key: ChapterKey): List<Shown> {
        val row = book.rows[key.id] ?: return emptyList()
        if (row.state != State.READY && row.packed?.here == false) return emptyList() // pieces of a file are not pages
        if (row.state == State.READY) return manifest(key.id)?.pages.orEmpty().map { Shown(it.file?.let { f -> "library/${key.id}/$f" }, it.width, it.height, it.flaw) }
        // The last page is here, and its folder has moved. The row hears of that a moment later, or after the next start if the phone is full.
        val folder = if (row.staged.isNotEmpty() && disk.exists("library/${key.id}")) "library" else "staging"
        return row.list.mapIndexed { i, w ->
            val p = row.staged[i]
            Shown(p?.file?.let { "$folder/${key.id}/$it" }, p?.width?.takeIf { it > 0 } ?: w.width ?: 0, p?.height?.takeIf { it > 0 } ?: w.height ?: 0, p?.flaw)
        }
    }

    /**
     * Keeps the engine running. The open app, the transfer job and the worker all call this, together if need be.
     * Returns when nothing can be done for [patienceMs], or nothing has arrived for [giveUpMs]. The result says what it is
     * waiting for. Whoever has less time than that has to say so, or nobody ever learns that a server is off. Cancel it to stop.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun work(patienceMs: Long = Long.MAX_VALUE, giveUpMs: Long = rules.giveUp): Rest {
        var counted = false
        try {
            inside { hosts++; counted = true; if (hosts == 1) engine = scope.launch { loop() } }
            if (patienceMs == Long.MAX_VALUE) awaitCancellation()
            while (true) {
                val (seen, result) = rest.mapLatest { r ->
                    if (r == null) return@mapLatest null
                    if (r.until != null && r.until - clock.wall() > patienceMs) return@mapLatest r to r
                    if (r.until == null) { delay(patienceMs); return@mapLatest r to r } // whatever it waits for may come any moment
                    val limit = if (r.whys.isNotEmpty() && r.whys.all { it == Why.DISK_FULL || it == Why.DISK_ERROR }) patienceMs else maxOf(patienceMs, giveUpMs)
                    delay(limit - (clock.running() - withContext(dispatcher) { lastGood }))
                    r to r.copy(until = clock.wall() + rules.comeBack)
                }.filterNotNull().first()
                if (withContext(dispatcher) { _rest.value == seen }) return result // or else something was asked for at the last moment
            }
        } finally {
            if (counted) withContext(NonCancellable + dispatcher) {
                if (--hosts == 0) { engine?.cancel(); engine = null; for (f in flights.toList()) land(f); store.attempt { book.flush() }; _rest.value = null; publish() } // or a worker that is stopped every nine minutes never counts what it has used
            }
        }
    }

    /** Runs to its end even if the screen that asked is closed in the meantime. */
    private suspend fun on(block: suspend () -> Unit) = scope.async { inside(block) }.await()

    private suspend fun inside(block: suspend () -> Unit) = withContext(dispatcher) {
        if (!_started.value) {
            book.load(); store.recover()
            store.attempt { book.put(book.rows.filterValues { it.lane == Lane.OPENED }.mapValues { (_, r) -> r.copy(lane = Lane.NEXT_UP) }) } // nothing is open yet
            _paused.value = book.note("paused") == "yes"
            for ((id, r) in book.rows.entries.sortedBy { it.value.asideUntil }) if (r.why == Why.PAGE_REFUSED || r.why == Why.PAGES_GONE || r.why == Why.LINE_TOO_BAD) { blamed[id] = emptySet(); if (r.asideFor > 0) own += id }
            store.attempt { moved() }; publish(); _started.value = true
        }
        lastGood = clock.running()
        try { block() } finally { _rest.value = null; publish(); signal.trySend(Unit) }
    }

    // ---- The queue ----------------------------------------------------------------------------------------------

    /** Running time of the last thing that arrived, or was asked for. */
    private var lastGood = 0L
    private var hosts = 0
    private var engine: Job? = null

    /** One request on its way. [source] is [Row.from]. [index] is [LIST] for a page list. [counts] towards the daily limit on mobile data. */
    private class Flight(val id: String, val source: String, val index: Int, val since: Long, val counts: Boolean, val inside: Boolean) {
        lateinit var job: Job; @Volatile var arrived = 0L
        /** What had arrived at the last look, and how many later pages of its chapter were quicker. */
        var seen = 0L; var overtaken = 0
        /** How much of it has been written down already. */
        var told = 0L; val untold get() = arrived - told
        /** What has come of the page, and how much of that was there before. */
        var begun: Half? = null; var had = 0
    }

    private class Landed(val flight: Flight, val reply: Any)

    private val inbox = ArrayDeque<Landed>()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val flights = LinkedHashSet<Flight>()

    /** A page list from the source, [at] a running time. [stale] asks for a new one, [looks] counts the last looks, [landed] the pages since. */
    private class Listing(val size: Int, val at: Long, var landed: Int = 0, var looks: Int = 0, var stale: Boolean = false, val fetch: suspend (index: Int, begun: Half, arrived: (Long) -> Unit) -> Any)

    private val lists = HashMap<String, Listing>()
    /** Chapters whose staged files have been checked since the start. */
    private val checked = HashSet<String>()
    private val pageWait = HashMap<Pair<String, Int>, Long>()
    private val lineWait = HashMap<String, Long>()
    private val lineTrouble = HashMap<String, Int>()
    private val nextRequest = HashMap<String, Long>()
    /** Running time of the last sign of life from a source. */
    private val heard = HashMap<String, Long>()
    /** Sources that take long before they send anything, or a line on which everything does. They get more time than [Rules.quiet]. */
    private val slowStart = HashMap<String, Long>()
    /** The page of an open chapter that somebody waits for. */
    private var wanted: Pair<String, Int>? = null
    /** What has come of pages whose request was cut or called back, so that the next one only asks for the rest. Only a few, because they are in memory. */
    private val halves = LinkedHashMap<Pair<String, Int>, Half>()
    /** How far a page has ever come, how many cuts in a row have brought next to nothing more, and how many requests since then no answer at all. */
    private class Far(var at: Int = 0, var poor: Int = 0, var mute: Int = 0)
    private val far = HashMap<Pair<String, Int>, Far>()

    /** Pages on their way, and what has come of them so far. The only thing in here that every thread may read. */
    private val coming = ConcurrentHashMap<Pair<String, Int>, Half>()

    /** What is here of a page that isn't here yet. It grows while somebody looks at it. Null if nothing of it has been asked for. */
    fun begun(key: ChapterKey, page: Int): Half? = coming[key.id to page]

    /** What was cut stays in sight only for somebody who has the chapter open. */
    private fun lookAway(f: Flight) { if (book.rows[f.id]?.lane != Lane.OPENED) coming -= f.id to f.index }

    /** Keeps what has come of a page that didn't come to its end. Returns how much further that is than ever before. */
    private fun hold(f: Flight, isCut: Boolean = false, isAnswered: Boolean = true): Int {
        val begun = f.begun?.takeIf { it.count > 0 || f.had > 0 } ?: return 0; val key = f.id to f.index; val enough = rules.piece / 64; val was = far.getOrPut(key, ::Far)
        val more = (begun.count - was.at).coerceAtLeast(0); was.at += more
        if (more >= enough) { was.poor = 0; was.mute = 0 } else if (isCut) if (isAnswered) was.poor++ else was.mute++ // without a line nobody knows yet what the server can do
        val isUseless = was.poor >= 3 || was.mute >= rules.cuts
        if (isUseless) was.mute = 0 else begun.next(enough)?.let { halves[key] = it } // or else the server can't send the rest, whatever it says
        while (halves.size > 1 && (halves.size > 6 || halves.values.sumOf { it.count } > 16 shl 20)) halves -= halves.keys.first()
        return more
    }

    private fun forgetHalves(id: String, which: (Int) -> Boolean = { true }) { for (all in listOf(halves.keys, far.keys, coming.keys)) all.removeAll { it.first == id && which(it.second) } }

    /** Pages that were asked for a second time because later ones had come first. That happens once. */
    private val hurried = HashSet<Pair<String, Int>>()
    /** Cuts of a chapter since its last good page. */
    private val cutInARow = HashMap<String, Int>()
    private val refusedSince = HashMap<String, Long>()
    private val refusedInARow = HashMap<String, LinkedHashSet<Pair<String, Int>>>()
    private val chapterAtFault = HashMap<String, String>()
    /** Requests of a chapter that got no answer at all, one after the other. */
    private val silent = HashMap<String, Int>()
    /** Chapters that got no answer several times, passed over to see whether another one does. */
    private val skipped = LinkedHashSet<String>()
    private val skippedAt = HashMap<String, Long>()
    /** Growing chapters with a page that never gets any answer. If their list still comes when it is asked for once more, they are [probed], and then it is the page and not the line. */
    private val probing = HashSet<String>()
    private val probed = HashSet<String>()
    /** Chapters that were silent while another one got an answer. The second time, it is the chapter and not the line. */
    private val doubted = HashSet<String>()
    /** Chapters that got nothing but refusals or cuts the last time. The others of their source go first until one of their own pages arrives. */
    private val blamed = LinkedHashMap<String, Set<Int>>()
    /** Pages that were refused when their chapter last failed. They come last until they arrive, whatever the other pages do. */
    private val badPages = HashMap<String, Set<Int>>()
    /** Chapters that failed while others of their source did not, so it is no news about the source if they do so again. */
    private val own = HashSet<String>()
    private val ownInARow = HashMap<String, HashSet<String>>()
    private var diskWait = 0L
    private var diskWaits = 0
    private var diskWhy = Why.DISK_FULL
    private val diskFails = HashMap<String, Int>()
    /** Saved chapters the disk could not read back after a restart. Left alone for an hour. */
    private val unreadable = HashMap<String, Long>()
    private fun unsettled() = store.unsettled().filter { (unreadable[it] ?: 0) <= clock.running() }
    private var atOnce = rules.atOnce
    private var frozen = false
    /** Bytes and the time they took, the recent ones counting most. Two pages at once share the line, so the line is measured and not the page. */
    private var paceBytes = 0.0
    private var paceTime = 0.0
    private var measured = 0L
    private var pageBytes = 0.0
    private val waiting = HashMap<String, Pair<Why, Long?>>()

    private suspend fun loop() {
        val watch = scope.launch { merge(net, settings).collect { signal.trySend(Unit) } }
        var lastNet = net.value; var lastWifi = book.note("wifi")?.let { it == "yes" } ?: lastNet.wifi; if (lastNet.online) book.jot("wifi", if (lastWifi) "yes" else "no")
        try {
            while (true) {
                var wake: Long; var failed = false
                try {
                    if (net.value != lastNet) { lastNet = net.value; newLine() }
                    if (lastNet.online && lastNet.wifi != lastWifi) { // another line, and perhaps a better one
                        lastWifi = lastNet.wifi; book.jot("wifi", if (lastWifi) "yes" else "no"); book.put(book.rows.filterValues { it.why == Why.LINE_TOO_BAD }.mapValues { (id, r) -> r.again().copy(asideFor = if (inOneGo(id, r)) r.asideFor else 0) })
                        for ((s, b) in book.sources) if (b.why == Why.LINE_TOO_BAD) book.put(s, SourceRow())
                    }
                    for (f in flights) if (f.arrived > f.seen) began(f)
                    val cut = frozen && flights.any { !it.inside } // pages from the app say nothing about the line
                    while (true) {
                        val l = inbox.removeFirstOrNull() ?: break
                        if (!flights.remove(l.flight)) continue
                        if (!frozen || l.reply !is Reply.Line && l.reply !is IOException) handle(l.flight, l.reply) else { if (l.flight.counts) addMobile(l.flight.untold); spent(l.flight); hold(l.flight) }
                    }
                    try { moved() } catch (e: IOException) { if (disk.free() >= rules.spareDisk) throw e } // a full phone is what [fill] looks for first
                    // The phone froze the app. What was on its way is dead, and nobody is to blame.
                    if (frozen) for (f in flights.toList()) land(f)
                    if (cut) { newLine(); atOnce = 1 }
                    for (f in flights.toList()) { val why = book.rows[f.id]?.let(::barrier); if (why != null && why != Why.NO_CONNECTION) land(f) }
                    for (f in flights.toList()) if (f.overtaken >= rules.overtaken && late(f) && hurried.add(f.id to f.index)) land(f)
                    for (f in flights) tell(f)
                    unsettled().firstOrNull()?.let { try { store.verify(it, gapsToo = false) } catch (_: IOException) { unreadable[it] = clock.running() + rules.asideFirst } }
                    wake = fill()
                } catch (e: Throwable) { // also too little memory: no chapter may end all downloads
                    onError(e as? Exception ?: RuntimeException(e)); checked.clear(); waitForDisk(); wake = diskWait; failed = true
                }
                publish()
                val settling = !failed && unsettled().isNotEmpty(); val flying = flights.isNotEmpty(); val now = clock.running()
                _rest.value = if (settling || flights.any { !dead(it.source) || it.arrived > 0 }) null else Rest( // looking whether a dead server is back is no work
                    if (flying) clock.wall() else if (wake == Long.MAX_VALUE) null else clock.wall() + (wake - now).coerceAtLeast(0), waiting.values.mapTo(HashSet()) { it.first })
                if (settling) yield() else withTimeoutOrNull((wake - now).coerceIn(1, if (flying) rules.beat else rules.look)) { signal.receive() }
                frozen = flying && clock.running() - now > rules.beat + rules.frozen
            }
        } finally { watch.cancel() }
    }

    /** Everybody gets one try at once. What is known about chapters that never answer stays, because some lines change every few minutes. */
    private fun newLine() { lineWait.clear(); skipped.clear(); probing.clear(); probed.clear() }

    /** Whether the chapter came inside the app. Null if its source is not there, or cannot say. */
    private fun isInside(key: ChapterKey) = try { source(key.source)?.isInside(key) } catch (_: Exception) { null }

    /**
     * A new version of the app can bring a chapter along, or leave it out again. What was held against it before was about other files. And the
     * pictures in the app can be smaller ones than those of the site, so the two are not mixed: the chapter starts anew. A saved one stays until then.
     */
    private fun moved() {
        for ((id, r) in book.rows) if (r.needsWork) {
            val now = isInside(r.label.key) ?: continue
            if (now == r.inside) continue
            if (r.packed?.here == true) { // it only has to be unpacked, wherever it came from. But no gaps are accepted, now that there is another place to get it from
                if (r.packed.damaged > 0) book.put(id, r.copy(packed = r.packed.copy(damaged = 0))); continue
            }
            land(id); forgetWaits(id); forgetFile(id); lists -= id; blamed -= id; badPages -= id; own -= id
            if (r.state == State.READY && !r.renew && r.staged.isEmpty() && r.fix == r.suspect.keys) { // it is whole, and there was only a suspicion
                book.put(id, r.again().copy(fix = emptySet(), suspect = emptyMap())); store.attempt { store.settleRepair(id) }; continue
            }
            book.put(id, r.copy(inside = now, asideUntil = 0, asideFor = 0, why = null, trouble = emptyMap(), packed = null, list = emptyList(), staged = emptyMap(), renew = r.state == State.READY, suspect = emptyMap()))
            store.attempt { store.drop(id) } // what the disk does not let go of now goes when the chapter is saved
        }
    }

    /** Calls a request back. Nobody is blamed, but the bytes were paid for. */
    private fun land(f: Flight) { if (flights.remove(f)) { f.job.cancel(); if (f.counts) addMobile(f.untold); spent(f); hold(f); lookAway(f) } }
    private fun land(id: String) { for (f in flights.filter { it.id == id }) land(f) }
    private fun forgetWaits(id: String) { pageWait.keys.removeAll { it.first == id }; hurried.removeAll { it.first == id } }
    private fun forgetLine(id: String) { skipped -= id; silent -= id; doubted -= id; probing -= id; probed -= id; book.rows[id]?.let { lineWait -= it.from } }

    private fun wantedOf(id: String) = wanted?.takeIf { it.first == id }?.second

    /**
     * An open chapter waits for a place on the line. The page of another chapter that would keep it waiting the longest makes room, and so does one from before
     * the place somebody has jumped to, and any other for the very page that they wait for. But only if its server can send the rest of it later, so nothing has to come twice.
     */
    private fun makeWay(id: String, row: Row, air: List<Flight>): Boolean {
        if (row.lane != Lane.OPENED || row.inside) return false
        val from = wantedOf(id) ?: 0; val mine = air.filter { it.id == id }; val now = clock.running(); val missing = missing(row)
        fun canGo(i: Int) = mine.none { it.index == i } && !tired(row, i) && (pageWait[id to i] ?: 0) <= now
        val isNext = wantedOf(id)?.let { it in missing && canGo(it) } == true
        if (lists[id].let { it == null || it.stale }) { if (mine.isNotEmpty()) return false }
        else if (!isNext && missing.none { it >= from && it !in badPages[id].orEmpty() && canGo(it) }) return false
        fun rest(f: Flight): Long { val b = f.begun?.takeIf { it.isSure && it.count - f.had >= rules.piece / 64 } ?: return 0; return (b.size - b.count) * (now - f.since) / (b.count - f.had) }
        val longest = air.filter { !it.inside && (it.id != id || isNext || it.index in 0 until from) }.maxByOrNull(::rest)?.takeIf { rest(it) > rules.firstWait } ?: return false
        land(longest); return true
    }

    /** Something of it has arrived. */
    private fun began(f: Flight) {
        val now = clock.running(); heard[f.source] = now
        if (f.seen == 0L) { val took = now - f.since; if (took >= rules.quiet) slowStart[f.source] = (took * 2).coerceAtMost(rules.quiet * 4) else if (took < rules.quiet / 2) slowStart -= f.source }
        f.seen = maxOf(f.arrived, 1)
    }

    /** Nothing of it has arrived for a long time. On a slow line that can still be all right, so it is not called back. */
    private fun late(f: Flight) = f.arrived == 0L && f.seen == 0L && clock.running() - f.since >= (slowStart[f.source] ?: rules.quiet)
    private fun heardSince(f: Flight) = (heard[f.source] ?: -1) > f.since
    /** Others need not wait for this one: it is late, or its server says nothing at all. */
    private fun quiet(f: Flight) = late(f) || f.arrived == 0L && f.seen == 0L && flights.any { it.source == f.source && late(it) && !heardSince(it) }

    /** What keeps this chapter from being fetched right now, apart from its own waits. */
    private fun barrier(row: Row): Why? {
        val n = net.value; val s = source(row.label.source)
        return when {
            _paused.value && row.lane != Lane.OPENED -> Why.PAUSED
            s == null -> Why.SOURCE_MISSING
            row.inside -> null
            s.limits.local && !n.leadsHome -> if (n.wifi) null else Why.NEEDS_WIFI
            !n.online -> Why.NO_CONNECTION
            !n.metered || row.onMobile -> null
            row.lane == Lane.NEXT_UP && settings.value.nextUpOnMobile == true -> {
                val atOnce = row.packed?.let { maxOf(it.atLeast, if (it.whole) it.size else 0) } ?: 0; val limit = settings.value.mobileBytesPerDay
                val told = flights.sumOf { if (it.counts && it.id == row.label.key.id) it.told else 0 } // it was allowed to start
                if (atOnce >= limit) Why.NEEDS_WIFI else if (mobileToday() - told + atOnce >= limit) Why.DAILY_LIMIT else null
            }
            else -> Why.NEEDS_WIFI
        }
    }

    /** Whether what this chapter fetches counts towards the daily limit on mobile data. */
    private fun counts(row: Row) = !row.inside && net.value.metered && row.lane == Lane.NEXT_UP && !row.onMobile

    private sealed interface Step
    /** Something changed: look at the same chapter again. */
    private data object Again : Step
    /** Nothing to do for this chapter now. The one behind it may go ahead. */
    private class Pass(val until: Long = Long.MAX_VALUE) : Step
    /** This is the chapter of its source to work on, but not yet. Other sources may use the time. */
    private class Later(val until: Long) : Step
    /** This is the chapter to work on, but not yet. Nothing behind it may start. */
    private class Hold(val until: Long = Long.MAX_VALUE) : Step

    /** Starts as many requests as the rules allow. Returns when to look again, in running time. */
    private fun fill(): Long {
        waiting.clear()
        for ((id, r) in book.rows) if (r.untidy && !r.needsWork && id !in store.reading) store.attempt { store.sweep(id) } // it did not work right after the repair
        // Once every chapter of a source has been silent, they start from the top, whatever the other sources are doing. The others may be far behind, so not later than in five minutes.
        for ((from, ids) in skipped.groupBy { book.rows[it]?.from }) if (flights.none { it.source == from } && (clock.running() - maxOf(skippedAt[from] ?: 0, nextRequest[from] ?: 0) > rules.pauseFirst ||
            book.rows.none { (id, r) -> r.from == from && r.needsWork && id !in skipped && r.asideUntil <= clock.wall() && barrier(r) == null })) { skipped -= ids.toSet(); silent -= ids.toSet() }
        val (inside, others) = book.rows.entries.filter { it.value.needsWork }.sortedWith(compareBy({ it.value.lane }, { it.value.place }, { it.key })).partition { it.value.inside }
        return minOf(fill(inside), fill(others)) // what came inside the app needs no line, so neither of the two has to wait for the other
    }

    private fun fill(todo: List<Map.Entry<String, Row>>): Long {
        var wake = Long.MAX_VALUE
        // One that has failed lets the others of its source go first, but not those of other sources.
        val order = blamed.keys.withIndex().associate { (i, id) -> id to i } // the one that failed last goes last
        val turns = todo.groupBy { it.value.lane to it.value.from }.mapValues { (_, l) -> l.map { it.key }.sortedBy { if (book.rows.getValue(it).let { r -> r.asideUntil > clock.wall() || barrier(r) != null }) Int.MAX_VALUE else order[it] ?: -1 }.iterator() }
        val later = HashSet<String>()
        for ((_, r) in todo) {
            if (r.from in later) continue
            val id = turns.getValue(r.lane to r.from).next()
            var step = advance(id)
            while (step == Again) step = advance(id)
            if (step is Pass) wake = minOf(wake, step.until)
            if (step is Later) { wake = minOf(wake, step.until); later += r.from }
            if (step is Hold) return minOf(wake, step.until)
        }
        return wake
    }

    private fun advance(id: String): Step {
        val row = book.rows[id]?.takeIf { it.needsWork } ?: return Pass()
        val now = clock.running(); val wall = clock.wall()
        // For an open chapter it is worth to do nothing for a few seconds. And on a slow line, where another page would take the only place for a minute.
        fun later(until: Long): Step = if (!row.inside && (row.lane == Lane.OPENED || atOnce < rules.atOnce) && until - now <= rules.beat) Hold(until) else Later(until)
        fun blocked(why: Why, until: Long? = null): Step { waiting[id] = why to until; return Pass(if (until == null) Long.MAX_VALUE else now + until - wall) }

        if (row.packed != null && diskWait <= now && row.asideUntil <= wall) { // what is left to do needs no network
            if (row.packed.here) return if (row.packed.needs > 0 && row.staged.isEmpty() && disk.free() < rules.spareDisk + row.packed.needs) blocked(Why.DISK_FULL, wall + rules.busyFirst) else unpack(id, row)
            if (row.packed.size >= 0 && missing(row).isEmpty()) { try { if (check(id)) return Again } catch (_: IOException) { diskTrouble(id); return Hold(diskWait) }; return finish(id, row, null) }
        }
        barrier(row)?.let { return blocked(it, if (it == Why.DAILY_LIMIT) LocalDate.ofEpochDay(day() + 1).atStartOfDay(clock.zone()).toInstant().toEpochMilli() else null) }
        val aside = if (row.asideFor > 0) row.asideFor else rules.asideFirst
        if (row.asideUntil > wall + aside) { book.put(id, row.copy(asideUntil = wall + aside)); return Again } // the phone's clock was set back
        if (row.asideUntil > wall) return blocked(row.why ?: Why.PAGE_REFUSED, maxOf(row.asideUntil, book.sources[row.from]?.let { minOf(it.blockedUntil, wall + it.blockedFor) } ?: 0))
        val from = row.from; val s = source(row.label.source)!!
        val block = book.sources[from]
        if (block?.why == Why.SIGN_IN) return blocked(Why.SIGN_IN)
        if (block != null && block.blockedUntil > wall + block.blockedFor) { book.put(from, block.copy(blockedUntil = wall + block.blockedFor)); return Again }
        if (block != null && block.blockedUntil > wall) return blocked(block.why ?: Why.SERVER_BUSY, block.blockedUntil)
        if (row.asideUntil > 0) { book.put(id, row.copy(asideUntil = 0, why = null)); return Again }
        val need = rules.spareDisk + (row.packed?.let { it.size.coerceAtLeast(0) * 2 - maxOf(row.staged.values.sumOf { p -> p.bytes.toLong() }, disk.size(store.zip(id))) }?.coerceAtLeast(0) ?: 0) // the rest of the file, and its pages beside it
        val free = if (diskWait <= now) disk.free() else Long.MAX_VALUE
        if (free < rules.spareDisk) { diskWait = now + rules.busyFirst; diskWhy = Why.DISK_FULL }
        else if (free < need) return blocked(Why.DISK_FULL, wall + rules.busyFirst) // only this one is too big
        if (diskWait > now) { waiting[id] = diskWhy to null; return Hold(diskWait) }
        val line = lineWait[from] ?: 0; val silence = if (s.limits.local) Why.SERVER_NOT_REACHABLE else Why.NO_CONNECTION
        if (id in skipped) return blocked(silence)
        if (line > now) {
            if (!dead(from)) return later(line)
            waiting[id] = silence to null
            return Pass(line) // one server that is switched off must not hold up the others
        }
        try { if (check(id)) return Again } catch (_: IOException) { diskTrouble(id); return Hold(diskWait) }
        if (dead(from) && flights.any { it.source == from }) return blocked(silence) // one at a time, to see whether it is back
        val ours = flights.filter { it.source == from }; val air = flights.filter { it.inside == row.inside && !dead(it.source) }
        if (air.count { !quiet(it) } >= if (row.inside) rules.atOnce else atOnce) return if (makeWay(id, row, air)) Again else Hold()
        if (!row.inside && atOnce < rules.atOnce && row.lane != Lane.OPENED && air.size >= rules.atOnce) return Hold() // when a slow line is back, all that waited in silence comes at once
        if (ours.size >= if (row.inside) rules.atOnce else s.limits.atOnce) return if (makeWay(id, row, ours)) Again else if (ours.all(::quiet)) Pass() else Hold()
        nextRequest[from]?.let { if (it > now) return if (row.inside || it - now > spacing(s)) later(it) else Hold(it) }

        val mine = flights.filter { it.id == id }
        val missing = missing(row)
        val listing = lists[id]
        if (listing == null || listing.stale || listing.size != row.list.size) {
            if (mine.isNotEmpty()) return if (mine.all(::quiet)) Pass() else Hold()
            if (tired(row, LIST)) {
                // Every page is here, only the last look at the list fails. Once more in an hour, then it is saved without.
                if (missing.isEmpty() && row.list.isNotEmpty() && row.asideFor > 0) return finish(id, row, null)
                fail(id, Why.PAGE_REFUSED, if (missing.isEmpty() && row.list.isNotEmpty()) rules.asideFirst else 0); return Again
            }
            pageWait[id to LIST]?.let { if (it > now) return later(it) }
            val archives = if (openArchive != null) s as? ArchiveSource else null
            launch(id, row, LIST) { archives?.archive(row.label.key) ?: s.pages(row.label.key) }; return Again
        }
        val first = wantedOf(id)
        // The pages that were refused the last time come last. In a saved chapter the new ones come first, because without them there is no need for the others.
        val left = missing.filter { i -> mine.none { it.index == i } }.sortedWith(compareBy({ it != first }, { it in badPages[id].orEmpty() || (row.trouble[it]?.failsSince ?: 0) > 0 }, { row.grows && it < row.pages }, { first != null && it < first }))
        val next = left.firstOrNull { !tired(row, it) && (pageWait[id to it] ?: 0) <= now }
        if (next != null) {
            if (row.grows) try { if (store.takeOver(id, next)) { written(id); return Hold(now) } } catch (_: IOException) { diskTrouble(id); return Hold(diskWait) }
            // A file in one go was started because all of it fits into the limit of the day. Nothing else may use that up in the meantime.
            if (counts(row) && flights.any { f -> f.id != id && f.counts && book.rows[f.id]?.let { inOneGo(f.id, it) } == true }) return Hold()
            if (next < listing.size) { val begun = halves.remove(id to next) ?: Half(); launch(id, row, next, begun) { listing.fetch(next, begun, it) } } else book.put(id, row.copy(fix = row.fix - next))
            return Again
        }
        val soonest = left.filter { !tired(row, it) }.minOfOrNull { pageWait[id to it] ?: 0 }
        if (mine.isNotEmpty()) return if (mine.all(::quiet)) Pass(soonest ?: Long.MAX_VALUE) else Hold(soonest ?: Long.MAX_VALUE)
        if (soonest != null) return later(soonest)
        if (left.isEmpty()) return finish(id, row, listing)
        val troubles = left.map { row.trouble.getValue(it) }
        when {
            troubles.all { it.cuts >= cuts(row) } -> tooManyCuts(id)
            // Broken pictures, and no fault of the server. One more look in an hour, and then when it is time to take them as they are.
            troubles.all { it.brokenSha != null } -> { val since = troubles.maxOf { it.brokenSince }; stepAside(id, Why.PAGE_REFUSED, if (abs(wall - since) < rules.asideFirst) rules.asideFirst else (since + rules.sameBrokenAfter - wall).coerceIn(0, rules.asideLongest)) }
            // Nothing of it came, so it may well be the server. A chapter that comes as one file has only this one "page".
            row.state != State.READY && row.staged.isEmpty() && left.size == listing.size && troubles.none { it.lostSince > 0 } -> fail(id, Why.PAGE_REFUSED)
            // A few pages of a chapter say nothing about the source.
            else -> stepAside(id, if (troubles.all { it.lostSince > 0 }) Why.PAGES_GONE else Why.PAGE_REFUSED)
        }
        return Again
    }

    /** Looks once whether the pages that were kept are still good. True if it had to. */
    private fun check(id: String): Boolean { if (id in checked) return false; store.checkStaged(id); return checked.add(id) }

    private fun manifest(id: String) = try { store.manifest(id) } catch (_: IOException) { null }

    private fun missing(row: Row) = (if (row.state == State.READY && !row.renew) row.fix.sorted() else row.list.indices.toList()).filter { it !in row.staged }

    private fun tired(row: Row, index: Int) = row.trouble[index]?.let { it.tries >= tries(row) || it.cuts >= cuts(row) } == true
    private fun tries(row: Row) = if (row.asideFor > 0) rules.tries / 2 else rules.tries
    /** Fewer once it has stepped aside for that, because every cut costs data. */
    private fun cuts(row: Row) = if (row.asideFor > 0) rules.cuts / 4 else rules.cuts
    private fun dead(source: String) = (lineTrouble[source] ?: 0) >= 3

    /** The time between two requests that the source asks for. */
    private fun spacing(s: PageSource) = (1000 / s.limits.requestsPerSecond.coerceAtLeast(0.001)).toLong()

    private fun launch(id: String, row: Row, index: Int, begun: Half? = null, request: suspend (arrived: (Long) -> Unit) -> Any) {
        val f = Flight(id, row.from, index, clock.running(), counts(row), row.inside); f.begun = begun; f.had = begun?.count ?: 0; if (begun != null) coming[id to index] = begun
        if (!f.inside) {
            nextRequest[f.source] = clock.running() + spacing(source(f.source)!!)
            if (flights.none { !it.inside }) measured = clock.running()
        }
        flights += f
        f.job = scope.launch {
            val reply = try {
                // Only a list needs this. A page has no limit as long as something arrives, and the fetcher watches that.
                if (index == LIST) withTimeout(rules.listWithin) { request {} } else request { f.arrived = it }
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive() // called back, or else a time limit inside the source
                IOException("timed out")
            } catch (e: Exception) { e } catch (e: Throwable) { RuntimeException(e).also(onError) } // such as a page nested too deep for the stack
            inbox += Landed(f, reply); signal.trySend(Unit)
        }
    }

    private fun handle(f: Flight, answer: Any) {
        if (answer !is Reply.Line && answer !is IOException) coming -= f.id to f.index else lookAway(f)
        val row = book.rows[f.id]?.takeIf { it.needsWork } ?: run { if (f.counts) addMobile(f.untold); return } // it can have become whole without this one
        val reply = when {
            answer is Reply.Body && !answer.sure && answer.bytes.isEmpty() -> Reply.Line("closed before anything came")
            // There is no server behind it that could be busy, or want a password.
            f.inside && (answer is Reply.No && answer.status in listOf(401, 429, 503) || answer is SourceException && answer.problem in listOf(Problem.SIGN_IN, Problem.BUSY)) -> Reply.No(0)
            else -> answer
        }
        if (reply !is Reply.Line && reply !is IOException) answered(f)
        if (reply is Reply.Body || reply is Reply.Piece || reply is Reply.Whole) lastGood = clock.running()
        when (reply) {
            is List<*> -> @Suppress("UNCHECKED_CAST") listed(f.id, row, reply as List<PageRef>)
            is ArchiveRef -> archived(f.id, row, reply)
            is Reply.Body -> if (row.packed == null) far.remove(f.id to f.index).let { body(f, row, reply.bytes, reply.sure, reply.fresh) } else refused(f, row)
            is Reply.Piece -> piece(f, row, reply)
            is Reply.Whole -> whole(f, row, reply)
            is Reply.TooBig -> tooBig(f, row, reply.size)
            is NoComic -> { if (f.counts) addMobile(reply.read); ok(f); noUse(f.id, Why.NOT_A_CBZ) }
            is Reply.Changed -> { // it costs all that is here, so only if it says so again a moment later. Two answers of the same moment count once
                val at = oddAt[f.id]
                if (row.staged.isEmpty() || at != null && f.since > at) otherFile(f, row) else { oddAt.putIfAbsent(f.id, clock.running()); nextRequest[f.source] = clock.running() + backoff(0) }
            }
            is Reply.No -> { if (f.counts) addMobile(f.untold); hold(f); no(f, row, reply) } // mostly nothing, but a page without an end is only given up after 32 MB
            is Reply.Line -> line(f, row, reply.bytes, reply.part?.fresh ?: hold(f, isCut = true, reply.isAnswered), at = f.begun?.count?.toLong()?.takeIf { it > 0 } ?: reply.bytes)
            is IOException -> { hold(f, isCut = true, isAnswered = false); line(f, row, 0) }
            is SourceException -> when (reply.problem) {
                Problem.SIGN_IN -> signIn(f.source)
                Problem.BUSY -> busy(f.source, reply.retryAfterMs)
                Problem.NOT_ALLOWED -> { noList(f.id, row); stepAside(f.id, Why.NOT_ALLOWED, rules.asideLongest) }
                Problem.GONE -> gone(f.id, row)
                Problem.BROKEN -> refused(f, row)
            }
            else -> refused(f, row) // a source that trips over its own feet must not take the queue with it
        }
    }

    private fun signIn(source: String) = book.put(source, (book.sources[source] ?: SourceRow()).copy(why = Why.SIGN_IN))

    /** The source does not have this chapter any more. If all its pages are here, it is saved at the second look. */
    private fun gone(id: String, row: Row) { when {
        missing(row).isNotEmpty() || row.list.isEmpty() -> { noList(id, row); stepAside(id, Why.PAGES_GONE) }
        row.asideFor > 0 -> finish(id, row, null)
        else -> stepAside(id, Why.PAGES_GONE)
    } }

    /** The source has no list of a longer version to give, or none that can be used. */
    private fun noList(id: String, row: Row) { if (row.grows) book.put(id, row.copy(trouble = row.trouble + (LIST to (row.trouble[LIST] ?: Trouble()).failing(row)))) }

    /** Remembers since when the server has failed to give this, if it belongs to a longer version. That alone decides when it is over, see [makeDo]. */
    private fun Trouble.failing(row: Row) = if (row.grows && failsSince == 0L) copy(failsSince = clock.wall()) else this

    private fun listed(id: String, was: Row, refs: List<PageRef>) {
        if (refs.isEmpty()) return gone(id, was)
        if (refs.size > MOST_PAGES) { noList(id, was); return stepAside(id, Why.PAGE_REFUSED, rules.asideLongest * 7) } // no chapter is that long, and a row in the database can't be either
        val before = if (was.packed == null) was else { forgetFile(id); store.drop(id); was.copy(packed = null, renew = false, list = emptyList(), staged = emptyMap(), trouble = emptyMap()) } // it used to be one file
        val row = before.copy(trouble = before.trouble - LIST)
        if (row.grows && refs.size <= row.pages) return stays(id)
        val wants = refs.map { Want(it.name, it.bytes, it.sha256?.lowercase(), it.width, it.height) }
        lists[id] = Listing(refs.size, clock.running(), looks = lists[id]?.looks ?: 0) { i, begun, arrived -> fetcher.get(refs[i], begun, arrived) }
        if (row.state == State.READY) {
            val old = try { store.manifest(id) } catch (_: IOException) { lists -= id; return diskTrouble(id) }?.pages.orEmpty() // without it, nobody knows whether the numbers still mean the same pages
            if (remnant(old, wants.size)) { book.put(id, row); return stepAside(id, Why.PAGES_GONE) }
            if (!row.renew) {
                if (same(old.map { it.name }, wants.map { it.name })) { book.put(id, row.copy(list = wants)); return }
                store.drop(id)
                for (sha in row.suspect.values) book.jot("repeat/$sha", ASKED + id) // it comes again with all the others, and [audit] sees whether it is still the same
                val fix = if (row.grows) row.fix - row.suspect.keys else row.fix // if it is given up, a mere suspicion must not bring all of it once more
                book.put(id, row.copy(list = wants, staged = emptyMap(), renew = true, fix = fix, suspect = emptyMap())); return
            }
        }
        val same = same(row.list.map { it.name }, wants.map { it.name })
        // Pages whose name is still in the same place are good. The files of the others go when the chapter is saved.
        fun stays(i: Int) = same || row.list.getOrNull(i)?.name.let { it != null && it == wants.getOrNull(i)?.name }
        forgetHalves(id) { !stays(it) }
        if (probing.remove(id)) probed += id
        // How long a page has been failing goes by its place, because some sources give all of them new names with each one that they add. So does the broken file that came for it, which counts only if it comes again.
        val failing = row.trouble.filterValues { it.failsSince > 0 }.mapValues { (_, t) -> Trouble(brokenSha = t.brokenSha, brokenSince = t.brokenSince, failsSince = t.failsSince) }
        book.put(id, row.copy(list = wants, staged = row.staged.filterKeys(::stays), trouble = failing + row.trouble.filterKeys(::stays)))
    }

    /** There is no longer version after all. The saved one stays as it is, and [Row.grown] remembers not to ask for the same again. */
    private fun stays(id: String) {
        land(id); lists -= id; forgetWaits(id); forgetHalves(id); cutInARow -= id; badPages -= id; store.attempt { store.unmark(id) }; val row = book.rows.getValue(id)
        // Untidy, because a save that failed halfway may have left files in the library.
        book.put(id, row.copy(fix = row.fix - row.pages, renew = false, list = emptyList(), staged = emptyMap(), trouble = emptyMap(), asideUntil = 0, asideFor = 0, why = null, untidy = true))
        store.attempt { store.drop(id) } // what the disk does not let go of now goes at the next start
    }

    /**
     * Nobody waits longer than two days for what the server fails to give, be it a page of a longer version or its list, whatever the other pages do. And not at all for a page that is
     * missing in the saved version too. If nothing else is left to wait for, the longer version takes the place of the saved one with a few gaps, if it is better. Otherwise the saved
     * one stays. False if it is not over yet.
     */
    private fun makeDo(id: String): Boolean {
        store.unmark(id); val row = book.rows.getValue(id); val saved = store.manifest(id)?.pages.orEmpty(); val lost = missing(row)
        // If it is the line that cuts it now, that is no fault of the server.
        fun isOld(i: Int) = row.trouble[i]?.let { it.failsSince > 0 && it.cutAt >= 0 && abs(clock.wall() - it.failsSince) >= rules.asideLongest * 2 } == true
        // Only if the pages before it are the same, or else another page may stand there now.
        fun isKnown(i: Int) = i < saved.size && (0..i).all { saved[it].file == null || saved[it].sha256 == row.staged[it]?.sha256 }
        val given = lost.filter { isOld(it) || isKnown(it) }; val isAll = given.size == lost.size; val tooMany = given.size + row.staged.count { it.value.file == null } > rules.gaps
        if (!isOld(LIST) && !tooMany && (!isAll || lost.isEmpty())) return false
        land(id)
        val isWaited = lost.any { it in row.fix && saved.getOrNull(it)?.file != null } // a page that is damaged here is asked for as long as it takes
        if (!row.renew || !isAll || tooMany || isWaited) { stays(id); return true }
        book.put(id, row.copy(staged = row.staged + lost.associateWith { Page(null, name = row.list[it].name, flaw = Flaw.GONE) })) // the trouble stays, in case the last look at the list brings new names
        finish(id, book.rows.getValue(id), if (isOld(LIST)) null else lists[id]); return true
    }

    /** Whether [now] pages are too few to take the place of the saved ones. A chapter that was taken down is often a single picture that says so. A strip that is cut into longer pages now may have half as many. */
    private fun remnant(saved: List<Page>, now: Int) = now * 4 < saved.count { it.file != null }

    /** The chapter comes as one file. The pieces of it are fetched like pages. */
    private fun archived(id: String, before: Row, ref: ArchiveRef) {
        if (before.grows) return stays(id)
        var row = before.copy(trouble = before.trouble - LIST)
        if (row.packed == null || row.state == State.READY && !row.renew) { // for a saved chapter this means all of it again: one page cannot be had alone
            store.drop(id)
            row = row.copy(packed = Packed(), list = listOf(Want()), staged = emptyMap(), renew = row.state == State.READY, suspect = emptyMap())
        }
        book.put(id, row)
        lists[id] = Listing(row.list.size, clock.running()) { index, _, arrived ->
            val now = book.rows.getValue(id); val p = now.packed!!; val have = parts[id to index]; val done = have?.bytes?.size ?: 0
            // The longest file that may come in one go: its pages need as much room again, and reading ahead has to keep to the limit of the day.
            val most = minOf(Int.MAX_VALUE.toLong(), (disk.free() + disk.size(store.zip(id)).coerceAtLeast(0) - rules.spareDisk) / 2, if (counts(now)) settings.value.mobileBytesPerDay - mobileToday() else Long.MAX_VALUE).coerceAtLeast(0)
            if (zipFailed == id) zipFailed = null
            try { store.startZip(id) } catch (e: IOException) { zipFailed = id; throw e }
            var other: NoComic? = null
            val reply = try {
                fetcher.piece(ref, index.toLong() * rules.piece + done, if (p.whole) null else rules.piece - done, p.tag ?: have?.tag, arrived, most) { at, bytes, count ->
                    if (at == 0L && p.isOther(bytes)) { other = NoComic(count.toLong()); throw IOException("no comic") } // nothing else stops a server that sends all of it
                    try { if (at == 0L && now.staged.isEmpty() && disk.size(store.zip(id)) > 0) disk.write(store.zip(id), ByteArray(0)); disk.writeAt(store.zip(id), at, bytes, count) } catch (e: IOException) { zipFailed = id; throw e }
                }
            } catch (e: IOException) { other ?: throw e }
            other?.let { return@Listing it }
            val new = reply as? Reply.Piece ?: (reply as? Reply.Line)?.part ?: return@Listing reply
            if (have != null && (new.size != have.size || new.tag != null && new.tag != have.tag)) { parts -= id to index; return@Listing Reply.Changed }
            val all = if (have == null) new else Reply.Piece(have.bytes + new.bytes, new.size, have.tag, new.fresh)
            if (reply is Reply.Piece) { parts -= id to index; all } else { parts[id to index] = all; reply }
        }
    }

    /** The file at the server is no comic. That much of it was [read] to see it. */
    private class NoComic(val read: Long)

    /** Whether a file that begins like this is something else, whatever its name says. A locked one begins like any ZIP file, so it has to have been opened once before. */
    private fun Packed.isOther(start: ByteArray) = OTHERS.any { start.beginsWith(it) } || noUse == Why.NOT_A_CBZ && start.size > 6 && start.beginsWith(ZIP_MARK) && start[6].toInt() and 1 == 1
    private fun ByteArray.beginsWith(mark: ByteArray) = size >= mark.size && mark.indices.all { this[it] == mark[it] }

    /** The file is whole, and can't become this chapter. The same one again changes nothing, so a look at its first piece once a week is enough. */
    private fun noUse(id: String, why: Why, mark: String? = null) {
        land(id); forgetFile(id); store.drop(id)
        book.put(id, book.rows.getValue(id).copy(packed = Packed(useless = mark, noUse = why), list = listOf(Want()), staged = emptyMap()))
        stepAside(id, why, rules.asideLongest * 7)
    }

    /** The good beginnings of pieces that were cut. The next request goes on behind them. In memory, so only a few. */
    private val parts = object : LinkedHashMap<Pair<String, Int>, Reply.Piece>() { override fun removeEldestEntry(eldest: Map.Entry<Pair<String, Int>, Reply.Piece>) = size > 4 }
    /** When a server first said that a file is another one now. */
    private val oddAt = HashMap<String, Long>()
    /** What is known in memory about the file of a chapter. */
    private fun forgetFile(id: String) { if (box?.first == id) shut(); oddAt -= id; parts.keys.removeAll { it.first == id }; forgetHalves(id) }

    /** All of it at once would be more than there is room for, or than the day's limit allows. Now that its size is known, it waits for that. */
    private fun tooBig(f: Flight, row: Row, size: Long) {
        if (f.counts) addMobile(f.untold)
        if (row.staged.isEmpty()) store.attempt { store.drop(f.id) }
        if (size > Int.MAX_VALUE) stepAside(f.id, Why.FILE_DAMAGED, rules.asideLongest * 7) else row.packed?.let { book.put(f.id, row.copy(packed = it.copy(size = if (f.arrived > 0) size + size / 4 else size, changes = 2, atLeast = size))) } // or a guess, if the server does not say
    }

    private fun piece(f: Flight, row: Row, r: Reply.Piece) {
        if (f.counts) addMobile(r.fresh.toLong())
        val packed = row.packed ?: return
        if (packed.size >= 0 && (r.size != packed.size || r.tag != null && r.tag != packed.tag)) return otherFile(f, row) // some leave out the mark if it is still the same
        if (r.size > LONGEST) { land(f.id); return stepAside(f.id, Why.FILE_DAMAGED, rules.asideLongest * 7) } // no comic is that long, and the list of its pieces would be more than a row in the database can hold
        if (f.index == 0 && packed.isOther(r.bytes)) { ok(f); return noUse(f.id, Why.NOT_A_CBZ) }
        if (f.index == 0 && (r.bytes.firstOrNull() == '<'.code.toByte() || r.size <= rules.piece && !r.bytes.copyOf(2).contentEquals(ZIP_MARK))) return refused(f, row) // a sign-in page, or a picture that says "not available"
        ok(f); paced(f, r.fresh); oddAt -= f.id
        if (packed.size < 0) {
            if (packed.useless == "${r.size} ${r.tag}") {
                if (packed.noUse != null) return noUse(f.id, packed.noUse, packed.useless)
                land(f.id); damagedFile(f.id, row.copy(packed = packed.copy(size = r.size, tag = r.tag))); return
            }
            val pieces = ((r.size + rules.piece - 1) / rules.piece).toInt()
            book.put(f.id, book.rows.getValue(f.id).copy(packed = packed.copy(size = r.size, tag = r.tag, atLeast = 0), list = List(pieces) { Want() }))
            lists[f.id]?.let { l -> lists[f.id] = Listing(pieces, l.at, l.landed, l.looks, l.stale, l.fetch) }
        }
        try { store.stagePiece(f.id, f.index, r.bytes); book.jot("progress", clock.wall().toString()); written(f.id) } catch (_: IOException) { diskTrouble(f.id) }
    }

    /** The server sent all of it at once, and it is in the file already. */
    private fun whole(f: Flight, row: Row, r: Reply.Whole) {
        val packed = row.packed ?: return
        // Something small that is no ZIP is an odd answer, such as a picture that says "not available". A damaged file would have to wait much longer.
        try { if (r.size <= rules.piece && disk.readAt(store.zip(f.id), 0, minOf(2, r.size.toInt()))?.contentEquals(ZIP_MARK) != true) { if (f.counts) addMobile(r.size - f.told); if (row.staged.isEmpty()) store.drop(f.id); return refused(f, row) } } catch (_: IOException) { return diskTrouble(f.id) }
        val t = row.trouble[f.index] ?: Trouble()
        if (!r.sure && t.brokenSha != r.sha256) try { // a ZIP file has its list of contents at the end. The same bytes twice are no cut
            val n = minOf(r.size, 65_557L).toInt(); val end = disk.readAt(store.zip(f.id), r.size - n, n) ?: ByteArray(0)
            if ((0..end.size - 4).none { i -> end[i] == 'P'.code.toByte() && end[i + 1] == 'K'.code.toByte() && end[i + 2].toInt() == 5 && end[i + 3].toInt() == 6 }) return line(f, row.copy(trouble = row.trouble + (f.index to t.copy(brokenSha = r.sha256, brokenSince = clock.wall()))), r.size)
        } catch (_: IOException) { return diskTrouble(f.id) }
        if (f.counts) addMobile(r.size - f.told)
        land(f.id) // the pieces that are still on their way mean nothing any more
        // In memory first: a database that fails now must not cost the whole file.
        book.hold(f.id, book.rows.getValue(f.id).copy(packed = packed.copy(size = r.size), list = listOf(Want()), staged = mapOf(0 to Page(Store.ZIP, r.size.toInt(), r.sha256))))
        lists[f.id]?.let { l -> lists[f.id] = Listing(1, l.at, fetch = l.fetch) }
        store.attempt { book.release() }; ok(f); paced(f, r.size.toInt())
    }

    /** Pieces of two versions make no file, so start again. */
    private fun otherFile(f: Flight, row: Row) {
        land(f.id); forgetFile(f.id); store.drop(f.id); lists -= f.id
        refused(f, row.copy(packed = Packed(changes = (row.packed?.changes ?: 0) + 1, damaged = row.packed?.damaged ?: 0, useless = row.packed?.useless, noUse = row.packed?.noUse, before = row.packed?.before), list = listOf(Want()), staged = emptyMap()))
    }

    /** Set on the network thread: the disk failed, not the line. */
    @Volatile private var zipFailed: String? = null
    private var box: Pair<String, Archive>? = null
    private fun opened(id: String): Archive = box?.takeIf { it.first == id }?.second ?: run { shut(); openArchive!!(store.zip(id)).also { box = id to it } }
    private fun shut() { box?.second?.close(); box = null }

    /** Takes the next page out of a file that has arrived. One at a time, so that other calls get their turn. */
    private fun unpack(id: String, row: Row): Step {
        try { if (check(id)) return Again } catch (_: IOException) { diskTrouble(id); return Hold(diskWait) }
        val index = row.list.indices.firstOrNull { it !in row.staged }
        if (index == null) {
            val damaged = row.staged.count { it.value.flaw == Flaw.GONE }
            if (damaged == 0 || damaged <= rules.gaps && damaged < row.list.size && row.packed!!.damaged > 0) { shut(); return finish(id, row, null) }
            return damagedFile(id, row)
        }
        if (!store.hasZip(id)) { forgetFile(id); store.drop(id); book.put(id, row.copy(packed = Packed(damaged = row.packed!!.damaged, before = row.packed.before), list = listOf(Want()), staged = emptyMap())); return Again }
        val size = row.packed!!.size; val out = row.staged.values.sumOf { it.bytes.toLong() }
        // A small file can be made so that terabytes come out of it. These are the limits of ComicLimits in the sources module, and a file that is really that long may be longer.
        if (out > maxOf(32L shl 20, minOf(size * 50, maxOf(4L shl 30, size * 2)))) return damagedFile(id, row)
        // Room for as much as the file itself was there before it was fetched. If the pages need far more than that, they go again before the phone is full, and wait until there is enough.
        if (out > size + size / 8 && disk.free() < rules.spareDisk / 4) { shut(); try { store.clearPages(id, out) } catch (_: IOException) { diskTrouble(id); return Hold(diskWait) }; return Again }
        lastGood = clock.running()
        val name = row.list[index].name; var tooLarge = false
        val bytes = try { opened(id).read(index) } catch (_: OutOfMemoryError) { tooLarge = true; null } catch (_: IOException) {
            shut(); if ((diskFails[id] ?: 0) >= 2) { diskFails -= id; return damagedFile(id, row) } // a bad spot under the file, so put it somewhere else
            diskTrouble(id); return Hold(diskWait)
        } catch (_: Exception) { return damagedFile(id, row) }
        val again = index % 20 != 19 // a page can be taken out again, so the database need not hear of every one
        try {
            if (bytes == null) store.note(id, index, Page(null, name = name, flaw = if (tooLarge) Flaw.CANNOT_SHOW else Flaw.GONE), again)
            else { // The file's own checksum was right, so this is what the source has, odd or not.
                val check = ImageCheck.check(bytes); val whole = check as? Check.Whole; val format = whole?.format ?: ImageCheck.sniff(bytes)
                val flaw = if (whole == null && format != null) Flaw.DAMAGED else if (shows(bytes)) null else Flaw.CANNOT_SHOW
                store.stage(id, index, format ?: "bin", bytes, Page(null, bytes.size, sha256(bytes), whole?.width ?: 0, whole?.height ?: 0, name, flaw, sure = true), again)
            }
        } catch (_: IOException) { diskTrouble(id); return Hold(diskWait) }
        written(id)
        return Hold(clock.running())
    }

    /**
     * Fetched and damaged. Once more in an hour, in case it happened on the way. After that a few bad pages are accepted, and a hopeless file
     * is looked at again after a day, two, four, and then once a week. One piece is enough for that if the server marks its files.
     */
    private fun damagedFile(id: String, row: Row): Step {
        forgetFile(id); store.drop(id); val p = row.packed!!; val times = p.damaged + 1
        val changes = if (p.tag == null) 2 else 0 // without a mark, the pieces may have come from several files
        val sum = if (p.here || row.staged.isEmpty()) p.sum else store.sum(row); val same = "${p.size} ${p.tag}" == p.useless || sum != null && sum == p.before // the same twice: it is like that at the source
        book.put(id, row.copy(packed = Packed(changes = changes, damaged = times, useless = if (times > 1 && p.tag != null && same) "${p.size} ${p.tag}" else null, before = sum ?: p.before), list = listOf(Want()), staged = emptyMap()))
        stepAside(id, Why.FILE_DAMAGED, if (times > 1) rules.asideLongest * (1 shl (times - 2).coerceAtMost(3)).coerceAtMost(7) else 0)
        signal.trySend(Unit) // for [moved]: the chapter may have come into the app since
        return Again
    }

    /** Whether page numbers still mean the same pages. */
    private fun same(old: List<String?>, new: List<String?>): Boolean = when {
        old.isEmpty() -> true
        old.any { it == null } || new.any { it == null } -> old.size == new.size
        else -> old == new
    }

    private fun body(f: Flight, row: Row, bytes: ByteArray, sure: Boolean, fresh: Int) {
        val want = row.list.getOrNull(f.index) ?: return
        val sha = sha256(bytes)
        val check = ImageCheck.check(bytes)
        val t = row.trouble[f.index] ?: Trouble(); val first = t.brokenSha != sha
        val broken = t.copy(brokenSha = sha, brokenSince = if (first) clock.wall() else t.brokenSince)
        if (!sure && check is Check.CutShort && first) return line(f, row.copy(trouble = row.trouble + (f.index to broken)), bytes.size.toLong()) // most likely a cut
        if (f.counts) addMobile(fresh.toLong())
        val standIn = book.note("repeat/$sha") == Store.STAND_IN
        if (check !is Check.Whole || standIn || want.bytes != null && want.bytes != bytes.size.toLong() || want.sha256 != null && want.sha256 != sha) {
            val format = ImageCheck.sniff(bytes) ?: if (ImageCheck.binary(bytes)) "bin" else return refused(f, row)
            val have = if (row.state == State.READY && !row.renew) manifest(f.id)?.pages?.getOrNull(f.index) else null
            if (have?.flaw == Flaw.DAMAGED && have.sha256 == sha) { ok(f); keep(f, format, bytes, have); return } // still no better
            if (!first && abs(clock.wall() - t.brokenSince) >= rules.sameBrokenAfter) { // the source has nothing better
                val flaw = if (format != "bin") Flaw.DAMAGED else if (shows(bytes)) null else Flaw.CANNOT_SHOW
                ok(f); keep(f, format, bytes, Page(null, bytes.size, sha, name = want.name, flaw = flaw)); return
            }
            // The server works and the file is bad, so nobody else suffers. If it is the same again, the page rests until the chapter's next turn.
            book.put(f.id, row.copy(trouble = row.trouble + (f.index to broken.copy(tries = if (first) t.tries + 1 else maxOf(rules.tries, t.tries + 1)).failing(row))))
            pageWait[f.id to f.index] = clock.running() + backoff(t.tries); return
        }
        ok(f)
        paced(f, fresh); if (!f.inside) pageBytes = blend(pageBytes, bytes.size.toDouble())
        val suspect = row.suspect[f.index]
        if (suspect != null) {
            if (suspect == sha) { // the same again: a real repeat, such as a credits page
                book.jot("repeat/$sha", "real"); book.put(f.id, row.copy(fix = row.fix - f.index, suspect = row.suspect - f.index)); store.settleRepair(f.id); lists -= f.id; return
            }
            book.jot("repeat/$suspect", Store.STAND_IN)
            for ((id, _) in series(row.label)) manifest(id)?.pages?.forEachIndexed { i, p -> if (p.sha256 == suspect && !(id == f.id && i == f.index)) book.rows.getValue(id).let { book.put(id, it.copy(fix = it.fix + i, suspect = it.suspect - i)) } }
        }
        keep(f, check.format, bytes, Page(null, bytes.size, sha, check.width, check.height, want.name, if (shows(bytes)) null else Flaw.CANNOT_SHOW))
    }

    /** Learns from how long it took. */
    private fun paced(f: Flight, bytes: Int) {
        if (frozen || f.inside) return
        val now = clock.running(); val took = now - f.since
        if (took > rules.slowPage) atOnce = 1 else if (took < rules.quickPage) atOnce = rules.atOnce
        measure(bytes)
    }

    private fun measure(bytes: Int) {
        val now = clock.running()
        val part = now - measured; val old = 0.5.pow(part / 60_000.0); measured = now
        paceBytes = paceBytes * old + bytes; paceTime = paceTime * old + part
    }

    private fun shows(bytes: ByteArray) = try { canShow(bytes) } catch (_: Exception) { false } catch (_: OutOfMemoryError) { false }

    private fun keep(f: Flight, format: String, bytes: ByteArray, page: Page) {
        try {
            book.jot("progress", clock.wall().toString())
            store.stage(f.id, f.index, format, bytes, page)
            lists[f.id]?.let { it.landed++ }; written(f.id)
        } catch (_: IOException) { diskTrouble(f.id) } // The page is fetched again later.
    }

    /** Full, or somebody has been at the files. Wait a minute, then longer, and look again at what is there. */
    private fun diskTrouble(id: String) {
        waitForDisk(); checked -= id
        if (diskFails.merge(id, 1, Int::plus)!! >= 3) { diskFails -= id; stepAside(id, Why.DISK_ERROR) } // perhaps only its folder is broken
    }
    private fun written(id: String) { diskWaits = 0; diskFails -= id }
    private fun waitForDisk() { diskWhy = Why.DISK_ERROR; diskWait = clock.running() + (rules.busyFirst shl diskWaits.coerceAtMost(5)); diskWaits++ }

    private fun no(f: Flight, row: Row, r: Reply.No) {
        when (r.status) {
            429 -> return busy(f.source, r.retryAfterMs)
            503 -> if (r.retryAfterMs != null) return busy(f.source, r.retryAfterMs)
            401, 403, 404, 410 -> {
                val t = row.trouble[f.index] ?: Trouble()
                if (!t.askedAgain || old(f)) { // the address may simply have expired
                    book.put(f.id, row.copy(trouble = row.trouble + (f.index to t.copy(askedAgain = true)))); lists[f.id]?.stale = true; return
                }
                if (r.status == 401) return signIn(f.source)
                if ((r.status == 404 || r.status == 410) && row.packed != null) return fail(f.id, Why.PAGES_GONE)
                if (r.status == 404 || r.status == 410) {
                    // A server that is being updated says this too. Believe it when it says so again an hour later.
                    val since = if (t.lostSince > 0) t.lostSince else clock.wall()
                    if (abs(clock.wall() - since) < rules.asideFirst - rules.busyFirst) return refused(f, row.copy(trouble = row.trouble + (f.index to t.copy(lostSince = since))), Why.PAGES_GONE)
                    store.note(f.id, f.index, Page(null, name = row.list.getOrNull(f.index)?.name, flaw = Flaw.GONE))
                    val now = book.rows.getValue(f.id); val gone = now.staged.filterValues { it.flaw == Flaw.GONE }.keys
                    // More likely a source in trouble than a chapter with that many holes.
                    if (now.state == State.WANTED || now.renew) if (gone.size > rules.gaps || gone.size == now.list.size) { if (now.grows) return stays(f.id); book.put(f.id, now.copy(staged = now.staged - gone)); fail(f.id, Why.PAGES_GONE) }
                    return
                }
            }
        }
        refused(f, row)
    }

    /** The server answered with something useless. This is the only thing that uses up a try. */
    private fun refused(f: Flight, row: Row, why: Why = Why.PAGE_REFUSED) {
        val t = row.trouble[f.index] ?: Trouble()
        book.put(f.id, row.copy(trouble = row.trouble + (f.index to t.copy(tries = t.tries + 1).failing(row))))
        pageWait[f.id to f.index] = clock.running() + backoff(t.tries)
        if (old(f)) lists[f.id]?.stale = true // not every server says it plainly when an address has expired
        val inARow = refusedInARow.getOrPut(f.source) { LinkedHashSet() }
        if (inARow.any { it.first != f.id }) inARow.clear()
        if (inARow.isEmpty()) refusedSince[f.source] = clock.running()
        inARow += f.id to f.index
        val known = f.id in blamed || (book.sources[f.source]?.blockedFor ?: 0) > 0 // it was like this before the last pause, so a few are enough to tell
        if (inARow.size < if (known) rules.inARow / 2 + 1 else rules.inARow) return
        // A server that restarts needs a moment. Slow down and see whether it lasts.
        if (!known && clock.running() - refusedSince.getValue(f.source) < rules.busyFirst) { nextRequest[f.source] = clock.running() + rules.busyFirst / 4; return }
        fail(f.id, why)
    }

    /** Whether the address of this request was handed out some time ago. With a source that is asked rarely, that takes longer. */
    private fun old(f: Flight) = f.index != LIST && lists[f.id]?.let { f.since - it.at > maxOf(60_000L, (5000 / (source(f.source)?.limits?.requestsPerSecond ?: 1.0).coerceAtLeast(0.001)).toLong()) } == true

    /** The chapter steps aside. If the one before it did too, with nothing good in between, it is the source that has a problem. */
    private fun fail(id: String, why: Why, atLeast: Long = 0) {
        val from = book.rows.getValue(id).from
        stepAside(id, why, atLeast, all = true); blamed[id] = blamed.remove(id).orEmpty() + refusedInARow.remove(from).orEmpty().map { it.second }; badPages[id] = badPages[id].orEmpty() + blamed.getValue(id)
        if (id in own) { val all = ownInARow.getOrPut(from) { HashSet() }; all += id; if (all.size < rules.inARow) return } // so many, and nothing good in between: then it is the source after all
        val last = chapterAtFault.put(from, id)
        if (last == null || last == id) return
        chapterAtFault -= from
        val was = book.sources[from]?.blockedFor ?: 0
        val pause = longer(was)
        // Not their fault, so the next time is a first time again. But a file in one go costs too much for that, and one that has all its pages only waits for the last look. One that grows is in no hurry.
        for (x in listOf(last, id)) book.rows[x]?.let { if (!it.grows && !(why == Why.LINE_TOO_BAD && inOneGo(x, it)) && (it.list.isEmpty() || missing(it).isNotEmpty())) book.put(x, it.copy(asideFor = 0)) }
        block(from, pause, if (why == Why.LINE_TOO_BAD) why else Why.SERVER_BUSY)
        // Nor is it the fault of one that lacked only a few pages when this began.
        val back = book.sources.getValue(from).blockedUntil
        book.put(book.rows.filterValues { it.from == from && it.state == State.WANTED && it.why == Why.PAGE_REFUSED && it.asideUntil > back && it.trouble.isEmpty() }.mapValues { (_, r) -> r.copy(asideUntil = back, asideFor = 0) })
    }

    /** Pauses for a server in trouble grow slowly: about a fifth of the time it has lasted, so that little is lost when it is back. */
    private fun longer(pause: Long) = (pause * 5 / 4).coerceIn(rules.pauseFirst, rules.pauseLongest)

    /** Never shorter than what the server has asked for before. */
    private fun block(from: String, pause: Long, why: Why = Why.SERVER_BUSY) {
        val longest = maxOf(pause, book.sources[from]?.let { minOf(it.blockedUntil - clock.wall(), it.blockedFor) } ?: 0)
        book.put(from, SourceRow(clock.wall() + longest, longest, why))
    }

    /** The line failed, not the server. Wait a little and start the page again; nothing is used up. [kept] bytes need not be fetched again. [at] is the place in the page where it was cut. */
    private fun line(f: Flight, row: Row, arrived: Long, kept: Int = 0, at: Long = arrived) {
        if (f.counts) addMobile(arrived - f.told)
        if (zipFailed == f.id) { zipFailed = null; return diskTrouble(f.id) }
        if (f.inside) return refused(f, row) // no line can have failed
        if (arrived > 0) began(f)
        val n = if (arrived > 0) 1 else (lineTrouble[f.source] ?: 0) + 1; lineTrouble[f.source] = n
        if (arrived > 0) { silent -= f.id; if (clock.running() - f.since > rules.slowPage) atOnce = 1 } // two at once may be too much for it
        measure(kept); if (kept > 0) lastGood = clock.running()
        val t = row.trouble[f.index] ?: Trouble()
        lineWait[f.source] = clock.running() + backoff(if (arrived > 0) t.cuts / 4 else n - 1)
        if (arrived == 0L) {
            if (silent.merge(f.id, if (late(f)) rules.silences / 2 + 1 else 1, Int::plus)!! < rules.silences) return
            if (row.grows && f.index != LIST) {
                if (probed.remove(f.id)) { silent -= f.id; book.put(f.id, row.copy(trouble = row.trouble + (f.index to t.copy(tries = rules.tries).failing(row)))); return }
                lists[f.id]?.let { it.stale = true; probing += f.id }
            }
            skipped += f.id; skippedAt[f.source] = clock.running(); return
        }
        if (kept >= rules.piece / 64) return // it gets there, if slowly
        // Every cut costs data, and with a file that comes in one go it can be a lot.
        val inOneGo = row.packed != null && arrived > rules.piece; val weight = if (inOneGo) 1 + ((arrived - f.told) / rules.cutWeighs).toInt() else 1
        val new = t.copy(cuts = t.cuts + weight, cutAt = if (t.cuts == 0 || t.cutAt == at) at else -1)
        book.put(f.id, row.copy(trouble = row.trouble + (f.index to if (new.cutAt >= 0 && new.cuts >= rules.cuts / 4) new.failing(row) else new))) // that often at the same place is no fault of the line
        if (cutInARow.merge(f.id, weight, Int::plus)!! >= if (inOneGo) cuts(row) else if (row.asideFor > 0) rules.cuts / 2 else rules.cuts) tooManyCuts(f.id, all = true)
    }

    private fun inOneGo(id: String, row: Row) = row.packed != null && !row.packed.here && (row.packed.whole || row.packed.size < 0 && parts.keys.none { it.first == id })

    /** A file in one go waits longer each time, and so do pages that the server itself cuts. And perhaps the server can do pieces by now. */
    private fun tooManyCuts(id: String, all: Boolean = false) {
        val row = book.rows.getValue(id); val atServer = (!all || row.grows) && row.packed == null && row.trouble.values.all { it.cutAt >= 0 } // always at the same place, and only these few pages: no line does that
        if (atServer && row.grows) return stepAside(id, Why.PAGE_REFUSED) // so it is as good as refused, and another line changes nothing
        val atLeast = if (inOneGo(id, row) || atServer) (row.asideFor * 2).coerceAtMost(rules.asideLongest) else 0
        if (row.packed?.whole == true && row.staged.isEmpty() && row.packed.damaged < 2) book.put(id, row.copy(packed = row.packed.copy(changes = 0, size = -1)))
        if (all) fail(id, Why.LINE_TOO_BAD, atLeast) else stepAside(id, Why.LINE_TOO_BAD, atLeast)
    }

    /** A file in one go that was called back has cost as much as one that was cut. */
    private fun spent(f: Flight) {
        val row = book.rows[f.id]; val packed = row?.packed ?: return
        if (packed.here || f.arrived <= rules.piece) return
        val t = row.trouble[f.index] ?: Trouble()
        store.attempt { book.put(f.id, row.copy(trouble = row.trouble + (f.index to t.copy(cuts = t.cuts + 1 + (f.untold / rules.cutWeighs).toInt())))) }
    }

    /** Writes down what a file in one go has cost so far, because a phone may kill the app without a word. */
    private fun tell(f: Flight) {
        val times = (f.untold / rules.cutWeighs).toInt(); val row = book.rows[f.id]
        if (times == 0 || row?.packed == null) return
        if (f.counts) addMobile(times * rules.cutWeighs)
        f.told += times * rules.cutWeighs; cutInARow.merge(f.id, times, Int::plus); val t = row.trouble[f.index] ?: Trouble()
        store.attempt { book.put(f.id, row.copy(trouble = row.trouble + (f.index to t.copy(cuts = t.cuts + times)))) }
    }

    /** The line works, whatever the answer was. */
    private fun answered(f: Flight) {
        began(f); for (o in flights) if (o.id == f.id && o.since <= f.since) o.overtaken++
        lineTrouble -= f.source; lineWait -= f.source; doubted -= f.id; skipped -= f.id
        // Page lists often come from another server than the pages, so they say nothing about a chapter that has its list.
        val shared = (silent.remove(f.id) ?: 0) > 0 // this one was silent too, so it was the line
        for (id in skipped.toList()) if (id != f.id && (f.index != LIST || id !in lists) && book.rows[id]?.from == f.source) {
            skipped -= id; silent -= id
            if (shared) doubted -= id else if (!doubted.add(id)) { doubted -= id; stepAside(id, Why.LINE_TOO_BAD) }
        }
    }

    /** A good page. A page list does not count: a source can hand out fine lists and no pages. */
    private fun ok(f: Flight) {
        probed -= f.id; refusedInARow -= f.source; chapterAtFault -= f.source; ownInARow -= f.source; cutInARow -= f.id; blamed -= f.id; own -= f.id; badPages[f.id]?.let { badPages[f.id] = it - f.index }
        own += blamed.keys.filter { book.rows[it]?.from == f.source }
        book.rows[f.id]?.let { if (it.asideFor > 0) book.put(f.id, it.copy(asideFor = 0)) }
        val began = clock.wall() - (clock.running() - f.since) // a page asked for before the pause says nothing about it
        book.sources[f.source]?.let { if (it.blockedFor > 0 && it.blockedUntil <= began) book.put(f.source, SourceRow()) }
    }

    private fun busy(from: String, retryAfter: Long?) {
        val last = book.sources[from]; val was = last?.blockedFor ?: 0
        val own = if (was == 0L) rules.busyFirst else if (last!!.blockedUntil > clock.wall()) was else (was * 2).coerceAtMost(rules.pauseLongest) // two answers of the same moment count once
        // Some servers say "in one second", every time. After the first time that is not enough.
        block(from, if (retryAfter == null) own else maxOf(retryAfter.coerceIn(1000, rules.asideLongest), if (was == 0L) 0 else own.coerceAtLeast(rules.busyFirst)))
        for (f in flights.filter { it.source == from && it.index == LIST }) land(f)
    }

    /** Lets the queue go on without this chapter: an hour at first, then longer each time, up to a day. For a bad line ten minutes at first, and then never more than an hour. */
    private fun stepAside(id: String, why: Why, atLeast: Long = 0, all: Boolean = false) {
        val was = book.rows.getValue(id)
        if (was.grows) { // what is saved is whole, so nobody has to wait for ever. But a bad line is not the fault of the source
            if (why == Why.DISK_ERROR) { if (was.asideFor >= rules.asideLongest) return stays(id) }
            else if (why != Why.LINE_TOO_BAD) try { if (makeDo(id)) return } catch (_: IOException) { return diskTrouble(id) }
        }
        val row = book.rows.getValue(id)
        val pause = maxOf(atLeast, when {
            why == Why.PAGE_REFUSED && all && !row.grows -> longer(row.asideFor) // every page of it, so it may well be the server
            why == Why.PAGE_REFUSED && row.asideFor == 0L -> rules.pauseFirst
            why == Why.LINE_TOO_BAD -> if (row.asideFor == 0L) rules.pauseFirst * 2 else rules.asideFirst
            else -> (row.asideFor * 2).coerceIn(rules.asideFirst, rules.asideLongest)
        })
        land(id); lists -= id; forgetWaits(id); cutInARow -= id
        if (row.packed?.here == false && row.staged.isEmpty()) store.attempt { store.drop(id) } // the remains of a file in one go are of no use, and others need the room
        book.put(id, row.again().copy(asideUntil = clock.wall() + pause, asideFor = maxOf(pause, row.asideFor), why = why))
    }

    /** A clean slate, except for what is known about a file that is broken at the source. */
    private fun Row.again() = copy(asideUntil = 0, why = null, trouble = trouble.mapValues { (_, t) -> Trouble(brokenSha = t.brokenSha, brokenSince = t.brokenSince, lostSince = t.lostSince, failsSince = if (grows) t.failsSince else 0) }.filterValues { it.brokenSha != null || it.lostSince > 0 || it.failsSince > 0 })

    private fun backoff(n: Int): Long = ((rules.firstWait shl n.coerceIn(0, 10)).coerceAtMost(rules.longestWait) * (0.8 + 0.4 * random.nextDouble())).toLong()

    private fun finish(id: String, row: Row, listing: Listing?): Step {
        if (row.packed?.here == false) {
            val mark = "${row.packed.size} ${row.packed.tag}"
            val names = try { opened(id).pages } catch (_: IOException) { shut(); diskTrouble(id); return Hold(diskWait) } catch (_: OtherFile) { noUse(id, Why.NOT_A_CBZ, mark); return Again } catch (_: Exception) { emptyList() } catch (_: OutOfMemoryError) { emptyList() }
            if (names.isEmpty()) return damagedFile(id, row)
            if (row.state == State.READY) { val saved = try { store.manifest(id) } catch (_: IOException) { diskTrouble(id); return Hold(diskWait) }; if (remnant(saved?.pages.orEmpty(), names.size)) { noUse(id, Why.PAGES_GONE, mark); return Again } }
            try { store.unpackFrom(id, names) } catch (_: IOException) { diskTrouble(id); return Hold(diskWait) }
            lists -= id; return Again
        }
        val fresh = row.state == State.WANTED || row.renew
        // The page list may have changed while the pages were coming in, and then their numbers mean other pages. So look once more.
        if (listing != null && listing.landed > 0 && listing.looks < 4) { listing.looks++; listing.stale = true; return Again }
        // A picture whose place has another one now was not what belongs there. Where it came again it is still doubtful.
        val replaced = if (!row.renew) emptySet() else manifest(id)?.pages.orEmpty().withIndex().filter { (i, p) -> row.staged[i].let { it?.file != null && it.sha256 != p.sha256 } }.mapTo(HashSet()) { it.value.sha256 }
        try { if (row.state == State.WANTED) store.save(id) else { pictures = Pictures(); if (!store.saveRepair(id)) { stays(id); return Again } } } catch (_: IOException) { if (row.state == State.WANTED) store.attempt { store.moved(id) }; diskTrouble(id); return Hold(diskWait) } // it may be in the library already
        lists -= id; forgetWaits(id); forgetHalves(id)
        if (fresh && row.packed == null) audit(id, row.staged.values.mapTo(HashSet()) { it.sha256 } - replaced)
        return Again
    }

    private fun series(label: Label) = book.rows.filter { (_, r) -> r.state == State.READY && r.label.source == label.source && r.label.series == label.series }

    /** How often each picture turns up in the chapters of a series. Kept for the next one, because reading hundreds of manifests takes a phone seconds. */
    private class Pictures(val chapters: MutableSet<String> = HashSet(), val seen: HashMap<String, Int> = HashMap())
    private var pictures = Pictures()

    /** The same picture in many places is a credits page or a "not available" stand-in. Fetching one again tells which. [came] has the pictures that came this time, and in every place where they were. */
    private fun audit(id: String, came: Set<String>) {
        val row = book.rows.getValue(id); val all = series(row.label).keys
        if (pictures.chapters != all - id) pictures = Pictures()
        for (c in all - pictures.chapters) { pictures.chapters += c; for (p in manifest(c)?.pages.orEmpty()) if (p.file != null) pictures.seen.merge(p.sha256, 1, Int::plus) }
        val often = manifest(id)?.pages.orEmpty().withIndex().filter { (_, p) -> p.file != null && (pictures.seen[p.sha256] ?: 0) >= rules.repeats }.distinctBy { it.value.sha256 }
        // All of the chapter was fetched again since this one came under suspicion, and it is the same as before. Without this, a list that is new each time would bring the chapter again for ever.
        val (again, suspects) = often.filter { (_, p) -> book.note("repeat/${p.sha256}").let { it == null || it.startsWith(ASKED) } }.partition { (_, p) -> book.note("repeat/${p.sha256}") == ASKED + id }
        for ((_, p) in again) if (p.sha256 in came) book.jot("repeat/${p.sha256}", "real") // or else it is the old page, because the source refused it, and nobody knows more than before
        if (suspects.isNotEmpty()) book.put(id, row.copy(fix = row.fix + suspects.map { it.index }, suspect = row.suspect + suspects.associate { it.index to it.value.sha256 }))
    }

    // ---- Counting -----------------------------------------------------------------------------------------------

    private fun day() = Instant.ofEpochMilli(clock.wall()).atZone(clock.zone()).toLocalDate().toEpochDay()
    private fun mobileToday(): Long = book.note("mobile")?.split(":")?.let { (d, n) -> if (d.toLong() == day()) n.toLong() else 0 } ?: 0
    private fun addMobile(bytes: Long) { if (bytes > 0) book.jot("mobile", "${day()}:${mobileToday() + bytes}") }
    private fun blend(old: Double, new: Double) = if (old == 0.0) new else old * 0.8 + new * 0.2

    private fun publish() {
        val active = flights.mapTo(HashSet()) { it.id }
        _chapters.value = book.rows.filterValues { it.state != State.DELETED }.entries.associate { (id, r) ->
            val w = if (hosts == 0 || id in active || !r.needsWork) null else waiting[id] ?: barrier(r)?.let { it to null } ?: r.why?.takeIf { r.asideUntil > clock.wall() }?.let { it to maxOf(r.asideUntil, book.sources[r.from]?.blockedUntil ?: 0) }
                ?: book.sources[r.from]?.takeIf { it.why == Why.SIGN_IN || it.blockedUntil > clock.wall() }?.let { (it.why ?: Why.SERVER_BUSY) to if (it.why == Why.SIGN_IN) null else it.blockedUntil }
            val whole = r.state == State.READY && !(r.grows && r.renew && r.list.isNotEmpty()); val file = r.packed?.takeIf { !whole && !it.here }
            fun pieces(bytes: Long) = ((bytes + rules.piece - 1) / rules.piece).toInt()
            r.label.key to Status(
                r.label, r.state,
                done = if (whole) r.pages - r.gaps else if (file != null) pieces(r.staged.values.sumOf { it.bytes.toLong() } + (flights.firstOrNull { it.id == id }?.arrived?.takeIf { it > rules.piece } ?: 0)) else r.staged.count { it.value.file != null },
                total = if (whole) r.pages else if (file != null) pieces(file.size.coerceAtLeast(0)) else r.list.size, inMegabytes = file != null,
                active = id in active, why = w?.first ?: r.why.takeIf { r.asideUntil > clock.wall() }, until = if (w != null) w.second else r.asideUntil.takeIf { it > clock.wall() },
                bytes = if (whole) r.bytes else r.staged.values.sumOf { it.bytes.toLong() },
                gaps = r.gaps, flawed = r.flawed, toFix = r.fix.size, lane = r.lane, place = r.place, onMobile = r.onMobile,
            )
        }
        val wanted = book.rows.values.filter { it.state == State.WANTED }
        val usual = wanted.filter { it.list.isNotEmpty() }.map { it.list.size }.average().takeIf { !it.isNaN() } ?: 0.0
        val left = wanted.sumOf { if (it.list.isEmpty()) usual else (it.list.size - it.staged.size).toDouble() }
        val files = wanted.filter { it.packed?.here == false } // their pieces are no pages, so they are counted in bytes
        val bytes = (left - files.sumOf { it.list.size - it.staged.size }).coerceAtLeast(0.0) * pageBytes + files.sumOf { it.packed!!.size.coerceAtLeast(0) - it.staged.values.sumOf { p -> p.bytes.toLong() } }.coerceAtLeast(0)
        _pace.value = Pace(if (paceTime > 0) (paceBytes * 1000 / paceTime).toLong() else 0, left.toInt(), bytes.toLong(), book.note("progress")?.toLongOrNull() ?: 0)
    }

    private companion object {
        const val LIST = -1; const val LATER = 1_000_000L; const val ASKED = "asked "
        const val MOST_PAGES = 10_000; const val LONGEST = 8L shl 30
        val ZIP_MARK = "PK".toByteArray()
        /** RAR, 7-Zip and PDF. What opens the files refuses these too, but only when all of the file is here. */
        val OTHERS = listOf("Rar!".toByteArray(), byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte()), "%PDF".toByteArray())
    }
}
