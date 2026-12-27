package io.github.abuctf.yomu.background

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.LruCache
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.edit
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.YomuApp
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.downloads.needsYou
import io.github.abuctf.yomu.downloads.place
import io.github.abuctf.yomu.downloads.trouble
import io.github.abuctf.yomu.library.Usual
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.widget.squareOf
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import yomu.engine.Rest
import yomu.engine.Status
import yomu.engine.Why
import yomu.source.ChapterKey

/**
 * Keeps the downloads going while Yomu isn't on the screen, as far as Android allows it.
 *
 * Android has three ways, and which one is right depends on its version and on whether someone is looking. From 14 on, a
 * transfer that the user asked for may run for as long as it takes. Before that, a worker with a notification may. Both
 * can only be started while the app is on the screen. When they have ended, a plain worker comes back at the right time
 * and goes on for a few minutes.
 */
class Background(private val context: Context, private val graph: Graph) {
    val notes by lazy { Notes(context) { graph.settings.shade?.lamp?.toArgb() ?: ComicLight.PEPPER_AND_CARROT.shine().lamp } }
    val beat = Beat(context)

    private val store = context.getSharedPreferences("background", Context.MODE_PRIVATE)
    private val _waitedFor = MutableStateFlow<Set<Long>>(store.getStringSet(WAITED, null).orEmpty().mapNotNullTo(HashSet()) { it.toLongOrNull() })

    /** Chapters that somebody wants to hear of, each on its own. Written down, because Android ends an app that only waits. */
    val waitedFor: StateFlow<Set<Long>> = _waitedFor

    fun tellOf(chapter: Long, yes: Boolean) {
        val now = _waitedFor.updateAndGet { if (yes) it + chapter else it - chapter }
        store.edit { putStringSet(WAITED, now.mapTo(HashSet()) { "$it" }) }
        // Who waits for it wants to find it here later on.
        if (yes) graph.scope.launch { graph.downloads.keep(listOf(chapter)) }
    }

    /** Who has stopped a chapter or removed it doesn't wait for it any more, however it comes later. */
    fun forget(chapters: Set<Long>) {
        for (id in waitedFor.value intersect chapters) tellOf(id, false)
    }

    /** Series that were taken out of the queue from the note. Nothing of them is missing any more, and that doesn't make them ready. */
    private val stopped = MutableStateFlow<Set<Long>>(emptySet())

    /** How many of the ways below are at it now. Two can overlap for a moment. */
    private val running = MutableStateFlow(0)

    /** Somebody downloads although the app isn't on the screen. */
    val isRunning: StateFlow<Boolean> = running.map { it > 0 }.stateIn(graph.scope, SharingStarted.Eagerly, false)

    /** What to say at the end. The note about what arrives and the one about what is here are never there together. */
    private val news = ConcurrentHashMap<Long, () -> Unit>()

    /** Those that a note has said are on their way, by comic, once it speaks of others that still have to wait. They are told when they are here all the same. */
    private val coming = ConcurrentHashMap<Long, Set<Long>>()

    private val isSeen get() = graph.isSeen
    private val work get() = WorkManager.getInstance(context)
    private val downloads get() = graph.downloads

    /** Call it while the app is on the screen, and it runs until then. Starts the long way as soon as there is something to do. */
    suspend fun watch() {
        beat.lookBack()
        downloads.start()
        coroutineScope {
            launch { combine(downloads.origins, wifiOnly) { origins, wifi -> origins.any { it.newToo || it.tellNew } to wifi }.distinctUntilChanged().collect { (some, wifi) -> lookDaily(some, wifi) } }
            combine(downloads.status, downloads.engine.paused, wifiOnly) { all, paused, wifi -> Triple(!paused && all.values.any { it.canGoOn }, all.values.any { it.active }, wifi && !all.values.mayUseMobile()) }
                .distinctUntilChanged().collect { (some, _, wifi) -> if (some) startLong(wifi) }
        }
    }

    private val wifiOnly: Flow<Boolean> get() = combine(graph.settings.prefs, downloads.mobileOnce) { prefs, once -> prefs.onlyWifi && !once }.distinctUntilChanged()

    /** For at least one of them somebody has said yes to mobile data. The others go on waiting for Wi-Fi, whatever network there is. */
    private fun Collection<Status>.mayUseMobile() = any { it.onMobile && it.canGoOn && it.canComeOverMobile }

    /** A server at home can't, unless there is a tunnel that leads there. */
    private val Status.canComeOverMobile get() = downloads.sources[label.source]?.limits?.local != true || downloads.connection.value.leadsHome

    private fun startLong(wifi: Boolean) {
        if (Build.VERSION.SDK_INT >= 34) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            val network = if (wifi) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
            // The same one again would stop it first.
            @Suppress("DEPRECATION")
            if (jobs.getPendingJob(TRANSFER)?.networkType == network) return
            val left = downloads.engine.pace.value.bytesLeft
            val job = JobInfo.Builder(TRANSFER, ComponentName(context, TransferJob::class.java)).setUserInitiated(true).setPersisted(true).setRequiredNetworkType(network)
                .setEstimatedNetworkBytes(if (left > 0) left else JobInfo.NETWORK_BYTES_UNKNOWN.toLong(), JobInfo.NETWORK_BYTES_UNKNOWN.toLong()).build()
            // It says no if the app has just left the screen. Then the plain way has to do.
            if (jobs.schedule(job) != JobScheduler.RESULT_SUCCESS) later(Rest(null))
        } else {
            val request = OneTimeWorkRequestBuilder<TransferWorker>().setConstraints(Constraints(if (wifi) NetworkType.UNMETERED else NetworkType.CONNECTED)).build()
            // Two names, because one that waits for Wi-Fi would keep the other one out.
            work.cancelUniqueWork(if (wifi) "transfer" else "transfer on Wi-Fi")
            work.enqueueUniqueWork(if (wifi) "transfer on Wi-Fi" else "transfer", ExistingWorkPolicy.KEEP, request)
        }
    }

    /** Downloads until there is nothing to do for now, and tells whoever isn't looking what came of it. [short] is for a worker that Android ends after ten minutes. */
    suspend fun run(short: Boolean = false, say: (android.app.Notification) -> Unit): Rest? {
        var rest: Rest? = null
        running.update { it + 1 }
        try {
            beat.during { rest = runNow(short, say) }
        } catch (_: java.io.IOException) {
            // The phone is full, or its memory is damaged. Another try right now would end in the same way.
            rest = Rest(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(30))
        } finally {
            running.update { it - 1 }
        }
        // Android may end the app right after this.
        graph.widgets.draw()
        return rest
    }

    private suspend fun runNow(short: Boolean, say: (android.app.Notification) -> Unit): Rest? = coroutineScope {
        downloads.start()
        notes.stopWaiting()
        stopped.value = emptySet()
        // The phone may have frozen the app for hours. What stands outside of it is put right before anything else.
        graph.widgets.draw()
        graph.widgets.follow()
        val told = toldBefore()
        var rest: Rest? = null
        // A short one has no note.
        val telling = if (short) null else launch {
            downloads.calmStatus.filterNotNull().collect { calm ->
                val now = calm.arrives
                say(notes.arriving(calm, now?.let { sightOf(it) }, now?.takeIf { it.why != null }?.let { graph.trouble(it, originOf(it)?.sourceName ?: "The source") }, downloads.engine.pace.value.lastProgress))
                delay(1000)
            }
        }
        val looking = launch {
            combine(downloads.status, graph.library.shelf, downloads.origins, ::Triple).conflate().collect { (all, shelf, origins) ->
                lookForNews(told, all, shelf, origins)
                delay(300)
            }
        }
        val beating = launch { beat.go() }
        val working = launch { rest = if (short) downloads.work(PATIENCE, SILENCE) else downloads.work(PATIENCE) }
        // Nobody has to wait for a minute of nothing after the last page.
        val end = launch {
            while (true) {
                combine(downloads.status, downloads.engine.paused, graph.library.unchecked) { all, paused, unchecked -> (paused || all.values.none { it.canGoOn }) && unchecked == 0 }.first { it }
                delay(1500)
                if ((downloads.engine.paused.value || downloads.status.value.values.none { it.canGoOn }) && graph.library.unchecked.first() == 0) break
            }
            working.cancel()
        }
        working.join()
        end.cancel()
        beating.cancel()
        telling?.cancel()
        // The last chapter is looked at once more after it arrived, and the note about its series waits for that.
        withTimeoutOrNull(20_000) { graph.library.unchecked.first { it == 0 } }
        looking.cancelAndJoin()
        // The last chapter can have come after the last look, on a slow phone. So there is always one more, and a few if the library hasn't heard of it yet.
        var tries = 50
        while (!lookForNews(told, downloads.status.value, graph.library.shelf.first(), downloads.origins.first()) && --tries > 0) delay(100)
        rest
    }

    /** A note that still says that something is out was never followed by the word that it is here, because Android had ended the run in which it came. So it isn't old. */
    private suspend fun toldBefore(): Told {
        val out = notes.toldOut()
        return Told(downloads.origins.first().associate { origin ->
            val open = out[origin.seriesId]?.chapters.orEmpty()
            origin.seriesId to graph.library.chaptersNow(origin.seriesId).filter { it.isHere && it.id !in open }.mapTo(HashSet()) { it.id }
        })
    }

    /**
     * [new] chapters of a comic are out. Whoever has the app open sees them there, and those that come over this network right away are told when they are here.
     * If the last note about this comic is still there, the ones that it names go into the new one.
     */
    suspend fun tellOut(origin: Origin, new: List<Chapter>) {
        if (isSeen.value) return
        val named = notes.toldOut()[origin.seriesId]?.chapters.orEmpty() + new.map { it.id }
        val rows = graph.library.chapters(origin.seriesId).first()
        // Of a comic that stays a few chapters ahead, the newest one may be far from coming.
        val some = rows.filter { it.chapter.id in named && it.chapter.state == State.AWAY && !it.isRead && (isOnItsWay(it.chapter) == origin.newToo || waitsForOthers(it)) }.ifEmpty { return }
        if (!origin.newToo) return sayOut(origin, rows, some, if (some.any { canCome(it.chapter) }) Way.ASKS else Way.ASKS_FIRST)
        // An earlier one may be coming over mobile data, because somebody said so, and that brings no other.
        val (now, later) = some.partition { wayOf(listOf(it)) == Way.COMES }
        if (later.isEmpty()) return
        coming.merge(origin.seriesId, now.mapTo(HashSet()) { it.chapter.id }, Set<Long>::plus)
        sayOut(origin, rows, later, wayOf(later))
    }

    /** Of a comic whose new chapters come ten at once, over Wi-Fi. There are enough of them, and nobody has asked the downloader for them yet. */
    private fun waitsForOthers(row: ChapterRow) = row.isAside && !isOnItsWay(row.chapter)

    private fun canCome(chapter: Chapter) = chapter.download?.let { downloads.canCome(it) } == true

    /** Asked for, and nobody has to help it. A pause has its own word. */
    private fun isOnItsWay(chapter: Chapter) = downloads.status.value[chapter.download]?.let { it.canGoOn || it.why == Why.PAUSED } == true

    /** What happens with chapters that were asked for. */
    private fun wayOf(some: List<ChapterRow>): Way = if (downloads.engine.paused.value) Way.PAUSED else if (some.any { !waitsForOthers(it) && canCome(it.chapter) }) Way.COMES else Way.WAITS

    private suspend fun sayOut(origin: Origin, rows: List<ChapterRow>, some: List<ChapterRow>, way: Way) {
        val series = graph.library.seriesNow(origin.seriesId) ?: return
        val chapters = some.map { it.chapter }
        val canUseMobile = downloads.sources[origin.source]?.limits?.local != true || downloads.connection.value.leadsHome
        notes.out(series.id, series.title, rows, chapters, sizeWords(chapters, Usual.of(rows)), way, canUseMobile, sightOf(series.id, chapters.first()))
    }

    /** From the buttons on that note. */
    suspend fun getOut(seriesId: Long, chapters: Set<Long>, onMobile: Boolean) {
        downloads.start()
        val origin = downloads.origins.first().firstOrNull { it.seriesId == seriesId }
        val rows = graph.library.chapters(seriesId).first()
        // It can be hours old, and by now somebody has read one of them, or taken the comic out of the library.
        val some = rows.filter { it.chapter.id in chapters && it.chapter.state == State.AWAY }
        if (origin == null || some.isEmpty()) return notes.forgetOut(seriesId)
        downloads.get(seriesId, some.map { it.chapter }, onMobile)
        sayOut(origin, rows, some, wayOf(some))
        later(Rest(null))
    }

    /** From the buttons "Pause" and "Go on". */
    suspend fun pause(yes: Boolean) {
        downloads.start()
        downloads.pause(yes)
        sayAgain()
        if (!yes) later(Rest(null))
    }

    /** What the notes say about chapters that were asked for has to stay true. Those that were [stopped] don't come by themselves any more. */
    private suspend fun sayAgain(stopped: Set<Long> = emptySet()) {
        val origins = downloads.origins.first()
        for ((seriesId, told) in notes.toldOut()) {
            if (told.way == Way.ASKS || told.way == Way.ASKS_FIRST) continue
            val rows = graph.library.chapters(seriesId).first()
            val some = rows.filter { it.chapter.id in told.chapters && it.chapter.id !in stopped && it.chapter.state == State.AWAY }
            val origin = origins.firstOrNull { it.seriesId == seriesId }
            if (origin == null || some.isEmpty()) notes.forgetOut(seriesId) else sayOut(origin, rows, some, wayOf(some))
        }
    }

    /** Call it when the note about what arrives is gone. */
    fun tellNews() {
        for (id in news.keys) news.remove(id)?.takeIf { !isSeen.value && id !in stopped.value }?.invoke()
    }

    private suspend fun originOf(status: Status): Origin? = downloads.origins.first().firstOrNull { it.source == status.label.source && it.series == status.label.series }

    /** Kept, because the note is written anew with each page. */
    private val sights = LruCache<Pair<ChapterKey, Boolean>, Sight>(8)

    /** The colors and the picture of what arrives. The picture is chosen when the first three pages are here, and until then there is the one of the comic. */
    private suspend fun sightOf(status: Status): Sight? {
        val key = status.label.key to (!status.inMegabytes && status.total > 0 && status.done >= minOf(3, status.total))
        val series = originOf(status)?.let { graph.library.seriesNow(it.seriesId) } ?: return null
        // A comic gets its own colors a moment after its first picture, and from then on the note has them too.
        sights[key]?.takeIf { it.lamp == series.light.shine().lamp }?.let { return it }
        return sightOf(series.id, graph.library.chaptersNow(series.id).firstOrNull { it.place == status.label.key.place })?.also { if (it.picture != null) sights.put(key, it) }
    }

    private suspend fun sightOf(seriesId: Long, chapter: Chapter?): Sight? = graph.library.seriesNow(seriesId)?.let { series ->
        Sight(series.light.shine().lamp, graph.squareOf(series, chapter, (72 * context.resources.displayMetrics.density).toInt()))
    }

    /** What nobody has to hear of any more: the chapters of each series that were here before, or were told on their own. */
    private class Told(before: Map<Long, Set<Long>>) {
        val old = HashMap(before)

        /** How each series was when it was looked at. */
        val looked = HashMap<Long, SeriesRow>()
    }

    /** The downloader knows of a chapter a moment before the library does, and that one looks at it once more. */
    private fun Chapter.isComing(all: Map<ChapterKey, Status>) = state == State.NEW || state == State.AWAY && download?.let { all[it] }?.let { it.state == yomu.engine.State.READY && it.toFix == 0 } == true

    /** One look at all that came. It can be cut off at any point and done again. False if some of it is only about to come into the library. */
    private suspend fun lookForNews(told: Told, all: Map<ChapterKey, Status>, shelf: List<SeriesRow>, origins: List<Origin>): Boolean {
        val (old, looked) = told.old to told.looked
        val out = notes.toldOut()
        var isAll = true
        for (id in waitedFor.value) {
            val chapter = graph.library.chapterNow(id)
            if (chapter?.isComing(all) == true) isAll = false
            if (chapter != null && (chapter.state == State.AWAY || chapter.state == State.NEW)) continue
            val title = chapter?.takeIf { !isSeen.value }?.let { graph.library.seriesNow(it.seriesId)?.title }
            if (chapter != null && title != null) {
                notes.ready(chapter, title, sightOf(chapter.seriesId, chapter))
                // It isn't told a second time together with the others.
                old[chapter.seriesId] = old[chapter.seriesId].orEmpty() + id
            }
            tellOf(id, false)
        }
        // While it is paused nothing can go on, and that doesn't make anything ready.
        if (downloads.engine.paused.value) return isAll
        // This comes again with each page, and there can be hundreds of comics. So only those with something new are looked at any closer.
        val series = shelf.associateBy { it.series.id }
        val byComic by lazy(LazyThreadSafetyMode.NONE) { all.values.groupBy { it.label.source to it.label.series } }
        for (origin in origins) {
            val row = series[origin.seriesId] ?: continue
            if (looked[origin.seriesId] == row) continue
            val mine = byComic[origin.source to origin.series].orEmpty()
            // One that a note has told of is told as soon as it is here. All others are told together.
            val isOver = mine.none { it.canGoOn }
            val named = out[origin.seriesId]?.chapters.orEmpty() + coming[origin.seriesId].orEmpty()
            if (!isOver && named.isEmpty()) continue
            val rows = if (row.unchecked > 0) null else graph.library.chapters(origin.seriesId).first()
            // Until all of it is there the number would be too small.
            if (rows == null || rows.any { it.chapter.isComing(all) }) {
                isAll = false
                continue
            }
            // What came while the app was open was seen there.
            if (isSeen.value) old[origin.seriesId] = rows.filter { it.chapter.isHere }.mapTo(HashSet()) { it.chapter.id }
            // What is only here to be read isn't news to whoever has opened it.
            val passing = downloads.passing.value
            val came = rows.filter { it.chapter.isHere && !it.isRead && it.chapter.id !in old[origin.seriesId].orEmpty() && it.chapter.id !in passing && (isOver || it.chapter.id in named) }
            if (came.isEmpty()) {
                if (isOver) news.remove(origin.seriesId)
            } else {
                val sight = sightOf(origin.seriesId, came.first().chapter)
                news[origin.seriesId] = { notes.ready(origin.seriesId, row.series.title, rows, came, missing = mine.count { it.state == yomu.engine.State.WANTED && !it.canGoOn }, sight) }
            }
            if (isOver) looked[origin.seriesId] = row
        }
        return isAll
    }

    /** There is something to do, and none of it can be done over the network that there is. */
    fun hasToWait(): Boolean = downloads.hasToWait && downloads.status.value.values.none { it.canGoOn && downloads.canCome(it.label.key) }

    /** What is left waits for Wi-Fi, and nothing is said about it. Somebody was told already, and may have wiped that away. */
    suspend fun wait() {
        // What came in a run that Android has ended can still be told.
        lookForNews(toldBefore(), downloads.status.value, graph.library.shelf.first(), downloads.origins.first())
        val left = work.getWorkInfosForUniqueWorkFlow("later").first().filter { !it.state.isFinished }
        // One that only comes hours from now, for pages that were refused, would keep the new chapter waiting on Wi-Fi. The next one looks after both.
        val soon = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(20)
        if (left.none { it.state == WorkInfo.State.ENQUEUED && it.nextScheduleTimeMillis <= soon }) after(Rest(null, setOf(Why.NEEDS_WIFI)), fromWorker = left.any { it.state == WorkInfo.State.RUNNING }, isQuiet = true)
    }

    /** What is left is tried again when it makes sense, for a few minutes each time. */
    suspend fun after(rest: Rest?, fromWorker: Boolean = false, isQuiet: Boolean = false) {
        if (downloads.engine.paused.value) return
        val all = downloads.status.value.values.filter { it.state == yomu.engine.State.WANTED || it.toFix > 0 }
        fun minutes(count: Long) = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(count)
        // Set aside for an hour or more, because their pages were refused. The screen says when it tries again, so it has to.
        val aside = all.filter { !it.canGoOn }.mapNotNull { it.until }.minOrNull()?.coerceAtLeast(minutes(1))
        if (downloads.hasGathered()) gatherLater()
        if (all.none { it.canGoOn }) {
            if (aside != null) later(Rest(aside), fromWorker)
            return
        }
        if (!isQuiet) {
            needingWifi(rest?.whys.orEmpty()).firstOrNull()?.let { sightOf(it) }
            tellWaiting(rest?.whys.orEmpty())
        }
        // Without a time, only something outside can change it. The network that is asked for below is that, but it may not be all of it.
        val until = rest?.until ?: minutes(if (rest == null) 1 else 15)
        later(Rest(if (aside != null) minOf(aside, until) else until, rest?.whys.orEmpty()), fromWorker)
    }

    /** What is left, if nobody looks and only Wi-Fi can bring it. */
    private fun needingWifi(whys: Set<Why>, lostNetwork: Boolean = false): List<Status> {
        val left = downloads.status.value.values.filter { it.canGoOn }.sortedWith(compareBy({ it.lane }, { it.place }))
        val needsWifi = lostNetwork && graph.settings.prefs.value.onlyWifi && !downloads.mobileOnce.value && !left.mayUseMobile() || whys == setOf(Why.NEEDS_WIFI) || left.all { it.why == Why.NEEDS_WIFI }
        return if (isSeen.value || !needsWifi) emptyList() else left
    }

    /** [whys] are what the downloader said at its end. [lostNetwork] is what Android has seen a moment before the downloader does. It doesn't wait for a picture that isn't there. */
    fun tellWaiting(whys: Set<Why> = emptySet(), lostNetwork: Boolean = false) {
        // A new chapter has a note of its own that says so.
        val told = notes.toldOut().values.filter { it.way == Way.WAITS }.flatMapTo(HashSet()) { it.places }
        val left = needingWifi(whys, lostNetwork).filter { it.label.key.place !in told }.ifEmpty { return }
        val first = left.first().label
        val sight = sights[first.key to true] ?: sights[first.key to false]
        val isOne = left.all { it.label.source == first.source && it.label.series == first.series }
        val canUseMobile = left.any { it.canComeOverMobile }
        notes.waitsForWifi(left.size, canUseMobile, first.seriesTitle.takeIf { isOne }, if (isOne) sight else sight?.let { Sight(it.lamp) })
    }

    private fun later(rest: Rest, fromWorker: Boolean = false) {
        // Others can go on over mobile data while the chapters from a server at home wait.
        val wifi = rest.whys == setOf(Why.NEEDS_WIFI) || graph.settings.prefs.value.onlyWifi && !downloads.mobileOnce.value && !downloads.status.value.values.mayUseMobile()
        val delay = ((rest.until ?: 0) - System.currentTimeMillis()).coerceIn(0, TimeUnit.HOURS.toMillis(24))
        val request = OneTimeWorkRequestBuilder<CatchUp>().setConstraints(Constraints(if (wifi) NetworkType.UNMETERED else NetworkType.CONNECTED)).setInitialDelay(delay, TimeUnit.MILLISECONDS).build()
        // A worker that replaced its own name would stop itself.
        work.enqueueUniqueWork("later", if (fromWorker) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE, request)
    }

    /** Ten new chapters that come together aren't in the line before there is Wi-Fi. What is in it has times of its own, and may use other networks. */
    private fun gatherLater() {
        val request = OneTimeWorkRequestBuilder<CatchUp>().setConstraints(Constraints(NetworkType.UNMETERED)).setInitialDelay(15, TimeUnit.MINUTES).build()
        work.enqueueUniqueWork("gathered", ExistingWorkPolicy.KEEP, request)
    }

    /**
     * Twice a day, so that a new chapter is here before somebody looks for it. A list is small, so mobile data will do for that, and then
     * the note says what waits for [wifi]. Only abroad nothing is spent without a yes.
     */
    private fun lookDaily(some: Boolean, wifi: Boolean) {
        if (!some) {
            work.cancelUniqueWork("daily")
            return
        }
        val network = if (wifi) NetworkType.NOT_ROAMING else NetworkType.CONNECTED
        val request = PeriodicWorkRequestBuilder<CatchUp>(12, TimeUnit.HOURS).setConstraints(Constraints(network, requiresBatteryNotLow = true)).setInitialDelay(6, TimeUnit.HOURS).build()
        work.enqueueUniquePeriodicWork("daily", ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** From the button on the note that waits for Wi-Fi. */
    fun useMobileOnce() {
        downloads.mobileOnce.value = true
        notes.stopWaiting()
        later(Rest(null))
    }

    /** From the button on the note about what is arriving. */
    suspend fun stop() {
        stopped.value = downloads.origins.first().mapTo(HashSet()) { it.seriesId }
        val passing = downloads.passing.value
        val gone = downloads.stopAll().filter { it.second.isNotEmpty() }
        val chapters = gone.flatMap { it.second }
        val ids = chapters.mapTo(HashSet()) { it.id }
        sayAgain(ids)
        // The note stays longer than anything can wait for it, so it says itself whom somebody waited for.
        if (gone.isNotEmpty()) notes.stopped(chapters, waitedFor.value intersect ids, ids.filterTo(HashSet()) { it in passing }, gone.singleOrNull()?.let { (series, chapters) -> sightOf(series, chapters.first()) })
    }

    /** And from the one that says so. By now all of them count as removed, so it also knows which ones were [removed] before, and how each of them stood [aside]. Those that were only [passing] do so again, also if somebody has closed them since then. */
    suspend fun undoStop(chapters: List<Long>, waited: List<Long> = emptyList(), passing: List<Long> = emptyList(), removed: List<Long> = emptyList(), aside: List<Int> = emptyList()) {
        notes.forgetStopped()
        stopped.value = emptySet()
        for (id in passing) downloads.letPass(id)
        val before = chapters.mapIndexedNotNull { i, id -> graph.library.chapterNow(id)?.copy(dropped = id in removed, aside = aside.getOrElse(i) { 0 }) }
        for ((series, some) in before.groupBy { it.seriesId }) downloads.getBack(series, some)
        // Only now, because a new start of the downloader first finishes what was stopped, and forgets who waits for it.
        for (id in waited) tellOf(id, true)
        later(Rest(null))
    }

    companion object {
        const val PATIENCE = 60_000L
        private const val TRANSFER = 1
        private const val WAITED = "waited"

        /** Shorter than [SHORT], so that a worker learns that a server is off, and doesn't come back every minute. */
        private val SILENCE = TimeUnit.MINUTES.toMillis(5)

        /** Android ends a plain worker after ten minutes. */
        val SHORT = TimeUnit.MINUTES.toMillis(9)

        /** What of that goes to the lists of chapters at most. */
        val LOOK = TimeUnit.MINUTES.toMillis(3)
    }
}

/** It isn't here yet, and it can come without anybody's help. */
val Status.canGoOn: Boolean get() = (state == yomu.engine.State.WANTED || toFix > 0) && why != Why.PAUSED && why?.needsYou != true

private val Context.graph get() = (applicationContext as YomuApp).graph

/** From Android 14 on. */
@RequiresApi(34)
class TransferJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val background = graph.background
        fun say(note: android.app.Notification) = setNotification(params, Notes.ARRIVING, note, JOB_END_NOTIFICATION_POLICY_REMOVE)
        say(background.notes.arriving())
        running = scope.launch {
            background.after(background.run(say = ::say))
            jobFinished(params, false)
            background.tellNews()
        }
        return true
    }

    /** The network is gone, or Android needs the phone for something else. It starts it again when that has passed. */
    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        graph.background.tellNews()
        if (params.stopReason == JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY) graph.background.tellWaiting(lostNetwork = true)
        return true
    }

    override fun onDestroy() {
        running?.cancel()
        super.onDestroy()
    }
}

/** Up to Android 13. */
class TransferWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo = info(applicationContext.graph.background.notes.arriving())

    private fun info(note: android.app.Notification) =
        if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(Notes.ARRIVING, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(Notes.ARRIVING, note)

    override suspend fun doWork(): Result {
        val background = applicationContext.graph.background
        val long = try {
            setForeground(getForegroundInfo())
            true
        } catch (_: IllegalStateException) {
            // Android 12 and 13 allow this only while the app is on the screen. It was, but the network took too long.
            false
        }
        var rest: Rest? = null
        withTimeoutOrNull(if (long) Long.MAX_VALUE else Background.SHORT) { rest = background.run(short = !long) { if (long) background.notes.show(it) } }
        background.after(rest)
        background.tellNews()
        return Result.success()
    }
}

/** Goes on where the others stopped, and looks for new chapters. */
class CatchUp(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = applicationContext.graph
        if (!graph.hasDownloads.first()) return Result.success()
        val background = graph.background
        var rest: Rest? = null
        var hasToWait = false
        withTimeoutOrNull(Background.SHORT) {
            withTimeoutOrNull(Background.LOOK) { graph.downloads.lookForNew(justAsked = graph.downloads.hasToWait) }
            hasToWait = background.hasToWait()
            if (!hasToWait) rest = background.run(short = true) {}
        }
        if (hasToWait) background.wait() else background.after(rest, fromWorker = true)
        background.tellNews()
        return Result.success()
    }
}

/** The buttons on the notes, and "Pause" on the widget. */
class Press : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val graph = context.graph
        when (intent.action) {
            PAUSE -> soon(graph) { graph.background.pause(true) }
            GO_ON -> soon(graph) { graph.background.pause(false) }
            STOP -> soon(graph) { graph.background.stop() }
            UNDO -> soon(graph) {
                fun some(name: String) = intent.getLongArrayExtra(name)?.toList().orEmpty()
                graph.background.undoStop(some(Notes.CHAPTERS), some(Notes.WAITED), some(Notes.PASSING), some(Notes.REMOVED), intent.getIntArrayExtra(Notes.ASIDE)?.toList().orEmpty())
            }
            MOBILE -> graph.background.useMobileOnce()
            GET, GET_ON_MOBILE -> soon(graph) { graph.background.getOut(intent.getLongExtra(Notes.SERIES, 0), intent.getLongArrayExtra(Notes.CHAPTERS)?.toSet().orEmpty(), onMobile = intent.action == GET_ON_MOBILE) }
        }
    }

    /** Android waits a few seconds for it. */
    private fun soon(graph: Graph, what: suspend () -> Unit) {
        val pending = goAsync()
        graph.scope.launch {
            try {
                what()
                graph.widgets.draw()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val PAUSE = "pause"
        const val GO_ON = "go on"
        const val STOP = "stop"
        const val UNDO = "undo"
        const val MOBILE = "mobile"
        const val GET = "get"
        const val GET_ON_MOBILE = "get on mobile"
    }
}
