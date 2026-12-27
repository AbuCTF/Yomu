package io.github.abuctf.yomu.reader

import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Library
import io.github.abuctf.yomu.data.OpenChapter
import io.github.abuctf.yomu.data.OpenException
import io.github.abuctf.yomu.data.OpenTrouble
import io.github.abuctf.yomu.data.PageNotes
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.Slept
import io.github.abuctf.yomu.data.Spot
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.check
import io.github.abuctf.yomu.data.measure
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.downloads.Downloads
import io.github.abuctf.yomu.downloads.download
import java.io.IOException
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import yomu.comic.Place
import yomu.comic.Shape
import yomu.comic.shapeOf

/**
 * Where somebody was before they jumped or were carried away: how far into the chapter, and in words. [unread] are chapters that ran through since then without anybody looking,
 * and in the history they have [slept] for so long.
 */
class WayBack(val chapter: Long, val place: Place, val part: Float, val words: String, val unread: List<Long> = emptyList(), val slept: List<Slept> = emptyList()) {
    val ranAlone get() = unread.isNotEmpty() || slept.isNotEmpty()
}

/** What the reader is showing: the open chapters, and the place in the one that is being read. [clock] counts on while the phone sleeps. */
@Stable
class Reader(
    private val library: Library, private val downloads: () -> Downloads, seriesId: Long, private val scope: CoroutineScope, private val keep: CoroutineScope, private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val hasHistory: () -> Boolean = { true },
) {
    var series by mutableStateOf<Series?>(null)
        private set
    var rows by mutableStateOf<List<ChapterRow>>(emptyList())
        private set

    /** One, or more once somebody has gone on from the end of it. */
    var open by mutableStateOf<List<LoadedChapter>>(emptyList())
        private set

    /** The next chapter, opened without a word, so that going on takes no time. */
    var ahead by mutableStateOf<LoadedChapter?>(null)
        private set

    /** Looks after the first pieces of a chapter before it takes the place of the last one. */
    var getReady: (suspend (LoadedChapter, Place) -> Unit)? = null

    /** The one on the screen. */
    var current by mutableStateOf<LoadedChapter?>(null)
        private set
    var trouble by mutableStateOf<Pair<Chapter, OpenTrouble>?>(null)
        private set

    /** Where to go when a chapter opens. Counts up, so that the same place twice is two orders. */
    var order by mutableStateOf(Order(0, null, Place.Start))
        private set

    data class Order(val count: Int, val chapter: LoadedChapter?, val place: Place)

    private var opening: Job? = null

    /** The chapter that someone asked for and that isn't there yet. */
    @Volatile private var askedFor: Long? = null

    /** The one that [prepareNext] is opening right now. */
    private var preparing: Long? = null

    /** Somebody waits for this [chapter], and has asked for it at [since]. */
    class Opening(val chapter: Chapter, val since: Long)

    /** What was asked for, until it is on the screen or can't be opened. With one of somebody's own files that can take a minute. */
    var nowOpening by mutableStateOf<Opening?>(null)
        private set

    /** When somebody asked for the chapter on the screen. */
    var askedAt by mutableLongStateOf(0L)
        private set
    private var last: Saved? = null
    private val watch = Watch(clock)

    /** The downloader has heard of this reader, see [hold]. */
    @Volatile private var isKnown = false
    @Volatile private var isClosed = false

    /** The series whose chapters are in [rows]. */
    private var home = 0L
    private var following: Job? = null

    /** The chapter that was asked for isn't in the library anymore, under no name. */
    var isLost by mutableStateOf(false)
        private set

    private data class Saved(val chapter: Chapter, val page: Page, val place: Place, val part: Double, val hasSeenEnd: Boolean)

    /** Since when the comic and the chapter on the screen are open. */
    private var openSince = 0L
    private var chapterSince = 0L

    /** A look into some chapter isn't reading it. This one was being read before, or has been open for long enough. */
    private var isReading = false

    /** The comic is the one to continue with. */
    private var isContinued = false

    /** Somebody has read in it since it was opened. */
    private var hasBegun = false

    /** Where somebody has landed who jumped or raced there, in screens or pages from the start of the chapter. */
    private class Landing(val way: Double, val at: Long)
    private var landing: Landing? = null
    var wayBack by mutableStateOf<WayBack?>(null)

    /** What the first pages look like of a chapter that isn't whole yet. Only a whole one says it for good. */
    private var guess by mutableStateOf<Shape?>(null)

    val shape: Shape get() = series?.let { it.chosenShape ?: it.shape } ?: guess ?: Shape.STRIP

    init {
        follow(seriesId)
    }

    /** Files can be moved to another folder while they are being read. Then the reader goes along to the series they are in now. */
    private fun follow(id: Long) {
        if (id == home) return
        home = id
        following?.cancel()
        following = scope.launch {
            launch {
                library.series(id).collect {
                    val before = shape
                    if (it != null) series = it
                    // The first pages may have looked like a book, and then it is a strip.
                    if (shape != before) stayHere()
                }
            }
            library.chapters(id).collect { now ->
                val reading = current?.chapter?.id
                val movedTo = if (reading == null || now.any { it.chapter.id == reading }) null else library.chapterNow(reading)?.seriesId
                if (movedTo != null && movedTo != id) follow(movedTo) else rows = now
            }
        }
    }

    /**
     * Opens a chapter where it was left. One that was read to the end starts again, unless the reader only [comesBack]
     * after Android closed the app.
     */
    fun read(chapterId: Long, comesBack: Boolean = false, at: WayBack? = null) {
        // Tapped once more, because it takes a while. Starting over would only make it longer.
        if (opening?.isActive == true && askedFor == chapterId) return
        // The same goes for one that is being opened ahead.
        val early = opening?.takeIf { it.isActive && preparing == chapterId }
        if (early == null) opening?.cancel()
        preparing = null
        askedFor = chapterId
        val since = clock()
        opening = scope.launch {
            val now = library.chapterNow(chapterId)?.let { Opening(it, since) }
            nowOpening = now
            try {
                if (now != null) hold(now.chapter)
                // At once, because whoever waits can still move in this one, and then it would look as if they had only landed at its end.
                if (now != null) save()
                try {
                    early?.join()
                } finally {
                    // Whoever has gone on to another one doesn't need it anymore.
                    early?.cancel()
                }
                bring(chapterId, since, comesBack, at)
            } finally {
                // A file that is being fetched can't be stopped, so one that was given up ends late, and then somebody waits for another one.
                if (nowOpening === now) nowOpening = null
            }
        }
    }

    /** Opens what was asked for at [since], unless that was done ahead, and puts it on the screen. */
    private suspend fun bring(chapterId: Long, since: Long, comesBack: Boolean, at: WayBack?) {
        // It could still go until now. So only this says if it is here.
        val chapter = library.chapterNow(chapterId)
        if (chapter == null) {
            isLost = current == null
            return
        }
        save()
        // It may stand below this one already. Somebody may have removed it after it was opened ahead, and then it has to come once more.
        val prepared = (listOfNotNull(ahead) + open.filter { it !== current }).firstOrNull { it.chapter.id == chapterId }?.takeIf { chapter.state != State.AWAY }
        val loaded = prepared ?: load(chapter) { why ->
            // The same page stays there. A file that is gone fails at once, and nobody would see that Yomu has tried again.
            if (trouble?.first?.id == chapterId) delay(since + ONE_TRY - clock())
            trouble = chapter to why
        }?.also(::soften) ?: return
        try {
            // By its own row, because it may have been moved since someone tapped it.
            val now = library.chapterNow(chapterId) ?: chapter
            val series = library.seriesNow(now.seriesId)
            if (series == null) {
                trouble = chapter to OpenTrouble.GONE
                return
            }
            val progress = library.progress(series, now)
            // All of it may have been read where it has more pages, see [Library.keepPlace]. Then that place isn't in here.
            val isElsewhere = progress?.finished == true && !loaded.isArriving && progress.page >= loaded.count
            val place = at?.place ?: if (progress == null || isElsewhere || progress.finished && progress.part >= 0.999 && !comesBack) Place.Start else Place(progress.page, progress.inPage)
            withTimeoutOrNull(250) { getReady?.invoke(loaded, place) }
            this.series = series
            follow(series.id)
            if (openSince == 0L) openSince = clock()
            // Before anything in here was read there is nothing else to continue with.
            if (!isContinued && library.shelf.first().none { it.series.openedAt > 0 }) goOnWith(series)
            val old = (open + listOfNotNull(ahead)).filter { it !== loaded }
            last = null
            watch.begins()
            // Whoever waits for the page doesn't read yet. Neither does somebody who finds it where it has run to by itself, see [comesBack].
            if (loaded.isArriving && place.page >= loaded.pages.size || comesBack && wayBack?.ranAlone == true) watch.rests()
            landing = null
            ahead = null
            trouble = null
            nowOpening = null
            askedAt = since
            open = listOf(loaded)
            current = loaded
            order = Order(order.count + 1, loaded, place)
            at?.let { keepAwaited(series, loaded, it) }
            old.forEach(::close)
            // It is open by now, and the one after it can already be opened ahead.
            scope.launch { begins(loaded, series, isOpen = chapter.state == State.AWAY) }
        } finally {
            // Another chapter was asked for before this one was there.
            if (loaded !in open && loaded !== ahead) close(loaded)
        }
    }

    /** Before a chapter is opened: Yomu takes nothing away by itself that this reader [needs], or that comes after it. See [Downloads.keepFor]. */
    private suspend fun hold(chapter: Chapter) = withContext(Dispatchers.IO) {
        // Who only has files needs no downloader. But a comic can have some of both.
        if (isKnown || chapter.kind != Kind.DOWNLOAD && library.origin(chapter.seriesId).first() == null) return@withContext
        downloads().keepFor(this@Reader, ::needs)
        isKnown = true
        if (isClosed) downloads().keepNoMoreFor(this@Reader)
    }

    private fun needs(): List<Long> = (open + listOfNotNull(ahead)).map { it.chapter.id } + listOfNotNull(askedFor)

    /** This chapter is on the screen now. The page has to come at once, and everything else waits until somebody reads it. */
    private suspend fun begins(loaded: LoadedChapter, series: Series, isOpen: Boolean) {
        val chapter = loaded.chapter
        chapterSince = clock()
        val isStarted = library.progress(series, chapter)?.let { it.part > 0 && !it.finished } == true
        val isNext = library.chapters(series.id).first().next()?.chapter?.id == chapter.id
        if (chapter.kind == Kind.DOWNLOAD && !isOpen) keep.launch { if (!loaded.closed) downloads().open(chapter, loaded) }
        // Somebody may have gone on to another one meanwhile.
        if (current !== loaded) return
        isReading = isStarted || isNext
        if (isReading) lookAhead(chapter)
    }

    /** The next chapters go before all other downloads, so that they are here in time. */
    private fun lookAhead(chapter: Chapter) {
        keep.launch {
            // Who only has files needs no downloader. But a comic can have some of both.
            if (chapter.kind == Kind.DOWNLOAD || library.origin(chapter.seriesId).first() != null) downloads().reading(chapter.seriesId, chapter.id)
        }
    }

    private suspend fun goOnWith(series: Series) {
        isContinued = true
        library.opened(series.id)
    }

    /** One that was put off until now comes as any other from here on. */
    private suspend fun begin(series: Series, chapter: Chapter) {
        if (library.aim(series.id).first() != Aim.LATER) return
        if (library.origin(series.id).first() == null) return library.aim(series.id, Aim.READING)
        downloads().aim(series.id, Aim.READING)
        // Until now it stood still, and [lookAhead] brought none.
        downloads().reading(series.id, chapter.id)
    }

    private fun close(chapter: LoadedChapter) {
        chapter.close()
        if (chapter.chapter.kind == Kind.DOWNLOAD) downloads().close(chapter.chapter, loaded = chapter)
    }

    /** One that isn't whole yet. It goes before everything else now, and its pages come in while somebody reads the first ones. */
    private suspend fun loadArriving(chapter: Chapter): LoadedChapter {
        val loaded = LoadedChapter(chapter)
        suspend fun look() {
            val (now, notes) = withContext(Dispatchers.IO) {
                val now = library.arriving(chapter)
                now to loaded.newIn(now).associateWith { now.slots[it].measure() }
            }
            loaded.arrived(now, notes)
            // One page alone can be the cover, and says little.
            val all = loaded.pages.map { it.note }
            if (!loaded.isArriving) library.shapeSeen(chapter.seriesId, all, null) else if (all.size >= 3) {
                val before = shape
                guess = shapeOf(all.mapNotNull { it.size }.ifEmpty { return })
                if (shape != before) stayHere()
            }
        }
        try {
            downloads().open(chapter, loaded)
            look()
        } catch (e: Exception) {
            // Somebody went on to something else before it was open. The downloader has heard of it all the same.
            close(loaded)
            throw e
        }
        scope.launch { downloads().progress(chapter).takeWhile { !loaded.closed && loaded.isArriving }.collect { if (it != null) look() } }
        return loaded
    }

    /** Null if it can't be opened, and [onTrouble] hears why. */
    private suspend fun load(chapter: Chapter, onTrouble: suspend (OpenTrouble) -> Unit): LoadedChapter? {
        if (chapter.kind == Kind.DOWNLOAD && chapter.state == State.AWAY) return try {
            loadArriving(chapter)
        } catch (_: IOException) {
            onTrouble(OpenTrouble.NOT_NOW)
            null
        }
        var opened: OpenChapter? = null
        val why = try {
            return withContext(Dispatchers.IO) {
                val now = library.openWhole(chapter).also { opened = it }
                val known = PageNotes.read(chapter.notes).takeIf { chapter.state == State.READY || chapter.state == State.FLAWED }
                val pages = now.slots.size + if (now.cut) 1 else 0
                val notes = known?.takeIf { it.size == pages } ?: now.measure()
                library.shapeSeen(chapter.seriesId, notes, now.info)
                LoadedChapter(chapter, now, notes)
            }
        } catch (e: OpenException) {
            e.trouble
        } catch (e: CancellationException) {
            opened?.close()
            throw e
        } catch (_: Exception) {
            opened?.close()
            OpenTrouble.NOT_NOW
        }
        library.lookAt(chapter.id)
        onTrouble(why)
        return null
    }

    fun rowOf(chapter: LoadedChapter): Int = rows.indexOfFirst { it.chapter.id == chapter.chapter.id }

    fun next(after: LoadedChapter? = current): ChapterRow? = beside(after, 1)
    fun previous(): ChapterRow? = beside(current, -1)

    private fun beside(chapter: LoadedChapter?, step: Int): ChapterRow? {
        val at = chapter?.let(::rowOf) ?: return null
        return if (at < 0) null else rows.getOrNull(at + step)
    }

    /** A chapter that couldn't be opened ahead isn't tried again and again. The panel at the end says what is wrong with it. */
    private var notAhead: Long? = null

    /** Opens the next chapter quietly, if it is on the phone. */
    fun prepareNext() {
        val after = open.lastOrNull() ?: return
        val next = next(after)?.chapter ?: return
        // The panel at the end of this one says how far the next one is, if it is still on its way.
        if (ahead != null || opening?.isActive == true || after.isArriving || next.id == notAhead || next.state == State.GONE || next.state == State.BROKEN || next.state == State.AWAY) return
        askedFor = null
        preparing = next.id
        opening = scope.launch {
            val loaded = load(next) { notAhead = next.id } ?: return@launch
            // Somebody may have gone on to another one while this one was opened.
            if (open.lastOrNull() === after) ahead = loaded.also(::soften) else close(loaded)
        }
    }

    /** Looks for its small copy. For a chapter that has only just come, that is made a moment later. */
    private fun soften(chapter: LoadedChapter) = scope.launch {
        library.copies.made.takeWhile { !chapter.closed && chapter.soft == null }.collect {
            val state = library.chapterNow(chapter.chapter.id)?.state
            if (state == State.READY || state == State.FLAWED) chapter.soft = withContext(Dispatchers.IO) { library.copies.read(chapter.chapter.id, SOFT) }
        }
    }

    /** Puts the chapter that is [ahead] below the open one. Null if there is none, or if somebody has removed it since. Then [read] gets it once more. */
    fun goOn(): LoadedChapter? {
        // Somebody waits for it already, and [read] puts it on the screen.
        if (opening?.isActive == true && askedFor == ahead?.chapter?.id) return null
        val next = ahead?.takeIf { one -> rows.none { it.chapter.id == one.chapter.id && it.chapter.state == State.AWAY } } ?: return null
        ahead = null
        open = open + next
        return next
    }

    /** Somebody goes on from the end into the next one. Then they have read this one, however they came there. */
    fun leavesFromEnd() {
        landing = null
    }

    /** The chapters before this one are read, and nobody needs their files anymore. */
    fun dropBefore(chapter: LoadedChapter) {
        val read = open.takeWhile { it !== chapter }
        if (read.isEmpty() || read.size == open.size) return
        open = open.drop(read.size)
        read.forEach(::close)
    }

    /**
     * Called again and again while reading. Written down when it matters, see [save]. [way] is how many screens or pages there are from the
     * start of the chapter to here.
     */
    fun isAt(chapter: LoadedChapter, place: Place, part: Double, hasSeenEnd: Boolean, way: Double) {
        library.copies.moves()
        // A last word from the one before.
        if (chapter !in open) return
        // Whoever was carried here isn't reading before they go on.
        if (wayBack?.ranAlone != true) watch.moves()
        if (current !== chapter) {
            // Without a panel between them, this is how somebody goes on.
            if (open.indexOf(chapter) > open.indexOf(current)) leavesFromEnd()
            save()
            last = null
            watch.begins()
            landing = null
            current = chapter
            val series = series
            if (series != null) scope.launch { begins(chapter, series, isOpen = false) }
        }
        // Whoever has a way back that was kept from before the app was closed has landed here just now.
        if (landing == null && wayBack != null) landing = Landing(way, clock())
        if (landing?.let { abs(way - it.way) >= READ_AFTER } == true) {
            landing = null
            wayBack = null
        }
        // Nobody read anything if there is nothing to see. The place from before stays, for when the file is whole again.
        if (chapter.pages.none { it.note.size != null }) return
        val page = chapter.pages.getOrNull(place.page) ?: return
        // Nobody has read to the end of something that isn't all here.
        last = Saved(chapter.chapter, page, place, part * chapter.here, hasSeenEnd && !chapter.isArriving)
    }

    /** Somebody jumped or raced to another place, [way] screens or pages into the chapter. [from] is where they were, and the first of several such places counts. */
    fun landed(way: Double, from: WayBack? = null) {
        landing = Landing(way, clock())
        if (wayBack == null) wayBack = from
    }

    /** What went by since somebody last touched the phone: the chapters that came to their end, and the time that is in the history. */
    private class Alone {
        val ended = LinkedHashSet<Long>()
        val slept = ArrayList<Slept>()
    }

    /** Null if the strip doesn't move by itself. */
    private var alone: Alone? = null

    /** From now on nobody may be looking. Somebody was until now. */
    fun runsAlone(yes: Boolean) {
        if (yes) save()
        alone = if (yes) Alone() else null
    }

    /** It ran for a long time without anybody, up to here. */
    fun ranAlone(way: Double, from: WayBack?) {
        landing = Landing(way, clock())
        // While it moves nobody asks whether its last chapter is more than a look. If it isn't, that was nobody's time.
        save()
        watch.begins()
        watch.rests()
        wayBack = from?.run { WayBack(chapter, place, part, words, alone?.ended.orEmpty().toList(), alone?.slept.orEmpty().toList()) }
    }

    /** Writes down how long somebody has read in the chapter on the screen, unless it is only a look. */
    private fun sits() {
        val (series, chapter) = (series ?: return) to (current?.chapter ?: return)
        if (!isReading) return
        val time = watch.take()
        if (time == 0L || !hasHistory()) return
        val day = library.today()
        alone?.slept?.add(Slept(day, chapter.id, time))
        keep.launch { library.sat(series, chapter, time, day) }
    }

    /** To the place from before a jump, as if it hadn't been. */
    fun goBack() {
        val to = wayBack ?: return
        val series = series ?: return
        wayBack = null
        landing = null
        last = null
        if (to.ranAlone) watch.begins()
        scope.launch {
            if (to.ranAlone) library.wasNotRead(series, to.unread.mapNotNull { library.chapterNow(it) }, to.slept)
            val chapter = open.firstOrNull { it.chapter.id == to.chapter }
            if (chapter == null) return@launch read(to.chapter, at = to)
            order = Order(order.count + 1, chapter, to.place)
            keepAwaited(series, chapter, to)
        }
    }

    /** Nobody sees a page before it is here, so nothing would write down that somebody is back there, and the place from after the jump would stay. */
    private fun keepAwaited(series: Series, chapter: LoadedChapter, at: WayBack) {
        if (!chapter.isArriving || at.place.page < chapter.pages.size) return
        keep.launch { library.keepPlace(series, chapter.chapter, at.place.page, at.place.inPage, at.part.toDouble(), finished = false, chapter.notes()) }
    }

    /** Writes down the place. It goes on even when the reader is closed right after it. */
    fun save(withScene: Boolean = false) {
        val now = last ?: return
        val series = series ?: return
        val time = clock()
        if (!isReading) {
            if (time - chapterSince < minOf(LOOKING, now.page.chapter.pages.size * LOOKING_AT_ONE)) return
            isReading = true
            lookAhead(now.chapter)
        }
        val finished = now.hasSeenEnd && landing.let { it == null || time - it.at >= LOOKING }
        if (finished && rows.none { it.chapter.id == now.chapter.id && it.isRead }) alone?.ended?.add(now.chapter.id)
        sits()
        val begins = !hasBegun && (finished || time - openSince >= LOOKING)
        if (begins) {
            hasBegun = true
            keep.launch { begin(series, now.chapter) }
        }
        keep.launch {
            if (begins && !isContinued) goOnWith(series)
            library.keepPlace(series, now.chapter, now.place.page, now.place.inPage, now.part, finished, now.page.chapter.notes())
            // One of somebody's own files counts as well, if the other chapters of its comic come from a source.
            if (finished && (now.chapter.download != null || library.origin(series.id).first() != null)) downloads().run {
                readOn(series.id)
                makeRoom()
            }
            if (withScene) withContext(Dispatchers.IO + NonCancellable) {
                now.page.file?.takeIf { now.page.note.size != null }?.let { library.savePlace(series.id, it, Spot(now.chapter.id, now.place.page, now.place.inPage)) }
            }
        }
    }

    /** Somebody has left the app, or the screen is off. */
    fun leaves() {
        watch.leaves()
        save(withScene = true)
    }

    /** Somebody looks at it again. Whoever still waits for the page isn't reading yet, nor is somebody who was carried away in their sleep. */
    fun comesBack() {
        watch.comesBack()
        if (last == null || wayBack?.ranAlone == true) watch.rests()
    }

    fun tryAgain(page: Page, pictures: Pictures) {
        val file = page.file ?: return getAgain(page)
        scope.launch {
            val note = withContext(Dispatchers.IO) { file.check(::canShow) }
            pictures.tryAgain(page)
            page.note = note
        }
    }

    /** Asks the source once more for a page it no longer had, and opens the chapter again if it comes. */
    private fun getAgain(page: Page) {
        val chapter = page.chapter.chapter
        val key = chapter.download ?: return
        fun row() = rows.firstOrNull { it.chapter.id == chapter.id }?.chapter
        val before = row()?.notes ?: return
        scope.launch {
            // If the phone is full, [keep] says so. This scope would close the app.
            val asked = keep.launch {
                downloads().repair(chapter)
                downloads().retry(listOf(key))
            }
            asked.join()
            if (asked.isCancelled) return@launch
            // Every page was looked at again, and something about them is different now.
            snapshotFlow { row() }.first { it != null && it.state != State.NEW && it.state != State.AWAY && it.notes != before }
            if (current === page.chapter) read(chapter.id, comesBack = true)
        }
    }

    fun choose(shape: Shape) = keepSetting { library.chooseShape(home, shape) }
    fun choose(rightToLeft: Boolean) = keepSetting { library.chooseDirection(home, rightToLeft) }

    /** Somebody doesn't want to wait for the page they were on. */
    fun startOver() {
        order = Order(order.count + 1, current ?: return, Place.Start)
    }

    /** From strip to pages and back, at the same place. A book says itself at which [page], because the place of two side by side is the first of them, and what comes after the last one has none. */
    fun stayHere(page: Int? = null) {
        val place = if (page == null) (last ?: return).place else Place(page, 0.0)
        order = Order(order.count + 1, current ?: return, place)
    }

    private fun keepSetting(block: suspend () -> Unit) {
        keep.launch { block() }
    }

    fun close() {
        save(withScene = true)
        val old = open + listOfNotNull(ahead)
        keep.launch(Dispatchers.IO) {
            // The picture of the place is still being read from it.
            kotlinx.coroutines.delay(1500)
            old.forEach(::close)
            isClosed = true
            if (isKnown) downloads().keepNoMoreFor(this@Reader)
        }
    }

    private companion object {
        /** So long somebody only looks, and after that they read. */
        const val LOOKING = 20_000L

        /** The same for a chapter of only a few pages, for each of them. */
        const val LOOKING_AT_ONE = 2_000L

        /** So long a second try to open a chapter lasts at least. */
        const val ONE_TRY = 600L

        /** So many screens or pages after a jump, somebody has begun to read there. */
        const val READ_AFTER = 3

        /** As much memory as a small copy may take. That is a strip of 200 screens. */
        const val SOFT = 4L shl 20
    }
}
