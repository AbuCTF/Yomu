package io.github.abuctf.yomu.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import androidx.core.graphics.createBitmap
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import yomu.comic.ImageSize
import yomu.comic.ZipException
import yomu.comic.shownHeight

/**
 * All pages of a chapter below each other, very small. Whoever scrolls faster than the phone can read sees this, soft, and never an empty
 * screen. [tops] is where each page begins, in rows, and one longer than the pages. One that couldn't be read has no rows. Each of the
 * [pieces] is [HIGH] rows, and the last one is what is left. They can have been read at half their size, or less.
 */
class SoftCopy(private val tops: IntArray, val pieces: List<Bitmap>) {
    val bytes: Long = pieces.sumOf { it.allocationByteCount.toLong() }

    /** How many rows are in one of the pieces, however large it was read. */
    fun rowsIn(piece: Int): Int = minOf(HIGH, tops.last() - piece * HIGH)

    /** Null if there is nothing of this page. */
    fun rowsOf(page: Int): IntRange? = if (page in 0 until tops.size - 1 && tops[page + 1] > tops[page]) tops[page] until tops[page + 1] else null

    companion object {
        const val WIDE = 100
        const val HIGH = 2048
    }
}

/** The small copies of the chapters on this phone, one file for each. Nothing needs them: without one, a page that isn't there yet is dark. */
class SoftCopies(private val folder: File, private val free: () -> Long = { folder.apply { mkdirs() }.usableSpace }) {
    private val count = MutableStateFlow(0)

    /** Goes up with each one that was made. */
    val made: StateFlow<Int> = count.asStateFlow()

    @Volatile private var movedAt = System.nanoTime() - STILL

    /** Pages move right now, and the phone has nothing to spare. */
    fun moves() {
        movedAt = System.nanoTime()
    }

    private suspend fun waitForRest() {
        while (System.nanoTime() - movedAt < STILL) delay(200)
    }

    private fun file(chapterId: Long) = File(folder, "$chapterId.soft")

    /** One byte for each time that somebody has begun with it. Android's own decoder can end the app, and then nobody is left to say so. */
    private fun begun(chapterId: Long) = File(folder, "$chapterId.begun")

    /** It is there, or never will be. */
    fun isDone(chapterId: Long): Boolean = file(chapterId).exists() || begun(chapterId).length() >= 3

    /** No copy is made of this one. */
    fun leaveOut(chapterId: Long) {
        try {
            write(chapterId, IntArray(0), emptyList())
        } catch (_: IOException) {
            // Then it is tried after all, and three times at most.
        }
    }

    fun forget(chapterId: Long) {
        file(chapterId).delete()
        begun(chapterId).delete()
    }

    /** All others go. */
    fun keepOnly(chapterIds: Collection<Long>) {
        val files = folder.listFiles().orEmpty().ifEmpty { return }
        val ids = chapterIds.toHashSet()
        for (file in files) if (file.name.substringBefore('.').toLongOrNull() !in ids) file.delete()
    }

    /** Asked before a chapter is opened for its copy. Without room that would be for nothing, and there can be thousands of them. */
    fun hasRoom(): Boolean = free() >= SPARE

    /** Page after page, and it waits before each for as long as somebody scrolls. Null is a page that isn't there. Throws if the phone has no room for it. */
    suspend fun make(chapterId: Long, pages: List<(() -> ByteArray)?>) {
        folder.mkdirs()
        if (!hasRoom()) throw IOException("hardly any room is left")
        begun(chapterId).appendBytes(ByteArray(1))
        val tops = IntArray(pages.size + 1)
        val pieces = ArrayList<ByteArray>()
        val piece = createBitmap(SoftCopy.WIDE, SoftCopy.HIGH, Bitmap.Config.RGB_565)
        val canvas = Canvas(piece)
        for ((i, page) in pages.withIndex()) {
            waitForRest()
            val (small, high) = page?.let(::small) ?: (null to 0)
            tops[i + 1] = tops[i] + high
            if (small == null) continue
            var from = tops[i]
            while (from < tops[i + 1]) {
                val above = pieces.size * SoftCopy.HIGH
                canvas.drawBitmap(small, null, RectF(0f, (tops[i] - above).toFloat(), SoftCopy.WIDE.toFloat(), (tops[i + 1] - above).toFloat()), smooth)
                from = minOf(tops[i + 1], above + SoftCopy.HIGH)
                if (from == above + SoftCopy.HIGH) {
                    pieces += piece.written()
                    canvas.drawColor(Color.BLACK)
                }
            }
        }
        val rest = tops.last() - pieces.size * SoftCopy.HIGH
        if (rest > 0) pieces += Bitmap.createBitmap(piece, 0, 0, SoftCopy.WIDE, rest).written()
        write(chapterId, tops, pieces)
        begun(chapterId).delete()
        count.value++
    }

    private fun write(chapterId: Long, tops: IntArray, pieces: List<ByteArray>) {
        folder.mkdirs()
        val part = File(folder, "$chapterId.part")
        try {
            DataOutputStream(part.outputStream().buffered()).use { out ->
                out.writeInt(VERSION)
                out.writeInt(tops.size)
                tops.forEach(out::writeInt)
                out.writeInt(pieces.size)
                for (piece in pieces) {
                    out.writeInt(piece.size)
                    out.write(piece)
                }
            }
            if (!part.renameTo(file(chapterId))) throw IOException("no room for ${part.name}")
        } finally {
            part.delete()
        }
    }

    /** Not larger in memory than [most] bytes. A very long chapter is only half as sharp. */
    fun read(chapterId: Long, most: Long): SoftCopy? = try {
        DataInputStream(file(chapterId).inputStream().buffered()).use { from ->
            if (from.readInt() != VERSION) return null
            val tops = IntArray(from.readInt()) { from.readInt() }
            if (tops.size < 2 || tops.last() == 0) return null
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
                inSampleSize = 1
                while (tops.last() * 2L * SoftCopy.WIDE / inSampleSize / inSampleSize > most) inSampleSize *= 2
            }
            SoftCopy(tops, List(from.readInt()) {
                val piece = ByteArray(from.readInt()).also(from::readFully)
                BitmapFactory.decodeByteArray(piece, 0, piece.size, options) ?: return null
            })
        }
    } catch (_: IOException) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    /** The page, not much wider than the copy, and how many rows it gets in there. Null if Android can't show it. */
    private fun small(page: () -> ByteArray): Pair<Bitmap, Int>? {
        val bytes = try {
            page()
        } catch (_: ZipException) {
            return null
        }
        var high = 0
        val small = decoded(bytes) { region ->
            high = shownHeight(ImageSize(region.width, region.height), SoftCopy.WIDE)
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
                inSampleSize = 1
                while (region.width / (inSampleSize * 2) >= SoftCopy.WIDE) inSampleSize *= 2
            }
            region.decodeRegion(Rect(0, 0, region.width, region.height), options)
        } ?: return null
        return small to high
    }

    private fun Bitmap.written(): ByteArray = ByteArrayOutputStream().also {
        @Suppress("DEPRECATION")
        compress(if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP, 50, it)
    }.toByteArray()

    private companion object {
        const val VERSION = 1

        /** So long after the last movement nobody scrolls any more. In billionths of a second. */
        const val STILL = 1_000_000_000L

        /** The last room on a phone is for chapters and for everything else, so this is far above what is free when downloads stop, or when Yomu removes chapters to make room. */
        const val SPARE = 1_000_000_000L
        val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    }
}
