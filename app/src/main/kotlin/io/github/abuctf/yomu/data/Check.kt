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
    LOCKED,

    /** The whole file stops here. */
    FILE_ENDS,
}

/** What is known about one page. [size] is null if nothing on it can be shown. */
data class PageNote(val size: ImageSize?, val trouble: PageTrouble? = null)

/** The notes of all pages in one short line: "800x1200 800x9000 -MISSING 800x1300!CUT". */
object PageNotes {
    fun write(notes: List<PageNote>): String = notes.joinToString(" ") { note ->
        (note.size?.let { "${it.width}x${it.height}" } ?: "-") + (note.trouble?.let { (if (note.size == null) "" else "!") + it.name } ?: "")
    }

    /** Null if it isn't a line that [write] made. */
    fun read(line: String): List<PageNote>? = runCatching {
        if (line.isEmpty()) return null
        line.split(' ').map { word ->
            if (word.startsWith("-")) PageNote(null, PageTrouble.valueOf(word.drop(1))) else {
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
} catch (_: IOException) {
    PageNote(null, PageTrouble.DAMAGED)
}

/** Throws only if the phone couldn't read the file, which says nothing about the page. */
private fun PageFile.look(canShow: (ImageType) -> Boolean, canDecode: (ByteArray, ImageSize) -> Boolean): PageNote = try {
    val bytes = read()
    val note = noteOf(bytes, canShow)
    if (note.trouble != null || note.size == null || canDecode(bytes, note.size)) note
    // Android has no way to show some AVIF pictures, and nothing is wrong with those. The size of others is kept, a part of them may still show.
    else if (imageType(bytes) == ImageType.AVIF) PageNote(null, PageTrouble.NOT_SHOWN_HERE) else note.copy(trouble = PageTrouble.DAMAGED)
} catch (e: ZipException) {
    PageNote(null, if (e.trouble == ZipTrouble.LOCKED) PageTrouble.LOCKED else PageTrouble.DAMAGED)
} catch (e: IOException) {
    throw e
} catch (_: Exception) {
    PageNote(null, PageTrouble.DAMAGED)
} catch (_: OutOfMemoryError) {
    PageNote(null, PageTrouble.DAMAGED)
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
    var unread: IOException? = null
    var good: PageFile? = null
    val notes = slots.map { slot ->
        when (slot) {
            is Slot.File -> try {
                slot.file.look(canShow, canDecode).also { good = slot.file }
            } catch (e: IOException) {
                unread = e
                PageNote(null, PageTrouble.DAMAGED)
            }
            is Slot.Missing -> PageNote(null, PageTrouble.MISSING)
        }
    }
    // If a page that could be read before still can be, the trouble is with the other page and not with the whole card.
    unread?.let { (good ?: throw it).head(1) }
    return notes + if (cut) listOf(PageNote(null, PageTrouble.FILE_ENDS)) else emptyList()
}

/** Shows the page to Android's own decoder, small. A picture can have all its marks in place and still be no picture. */
fun canDecode(bytes: ByteArray, size: ImageSize): Boolean {
    var shrink = 1
    while (size.width / (shrink * 2) >= 100) shrink *= 2
    val picture = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = shrink })
    return picture != null
}

/** Only the sizes, from the start of each page. Quick enough to do while someone waits for the chapter to open. */
fun OpenChapter.measure(): List<PageNote> = slots.map { slot ->
    when (slot) {
        is Slot.File -> try {
            val size = imageSize(slot.file.head(HEAD)) ?: imageSize(slot.file.head(HEAD * 32))
            if (size != null) PageNote(size) else slot.file.check()
        } catch (_: IOException) {
            slot.file.check()
        }
        is Slot.Missing -> PageNote(null, PageTrouble.MISSING)
    }
} + if (cut) listOf(PageNote(null, PageTrouble.FILE_ENDS)) else emptyList()

private const val HEAD = 32_768
