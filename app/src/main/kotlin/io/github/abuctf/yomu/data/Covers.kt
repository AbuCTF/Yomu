package io.github.abuctf.yomu.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import androidx.collection.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.applyCanvas
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import yomu.comic.MOST_PIXELS

/** Small pictures that Yomu makes for itself: a cover for each series, and the place where you stopped reading. */
class Covers(context: Context) {
    private val folder = File(context.filesDir, "covers")
    private val memory = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    private val saves = MutableStateFlow(0)

    /** Goes up when the picture of a place was saved. That is a moment after the place itself. */
    val scenes: StateFlow<Int> = saves

    fun cover(seriesId: Long) = File(folder, "$seriesId.webp")
    fun scene(seriesId: Long) = File(folder, "$seriesId-scene.webp")

    /** Two wide to three high, from the top of the page: that is where a title page has its picture. If the page is to stay [whole], it is all there, with nothing around it. */
    fun saveCover(seriesId: Long, page: ByteArray, whole: Boolean = false): Boolean = if (whole) saveWhole(cover(seriesId), page, 480, 720) else save(cover(seriesId), page, 2 / 3f, width = 480) { 0 }

    /** The part of the page that was on the screen. */
    fun saveScene(seriesId: Long, page: ByteArray, inPage: Double): Boolean =
        save(scene(seriesId), page, 328 / 151f, width = 720) { rows -> (inPage * rows).toInt() }.also { saves.value++ }

    private fun save(file: File, page: ByteArray, shape: Float, width: Int, middle: (Int) -> Int): Boolean = small(file, page) { region ->
        val rows = minOf(region.height, (region.width / shape).toInt())
        // A page wider than the shape loses its sides, a taller one its bottom.
        val columns = minOf(region.width, (rows * shape).toInt())
        val top = (middle(region.height) - rows / 2).coerceIn(0, region.height - rows)
        val left = (region.width - columns) / 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (columns / (inSampleSize * 2) >= width) inSampleSize *= 2
        }
        val cut = region.decodeRegion(Rect(left, top, left + columns, top + rows), options)
        if (cut.width > width) cut.scale(width, (width / shape).toInt()) else cut
    }

    private fun saveWhole(file: File, page: ByteArray, width: Int, height: Int): Boolean = small(file, page) { region ->
        val fit = minOf(width / region.width.toFloat(), height / region.height.toFloat())
        val options = BitmapFactory.Options().apply {
            inSampleSize = 1
            while (fit * inSampleSize * 2 <= 1) inSampleSize *= 2
        }
        val all = region.decodeRegion(Rect(0, 0, region.width, region.height), options)
        val (wide, high) = region.width * fit to region.height * fit
        createBitmap(width, height).applyCanvas {
            val (left, top) = (width - wide) / 2 to (height - high) / 2
            drawBitmap(all, null, RectF(left, top, left + wide, top + high), Paint(Paint.FILTER_BITMAP_FLAG))
        }
    }

    private fun small(file: File, page: ByteArray, make: (BitmapRegionDecoder) -> Bitmap): Boolean = try {
        val region = decoder(page)
        if (region.width.toLong() * region.height > MOST_PIXELS) return false
        val small = make(region)
        region.recycle()
        folder.mkdirs()
        val part = File(folder, "${file.name}.part")
        @Suppress("DEPRECATION")
        val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        part.outputStream().use { small.compress(format, 82, it) }
        // Android replaces the old one in one step. Where that isn't possible, the old one goes first.
        part.renameTo(file) || (file.delete() && part.renameTo(file))
    } catch (_: OutOfMemoryError) {
        false
    } catch (_: Exception) {
        // No cover is a small loss. The series shows its name instead.
        false
    }

    private fun decoder(page: ByteArray): BitmapRegionDecoder {
        @Suppress("DEPRECATION")
        val made = if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(page, 0, page.size) else BitmapRegionDecoder.newInstance(page, 0, page.size, false)
        return requireNotNull(made)
    }

    fun forget(seriesId: Long) {
        cover(seriesId).delete()
        scene(seriesId).delete()
    }

    fun inMemory(file: File, version: Any): ImageBitmap? = memory["$file $version"]

    suspend fun load(file: File, version: Any): ImageBitmap? = memory["$file $version"] ?: withContext(Dispatchers.IO) {
        BitmapFactory.decodeFile(file.path)?.asImageBitmap()?.also { memory.put("$file $version", it) }
    }
}

/** The picture, or null while it loads or if there is none. */
@Composable
fun Covers.picture(file: File, version: Any): ImageBitmap? {
    val picture by produceState(inMemory(file, version), file, version) { value = load(file, version) }
    return picture
}
