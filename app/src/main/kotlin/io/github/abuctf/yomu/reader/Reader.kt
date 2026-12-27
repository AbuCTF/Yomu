package io.github.abuctf.yomu.reader

import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import io.github.abuctf.yomu.downloads.needsYou
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import yomu.comic.Place
import yomu.comic.Shape
import yomu.comic.shapeOf
import yomu.engine.Status
import yomu.engine.Why

/**
 * Where somebody was before they jumped or were carried away: how far into the chapter, and in words. [unread] are chapters that ran through since then without anybody looking,
 * and in the history they have [slept] for so long. With [reads] they had read there, and not only looked. If it [ranAlone], they may still not be looking.
 */
data class WayBack(
    val chapter: Long, val place: Place, val part: Float, val words: String, val unread: List<Long> = emptyList(), val slept: List<Slept> = emptyList(), val reads: Boolean = false, val ranAlone: Boolean = false,
)

/** What went by since a finger came down, or since nobody touches the phone: the chapters that came to their end, those whose place was written down, and the time that is in the history. */
internal class Past {
    val ended = LinkedHashSet<Long>()
    val written = HashSet<Long>()
    val slept = ArrayList<Slept>()
}

/** It comes by itself, and nobody has to do anything for that or wait for another day. */
private val Status.isSoonHere get() = (state == yomu.engine.State.WANTED || state == yomu.engine.State.READY) && (why.let { it == null || it !in NOT_SOON && !it.needsYou })

private val NOT_SOON = setOf(Why.PAUSED, Why.NEEDS_WIFI, Why.DISK_FULL, Why.DAILY_LIMIT)

/** There are pages of it to read. A chapter that comes as one file has none before it is whole. */
internal val Status.isWorthALook get() = (state == yomu.engine.State.WANTED || state == yomu.engine.State.READY) && done > 0 && !inMegabytes

/** What the reader is showing: the open chapters, and the place in the one that is being read. [clock] counts on while the phone sleeps. */
@Stable
class Reader(
    private val library: Library, private val downloads: () -> Downloads, seriesId: Long, private val scope: CoroutineScope, private val keep: CoroutineScope, private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val hasHistory: () -> Boolean = { true },
    private val keepsOpened: () -> Boolean = { true },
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

    /** The one that [prepareNext] or [prepareBefore] is opening right now, and whether that is the one above. */
    @Volatile private var preparing: Long? = null
    private var isAbove = false

    /** Goes up whenever something was opened, or couldn't be. Whoever had to wait for that asks again. */
    var opened by mutableIntStateOf(0)
        private set

    /** One after the other. */
    private fun opens(block: suspend CoroutineScope.() -> Unit) {
        val job = scope.launch(block = block)
        opening = job
        job.invokeOnCompletion {
            if (opening === job) preparing = null
            opened++
        }
    }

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

    /** How many screens or pages there are from the start of the chapter to where somebody is. */
    private var way = 0.0

    /** Somebody has jumped or raced to where they are, [at] this time, and has [moved] so far since then. */
    private class Landing(var at: Long, var moved: Double = 0.0)
    private var landing: Landing? = null
    var wayBack by mutableStateOf<WayBack?>(null)
        private set

    /** How far somebody has gone on since the way back leads away from where they are, also through several chapters. */
    private var gone = 0.0

    /** The way back is from before the app was closed. */
    private var isOld = false

    /** What a finger has begun [from], what went by since then, and what was known of the chapters [before]. */
    class Stroke internal constructor(internal val from: WayBack?, internal val past: Past, internal val before: List<ChapterRow>)

    /** What was known of the chapters when the way back began, and those whose place has been overwritten since then by where somebody was only carried to. */
    private var before = emptyList<ChapterRow>()
    private val written = HashSet<Long>()

    /** Somebody has opened this chapter at its own place, and reads on from there. */
    private var chosen: Long? = null

    /** Somebody has gone on from the end of this chapter, but had only landed there. */
    private var skipped: Long? = null

    /** Whether the pages still move after a stroke. It can turn out to be a race, and then nobody has read what it went past. */
    var glides: () -> Boolean = { false }

    /**
     * Somebody looks at what is above the chapter that they read, [from], since [at]. What was known of them there stays as it is until they are back. Nothing is written down
     * of where they look. Once they have [moved] far enough or stayed for long enough, they read there.
     */
    private class Look(
        val from: LoadedChapter, val last: Saved?, var isReading: Boolean, val chapterSince: Long, val landing: Landing?, val watched: Long, var at: Long, var moved: Double = 0.0,
    )
    private var look by mutableStateOf<Look?>(null)

    /** The chapter where the way back leads, as long as the pages are still somewhere else. What they say about that place means nothing any more. */
    private var heads: LoadedChapter? = null

    /** When Yomu left the screen. Nobody reads or looks until it is back. */
    private var awaySince: Long? = null

    /** Pages are counted in another way than screens are, or their size has changed. The next [way] is where they are already, and not how far they have moved. */
    private var countsAnew = false

    /** What the clock says, or said when Yomu left the screen. */
    private fun time(): Long = awaySince ?: clock()

    /** What the first pages look like of a chapter that isn't whole yet. Only a whole one says it for good. */
    private var guess by mutableStateOf<Shape?>(null)

    private val knownShape: Shape? get() = series?.let { it.chosenShape ?: it.shape } ?: guess
    val shape: Shape get() = knownShape ?: Shape.STRIP

    /**
     * The chapters that couldn't be opened ahead, as they were then. None is tried again before something about it has changed, see [hears]. The panel at the end says what is wrong
     * with the next one.
     */
    private val failed = ConcurrentHashMap<Long, Chapter>()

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
                if (movedTo != null && movedTo != id) follow(movedTo) else {
                    hears(now)
                    rows = now
                }
            }
        }
    }

    /** What the library says of the chapters that are open, and of those that couldn't be opened. */
    private fun hears(now: List<ChapterRow>) {
        for (one in open + listOfNotNull(ahead)) if (now.any { it.chapter.id == one.chapter.id && it.chapter.state != State.AWAY }) one.wasHere = true
        failed.entries.removeAll { (id, was) ->
            val row = now.firstOrNull { it.chapter.id == id }?.chapter
            // It is always looked at once more after it couldn't be opened, so that alone means nothing.
            row == null || row.place != was.place || row.bytes != was.bytes || row.state != was.state && row.state != State.NEW
        }
    }

    /** Its files have gone since it was opened. One that was still on its way then is gone once nobody brings the rest any more. */
    fun isRemoved(one: LoadedChapter): Boolean = isRemoved(one, rows.firstOrNull { it.chapter.id == one.chapter.id }?.chapter)

    private fun isRemoved(one: LoadedChapter, now: Chapter?) = now?.state == State.AWAY && (one.wasHere || one.isStopped)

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
        isAbove = false
        askedFor = chapterId
        val since = clock()
        opens {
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
        // It may stand above or below this one already. Somebody may have removed it after it was opened ahead, and then it has to come once more.
        val prepared = (listOfNotNull(ahead) + open.filter { it !== current }).firstOrNull { it.chapter.id == chapterId }?.takeIf { !isRemoved(it, chapter) }
        val loaded = prepared ?: load(chapter, at) { why ->
            // The same page stays there. A file that is gone fails at once, and nobody would see that Yomu has tried again.
            if (trouble?.first?.id == chapterId) delay(since + ONE_TRY - clock())
            trouble = chapter to why
        }?.also(::soften) ?: return
        failed -= chapterId
        // Where they are in it, if it is on the screen and only opened anew. That may not have been written down, because they have only looked at it so far.
        val here = last?.takeIf { comesBack && it.chapter.id == chapterId }?.place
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
            val from = if (comesBack || at != null) null else leavesFrom()?.takeIf { it.chapter != chapterId }
            val place = at?.place ?: here ?: if (progress == null || isElsewhere || progress.finished && progress.part >= 0.999 && !comesBack) Place.Start else Place(progress.page, progress.inPage)
            // Whoever comes to that place by themselves is back as well.
            val back = at ?: wayBack?.takeIf { it.chapter == chapterId && it.place.page == place.page && abs(it.place.inPage - place.inPage) <= 0.01 }
            withTimeoutOrNull(250) { getReady?.invoke(loaded, place) }
            if (at == null && back != null) undo(series, back)
            this.series = series
            follow(series.id)
            if (openSince == 0L) openSince = clock()
            // Before anything in here was read there is nothing else to continue with.
            if (!isContinued && library.shelf.first().none { it.series.openedAt > 0 }) goOnWith(series)
            val old = (open + listOfNotNull(ahead)).filter { it !== loaded }
            last = null
            watch.begins()
            // Whoever waits for the page doesn't read yet. Neither does somebody who finds it where it has run to by itself, see [comesBack].
            if (loaded.isComing(place.page) || comesBack && wayBack?.ranAlone == true) watch.rests()
            landing = null
            look = null
            heads = null
            way = 0.0
            // It may open far into the chapter, and nobody has gone that far.
            countsAnew = true
            chosen = chapterId
            skipped = null
            // Whoever reads on from the end goes on counting.
            if (from != null) gone = 0.0
            // The first of several jumps counts.
            if (back != null) wayBack = null else if (wayBack == null && from != null) leadsBack(from)
            ahead = null
            trouble = null
            nowOpening = null
            askedAt = since
            open = listOf(loaded)
            current = loaded
            // What was known is about the chapter before, and it takes a moment to find out about this one.
            isReading = false
            chapterSince = clock()
            order = Order(order.count + 1, loaded, place)
            old.forEach(::close)
            // It is open by now, and the one after it can already be opened ahead.
            scope.launch { begins(loaded, series, isOpen = prepared == null && chapter.state == State.AWAY, back) }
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

    private fun needs(): List<Long> = (open + listOfNotNull(ahead)).map { it.chapter.id } + listOfNotNull(askedFor, preparing)

    /** This chapter is on the screen now, for whoever comes back also the place [at] which they were. The page has to come at once, and everything else waits until somebody reads it. */
    private suspend fun begins(loaded: LoadedChapter, series: Series, isOpen: Boolean, at: WayBack? = null) {
        val chapter = loaded.chapter
        chapterSince = clock()
        val isStarted = library.progress(series, chapter)?.let { it.part > 0 && !it.finished } == true
        val isNext = library.chapters(series.id).first().next()?.chapter?.id == chapter.id
        if (!isOpen) ask(loaded)
        // Somebody may have gone on to another one meanwhile, or look at the one above.
        val looks = look
        val reads = isStarted || isNext || at != null && (at.reads || chapter.id in at.unread)
        at?.let { keepBack(series, loaded, it, reads) }
        if (looks?.from === loaded) looks.isReading = reads else if (looks == null && current === loaded) isReading = reads else return
        if (reads) lookAhead(chapter)
    }

    /** Whatever is missing of a chapter comes first now, because somebody is in it, or has asked for the rest. */
    fun ask(loaded: LoadedChapter) {
        if (loaded.chapter.kind == Kind.DOWNLOAD) keep.launch { if (!loaded.closed) downloads().open(loaded.chapter, loaded, loaded.wanted) }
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

    /**
     * One that isn't whole yet. Its pages come in while somebody reads the first ones, or those around the place that they come back [at]. If somebody [isAsked] for it, it goes before
     * everything else now, and otherwise this only watches.
     */
    private suspend fun loadArriving(chapter: Chapter, at: WayBack?, isAsked: Boolean): LoadedChapter {
        val loaded = LoadedChapter(chapter)
        // One that only comes after another begins at its beginning.
        if (isAsked) loaded.wanted = at?.place?.page ?: library.seriesNow(chapter.seriesId)?.let { library.progress(it, chapter) }?.takeIf { !it.finished }?.page ?: 0
        suspend fun look() {
            val (now, notes) = withContext(Dispatchers.IO) {
                val now = library.arriving(chapter, loaded.wanted, loaded.pages.size)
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
            // Whoever keeps none of what they read goes on like that.
            val before = current?.chapter?.id
            downloads().run {
                if (!isAskedFor(chapter) || chapter.id in passing.value) onlyOpened += chapter.id
                loaded.isOnlyOpened = chapter.id in onlyOpened
                // What comes by itself also stays.
                if ((!keepsOpened() || before != null && before in passing.value) && library.origin(chapter.seriesId).first()?.comesByItself(library.aim(chapter.seriesId).first()) == false) letPass(chapter.id)
            }
            if (isAsked) downloads().open(chapter, loaded, loaded.wanted)
            look()
        } catch (e: Exception) {
            // Somebody went on to something else before it was open. The downloader has heard of it all the same.
            close(loaded)
            throw e
        }
        // The page that somebody goes to can be here already, behind others that aren't.
        scope.launch { combine(downloads().progress(chapter), snapshotFlow { loaded.wanted }) { status, _ -> status }.takeWhile { !loaded.closed && loaded.isArriving }.collect {
            loaded.isStopped = it == null
            loaded.isHeldUp = it != null && !it.active && it.why != null
            if (it != null) look()
        } }
        scope.launch {
            while (!loaded.closed && loaded.isArriving) {
                delay(PART_EVERY)
                showPart(loaded)
            }
        }
        return loaded
    }

    /** On a slow line a tall page can be read from its top long before all of it is here. Only for the page that somebody waits for, and the one after theirs. */
    private suspend fun showPart(loaded: LoadedChapter) {
        val at = last?.takeIf { it.page.chapter === loaded }?.page?.index ?: loaded.wanted
        val next = (listOf(loaded.wanted) + (at..at + 1)).firstOrNull { loaded.isComing(it) || loaded.pages.getOrNull(it)?.isPart == true } ?: return
        val begun = downloads().begun(loaded.chapter, next) ?: return
        val before = (loaded.pages.getOrNull(next)?.file as? PartOfPage)?.count ?: 0
        val count = begun.count
        if (count - before < maxOf(LEAST_PART.toLong(), begun.size / 16)) return
        // Whoever comes back to the middle of a page would see nothing but its empty end. They are told that it comes until it has come that far.
        val here = if (begun.size > 0) count / begun.size.toDouble() else 0.0
        if (last == null && order.chapter === loaded && order.place.page == next && here < order.place.inPage) return
        val part = withContext(Dispatchers.IO) { PartOfPage(begun.all()).takeIf { it.count > before } } ?: return
        val size = part.size ?: return
        // In a book a page is there as a whole or not at all.
        if (knownShape == Shape.STRIP || knownShape == null && size.height > size.width * TALL) loaded.begun(next, size, part)
    }

    /** Somebody has gone to this page. If it isn't here yet, it comes next. */
    fun want(chapter: LoadedChapter, page: Int) {
        if (page == chapter.wanted || !chapter.isComing(page) && chapter.pages.getOrNull(page)?.isPart != true) return
        chapter.wanted = page
        downloads().want(chapter.chapter, page)
    }

    /** Null if it can't be opened, and [onTrouble] hears why. Whoever comes back to a place comes back [at] it. */
    private suspend fun load(chapter: Chapter, at: WayBack? = null, isAsked: Boolean = true, onTrouble: suspend (OpenTrouble) -> Unit): LoadedChapter? {
        if (chapter.kind == Kind.DOWNLOAD && chapter.state == State.AWAY) return try {
            loadArriving(chapter, at, isAsked)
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
                LoadedChapter(chapter, now, notes).also { if (chapter.kind == Kind.DOWNLOAD) it.isOnlyOpened = downloads().run { chapter.id in onlyOpened || chapter.id in passing.value } }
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

    /** Whether a chapter can be opened without a word. With [mayArrive] one that is on its way counts too, once there is something of it to read. */
    private fun mayOpen(chapter: Chapter, mayArrive: Boolean = false): Boolean = !failed.containsKey(chapter.id) && when (chapter.state) {
        State.GONE, State.BROKEN -> false
        State.AWAY -> mayArrive && chapter.kind == Kind.DOWNLOAD && downloads().status.value[chapter.download]?.isWorthALook == true
        // Somebody has just removed it, and can still take that back.
        State.NEW, State.READY, State.FLAWED -> chapter.kind != Kind.DOWNLOAD || chapter.id !in downloads().leaving.value
    }

    /**
     * Whether a strip that moves by itself can go on from the end of [chapter]: true once there is something to read of the next one, and null as long as that is only a
     * matter of time. False if there is none, if it can't be opened, or if nobody has asked for it.
     */
    fun comesAfter(chapter: LoadedChapter): Boolean? {
        if (chapter.isArriving) return null
        if (open.indexOf(chapter) in 0..<open.lastIndex) return true
        val next = next(chapter)?.chapter ?: return false
        if (ahead?.let { it.chapter.id == next.id && (!it.isArriving || it.pages.isNotEmpty()) && !isRemoved(it) } == true) return true
        if (failed.containsKey(next.id)) return false
        return when (next.state) {
            State.GONE, State.BROKEN -> false
            State.AWAY -> if (next.kind == Kind.DOWNLOAD && downloads().status.value[next.download]?.isSoonHere == true) null else false
            State.NEW, State.READY, State.FLAWED -> if (next.kind == Kind.DOWNLOAD && next.id in downloads().leaving.value) false else null
        }
    }

    /** Opens the next chapter quietly, if it is on the phone, or with [mayArrive] on its way. */
    fun prepareNext(mayArrive: Boolean = false) {
        val after = open.lastOrNull() ?: return
        ahead?.let {
            if (!isRemoved(it)) return
            ahead = null
            close(it)
        }
        val next = next(after)?.chapter ?: return
        // The panel at the end of this one says how far the next one is, if it is still on its way.
        if (after.isArriving || !mayOpen(next, mayArrive)) return
        if (opening?.isActive == true) {
            // Whoever reads on comes to this one first.
            if (!isAbove) return
            opening?.cancel()
        }
        askedFor = null
        preparing = next.id
        isAbove = false
        opens {
            val loaded = load(next, isAsked = false) { failed[next.id] = next } ?: return@opens
            // Somebody may have gone on to another one while this one was opened.
            if (open.lastOrNull() === after && ahead == null) ahead = loaded.also(::soften) else close(loaded)
        }
    }

    /**
     * Opens the chapter before the first open one quietly and puts it above that, if all of it is on the phone. A storage app may have to fetch the whole file first, so with
     * one of those that only happens once somebody [goesUp].
     */
    fun prepareBefore(goesUp: Boolean = false) {
        val first = open.firstOrNull() ?: return
        val before = beside(first, -1)?.chapter ?: return
        if (opening?.isActive == true || !mayOpen(before) || !goesUp && !library.files.isNear(before)) return
        askedFor = null
        preparing = before.id
        isAbove = true
        opens {
            val loaded = load(before, isAsked = false) { failed[before.id] = before } ?: return@opens
            try {
                // It could still go until now, and somebody may have gone on to another one.
                val now = library.chapterNow(before.id)
                if (open.firstOrNull() !== first || now == null || !mayOpen(now)) return@opens
                soften(loaded)
                open = listOf(loaded) + open
            } finally {
                if (loaded !in open) close(loaded)
            }
        }
    }

    /** Looks for its small copy. For a chapter that has only just come, that is made a moment later. */
    private fun soften(chapter: LoadedChapter) {
        chapter.softens?.cancel()
        chapter.softens = scope.launch {
            library.copies.made.takeWhile { !chapter.closed && chapter.soft == null }.collect {
                val state = library.chapterNow(chapter.chapter.id)?.state
                if (state == State.READY || state == State.FLAWED) chapter.soft = withContext(Dispatchers.IO) { library.copies.read(chapter.chapter.id, SOFT) }
            }
        }
    }

    /** Puts the chapter that is [ahead] below the open one. Null if there is none, if there is nothing to read in it yet, or if somebody has removed it since. Then [read] gets it once more. */
    fun goOn(): LoadedChapter? {
        // Somebody waits for it already, and [read] puts it on the screen.
        if (opening?.isActive == true && askedFor == ahead?.chapter?.id) return null
        val next = ahead?.takeIf { (!it.isArriving || it.pages.isNotEmpty()) && !isRemoved(it) } ?: return null
        ahead = null
        open = open + next
        return next
    }

    /** Somebody goes on from the end into the next one, and has [turned] so many pages for that. Then they have read this one, however they came there. */
    fun leavesFromEnd(turned: Int = 0) {
        if (landing != null) skipped = last?.chapter?.id
        landing = null
        gone += turned
    }

    /** The chapters before this one are read, and nobody needs their files anymore. */
    fun dropBefore(chapter: LoadedChapter) = keep(open.dropWhile { it !== chapter })

    /** Only [some] of the open chapters stay, which follow each other, and the files of all others are closed. With [isNear] the one after them is kept as the one [ahead]. */
    fun keep(some: List<LoadedChapter>, isNear: Boolean = false) {
        val last = open.indexOf(some.lastOrNull() ?: return)
        if (last < 0 || some.size == open.size) return
        val next = if (last == open.lastIndex) ahead else open[last + 1].takeIf { isNear && !isRemoved(it) }
        val gone = (open + listOfNotNull(ahead)).filter { it !in some && it !== next }
        ahead = next
        open = some.toList()
        for (one in gone) {
            close(one)
            one.soft = null
        }
    }

    /**
     * Called again and again while reading. Written down when it matters, see [save]. [way] is how many screens or pages there are from the
     * start of the chapter to here.
     */
    fun isAt(chapter: LoadedChapter, place: Place, part: Double, hasSeenEnd: Boolean, way: Double) {
        library.copies.moves()
        // A last word from the one before.
        if (chapter !in open) return
        if (heads.let { it != null && it !== chapter && it in open }) return
        heads = null
        // Whoever was carried here isn't reading before they go on.
        if (wayBack?.ranAlone != true) watch.moves()
        if (current !== chapter) comesInto(chapter) else if (!countsAnew) {
            gone += way - this.way
            landing?.run { moved += way - this@Reader.way }
            look?.run { moved += way - this@Reader.way }
        }
        countsAnew = false
        this.way = way
        if (look?.isOver() == true) readsHere()
        if (isOld) landing = Landing(clock())
        isOld = false
        if (!glides()) {
            if (landing?.let { abs(it.moved) >= READ_AFTER } == true) landing = null
            if (abs(gone) >= READ_AFTER) wayBack = null
        }
        // Nobody read anything if there is nothing to see. The place from before stays, for when the file is whole again.
        if (chapter.pages.none { it.note.size != null }) return
        val page = chapter.pages.getOrNull(place.page) ?: return
        // Nobody has read to the end of something that isn't all here.
        last = Saved(chapter.chapter, page, place, part * chapter.here, hasSeenEnd && !chapter.isArriving)
    }

    /** Somebody has scrolled from one of the open chapters into another one. */
    private fun comesInto(chapter: LoadedChapter) {
        val series = series
        if (look?.isOver() == true) readsHere()
        val looks = look
        val from = looks?.from ?: current
        // The one that they read is closed by the time they are far above it.
        val goesUp = if (from in open) open.indexOf(chapter) < open.indexOf(from) else from != null && rowOf(chapter) < rowOf(from)
        if (goesUp) {
            // Looking up is not reading. The place they leave is written down, and stays the one to go on with, also if it is the very beginning.
            if (looks == null) {
                last = last?.run { copy(part = part.coerceAtLeast(JUST_BEGUN)) }
                save()
                look = current?.let { Look(it, last, isReading, chapterSince, landing, watch.waiting, clock()) }
            }
            last = null
            watch.begins()
            landing = null
            current = chapter
            ask(chapter)
            return
        }
        if (looks != null) {
            // Back where they were, as if they hadn't looked.
            look = null
            watch.begins(looks.watched)
            isReading = looks.isReading
            chapterSince = looks.chapterSince
            landing = looks.landing
            last = looks.last
            current = looks.from
            if (chapter.chapter.id == looks.from.chapter.id) {
                if (chapter !== looks.from) ask(chapter)
                current = chapter
                return
            }
        }
        // Without a panel between them, this is how somebody goes on.
        if (open.indexOf(chapter) > open.indexOf(current)) leavesFromEnd()
        save()
        chosen = null
        last = null
        watch.begins()
        landing = null
        current = chapter
        if (series != null) scope.launch { begins(chapter, series, isOpen = false) }
    }

    private fun Look.isOver() = abs(moved) >= READ_AFTER && !glides() || time() - at >= LOOKING

    /** They don't only look any more. */
    private fun readsHere() {
        look = null
        isReading = true
        current?.let { lookAhead(it.chapter) }
    }

    /** The chapter that somebody reads, also while they only look at one above it. It asks the clock, so that has to be asked for again. */
    fun readIn(): LoadedChapter? = look?.takeIf { !it.isOver() }?.from ?: current

    /** Somebody has left the app, or the screen is off. */
    fun leaves() {
        watch.leaves()
        save(withScene = true)
        awaySince = clock()
    }

    /**
     * Somebody looks at it again. Whoever still waits for the page isn't reading yet, nor is somebody who was carried away in their sleep. And whoever only looked somewhere has done
     * so for no longer than before.
     */
    fun comesBack() {
        watch.comesBack()
        if (last == null || wayBack?.ranAlone == true) watch.rests()
        val away = clock() - (awaySince ?: return)
        awaySince = null
        landing?.run { at += away }
        look?.run {
            at += away
            landing?.run { at += away }
        }
    }

    /** The pages are where the last [order] leads. */
    fun hasGone() {
        heads = null
    }

    /** Everything has another size since the phone turned. Nobody has moved because of that, and they are now [way] screens or pages into the chapter. */
    fun turned(way: Double) {
        this.way = way
    }

    /** Somebody jumped or raced to another place, [way] screens or pages into the chapter. [from] is where they were, and the first of several such places counts. */
    fun landed(way: Double, from: WayBack? = null) {
        if (from != null && look?.isOver() == true) readsHere()
        this.way = way
        chosen = null
        landing = Landing(clock())
        gone = 0.0
        look?.run {
            at = clock()
            moved = 0.0
        }
        if (wayBack == null && from != null) leadsBack(knownOf(from))
    }

    /** From now on there is a way back [to] where they were, and this was known of the chapters [then]. It can have begun a while ago, and [went] by since. */
    private fun leadsBack(to: WayBack?, then: List<ChapterRow> = rows, went: Past? = null) {
        wayBack = to
        before = then
        written.clear()
        if (went != null) written += went.written
    }

    /** What is known of whoever is [here]. If they only look, they want to go back to the chapter that they read. */
    private fun knownOf(here: WayBack): WayBack = look.let { looks -> (looks?.last?.wayBack() ?: here).copy(reads = looks?.isReading ?: isReading) }

    private fun Saved.wayBack() = WayBack(chapter.id, place, part.toFloat(), if (shape == Shape.PAGES) "page ${page.number}" else percent(part.toFloat()))

    /** Where somebody leaves a chapter in the middle for another one. Null if they had seen its end, or were hardly in it. */
    private fun leavesFrom(): WayBack? = (look?.last ?: last?.takeIf { way >= 1 })?.takeIf { !it.hasSeenEnd }?.wayBack()?.let(::knownOf)

    /** From before the app was closed. Whoever has it has landed here just now. */
    fun had(old: WayBack) {
        leadsBack(old, emptyList())
        gone = 0.0
        isOld = true
    }

    /** Since a finger came down, and since nobody touches the phone while it moves by itself. A finger that only holds it begins both anew. */
    private var past = Past()
    private var alone = Past()
    private var knownThen = emptyList<ChapterRow>()

    /** A finger comes down [here], and may be about to race. */
    fun touched(here: WayBack?): Stroke {
        if (look?.isOver() == true) readsHere()
        past = Past()
        return Stroke(here?.let(::knownOf), past, rows)
    }

    /**
     * That [stroke] went past more than anybody reads, to [way] screens into this chapter. The chapters that it ran through aren't read once somebody goes back,
     * and the time in them wasn't reading.
     */
    fun raced(way: Double, stroke: Stroke) {
        landed(way)
        if (wayBack == null) leadsBack(stroke.from ?: return, stroke.before, stroke.past)
        wayBack = wayBack?.run { copy(unread = (unread + stroke.past.ended).distinct(), slept = slept + stroke.past.slept.filter { it.chapter != stroke.from?.chapter }) }
    }

    /** From now on nobody may be looking. Somebody was until now. */
    fun runsAlone() {
        save()
        alone = Past()
        knownThen = rows
    }

    /** It ran for a long time without anybody, up to here. */
    fun ranAlone(way: Double, from: WayBack?) {
        this.way = way
        chosen = null
        landing = Landing(clock())
        gone = 0.0
        leadsBack(from, knownThen, alone)
        // While it moves nobody asks whether its last chapter is more than a look. If it isn't, that was nobody's time.
        save()
        watch.begins()
        watch.rests()
        wayBack = from?.copy(unread = alone.ended.toList(), slept = alone.slept.toList(), reads = isReading, ranAlone = alone.ended.isNotEmpty() || alone.slept.isNotEmpty())
    }

    /** Writes down how long somebody has read in the chapter on the screen, unless it is only a look. */
    private fun sits() {
        val (series, chapter) = (series ?: return) to (current?.chapter ?: return)
        if (!isReading) return
        val time = watch.take()
        if (time == 0L || !hasHistory()) return
        val day = library.today()
        for (one in listOf(past, alone)) one.slept += Slept(day, chapter.id, time)
        keep.launch { library.sat(series, chapter, time, day) }
    }

    /** To the place from before a jump, as if it hadn't been. */
    fun goBack() {
        val to = wayBack ?: return
        val series = series ?: return
        if (look?.isOver() == true) readsHere()
        if (to.ranAlone || look != null) watch.begins() else sits()
        if (look != null) {
            // What was known is about the chapter that they read, and not about this one.
            isReading = to.reads
            chapterSince = clock()
        }
        wayBack = null
        landing = null
        last = null
        look = null
        scope.launch {
            undo(series, to)
            val chapter = open.firstOrNull { it.chapter.id == to.chapter }
            if (chapter == null) return@launch read(to.chapter, at = to)
            val isOther = current !== chapter
            if (isOther) {
                heads = chapter
                current = chapter
                isReading = false
                watch.begins()
            }
            last = null
            order = Order(order.count + 1, chapter, to.place)
            if (isOther) begins(chapter, series, isOpen = false, at = to) else keepBack(series, chapter, to, isReading || to.reads || chapter.chapter.id in to.unread)
        }
    }

    /** The chapters that ran through since there was this way [back] aren't read, their time is in no history, and whoever was in the middle of one still is. After Android closed the app nobody knows where that was. */
    private suspend fun undo(series: Series, back: WayBack) {
        val known = before.filter { it.chapter.id in back.unread || it.isStarted && it.chapter.id in written }
        val others = back.unread - known.mapTo(HashSet()) { it.chapter.id }
        // All of it, also if somebody leaves meanwhile. If the phone is full, [keep] says so.
        keep.launch {
            library.setBack(series, known)
            library.wasNotRead(series, others.mapNotNull { library.chapterNow(it) }, back.slept)
        }.join()
    }

    /**
     * Writes down at once that they are back there. Otherwise the place from after the jump would stay until they move, and longer than that if their page isn't here yet. A chapter
     * that they had only looked into isn't one that they read because of it.
     */
    private fun keepBack(series: Series, chapter: LoadedChapter, at: WayBack, reads: Boolean) {
        if (!reads && !chapter.isComing(at.place.page)) return
        keep.launch { library.keepPlace(series, chapter.chapter, at.place.page, at.place.inPage, at.part.toDouble(), finished = false, chapter.notes()) }
    }

    /** Writes down the place. It goes on even when the reader is closed right after it. */
    fun save(withScene: Boolean = false) {
        val series = series ?: return
        look?.let { looks ->
            if (looks.isOver()) return@let readsHere()
            // Their place was written down when they began to look, if they read there.
            if (withScene && looks.isReading) looks.last?.let { keep.launch { keepScene(series, it) } }
            return
        }
        val now = last ?: return
        val time = time()
        if (!isReading) {
            if (time - chapterSince < minOf(LOOKING, now.page.chapter.pages.size * LOOKING_AT_ONE)) return
            isReading = true
            lookAhead(now.chapter)
        }
        val finished = now.hasSeenEnd && landing.let { it == null || time - it.at >= LOOKING }
        if (finished && rows.none { it.chapter.id == now.chapter.id && it.isRead }) {
            for (one in listOf(past, alone)) one.ended += now.chapter.id
            // It can also have run through nearly all of it, and then they have only seen its end.
            wayBack?.run { if (landing != null || now.chapter.id == skipped || now.chapter.id == chapter) wayBack = copy(unread = (unread + now.chapter.id).distinct()) }
        }
        if (landing != null || now.chapter.id != chosen) for (some in listOf(written, past.written, alone.written)) some += now.chapter.id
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
            if (withScene) keepScene(series, now)
        }
    }

    /** The picture of the place, for the library. */
    private suspend fun keepScene(series: Series, now: Saved) = withContext(Dispatchers.IO + NonCancellable) {
        now.page.file?.takeIf { now.page.note.size != null && !now.page.isPart }?.let { library.savePlace(series.id, it, Spot(now.chapter.id, now.place.page, now.place.inPage)) }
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
        countsAnew = true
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

        /** How much of a chapter counts as read for whoever is still at its beginning, so that it is the one to go on with. */
        const val JUST_BEGUN = 0.001

        /** So often the reader looks whether there is more of the page that somebody waits for, and so many bytes are worth to show. */
        const val PART_EVERY = 500L
        const val LEAST_PART = 8 shl 10

        /** As much memory as a small copy may take. That is a strip of 200 screens. */
        const val SOFT = 4L shl 20
    }
}
