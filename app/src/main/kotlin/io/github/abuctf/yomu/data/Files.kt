package io.github.abuctf.yomu.data

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.channels.Channels
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import yomu.comic.COMIC_INFO
import yomu.comic.ChannelBytes
import yomu.comic.ComicInfo
import yomu.comic.Folder
import yomu.comic.ImageSize
import yomu.comic.Item
import yomu.comic.NaturalOrder
import yomu.comic.PageCheck
import yomu.comic.Slot
import yomu.comic.Zip
import yomu.comic.ZipException
import yomu.comic.ZipTrouble
import yomu.comic.checkPage
import yomu.comic.isImageFile
import yomu.comic.pagesOf
import yomu.comic.readComicInfo
import yomu.comic.withoutComicEnding

enum class OpenTrouble {
    GONE, NOT_A_COMIC, LOCKED, EMPTY,

    /** What is in the file is damaged. */
    UNREADABLE,

    /** The phone couldn't read it just now. The file may be fine. */
    NOT_NOW,
}

class OpenException(val trouble: OpenTrouble, message: String, cause: Throwable? = null) : IOException(message, cause)

interface PageFile {
    val name: String
    fun read(): ByteArray
    fun head(count: Int): ByteArray
}

/**
 * A chapter whose pages can be read.
 *
 * [cut] is a file that ends before it should, there may have been more pages. [whole] is false while a storage app is
 * still loading the list of them.
 */
class OpenChapter(val slots: List<Slot<PageFile>>, val cut: Boolean, val info: ComicInfo?, val whole: Boolean = true, private val owner: Closeable) : Closeable by owner

/** Where a file or folder is, before it is known what it is. [bytes] is -1 if the storage app doesn't know its size (yet). */
data class Doc(val uri: String, val bytes: Long)

/** One page of a chapter that Yomu downloads. Without a [file] it isn't here yet, or its source has lost it. */
class DownloadedPage(val file: File?, val size: ImageSize?, val isGone: Boolean = false)

/**
 * What can be read of a chapter that is still on its way. [late] are pages that others have passed, by their place in
 * the chapter. [total] is how many there will be, and 0 as long as nobody knows.
 */
class Arriving(val slots: List<Slot<PageFile>>, val late: Set<Int>, val total: Int)

/** Everything that touches the files of the user. Yomu only ever reads them. */
class ComicFiles(private val context: Context) {
    private val resolver get() = context.contentResolver

    /** The pages of a download, by the chapter's place. The downloader says where they are, because they can move. */
    var downloads: (place: String) -> List<DownloadedPage> = { emptyList() }

    /** Bytes that are left on the phone. Only a test says something else than the disk. */
    var free: () -> Long = { opened.usableSpace }

    /** Has to be over before [downloads] is asked, or it knows of nothing yet. Then every download would look as if it were gone. */
    var startDownloads: suspend () -> Unit = {}

    fun open(chapter: Chapter): OpenChapter = open(chapter.kind, chapter.place, chapter.bytes)

    /** [bytes] is how large the file should be, or not above 0 if nobody knows. */
    fun open(kind: Kind, place: String, bytes: Long = 0): OpenChapter = try {
        when (kind) {
            Kind.ZIP -> openZip(Uri.parse(place), bytes)
            Kind.FOLDER -> openFolder(Uri.parse(place))
            Kind.DOWNLOAD -> openDownload(place)
        }
    } catch (e: ZipException) {
        val trouble = when (e.trouble) {
            ZipTrouble.NOT_A_ZIP -> OpenTrouble.NOT_A_COMIC
            ZipTrouble.LOCKED -> OpenTrouble.LOCKED
            else -> OpenTrouble.UNREADABLE
        }
        throw OpenException(trouble, e.message.orEmpty(), e)
    } catch (e: OpenException) {
        throw e
    } catch (e: FileNotFoundException) {
        throw OpenException(OpenTrouble.GONE, "not there any more", e)
    } catch (e: IOException) {
        throw OpenException(OpenTrouble.NOT_NOW, e.message.orEmpty(), e)
    } catch (e: RuntimeException) {
        // No longer allowed, or gone: storage apps have several ways to say it.
        throw OpenException(OpenTrouble.GONE, e.message.orEmpty(), e)
    }

    /** On this phone or a card in it, so that reading it costs neither data nor time. */
    fun isNear(chapter: Chapter): Boolean = chapter.kind == Kind.DOWNLOAD || Uri.parse(chapter.place).let { it.scheme == "file" || it.authority in near }

    /** Other apps that lend files may have to fetch them first. */
    internal var near = setOf("com.android.externalstorage.documents", "com.android.providers.downloads.documents", "com.android.providers.media.documents")

    private fun openZip(uri: Uri, expected: Long): OpenChapter {
        val bytes = bytesOf(uri)
        // Some storage apps end the stream without a word when the connection is lost. The file itself is fine then. One that
        // was cut off on the card is as long as the card says.
        val endedEarly = bytes.size < expected
        val zip = try {
            Zip.open(bytes)
        } catch (e: ZipException) {
            throw if (endedEarly) IOException("only a part of it arrived", e) else e
        }
        try {
            if (endedEarly && zip.cut) throw IOException("only a part of it arrived")
            val pages = zip.entries.filter { isImageFile(it.name) }.map { entry ->
                object : PageFile {
                    override val name = entry.name
                    override fun read() = zip.read(entry, LARGEST_PAGE)
                    override fun head(count: Int) = zip.head(entry, count)
                }
            }
            if (pages.isEmpty()) throw OpenException(OpenTrouble.EMPTY, "no pictures inside")
            val info = zip.entries.firstOrNull { it.name.substringAfterLast('/').equals(COMIC_INFO, ignoreCase = true) && it.size < 1_000_000 }
                ?.let { runCatching { readComicInfo(zip.read(it).decodeToString()) }.getOrNull() }
            return OpenChapter(pagesOf(pages) { it.name }, zip.cut, info, owner = zip)
        } catch (e: Throwable) {
            zip.close()
            throw e
        }
    }

    private fun bytesOf(uri: Uri): ChannelBytes {
        if (uri.scheme == "file") {
            val file = RandomAccessFile(File(uri.path.orEmpty()), "r")
            return ChannelBytes(file.channel, file)
        }
        val descriptor = resolver.openFileDescriptor(uri, "r") ?: throw FileNotFoundException(uri.toString())
        val stream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
        val channel = stream.channel
        val seekable = descriptor.statSize > 0 && runCatching { channel.size() > 0 && channel.position(0) != null }.getOrDefault(false)
        if (seekable) return ChannelBytes(channel, stream)

        // Some storage apps only hand out a stream from start to end. Keep a copy while the chapter is open.
        val copy = File.createTempFile("chapter", null, context.cacheDir)
        val file = RandomAccessFile(copy, "rw")
        // Without its name it takes no space once it is closed, also when Android ends the app in the middle.
        copy.delete()
        fun close() {
            file.close()
            copy.delete()
        }
        try {
            stream.use { it.copyTo(Channels.newOutputStream(file.channel)) }
            return ChannelBytes(file.channel, ::close)
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private fun openDownload(place: String): OpenChapter {
        val pages = downloads(place)
        if (pages.none { it.file != null }) throw FileNotFoundException(place)
        return OpenChapter(pages.mapIndexed { i, page -> if (page.file == null) Slot.Missing(i + 1) else Slot.File(i + 1, pageOf(place, i, page.file)) }, cut = false, info = null, owner = {})
    }

    /**
     * The first pages of a chapter that isn't whole yet, up to the first one that is still on its way. One that takes
     * much longer than those after it doesn't hold them up, and neither does one that its source has lost. Whoever has
     * jumped ahead reads on from the page they [wanted], and all before it are late. What was [shown] once stays.
     */
    fun arriving(place: String, wanted: Int = 0, shown: Int = 0): Arriving {
        val all = downloads(place)
        val last = all.indexOfLast { it.file != null }
        val sure = maxOf(shown, wanted.takeIf { at -> all.getOrNull(at)?.let { it.file != null || it.isGone } == true } ?: 0)
        val here = all.withIndex().takeWhile { (i, page) -> i < sure || page.file != null || page.isGone || last - i >= PASSED }.map { it.value }
        val slots = here.mapIndexed { i, page -> if (page.file == null) Slot.Missing(i + 1) else Slot.File(i + 1, pageOf(place, i, page.file)) }
        return Arriving(slots, here.indices.filterTo(HashSet()) { here[it].file == null && !here[it].isGone }, all.size)
    }

    /** A page moves once, when its chapter becomes whole. Then the file is somewhere else, and the page is the same. */
    fun pageOf(place: String, index: Int, file: File): PageFile = object : PageFile {
        override val name = file.name
        override fun read() = stream { it.whole(it.available().toLong(), LARGEST_PAGE) }
        override fun head(count: Int) = stream { it.upTo(count) }
        private fun <T> stream(read: (InputStream) -> T): T = try {
            FileInputStream(file).use(read)
        } catch (e: FileNotFoundException) {
            val now = downloads(place).getOrNull(index)?.file?.takeIf { it != file } ?: throw e
            FileInputStream(now).use(read)
        }
    }

    private fun openFolder(uri: Uri): OpenChapter {
        var whole = true
        val files = if (uri.scheme == "file") {
            File(uri.path.orEmpty()).listFiles()?.map { Item(it.name, Doc(Uri.fromFile(it).toString(), it.length())) } ?: throw FileNotFoundException(uri.toString())
        } else {
            children(uri, DocumentsContract.getDocumentId(uri)).also { whole = it.whole }.list.filter { !it.isFolder }.map { Item(it.name, Doc(it.uri.toString(), it.bytes)) }
        }
        val pages = files.filter { isImageFile(it.name) }.map { file ->
            object : PageFile {
                override val name = file.name
                override fun read() = readPicture(file.ref)
                override fun head(count: Int) = stream(Uri.parse(file.ref.uri)).use { it.upTo(count) }
            }
        }
        if (pages.isEmpty() && whole) throw OpenException(OpenTrouble.EMPTY, "no pictures inside")
        return OpenChapter(pagesOf(pages) { it.name }, cut = false, info = null, whole = whole, owner = {})
    }

    fun readPicture(doc: Doc): ByteArray = stream(Uri.parse(doc.uri)).use { it.whole(doc.bytes, LARGEST_PAGE) }.also {
        // The same as with a ZIP. The card is asked once more, because the picture may be another one by now.
        if (it.size < doc.bytes && checkPage(it) !is PageCheck.Whole && it.size < sizeOf(Uri.parse(doc.uri))) throw IOException("only a part of it arrived")
    }

    private fun stream(uri: Uri): InputStream = try {
        if (uri.scheme == "file") FileInputStream(uri.path.orEmpty()) else resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
    } catch (e: RuntimeException) {
        // Android's own storage says "illegal argument" for a file that is gone, and others have their own ways.
        throw FileNotFoundException(uri.toString()).apply { initCause(e) }
    }

    private class Child(val uri: Uri, val id: String, val name: String, val isFolder: Boolean, val bytes: Long)

    /** [whole] is false while a storage app still loads the rest, as some do for a folder on a server, or if it couldn't. */
    private class Children(val list: List<Child>, val whole: Boolean, val failed: Boolean)

    private fun children(tree: Uri, id: String): Children = try {
        list(tree, id)
    } catch (e: RuntimeException) {
        // For a folder that was renamed or deleted a moment ago, Android says "illegal argument".
        throw FileNotFoundException(id).apply { initCause(e) }
    }

    private fun list(tree: Uri, id: String): Children {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
        val cursor = resolver.query(uri, columns, null, null, null) ?: throw FileNotFoundException(uri.toString())
        return cursor.use {
            val list = buildList {
                while (it.moveToNext()) {
                    val child = it.getString(0) ?: continue
                    val name = it.getString(1) ?: continue
                    add(Child(DocumentsContract.buildDocumentUriUsingTree(tree, child), child, name, it.getString(2) == Document.MIME_TYPE_DIR, if (it.isNull(3)) -1 else it.getLong(3)))
                }
            }
            val failed = it.extras?.getString(DocumentsContract.EXTRA_ERROR) != null
            Children(list, whole = !failed && it.extras?.getBoolean(DocumentsContract.EXTRA_LOADING) != true, failed)
        }
    }

    /** [whole] is false if there may be more than what is in [folder]. */
    class Walked(val folder: Folder<Doc>, val whole: Boolean)

    /** Everything in a folder that was picked, a few folders deep. [found] hears how many files there are so far. */
    fun walk(tree: Uri, found: (Int) -> Unit = {}): Walked {
        var count = 0
        var whole = true
        fun visit(id: String, name: String, uri: Uri, depth: Int): Folder<Doc> {
            val children = children(tree, id)
            if (children.failed && depth == 0) throw IOException("$name can't be reached")
            val (folders, files) = children.list.filter { !it.name.startsWith(".") }.partition { it.isFolder }
            count += files.size
            found(count)
            val enough = count > MOST_FILES
            if (!children.whole || enough && folders.isNotEmpty()) whole = false
            // Of the pictures only the first one, or a large shelf would need more memory than there is.
            val (pictures, others) = files.partition { isImageFile(it.name) }
            val first = pictures.minWithOrNull { a, b -> NaturalOrder.compare(a.name, b.name) }
            val bytes = if (children.whole && files.none { it.bytes < 0 }) files.sumOf { it.bytes } else -1
            return Folder(
                name, Doc(uri.toString(), bytes),
                if (depth >= DEEPEST || enough) emptyList() else folders.mapNotNull {
                    try {
                        visit(it.id, it.name, it.uri, depth + 1)
                    } catch (_: IOException) {
                        // Another app may have renamed it since the list was made, as downloaders do. The rest is still good.
                        whole = false
                        null
                    }
                },
                (listOfNotNull(first) + others).map { Item(it.name, Doc(it.uri.toString(), it.bytes)) },
                pictures.size,
            )
        }
        val id = DocumentsContract.getTreeDocumentId(tree)
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        val folder = visit(id, folderName(tree), root, 0)
        return Walked(folder, whole)
    }

    fun nameOf(uri: Uri): String? {
        if (uri.scheme == "file") return uri.lastPathSegment
        return runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
    }

    /** Of a folder that somebody has picked. */
    fun folderName(tree: Uri): String = runCatching { nameOf(DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))) }.getOrNull() ?: "Comics"

    fun sizeOf(uri: Uri): Long = if (uri.scheme == "file") File(uri.path.orEmpty()).length() else runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else 0 }
    }.getOrNull() ?: 0

    /** Whether a file is still where it was. Asks for its name only, so it is quick. */
    fun isThere(place: String): Boolean = Uri.parse(place).let { uri ->
        if (uri.scheme == "file") File(uri.path.orEmpty()).exists() else nameOf(uri) != null
    }

    /**
     * Whether a picked folder that has no list any more was deleted or renamed. False if its memory card is out, and for
     * storage apps that can't tell.
     */
    fun isDeleted(tree: Uri): Boolean {
        if (tree.authority != "com.android.externalstorage.documents") return false
        val volume = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrNull()?.substringBefore(':') ?: return false
        val storage = context.getSystemService(StorageManager::class.java) ?: return false
        return storage.storageVolumes.any {
            // "home" is what older versions call the Documents folder.
            val isIt = if (it.isPrimary) volume == "primary" || volume == "home" else volume.equals(it.uuid, ignoreCase = true)
            isIt && (it.state == Environment.MEDIA_MOUNTED || it.state == Environment.MEDIA_MOUNTED_READ_ONLY)
        }
    }

    /** Whether a file that isn't in this folder was deleted or moved, and isn't only out of reach for now. A folder that has a list right now has all of them in it. */
    fun hasAll(tree: Uri): Boolean = try {
        children(tree, DocumentsContract.getTreeDocumentId(tree)).whole
    } catch (_: FileNotFoundException) {
        isDeleted(tree)
    }

    /** The same for a file that was picked by itself. Its storage app only says that it can't find it. */
    fun wouldHave(file: Uri): Boolean = file.scheme == "file" || runCatching { isDeleted(DocumentsContract.buildTreeDocumentUri(file.authority, DocumentsContract.getDocumentId(file))) }.getOrDefault(false)

    /** Whether [new] is the comic at [place] again, this time with pages that were missing or damaged. */
    fun isRepairOf(place: Uri, new: File): Boolean = try {
        Zip.open(bytesOf(place)).use { old -> Zip.open(bytesOf(Uri.fromFile(new))).use { old.isMostlyIn(it) } }
    } catch (_: IOException) {
        false
    }

    /** The copies of what other apps have handed over. Half of one, from when the app ended in the middle, goes before anything new comes. */
    val opened: File by lazy {
        File(context.filesDir, "opened").apply {
            mkdirs()
            listFiles { file -> file.extension == "part" }?.forEach { it.delete() }
        }
    }

    /**
     * Keeps a copy of a file that another app only lends for a moment, such as one opened from a mail.
     *
     * Two comics can have the same file name. The second one gets another name, unless [mayReplace] says that the first
     * one is of no use beside the new one.
     */
    suspend fun keepCopy(uri: Uri, name: String, onBytes: (Long) -> Unit = {}, mayReplace: suspend (place: Uri, new: File) -> Boolean): Copied {
        val folder = opened
        var safe = name.withoutComicEnding().map { if (it in "/\\:*?\"<>|" || it.code < 32) '_' else it }.joinToString("").trim()
            // With a dot in front it would be a hidden file.
            .trimStart('.', ' ').ifEmpty { "Comic" }
        // An emoji is two of these, and half of one makes no name.
        while (safe.toByteArray().size > LONGEST_NAME) safe = safe.dropLast(if (safe.last().isLowSurrogate()) 2 else 1)
        val part = File.createTempFile("copy", ".part", folder)
        try {
            stream(uri).use { from -> part.outputStream().use { from.copyTo(it, onBytes) } }
            open(Kind.ZIP, Uri.fromFile(part).toString()).close()
            for (i in 1..1000) {
                val target = File(folder, if (i == 1) "$safe.cbz" else "$safe ($i).cbz")
                val place = Uri.fromFile(target)
                if (target.exists()) {
                    if (part.hasSameBytesAs(target)) return Copied(place, target.name, isNew = false)
                    if (!mayReplace(place, part)) continue
                }
                if (part.renameTo(target) || (target.delete() && part.renameTo(target))) return Copied(place, target.name, isNew = true)
                break
            }
            throw IOException("can't write $safe")
        } finally {
            part.delete()
        }
    }

    /** It ends as soon as nobody wants it any more, and before the phone is full. Not every app says how large the file is. */
    private suspend fun InputStream.copyTo(to: OutputStream, onBytes: (Long) -> Unit) {
        val block = ByteArray(65_536)
        var all = 0L
        var looked = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            if (all - looked >= LOOKS) {
                if (free() < SPARE) throw FullPhoneException()
                looked = all
            }
            val count = read(block)
            if (count < 0) return
            to.write(block, 0, count)
            all += count
            onBytes(all)
        }
    }

    class Copied(val place: Uri, val name: String, val isNew: Boolean)

    /** Whether the file at [place] is the one that Yomu has made a [copy] of, byte for byte. */
    fun isSame(place: String, copy: String): Boolean = try {
        stream(Uri.parse(place)).use { a -> stream(Uri.parse(copy)).use { b -> hasSameBytes(a, b) } }
    } catch (_: IOException) {
        false
    }

    fun drop(copy: String) {
        File(Uri.parse(copy).path.orEmpty()).delete()
    }

    private fun File.hasSameBytesAs(other: File): Boolean =
        length() == other.length() && inputStream().use { a -> other.inputStream().use { b -> hasSameBytes(a, b) } }

    private fun hasSameBytes(a: InputStream, b: InputStream): Boolean {
        while (true) {
            val block = a.upTo(65_536)
            if (!block.contentEquals(b.upTo(65_536))) return false
            if (block.size < 65_536) return true
        }
    }

    private companion object {
        /** So many pages after it have come, and one that is still missing is late. They come two at a time, in their order. */
        const val PASSED = 4
        const val DEEPEST = 5

        /** After so many bytes of a copy it looks how much is still free, and leaves so many for everything else on the phone. */
        const val LOOKS = 4L shl 20
        const val SPARE = 20_000_000L
        const val MOST_FILES = 500_000

        /** In bytes. The phone takes 255, and a Korean letter has three. */
        const val LONGEST_NAME = 200

        /** Two are checked at once, and the app needs memory for more than that. */
        val LARGEST_PAGE = (Runtime.getRuntime().maxMemory() / 5).coerceIn(16L shl 20, 64L shl 20)
    }
}

/** The phone has no room for a file that another app hands over. */
class FullPhoneException : IOException("no room left")

/** All of it, but not more than [most]. [expected] is how much it should be, so that the memory is set aside only once. */
fun InputStream.whole(expected: Long, most: Long): ByteArray {
    if (expected > most) throw ZipException(ZipTrouble.TOO_BIG, "$expected bytes")
    val start = upTo(if (expected > 0) expected.toInt() else 65_536)
    val next = read()
    if (next < 0) return start
    val out = ByteArrayOutputStream(start.size * 2).apply {
        write(start)
        write(next)
    }
    val block = ByteArray(65_536)
    while (true) {
        val n = read(block)
        if (n < 0) return out.toByteArray()
        out.write(block, 0, n)
        if (out.size() > most) throw ZipException(ZipTrouble.TOO_BIG, "more than $most bytes")
    }
}

fun InputStream.upTo(count: Int): ByteArray {
    val out = ByteArray(count)
    var done = 0
    while (done < count) {
        val n = read(out, done, count - done)
        if (n < 0) break
        done += n
    }
    return if (done == count) out else out.copyOf(done)
}
