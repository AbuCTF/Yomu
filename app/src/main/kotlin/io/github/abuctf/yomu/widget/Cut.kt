package io.github.abuctf.yomu.widget

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import androidx.core.graphics.applyCanvas
import androidx.core.graphics.createBitmap
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.downloads.download
import java.io.File
import java.text.BreakIterator
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import yomu.comic.Stretch
import yomu.comic.stretchOf

/**
 * The chapter as a square of [size] pixels with round corners, for what is said outside of the app. While it arrives, it has no
 * picture of its own yet, and the best art of its first pages stands in, then the comic's. Null if there is nothing to show.
 */
suspend fun Graph.squareOf(series: Series, chapter: Chapter?, size: Int): Bitmap? = withContext(Dispatchers.IO) {
    val covers = library.covers
    if (library.origin(series.id).first()?.mayCrop == false) return@withContext wholeOf(covers.cover(series.id), size, size)?.let { square(size, it, series.light.shine().page) }
    val picture = chapter?.let { covers.chapter(it.id) }?.let { cutOut(it, size, size, 0.5f) }
        ?: chapter?.download?.let { downloads.pages(chapter.place).take(3).mapNotNull { page -> page.file } }?.let { bestOf(it, size) }
        ?: cutOut(covers.scene(series.id), size, size, 0.35f) ?: cutOut(covers.cover(series.id), size, size, 0.3f)
    picture?.let { square(size, it, ground = null) }
}

/** The comic as a picture for an icon of [size] pixels. The home screen cuts its own shape out of that, so one that may not be cut stands in the middle of its light, small enough to stay whole. */
internal fun Graph.iconOf(row: SeriesRow, size: Int): Bitmap {
    val covers = library.covers
    val id = row.series.id
    val picture = if (row.mayCrop) cutOut(covers.cover(id), size, size, 0.3f) ?: cutOut(covers.scene(id), size, size, 0.35f) else wholeOf(covers.cover(id), size / 2, 1)
    val shine = row.series.light.shine()
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    return createBitmap(size, size).applyCanvas {
        drawColor(shine.page)
        if (picture == null) {
            paint.apply { color = shine.lamp; textSize = size * 0.36f; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
            // An emoji or a letter with a sign on it is more than one of what a text is made of.
            val first = row.series.title.trim().let { title -> BreakIterator.getCharacterInstance().apply { setText(title) }.run { next().takeIf { it > 0 }?.let { title.substring(0, it) } } }.orEmpty()
            drawText(first.uppercase(), size / 2f, size / 2f - (paint.ascent() + paint.descent()) / 2, paint)
            return@applyCanvas
        }
        // Every shape that Android knows leaves a circle in the middle of it, with 66 of the 108 parts.
        val fit = if (row.mayCrop) size / picture.width.toFloat() else size * 66 / 108 / hypot(picture.width.toFloat(), picture.height.toFloat())
        val (left, top) = (size - picture.width * fit) / 2 to (size - picture.height * fit) / 2
        drawBitmap(picture, null, RectF(left, top, size - left, size - top), paint)
    }
}

/** Without a [ground] it fills the square. With one it stands in the middle as it is, and small enough that the round corners take nothing off it. */
private fun square(size: Int, picture: Bitmap, ground: Int?): Bitmap = createBitmap(size, size).applyCanvas {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    clipPath(Path().apply { addRoundRect(0f, 0f, size.toFloat(), size.toFloat(), size / 6f, size / 6f, Path.Direction.CW) })
    if (ground != null) drawColor(ground)
    val (short, long) = minOf(picture.width, picture.height) to maxOf(picture.width, picture.height).toFloat()
    val fit = if (ground == null) size / short.toFloat() else minOf(size / long, size * 2 / 3f / short)
    val (left, top) = (size - picture.width * fit) / 2 to (size - picture.height * fit) / 2
    drawBitmap(picture, null, RectF(left, top, size - left, size - top), paint)
}

/** A square of the page that has the most art. */
private fun bestOf(pages: List<File>, size: Int): Bitmap? =
    pages.mapNotNull { page -> artOf(page, 1f)?.let { page to it } }.maxByOrNull { it.second.room }?.let { (page, art) -> cutOut(page, size, size, art.middle) }

/** Where the best art of this [shape] is on a page. */
internal fun artOf(page: File, shape: Float): Stretch? {
    val copy = wholeOf(page, 100, 1) ?: return null
    val pixels = IntArray(copy.width * copy.height).also { copy.getPixels(it, 0, copy.width, 0, 0, copy.width, copy.height) }
    return stretchOf(pixels, copy.width, shape)
}

/** How much of a page is only paper to the left and right of what is drawn, as a part of its width. Taken from the narrower one, so that the middle stays where it is. */
internal fun sidesOf(page: File): Float {
    val copy = wholeOf(page, 200, 1) ?: return 0f
    val pixels = IntArray(copy.width * copy.height).also { copy.getPixels(it, 0, copy.width, 0, 0, copy.width, copy.height) }
    fun isPaper(x: Int) = (0 until copy.height).count { y -> pixels[y * copy.width + x].let { minOf(it shr 16 and 0xFF, it shr 8 and 0xFF, it and 0xFF) < 235 } } * 50 < copy.height
    val most = copy.width / 8
    val sides = minOf((0 until most).firstOrNull { !isPaper(it) } ?: most, (0 until most).firstOrNull { !isPaper(copy.width - 1 - it) } ?: most)
    // One more, because the last one can be half paper and half picture.
    return if (sides == 0) 0f else (sides + 1f) / copy.width
}

/** As much of a picture as has the shape of [width] by [height] pixels, and hardly more of them. [middle] is how far down that is, from 0 to 1, and [sides] is what stays away on both sides. Null if there is no such picture, or Android can't show it. */
internal fun cutOut(file: File, width: Int, height: Int, middle: Float, sides: Float = 0f): Bitmap? =
    // Android reads parts of the usual kinds only, and the newer ones as a whole.
    partOf(file, width, height, middle, sides) ?: wholeOf(file, width, height)?.cut(width / height.toFloat(), middle, sides)

internal fun Bitmap.cut(shape: Float, middle: Float, sides: Float = 0f): Bitmap = frame(width, height, shape, middle, sides).let { Bitmap.createBitmap(this, it.left, it.top, it.width(), it.height()) }

/** The largest part of something [wide] and [high] that has this [shape]. */
private fun frame(wide: Int, high: Int, shape: Float, middle: Float, sides: Float): Rect {
    val inside = wide * (1 - 2 * sides)
    val width = minOf(inside.toInt(), (high * shape).toInt()).coerceAtLeast(1)
    val height = minOf(high, (inside / shape).toInt()).coerceAtLeast(1)
    val left = (wide - width) / 2
    val top = (high * middle - height / 2f).toInt().coerceIn(0, high - height)
    return Rect(left, top, left + width, top + height)
}

private fun partOf(file: File, width: Int, height: Int, middle: Float, sides: Float): Bitmap? = shown(file) { page ->
    @Suppress("DEPRECATION")
    val region = if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(page, 0, page.size) else BitmapRegionDecoder.newInstance(page, 0, page.size, false)
    try {
        val part = frame(region.width, region.height, width / height.toFloat(), middle, sides)
        region.decodeRegion(part, smaller(part.width(), part.height(), width, height))
    } finally {
        region.recycle()
    }
}

/** All of it, and hardly larger than it has to be to fill [width] or [height] pixels. */
internal fun wholeOf(file: File, width: Int, height: Int): Bitmap? = shown(file) { page ->
    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(page, 0, page.size, size)
    BitmapFactory.decodeByteArray(page, 0, page.size, smaller(size.outWidth, size.outHeight, width, height))
}

/** As with a strip, whose best part can be anywhere. */
internal fun isLong(file: File): Boolean = shown(file) { page ->
    BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeByteArray(page, 0, page.size, it) }.run { outHeight > 2 * outWidth }
} == true

private fun smaller(wide: Int, high: Int, width: Int, height: Int) = BitmapFactory.Options().apply {
    inSampleSize = 1
    while (wide / (inSampleSize * 2) >= width && high / (inSampleSize * 2) >= height) inSampleSize *= 2
}

/** A picture is an extra. Whatever is wrong with it, the words are still said. It is read as a whole, so that a page isn't open any more when the downloader moves its chapter. */
private fun <T> shown(file: File, how: (ByteArray) -> T?): T? = if (!file.exists()) null else try {
    how(file.readBytes())
} catch (_: Exception) {
    null
} catch (_: OutOfMemoryError) {
    null
}
