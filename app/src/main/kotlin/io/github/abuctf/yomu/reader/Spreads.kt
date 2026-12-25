package io.github.abuctf.yomu.reader

import yomu.comic.ImageSize

/** What is on the screen together: one page, or two of a book that lies open. With [hasRoom] the half beside the page is kept free for the next one, which is on its way. */
data class Spread(val pages: List<Page>, val hasRoom: Boolean = false) {
    val first: Int get() = pages.first().index
    val last: Int get() = pages.last().index

    /** Of all of it, with every page as high as the highest. Null if there is nothing to draw. */
    val size: ImageSize?
        get() {
            val sizes = pages.map { it.note.size ?: return null }
            val high = sizes.maxOf { it.height }
            return ImageSize(sizes.sumOf { Math.round(it.width.toDouble() * high / it.height).toInt() }, high)
        }

    /** What lies side by side here. A page that is late has its place beside the other one already, so that nothing moves when it comes. */
    val pieces: List<Spread> get() = if (pages.size == 1 || size != null) listOf(this) else pages.map { Spread(listOf(it)) }

    /** In how many equal parts these share the screen. */
    val parts: Int get() = if (hasRoom) 2 else pieces.size

    /** Where each page begins and ends, as parts of the width. */
    fun sides(rightToLeft: Boolean): List<Triple<Page, Float, Float>> {
        val whole = size?.width?.toFloat() ?: return emptyList()
        val high = size!!.height
        var at = 0f
        return (if (rightToLeft) pages.asReversed() else pages).map { page ->
            val own = page.note.size!!
            val from = at
            at += Math.round(own.width.toDouble() * high / own.height) / whole
            Triple(page, from, at)
        }
    }
}

/** The cover is alone, as in a book. So is a page that is wide enough for two, and one that has something to say. [count] is how many there will be once all are here. */
fun spreadsOf(pages: List<Page>, two: Boolean, count: Int = pages.size): List<Spread> = buildList {
    var i = 0
    while (i < pages.size) {
        val fits = two && i > 0 && pages[i].fitsBeside
        val pair = fits && pages.getOrNull(i + 1)?.fitsBeside == true
        add(if (pair) Spread(listOf(pages[i], pages[i + 1])) else Spread(listOf(pages[i]), hasRoom = fits && i + 1 == pages.size && i + 1 < count))
        i += if (pair) 2 else 1
    }
}

/** Nearly every page does, so one that is still on its way is taken for one of them. */
private val Page.fitsBeside: Boolean get() = isLate || note.trouble == null && note.size?.let { it.width <= it.height && it.height <= it.width * TALL } == true
