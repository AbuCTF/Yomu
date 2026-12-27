package io.github.abuctf.yomu.search

import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.SeriesRow
import yomu.source.PageRef
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.sources.catalog.Catalog
import yomu.sources.catalog.Entry
import yomu.sources.catalog.Genres
import yomu.sources.catalog.Order
import yomu.sources.catalog.Stand
import yomu.sources.catalog.Wanted
import yomu.sources.catalog.fitting
import yomu.sources.search.Close
import yomu.sources.search.Found
import yomu.sources.search.KnownTitle
import yomu.sources.search.Names
import yomu.sources.search.OwnTitles
import yomu.sources.search.Place
import yomu.sources.search.SameTitle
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

    /** Only servers and partners have it. */
    class Served(val found: Found, override val id: String = found.places.first().card.key.id) : Hit

    /** Only its publisher has it. */
    class Official(val title: KnownTitle) : Hit {
        override val id = title.id

        /** The titles in Yomu's own list have a page in the app. Of the others only the address is known. */
        val hasPage = title.id.startsWith("yomu:")
    }
}

private val SeriesKey.id get() = "at $source/$series"

/**
 * [hits] has the best first, and what can't be downloaded at the end. With [isGuess] nothing is really called like that, and these are close to it.
 * So many comics are [hidden] because they are for adults, and somebody has to ask for those. What is [gone] was maybe there before its site has said what it is.
 */
internal class Answers(val hits: List<Hit>, val isGuess: Boolean, val hidden: Int = 0, val gone: Set<String> = emptySet())

/** What this phone knows without asking anybody, and that includes the lists of the [partners]. It is made once, and compared at every letter. */
internal class AtHome(private val shelf: List<SeriesRow>, origins: List<Origin>, private val free: List<ShelfItem>, private val known: List<KnownTitle>, private val partners: Catalog.State? = null, private val showsMature: Boolean = false, private val coverOf: (Entry) -> PageRef? = { null }) {
    private val keys = origins.associate { it.seriesId to SeriesKey(it.source, it.series) }
    private val finished = origins.associate { it.seriesId to it.finished }
    private val rows = shelf.associateBy { it.series.id }
    private val mine = origins.mapNotNull { origin -> rows[origin.seriesId]?.let { SeriesKey(origin.source, origin.series) to it } }.toMap()
    private val byTitle = mine.entries.groupBy({ SameTitle(it.value.series.title).key }, { it.key to it.value }).minus("")
    private val comics = free.associateBy { it.key }
    private val wellKnown = HashMap<String, KnownTitle>().apply { for (title in known) for (name in title.all()) putIfAbsent(name.lowercase(), title) }

    /** In the library a comic has one name. Who knows it by another one, or knows who made it, finds it too. */
    private val shelfNames = shelf.map { row ->
        val comic = keys[row.series.id]?.let(comics::get)
        Names(row.series.title, *comic?.all().orEmpty().toTypedArray(), *wellKnown[row.series.title.lowercase()]?.all().orEmpty().toTypedArray())
    }
    private val freeNames = free.map { Names(*it.all().toTypedArray()) }
    private val knownNames = known.map { it.names() }

    private val siteNames = partners?.sites.orEmpty().associate { it.id to it.name }
    private val grown = if (showsMature) emptyList() else partners?.entries.orEmpty().filter { it.mature }

    /** It has no place in Yomu. The answer of a site can say so before the list does. */
    private fun isBarred(card: SeriesCard) = partners?.isBarred(card.key) == true || Genres.read(card.genres).barred

    /** For adults, as far as anybody knows. What is in the library is shown all the same, and so is what Yomu itself shows on Discover. */
    private fun isHidden(card: SeriesCard) = !showsMature && card.key !in mine && card.key !in comics && (partners?.isMature(card.key) == true || Genres.read(card.genres).mature)

    /** The answer of a site can say less than its list, and what is below the title doesn't go away again for that. */
    private fun whole(card: SeriesCard): SeriesCard = partners?.get(card.key)?.let { card.copy(chapterCount = card.chapterCount ?: it.chapters, finished = card.finished ?: it.isFinished) } ?: card

    private fun wanted(typed: String, showsMature: Boolean) = Wanted(showsMature = showsMature, order = Order.LONGEST, words = typed)

    /** What the partners have for [typed], the closest first. Each comic is there once, with everybody who has it. */
    private fun listed(typed: String): List<Found> = partners?.entries.orEmpty().fitting(wanted(typed, showsMature)).take(LISTED).map { one ->
        Found(one.entry.key.id, one.entry.title, emptyList(), one.all.map { Place(siteNames[it.key.source].orEmpty(), SeriesCard(it.key, it.title, cover = coverOf(it), chapterCount = it.chapters, finished = it.isFinished)) })
    }

    private fun own(row: SeriesRow) = keys[row.series.id].let { Hit.Own(row, it, it?.let(comics::get), finished[row.series.id]) }

    /** Everything for [typed] that is known by now. [state] can still be the one of the letters before. Without [withLists] it takes a moment less, because those are thousands of titles. */
    fun answers(typed: String, state: SearchState?, withLists: Boolean = true): Answers {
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
        val placed = HashSet<SeriesKey>()
        // By the comic in the library, from where it is there already.
        val from = HashMap<Long, HashSet<String>>()
        /** Whoever has it, [found] is there once. The [id] is the one that it had before anybody was asked. */
        fun place(found: Found, id: String, counts: Close) {
            if (!placed.addAll(found.places.map { it.card.key })) return
            val cards = found.places.sortedByDescending { it.card.chapterCount ?: 0 }.map { it.card }
            val sources = cards.mapTo(HashSet()) { it.key.source }
            // The same title from somewhere else is the same comic. But two of one name at the same place aren't.
            val row = cards.firstNotNullOfOrNull { mine[it.key] } ?: byTitle[SameTitle(found.title).key]?.firstOrNull { (key, row) -> key.source !in sources && from[row.series.id].orEmpty().none { it in sources } }?.second
            if (row != null) from.getOrPut(row.series.id, ::HashSet) += sources
            val item = cards.firstNotNullOfOrNull { comics[it.key] }
            val places = found.places.map { it.sourceName }.distinct()
            add(if (row != null) own(row) else if (item != null) Hit.Free(item, cards, if (places.size > 1) places else emptyList()) else Hit.Served(found, id), counts)
            if (counts != Close.NO) found.known?.let { taken += it.id }
        }
        // Each title that isn't shown once, whoever has it.
        val hidden = HashMap<String, Close>()
        fun hide(title: String, close: Close) {
            val key = SameTitle(title).key.ifEmpty { title }
            hidden[key] = minOf(close, hidden[key] ?: close)
        }
        val live = ArrayList<Pair<Found, Close>>()
        // What their own site has just said of them counts, whatever the list still says.
        val (barred, grownUp) = HashSet<SeriesKey>() to HashSet<SeriesKey>()
        for (one in state?.found.orEmpty()) {
            for ((_, card) in one.places) if (isBarred(card)) barred += card.key else if (isHidden(card)) grownUp += card.key
            // What has no place in Yomu isn't shown, whoever finds it.
            val there = one.places.filter { !isBarred(it.card) }.ifEmpty { continue }
            val found = one.copy(places = there.filter { !isHidden(it.card) }.map { it.copy(card = whole(it.card)) })
            val close = Names(found.title, *found.otherTitles.toTypedArray()).closeTo(words).let { if (isNow) minOf(it, Close.ALL_WORDS) else it }
            if (found.places.isEmpty()) hide(found.title, close) else live += found to close
        }
        // Somebody who types one letter means no comic yet. What was there before anybody was asked keeps its order when they answer.
        for (old in if (isLong && withLists) listed(typed) else emptyList()) {
            val there = old.places.filter { it.card.key !in barred }.ifEmpty { continue }.filter { it.card.key !in grownUp }
            if (there.isEmpty()) {
                hide(old.title, Names(old.title).closeTo(words))
                continue
            }
            val one = old.copy(id = there.first().card.key.id, places = there)
            val keys = there.mapTo(HashSet()) { it.card.key }
            val sources = keys.mapTo(HashSet()) { it.source }
            val title = SameTitle(one.title)
            // One of them on somebody's own server has the same name and another key. As soon as the partner answers too, the search itself joins the two.
            val at = live.indexOfFirst { (found) -> found.places.any { it.card.key in keys } }.takeIf { it >= 0 }
                ?: live.indexOfFirst { (found) -> found.places.none { it.card.key.source in sources } && (title.isNamed(found.title) || found.otherTitles.any(title::isNamed)) }
            if (at < 0) {
                place(one, one.id, Names(one.title).closeTo(words))
                continue
            }
            // A server can also have it under a name that only the server knows.
            val (found, close) = live.removeAt(at)
            val said = found.places.mapTo(HashSet()) { it.card.key }
            place(found.copy(places = found.places + one.places.filter { it.card.key !in said }), one.places.first().card.key.id, minOf(close, Names(one.title).closeTo(words)))
        }
        for ((found, close) in live) place(found, found.places.first().card.key.id, close)
        // As many as would come if somebody asked for them, and not all that there are.
        val withGrown = if (isLong && withLists && grown.fitting(wanted(typed, showsMature = true)).isNotEmpty()) partners?.entries.orEmpty().fitting(wanted(typed, showsMature = true)).take(LISTED) else emptyList()
        for (one in withGrown) if (one.all.all { it.mature && it.key !in mine && it.key !in comics }) hide(one.entry.title, Names(one.entry.title).closeTo(words))
        // Somebody else may have it too, or it is in the library already.
        for ((hit) in all.values) hidden -= SameTitle(hit.name).key
        val cards = all.values.sortedWith(compareBy({ it.second }, { (hit, _) -> if (hit is Hit.Own) 0 else if (hit is Hit.Free) 1 else 2 }))
        val official = if (!isLong) emptyList() else known.mapIndexedNotNull { i, title -> (Hit.Official(title) to knownNames[i].closeTo(words)).takeIf { it.second != Close.NO && title.id !in taken } }.sortedBy { it.second }
        val here = official.mapTo(HashSet()) { (hit, _) -> hit.title.title.lowercase() }
        // Those of the service come last, and only as long as the list has none of that name.
        val others = state?.notHere.orEmpty().map { it.title }.filter { !it.id.startsWith("yomu:") && it.title.lowercase() !in here }.map { Hit.Official(it) to it.names().closeTo(words) }.filter { isNow || it.second != Close.NO }
        val found = cards + official.take(OFFICIAL) + others.take(OFFICIAL)
        val isGuess = found.isNotEmpty() && found.none { it.second < Close.NEARLY }
        return Answers(
            found.filter { isGuess || it.second < Close.NEARLY }.map { it.first }, isGuess,
            hidden.values.count { close -> if (isGuess || found.isEmpty()) close != Close.NO else close < Close.NEARLY },
            (barred.filter { it !in mine && it !in comics } + grownUp).mapTo(HashSet()) { it.id },
        )
    }

    private companion object {
        /** So many are enough of each. They are only there for those who look for one of them. */
        const val OFFICIAL = 6

        /** So many of the partners' comics. Whoever types only "the" goes on typing. */
        const val LISTED = 20
    }
}

private fun ShelfItem.all(): List<String> = listOf(title) + series.card.otherTitles + series.authors
private fun KnownTitle.all(): List<String> = listOfNotNull(title, original, romanized) + otherTitles
private fun KnownTitle.names() = Names(*all().toTypedArray())

private val Entry.isFinished get() = stand?.let { it == Stand.FINISHED }

private val Hit.name get() = when (this) {
    is Hit.Own -> row.series.title
    is Hit.Free -> item.title
    is Hit.Served -> found.title
    is Hit.Official -> title.title
}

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
