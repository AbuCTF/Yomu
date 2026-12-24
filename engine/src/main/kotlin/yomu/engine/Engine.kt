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
import yomu.source.PageRef
import yomu.source.PageSource
import yomu.source.Problem
import yomu.source.SourceException
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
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

data class Net(val online: Boolean, val metered: Boolean = false, val wifi: Boolean = true)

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
    /** A look that comes this much too late means the phone froze the app. */
    val frozen: Long = 15_000,
    /** It looks this often while nothing is. Android's timers stand still while the phone sleeps. */
    val look: Long = 60_000,
    val spareDisk: Long = 200L shl 20,
    val repeats: Int = 3,
    /** A chapter that comes as one file is fetched in pieces of this size, so that a cut costs one piece. */
    val piece: Int = 1 shl 20,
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
    val done: Int,
    /** 0 until the page list is known. */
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
)

/** A page as the reader needs it. [path] is relative to the engine's folder; null means there is nothing to show yet, or ever if [flaw] is GONE. */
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
    private val store = Store(disk, book, boot, rules.piece, off)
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
        val row = book.rows[id] ?: return Row(label, State.WANTED, lane, place, onMobile)
        if (row.state == State.READY) return row.copy(label = label)
        val sooner = lane < row.lane || lane == row.lane && lane == Lane.NEXT_UP
        return row.copy(label = label, lane = if (sooner) lane else row.lane, place = if (sooner) place else row.place, onMobile = row.onMobile || onMobile)
    }

    /** Somebody is looking at this chapter. If it is not whole, it goes first, and what is there can already be read. [onMobile] as in [add]. */
    suspend fun open(label: Label, onMobile: Boolean = true) = on {
        val id = label.key.id
        store.reading += id
        store.glance(id)
        if (book.rows[id]?.state == State.WANTED) store.attempt { check(id) }
        val row = book.rows[id]?.takeIf { it.state == State.WANTED || it.state == State.READY } ?: ask(label, Lane.OPENED, 0, onMobile)
        book.put(id, if (row.needsWork) row.copy(lane = Lane.OPENED, place = 0, onMobile = row.onMobile || onMobile).again() else row)
        forgetWaits(id); forgetLine(id)
    }

    suspend fun close(key: ChapterKey) = on {
        val id = key.id
        store.reading -= id
        val row = book.rows[id] ?: return@on
        if (row.lane == Lane.OPENED) book.put(id, row.copy(lane = Lane.NEXT_UP))
        if (row.state == State.READY) store.attempt { store.sweep(id) }
    }

    /** Puts these waiting chapters before all others that wait in bulk, in this order. */
    suspend fun first(keys: List<ChapterKey>) = on {
        val rows = keys.mapNotNull { k -> book.rows[k.id]?.takeIf { it.state == State.WANTED }?.let { k.id to it } }
        val top = (book.rows.values.filter { it.state == State.WANTED && it.lane == Lane.BULK }.minOfOrNull { it.place } ?: 0) - rows.size
        book.put(rows.withIndex().associate { (i, r) -> r.first to r.second.copy(place = top + i, lane = minOf(r.second.lane, Lane.BULK)).again() })
    }

    /** Cancels or deletes. A page that is still on its way is thrown away. */
    suspend fun delete(keys: Collection<ChapterKey>) = on {
        val ids = keys.map { it.id }
        for (id in ids) { land(id); if (box?.first == id) shut(); lists -= id; checked -= id; forgetWaits(id); forgetLine(id) }
        try { store.markDeleted(ids) } catch (_: IOException) { // most likely no room for even that, so make some first
            for (id in ids) store.attempt { store.clear(id) }; store.markDeleted(ids)
        }
        publish() // it counts from here on, and the rest is tidying up
        for (id in ids) if (store.isDeleted(id)) { try { store.clear(id) } catch (_: IOException) { continue }; yield() }
        book.forget(ids.filter { store.isDeleted(it) && !store.left(it) })
    }

    /** Reads every byte of these chapters again and fetches what is bad or missing. */
    suspend fun verify(keys: Collection<ChapterKey>) = on {
        for (key in keys) {
            store.attempt { store.verify(key.id, gapsToo = true) }
            book.rows[key.id]?.let { if (it.state == State.READY) book.put(key.id, it.again()) }
            publish(); yield()
        }
    }

    /** The user does not want to wait: forget every pause of these chapters and of their sources. */
    suspend fun retry(keys: Collection<ChapterKey>) = on {
        for (key in keys) {
            book.rows[key.id]?.let { book.put(key.id, it.again()) }; forgetWaits(key.id); forgetLine(key.id)
            if (book.sources[key.source] != null) book.put(key.source, SourceRow())
        }
    }

    /** The user has signed in again. */
    suspend fun signedIn(source: String) = on { book.sources[source]?.let { book.put(source, it.copy(why = Why.SERVER_BUSY)) } } // a wait the server asked for still counts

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
                if (--hosts == 0) { engine?.cancel(); engine = null; for (f in flights.toList()) land(f); _rest.value = null; publish() }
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
            publish(); _started.value = true
        }
        lastGood = clock.running()
        try { block() } finally { _rest.value = null; publish(); signal.trySend(Unit) }
    }

    // ---- The queue ----------------------------------------------------------------------------------------------

    /** Running time of the last thing that arrived, or was asked for. */
    private var lastGood = 0L
    private var hosts = 0
    private var engine: Job? = null

    /** One request on its way. [index] is [LIST] for a page list. [counts] towards the daily limit on mobile data. */
    private class Flight(val id: String, val source: String, val index: Int, val since: Long, val counts: Boolean) { lateinit var job: Job; @Volatile var arrived = 0L }

    private class Landed(val flight: Flight, val reply: Any)

    private val inbox = ArrayDeque<Landed>()
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val flights = LinkedHashSet<Flight>()

    /** A page list from the source, [at] a running time. [stale] asks for a new one, [looks] counts the last looks, [landed] the pages since. */
    private class Listing(val size: Int, val at: Long, var landed: Int = 0, var looks: Int = 0, var stale: Boolean = false, val fetch: suspend (index: Int, arrived: (Long) -> Unit) -> Reply)

    private val lists = HashMap<String, Listing>()
    /** Chapters whose staged files have been checked since the start. */
    private val checked = HashSet<String>()
    private val pageWait = HashMap<Pair<String, Int>, Long>()
    private val lineWait = HashMap<String, Long>()
    private val lineTrouble = HashMap<String, Int>()
    private val nextRequest = HashMap<String, Long>()
    /** Cuts of a chapter since its last good page. */
    private val cutInARow = HashMap<String, Int>()
    private val refusedSince = HashMap<String, Long>()
    private val refusedInARow = HashMap<String, LinkedHashSet<Pair<String, Int>>>()
    private val chapterAtFault = HashMap<String, String>()
    /** Requests of a chapter that got no answer at all, one after the other. */
    private val silent = HashMap<String, Int>()
    /** Chapters that got no answer several times, passed over to see whether another one does. */
    private val skipped = LinkedHashSet<String>()
    /** Chapters that were silent while another one got an answer. The second time, it is the chapter and not the line. */
    private val doubted = HashSet<String>()
    private var diskWait = 0L
    private var diskWaits = 0
    private var diskWhy = Why.DISK_FULL
    private val diskFails = HashMap<String, Int>()
    /** Saved chapters the disk could not read back after a restart. Left alone until the next start. */
    private val unreadable = HashSet<String>()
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
        var lastNet = net.value; var lastWifi = lastNet.wifi
        try {
            while (true) {
                var wake: Long; var failed = false
                try {
                    if (net.value != lastNet) { lastNet = net.value; newLine() }
                    if (lastNet.online && lastNet.wifi != lastWifi) { // another line, and perhaps a better one
                        lastWifi = lastNet.wifi; book.put(book.rows.filterValues { it.why == Why.LINE_TOO_BAD }.mapValues { (_, r) -> r.again().copy(asideFor = 0) })
                    }
                    while (true) {
                        val l = inbox.removeFirstOrNull() ?: break
                        if (!flights.remove(l.flight)) continue
                        if (!frozen || l.reply !is Reply.Line && l.reply !is IOException) handle(l.flight, l.reply) else if (l.flight.counts) addMobile(l.flight.arrived)
                    }
                    // The phone froze the app. What was on its way is dead, and nobody is to blame.
                    if (frozen) { for (f in flights.toList()) land(f); newLine(); atOnce = 1 }
                    for (f in flights.toList()) { val why = book.rows[f.id]?.let(::barrier); if (why != null && why != Why.NO_CONNECTION) land(f) }
                    (store.unsettled() - unreadable).firstOrNull()?.let { try { store.verify(it, gapsToo = false) } catch (_: IOException) { unreadable += it } }
                    wake = fill()
                } catch (e: Exception) {
                    onError(e); checked.clear(); waitForDisk(); wake = diskWait; failed = true
                }
                publish()
                val settling = !failed && (store.unsettled() - unreadable).isNotEmpty(); val flying = flights.isNotEmpty(); val now = clock.running()
                _rest.value = if (settling || flying) null else Rest(if (wake == Long.MAX_VALUE) null else clock.wall() + (wake - now).coerceAtLeast(0), waiting.values.mapTo(HashSet()) { it.first })
                if (settling) yield() else withTimeoutOrNull((wake - now).coerceIn(1, if (flying) rules.beat else rules.look)) { signal.receive() }
                frozen = flying && clock.running() - now > rules.beat + rules.frozen
            }
        } finally { watch.cancel() }
    }

    /** Everybody gets one try at once. What is known about chapters that never answer stays, because some lines change every few minutes. */
    private fun newLine() { lineWait.clear(); skipped.clear() }

    /** Calls a request back. Nobody is blamed, but the bytes were paid for. */
    private fun land(f: Flight) { if (flights.remove(f)) { f.job.cancel(); if (f.counts) addMobile(f.arrived) } }
    private fun land(id: String) { for (f in flights.filter { it.id == id }) land(f) }
    private fun forgetWaits(id: String) { pageWait.keys.removeAll { it.first == id } }
    private fun forgetLine(id: String) { skipped -= id; silent -= id; doubted -= id; book.rows[id]?.let { lineWait -= it.label.source } }

    /** What keeps this chapter from being fetched right now, apart from its own waits. */
    private fun barrier(row: Row): Why? {
        val n = net.value; val s = source(row.label.source)
        return when {
            _paused.value && row.lane != Lane.OPENED -> Why.PAUSED
            s == null -> Why.SOURCE_MISSING
            s.limits.local -> if (n.wifi) null else Why.NEEDS_WIFI
            !n.online -> Why.NO_CONNECTION
            !n.metered || row.onMobile -> null
            row.lane == Lane.NEXT_UP && settings.value.nextUpOnMobile == true -> if (mobileToday() < settings.value.mobileBytesPerDay) null else Why.DAILY_LIMIT
            else -> Why.NEEDS_WIFI
        }
    }

    private sealed interface Step
    /** Something changed: look at the same chapter again. */
    private data object Again : Step
    /** Nothing to do for this chapter now. The one behind it may go ahead. */
    private class Pass(val until: Long = Long.MAX_VALUE) : Step
    /** This is the chapter to work on, but not yet. Nothing behind it may start. */
    private class Hold(val until: Long = Long.MAX_VALUE) : Step

    /** Starts as many requests as the rules allow. Returns when to look again, in running time. */
    private fun fill(): Long {
        waiting.clear()
        // Once every chapter of a source has been silent, they start from the top, whatever the other sources are doing.
        for ((from, ids) in skipped.groupBy { book.rows[it]?.label?.source }) if (flights.none { it.source == from } && book.rows.none { (id, r) -> r.label.source == from && r.needsWork && id !in skipped && r.asideUntil <= clock.wall() && barrier(r) == null }) { skipped -= ids.toSet(); silent -= ids.toSet() }
        var wake = Long.MAX_VALUE
        for ((id, _) in book.rows.entries.filter { it.value.needsWork }.sortedWith(compareBy({ it.value.lane }, { it.value.place }, { it.key }))) {
            var step = advance(id)
            while (step == Again) step = advance(id)
            if (step is Pass) wake = minOf(wake, step.until)
            if (step is Hold) return minOf(wake, step.until)
        }
        return wake
    }

    private fun advance(id: String): Step {
        val row = book.rows[id]?.takeIf { it.needsWork } ?: return Pass()
        val now = clock.running(); val wall = clock.wall()
        fun blocked(why: Why, until: Long? = null): Step { waiting[id] = why to until; return Pass(if (until == null) Long.MAX_VALUE else now + until - wall) }

        if (row.packed?.here == true && diskWait <= now && row.asideUntil <= wall) return unpack(id, row) // needs no network
        barrier(row)?.let { return blocked(it, if (it == Why.DAILY_LIMIT) LocalDate.ofEpochDay(day() + 1).atStartOfDay(clock.zone()).toInstant().toEpochMilli() else null) }
        if (row.asideUntil > wall + rules.asideLongest) { book.put(id, row.copy(asideUntil = wall + rules.asideFirst)); return Again } // the phone's clock was wrong
        if (row.asideUntil > wall) return blocked(row.why ?: Why.PAGE_REFUSED, row.asideUntil)
        if (row.asideUntil > 0) { book.put(id, row.copy(asideUntil = 0, why = null)); return Again }
        val from = row.label.source; val s = source(from)!!
        val block = book.sources[from]
        if (block?.why == Why.SIGN_IN) return blocked(Why.SIGN_IN)
        if (block != null && block.blockedUntil > wall + rules.asideLongest) { book.put(from, block.copy(blockedUntil = wall + rules.busyFirst)); return Again }
        if (block != null && block.blockedUntil > wall) return blocked(block.why ?: Why.SERVER_BUSY, block.blockedUntil)
        val need = rules.spareDisk + (row.packed?.size?.coerceAtLeast(0) ?: 0) * 2 // the file, and its pages beside it
        if (diskWait <= now && disk.free() < need) { diskWait = now + rules.busyFirst; diskWhy = Why.DISK_FULL }
        if (diskWait > now) { waiting[id] = diskWhy to null; return Hold(diskWait) }
        val line = lineWait[from] ?: 0; val silence = if (s.limits.local) Why.SERVER_NOT_REACHABLE else Why.NO_CONNECTION
        if (id in skipped) return blocked(silence)
        if (line > now) {
            if (!dead(from)) return Hold(line)
            waiting[id] = silence to null
            return Pass(line) // one server that is switched off must not hold up the others
        }
        try { if (check(id)) return Again } catch (_: IOException) { diskTrouble(id); return Hold(diskWait) }
        if (dead(from) && flights.any { it.source == from }) return blocked(silence) // one at a time, to see whether it is back
        if (flights.count { !dead(it.source) } >= atOnce || flights.count { it.source == from } >= s.limits.atOnce) return Hold()
        nextRequest[from]?.let { if (it > now) return Hold(it) }

        val mine = flights.filter { it.id == id }
        if (mine.any { it.index == LIST }) return Hold()
        val missing = missing(row)
        val listing = lists[id]
        if (listing == null || listing.stale || listing.size != row.list.size) {
            if (mine.isNotEmpty()) return Hold()
            if (tired(row, LIST)) {
                // Every page is here, only the last look at the list fails. Once more in an hour, then it is saved without.
                if (missing.isEmpty() && row.list.isNotEmpty() && row.asideFor > 0) return finish(id, row, null)
                fail(id, Why.PAGE_REFUSED); return Again
            }
            pageWait[id to LIST]?.let { if (it > now) return Hold(it) }
            val archives = if (openArchive != null) s as? ArchiveSource else null
            launch(id, row, LIST) { archives?.archive(row.label.key) ?: s.pages(row.label.key) }; return Again
        }
        val left = missing.filter { i -> mine.none { it.index == i } }
        val next = left.firstOrNull { !tired(row, it) && (pageWait[id to it] ?: 0) <= now }
        if (next != null) {
            if (next < listing.size) launch(id, row, next) { listing.fetch(next, it) } else book.put(id, row.copy(fix = row.fix - next))
            return Again
        }
        val soonest = left.filter { !tired(row, it) }.minOfOrNull { pageWait[id to it] ?: 0 }
        if (mine.isNotEmpty() || soonest != null) return Hold(soonest ?: Long.MAX_VALUE)
        if (left.isEmpty()) return finish(id, row, listing)
        val troubles = left.map { row.trouble.getValue(it) }
        when {
            troubles.all { it.cuts >= cuts(row) } -> stepAside(id, Why.LINE_TOO_BAD)
            // Broken pictures, and no fault of the server. One more look in an hour, and then when it is time to take them as they are.
            troubles.all { it.brokenSha != null } -> stepAside(id, Why.PAGE_REFUSED, if (row.asideFor == 0L) 0 else (troubles.maxOf { it.brokenSince } + rules.sameBrokenAfter - wall).coerceIn(0, rules.asideLongest))
            else -> fail(id, if (troubles.all { it.lostSince > 0 }) Why.PAGES_GONE else Why.PAGE_REFUSED)
        }
        return Again
    }

    /** Looks once whether the pages that were kept are still good. True if it had to. */
    private fun check(id: String): Boolean { if (id in checked) return false; store.checkStaged(id); return checked.add(id) }

    private fun manifest(id: String) = try { store.manifest(id) } catch (_: IOException) { null }

    private fun missing(row: Row) = (if (row.state == State.READY && !row.renew) row.fix.sorted() else row.list.indices.toList()).filter { it !in row.staged }

    private fun tired(row: Row, index: Int) = row.trouble[index]?.let { it.tries >= rules.tries || it.cuts >= cuts(row) } == true
    /** Fewer once it has stepped aside for that, because every cut costs data. */
    private fun cuts(row: Row) = if (row.asideFor > 0) rules.cuts / 4 else rules.cuts
    private fun dead(source: String) = (lineTrouble[source] ?: 0) >= 3

    private fun launch(id: String, row: Row, index: Int, request: suspend (arrived: (Long) -> Unit) -> Any) {
        val from = row.label.source
        val f = Flight(id, from, index, clock.running(), net.value.metered && row.lane == Lane.NEXT_UP && !row.onMobile)
        nextRequest[from] = clock.running() + (1000 / source(from)!!.limits.requestsPerSecond.coerceAtLeast(0.001)).toLong()
        if (flights.isEmpty()) measured = clock.running()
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

    private fun handle(f: Flight, reply: Any) {
        val row = book.rows[f.id] ?: return
        if (reply !is Reply.Line && reply !is IOException) answered(f)
        if (reply is List<*> || reply is ArchiveRef || reply is Reply.Body || reply is Reply.Piece || reply is Reply.Whole) lastGood = clock.running()
        when (reply) {
            is List<*> -> @Suppress("UNCHECKED_CAST") listed(f.id, row, reply as List<PageRef>)
            is ArchiveRef -> archived(f.id, row, reply)
            is Reply.Body -> body(f, row, reply.bytes, reply.sure)
            is Reply.Piece -> piece(f, row, reply)
            is Reply.Whole -> whole(f, row, reply)
            is Reply.Changed -> otherFile(f, row)
            is Reply.No -> no(f, row, reply)
            is Reply.Line -> line(f, row, reply.bytes)
            is IOException -> line(f, row, 0)
            is SourceException -> when (reply.problem) {
                Problem.SIGN_IN -> signIn(f.source)
                Problem.BUSY -> busy(f.source, reply.retryAfterMs)
                Problem.NOT_ALLOWED -> stepAside(f.id, Why.NOT_ALLOWED, rules.asideLongest)
                Problem.GONE -> gone(f.id, row)
                Problem.BROKEN -> refused(f, row)
            }
            else -> refused(f, row) // a source that trips over its own feet must not take the queue with it
        }
    }

    private fun signIn(source: String) = book.put(source, (book.sources[source] ?: SourceRow()).copy(why = Why.SIGN_IN))

    /** The source does not have this chapter any more. If all its pages are here, it is saved at the second look. */
    private fun gone(id: String, row: Row) { when {
        missing(row).isNotEmpty() || row.list.isEmpty() -> stepAside(id, Why.PAGES_GONE, rules.asideLongest)
        row.asideFor > 0 -> finish(id, row, null)
        else -> stepAside(id, Why.PAGES_GONE)
    } }

    private fun listed(id: String, before: Row, refs: List<PageRef>) {
        if (refs.isEmpty()) return if (missing(before).isEmpty() && before.list.isNotEmpty()) gone(id, before) else fail(id, Why.PAGES_GONE)
        val row = before.copy(trouble = before.trouble - LIST)
        val wants = refs.map { Want(it.name, it.bytes, it.sha256?.lowercase(), it.width, it.height) }
        lists[id] = Listing(refs.size, clock.running(), looks = lists[id]?.looks ?: 0) { i, arrived -> fetcher.get(refs[i], arrived) }
        if (row.state == State.READY && !row.renew) {
            if (same(manifest(id)?.pages.orEmpty().map { it.name }, wants.map { it.name }, grown = false)) { book.put(id, row.copy(list = wants)); return }
            store.drop(id)
            book.put(id, row.copy(list = wants, staged = emptyMap(), renew = true, suspect = emptyMap())); return
        }
        val same = same(row.list.map { it.name }, wants.map { it.name }, grown = true)
        // Pages whose name is still in the same place are good. The files of the others go when the chapter is saved.
        fun stays(i: Int) = same || row.list.getOrNull(i)?.name.let { it != null && it == wants.getOrNull(i)?.name }
        book.put(id, row.copy(list = wants, staged = row.staged.filterKeys(::stays), trouble = row.trouble.filterKeys(::stays)))
    }

    /** The chapter comes as one file. The pieces of it are fetched like pages. */
    private fun archived(id: String, before: Row, ref: ArchiveRef) {
        var row = before.copy(trouble = before.trouble - LIST)
        if (row.packed == null) { // for a saved chapter this means all of it again: one page cannot be had alone
            store.drop(id)
            row = row.copy(packed = Packed(), list = listOf(Want()), staged = emptyMap(), renew = row.state == State.READY, suspect = emptyMap())
        }
        book.put(id, row)
        lists[id] = Listing(row.list.size, clock.running()) { index, arrived ->
            val p = book.rows.getValue(id).packed!!
            store.startZip(id)
            fetcher.piece(ref, index.toLong() * rules.piece, if (p.whole) null else rules.piece, p.tag, arrived) { at, bytes, count ->
                try { disk.writeAt(store.zip(id), at, bytes, count) } catch (e: IOException) { zipFailed = true; throw e }
            }
        }
    }

    private fun piece(f: Flight, row: Row, r: Reply.Piece) {
        if (f.counts) addMobile(r.bytes.size.toLong())
        val packed = row.packed ?: return
        if (packed.size >= 0 && (r.size != packed.size || r.tag != packed.tag)) return otherFile(f, row)
        if (f.index == 0 && r.bytes.firstOrNull() == '<'.code.toByte()) return refused(f, row) // a sign-in page
        ok(f); paced(f, r.bytes.size)
        if (packed.size < 0) {
            val pieces = ((r.size + rules.piece - 1) / rules.piece).toInt()
            book.put(f.id, row.copy(packed = packed.copy(size = r.size, tag = r.tag), list = List(pieces) { Want() }))
            lists[f.id]?.let { l -> lists[f.id] = Listing(pieces, l.at, l.landed, l.looks, l.stale, l.fetch) }
        }
        try { store.stagePiece(f.id, f.index, r.bytes); book.jot("progress", clock.wall().toString()); written(f.id) } catch (_: IOException) { diskTrouble(f.id) }
    }

    /** The server sent all of it at once, and it is in the file already. */
    private fun whole(f: Flight, row: Row, r: Reply.Whole) {
        if (f.counts) addMobile(r.size)
        val packed = row.packed ?: return
        ok(f); paced(f, r.size.toInt())
        book.put(f.id, row.copy(packed = packed.copy(size = r.size), list = listOf(Want()), staged = mapOf(0 to Page(Store.ZIP, r.size.toInt(), r.sha256))))
        lists[f.id]?.let { l -> lists[f.id] = Listing(1, l.at, fetch = l.fetch) }
    }

    /** Pieces of two versions make no file, so start again. */
    private fun otherFile(f: Flight, row: Row) {
        land(f.id); store.drop(f.id); lists -= f.id
        refused(f, row.copy(packed = Packed(changes = (row.packed?.changes ?: 0) + 1, damaged = row.packed?.damaged ?: 0), list = listOf(Want()), staged = emptyMap()))
    }

    /** Set on the network thread: the disk failed, not the line. */
    @Volatile private var zipFailed = false
    private var box: Pair<String, Archive>? = null
    private fun opened(id: String): Archive = box?.takeIf { it.first == id }?.second ?: run { shut(); openArchive!!(store.zip(id)).also { box = id to it } }
    private fun shut() { box?.second?.close(); box = null }

    /** Takes the next page out of a file that has arrived. One at a time, so that other calls get their turn. */
    private fun unpack(id: String, row: Row): Step {
        try { if (check(id)) return Again } catch (_: IOException) { diskTrouble(id); return Hold(diskWait) }
        val index = row.list.indices.firstOrNull { it !in row.staged }
        if (index == null) {
            val damaged = row.staged.count { it.value.file == null }
            if (damaged == 0 || damaged <= rules.gaps && damaged < row.list.size && row.packed!!.damaged > 0) { shut(); return finish(id, row, null) }
            return damagedFile(id, row)
        }
        if (!store.hasZip(id)) { shut(); store.drop(id); book.put(id, row.copy(packed = Packed(damaged = row.packed!!.damaged), list = listOf(Want()), staged = emptyMap())); return Again }
        lastGood = clock.running()
        val bytes = try { opened(id).read(index) } catch (_: IOException) { shut(); diskTrouble(id); return Hold(diskWait) } catch (_: Exception) { return damagedFile(id, row) }
        val check = bytes?.let(ImageCheck::check)
        val name = row.list[index].name
        try {
            if (check is Check.Whole) store.stage(id, index, check.format, bytes, Page(null, bytes.size, sha256(bytes), check.width, check.height, name, if (shows(bytes)) null else Flaw.CANNOT_SHOW))
            else store.note(id, index, Page(null, name = name, flaw = Flaw.GONE))
        } catch (_: IOException) { diskTrouble(id); return Hold(diskWait) }
        return Hold(clock.running())
    }

    /** Fetched and damaged. Once more in an hour, in case it happened on the way. After that a few bad pages are accepted, and a hopeless file is tried once a day. */
    private fun damagedFile(id: String, row: Row): Step {
        shut(); store.drop(id); val times = row.packed!!.damaged + 1
        book.put(id, row.copy(packed = Packed(damaged = times), list = listOf(Want()), staged = emptyMap()))
        stepAside(id, Why.FILE_DAMAGED, if (times > 1) rules.asideLongest else 0)
        return Again
    }

    /** Whether page numbers still mean the same pages. Pages added at the end leave the rest where it was. */
    private fun same(old: List<String?>, new: List<String?>, grown: Boolean): Boolean = when {
        old.isEmpty() -> true
        old.any { it == null } || new.any { it == null } -> old.size == new.size
        else -> old == if (grown) new.take(old.size) else new
    }

    private fun body(f: Flight, row: Row, bytes: ByteArray, sure: Boolean) {
        val want = row.list.getOrNull(f.index) ?: return
        val sha = sha256(bytes)
        val check = ImageCheck.check(bytes)
        val t = row.trouble[f.index] ?: Trouble(); val first = t.brokenSha != sha
        val broken = t.copy(brokenSha = sha, brokenSince = if (first) clock.wall() else t.brokenSince)
        if (!sure && check is Check.CutShort && first) return line(f, row.copy(trouble = row.trouble + (f.index to broken)), bytes.size.toLong()) // most likely a cut
        if (f.counts) addMobile(bytes.size.toLong())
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
            book.put(f.id, row.copy(trouble = row.trouble + (f.index to broken.copy(tries = if (first) t.tries + 1 else maxOf(rules.tries, t.tries + 1)))))
            pageWait[f.id to f.index] = clock.running() + backoff(t.tries); return
        }
        ok(f)
        paced(f, bytes.size); pageBytes = blend(pageBytes, bytes.size.toDouble())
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
        if (frozen) return
        val now = clock.running(); val took = now - f.since
        if (took > rules.slowPage) atOnce = 1 else if (took < rules.quickPage) atOnce = rules.atOnce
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
                    if (now.state == State.WANTED || now.renew) if (gone.size > rules.gaps || gone.size == now.list.size) { book.put(f.id, now.copy(staged = now.staged - gone)); fail(f.id, Why.PAGES_GONE, rules.asideLongest) }
                    return
                }
            }
        }
        refused(f, row)
    }

    /** The server answered with something useless. This is the only thing that uses up a try. */
    private fun refused(f: Flight, row: Row, why: Why = Why.PAGE_REFUSED) {
        val t = row.trouble[f.index] ?: Trouble()
        book.put(f.id, row.copy(trouble = row.trouble + (f.index to t.copy(tries = t.tries + 1))))
        pageWait[f.id to f.index] = clock.running() + backoff(t.tries)
        if (old(f)) lists[f.id]?.stale = true // not every server says it plainly when an address has expired
        val inARow = refusedInARow.getOrPut(f.source) { LinkedHashSet() }
        if (inARow.any { it.first != f.id }) inARow.clear()
        if (inARow.isEmpty()) refusedSince[f.source] = clock.running()
        inARow += f.id to f.index
        if (inARow.size < rules.inARow) return
        // A server that restarts needs a moment. Slow down and see whether it lasts.
        if (clock.running() - refusedSince.getValue(f.source) < rules.busyFirst) { nextRequest[f.source] = clock.running() + rules.busyFirst / 4; return }
        fail(f.id, why)
    }

    /** Whether the address of this request was handed out some time ago. With a source that is asked rarely, that takes longer. */
    private fun old(f: Flight) = f.index != LIST && lists[f.id]?.let { f.since - it.at > maxOf(60_000L, (5000 / (source(f.source)?.limits?.requestsPerSecond ?: 1.0).coerceAtLeast(0.001)).toLong()) } == true

    /** The chapter steps aside. If the one before it did too, with nothing good in between, it is the source that has a problem. */
    private fun fail(id: String, why: Why, atLeast: Long = 0) {
        val from = book.rows.getValue(id).label.source
        land(id); stepAside(id, why, atLeast); refusedInARow -= from
        val last = chapterAtFault.put(from, id)
        if (last == null || last == id) return
        chapterAtFault -= from
        val was = book.sources[from]?.blockedFor ?: 0
        val pause = if (was == 0L) rules.pauseFirst else (was * 2).coerceAtMost(rules.pauseLongest)
        for (x in listOf(last, id)) book.rows[x]?.let { book.put(x, it.copy(asideFor = 0)) } // not their fault, so the next time is a first time again
        block(from, pause)
    }

    /** Never shorter than what the server has asked for before. */
    private fun block(from: String, pause: Long) = book.put(from, SourceRow(maxOf(clock.wall() + pause, book.sources[from]?.blockedUntil ?: 0), pause, Why.SERVER_BUSY))

    /** The line failed, not the server. Wait a little and start the page again; nothing is used up. */
    private fun line(f: Flight, row: Row, arrived: Long) {
        if (f.counts) addMobile(arrived)
        if (zipFailed) { zipFailed = false; return diskTrouble(f.id) }
        val n = if (arrived > 0) 1 else (lineTrouble[f.source] ?: 0) + 1; lineTrouble[f.source] = n
        if (arrived > 0) { silent -= f.id; if (clock.running() - f.since > rules.slowPage) atOnce = 1 } // two at once may be too much for it
        val t = row.trouble[f.index] ?: Trouble()
        lineWait[f.source] = clock.running() + backoff(if (arrived > 0) t.cuts / 4 else n - 1)
        if (arrived == 0L) { if (silent.merge(f.id, 1, Int::plus)!! >= rules.silences) skipped += f.id; return }
        book.put(f.id, row.copy(trouble = row.trouble + (f.index to t.copy(cuts = t.cuts + 1))))
        if (cutInARow.merge(f.id, 1, Int::plus)!! >= if (row.asideFor > 0) rules.cuts / 2 else rules.cuts) stepAside(f.id, Why.LINE_TOO_BAD) // every cut costs data
    }

    /** The line works, whatever the answer was. */
    private fun answered(f: Flight) {
        lineTrouble -= f.source; lineWait -= f.source; doubted -= f.id; skipped -= f.id
        val shared = (silent.remove(f.id) ?: 0) > 0 // this one was silent too, so it was the line
        for (id in skipped.toList()) if (id != f.id && book.rows[id]?.label?.source == f.source) {
            skipped -= id; silent -= id
            if (shared) doubted -= id else if (!doubted.add(id)) { doubted -= id; stepAside(id, Why.LINE_TOO_BAD) }
        }
    }

    /** A good page. A page list does not count: a source can hand out fine lists and no pages. */
    private fun ok(f: Flight) {
        refusedInARow -= f.source; chapterAtFault -= f.source; cutInARow -= f.id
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
    private fun stepAside(id: String, why: Why, atLeast: Long = 0) {
        val row = book.rows.getValue(id)
        val pause = maxOf(atLeast, when {
            why == Why.LINE_TOO_BAD -> if (row.asideFor == 0L) rules.pauseFirst * 2 else rules.asideFirst
            else -> (row.asideFor * 2).coerceIn(rules.asideFirst, rules.asideLongest)
        })
        land(id); lists -= id; forgetWaits(id); cutInARow -= id
        book.put(id, row.again().copy(asideUntil = clock.wall() + pause, asideFor = maxOf(pause, row.asideFor), why = why))
    }

    /** A clean slate, except for what is known about a file that is broken at the source. */
    private fun Row.again() = copy(asideUntil = 0, why = null, trouble = trouble.mapValues { (_, t) -> Trouble(brokenSha = t.brokenSha, brokenSince = t.brokenSince, lostSince = t.lostSince) }.filterValues { it.brokenSha != null || it.lostSince > 0 })

    private fun backoff(n: Int): Long = ((rules.firstWait shl n.coerceIn(0, 10)).coerceAtMost(rules.longestWait) * (0.8 + 0.4 * random.nextDouble())).toLong()

    private fun finish(id: String, row: Row, listing: Listing?): Step {
        if (row.packed?.here == false) {
            val names = try { opened(id).pages } catch (_: IOException) { diskTrouble(id); return Hold(diskWait) } catch (_: Exception) { return damagedFile(id, row) }
            try { store.unpackFrom(id, names) } catch (_: IOException) { diskTrouble(id); return Hold(diskWait) }
            lists -= id; return Again
        }
        val fresh = row.state == State.WANTED || row.renew
        // The page list may have changed while the pages were coming in, and then their numbers mean other pages. So look once more.
        if (listing != null && listing.landed > 0 && listing.looks < 4) { listing.looks++; listing.stale = true; return Again }
        try { if (row.state == State.WANTED) store.save(id) else { pictures = Pictures(); store.saveRepair(id) } } catch (_: IOException) { diskTrouble(id); return Hold(diskWait) }
        lists -= id; forgetWaits(id)
        if (fresh && row.packed == null) audit(id)
        return Again
    }

    private fun series(label: Label) = book.rows.filter { (_, r) -> r.state == State.READY && r.label.source == label.source && r.label.series == label.series }

    /** How often each picture turns up in the chapters of a series. Kept for the next one, because reading hundreds of manifests takes a phone seconds. */
    private class Pictures(val chapters: MutableSet<String> = HashSet(), val seen: HashMap<String, Int> = HashMap())
    private var pictures = Pictures()

    /** The same picture in many places is a credits page or a "not available" stand-in. Fetching one again tells which. */
    private fun audit(id: String) {
        val row = book.rows.getValue(id); val all = series(row.label).keys
        if (pictures.chapters != all - id) pictures = Pictures()
        for (c in all - pictures.chapters) { pictures.chapters += c; for (p in manifest(c)?.pages.orEmpty()) if (p.file != null) pictures.seen.merge(p.sha256, 1, Int::plus) }
        val suspects = manifest(id)?.pages.orEmpty().withIndex().filter { (_, p) -> p.file != null && (pictures.seen[p.sha256] ?: 0) >= rules.repeats && book.note("repeat/${p.sha256}") == null }.distinctBy { it.value.sha256 }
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
            val w = if (hosts == 0 || id in active || !r.needsWork) null else waiting[id] ?: barrier(r)?.let { it to null } ?: r.why?.let { it to r.asideUntil }
                ?: book.sources[r.label.source]?.takeIf { it.why == Why.SIGN_IN || it.blockedUntil > clock.wall() }?.let { (it.why ?: Why.SERVER_BUSY) to if (it.why == Why.SIGN_IN) null else it.blockedUntil }
            val whole = r.state == State.READY
            r.label.key to Status(
                r.label, r.state,
                done = if (whole) r.pages - r.gaps else r.staged.count { it.value.file != null },
                total = if (whole) r.pages else r.list.size, inMegabytes = !whole && r.packed?.here == false,
                active = id in active, why = w?.first ?: r.why, until = if (w != null) w.second else r.asideUntil.takeIf { it > 0 },
                bytes = if (whole) r.bytes else r.staged.values.sumOf { it.bytes.toLong() },
                gaps = r.gaps, flawed = r.flawed, toFix = r.fix.size, lane = r.lane, place = r.place,
            )
        }
        val wanted = book.rows.values.filter { it.state == State.WANTED }
        val usual = wanted.filter { it.list.isNotEmpty() }.map { it.list.size }.average().takeIf { !it.isNaN() } ?: 0.0
        val left = wanted.sumOf { if (it.list.isEmpty()) usual else (it.list.size - it.staged.size).toDouble() }
        val files = wanted.filter { it.packed?.here == false } // their pieces are no pages, so they are counted in bytes
        val bytes = (left - files.sumOf { it.list.size - it.staged.size }).coerceAtLeast(0.0) * pageBytes + files.sumOf { it.packed!!.size.coerceAtLeast(0) - it.staged.values.sumOf { p -> p.bytes.toLong() } }.coerceAtLeast(0)
        _pace.value = Pace(if (paceTime > 0) (paceBytes * 1000 / paceTime).toLong() else 0, left.toInt(), bytes.toLong(), book.note("progress")?.toLongOrNull() ?: 0)
    }

    private companion object { const val LIST = -1; const val LATER = 1_000_000L }
}
