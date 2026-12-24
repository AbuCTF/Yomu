package io.github.abuctf.yomu.downloads

import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.State
import yomu.source.ChapterKey

/** What someone chooses from before a download starts, for a new series and for one in the library. */
class Plan(val title: String, val chapters: List<Item>, val keep: Keep, val newToo: Boolean, val finished: Boolean) {
    class Item(val key: ChapterKey?, val number: String?, val title: String?, val bytes: Long, val pages: Int, val here: Boolean, val read: Boolean) {
        val label: String get() = if (number != null) "Chapter $number" else title ?: "Chapter"
    }

    val missing: List<Item> = chapters.filter { !it.here }

    /** The ones that "keep the next ones ready" is about: from the first chapter that nobody read yet. */
    val next: List<Item> = chapters.drop(chapters.indexOfLast { it.read } + 1).filter { !it.read }.take(Downloads.AHEAD).filter { !it.here }

    /** In the order they are fetched in. */
    val first: Item? = missing.firstOrNull { !it.read } ?: missing.firstOrNull()

    private val known = chapters.filter { it.bytes > 0 }
    private val usual = if (known.isEmpty()) 0L else known.sumOf { it.bytes } / known.size

    /** How much that is, or null if nothing about it is known. The ones that the source gives no size for count as the usual. */
    fun bytes(items: List<Item>): Long? = items.sumOf { if (it.bytes > 0) it.bytes else if (it.pages > 0) it.pages * USUAL_PAGE else usual }.takeIf { it > 0 }

    companion object {
        private const val USUAL_PAGE = 250_000L

        fun of(offer: Offer, keep: Keep, newToo: Boolean): Plan = Plan(
            offer.series.card.title,
            offer.list.chapters.map { chapter ->
                val name = nameOf(chapter)
                Item(chapter.key, name.number, name.title ?: chapter.title.takeIf { name.number == null }, chapter.bytes ?: 0, chapter.pageCount ?: 0, chapter.key in offer.here, read = false)
            },
            keep, newToo, offer.series.finished == true,
        )

        /** [coming] are on their way already. */
        fun of(series: Series, origin: Origin, rows: List<ChapterRow>, coming: Set<ChapterRow> = emptySet()): Plan = Plan(
            series.title, rows.map { row -> row.chapter.item(row.isRead, row in coming) }, origin.keep, origin.newToo, origin.finished == true,
        )

        private fun Chapter.item(read: Boolean, coming: Boolean) = Item(download, number, title ?: fileName.takeIf { number == null }, bytes, pages, here = coming || state != State.AWAY || download == null, read)
    }
}
