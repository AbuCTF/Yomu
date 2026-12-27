package io.github.abuctf.yomu.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import io.github.abuctf.yomu.data.Arriving
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.OpenChapter
import io.github.abuctf.yomu.data.PageFile
import io.github.abuctf.yomu.data.PageNote
import io.github.abuctf.yomu.data.PageTrouble
import io.github.abuctf.yomu.data.SoftCopy
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.asPageTrouble
import io.github.abuctf.yomu.data.noteOf
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import yomu.comic.ImageSize
import yomu.comic.ImageType
import yomu.comic.Slot
import yomu.comic.Tiles
import yomu.comic.ZipException

/** A chapter that is open in the reader. */
class LoadedChapter private constructor(val chapter: Chapter, private val opened: OpenChapter?) {
    constructor(chapter: Chapter, opened: OpenChapter, notes: List<PageNote>) : this(chapter, opened) {
        pages = notes.mapIndexed { i, note -> pageOf(i, opened.slots.getOrNull(i), note) }
    }

    /** One that isn't whole yet. [arrived] brings its pages, one after the other. */
    constructor(chapter: Chapter) : this(chapter, null) {
        isArriving = true
    }

    /** Grows at its end while the chapter arrives. */
    var pages: List<Page> by mutableStateOf(emptyList())
        private set
    var isArriving by mutableStateOf(false)
        private set
    private var total by mutableIntStateOf(0)

    /** Nobody had asked for it before it was opened, so whoever reads it can still say if it stays. */
    var isOnlyOpened by mutableStateOf(false)

    /** The page that somebody has gone to before it was here, counted from 0. */
    var wanted by mutableIntStateOf(0)

    /** This page is still on its way. */
    fun isComing(page: Int): Boolean = isArriving && pages.getOrNull(page)?.isLate != false

    /** The upper part of a page is here, or more of it than before. Those before it that aren't here are late. */
    fun begun(page: Int, size: ImageSize, file: PageFile) {
        val old = pages.getOrNull(page)
        if (old?.isPart == true) old.file = file
        else if (isComing(page)) pages = List(maxOf(pages.size, page + 1)) { i -> if (i == page) pageOf(i, Slot.File(i + 1, file), PageNote(size)).also { it.isPart = true } else pages.getOrNull(i) ?: pageOf(i, null, PageNote(null, PageTrouble.MISSING), isLate = true) }
    }

    /** How many pages there are in all, as far as anybody knows. */
    val count: Int get() = maxOf(total, pages.size)

    /** What is known about each of them, and nothing yet about those that are still on their way. */
    fun notes(): List<PageNote> = pages.let { all -> List(count) { all.getOrNull(it)?.note ?: PageNote(null) } }

    /** What is to be seen of a page until it is read, if there is any. */
    var soft by mutableStateOf<SoftCopy?>(null)

    /** Waits for that. */
    var softens: Job? = null

    /** The library has had all of it since this was opened. If it says now that the chapter isn't here, somebody has removed it. */
    @Volatile var wasHere = chapter.state != State.AWAY

    /** Nobody brings the rest of it any more. */
    var isStopped by mutableStateOf(false)

    /** Nothing more of it can come right now, for example because there is no internet. */
    var isHeldUp by mutableStateOf(false)

    /** How much of the chapter is what can be read of it so far. */
    val here: Double get() = if (isArriving) pages.size.toDouble() / maxOf(total, pages.size + 1) else 1.0

    private fun pageOf(i: Int, slot: Slot<PageFile>?, note: PageNote, isLate: Boolean = false) = Page(this, i, slot?.number ?: (i + 1), (slot as? Slot.File)?.file, note, isLate)

    /** The pages that weren't here the last time. Everything else in it is as it was. */
    fun newIn(now: Arriving): List<Int> = now.slots.indices.filter { i -> i >= pages.size || (pages[i].isLate || pages[i].isPart) && i !in now.late }

    /** [notes] says what the new pages are. All of it is to be seen at once, because the last place of a book means something else as soon as nothing more comes. */
    fun arrived(now: Arriving, notes: Map<Int, PageNote>) = Snapshot.withMutableSnapshot {
        // Whoever sees a part of a page already keeps it on the screen, and the rest comes in below.
        val (parts, others) = notes.entries.partition { (i, _) -> pages.getOrNull(i)?.isPart == true }
        // Its first part can have come after somebody looked whether all of it is here.
        for ((i, note) in parts) if (i !in now.late) pages[i].isWhole((now.slots[i] as? Slot.File)?.file, note)
        if (others.isNotEmpty()) pages = List(maxOf(pages.size, now.slots.size)) { i -> pages.getOrNull(i)?.takeIf { i !in notes || parts.any { it.key == i } } ?: pageOf(i, now.slots[i], notes.getValue(i), isLate = i in now.late) }
        total = now.total
        if (total > 0 && pages.size >= total && pages.none { it.isLate || it.isPart }) isArriving = false
    }

    @Volatile var closed = false
        private set

    fun close() {
        closed = true
        softens?.cancel()
        runCatching { opened?.close() }
    }
}

/** One page. [isLate] if others have come before it, and it is still on its way. What is known about it can change while it is read: a page may turn out to be damaged. */
class Page(val chapter: LoadedChapter, val index: Int, val number: Int, file: PageFile?, note: PageNote, val isLate: Boolean = false) {
    var note by mutableStateOf(note)

    /** Another one each time that more of the page has come. */
    var file by mutableStateOf(file)

    /** Only its upper part is here. */
    var isPart by mutableStateOf(false)

    /** So many rows of the picture could be read of that. */
    var rows by mutableIntStateOf(0)

    fun isWhole(file: PageFile?, note: PageNote) {
        this.file = file
        this.note = note
        isPart = false
    }

    /** Neither here nor on its way. */
    val isMissing: Boolean get() = !isLate && note.size == null && note.trouble == PageTrouble.MISSING

    /** The one before it is missing or on its way too, and in a strip the card in its place stands for both. */
    val isInGap: Boolean get() = chapter.pages.getOrNull(index - 1)?.let { isMissing && it.isMissing || isLate && it.isLate } == true

    /** All pages in a row that are missing, from this one on. */
    fun gap(): List<Page> = chapter.pages.drop(index).takeWhile { it.isMissing }

    /** All pages in a row that are still on their way, from this one on. This one can have come in this very moment. */
    fun lateOnes(): List<Page> = listOf(this) + chapter.pages.drop(index + 1).takeWhile { it.isLate }
}

/** The first [count] bytes of a page, as they came. */
class PartOfPage(private val bytes: ByteArray) : PageFile {
    val count: Int get() = bytes.size

    /** Null if they don't say yet how large the picture is, or if this phone can't show it. */
    val size: ImageSize? get() = noteOf(bytes, ::canShow).size
    override val name = ""
    override fun read() = bytes
    override fun head(count: Int) = bytes.copyOf(minOf(count, bytes.size))
}

/** "Pages 5 and 6", "Pages 5 to 12" */
internal fun pagesWords(first: Int, last: Int): String = if (last == first + 1) "Pages $first and $last" else "Pages $first to $last"

/** A piece of a page, read at full size or at a half, a quarter and so on. */
data class Tile(val page: Page, val index: Int, val shrink: Int)

/** AVIF came to Android with version 12. Everything else has always been there. */
fun canShow(type: ImageType): Boolean = type != ImageType.AVIF || Build.VERSION.SDK_INT >= 31

/**
 * Keeps the pieces of pages that are on the screen, or soon will be.
 *
 * The screen says what it wants, the most urgent first. Two threads read it in that order and forget what isn't wanted
 * any more, so a fast fling never has to wait for pages that it has already passed.
 */
class Pictures(
    private val scope: CoroutineScope,
    private val budget: Long,
    private val inGraphicsMemory: Boolean = true,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
    workers: Int = 2,
) {
    /** What the small copies of the open chapters take, in bytes. The pieces have to do with the rest. */
    @Volatile var aside = 0L
    private val room: Long get() = maxOf(budget - aside, budget / 2)

    private val lock = Any()
    private val kept = LinkedHashMap<Tile, Bitmap>(64, 0.75f, true)
    private var used = 0L
    private var wanted: List<Tile> = emptyList()
    private var wantedSet: Set<Tile> = emptySet()
    private val busy = HashSet<Tile>()
    private val hopeless = HashSet<Tile>()

    /** Pieces that were read when only a part of their page was here, and that part. They are read again as soon as there is more. */
    private val unfinished = HashMap<Tile, PageFile?>()
    private fun isRead(tile: Tile) = if (tile in unfinished) unfinished[tile] === tile.page.file else tile in kept
    private val bell = Channel<Unit>(Channel.CONFLATED)

    /** Goes up with every piece that arrives. Read it while drawing, and the drawing happens again. */
    var arrived by mutableIntStateOf(0)
        private set

    init {
        repeat(workers) { scope.launch(dispatcher) { work() } }
    }

    fun want(tiles: List<Tile>) {
        synchronized(lock) {
            var bytes = 0L
            // What doesn't fit into the memory would only push out something more urgent.
            wanted = tiles.takeWhile { tile ->
                bytes += bytesOf(tile)
                bytes <= room
            }.ifEmpty { tiles.take(1) }
            wantedSet = wanted.toHashSet()
            unfinished.keys.removeAll { it !in wantedSet && it !in kept }
        }
        bell.trySend(Unit)
    }

    /** More of a page has come, or all of it. */
    fun look() {
        bell.trySend(Unit)
    }

    /** Waits until all of these are there, or can't be. They go before everything else. */
    suspend fun ready(tiles: List<Tile>) {
        if (tiles.isEmpty()) return
        want((tiles + synchronized(lock) { wanted }).distinct())
        snapshotFlow { arrived }.first { synchronized(lock) { tiles.all { isRead(it) || it in hopeless || it.page.note.size == null || it.page.file == null } } }
    }

    /** The piece at this size, or at another one until this one is there. */
    fun get(tile: Tile): Bitmap? = synchronized(lock) {
        kept[tile] ?: OTHER_SHRINKS.firstNotNullOfOrNull { if (it == tile.shrink) null else kept[tile.copy(shrink = it)] }
    }

    fun has(tile: Tile): Boolean = synchronized(lock) { tile in kept }

    fun used(): Long = synchronized(lock) { used }

    /** True when everything that was asked for is there, or can't be. */
    fun isDone(): Boolean = synchronized(lock) { busy.isEmpty() && wanted.all { isRead(it) || it in hopeless || it.page.note.size == null } }

    fun tryAgain(page: Page) {
        synchronized(lock) {
            hopeless.removeAll { it.page === page }
            readings.remove(page)
        }
    }

    private suspend fun work() {
        while (scope.isActive) {
            val tile = next()
            if (tile == null) {
                bell.receive()
                continue
            }
            // There may be more to do than one thread can take on.
            bell.trySend(Unit)
            val file = tile.page.file
            // The page can become whole meanwhile, and what is read here stays a part of it.
            val isPart = file is PartOfPage
            val picture = read(tile, file)
            synchronized(lock) {
                busy -= tile
                if (isPart) unfinished[tile] = file else unfinished -= tile
                if (picture != null) keep(tile, picture) else if (!isPart) hopeless += tile
            }
            if (isPart && picture != null) picture.rowsHere().let { here ->
                // Below what has come a piece is empty, and says nothing about how far it is.
                if (here > 0) synchronized(lock) { tile.page.rows = maxOf(tile.page.rows, Tiles.rows(tile.index, tile.page.note.size?.height ?: 0).first + here * tile.shrink) }
            }
            arrived++
        }
    }

    private fun next(): Tile? = synchronized(lock) {
        wanted.firstOrNull { !isRead(it) && it !in busy && it !in hopeless && it.page.file != null && it.page.note.size != null }?.also { busy += it }
    }

    private fun keep(tile: Tile, picture: Bitmap) {
        kept.put(tile, picture)?.let { used -= it.weight() }
        used += picture.weight()
        val oldest = kept.entries.iterator()
        while (used > room && oldest.hasNext()) {
            val (old, bitmap) = oldest.next()
            if (old == tile || old in wantedSet) continue
            oldest.remove()
            unfinished -= old
            used -= bitmap.weight()
        }
    }

    /** Android leaves the rows empty that it couldn't read, and an older one makes them black. Where the picture itself is black down to its end, nobody sees a difference. */
    private fun Bitmap.rowsHere(): Int {
        val column = IntArray(height)
        return (1..3).maxOf { at ->
            getPixels(column, 0, 1, width * at / 4, 0, 1, height)
            column.indexOfLast { it ushr 24 != 0 && it and 0xFFFFFF != 0 } + 1
        }
    }

    private fun Bitmap.weight() = width.toLong() * height * 4

    private fun bytesOf(tile: Tile): Long {
        val size = tile.page.note.size ?: return 0
        val rows = Tiles.rows(tile.index, size.height)
        return (size.width / tile.shrink + 1L) * ((rows.last - rows.first) / tile.shrink + 1L) * 4
    }

    // Reading

    /** A [region] has a copy of the file for itself. Only without one the [bytes] are needed again. Either way it takes [weight]. */
    private class Reading(val file: PageFile?, val bytes: ByteArray?, val weight: Int, val size: ImageSize, val region: BitmapRegionDecoder?)

    /** Pages that are being read piece by piece. A few, because each keeps its whole file in memory. */
    private val readings = object : LinkedHashMap<Page, Opened>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Page, Opened>) = size > 6
    }

    private class Opened(val file: PageFile?, val reading: Lazy<Reading?>)

    /** How much the files of these pages take, in bytes. */
    internal fun usedByFiles(): Long = synchronized(lock) { readings.values.sumOf { it.reading.weight() } }
    private fun Lazy<Reading?>.weight(): Long = if (isInitialized()) value?.weight?.toLong() ?: 0 else 0

    /** Large scans can have more than ten megabytes each. The ones that were read first go, but none that is read right now. */
    private fun makeRoomForFiles() = synchronized(lock) {
        val oldest = readings.entries.iterator()
        while (usedByFiles() > MOST_FILES && oldest.hasNext()) {
            val page = oldest.next().key
            if (busy.none { it.page === page }) oldest.remove()
        }
    }

    private fun read(tile: Tile, file: PageFile?): Bitmap? {
        repeat(2) {
            try {
                return readOnce(tile, file)
            } catch (_: OutOfMemoryError) {
                // Everything that isn't on the screen goes, and then once more.
                synchronized(lock) {
                    readings.clear()
                    kept.keys.filter { it !in wantedSet }.forEach { old -> kept.remove(old)?.let { used -= it.weight() } }
                }
            }
        }
        tile.page.isBroken(PageTrouble.TOO_LARGE, file)
        return null
    }

    private fun readOnce(tile: Tile, file: PageFile?): Bitmap? {
        val page = tile.page
        val opened = synchronized(lock) { readings[page]?.takeIf { it.file === file } ?: Opened(file, lazy { open(page, file) }).also { readings[page] = it } }
        val reading = opened.reading.value ?: return null
        makeRoomForFiles()
        // The page turned out to have another size than it said at first. It is asked for again with the right one.
        if (tile.index >= Tiles.count(reading.size.height)) return null
        val picture = reading.region?.let { piece(it, reading.size, tile, isPart = file is PartOfPage) } ?: pieceOfWhole(reading.bytes ?: fileOf(page, file) ?: return null, reading.size, tile)
        if (picture == null) page.isBroken(PageTrouble.DAMAGED, file)
        return picture
    }

    /** Null if it can't be read, and then the page says so. */
    private fun fileOf(page: Page, file: PageFile?): ByteArray? {
        val trouble = try {
            return file?.read()
        } catch (e: ZipException) {
            e.asPageTrouble()
        } catch (_: IOException) {
            PageTrouble.DAMAGED
        } catch (_: RuntimeException) {
            PageTrouble.DAMAGED
        }
        page.isBroken(trouble, file)
        return null
    }

    private fun open(page: Page, file: PageFile?): Reading? {
        val bytes = fileOf(page, file) ?: return null
        val note = noteOf(bytes, ::canShow)
        // It isn't damaged, there is only more to come.
        if (file !is PartOfPage) synchronized(lock) {
            // If another piece of the page just had no room, the page keeps its card with "Try again".
            if (note != page.note && page.note.trouble != PageTrouble.TOO_LARGE && !page.chapter.closed) page.note = note
        }
        val size = note.size ?: return null
        val region = try {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(bytes, 0, bytes.size) else BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
        } catch (_: IOException) {
            null
        }?.takeIf { it.width == size.width && it.height == size.height }
        return Reading(file, bytes.takeIf { region == null }, bytes.size, size, region)
    }

    private fun Page.isBroken(trouble: PageTrouble, file: PageFile?) = synchronized(lock) {
        if (!chapter.closed && file !is PartOfPage) note = PageNote(null, trouble)
    }

    private fun piece(region: BitmapRegionDecoder, size: ImageSize, tile: Tile, isPart: Boolean): Bitmap? {
        val rows = Tiles.rows(tile.index, size.height)
        val part = Rect(0, rows.first, size.width, rows.last + 1)
        // Nobody can look at the rows of a picture in the graphics memory.
        for (config in if (inGraphicsMemory && !isPart) FAST_FIRST else PLAIN) {
            val options = BitmapFactory.Options().apply {
                inSampleSize = tile.shrink
                inPreferredConfig = config
            }
            try {
                region.decodeRegion(part, options)?.let { return it }
            } catch (_: IllegalArgumentException) {
            } catch (_: IllegalStateException) {
            }
        }
        return null
    }

    /** For kinds of pictures that Android only reads in one go, such as GIF. */
    private fun pieceOfWhole(bytes: ByteArray, size: ImageSize, tile: Tile): Bitmap? {
        var shrink = tile.shrink
        while (size.width.toLong() * size.height / shrink / shrink > MOST_PIXELS) shrink *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = shrink }
        val whole = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val rows = Tiles.rows(tile.index, size.height)
        val scale = whole.height.toDouble() / size.height
        val top = (rows.first * scale).toInt().coerceIn(0, whole.height - 1)
        val bottom = Math.round((rows.last + 1) * scale).toInt().coerceIn(top + 1, whole.height)
        return Bitmap.createBitmap(whole, 0, top, whole.width, bottom - top)
    }

    companion object {
        private val FAST_FIRST = listOf(Bitmap.Config.HARDWARE, Bitmap.Config.ARGB_8888)
        private val PLAIN = listOf(Bitmap.Config.ARGB_8888)
        private val OTHER_SHRINKS = listOf(1, 2, 4, 8, 16, 32)
        private const val MOST_PIXELS = 24_000_000L

        /** So much the files of open pages may take together. */
        internal const val MOST_FILES = 32L shl 20

        /** No graphics chip that Yomu runs on takes a wider picture for certain. */
        private const val WIDEST = 4096

        /** How much smaller a page is read when it is shown [shownWidth] pixels wide. */
        fun shrinkFor(size: ImageSize, shownWidth: Double): Int {
            var shrink = Tiles.shrink(size.width, shownWidth)
            while (size.width / shrink > WIDEST) shrink *= 2
            return shrink
        }
    }
}
