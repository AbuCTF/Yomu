package io.github.abuctf.yomu.downloads

import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.State
import yomu.engine.Status
import yomu.source.ChapterKey

/** What someone chooses from before a download starts, for a new series and for one in the library. */
class Plan(val title: String, val chapters: List<Item>, val keep: Keep, val ahead: Int, val newToo: Boolean, val finished: Boolean) {
    /** It counts as [here] when it is on its way, and then [coming] says how far it is. */
    class Item(val key: ChapterKey?, val number: String?, val title: String?, val bytes: Long, val pages: Int, val here: Boolean, val read: Boolean, val coming: Status? = null) {
        val label: String get() = if (number != null) "Chapter $number" else title ?: "Chapter"
    }

    val missing: List<Item> = chapters.filter { !it.here }

    private val unread = chapters.drop(chapters.indexOfLast { it.read } + 1).filter { !it.read }

    /** What "keep the next [count] ready" would fetch. It counts from the first chapter that nobody read yet. */
    fun next(count: Int): List<Item> = unread.take(count).filter { !it.here }

    /** How many can be kept ready. A number that is as good as all of them, or that fetches nothing, isn't there. */
    val counts: List<Int> = Downloads.COUNTS.filter { it < unread.size && next(it).isNotEmpty() }

    /** The number out of [counts] that comes closest to what somebody [wished] for, without being more if that is possible. */
    fun count(wished: Int): Int? = counts.lastOrNull { it <= wished } ?: counts.firstOrNull()

    /** In the order they are fetched in. */
    val first: Item? = missing.firstOrNull { !it.read } ?: missing.firstOrNull()

    private val known = chapters.filter { it.bytes > 0 }
    private val usual = if (known.isEmpty()) 0L else known.sumOf { it.bytes } / known.size

    /** How much that is, or null if nothing about it is known. The ones that the source gives no size for count as the usual. */
    fun bytes(items: List<Item>): Long? = items.sumOf { if (it.bytes > 0) it.bytes else if (it.pages > 0) it.pages * USUAL_PAGE else usual }.takeIf { it > 0 }

    companion object {
        private const val USUAL_PAGE = 250_000L

        fun of(offer: Offer, keep: Keep, ahead: Int, newToo: Boolean): Plan = Plan(
            offer.series.card.title,
            offer.list.chapters.map { chapter ->
                val name = nameOf(chapter)
                Item(chapter.key, name.number, name.title ?: chapter.title.takeIf { name.number == null }, chapter.bytes ?: 0, chapter.pageCount ?: 0, chapter.key in offer.here, read = false)
            },
            keep, ahead, newToo, offer.series.finished == true,
        )

        /** [coming] says for a chapter that it is on its way already. */
        fun of(series: Series, origin: Origin, rows: List<ChapterRow>, coming: (ChapterRow) -> Status?): Plan = Plan(
            series.title, rows.map { row -> row.chapter.item(row.isRead, coming(row)) }, origin.keep, origin.ahead, origin.newToo, origin.finished == true,
        )

        private fun Chapter.item(read: Boolean, coming: Status?) = Item(download, number, title ?: fileName.takeIf { number == null }, bytes, pages, here = coming != null || state != State.AWAY || download == null, read, coming)
    }
}
