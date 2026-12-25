package io.github.abuctf.yomu.search

import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.SeriesRow
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.sources.search.Close
import yomu.sources.search.Found
import yomu.sources.search.KnownTitle
import yomu.sources.search.Names
import yomu.sources.search.OwnTitles
import yomu.sources.search.SearchState
import yomu.sources.search.Words
import yomu.sources.shelf.ShelfItem

/** One thing that was found. Its [id] stays the same whoever finds it, and once it is in the library, so it keeps its place in the list. */
internal sealed interface Hit {
    val id: String

    /** In the library. [comic] is what the list of free comics says about it. */
    class Own(val row: SeriesRow, key: SeriesKey?, val comic: ShelfItem?, val finished: Boolean?) : Hit {
        override val id = key?.id ?: "own ${row.series.id}"
    }

    /** From the list of free comics. [cards] is the same title wherever else it is too, at [places]. */
    class Free(val item: ShelfItem, val cards: List<SeriesCard> = listOf(item.series.card), val places: List<String> = emptyList()) : Hit {
        override val id = item.key.id
    }

    /** Only servers have it. */
    class Served(val found: Found) : Hit {
        override val id = found.places.first().card.key.id
    }

    /** Only its publisher has it. */
    class Official(val title: KnownTitle) : Hit {
        override val id = title.id

        /** The titles in Yomu's own list have a page in the app. Of the others only the address is known. */
        val hasPage = title.id.startsWith("yomu:")
    }
}

private val SeriesKey.id get() = "at $source/$series"

/** [hits] has the best first, and what can't be downloaded at the end. With [isGuess] nothing is really called like that, and these are close to it. */
internal class Answers(val hits: List<Hit>, val isGuess: Boolean)

/** What this phone knows without asking anybody. It is made once, and compared at every letter. */
internal class AtHome(private val shelf: List<SeriesRow>, origins: List<Origin>, private val free: List<ShelfItem>, private val known: List<KnownTitle>) {
    private val keys = origins.associate { it.seriesId to SeriesKey(it.source, it.series) }
    private val finished = origins.associate { it.seriesId to it.finished }
    private val rows = shelf.associateBy { it.series.id }
    private val mine = origins.mapNotNull { origin -> rows[origin.seriesId]?.let { SeriesKey(origin.source, origin.series) to it } }.toMap()
    private val comics = free.associateBy { it.key }
    private val wellKnown = HashMap<String, KnownTitle>().apply { for (title in known) for (name in title.all()) putIfAbsent(name.lowercase(), title) }

    /** In the library a comic has one name. Who knows it by another one, or knows who made it, finds it too. */
    private val shelfNames = shelf.map { row ->
        val comic = keys[row.series.id]?.let(comics::get)
        Names(row.series.title, *comic?.all().orEmpty().toTypedArray(), *wellKnown[row.series.title.lowercase()]?.all().orEmpty().toTypedArray())
    }
    private val freeNames = free.map { Names(*it.all().toTypedArray()) }
    private val knownNames = known.map { it.names() }

    private fun own(row: SeriesRow) = keys[row.series.id].let { Hit.Own(row, it, it?.let(comics::get), finished[row.series.id]) }

    /** Everything for [typed] that is known by now. [state] can still be the one of the letters before. */
    fun answers(typed: String, state: SearchState?): Answers {
        val words = Words(typed)
        val isLong = typed.codePointCount(0, typed.length) > 1
        val all = LinkedHashMap<String, Pair<Hit, Close>>()
        fun add(hit: Hit, close: Close) {
            val before = all[hit.id]
            if (close != Close.NO) all[hit.id] = hit to minOf(close, before?.second ?: close)
        }
        for ((i, row) in shelf.withIndex()) add(own(row), shelfNames[i].closeTo(words).let { if (it >= Close.NEARLY && isLong && row.series.title.contains(typed, ignoreCase = true)) Close.ALL_WORDS else it })
        if (isLong) for ((i, item) in free.withIndex()) if (item.key !in mine) add(Hit.Free(item), freeNames[i].closeTo(words))
        val isNow = state?.words == typed
        val taken = HashSet<String>()
        for (found in state?.found.orEmpty()) {
            val close = Names(found.title, *found.otherTitles.toTypedArray()).closeTo(words)
            // A server can also have it under a name that only the server knows.
            val counts = if (isNow) minOf(close, Close.ALL_WORDS) else close
            val cards = found.places.sortedByDescending { it.card.chapterCount ?: 0 }.map { it.card }
            val row = cards.firstNotNullOfOrNull { mine[it.key] }
            val item = cards.firstNotNullOfOrNull { comics[it.key] }
            val places = found.places.map { it.sourceName }.distinct()
            add(if (row != null) own(row) else if (item != null) Hit.Free(item, cards, if (places.size > 1) places else emptyList()) else Hit.Served(found), counts)
            if (counts != Close.NO) found.known?.let { taken += it.id }
        }
        val cards = all.values.sortedWith(compareBy({ it.second }, { (hit, _) -> if (hit is Hit.Own) 0 else if (hit is Hit.Free) 1 else 2 }))
        val official = if (!isLong) emptyList() else known.mapIndexedNotNull { i, title -> (Hit.Official(title) to knownNames[i].closeTo(words)).takeIf { it.second != Close.NO && title.id !in taken } }.sortedBy { it.second }
        val here = official.mapTo(HashSet()) { (hit, _) -> hit.title.title.lowercase() }
        // Those of the service come last, and only as long as the list has none of that name.
        val others = state?.notHere.orEmpty().map { it.title }.filter { !it.id.startsWith("yomu:") && it.title.lowercase() !in here }.map { Hit.Official(it) to it.names().closeTo(words) }.filter { isNow || it.second != Close.NO }
        val found = cards + official.take(OFFICIAL) + others.take(OFFICIAL)
        val isGuess = found.isNotEmpty() && found.none { it.second < Close.NEARLY }
        return Answers(found.filter { isGuess || it.second < Close.NEARLY }.map { it.first }, isGuess)
    }

    private companion object {
        /** So many are enough of each. They are only there for those who look for one of them. */
        const val OFFICIAL = 6
    }
}

private fun ShelfItem.all(): List<String> = listOf(title) + series.card.otherTitles + series.authors
private fun KnownTitle.all(): List<String> = listOfNotNull(title, original, romanized) + otherTitles
private fun KnownTitle.names() = Names(*all().toTypedArray())

/** Whether the service has a part in it, that has to be credited. */
internal val Hit.isCredited get() = this is Hit.Official && !OwnTitles.isOwn(title)

/**
 * What the list shows next, and how many wait. [shown] is there now, and [new] is what is known by now, the best first. As long as the
 * list isn't [frozen], the new one takes its place. After that nothing moves under a finger: what belongs below everything is added
 * there, and what belongs further up waits until somebody asks for it.
 */
internal fun <T> settle(shown: List<T>, new: List<T>, frozen: Boolean, id: (T) -> Any): Pair<List<T>, Int> {
    if (!frozen || shown.isEmpty()) return new to 0
    val latest = new.associateBy(id)
    val here = shown.mapTo(HashSet(), id)
    val last = new.indexOfLast { id(it) in here }
    val (waiting, below) = new.withIndex().filter { id(it.value) !in here }.partition { last < 0 || it.index < last }
    return shown.map { latest[id(it)] ?: it } + below.map { it.value } to waiting.size
}
