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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.applyCanvas
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import io.github.abuctf.yomu.look.ComicLight
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import yomu.comic.MOST_PIXELS
import yomu.comic.Stretch
import yomu.comic.stretchOf

/**
 * Pictures that Yomu makes for itself: for each series a cover, a large one, and the place where you stopped reading, and a
 * small one for each chapter.
 */
class Covers(context: Context) {
    private val folder = File(context.filesDir, "covers")
    private val memory = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    private val chapters = File(folder, "chapters")
    private val saves = MutableStateFlow(emptyMap<Long, Int>())

    /** How often the picture of a place was made anew, for each series. It goes up a moment after the place itself was saved. */
    val places: StateFlow<Map<Long, Int>> = saves

    fun cover(seriesId: Long) = File(folder, "$seriesId.webp")
    fun scene(seriesId: Long) = File(folder, "$seriesId-large.webp")
    fun place(seriesId: Long) = File(folder, "$seriesId-scene.webp")
    fun chapter(chapterId: Long) = File(chapters, "$chapterId.webp")

    /** Two wide to three high, from the top of the page: that is where a title page has its picture. If the page is to stay [whole], it is all there, with nothing around it. */
    fun saveCover(seriesId: Long, page: ByteArray, whole: Boolean = false): Boolean =
        tryTo(cover(seriesId), page, if (whole) ::whole else cut(2 / 3f, width = 480) { 0 })

    /** The part of the page that was on the screen, from its upper edge on. */
    fun savePlace(seriesId: Long, page: ByteArray, inPage: Double): Boolean {
        var made: Bitmap? = null
        val done = tryTo(place(seriesId), page) { region -> cut(PLACE, width = 1080) { rows -> (inPage * rows + region.width / PLACE / 2).toInt() }(region).also { made = it } }
        if (done) placeChanged(seriesId, made)
        return done
    }

    /** Into the memory first. Or whoever comes back to the library would see another picture until this one was read. */
    private fun placeChanged(seriesId: Long, picture: Bitmap?) {
        val version = saves.value[seriesId] ?: 0
        memory.remove("${place(seriesId)} $version")
        if (picture != null) memory.put("${place(seriesId)} ${version + 1}", picture.asImageBitmap())
        saves.update { it + (seriesId to version + 1) }
    }

    /** The first pages of a chapter. Each is looked at once, however many pictures come of them. */
    class Pages(internal val read: List<() -> ByteArray>) {
        internal val copies = read.map { page -> lazy(LazyThreadSafetyMode.NONE) { smallCopy(page()) } }
    }

    /**
     * Large art to stand behind the name of a series, from the first of these pages that has some, as tall as a cover if
     * there is that much. A page that is wide and low has none, whatever is on it.
     *
     * Throws if the phone had no room or no memory for it. That says nothing about the pages.
     */
    fun saveScene(seriesId: Long, pages: Pages, most: Int): Boolean {
        for (shape in floatArrayOf(1080 / 1620f, 1080 / 1100f)) for ((i, copy) in pages.copies.take(most).withIndex()) {
            val art = copy.value?.takeIf { it.isHighEnough(shape) }?.art(shape) ?: continue
            return make(scene(seriesId), pages.read[i](), cut(shape, width = 1080) { rows -> (art.middle * rows).toInt() })
        }
        return false
    }

    /** The large picture that the list of free comics has for it. Most have the right shape already. The others are cut to it, around the spot that has to stay in sight. */
    fun saveScene(seriesId: Long, page: ByteArray, focusX: Float, focusY: Float): Boolean = tryTo(scene(seriesId), page) { region ->
        val shape = (region.width / region.height.toFloat()).coerceIn(1080 / 1620f, 1080 / 1100f)
        cut(shape, width = 1080, across = { columns -> (focusX * columns).toInt() }) { rows -> (focusY * rows).toInt() }(region)
    }

    /** The best art of the first three pages. False if they have only words or empty space. Throws like [saveScene]. */
    fun saveChapter(chapterId: Long, pages: Pages): Boolean {
        val best = pages.copies.take(3).mapIndexedNotNull { i, copy -> copy.value?.art(CHAPTER)?.let { pages.read[i] to it } }.maxByOrNull { it.second.room }
        val done = best != null && make(chapter(chapterId), best.first(), cut(CHAPTER, width = 396) { rows -> (best.second.middle * rows).toInt() })
        if (!done) chapter(chapterId).delete()
        return done
    }

    /** The two colors of the large picture of a series, or of its cover if it has no other. Null if it has neither. */
    fun light(seriesId: Long): ComicLight? = lightOf(scene(seriesId)) ?: lightOf(cover(seriesId))

    private fun tryTo(file: File, page: ByteArray, how: (BitmapRegionDecoder) -> Bitmap): Boolean = try {
        make(file, page, how)
    } catch (_: OutOfMemoryError) {
        false
    } catch (_: IOException) {
        // No cover is a small loss. The series shows its name instead.
        false
    }

    /** False if Android can't show this page. */
    private fun make(file: File, page: ByteArray, how: (BitmapRegionDecoder) -> Bitmap): Boolean {
        val small = decoded(page, how) ?: return false
        val folder = file.parentFile!!.apply { mkdirs() }
        val part = File(folder, "${file.name}.part")
        @Suppress("DEPRECATION")
        val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        // On a full phone nothing is thrown, it only says so.
        val written = part.outputStream().use { small.compress(format, 82, it) }
        if (!written) part.delete()
        // Android replaces the old one in one step. Where that isn't possible, the old one goes first.
        if (!written || !(part.renameTo(file) || (file.delete() && part.renameTo(file)))) throw IOException("no room for ${file.name}")
        return true
    }

    fun forget(seriesId: Long) {
        cover(seriesId).delete()
        forgetCuts(seriesId)
    }

    /** Whatever shows only a part of a page. */
    fun forgetCuts(seriesId: Long) {
        scene(seriesId).delete()
        if (place(seriesId).delete()) placeChanged(seriesId, null)
    }

    /** Deletes the pictures of chapters that aren't in the library any more. */
    suspend fun keepOnly(chapterIds: suspend () -> Collection<Long>) {
        // In this order, because a chapter that comes meanwhile gets its picture after it is written down.
        val files = chapters.listFiles().orEmpty().ifEmpty { return }
        val ids = chapterIds().toHashSet()
        for (file in files) if (file.name.substringBefore('.').toLongOrNull() !in ids) file.delete()
    }

    /** A small place can say how many pixels its [box] has. A picture that is there in its full size is as good. */
    fun inMemory(file: File, version: Any, box: IntSize? = null): ImageBitmap? = box?.let { memory["$file $version $it"] } ?: memory["$file $version"]

    /** With a [box] it is read only as large as it has to be to fill that, in width and height. A few rows with pictures in full size would push out all others. */
    suspend fun load(file: File, version: Any, box: IntSize? = null): ImageBitmap? = inMemory(file, version, box) ?: withContext(Dispatchers.IO) {
        val options = BitmapFactory.Options()
        if (box != null) {
            options.inJustDecodeBounds = true
            BitmapFactory.decodeFile(file.path, options)
            options.inJustDecodeBounds = false
            options.inSampleSize = 1
            while (options.outWidth / (options.inSampleSize * 2) >= box.width && options.outHeight / (options.inSampleSize * 2) >= box.height) options.inSampleSize *= 2
        }
        BitmapFactory.decodeFile(file.path, options)?.asImageBitmap()?.also { memory.put(if (box == null) "$file $version" else "$file $version $box", it) }
    }

    /** Nobody sees them now, and other apps need the room. What is on the screen when somebody comes back is still there. */
    fun letGo() = memory.evictAll()

    /** Half as wide and half as high, for where there are dozens of them. */
    suspend fun loadSmall(shot: Shot): ImageBitmap? = "small ${shot.chapter} ${shot.version}".let { name ->
        memory[name] ?: withContext(Dispatchers.IO) {
            BitmapFactory.decodeFile(chapter(shot.chapter).path, BitmapFactory.Options().apply { inSampleSize = 2 })?.asImageBitmap()?.also { memory.put(name, it) }
        }
    }
}

/** The picture of a chapter, and which one: when it is made anew, it has another number. */
data class Shot(val chapter: Long, val version: Int)

fun Chapter.shot(): Shot? = if (picture > 0) Shot(id, picture) else null

/** For whatever shows pictures without being told which covers there are. */
val LocalCovers = staticCompositionLocalOf<Covers?> { null }

/** Three wide to two high, for a line in a list. */
private const val CHAPTER = 396 / 264f

/** The picture of a place, as wide as a phone and a little higher. */
private const val PLACE = 1080 / 1200f

internal class SmallCopy(val pixels: IntArray, val width: Int) {
    fun art(shape: Float): Stretch? = stretchOf(pixels, width, shape)

    /** One row less can come of making it small. */
    fun isHighEnough(shape: Float) = pixels.size / width + 1 >= width / shape
}

private fun smallCopy(page: ByteArray): SmallCopy? = decoded(page) { region ->
    val options = BitmapFactory.Options().apply {
        inSampleSize = 1
        // A page can also be narrow and very long.
        while (region.width / (inSampleSize * 2) >= 100 || region.width.toLong() * region.height / inSampleSize / inSampleSize > 4_000_000) inSampleSize *= 2
    }
    region.decodeRegion(Rect(0, 0, region.width, region.height), options)
}?.let { copy -> SmallCopy(copy.pixels(), copy.width) }

private fun Bitmap.pixels() = IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }

/** What [how] makes of this page, or null if Android can't show it. */
internal fun decoded(page: ByteArray, how: (BitmapRegionDecoder) -> Bitmap): Bitmap? = try {
    @Suppress("DEPRECATION")
    val region = requireNotNull(if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(page, 0, page.size) else BitmapRegionDecoder.newInstance(page, 0, page.size, false))
    if (region.width.toLong() * region.height > MOST_PIXELS) null else how(region).also { region.recycle() }
} catch (_: Exception) {
    null
}

/** As much of the page as has this shape, around its [middle], and not wider than [width]. [across] is the middle from left to right. */
private fun cut(shape: Float, width: Int, across: (columns: Int) -> Int = { it / 2 }, middle: (rows: Int) -> Int) = { region: BitmapRegionDecoder ->
    val rows = minOf(region.height, (region.width / shape).toInt())
    // A page wider than the shape loses its sides, a taller one its bottom.
    val columns = minOf(region.width, (rows * shape).toInt())
    val top = (middle(region.height) - rows / 2).coerceIn(0, region.height - rows)
    val left = (across(region.width) - columns / 2).coerceIn(0, region.width - columns)
    val options = BitmapFactory.Options().apply {
        inSampleSize = 1
        while (columns / (inSampleSize * 2) >= width) inSampleSize *= 2
    }
    val cut = region.decodeRegion(Rect(left, top, left + columns, top + rows), options)
    if (cut.width > width) cut.scale(width, (width / shape).toInt()) else cut
}

private fun whole(region: BitmapRegionDecoder): Bitmap {
    val (width, height) = 480 to 720
    val fit = minOf(width / region.width.toFloat(), height / region.height.toFloat())
    val options = BitmapFactory.Options().apply {
        inSampleSize = 1
        while (fit * inSampleSize * 2 <= 1) inSampleSize *= 2
    }
    val all = region.decodeRegion(Rect(0, 0, region.width, region.height), options)
    val (wide, high) = region.width * fit to region.height * fit
    return createBitmap(width, height).applyCanvas {
        val (left, top) = (width - wide) / 2 to (height - high) / 2
        drawBitmap(all, null, RectF(left, top, left + wide, top + high), Paint(Paint.FILTER_BITMAP_FLAG))
    }
}

/** The two colors of a picture on this phone, or null if it can't be shown. What is empty around a whole cover doesn't count. */
fun lightOf(picture: File): ComicLight? =
    // Read as a whole, so that it isn't open any more when a better one takes its place.
    runCatching { picture.readBytes() }.getOrNull()?.let(::lightOf)

fun lightOf(bytes: ByteArray): ComicLight? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outWidth <= 0) return null
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (minOf(options.outWidth, options.outHeight) / (options.inSampleSize * 2) >= 32) options.inSampleSize *= 2
    val small = try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.averages(32)
    } catch (_: OutOfMemoryError) {
        null
    } ?: return null
    return ComicLight.of(small.filter { it ushr 24 > 200 }.ifEmpty { return null }.toIntArray())
}

/** It in [size] by [size] fields. Each is the average of its part, so that a thin line can't stand for all that is around it. */
private fun Bitmap.averages(size: Int): IntArray {
    val pixels = pixels()
    return IntArray(size * size) { field ->
        val left = field % size * width / size
        val top = field / size * height / size
        val right = maxOf(left + 1, (field % size + 1) * width / size)
        val bottom = maxOf(top + 1, (field / size + 1) * height / size)
        val sums = IntArray(4)
        for (y in top until bottom) for (x in left until right) for (i in 0..3) sums[i] += pixels[y * width + x] ushr (24 - 8 * i) and 0xFF
        sums.fold(0) { all, sum -> all shl 8 or sum / ((right - left) * (bottom - top)) }
    }
}

/** Small ones of all these chapters, as they come. */
@Composable
fun smallPictures(shots: List<Shot?>): Map<Shot, ImageBitmap> {
    val covers = LocalCovers.current
    val loaded = remember { mutableStateMapOf<Shot, ImageBitmap>() }
    LaunchedEffect(covers, shots) { for (shot in shots) if (shot != null && shot !in loaded) covers?.loadSmall(shot)?.let { loaded[shot] = it } }
    return loaded
}

/** The picture, or null while it loads or if there is none. */
@Composable
fun Covers.picture(file: File, version: Any): ImageBitmap? {
    val picture by produceState(inMemory(file, version), file, version) { value = load(file, version) }
    return picture
}
