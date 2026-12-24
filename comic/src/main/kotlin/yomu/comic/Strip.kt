package yomu.comic

/** A place inside a chapter that means the same on every screen: a page, and how far down that page. */
data class Place(val page: Int, val inPage: Double) {
    companion object {
        val Start = Place(0, 0.0)
    }
}

/**
 * Where everything in a strip is, in whole pixels, so that two pages always meet and never leave a line between them.
 *
 * [heights] are the parts from top to bottom. The first [pages] of them are the pages of the chapter, what comes after
 * is the panel at its end or the next chapter.
 */
class StripLayout(private val heights: IntArray) {
    /** Where each part starts. One longer than the parts: the last one is the end of the strip. */
    private val tops = LongArray(heights.size + 1).also { tops ->
        for (i in heights.indices) tops[i + 1] = tops[i] + heights[i]
    }

    val count: Int get() = heights.size
    val height: Long get() = tops[heights.size]

    fun top(part: Int): Long = tops[part]
    fun bottom(part: Int): Long = tops[part + 1]
    fun heightOf(part: Int): Int = heights[part]

    /** The part at [y]. A place between two parts belongs to the lower one. */
    fun at(y: Double): Int {
        if (count == 0) return 0
        var low = 0
        var high = count - 1
        while (low < high) {
            val mid = (low + high + 1) ushr 1
            if (tops[mid] <= y) low = mid else high = mid - 1
        }
        return low
    }

    /** Every part that touches the space from [from] to [to]. */
    fun between(from: Double, to: Double): IntRange = if (count == 0 || to <= from) IntRange.EMPTY else at(from)..at(to - 0.001)
}

/**
 * How far along a chapter is, and back again.
 *
 * At the start of the chapter the reader looks at the top edge of the screen, at the end at the bottom edge, and in
 * between somewhere in between. That one point is what is kept. It is the same page on a phone and on a tablet, 0% is
 * the very top and 100% is the very bottom, and going there and back again lands on the same pixel.
 */
class Section(private val layout: StripLayout, val first: Int, val pages: Int, private val viewport: Int) {
    val top: Long get() = layout.top(first)
    val bottom: Long get() = layout.top(first + pages)
    private val room: Double get() = (bottom - top - viewport).toDouble()

    /** 0 to 1. A chapter that fits on the screen is at 0 until the end of it is reached some other way. */
    fun progress(offset: Double): Double = if (room <= 0) (if (offset > top) 1.0 else 0.0) else ((offset - top) / room).coerceIn(0.0, 1.0)

    fun offset(progress: Double): Double = if (room <= 0) top.toDouble() else top + room * progress.coerceIn(0.0, 1.0)

    fun place(offset: Double): Place {
        if (pages == 0) return Place.Start
        val y = top + progress(offset) * (bottom - top)
        val part = layout.at(y).coerceIn(first, first + pages - 1)
        val height = layout.heightOf(part)
        return Place(part - first, if (height == 0) 0.0 else ((y - layout.top(part)) / height).coerceIn(0.0, 1.0))
    }

    fun offset(place: Place): Double {
        if (pages == 0 || bottom == top) return top.toDouble()
        val part = first + place.page.coerceIn(0, pages - 1)
        val y = layout.top(part) + place.inPage.coerceIn(0.0, 1.0) * layout.heightOf(part)
        return offset((y - top) / (bottom - top))
    }
}

/** How a page is cut into pieces that are read and drawn one at a time. */
object Tiles {
    /** Rows of the picture in one piece. A multiple of 16, so that JPEG blocks and every smaller size stay whole. */
    const val ROWS = 1024

    fun count(pictureHeight: Int): Int = (pictureHeight + ROWS - 1) / ROWS

    fun rows(tile: Int, pictureHeight: Int): IntRange = tile * ROWS until minOf((tile + 1) * ROWS, pictureHeight)

    /** Where a piece is on a page that is shown [shownHeight] high. The end of one is the start of the next. */
    fun edge(row: Int, pictureHeight: Int, shownHeight: Int): Int = Math.round(row.toDouble() * shownHeight / pictureHeight).toInt()

    /** Read at half, a quarter or less if the picture is that much larger than the screen shows it. */
    fun shrink(pictureWidth: Int, shownWidth: Double): Int {
        var shrink = 1
        while (pictureWidth / (shrink * 2) >= shownWidth && shrink < 32) shrink *= 2
        return shrink
    }
}

/** How high a page is when it is as wide as the strip. */
fun shownHeight(size: ImageSize, width: Int): Int = Math.round(size.height.toDouble() * width / size.width).toInt().coerceAtLeast(1)
