package io.github.abuctf.yomu.search

import io.github.abuctf.yomu.data.Settings
import io.github.abuctf.yomu.downloads.Downloads
import io.github.abuctf.yomu.downloads.Offer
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
import yomu.source.ChapterSource
import yomu.source.Problem
import yomu.source.SeriesCard
import yomu.source.SourceException
import yomu.sources.search.SearchState
import yomu.sources.search.KnownTitle
import yomu.sources.search.OwnTitles
import yomu.sources.search.TitleLookup
import yomu.sources.search.TitleSearch

/** What is being looked for. It outlives the screen, so that the results are still there after a look at one of them. */
@OptIn(ExperimentalCoroutinesApi::class)
class Finder(private val downloads: Downloads, private val settings: Settings, private val scope: CoroutineScope, private val lookup: TitleLookup, private val own: () -> List<KnownTitle> = { emptyList() }) {
    /** [now] is when somebody pressed Enter and doesn't want to wait for more letters. */
    private data class Typed(val words: String, val now: Boolean = false, val round: Int = 0)

    private val typed = MutableStateFlow(Typed(""))
    val words: StateFlow<String> = typed.map { it.words }.stateIn(scope, SharingStarted.Eagerly, "")

    /** Null while nothing is looked for. */
    val state: StateFlow<SearchState?> = combine(typed, settings.prefs.map { it.lookup }.distinctUntilChanged(), ::Pair).transformLatest { (what, asks) ->
        if (what.words.isBlank()) return@transformLatest emit(null)
        if (!what.now) delay(PAUSE)
        emitAll(
            flow {
                downloads.start()
                emitAll(TitleSearch(downloads.sources.all(), OwnTitles(lookup.takeIf { asks }, list = own)).search(what.words))
            }.flowOn(Dispatchers.Default),
        )
    }.stateIn(scope, SharingStarted.Lazily, null)

    val credit get() = lookup.credit
    val lookupName get() = lookup.name

    fun type(words: String) {
        typed.value = Typed(words.take(200), round = typed.value.round)
    }

    /** Enter, a search from before, or once more after a source didn't answer. */
    fun go(words: String = typed.value.words) {
        typed.value = Typed(words.take(200), now = true, round = typed.value.round + 1)
        remember()
    }

    /** A server was added, or answers again. What was found without it isn't all. */
    fun again() {
        typed.value = typed.value.let { it.copy(now = true, round = it.round + 1) }
    }

    /** What led to something, or was finished with Enter, can be found again. */
    fun remember() {
        val words = typed.value.words.trim().replace('\n', ' ')
        if (words.length >= 2) settings.change { it.copy(searches = (listOf(words) + it.searches.filter { old -> !old.equals(words, ignoreCase = true) }).take(RECENT)) }
    }

    fun forget(words: String) = settings.change { it.copy(searches = it.searches - words) }

    // One series, and what its source has of it

    /** [cards] are the same title at every place that has it, and [card] is the one that was asked. */
    sealed interface Chosen {
        val card: SeriesCard
        val cards: List<SeriesCard>
        val sourceName: String
        val isPicking: Boolean get() = false

        class Asking(override val card: SeriesCard, override val cards: List<SeriesCard>, override val sourceName: String) : Chosen
        class Here(override val card: SeriesCard, override val cards: List<SeriesCard>, override val sourceName: String, val offer: Offer, override val isPicking: Boolean = false) : Chosen
        class Failed(override val card: SeriesCard, override val cards: List<SeriesCard>, override val sourceName: String, val why: Exception) : Chosen
    }

    private val _chosen = MutableStateFlow<Chosen?>(null)
    val chosen: StateFlow<Chosen?> = _chosen
    private var asking: Job? = null

    fun choose(card: SeriesCard, cards: List<SeriesCard>) {
        asking?.cancel()
        val name = downloads.sources[card.key.source]?.name.orEmpty()
        _chosen.value = Chosen.Asking(card, cards, name)
        asking = scope.launch {
            val answer = try {
                Chosen.Here(card, cards, name, downloads.look(card))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Chosen.Failed(card, cards, name, e)
            }
            _chosen.value = answer
        }
    }

    fun drop() {
        asking?.cancel()
        _chosen.value = null
    }

    /** The sheet goes, and the screen to pick chapters comes. */
    fun pick(yes: Boolean = true) {
        (_chosen.value as? Chosen.Here)?.let { _chosen.value = Chosen.Here(it.card, it.cards, it.sourceName, it.offer, yes) }
    }

    // All that a source has

    data class Shelf(val items: List<SeriesCard> = emptyList(), val loading: Boolean = false, val isWhole: Boolean = false, val why: Exception? = null)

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

        fun more() {
            if (job?.isActive == true || _state.value.isWhole) return
            _state.value = _state.value.copy(loading = true, why = null)
            job = scope.launch {
                _state.value = try {
                    downloads.start()
                    val from = downloads.sources[id] ?: throw SourceException(Problem.SIGN_IN, "Sign in to this server again")
                    source = from
                    val had = _state.value.items
                    var items = had
                    do {
                        val page = withContext(Dispatchers.IO) { from.browse(next) }
                        asked += next
                        next = page.next
                        // A list can move while it is read, and then something comes twice.
                        items = (items + page.items).distinctBy { it.key }
                        // A page with nothing new on it isn't the end. One that leads back to an earlier page is.
                        val isWhole = page.next == null || page.next in asked
                    } while (!isWhole && items.size == had.size)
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

    /** Somebody who goes there anew wants to see what is there now. */
    fun forgetShelf() {
        browsing = null
    }

    private companion object {
        /** Long enough that nobody is asked for every letter. */
        const val PAUSE = 600L
        const val RECENT = 8
    }
}
