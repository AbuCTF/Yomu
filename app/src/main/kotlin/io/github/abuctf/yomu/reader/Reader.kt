package io.github.abuctf.yomu.reader

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Library
import io.github.abuctf.yomu.data.OpenChapter
import io.github.abuctf.yomu.data.OpenException
import io.github.abuctf.yomu.data.OpenTrouble
import io.github.abuctf.yomu.data.PageNotes
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.check
import io.github.abuctf.yomu.data.measure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yomu.comic.Place
import yomu.comic.Shape

/** What the reader is showing: the open chapters, and the place in the one that is being read. */
@Stable
class Reader(private val library: Library, seriesId: Long, private val scope: CoroutineScope, private val keep: CoroutineScope) {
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

    val shape: Shape get() = series?.let { it.chosenShape ?: it.shape } ?: Shape.STRIP

    init {
        follow(seriesId)
    }

    /** Files can be moved to another folder while they are being read. Then the reader goes along to the series they are in now. */
    private fun follow(id: Long) {
        if (id == home) return
        home = id
        following?.cancel()
        following = scope.launch {
            launch { library.series(id).collect { if (it != null) series = it } }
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
                old.forEach { it.close() }
            } finally {
                // Another chapter was asked for before this one was there.
                if (loaded !in open) loaded.close()
            }
        }
    }

    private suspend fun load(chapter: Chapter): LoadedChapter? {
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
        if (opening?.isActive == true || next.state == State.GONE || next.state == State.BROKEN) return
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
        }
        // Nobody read anything if there is nothing to see. The place from before stays, for when the file is whole again.
        if (chapter.pages.none { it.note.size != null }) return
        val page = chapter.pages.getOrNull(place.page) ?: return
        last = Saved(chapter.chapter, page, place, part, finished)
    }

    /** Writes down the place. It goes on even when the reader is closed right after it. */
    fun save(withScene: Boolean = false) {
        val now = last ?: return
        val series = series ?: return
        keep.launch {
            library.keepPlace(series, now.chapter, now.place.page, now.place.inPage, now.part, now.finished)
            if (withScene) withContext(Dispatchers.IO + NonCancellable) {
                now.page.file?.takeIf { now.page.note.size != null }?.let { file ->
                    runCatching { library.covers.saveScene(series.id, file.read(), now.place.inPage) }
                }
            }
        }
    }

    fun tryAgain(page: Page, pictures: Pictures) {
        val file = page.file ?: return
        scope.launch {
            val note = withContext(Dispatchers.IO) { file.check(::canShow) }
            pictures.tryAgain(page)
            page.note = note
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
            old.forEach { it.close() }
        }
    }
}
