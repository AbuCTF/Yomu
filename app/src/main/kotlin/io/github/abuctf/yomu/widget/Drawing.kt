package io.github.abuctf.yomu.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.LruCache
import android.util.TypedValue
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import io.github.abuctf.yomu.R
import io.github.abuctf.yomu.look.MELT
import io.github.abuctf.yomu.look.NAMES_ALONE
import io.github.abuctf.yomu.look.Shine
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.fit
import io.github.abuctf.yomu.look.forName
import io.github.abuctf.yomu.look.notHere
import io.github.abuctf.yomu.look.withUnits
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Where everything stands in a widget that is [width] by [height], all of it in dp. The second line is a real text and is only measured here. */
internal class Places(
    context: Context, val face: Face, val width: Float, val height: Float, /** False if there is only room for its pictures. */ val hasWords: Boolean = true,
    /** There is no room for its pictures, so the words and the button stand in the middle of the height. */ val isAlone: Boolean = false,
) {
    private val density = context.resources.displayMetrics.density
    val hasTiles = face.art is Art.Tiles || face.art is Art.Filling || face.art is Art.Row

    /** A narrow one has no room for words beside a button. All of it can be pressed anyway. */
    val hasButton = face.sign != null && hasWords && width >= 230 && height >= 76
    private val button = if (hasTiles) 14 + 48 else 16 + 56

    /** How far the words stay away from both sides. Below covers or tiles they begin where those do. */
    val left = if (hasTiles || width < 180) 14f else 20f
    val right = if (hasButton) button + 12f else left

    /** The phone says how large text is. From some point on nothing else would have room. */
    val textSize = minOf(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, context.resources.displayMetrics) / density, 24f)

    /** The second line as it is shown. If it can't have a second row, what stands behind its last comma is left out, as long as the rest fits. */
    val line: String
    val lines: Int
    private val lineHeight: Float

    init {
        val pixels = textSize * density
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = pixels; typeface = Typeface.DEFAULT }
        fun lay(text: String) = StaticLayout.Builder.obtain(text, 0, text.length, paint, ((width - left - right) * density).toInt().coerceAtLeast(1)).setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()
        val most = if (height < 130) 1 else 2
        // "42% read" stays together, unless some of it would be cut off because of that.
        line = listOf(face.line.withUnits(), face.line).firstOrNull { lay(it).lineCount <= most } ?: face.line.substringBeforeLast(", ").takeIf { most == 1 && lay(it).lineCount == 1 } ?: face.line
        val all = lay(line)
        lines = minOf(all.lineCount, most)
        lineHeight = all.getLineBottom(lines - 1) / density
    }

    /** What stays free below the second line. The middle of the line is always at the same height. */
    val below = if (isAlone) (height - lineHeight - NAME) / 2 else (if (hasTiles) 24.5f else 28.5f).let { middle -> if (height < 130) minOf(middle, height / 4) else middle } - lineHeight / lines / 2

    /** Where the second line begins, from the top. */
    val lineTop = height - below - lineHeight

    private companion object {
        /** The name above the second line, with the space between them. */
        const val NAME = 20f
    }
}

/**
 * The picture of a widget with its name in it. It is as large as the widget, with [scale] pixels for each dp, and has the same
 * round corners. The home screen can't use the letters of the app, so everything that needs them is drawn here.
 */
internal class Drawing(private val context: Context) {
    private val fonts = createFontFamilyResolver(context)
    private val round = context.resources.getDimension(R.dimen.widget_corners) / context.resources.displayMetrics.density

    /** The pages of a chapter come one after the other, and all the others in the picture are the same as before. */
    private val cuts = LruCache<String, Bitmap>(12)

    private fun density(scale: Float) = Density(scale, context.resources.configuration.fontScale)
    private fun measurer(density: Density) = TextMeasurer(fonts, LocaleList.current, density, LayoutDirection.Ltr, 0)

    /** Where everything goes. A widget that is too low for a row of comics and the words leaves out the words, because the covers say more. */
    fun places(face: Face, width: Float, height: Float, scale: Float): Places = Places(context, face, width, height).let { at ->
        if (!at.hasTiles || face.art is Art.Row && face.art.all.isEmpty() || density(scale).let { it.shelf(at, measurer(it)) } != null) return at
        // An older phone can't move the button up to them.
        if (face.art is Art.Row) Places(context, face, width, height, hasWords = false) else if (at.hasButton && Build.VERSION.SDK_INT < 31) at else Places(context, face, width, height, isAlone = true)
    }

    /** Where each comic of a row stands, in dp. In a narrow widget there are fewer of them. */
    fun row(at: Places, scale: Float): List<Rect> {
        val density = density(scale)
        val room = if (at.hasWords) density.shelf(at, measurer(density)) ?: return emptyList() else Size(at.width - 28, (at.height - 28).coerceAtLeast(1f))
        // Each row stands in the middle, also one with fewer covers than the others. What is free above and below all of them is the same.
        val all = share(room)
        val y = (room.height - all.maxOf { it.bottom }) / 2
        return all.map { one -> one.translate(14 + (room.width - all.filter { it.top == one.top }.maxOf { it.right }) / 2, 14 + y) }
    }

    fun draw(at: Places, dim: Boolean, scale: Float): Bitmap {
        val bitmap = createBitmap((at.width * scale).roundToInt().coerceAtLeast(1), (at.height * scale).roundToInt().coerceAtLeast(1))
        val density = density(scale)
        val measurer = measurer(density)
        val canvas = android.graphics.Canvas(bitmap)
        CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(canvas), Size(bitmap.width.toFloat(), bitmap.height.toFloat())) {
            val shine = at.face.light.shine(dim)
            drawRect(Color(shine.page))
            when (val art = at.face.art) {
                is Art.Melting -> melting(art, at, shine, dim, measurer)
                is Art.Name -> nameAlone(art, at, shine, measurer)
                is Art.Tiles -> {
                    tiles(art, at, shine, measurer)
                    smallName(at, measurer)
                }
                is Art.Filling -> {
                    filling(art, at, shine, measurer)
                    smallName(at, measurer)
                }
                is Art.Row -> {
                    for ((i, place) in row(at, scale).withIndex()) book(art.all.getOrNull(i), place, shine, dim, measurer)
                    if (at.hasWords) smallName(at, measurer)
                }
            }
        }
        // The corners go last. Cut before, each layer would leave a little of the one below it at the edge.
        val corners = Path().apply {
            addRoundRect(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat(), round * scale, round * scale, Path.Direction.CW)
            fillType = Path.FillType.INVERSE_WINDING
        }
        canvas.drawPath(corners, Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) })
        return bitmap
    }

    private fun DrawScope.melting(art: Art.Melting, at: Places, shine: Shine, dim: Boolean, measurer: TextMeasurer) {
        val name = largeName(at, measurer)
        val top = at.lineTop.dp.toPx() - 10.dp.toPx() - name.lastBaseline
        val picture = if (art.shot != null) cutOut(art.shot.file, size.width.toInt(), size.height.toInt(), art.middle, sidesOf(art.shot.file)) else BitmapFactory.decodeResource(context.resources, R.drawable.library_empty)?.cut(size.width / size.height, art.middle)
        if (picture != null) {
            drawImage(picture.asImageBitmap(), dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.Medium)
            if (dim) drawRect(Color.Black, alpha = 0.35f)
            // As on a card: under the second line there is only the page, and the name begins where enough of the picture is gone.
            val solid = minOf(42.dp.toPx(), size.height / 3)
            val fade = maxOf((size.height - solid) * 0.7f, (size.height - solid - top) / 0.55f).coerceAtMost(maxOf(160.dp.toPx(), (size.height - solid - top) / 0.55f))
            val page = Color(shine.page)
            val low = size.height - solid
            drawRect(Brush.verticalGradient(*MELT.map { (part, how) -> part to page.copy(alpha = how) }.toTypedArray(), startY = low, endY = low - fade), Offset(0f, low - fade), Size(size.width, solid + fade))
        }
        drawText(name, Color.White, Offset(at.left.dp.toPx(), top))
    }

    /** The name of a chapter, as large as it fits above the second line. */
    private fun DrawScope.largeName(at: Places, measurer: TextMeasurer): TextLayoutResult {
        val sizes = LARGE.filter { it <= at.height / 4 }.ifEmpty { listOf(LARGE.last()) }
        return fit(measurer, Type.big, at.face.name, sizes, null, 0.92f, TextAlign.Start, ((at.width - at.left - at.right).dp.toPx()).toInt().coerceAtLeast(1), ((at.lineTop - 14) * 0.7f).dp.toPx().toInt().coerceAtLeast(1))
    }

    /** For a comic whose picture nobody may cut, or that has none. */
    private fun DrawScope.nameAlone(art: Art.Name, at: Places, shine: Shine, measurer: TextMeasurer) {
        val hasTwo = at.face.name != art.comic && at.height >= 130
        val bottom = if (hasTwo) at.lineTop - 6 - 24 else at.lineTop - 4
        if (hasTwo) smallName(at, measurer)
        val room = Size((at.width - 2 * at.left).dp.toPx(), (bottom - 14).dp.toPx())
        val name = fit(measurer, Type.big, if (hasTwo || at.face.name == art.comic) art.comic else at.face.name, NAMES_ALONE, null, 0.92f, TextAlign.Start, room.width.toInt().coerceAtLeast(1), room.height.toInt().coerceAtLeast(1))
        clipRect(bottom = bottom.dp.toPx()) { drawText(name, Color(shine.lamp), Offset(at.left.dp.toPx(), 14.dp.toPx())) }
    }

    private fun DrawScope.smallName(at: Places, measurer: TextMeasurer) {
        val name = measurer.measure(
            at.face.name, Type.name.copy(fontSize = Type.name.fontSize * minOf(1f, 1.3f / fontScale)).forName(at.face.name), TextOverflow.Ellipsis, maxLines = 1,
            constraints = Constraints(maxWidth = (at.width - at.left - (if (at.hasTiles) at.right else at.left)).dp.toPx().toInt().coerceAtLeast(1)),
        )
        drawText(name, Color.White, Offset(at.left.dp.toPx(), (at.lineTop - 6.3f).dp.toPx() - name.lastBaseline))
    }

    /** What is above the words, or nothing if that is too low for a picture. */
    private fun Density.shelf(at: Places, measurer: TextMeasurer): Size? {
        val words = measurer.measure("X", Type.name.copy(fontSize = Type.name.fontSize * minOf(1f, 1.3f / fontScale))).lastBaseline.toDp().value + 6.3f
        val high = at.lineTop - words - 14 - 12
        return if (high >= 48) Size(at.width - 28, minOf(high, at.height - 82)) else null
    }

    private fun DrawScope.tiles(art: Art.Tiles, at: Places, shine: Shine, measurer: TextMeasurer) {
        val room = shelf(at, measurer) ?: return
        val gap = 20 / 3f
        // As many rows as there is room for, or fewer if all of them have a place in those. Beside each other as many as leaves them the shape of a page.
        fun high(rows: Int) = (room.height - (rows - 1) * gap) / rows
        fun columns(rows: Int) = ((room.width + gap) / (high(rows) * 0.72f + gap)).roundToInt().coerceAtLeast(1)
        val most = maxOf(1, ((room.height + gap) / (92 + gap)).toInt())
        val rows = if (art.all.isEmpty()) most else (1..most).firstOrNull { it * columns(it) >= art.all.size } ?: most
        val (high, columns) = high(rows) to columns(rows)
        val wide = (room.width - (columns - 1) * gap) / columns
        val all = art.all.ifEmpty { List(columns * rows) { Tile() } }
        // The page that comes next is the last one to be seen, so most of them have a picture.
        val from = (art.next + 1 - columns * rows).coerceIn(0, maxOf(0, all.size - columns * rows))
        for ((i, tile) in all.drop(from).take(columns * rows).withIndex()) {
            val corner = Offset((14 + i % columns * (wide + gap)).dp.toPx(), (14 + i / columns * (high + gap)).dp.toPx())
            val size = Size(wide.dp.toPx(), high.dp.toPx())
            val picture = tile.shot?.let { if (art.whole) wholeOf(it.file, size.width.toInt(), 1) else pageOf(it, size) }
            when {
                picture == null -> outline(corner, size, shine, tile.number, measurer)
                art.whole -> whole(picture, corner, size)
                else -> rounded(corner, size) { drawImage(picture.asImageBitmap(), dstOffset = IntOffset(corner.x.toInt(), corner.y.toInt()), dstSize = IntSize(ceil(size.width).toInt() + 1, ceil(size.height).toInt() + 1), filterQuality = FilterQuality.Medium) }
            }
        }
    }

    /** In the middle of its place, as it is. */
    private fun DrawScope.whole(picture: Bitmap, corner: Offset, size: Size) {
        val fit = minOf(size.width / picture.width, size.height / picture.height)
        val own = IntSize((picture.width * fit).roundToInt(), (picture.height * fit).roundToInt())
        drawImage(picture.asImageBitmap(), dstOffset = IntOffset((corner.x + (size.width - own.width) / 2).roundToInt(), (corner.y + (size.height - own.height) / 2).roundToInt()), dstSize = own, filterQuality = FilterQuality.Medium)
    }

    /** One comic of a row, or the place where one will be. */
    private fun DrawScope.book(book: Book?, place: Rect, shine: Shine, dim: Boolean, measurer: TextMeasurer) {
        val corner = Offset(place.left.dp.toPx(), place.top.dp.toPx())
        val size = Size(place.width.dp.toPx(), place.height.dp.toPx())
        if (book == null) return outline(corner, size, shine, null, measurer)
        val own = book.light.shine(dim)
        val picture = book.shot?.let { if (book.whole) wholeOf(it.file, size.width.toInt(), 1) else coverOf(it, size) }
        // Not even its corners are cut.
        if (picture != null && book.whole) return whole(picture, corner, size)
        rounded(corner, size) {
            // The first one has the light of the whole widget, and would be lost in it.
            drawRect(Color(if (own.page == shine.page) own.card else own.page), corner, size)
            if (picture == null) {
                val (side, room) = 6.dp.toPx() to size.width - 12.dp.toPx()
                val name = fit(measurer, Type.big, book.title, IN_A_ROW, null, 0.95f, TextAlign.Start, room.toInt().coerceAtLeast(1), (size.height - 2 * side).toInt().coerceAtLeast(1))
                drawText(name, Color(own.lamp), corner + Offset(side, side))
            } else {
                val fit = maxOf(size.width / picture.width, size.height / picture.height)
                val shown = IntSize(ceil(picture.width * fit).toInt(), ceil(picture.height * fit).toInt())
                drawImage(picture.asImageBitmap(), dstOffset = IntOffset((corner.x + (size.width - shown.width) / 2).roundToInt(), (corner.y + (size.height - shown.height) / 2).roundToInt()), dstSize = shown, filterQuality = FilterQuality.Medium)
            }
        }
    }

    private fun coverOf(shot: Shot, size: Size): Bitmap? {
        val key = "cover $shot $size"
        return cuts[key] ?: cutOut(shot.file, size.width.toInt(), size.height.toInt(), 0.3f)?.also { cuts.put(key, it) }
    }

    /** A long strip shows its best part, and a page its upper one. */
    private fun pageOf(shot: Shot, size: Size): Bitmap? {
        val (width, height) = size.width.toInt() to size.height.toInt()
        val key = "$shot $width $height"
        cuts[key]?.let { return it }
        val middle = if (isLong(shot.file)) artOf(shot.file, width / height.toFloat())?.middle ?: 0.5f else 0f
        return cutOut(shot.file, width, height, middle)?.also { cuts.put(key, it) }
    }

    private fun DrawScope.outline(corner: Offset, size: Size, shine: Shine, number: Int?, measurer: TextMeasurer) {
        val line = 1.5.dp.toPx()
        drawRoundRect(Color(shine.line), corner + Offset(line / 2, line / 2), Size(size.width - line, size.height - line), CornerRadius(12.dp.toPx() - line / 2), Stroke(line))
        if (number == null) return
        val words = measurer.measure("$number", Type.number.copy(fontSize = 29.dp.toSp(), lineHeight = 29.dp.toSp()), maxLines = 1, softWrap = false)
        if (words.size.width < size.width - 4.dp.toPx()) drawText(words, Color(shine.soft), Offset(corner.x + (size.width - words.size.width) / 2, corner.y + size.height - 10.dp.toPx() - words.lastBaseline))
    }

    private fun DrawScope.filling(art: Art.Filling, at: Places, shine: Shine, measurer: TextMeasurer) {
        val room = shelf(at, measurer) ?: return
        val corner = Offset(14.dp.toPx(), 14.dp.toPx())
        val size = Size(room.width.dp.toPx(), (room.height - 10).dp.toPx())
        val here = size.width * art.part.coerceIn(0f, 1f)
        val picture = art.shot?.let { cutOut(it.file, size.width.toInt(), size.height.toInt(), 0.35f, sidesOf(it.file)) }
        if (picture == null) {
            drawRoundRect(Color(shine.card), corner, size, CornerRadius(12.dp.toPx()))
            val name = fit(measurer, Type.big, art.comic, NAMES_ALONE.filter { it <= 56 }, null, 0.92f, TextAlign.Start, (size.width - 28.dp.toPx()).toInt().coerceAtLeast(1), (size.height - 16.dp.toPx()).toInt().coerceAtLeast(1))
            drawText(name, Color(shine.lamp), corner + Offset(14.dp.toPx(), (size.height - name.size.height) / 2))
        } else rounded(corner, size) {
            val whole = IntSize(ceil(size.width).toInt(), ceil(size.height).toInt())
            val start = IntOffset(corner.x.toInt(), corner.y.toInt())
            drawImage(picture.asImageBitmap(), dstOffset = start, dstSize = whole, colorFilter = ColorFilter.colorMatrix(ColorMatrix(notHere(shine.page))), filterQuality = FilterQuality.Medium)
            clipRect(right = corner.x + here) { drawImage(picture.asImageBitmap(), dstOffset = start, dstSize = whole, filterQuality = FilterQuality.Medium) }
        }
        val y = corner.y + size.height + 8.dp.toPx()
        fun line(to: Float, color: Color) = drawLine(color, Offset(corner.x + 2.dp.toPx(), y), Offset(corner.x + maxOf(2.dp.toPx(), to - 2.dp.toPx()), y), 4.dp.toPx(), StrokeCap.Round)
        line(size.width, Color(shine.button))
        if (here > 0) line(here, if (art.waits) Color(shine.line) else Color(shine.lamp))
    }


    private fun DrawScope.rounded(corner: Offset, size: Size, what: DrawScope.() -> Unit) =
        clipPath(androidx.compose.ui.graphics.Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(corner.x, corner.y, corner.x + size.width, corner.y + size.height, CornerRadius(12.dp.toPx()))) }, block = what)

    private companion object {
        val LARGE = listOf(38, 34, 30, 26, 22)
        val IN_A_ROW = listOf(30, 26, 22, 19, 16, 13, 11)
    }
}

private const val GAP = 20 / 3f

/**
 * How [ROW] covers share a [room] so that they are as large as can be, all of it in dp: in one row, or in several if the room is high.
 * None is too narrow for a finger, so in a small room there are fewer of them.
 */
internal fun share(room: Size): List<Rect> {
    var best: List<Rect> = emptyList()
    for (columns in 1..ROW) for (rows in 1..(ROW + columns - 1) / columns) {
        val high = minOf((room.height - (rows - 1) * GAP) / rows, (room.width - (columns - 1) * GAP) / columns * 1.5f)
        // Never narrower than a real cover. Only if there is one row and little room above it, it may be a square.
        val wide = minOf((room.width - (columns - 1) * GAP) / columns, high * if (rows == 1) 1.1f else 0.85f)
        if (columns * rows > 1 && (wide < 44 || high < 44)) continue
        val all = List(minOf(columns * rows, ROW)) { i -> Rect(Offset(i % columns * (wide + GAP), i / columns * (high + GAP)), Size(wide, high)) }
        if (all.size > best.size || all.size == best.size && wide * high > best[0].width * best[0].height) best = all
    }
    return best
}
