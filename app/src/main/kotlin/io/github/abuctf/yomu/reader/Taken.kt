package io.github.abuctf.yomu.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.ui.unit.IntSize
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.library.peopleWords
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt
import yomu.comic.Credit
import yomu.comic.ImageSize
import yomu.comic.ImageType
import yomu.comic.imageSize
import yomu.comic.imageType
import yomu.comic.withCredit

/** What is to be seen of a [page]: the piece [from] of its picture, which is at [to] on the screen. */
internal class Seen(val page: Page, val from: Rect, val to: RectF) {
    val isWhole: Boolean get() = page.note.size?.let { it.width == from.width() && it.height == from.height() } == true
}

/** What a screen of [view] shows of a page that reaches from [left] to [right] and from [top] to [bottom] on it. Null if that is nothing, or if the rest of the page still comes. */
internal fun seenOf(page: Page, left: Float, top: Float, right: Float, bottom: Float, view: IntSize): Seen? {
    val size = page.note.size ?: return null
    if (page.file == null || page.isPart || right <= left || bottom <= top) return null
    val (across, down) = size.width / (right - left).toDouble() to size.height / (bottom - top).toDouble()
    // Whole pixels of the picture, and none that is only half on the screen is left out.
    val from = Rect(
        floor((maxOf(left, 0f) - left) * across + ALMOST).toInt(), floor((maxOf(top, 0f) - top) * down + ALMOST).toInt(),
        ceil((minOf(right, view.width.toFloat()) - left) * across - ALMOST).toInt().coerceAtMost(size.width), ceil((minOf(bottom, view.height.toFloat()) - top) * down - ALMOST).toInt().coerceAtMost(size.height),
    )
    if (from.width() <= 0 || from.height() <= 0) return null
    return Seen(page, from, RectF((left + from.left / across).toFloat(), (top + from.top / down).toFloat(), (left + from.right / across).toFloat(), (top + from.bottom / down).toFloat()))
}

/** So little of a pixel is nothing but the end of a number that didn't fit. */
private const val ALMOST = 0.01

/** The [page] that somebody wants to have, and everything of its chapter that is on the screen with it. */
internal class Picked(val page: Page, val seen: List<Seen>) {
    /** There is something else to have than the page. */
    val hasMore: Boolean get() = seen.isNotEmpty() && (seen.size > 1 || !seen.single().isWhole)

    /** The edge of the screen goes through a page. */
    val isCut: Boolean get() = seen.any { !it.isWhole }

    /** "page 12", "pages 12 and 13" */
    fun pageWords(isWhole: Boolean): String {
        val (first, last) = if (isWhole || seen.isEmpty()) page.number to page.number else seen.minOf { it.page.number } to seen.maxOf { it.page.number }
        return if (first == last) "page $first" else pagesWords(first, last).replaceFirstChar { it.lowercase() }
    }
}

/** A picture on its way out of Yomu. [words] go with it wherever there is room for words. */
internal class Taken(val bytes: ByteArray, val name: String, val words: String?) {
    val type: ImageType? = imageType(bytes)
    val mime: String get() = type?.let { "image/${it.name.lowercase()}" } ?: "image/*"
    val fileName: String get() = "$name.${if (type == ImageType.JPEG) "jpg" else type?.name?.lowercase() ?: "jpg"}"
}

/** What has to be said about a picture that leaves Yomu. A comic of somebody's own has nobody to thank, so there nothing is said but its [name]. */
internal class Said(val name: String, val credit: Credit?) {
    /** For the lower edge of a picture that was cut out of its page. */
    val lines: List<String> get() = if (credit == null) emptyList() else listOfNotNull(name, credit.rights)

    /** For the message that a picture is sent with. */
    val words: String? get() = credit?.run { listOfNotNull(rights, title, source, license).distinct().joinToString("\n") }
}

/** What to say about [picked]. If its chapter comes from a site, its credit goes with it, and its license where there is one. Such a comic can have files of somebody's own too. */
internal fun Around.saidOf(picked: Picked, isWhole: Boolean): Said {
    val chapter = picked.page.chapter.chapter
    val title = reader.series?.title ?: chapter.label()
    val pages = picked.pageWords(isWhole)
    val name = listOf(title, chapter.lowLabel(), pages).distinct().joinToString(", ")
    val from = origin?.takeIf { origin -> chapter.kind == Kind.DOWNLOAD && graph.shelf.sources.any { it.id == origin.source } } ?: return Said(name, null)
    val people = from.makers.ifEmpty { known?.series?.authors.orEmpty().joinToString(", ") }
    val license = from.licenseUrl?.takeIf { "creativecommons.org" in it }
    val credit = from.credit ?: "$title by ${peopleWords(people).ifEmpty { from.sourceName }}"
    // Such a license wants to hear what was changed.
    val rights = if (license != null && !isWhole && picked.isCut) "$credit, cut to shape" else credit
    // Without a license, the address in its place is the one of the site.
    return Said(name, Credit(name, people.split(", ").filter { it.isNotBlank() }, rights, license, known?.series?.webUrl ?: from.licenseUrl.takeIf { license == null }))
}

/** The colors of the lines below a picture. */
internal class Ink(val ground: Int, val text: Int, val soft: Int)

/** Reads pages for as long as somebody chooses, and each only once. */
internal class PageReader(private val picked: Picked, private val said: (isWhole: Boolean) -> Said, private val ink: Ink, private val font: () -> Typeface) {
    private val files = HashMap<Page, ByteArray>()

    /** A chapter that is still on its way may have moved its pages since somebody chose one. Then the chapter knows where they are now. */
    @Synchronized
    private fun bytesOf(page: Page): ByteArray = files.getOrPut(page) {
        try {
            page.file?.read()
        } catch (e: IOException) {
            page.chapter.pages.getOrNull(page.index)?.takeIf { it !== page }?.file?.read() ?: throw e
        } ?: throw IOException("no file")
    }

    /** As it is, and nothing about it is different but what is said in it. Some apps can't open the newer kinds, so one that goes [toOthers] is turned into one that all of them know. */
    fun whole(toOthers: Boolean): Taken {
        val about = said(true)
        val bytes = bytesOf(picked.page)
        val shown = if (toOthers && imageType(bytes) in NEWER) usual(bytes) ?: bytes else bytes
        return Taken(about.credit?.let { withCredit(shown, it) } ?: shown, fileNameOf(about.name), about.words)
    }

    /** Whether the credit goes with the whole page inside its file. Some kinds have no place for it, and one that has words of its own keeps those. */
    fun hasCredit(): Boolean {
        val page = bytesOf(picked.page)
        return said(true).credit?.let { withCredit(page, it) }.let { it != null && it !== page }
    }

    private fun usual(bytes: ByteArray): ByteArray? = try {
        val size = imageSize(bytes)
        var shrink = 1
        while (size != null && size.width.toLong() * size.height / shrink / shrink > MOST_WHOLE) shrink *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = shrink })?.written()
    } catch (_: OutOfMemoryError) {
        null
    }

    /** What is on the screen, as sharp as the pages are, and below it who made that. */
    fun screen(): Taken? {
        val about = said(false)
        val picture = draw(picked.seen, about.lines, MOST) ?: return null
        val bytes = picture.written() ?: return null
        return Taken(about.credit?.let { withCredit(bytes, it) } ?: bytes, fileNameOf(about.name), about.words)
    }

    /** The same small, at most [wide] pixels wide. Of a page that is very long only its upper part. */
    fun small(isWhole: Boolean, wide: Int): Bitmap? {
        if (!isWhole) return draw(picked.seen, said(false).lines, wide.toLong() * wide * 2, wide)
        val size = picked.page.note.size ?: imageSize(bytesOf(picked.page)) ?: return null
        val high = minOf(size.height, (size.width * LONG).toInt())
        return draw(listOf(Seen(picked.page, Rect(0, 0, size.width, high), RectF(0f, 0f, size.width.toFloat(), high.toFloat()))), emptyList(), wide.toLong() * wide * 2, wide)
    }

    private fun draw(seen: List<Seen>, lines: List<String>, most: Long, widest: Int = Int.MAX_VALUE): Bitmap? {
        val all = RectF(seen.firstOrNull()?.to ?: return null).apply { for (one in seen) union(one.to) }
        // As sharp as the sharpest of them. Something small that was made very large on the screen isn't smaller than a picture on a phone.
        val sharp = maxOf(seen.maxOf { it.from.width() / it.to.width() }, minOf(1f, LEAST / all.width()))
        val scale = minOf(sharp, widest / all.width(), sqrt(most / (all.width().toDouble() * all.height())).toFloat())
        val (width, height) = maxOf(1, Math.round(all.width() * scale)) to maxOf(1, Math.round(all.height() * scale))
        val under = under(lines, width)
        val picture = Bitmap.createBitmap(width, height + (under?.high ?: 0), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture).apply { drawColor(ink.ground) }
        for (one in seen) {
            val at = Rect(Math.round((one.to.left - all.left) * scale), Math.round((one.to.top - all.top) * scale), Math.round((one.to.right - all.left) * scale), Math.round((one.to.bottom - all.top) * scale))
            val piece = pieceOf(bytesOf(one.page), one.from, at.width()) ?: return null
            canvas.drawBitmap(piece, null, at, Paint(Paint.FILTER_BITMAP_FLAG))
            piece.recycle()
        }
        under?.draw(canvas, height)
        picture.setHasAlpha(false)
        return picture
    }

    private class Under(val side: Int, val above: Int, val texts: List<StaticLayout>) {
        val high = 2 * above + texts.sumOf { it.height }

        fun draw(canvas: Canvas, from: Int) {
            var y = from + above
            for (text in texts) {
                canvas.save()
                canvas.translate(side.toFloat(), y.toFloat())
                text.draw(canvas)
                canvas.restore()
                y += text.height
            }
        }
    }

    private fun under(lines: List<String>, width: Int): Under? {
        if (lines.isEmpty()) return null
        val high = (width * 0.032f).coerceIn(8f, 44f)
        val side = (width * 0.035f).toInt()
        val texts = lines.mapIndexed { i, line ->
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = high
                color = if (i == 0) ink.text else ink.soft
                typeface = font()
                fontVariationSettings = if (i == 0) "'wght' 700" else "'wght' 500"
            }
            StaticLayout.Builder.obtain(line, 0, line.length, paint, maxOf(1, width - 2 * side)).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.1f).build()
        }
        return Under(side, (high * 0.7f).toInt(), texts)
    }

    companion object {
        private const val LEAST = 720f

        /** 16 million pixels take 64 megabytes as long as they are drawn. */
        private const val MOST = 16_000_000L

        /** A long page of a strip has as many. */
        private const val MOST_WHOLE = 32_000_000L
        private val NEWER = setOf(ImageType.WEBP, ImageType.AVIF)

        /** So many times as high as it is wide, a small picture of a page ends. */
        const val LONG = 1.6f
    }
}

/** The part [from] of a picture, at least [wide] pixels wide if it has as many. Null if this phone can't read it. */
private fun pieceOf(bytes: ByteArray, from: Rect, wide: Int): Bitmap? {
    var shrink = 1
    while (from.width() / (shrink * 2) >= wide) shrink *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = shrink }
    val region = try {
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= 31) BitmapRegionDecoder.newInstance(bytes, 0, bytes.size) else BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
    } catch (_: IOException) {
        null
    }
    if (region != null) try {
        region.decodeRegion(from, options)?.let { return it }
    } catch (_: IllegalArgumentException) {
    } finally {
        region.recycle()
    }
    // Some kinds are only read in one go, such as GIF.
    val size = imageSize(bytes) ?: return null
    val whole = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
    val (across, down) = whole.width / size.width.toFloat() to whole.height / size.height.toFloat()
    val (left, top) = (from.left * across).toInt().coerceIn(0, whole.width - 1) to (from.top * down).toInt().coerceIn(0, whole.height - 1)
    return Bitmap.createBitmap(whole, left, top, Math.round(from.width() * across).coerceIn(1, whole.width - left), Math.round(from.height() * down).coerceIn(1, whole.height - top))
}

/** What can be seen through stays so. Everything else becomes the kind that every app knows. */
private fun Bitmap.written(): ByteArray? = ByteArrayOutputStream().let { out -> if (compress(if (hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, 95, out)) out.toByteArray() else null }

/** Without what has a meaning of its own in the name of a file, on any computer that it may come to, and no longer than a phone allows. That counts bytes, and other scripts have up to three in a letter. */
internal fun fileNameOf(name: String): String {
    val all = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]+"), " ").replace(Regex(" {2,}"), " ").trim(' ', '.').ifEmpty { "Page" }
    fun String.isShort() = length <= 120 && toByteArray().size <= 200
    if (all.isShort()) return all
    // The end says which page it is. A sign of two halves is never cut through.
    val end = all.takeLast(50).trimStart().trimStart(Char::isLowSurrogate)
    var start = all.dropLast(50).take(69)
    while (!"$start…$end".isShort()) start = start.dropLast(1)
    return "${start.trimEnd(Char::isHighSurrogate).trimEnd()}…$end"
}
