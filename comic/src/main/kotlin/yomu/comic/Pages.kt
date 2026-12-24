package yomu.comic

/** One place in a chapter: a file, or a gap in the numbering where a file should be. */
sealed interface Slot<out T> {
    val number: Int

    data class File<T>(override val number: Int, val file: T) : Slot<T>
    data class Missing(override val number: Int) : Slot<Nothing>
}

/**
 * The pages in reading order. If the files are numbered and a few numbers are left out, those pages are missing.
 *
 * It only says so when it is sure: every file has a number, the numbers start at 0 or 1, and no more than a few are
 * gone. Anything else is a way of naming files that Yomu doesn't know, and then the files are simply the pages.
 */
fun <T> pagesOf(files: List<T>, name: (T) -> String): List<Slot<T>> {
    val sorted = files.sortedWith { a, b -> NaturalOrder.compare(name(a), name(b)) }
    val plain = sorted.mapIndexed { i, file -> Slot.File(i + 1, file) }
    if (sorted.size < 4) return plain
    if (sorted.map { name(it).substringBeforeLast('/', "") }.distinct().size > 1) return plain

    val matches = sorted.map { LAST_NUMBER.find(name(it).substringAfterLast('/').substringBeforeLast('.')) ?: return plain }
    // "022-023.jpg" is two pages on one picture. If most files have two numbers, the first one is something else.
    val twoNumbers = matches.count { it.groupValues[3].isNotEmpty() } * 2 > matches.size
    val spans = matches.map { spanOf(it, lastOnly = twoNumbers) }
    if (spans.map { it.before }.distinct().size > 1) return plain
    val first = spans.first().from
    if (first > 2) return plain
    val gone = ArrayList<Int>()
    val slots = ArrayList<Slot<T>>()
    var next = if (first == 0) 0 else 1
    spans.forEachIndexed { i, span ->
        if (span.from < next) return plain
        if (span.from - next > MOST_IN_A_ROW) return plain
        while (next < span.from) {
            gone += next
            slots += Slot.Missing(slots.size + 1)
            next++
        }
        slots += Slot.File(slots.size + 1, sorted[i])
        next = span.to + 1
    }
    return if (gone.size * 10 > sorted.size.coerceAtLeast(10)) plain else slots
}

private const val MOST_IN_A_ROW = 3
private val LAST_NUMBER = Regex("""^(.*?)(\d{1,5})(?:\s*[-_+]\s*(\d{1,5}))?$""")

private class Span(val before: String, val from: Int, val to: Int)

private fun spanOf(match: MatchResult, lastOnly: Boolean): Span {
    val (before, first, second) = match.destructured
    if (second.isEmpty()) return Span(before.lowercase(), first.toInt(), first.toInt())
    if (lastOnly || second.toInt() != first.toInt() + 1) {
        return Span(match.value.dropLast(second.length).lowercase(), second.toInt(), second.toInt())
    }
    return Span(before.lowercase(), first.toInt(), second.toInt())
}

enum class Shape { STRIP, PAGES }

/** Tall pages are a webtoon, cut up at any place. Pages of a book have the shape of a sheet of paper. */
fun shapeOf(sizes: List<ImageSize>): Shape {
    if (sizes.isEmpty()) return Shape.PAGES
    val tall = sizes.count { it.height >= it.width * 1.9 }
    // A strip can also be cut into short pieces. They are all as wide as each other, and not all as high.
    val oneWidth = sizes.groupingBy { it.width }.eachCount().values.max() >= sizes.size * 0.9
    val heights = sizes.map { it.height.toDouble() / it.width }
    val uneven = heights.count { it !in 1.25..1.65 && it !in 0.6..0.8 } > sizes.size / 2
    return if (tall * 3 >= sizes.size || (sizes.size >= 4 && oneWidth && uneven)) Shape.STRIP else Shape.PAGES
}
