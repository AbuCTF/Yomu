package io.github.abuctf.yomu.reader

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Library
import io.github.abuctf.yomu.data.OpenChapter
import io.github.abuctf.yomu.data.OpenException
import io.github.abuctf.yomu.data.OpenTrouble
import io.github.abuctf.yomu.data.PageNotes
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.check
import io.github.abuctf.yomu.data.measure
import io.github.abuctf.yomu.downloads.Downloads
import io.github.abuctf.yomu.downloads.download
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yomu.comic.Place
import yomu.comic.Shape
import yomu.comic.shapeOf

/** What the reader is showing: the open chapters, and the place in the one that is being read. */
@Stable
class Reader(private val library: Library, private val downloads: () -> Downloads, seriesId: Long, private val scope: CoroutineScope, private val keep: CoroutineScope) {
    var series by mutableStateOf<Series?>(null)
        private set
    var rows by mutableStateOf<List<ChapterRow>>(emptyList())
        private set

    /** One, or more once they flow into each other. */
    var open by mutableStateOf<List<LoadedChapter>>(emptyList())
        private set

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
    private var askedFor: Long? = null
    private var last: Saved? = null

    /** The series whose chapters are in [rows]. */
    private var home = 0L
    private var following: Job? = null

    /** The chapter that was asked for isn't in the library any more, under no name. */
    var isLost by mutableStateOf(false)
        private set

    private data class Saved(val chapter: Chapter, val page: Page, val place: Place, val part: Double, val finished: Boolean)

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
    fun read(chapterId: Long, comesBack: Boolean = false) {
        // Tapped once more, because it takes a while. Starting over would only make it longer.
        if (opening?.isActive == true && askedFor == chapterId) return
        opening?.cancel()
        askedFor = chapterId
        opening = scope.launch {
            val chapter = library.chapterNow(chapterId)
            if (chapter == null) {
                isLost = current == null
                return@launch
            }
            save()
            val loaded = load(chapter) ?: return@launch
            try {
                // By its own row, because it may have been moved since someone tapped it.
                val now = library.chapterNow(chapterId) ?: chapter
                val series = library.seriesNow(now.seriesId)
                if (series == null) {
                    trouble = chapter to OpenTrouble.GONE
                    return@launch
                }
                this@Reader.series = series
                follow(series.id)
                library.opened(series.id)
                val progress = library.progress(series, now)
                val place = if (progress == null || progress.part >= 0.999 && !comesBack) Place.Start else Place(progress.page, progress.inPage)
                val old = open
                last = null
                trouble = null
                open = listOf(loaded)
                current = loaded
                order = Order(order.count + 1, loaded, place)
                old.forEach(::close)
                lookAhead(loaded, isOpen = chapter.state == State.AWAY)
            } finally {
                // Another chapter was asked for before this one was there.
                if (loaded !in open) close(loaded)
            }
        }
    }

    /** The next chapters go before all other downloads, so that they are here in time. */
    private fun lookAhead(loaded: LoadedChapter, isOpen: Boolean = false) {
        val chapter = loaded.chapter
        if (chapter.kind != Kind.DOWNLOAD) return
        keep.launch {
            if (!isOpen && !loaded.closed) downloads().open(chapter, loaded)
            downloads().reading(chapter.seriesId, chapter.id)
        }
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

    private suspend fun load(chapter: Chapter): LoadedChapter? {
        if (chapter.kind == Kind.DOWNLOAD && chapter.state == State.AWAY) return try {
            loadArriving(chapter)
        } catch (_: IOException) {
            trouble = chapter to OpenTrouble.NOT_NOW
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
        trouble = chapter to why
        return null
    }

    fun rowOf(chapter: LoadedChapter): Int = rows.indexOfFirst { it.chapter.id == chapter.chapter.id }

    fun next(after: LoadedChapter? = current): ChapterRow? = beside(after, 1)
    fun previous(): ChapterRow? = beside(current, -1)

    private fun beside(chapter: LoadedChapter?, step: Int): ChapterRow? {
        val at = chapter?.let(::rowOf) ?: return null
        return if (at < 0) null else rows.getOrNull(at + step)
    }

    fun readyAfter(row: ChapterRow): Int = rows.drop(rows.indexOf(row) + 1).takeWhile { it.chapter.state == State.READY || it.chapter.state == State.FLAWED }.size

    /** Opens the next chapter below this one, so that the strip just goes on. */
    fun flowOn() {
        val after = open.lastOrNull() ?: return
        val next = next(after)?.chapter ?: return
        // The panel at the end of this one says how far the next one is, if it is still on its way.
        if (opening?.isActive == true || after.isArriving || next.state == State.GONE || next.state == State.BROKEN || next.state == State.AWAY) return
        askedFor = null
        opening = scope.launch {
            val loaded = load(next)
            if (loaded == null) {
                // The end panel of this chapter says what is wrong with the next one.
                trouble = null
                return@launch
            }
            open = open + loaded
        }
    }

    /** Called again and again while reading. Written down when it matters, see [save]. */
    fun isAt(chapter: LoadedChapter, place: Place, part: Double, finished: Boolean) {
        // A last word from the one before.
        if (chapter !in open) return
        if (current !== chapter) {
            save()
            last = null
            current = chapter
            lookAhead(chapter)
        }
        // Nobody read anything if there is nothing to see. The place from before stays, for when the file is whole again.
        if (chapter.pages.none { it.note.size != null }) return
        val page = chapter.pages.getOrNull(place.page) ?: return
        // Nobody has read to the end of something that isn't all here.
        last = Saved(chapter.chapter, page, place, part * chapter.here, finished && !chapter.isArriving)
    }

    /** Writes down the place. It goes on even when the reader is closed right after it. */
    fun save(withScene: Boolean = false) {
        val now = last ?: return
        val series = series ?: return
        keep.launch {
            library.keepPlace(series, now.chapter, now.place.page, now.place.inPage, now.part, now.finished)
            if (now.finished && now.chapter.download != null) downloads().readOn(series.id)
            if (withScene) withContext(Dispatchers.IO + NonCancellable) {
                now.page.file?.takeIf { now.page.note.size != null }?.let { file ->
                    runCatching { library.covers.saveScene(series.id, file.read(), now.place.inPage) }
                }
            }
        }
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

    /** From strip to pages and back, at the same place. */
    fun stayHere() {
        val now = last ?: return
        val chapter = current ?: return
        order = Order(order.count + 1, chapter, now.place)
    }

    private fun keepSetting(block: suspend () -> Unit) {
        keep.launch { block() }
    }

    fun close() {
        save(withScene = true)
        val old = open
        keep.launch(Dispatchers.IO) {
            // The picture of the place is still being read from it.
            kotlinx.coroutines.delay(1500)
            old.forEach(::close)
        }
    }
}
