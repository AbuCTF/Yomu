package yomu.sources.search

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import yomu.source.ChapterSource
import yomu.source.Problem
import yomu.source.SeriesCard
import yomu.source.SourceException
import yomu.sources.opds.OpdsSource

/**
 * One search box for every source the user has. It asks those sources and, if given, one [TitleLookup], and nothing else:
 * there is no web search and no way to paste a link, because both lead to copies nobody permitted.
 *
 * The phone's own library is the app's to search, at once and on every key.
 */
class TitleSearch(sources: List<ChapterSource>, private val lookup: TitleLookup? = null) {
    private val sources = sources.distinctBy { it.id }

    /**
     * Sends a new [SearchState] whenever something arrives, and ends within 12 seconds. A slow or broken source is
     * reported and holds up nobody else. Stop collecting and the requests stop too.
     *
     * Call it when the typing pauses (600 ms is a good wait) or on Enter, never for every key, and drop the search
     * before. `flatMapLatest` does that. Joining long lists takes time, so collect it with `flowOn(Dispatchers.Default)`.
     *
     * Fewer than two letters ask nobody and give one empty, finished state.
     */
    fun search(words: String): Flow<SearchState> = channelFlow {
        val typed = words.trim()
        val board = Board(typed)
        val lock = Mutex()
        suspend fun change(edit: Board.() -> Unit) = lock.withLock {
            board.edit()
            send(board.state())
        }
        if (titleKey(typed).let { it.codePointCount(0, it.length) } < 2) {
            change { done = true }
            return@channelFlow
        }

        val slots = Semaphore(AT_ONCE)
        suspend fun askAll(who: List<ChapterSource>, names: List<String>) = coroutineScope {
            who.forEach { source ->
                launch {
                    val answer = slots.withPermit {
                        attempt(if (source.limits.local) HOME_MS else OTHER_MS) {
                            names.firstNotNullOfOrNull { source.search(it).items.ifEmpty { null } }.orEmpty()
                        }
                    }
                    change {
                        asking.remove(source.id)
                        answer.onSuccess { add(source, it) }.onFailure { failed[source.id] = it }
                    }
                }
            }
        }

        change {
            sources.forEach { asking.add(it.id) }
            if (lookup != null) asking.add(null)
        }
        withTimeoutOrNull(ALL_MS) {
            val known = async {
                val answer = attempt(OTHER_MS) { lookup?.ask(typed) ?: TitleLookup.Answer(emptyList()) }
                if (lookup != null) {
                    change {
                        asking.remove(null)
                        answer.onSuccess { known ->
                            add(known.titles)
                            known.trouble?.let { failed[null] = it }
                        }.onFailure { failed[null] = it }
                    }
                }
            }
            askAll(sources, listOf(typed))
            known.await()
            // Maybe the series is there under another name. Those who did not answer are left alone.
            val names = board.otherNames()
            val again = sources.filter { it.id !in board.failed }
            if (names.isNotEmpty() && again.isNotEmpty()) {
                change { again.forEach { asking.add(it.id) } }
                askAll(again, names)
            }
        }
        change {
            asking.forEach { failed[it] = Late() }
            asking.clear()
            done = true
        }
    }.conflate()

    /** Any failure is an answer here, so that it stays with the one who caused it. */
    private suspend fun <T> attempt(ms: Long, ask: suspend () -> T): Result<T> = try {
        withTimeoutOrNull(ms) { Result.success(ask()) } ?: Result.failure(Late())
    } catch (e: Throwable) {
        // Also an Error: running out of memory over one answer must not take the others down.
        // The user stopped the search. A source's own timeout looks the same but leaves us running.
        if (e is CancellationException) currentCoroutineContext().ensureActive()
        Result.failure(e)
    }

    private class Late : Exception()

    /** Everything known so far. [change] in [search] lets one coroutine at a time in. */
    private inner class Board(private val words: String) {
        private val typed = Title(words)
        private val groups = mutableListOf<Group>()
        private var arrivals = 0

        /** Source ids. Null stands for the lookup. */
        val asking = LinkedHashSet<String?>()
        val failed = HashMap<String?, Throwable>()
        var done = false

        fun add(source: ChapterSource, cards: List<SeriesCard>) {
            val here = groups.flatMap { group -> group.places.map { it.card.key } }.toHashSet()
            cards.forEach { card ->
                if (!here.add(card.key)) return@forEach
                val group = groupFor(listOf(card.title) + card.otherTitles) { it.places.none { place -> place.card.key.source == source.id } }
                if (group.places.isEmpty()) group.arrival = arrivals++
                group.places += Place(source.name, card)
            }
        }

        fun add(titles: List<KnownTitle>) = titles.forEach { title ->
            val names = listOfNotNull(title.title, title.original, title.romanized) + title.otherTitles
            groupFor(names) { it.known == null }.known = title
        }

        /**
         * The group that already has one of [names], or a new one. Two series of the same source are never joined,
         * because the source itself keeps them apart, and neither are two records of the lookup.
         */
        private fun groupFor(names: List<String>, free: (Group) -> Boolean): Group {
            val titles = names.map(::Title).filter { it.key.isNotEmpty() }
            val matches = groups.filter { free(it) && titles.any { title -> title.key in it.names } }
                .sortedByDescending { titles.isNotEmpty() && titles[0].key in it.names }
            val group = matches.firstOrNull() ?: Group().also { groups += it }
            // These names can show that two groups were one series all along.
            // One at a time, because each one taken in decides whether the next still fits.
            matches.drop(1).forEach { other ->
                if (group.fits(other)) {
                    group.take(other)
                    groups -= other
                }
            }
            titles.forEach { title -> if (group.names.putIfAbsent(title.key, title) == null) group.fit = minOf(group.fit, fit(typed, title)) }
            return group
        }

        /** What to ask for when nobody has it under the typed name. */
        fun otherNames(): List<String> {
            if (groups.any { it.places.isNotEmpty() }) return emptyList()
            val best = groups.filter { it.known != null }.minByOrNull { it.fit }?.known ?: return emptyList()
            return listOfNotNull(best.title, best.romanized, best.original).distinctBy(::titleKey).filter { titleKey(it) != typed.key }.take(2)
        }

        fun state(): SearchState {
            val (found, missing) = groups.partition { it.places.isNotEmpty() }
            // A card already on screen only moves when a better one arrives or when it turns out to be a better one itself.
            val shown = found.sortedWith(compareBy({ it.fit }, { it.arrival }))
            val titles = shown.map { Title(it.title) }
            return SearchState(
                words = words,
                found = shown.mapIndexed { i, group ->
                    val alike = shown.indices.filter { it != i && mayBeSame(titles[i], titles[it]) }
                    group.found(alike.map { shown[it].id })
                },
                notHere = if (done) notHere(found, missing) else emptyList(),
                asking = everyone().filter { it.source in asking },
                failed = everyone().mapNotNull { asked -> failed[asked.source]?.let { asked.failure(it) } },
                credit = lookup?.credit?.takeIf { groups.any { it.known != null } },
                done = done,
            )
        }

        private fun notHere(found: List<Group>, missing: List<Group>): List<NotHere> {
            // A catalog that answers with chapters may well have the series. Its card does not say.
            if (found.any { group -> group.places.any { it.card.title.startsWith(OpdsSource.RESULTS_FOR) } }) return emptyList()
            val titles = missing.sortedBy { it.fit }.filter { gone -> found.none { titleKey(gone.known!!.title) in it.names } }
            // Loose hits are only worth showing when nothing fits, for words with a spelling mistake.
            val fitting = titles.filter { it.fit != Fit.REST }
            return fitting.ifEmpty { titles }.take(NOT_HERE).map { NotHere(it.known!!) }
        }

        private fun everyone() = sources.map { Asked(it.id, it.name) } + listOfNotNull(lookup?.let { Asked(null, it.name) })
    }

    private class Group {
        val names = LinkedHashMap<String, Title>()
        val places = mutableListOf<Place>()
        var known: KnownTitle? = null
        var fit = Fit.REST
        var arrival = Int.MAX_VALUE

        val id: String get() = places[0].card.key.let { "${it.source}/${it.series}" }
        val title: String get() = places[0].card.title

        fun fits(other: Group): Boolean = (known == null || other.known == null) &&
            places.none { mine -> other.places.any { it.card.key.source == mine.card.key.source } }

        fun take(other: Group) {
            // The one that was shown first keeps its title and its place in the list.
            if (other.arrival < arrival) places.addAll(0, other.places) else places.addAll(other.places)
            other.names.forEach { (key, title) -> names.putIfAbsent(key, title) }
            known = known ?: other.known
            fit = minOf(fit, other.fit)
            arrival = minOf(arrival, other.arrival)
        }

        fun found(alike: List<String>) = Found(
            id = id,
            title = title,
            otherTitles = names.values.map { it.text }.filter { it != title },
            places = places.toList(),
            maybeSame = alike,
            known = known,
        )
    }

    private companion object {
        const val AT_ONCE = 4
        const val HOME_MS = 5_000L
        const val OTHER_MS = 8_000L
        const val ALL_MS = 12_000L
        const val NOT_HERE = 5

        fun Asked.failure(why: Throwable) = Failed(
            source = source,
            name = name,
            problem = (why as? SourceException)?.problem ?: Problem.BROKEN.takeUnless { why is Late || why is IOException },
            message = when (why) {
                is SourceException -> why.message ?: "It could not answer"
                is Late -> "No answer in time"
                // Not the exception's own words: they can hold the server's address with the user's key in it.
                is IOException -> "Could not be reached"
                else -> "Something went wrong with this source"
            },
        )
    }
}

/**
 * One moment of a search, complete in itself: show it in place of the one before.
 *
 * @property found best match first
 * @property notHere series that exist but that nobody asked has. Empty until [done], because the last source to answer
 *   may have it. When something [failed], say that too: it may be on the server that did not answer
 * @property credit to show under the results, or null when the lookup had no part in them
 */
data class SearchState(
    val words: String,
    val found: List<Found> = emptyList(),
    val notHere: List<NotHere> = emptyList(),
    val asking: List<Asked> = emptyList(),
    val failed: List<Failed> = emptyList(),
    val credit: String? = null,
    val done: Boolean = false,
)

/** [source] is null for the title lookup. */
data class Asked(val source: String?, val name: String)

/** [problem] is null when the line or the server is down, or too slow. Then trying again makes sense. */
data class Failed(val source: String?, val name: String, val problem: Problem?, val message: String)

/**
 * A series the user can get. Joined by title only to show it once: what to download is always one of the [places].
 *
 * @property id the same for as long as one search runs, for keeping a list steady
 * @property places first come first, never empty, one per source
 * @property maybeSame ids of other results with nearly this title. Say "possibly the same", and never join them
 * @property known what the lookup knows about it
 */
data class Found(
    val id: String,
    val title: String,
    val otherTitles: List<String>,
    val places: List<Place>,
    val maybeSame: List<String> = emptyList(),
    val known: KnownTitle? = null,
)

data class Place(val sourceName: String, val card: SeriesCard)

/** Show [MESSAGE] and the official places. With none, say "No official link found", which is not the same as "nowhere". */
data class NotHere(val title: KnownTitle) {
    companion object {
        const val MESSAGE = "Not available to download here"
    }
}
