package yomu.sources.catalog

import java.time.Instant
import yomu.source.SeriesKey
import yomu.sources.search.Close
import yomu.sources.search.Words
import yomu.sources.search.titleKey

enum class Order { NEWEST, BEST, LONGEST, NAME }

/** How many chapters there are. */
enum class Length(val chapters: IntRange) { SHORT(0..29), MIDDLE(30..99), LONG(100..Int.MAX_VALUE) }

/** What somebody wants to see of the partners' comics. As it stands here, that is all but those not for children. */
data class Wanted(
    /** None of them is all of them. */
    val partners: Set<String> = emptySet(),
    /** All of these. */
    val with: Set<String> = emptySet(),
    /** None of these. */
    val without: Set<String> = emptySet(),
    val kinds: Set<Kind> = emptySet(),
    val finished: Boolean? = null,
    val length: Length? = null,
    /** Without those that are in the library. */
    val hidesOwn: Boolean = false,
    val showsMature: Boolean = false,
    val order: Order = Order.NEWEST,
    val words: String = "",
) {
    /** How many ways of choosing are in use. The words and the order don't count, because they stand on the screen themselves. */
    val count: Int get() = with.size + without.size + kinds.size + listOf(finished != null, length != null, hidesOwn, showsMature).count { it }

    /** One tap on a genre wants it, the next one doesn't, and the third doesn't care. */
    fun turned(genre: String): Wanted = when (genre) {
        in with -> copy(with = with - genre, without = without + genre)
        in without -> copy(without = without - genre)
        else -> copy(with = with + genre)
    }
}

/** What of the partners' comics is in the library already: by where it came from, and by its [titles], because it may have come from elsewhere. */
class Own(val keys: Set<SeriesKey> = emptySet(), titles: Iterable<String> = emptyList()) {
    private val titles = titles.mapTo(HashSet(), ::titleKey)

    operator fun contains(entry: Entry): Boolean = entry.key in keys || entry.titleKey in titles
}

/** One comic, and the same one at other partners. */
class Found(val entry: Entry, val others: List<Entry> = emptyList()) {
    val all: List<Entry> get() = listOf(entry) + others
}

/**
 * The comics that are [wanted], in its order. One that several partners have is there once, as the one with the most chapters. Words that nobody
 * can spell find what is nearly that, but only as long as nothing fits better.
 */
fun List<Entry>.fitting(wanted: Wanted, own: Own = Own()): List<Found> {
    var some = filter { entry ->
        (wanted.partners.isEmpty() || entry.key.source in wanted.partners) &&
            (wanted.showsMature || !entry.mature) &&
            entry.genres.containsAll(wanted.with) && wanted.without.none { it in entry.genres } &&
            (wanted.kinds.isEmpty() || entry.kind in wanted.kinds) &&
            (wanted.finished == null || entry.stand != null && (entry.stand == Stand.FINISHED) == wanted.finished) &&
            (wanted.length == null || entry.chapters?.let { it in wanted.length.chapters } == true) &&
            !(wanted.hidesOwn && entry in own)
    }
    val close = HashMap<SeriesKey, Close>()
    val words = wanted.words.takeIf { it.isNotBlank() }?.let(::Words)
    if (words != null) {
        for (entry in some) entry.names.closeTo(words).let { if (it <= Close.NEARLY) close[entry.key] = it }
        val worst = if (close.values.any { it < Close.NEARLY }) Close.ALL_WORDS else Close.NEARLY
        some = some.filter { entry -> close[entry.key]?.let { it <= worst } == true }
    }
    val found = if (wanted.partners.size == 1) some.map { Found(it) } else some.groupBy { it.titleKey.ifEmpty { it.key.toString() } }.values.flatMap(::once)
    // A site puts its comics in the order of their newest chapters even where it says no dates. With others, only a date can be compared.
    val sorted = found.sortedWith(
        when (wanted.order) {
            Order.NEWEST -> if (wanted.partners.size == 1) compareByDescending { it.entry.rank } else compareByDescending(nullsFirst<Instant>()) { it: Found -> it.entry.newest }.thenByDescending { it.entry.rank }.thenBy { it.entry.titleKey }
            Order.BEST -> compareByDescending(nullsFirst<Float>()) { it: Found -> it.entry.rating }.thenByDescending { it.entry.chapters ?: 0 }.thenBy { it.entry.titleKey }
            Order.LONGEST -> compareByDescending(nullsFirst<Int>()) { it: Found -> it.entry.chapters }.thenBy { it.entry.titleKey }
            // Some titles begin with a quotation mark, and nobody would look for them there.
            Order.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it: Found -> it.entry.title.trimStart { letter -> !letter.isLetterOrDigit() } }
        },
    )
    return if (words == null) sorted else sorted.sortedBy { one -> one.all.minOf { close.getValue(it.key) } }
}

/** All these have the same title. The longest one of each partner is the same comic, and any other one of theirs is another comic that is called like that. */
private fun once(same: List<Entry>): List<Found> {
    if (same.size == 1) return listOf(Found(same[0]))
    val longest = same.groupBy { it.key.source }.values.map { some -> some.maxBy { it.chapters ?: 0 } }.sortedByDescending { it.chapters ?: 0 }
    val best = longest.first()
    // It stands in the list for all of them. So it is as new as the newest one, and has a rating if anybody gives one.
    val shown = best.copy(newest = longest.mapNotNull { it.newest }.maxOrNull(), rating = best.rating ?: longest.firstNotNullOfOrNull { it.rating })
    return listOf(Found(if (shown == best) best else shown, longest.drop(1))) + (same - longest.toSet()).map { Found(it) }
}

/** The genres that somebody can choose from, the ones with the most comics first. One that hardly any has is no help. */
fun List<Entry>.genres(least: Int = 5): List<Pair<String, Int>> {
    val count = HashMap<String, Int>()
    for (entry in this) for (genre in entry.genres) count.merge(genre, 1, Int::plus)
    return count.entries.filter { it.value >= least }.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).map { it.key to it.value }
}
