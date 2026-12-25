package yomu.sources.cbz

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipException
import yomu.source.Problem
import yomu.source.SourceException

/**
 * How much one comic may take. A small file can be made to unpack into terabytes, so all of these are
 * held against the bytes that really come out, never against the sizes the file claims.
 *
 * @property ratio how many times its packed size a file may grow. Pictures hardly shrink when packed, so this
 *   is generous; it only counts past the first 32 MB, because a blank page can shrink a lot.
 */
data class ComicLimits(
    val files: Int = 10_000,
    val pageBytes: Long = 100L * 1024 * 1024,
    val totalBytes: Long = 4L * 1024 * 1024 * 1024,
    val ratio: Int = 50,
) {
    internal fun forPage(packed: Long): Long = minOf(pageBytes, maxOf(FREE, times(packed)))
    internal fun forAll(packed: Long): Long = minOf(totalBytes, maxOf(FREE, times(packed)))
    private fun times(packed: Long) = if (packed > Long.MAX_VALUE / ratio) Long.MAX_VALUE else packed * ratio

    private companion object {
        const val FREE = 32L * 1024 * 1024
    }
}

/**
 * @property name folders and file name inside the comic. To show, never to use as a path: it can say "../../anything"
 * @property type null when the file is named like a picture but is damaged or of a kind Yomu cannot show
 * @property bytes what the comic says about itself. Good for "this needs 340 MB" and nothing else
 */
class ComicPage internal constructor(
    val name: String,
    val type: ImageType?,
    val bytes: Long?,
    internal val key: String,
) {
    internal val folder: String get() = name.substringBeforeLast('/', "")
    override fun toString(): String = "ComicPage($name, $type)"
}

/** One of [file] and [problem] is set. [number] counts from 1 and stays the same when an earlier page is damaged. */
class UnpackedPage(val number: Int, val page: ComicPage, val file: File?, val problem: String?)

/** @property name the folder's name, or null for pages that lie loose */
class ComicPart(val name: String?, val pages: List<ComicPage>)

/** A CBZ file or a folder of pictures. Reads from storage on the calling thread, so keep it off the main one. */
sealed class LocalComic(protected val limits: ComicLimits) : Closeable {
    /** In reading order, and never empty. */
    abstract val pages: List<ComicPage>

    /** From ComicInfo.xml. Null when there is none, or none that can be read. */
    abstract val info: ComicInfo?

    protected abstract val allowance: Long

    /**
     * The page as it was packed. Reading to the end is what finds damage: the stream then throws a [ZipException]
     * or [EOFException], and a page that is only half read has not been checked.
     */
    abstract fun open(page: ComicPage): InputStream

    /**
     * Writes the pages into [folder] as 0001.jpg, 0002.png and so on. The folder may not hold pages already: what a crash
     * left half done has to be deleted first.
     *
     * A damaged page is reported and the rest carries on. Anything that stops the whole job, such as a full disk or a
     * file built to fill it, is thrown, and then none of the files written here are left behind.
     *
     * @param onPage called after each page. Throw from it to stop
     */
    fun unpack(folder: File, pages: List<ComicPage> = this.pages, onPage: (UnpackedPage) -> Unit = {}): List<UnpackedPage> {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Could not create the folder for the pages")
        // Pages of an earlier comic would mix with these, or be lost if this one stops halfway.
        if (folder.list().orEmpty().any(PAGE_FILE::matches)) throw IOException("There are pages in this folder already")
        val done = mutableListOf<UnpackedPage>()
        var left = allowance
        try {
            pages.forEachIndexed { index, page ->
                left = unpack(folder, index + 1, page, left, done)
                onPage(done.last())
            }
        } catch (e: Throwable) {
            done.forEach { it.file?.delete() }
            throw if (e is TooMuch) SourceException(Problem.BROKEN, TOO_MUCH, cause = e) else e
        }
        return done
    }

    /** Returns how many more bytes may come out. */
    private fun unpack(folder: File, number: Int, page: ComicPage, allowed: Long, done: MutableList<UnpackedPage>): Long {
        val type = page.type
        if (type == null) {
            done += UnpackedPage(number, page, null, "Page $number is damaged, or a kind of picture Yomu cannot show")
            return allowed
        }
        // Not String.format, which writes other digits on an Arabic or Persian phone.
        val file = File(folder, number.toString().padStart(4, '0') + "." + type.extension)
        var left = allowed
        var whole = false
        try {
            val damaged = FileOutputStream(file).use { out ->
                damageIn {
                    open(page).use { source ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val size = source.read(buffer)
                            if (size < 0) break
                            left -= size
                            if (left < 0) throw TooMuch()
                            out.write(buffer, 0, size)
                        }
                    }
                }
            }
            whole = !damaged
        } finally {
            if (!whole) file.delete()
        }
        done += UnpackedPage(number, page, file.takeIf { whole }, "Page $number is damaged".takeUnless { whole })
        return left
    }

    /**
     * The pages by folder. More than one part usually means several chapters in one file,
     * so an import can offer them as chapters. A folder around everything does not count.
     */
    fun parts(): List<ComicPart> {
        val folders = pages.groupBy { it.folder }
        val shared = folders.keys.map { it.split('/').filter(String::isNotEmpty) }.reduce { a, b ->
            a.zip(b).takeWhile { (x, y) -> x == y }.map { it.first }
        }
        if (folders.size == 1) return listOf(ComicPart(shared.lastOrNull(), pages))
        val prefix = shared.joinToString("/")
        return folders.map { (folder, pages) -> ComicPart(folder.removePrefix(prefix).trimStart('/').ifEmpty { null }, pages) }
    }

    internal companion object {
        const val TOO_MUCH = "This file unpacks to far more than a comic should. It may be built to fill the phone"

        fun broken(message: String, cause: Throwable? = null) = SourceException(Problem.BROKEN, message, cause = cause)

        private val PAGE_FILE = Regex("\\d{4,}\\.\\w+")

        /** What computers, phones and NAS boxes leave behind. By name, because a dot alone proves nothing: ".hack" is a manga. */
        private val CLUTTER = setOf(
            "__macosx", ".ds_store", ".appledouble", ".spotlight-v100", ".fseventsd", ".temporaryitems", "thumbs.db", "desktop.ini",
            "\$recycle.bin", "system volume information", "@eadir", "#recycle", "#snapshot", "@recycle", "@recently-snapshot", ".@__thumb",
            ".recycle", ".zfs", ".snapshots", ".stversions", ".thumbnails", ".thumb", ".hidden", ".picasaoriginals", ".yacreaderlibrary",
        )
        private val CLUTTER_STARTS = listOf("._", ".trash", ".pending-")

        /** True when any part of the path is something nobody meant as a page. */
        fun isClutter(path: List<String>): Boolean = path.any { part ->
            val name = part.lowercase()
            name in CLUTTER || CLUTTER_STARTS.any(name::startsWith)
        }

        /** Any file, picture or not. [checked] sorts out what is a page. */
        fun page(path: List<String>, key: String, bytes: Long?, head: ByteArray?): ComicPage =
            ComicPage(path.joinToString("/"), head?.let(ImageType::of), bytes, key)

        /**
         * The pages in reading order, damaged ones included. A damaged page can only be told by its ending: one that
         * pictures have, or one that a good picture in this comic has too, such as none at all.
         */
        fun List<ComicPage>.checked(): List<ComicPage> {
            val endings = PICTURE_ENDINGS + mapNotNull { page -> page.ending.takeIf { page.type != null } }
            val pages = filter { it.type != null || it.ending in endings }
            if (pages.isNotEmpty() && pages.none { it.type != null }) throw broken("None of the pictures in here can be read")
            return pages.sortedWith(compareBy(naturalOrder) { it.name })
        }

        /** Only with a letter in it: the ".5" in "Page 10.5" is part of the name. */
        private val ComicPage.ending: String
            get() = name.substringAfterLast('/').substringAfterLast('.', "").lowercase().takeIf { it.any(Char::isLetter) }.orEmpty()
    }
}

/** Opens a CBZ or ZIP file, or a folder of pictures. */
fun openComic(file: File, limits: ComicLimits = ComicLimits()): LocalComic =
    if (file.isDirectory) ImageFolder.open(file, limits) else Cbz.open(file, limits)

/** More came out than [ComicLimits] allows. */
internal class TooMuch : ZipException("Too large")

/** Stops a page that grows past [limit], whatever size it claimed. */
internal open class LimitedStream(private val source: InputStream, private val limit: Long) : InputStream() {
    private var count = 0L

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val size = source.read(buffer, offset, length)
        if (size < 0) return size
        count += size
        if (count > limit) throw TooMuch()
        return size
    }

    override fun close() = source.close()
}

/** Up to [limit] bytes from the start. Written out because Android 8 to 12 lack readNBytes. */
internal fun InputStream.head(limit: Int): ByteArray {
    val bytes = ByteArray(limit)
    var size = 0
    while (size < limit) {
        val more = read(bytes, size, limit - size)
        if (more < 0) break
        size += more
    }
    return bytes.copyOf(size)
}

/** True when the comic itself is at fault. A full disk or a pulled SD card throws a plain IOException and gets through. */
private inline fun damageIn(read: () -> Unit): Boolean = try {
    read()
    false
} catch (e: TooMuch) {
    throw e
} catch (e: ZipException) {
    true
} catch (e: EOFException) {
    true
}
