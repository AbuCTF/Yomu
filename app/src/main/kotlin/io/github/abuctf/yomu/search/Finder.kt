package io.github.abuctf.yomu.search

import android.os.SystemClock
import io.github.abuctf.yomu.data.Settings
import io.github.abuctf.yomu.downloads.Downloads
import io.github.abuctf.yomu.downloads.Offer
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yomu.engine.Net
import yomu.source.ChapterSource
import yomu.source.Problem
import yomu.source.SeriesCard
import yomu.source.SourceException
import yomu.sources.search.Failed
import yomu.sources.search.KnownTitle
import yomu.sources.search.OwnTitles
import yomu.sources.search.SearchState
import yomu.sources.search.TitleLookup
import yomu.sources.search.TitleSearch

/** What is being looked for. It outlives the screen, so that the results are still there after a look at one of them. */
@OptIn(ExperimentalCoroutinesApi::class)
class Finder(private val downloads: Downloads, private val settings: Settings, private val scope: CoroutineScope, private val lookup: TitleLookup, private val lists: ServerLists, private val clock: () -> Long = SystemClock::elapsedRealtime, private val own: () -> List<KnownTitle> = { emptyList() }) {
    /** [now] is when somebody pressed Enter and doesn't want to wait for more letters. */
    private data class Typed(val words: String, val now: Boolean = false, val round: Int = 0)

    private val typed = MutableStateFlow(Typed(""))
    private val _words = MutableStateFlow("")
    val words: StateFlow<String> = _words

    private fun look(next: Typed) {
        _words.value = next.words
        typed.value = next
    }

    /** Null while nothing is looked for. */
    val state: StateFlow<SearchState?> = combine(typed, settings.prefs.map { it.lookup }.distinctUntilChanged(), ::Pair).transformLatest { (what, asks) ->
        if (what.words.isBlank()) return@transformLatest emit(null)
        if (!what.now) delay(PAUSE)
        emitAll(
            flow {
                downloads.start()
                val (quiet, others) = downloads.sources.all().partition(::isQuiet)
                emitAll(
                    TitleSearch(others, OwnTitles(lookup.takeIf { asks }, list = own)).search(what.words).map { state ->
                        for (failed in state.failed) failed.source?.takeIf { failed.problem == null }?.let { quietSince.putIfAbsent(it, Quiet(clock(), downloads.connection.value)) }
                        state.copy(failed = state.failed + quiet.map { Failed(it.id, it.name, null, "") })
                    },
                )
            }.flowOn(Dispatchers.Default),
        )
    }.stateIn(scope, SharingStarted.Lazily, null)

    /** A server that is off costs everybody some seconds at every search. So it is left alone for a while, unless something has changed. */
    private class Quiet(val at: Long, val net: Net)

    private val quietSince = ConcurrentHashMap<String, Quiet>()

    private fun isQuiet(source: ChapterSource): Boolean {
        val since = quietSince[source.id] ?: return false
        if (clock() - since.at < QUIET && since.net == downloads.connection.value) return true
        quietSince.remove(source.id)
        return false
    }

    val credit get() = lookup.credit
    val lookupName get() = lookup.name

    fun type(words: String) {
        look(Typed(words.take(MOST), round = typed.value.round))
    }

    /** Enter, or a search from before. */
    fun go(words: String = typed.value.words) {
        look(Typed(words.take(MOST), now = true, round = typed.value.round + 1))
        remember()
    }

    /** A server was added or can be reached again, or somebody wants to know. What was found without it isn't all. */
    fun again() {
        quietSince.clear()
        typed.value = typed.value.let { it.copy(now = true, round = it.round + 1) }
    }

    /** What led to something, or was finished with Enter, can be found again. */
    fun remember() {
        val words = typed.value.words.trim().replace('\n', ' ')
        if (words.length >= 2) settings.change { it.copy(searches = (listOf(words) + it.searches.filter { old -> !old.equals(words, ignoreCase = true) }).take(RECENT)) }
    }

    fun forget(words: String) = settings.change { it.copy(searches = it.searches - words) }

    /** Its official page was opened. Whoever reads it there comes back for it. */
    fun opened(title: String) = settings.change { it.copy(titles = (listOf(title) + (it.titles - title)).take(TITLES)) }

    // One series, and what its source has of it

    /** [cards] are the same title at every place that has it, and [card] is the one that was asked. */
    sealed interface Chosen {
        val card: SeriesCard
        val cards: List<SeriesCard>
        val sourceName: String

        class Asking(override val card: SeriesCard, override val cards: List<SeriesCard>, override val sourceName: String) : Chosen
        class Here(override val card: SeriesCard, override val cards: List<SeriesCard>, override val sourceName: String, val offer: Offer) : Chosen
        class Failed(override val card: SeriesCard, override val cards: List<SeriesCard>, override val sourceName: String, val why: Exception) : Chosen
    }

    private val _chosen = MutableStateFlow<Chosen?>(null)
    val chosen: StateFlow<Chosen?> = _chosen
    private var asking: Job? = null

    /** @param offer what its source has just said for its page, so that nobody asks for all of that again */
    fun choose(card: SeriesCard, cards: List<SeriesCard>, offer: Offer? = null) {
        asking?.cancel()
        val name = downloads.sources[card.key.source]?.name.orEmpty()
        if (offer != null) {
            _chosen.value = Chosen.Here(card, cards, name, offer)
            return
        }
        val question = Chosen.Asking(card, cards, name)
        _chosen.value = question
        asking = scope.launch {
            val answer = try {
                Chosen.Here(card, cards, name, downloads.look(card))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Chosen.Failed(card, cards, name, e)
            }
            // Not if it was dropped in the moment that the answer came.
            _chosen.compareAndSet(question, answer)
        }
    }

    fun drop() {
        asking?.cancel()
        _chosen.value = null
    }

    // All that a source has

    /** [since] is when somebody last saw this list, as long as the source hasn't said what is there now. */
    data class Shelf(val items: List<SeriesCard> = emptyList(), val loading: Boolean = false, val isWhole: Boolean = false, val why: Exception? = null, val since: Long? = null)

    inner class Browse(val id: String) {
        val name: String get() = downloads.sources[id]?.name.orEmpty()
        private val _state = MutableStateFlow(Shelf())
        val state: StateFlow<Shelf> = _state
        private var next: String? = null
        private val asked = HashSet<String?>()
        private var source: ChapterSource? = null
        private var job: Job? = null

        /** False after somebody signed in again, maybe as somebody else. */
        val isCurrent: Boolean get() = source == null || source === downloads.sources[id]

        /** Somebody doesn't want to wait any longer for the answer to the first question. */
        fun again() {
            job?.cancel()
            more()
        }

        fun more() {
            if (job?.isActive == true || _state.value.isWhole) return
            _state.value = _state.value.copy(loading = true, why = null)
            job = scope.launch {
                if (_state.value.items.isEmpty()) withContext(Dispatchers.IO) { lists.of(id) }?.let { _state.value = Shelf(it.items, loading = true, since = it.at) }
                _state.value = try {
                    downloads.start()
                    val from = downloads.sources[id] ?: throw SourceException(Problem.SIGN_IN, "Sign in to this server again")
                    source = from
                    val shown = _state.value
                    val had = if (shown.since == null) shown.items else emptyList()
                    // Not less than was there already, or what somebody looks at would go away.
                    val enough = if (shown.since == null) had.size + 1 else shown.items.size
                    var items = had
                    do {
                        val page = withContext(Dispatchers.IO) { from.browse(next) }
                        asked += next
                        next = page.next
                        // A list can move while it is read, and then something comes twice.
                        items = (items + page.items).distinctBy { it.key }
                        // A page with nothing new on it isn't the end. One that leads back to an earlier page is.
                        val isWhole = page.next == null || page.next in asked
                    } while (!isWhole && items.size < enough)
                    if (had.size < ServerLists.MOST) withContext(Dispatchers.IO) { lists.keep(id, items) }
                    Shelf(items, isWhole = next == null || next in asked)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.value.copy(loading = false, why = e)
                }
            }
        }
    }

    private var browsing: Browse? = null

    /** The last one is kept, so that it is still there after a look at one of its series. */
    fun browse(id: String): Browse = browsing?.takeIf { it.id == id && it.isCurrent && it.state.value.why == null } ?: Browse(id).also { browsing = it }

    /** It was disconnected, and what it had goes with it. */
    suspend fun forgetList(source: String) = withContext(Dispatchers.IO) { lists.forget(source) }

    /** Somebody who goes there anew wants to see what is there now. */
    fun forgetShelf() {
        browsing = null
    }

    companion object {
        /** So many letters are enough for every title. */
        const val MOST = 200

        /** Long enough that nobody is asked for every letter. */
        private const val PAUSE = 600L
        private const val RECENT = 8
        private const val TITLES = 4
        private const val QUIET = 10 * 60_000L
    }
}
