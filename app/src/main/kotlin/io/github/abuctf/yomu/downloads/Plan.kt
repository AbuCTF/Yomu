package io.github.abuctf.yomu.downloads

import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.Shot
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.place
import io.github.abuctf.yomu.data.shot
import yomu.engine.Status
import yomu.source.ChapterKey

/** What someone chooses from in "How many chapters?", for a new series and for one in the library. */
class Plan(
    val chapters: List<Item>,
    val finished: Boolean,
    /** The number it starts at. */
    val wished: Int,
    /** How the two switches start. Null as long as nobody has chosen anything for this series. */
    val chosen: Pair<Boolean, Boolean>? = null,
    /** It comes from a server at home, which mobile data doesn't reach. */
    val isLocal: Boolean = false,
    /** Where somebody is in [chapters]. */
    place: Int = chapters.indexOfLast { it.read } + 1,
) {
    /** It counts as [here] when it is on its way, and then [coming] says how far it is. */
    class Item(val key: ChapterKey?, val number: String?, val title: String?, val bytes: Long, val pages: Int, val here: Boolean, val read: Boolean, val coming: Status? = null, val picture: Shot? = null) {
        val label: String get() = if (number != null) "Chapter $number" else title ?: "Chapter"

        /** Tells it from the others for as long as a list is open, wherever it stands by then. */
        val id: String get() = key?.place ?: "$number $title"
    }

    private val unread = (place until chapters.size).filter { !chapters[it].read }

    /** Where the ones in [left] stand in [chapters]. */
    val leftAt: List<Int> = unread.filter { !chapters[it].here }

    /** New chapters: from where somebody is, those that are neither here nor on their way. */
    val left: List<Item> = leftAt.map(chapters::get)

    /** How many can be read before the first of [left]. */
    val ready: Int = unread.count { chapters[it].here && chapters[it].coming == null }

    /** How many in a row stay ready from where somebody is, once the next [count] have come too. */
    fun ahead(count: Int): Int {
        val chosen = leftAt.take(count).toHashSet()
        return unread.takeWhile { it in chosen || chapters[it].here }.size
    }

    /** What is here already, or on its way, of all that can be read once the next [count] of [left] have come. */
    fun hereAmong(count: Int): Set<ChapterKey> {
        val last = leftAt.getOrNull(count - 1) ?: chapters.lastIndex
        return unread.takeWhile { it <= last }.map(chapters::get).filter { it.here }.mapNotNullTo(HashSet()) { it.key }
    }

    private val known = chapters.filter { it.bytes > 0 }
    private val usual = if (known.isEmpty()) 0L else known.sumOf { it.bytes } / known.size
    private val usualPage = known.filter { it.pages > 0 }.run { if (isEmpty()) 0L else sumOf { it.bytes } / sumOf { it.pages } }

    /** What the source says, or else what is usual for this series. 0 if nothing about it is known. */
    private fun size(item: Item) = if (item.bytes > 0) item.bytes else if (item.pages > 0 && usualPage > 0) item.pages * usualPage else usual

    /** How much that is, or null if nobody knows. */
    fun bytes(items: List<Item>): Long? = items.sumOf(::size).takeIf { it > 0 }

    /** How many of [left] the phone has room for, with [SPARE] to go on living. */
    fun fits(free: Long): Int {
        var sum = 0L
        return left.takeWhile {
            // A guess is good enough for this, and only for this.
            sum += size(it).takeIf { known -> known > 0 } ?: (it.pages * USUAL_PAGE)
            sum == 0L || sum <= free - SPARE
        }.size
    }

    /** Nothing to choose: they all fit, and there are only a few. */
    fun isFew(free: Long): Boolean = left.size in 1..FEW && fits(free) == left.size

    companion object {
        private const val USUAL_PAGE = 250_000L
        const val SPARE = 1_000_000_000L

        /** With so many or fewer there is nothing to choose. */
        const val FEW = 3

        /** The quick amounts next to "All". */
        fun amounts(left: Int): List<Int> = when {
            left <= 14 -> listOf(3, 5, 10)
            left <= 60 -> listOf(5, 10, 25)
            left <= 400 -> listOf(10, 25, 50)
            else -> listOf(25, 50, 100)
        }.filter { it < left }

        /** [stayAhead] is the number for a series that nobody has chosen one for. [coming] says for a chapter that it is on its way already. */
        fun of(offer: Offer, stayAhead: Int, isLocal: Boolean = false, coming: (ChapterKey) -> Status? = { null }): Plan = Plan(
            offer.list.chapters.map { chapter ->
                val name = nameOf(chapter)
                val now = coming(chapter.key)
                Item(chapter.key, name.number, name.title ?: chapter.title.takeIf { name.number == null }, chapter.bytes ?: 0, chapter.pageCount ?: 0, now != null || chapter.key in offer.here, chapter.key in offer.read, now)
            },
            offer.series.finished == true, offer.before?.wished ?: stayAhead, offer.before?.chosen(), isLocal, offer.place,
        )

        fun of(origin: Origin, rows: List<ChapterRow>, stayAhead: Int, isLocal: Boolean = false, coming: (ChapterRow) -> Status?): Plan =
            Plan(rows.map { row -> row.item(coming(row)) }, origin.finished == true, origin.wished ?: stayAhead, origin.chosen(), isLocal, rows.place())

        /** The one that nobody has touched is on [Keep.PICKED] without new chapters. */
        private fun Origin.chosen() = if (wished == null && keep == Keep.PICKED && !newToo) null else (keep != Keep.PICKED) to newToo
    }
}

internal fun ChapterRow.item(coming: Status? = null) = chapter.run {
    Plan.Item(download, number, title ?: fileName.takeIf { number == null }, bytes, pages, here = coming != null || state != State.AWAY || download == null, isRead, coming, shot())
}

/**
 * "Chapters 2 to 11", "Chapters 1 to 31 and 42 to 56". What [isOver] in between, because it is there already or was never meant, doesn't break a row of chapters.
 * [chosen] are places in [all], in order.
 */
fun spanWords(all: List<Plan.Item>, chosen: List<Int>, isOver: (Plan.Item) -> Boolean = { false }): String {
    if (chosen.isEmpty()) return ""
    val runs = ArrayList<IntRange>()
    for (i in chosen) {
        val last = runs.lastOrNull()
        if (last != null && (last.last + 1 until i).all { isOver(all[it]) }) runs[runs.lastIndex] = last.first..i else runs += i..i
    }
    val numbered = runs.all { all[it.first].number != null && all[it.last].number != null }
    if (!numbered) return if (chosen.size == 1) all[chosen.single()].label else if (runs.size == 1) "${all[chosen.first()].label} to ${all[chosen.last()].label.replaceFirstChar { if (all[chosen.last()].number != null) it.lowercaseChar() else it }}" else countWords(chosen.size, "chapter")
    val parts = runs.map { if (it.first == it.last) all[it.first].number!! else "${all[it.first].number} to ${all[it.last].number}" }
    return when {
        chosen.size == 1 -> "Chapter ${parts.single()}"
        parts.size <= 3 -> "Chapters " + if (parts.size == 1) parts.single() else "${parts.dropLast(1).joinToString(", ")} and ${parts.last()}"
        else -> "${countWords(chosen.size, "chapter")} between ${all[chosen.first()].number} and ${all[chosen.last()].number}"
    }
}
