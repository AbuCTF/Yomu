package io.github.abuctf.yomu

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import org.robolectric.Robolectric
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Stands in for the storage app of a phone. It shows [folder] the way Android's own one shows a memory card.
 *
 * Not a DocumentsProvider, because Robolectric asks for lists in a way that those refuse. The addresses are the same.
 */
class TestStorage : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    private fun file(id: String) = File(folder, id.removePrefix("root").removePrefix("/"))

    private fun row(cursor: MatrixCursor, id: String) {
        val file = file(id)
        if (!file.exists()) throw FileNotFoundException(id)
        cursor.newRow().add(Document.COLUMN_DOCUMENT_ID, id).add(Document.COLUMN_DISPLAY_NAME, if (id == "root") folder.name else file.name)
            .add(Document.COLUMN_MIME_TYPE, if (file.isDirectory) Document.MIME_TYPE_DIR else "application/octet-stream").add(Document.COLUMN_SIZE, if (sizeless) null else file.length())
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor? {
        val id = DocumentsContract.getDocumentId(uri)
        val cursor = MatrixCursor(projection ?: ALL)
        if (uri.lastPathSegment == "children") waitFor(id)
        if (uri.lastPathSegment == "children" && id == vanished) throw IllegalArgumentException("Failed to determine if $id is child of root")
        // The same as on a phone: what isn't there has no list.
        if (uri.lastPathSegment == "children") {
            val files = (file(id).listFiles() ?: return null).filter { "$id/${it.name}" !in moved }
            val shown = if (slow > 0) files.take(slowFiles) else files
            shown.forEach { row(cursor, "$id/${it.name}") }
            if (slow > 0) {
                slow--
                cursor.extras = Bundle().apply { putBoolean(DocumentsContract.EXTRA_LOADING, true) }
                return cursor
            }
        }
        else if (file(id).exists() && id !in moved) row(cursor, id) else return null
        cursor.extras = Bundle().apply {
            if (loading) putBoolean(DocumentsContract.EXTRA_LOADING, true)
            if (failing) putString(DocumentsContract.EXTRA_ERROR, "The server doesn't answer")
        }
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        waitFor(DocumentsContract.getDocumentId(uri))
        val file = file(DocumentsContract.getDocumentId(uri))
        // Not a FileNotFoundException. A phone looks first whether the file is in the picked folder, and fails at that.
        if (!file.exists() || DocumentsContract.getDocumentId(uri) in moved) throw IllegalArgumentException("Failed to determine if $uri is child of root")
        opened += file.name
        while (notYet?.let { it in file.name } == true) Thread.sleep(10)
        if (!endsEarly.remove(file.name)) return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val half = File.createTempFile("half", null)
        half.writeBytes(file.readBytes().let { it.copyOf(it.size / 2) })
        return ParcelFileDescriptor.open(half, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    companion object {
        private val ALL = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
        private const val AUTHORITY = "io.github.abuctf.yomu.test.storage"
        lateinit var folder: File

        /** Lists are not complete yet, as with a folder on a server. */
        var loading = false

        /** This many lists are asked for before one is complete. Until then they only have [slowFiles] files. */
        var slow = 0
        var slowFiles = 0

        /** Lists come without sizes. */
        var sizeless = false

        /** Lists come with an error, as when a server doesn't answer. */
        var failing = false

        /** This folder was renamed a moment after it was in the list. */
        var vanished: String? = null

        /** The next time one of these files is opened, the connection is lost after half of it. */
        val endsEarly: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())

        /** The list of this folder, or what is in this file, only comes when a test lets it go, as with a large folder or a slow server. */
        @Volatile var held: String? = null
        @Volatile var heldToo: String? = null

        private fun waitFor(id: String) {
            while (id == held || id == heldToo) Thread.sleep(5)
        }

        /** Every file that was asked for, in that order. */
        val opened: MutableList<String> = java.util.concurrent.CopyOnWriteArrayList()

        /** Files with this in their name can be asked for, but they don't come yet, as when a storage app has to fetch them first. */
        @Volatile var notYet: String? = null

        private val moved: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

        /** Moves a file that may be open. Windows doesn't allow that, a phone does. So it is copied, and the old one isn't shown any more. */
        fun move(from: String, to: String) {
            File(folder, from).copyTo(File(folder, to))
            moved += "root/$from"
        }

        /** Puts [folder] on the phone and gives back the address that the folder picker would give. */
        fun show(folder: File): Uri {
            this.folder = folder
            loading = false
            failing = false
            slow = 0
            sizeless = false
            vanished = null
            held = null
            heldToo = null
            endsEarly.clear()
            opened.clear()
            notYet = null
            moved.clear()
            Robolectric.buildContentProvider(TestStorage::class.java).create(
                ProviderInfo().apply {
                    authority = AUTHORITY
                    exported = true
                    grantUriPermissions = true
                },
            )
            return DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root")
        }

        /** The address of a folder in [folder], if somebody picks only that one. */
        fun tree(path: String): Uri = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root/$path")

        fun file(tree: Uri, path: String): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, "root/$path")
    }
}

/** The comics that scripts/DrawSamples.java draws. */
val samples = File("../samples").canonicalFile

fun sample(name: String): ByteArray = samples.walk().first { it.name.contains(name) }.readBytes()

/** The pages of one of the samples. */
fun samplePages(name: String): List<ByteArray> = java.util.zip.ZipInputStream(sample(name).inputStream()).use { zip ->
    generateSequence { zip.nextEntry }.filter { it.name.endsWith(".jpg") }.map { zip.readBytes() }.toList()
}

fun File.putCbz(name: String, vararg pages: Pair<String, ByteArray>): File = File(this, name).apply {
    parentFile!!.mkdirs()
    val bytes = ByteArrayOutputStream()
    ZipOutputStream(bytes).use { zip ->
        for ((page, content) in pages) {
            // Always the same time. Otherwise the same pages make another file two seconds later.
            zip.putNextEntry(ZipEntry(page).apply { time = 1_700_000_000_000 })
            zip.write(content)
            zip.closeEntry()
        }
    }
    writeBytes(bytes.toByteArray())
}

fun numbered(pages: List<ByteArray>): Array<Pair<String, ByteArray>> = pages.mapIndexed { i, page -> "%03d.jpg".format(i + 1) to page }.toTypedArray()

/** Runs a test that waits for things. JUnit wants a function that gives nothing back. */
fun test(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit): Unit = kotlinx.coroutines.runBlocking { block() }

/** A page with nothing on it, of any size. */
fun blank(width: Int, height: Int): ByteArray = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888).jpeg()
fun android.graphics.Bitmap.jpeg(): ByteArray = ByteArrayOutputStream().also { compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
