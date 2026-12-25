package io.github.abuctf.yomu.data

import android.graphics.BitmapFactory
import java.io.IOException
import yomu.comic.ImageSize
import yomu.comic.ImageType
import yomu.comic.PageCheck
import yomu.comic.Slot
import yomu.comic.ZipException
import yomu.comic.ZipTrouble
import yomu.comic.checkPage
import yomu.comic.imageSize
import yomu.comic.imageType

enum class PageTrouble {
    /** The numbers of the files leave it out. */
    MISSING,

    /** The top of it is there. */
    CUT,

    /** With a size, some of it may still show. Without one, nothing does. */
    DAMAGED,

    /** Something else was saved under its name, such as a web page. */
    NOT_A_PICTURE,

    /** The picture is whole, but this version of Android has no way to show it. */
    NOT_SHOWN_HERE,

    /** It takes more memory than this phone gives an app. */
    TOO_LARGE,
    LOCKED,

    /** The whole file stops here. */
    FILE_ENDS,
}

/** What is known about one page. [size] is null if nothing on it can be shown. Without a [trouble] nobody has looked at it yet. */
data class PageNote(val size: ImageSize?, val trouble: PageTrouble? = null)

/** The notes of all pages in one short line: "800x1200 800x9000 -MISSING 800x1300!CUT", and "-" for one that nobody has looked at. */
object PageNotes {
    fun write(notes: List<PageNote>): String = notes.joinToString(" ") { note ->
        (note.size?.let { "${it.width}x${it.height}" } ?: "-") + (note.trouble?.let { (if (note.size == null) "" else "!") + it.name } ?: "")
    }

    /** Null if it isn't a line that [write] made. */
    fun read(line: String): List<PageNote>? = runCatching {
        if (line.isEmpty()) return null
        line.split(' ').map { word ->
            if (word.startsWith("-")) PageNote(null, word.drop(1).ifEmpty { null }?.let(PageTrouble::valueOf)) else {
                val (size, trouble) = word.split('!', limit = 2).let { it[0] to it.getOrNull(1) }
                val (width, height) = size.split('x').map(String::toInt)
                PageNote(ImageSize(width, height), trouble?.let(PageTrouble::valueOf))
            }
        }
    }.getOrNull()
}

/** Reads a page to its end and says what is wrong with it. Never throws. */
fun PageFile.check(canShow: (ImageType) -> Boolean = { true }): PageNote = try {
    look(canShow) { _, _ -> true }
} catch (_: NoRoomException) {
    PageNote(null, PageTrouble.TOO_LARGE)
} catch (_: IOException) {
    PageNote(null, PageTrouble.DAMAGED)
}

/** The memory was full. That can be over in a moment. */
private class NoRoomException : IOException()

/** Throws only if the phone couldn't read the file or had no room for it, which says nothing about the page. */
private fun PageFile.look(canShow: (ImageType) -> Boolean, canDecode: (ByteArray, ImageSize) -> Boolean): PageNote = try {
    val bytes = read()
    val note = noteOf(bytes, canShow)
    if (note.trouble != null || note.size == null || canDecode(bytes, note.size)) note
    // Android has no way to show some AVIF pictures, and nothing is wrong with those. The size of others is kept, a part of them may still show.
    else if (imageType(bytes) == ImageType.AVIF) PageNote(null, PageTrouble.NOT_SHOWN_HERE) else note.copy(trouble = PageTrouble.DAMAGED)
} catch (e: ZipException) {
    PageNote(null, e.asPageTrouble())
} catch (e: IOException) {
    throw e
} catch (_: Exception) {
    PageNote(null, PageTrouble.DAMAGED)
} catch (_: OutOfMemoryError) {
    throw NoRoomException()
}

fun ZipException.asPageTrouble(): PageTrouble = when (trouble) {
    ZipTrouble.LOCKED -> PageTrouble.LOCKED
    ZipTrouble.TOO_BIG -> PageTrouble.TOO_LARGE
    else -> PageTrouble.DAMAGED
}

fun noteOf(bytes: ByteArray, canShow: (ImageType) -> Boolean = { true }): PageNote = when (val check = checkPage(bytes)) {
    is PageCheck.Whole -> if (!canShow(check.type) || check.size == null) PageNote(null, PageTrouble.NOT_SHOWN_HERE) else PageNote(check.size)
    is PageCheck.Cut -> if (check.size != null && canShow(check.type)) PageNote(check.size, PageTrouble.CUT) else PageNote(null, PageTrouble.DAMAGED)
    is PageCheck.Damaged -> PageNote(check.size?.takeIf { canShow(check.type) }, PageTrouble.DAMAGED)
    is PageCheck.NotAPicture -> PageNote(null, if (check.looksLike == "empty" || check.looksLike == "zeros") PageTrouble.DAMAGED else PageTrouble.NOT_A_PICTURE)
}

/**
 * Looks at every page of the chapter, all the way through.
 *
 * Throws an IOException if the chapter can't be reached any more, such as a memory card that was taken out in the middle.
 */
fun OpenChapter.check(canShow: (ImageType) -> Boolean = { true }, canDecode: (ByteArray, ImageSize) -> Boolean = { _, _ -> true }): List<PageNote> {
    val again = ArrayList<Pair<Int, PageFile>>()
    var good: PageFile? = null
    val notes = slots.mapIndexedTo(ArrayList()) { i, slot ->
        when (slot) {
            is Slot.File -> try {
                slot.file.look(canShow, canDecode).also { if (good == null && it.size != null) good = slot.file }
            } catch (_: IOException) {
                again += i to slot.file
                PageNote(null, PageTrouble.DAMAGED)
            }
            is Slot.Missing -> PageNote(null, PageTrouble.MISSING)
        }
    }
    // A connection or the memory can be gone for a moment. So these pages get a second try, one chapter at a time.
    if (again.isNotEmpty()) synchronized(alone) {
        for ((i, file) in again) notes[i] = try {
            file.look(canShow, canDecode)
        } catch (e: NoRoomException) {
            // The reader may have taken the memory. That says nothing about the page, so the chapter is looked at another time.
            throw e
        } catch (e: IOException) {
            // If a page that could be read before still can be, the trouble is with this one and not with the whole card.
            (good ?: throw e).head(1)
            try {
                file.look(canShow, canDecode)
            } catch (e: NoRoomException) {
                throw e
            } catch (_: IOException) {
                PageNote(null, PageTrouble.DAMAGED)
            }
        }
    }
    return notes + if (cut) listOf(PageNote(null, PageTrouble.FILE_ENDS)) else emptyList()
}

private val alone = Any()

/** Shows the page to Android's own decoder, small. A picture can have all its marks in place and still be no picture. */
fun canDecode(bytes: ByteArray, size: ImageSize): Boolean {
    var shrink = 1
    // A picture can also be narrow and 750,000 lines high.
    while (size.width / (shrink * 2) >= 100 || size.width.toLong() * size.height / shrink / shrink > 4_000_000) shrink *= 2
    val picture = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = shrink }) ?: return false
    picture.recycle()
    return true
}

/** Only the sizes, from the start of each page. Quick enough to do while someone waits for the chapter to open. */
fun OpenChapter.measure(): List<PageNote> = slots.map { it.measure() } + if (cut) listOf(PageNote(null, PageTrouble.FILE_ENDS)) else emptyList()

fun Slot<PageFile>.measure(): PageNote = when (this) {
    is Slot.File -> try {
        val size = imageSize(file.head(HEAD)) ?: imageSize(file.head(HEAD * 32))
        if (size != null) PageNote(size) else file.check()
    } catch (_: IOException) {
        file.check()
    }
    is Slot.Missing -> PageNote(null, PageTrouble.MISSING)
}

private const val HEAD = 32_768
