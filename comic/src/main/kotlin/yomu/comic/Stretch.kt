package yomu.comic

/**
 * The best place in a page for a picture that stands for the chapter: [middle] of it is so far down, from 0 to 1.
 * The larger [room] is, the longer the art goes on around it. It is measured in heights of the picture.
 */
data class Stretch(val middle: Float, val room: Float)

/**
 * Looks for art in a small copy of a page, where nothing of the empty space between panels is in the picture and not much
 * white. A copy that is 100 wide is enough. [shape] is the width of the picture for each of its height.
 *
 * Null if the page has nothing of the kind, such as one with only words on it. Then no picture is better than that one.
 */
fun stretchOf(pixels: IntArray, width: Int, shape: Float): Stretch? {
    val rows = if (width > 0) pixels.size / width else 0
    if (rows == 0) return null
    // Added up, so that each place costs the same, however long the page is.
    val flat = IntArray(rows + 1)
    val white = IntArray(rows + 1)
    for (row in 0 until rows) {
        var (lowR, lowG, lowB) = Triple(255, 255, 255)
        var (highR, highG, highB) = Triple(0, 0, 0)
        var bright = 0
        for (at in row * width until (row + 1) * width) {
            val r = pixels[at] shr 16 and 0xFF
            val g = pixels[at] shr 8 and 0xFF
            val b = pixels[at] and 0xFF
            lowR = minOf(lowR, r); lowG = minOf(lowG, g); lowB = minOf(lowB, b)
            highR = maxOf(highR, r); highG = maxOf(highG, g); highB = maxOf(highB, b)
            if (minOf(r, g, b) >= WHITE) bright++
        }
        flat[row + 1] = flat[row] + if (maxOf(highR - lowR, highG - lowG, highB - lowB) <= SAME) 1 else 0
        white[row + 1] = white[row] + bright
    }
    // A page that is wider than the picture loses its sides, and is there from top to bottom.
    val high = (width / shape).toInt().coerceIn(1, rows)
    fun isGood(top: Int) = flat[top + high] - flat[top] <= high * MOST_FLAT && white[top + high] - white[top] <= high * width * MOST_WHITE
    var best = IntRange.EMPTY
    var from = -1
    for (top in 0..rows - high + 1) {
        val good = top <= rows - high && isGood(top)
        if (good && from < 0) from = top
        if (!good && from >= 0) {
            if (best.isEmpty() || top - 1 - from > best.last - best.first) best = from until top
            from = -1
        }
    }
    if (best.isEmpty()) return null
    val top = (best.first + best.last) / 2
    return Stretch((top + high / 2f) / rows, 1 + (best.last - best.first) / high.toFloat())
}

/** What a saved picture does to a space of one color still counts as one color. */
private const val SAME = 20
private const val WHITE = 235
private const val MOST_FLAT = 0.05f
private const val MOST_WHITE = 0.35f
