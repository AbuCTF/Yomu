package yomu.sources.catalog

import kotlin.math.ln
import kotlin.math.sqrt
import yomu.sources.search.titleKey

/**
 * Comics like the one with this [title] and these [genres], the closest first. A genre that few comics have says more than one that half of them
 * have: two about cooking are closer than two with action in them. None that is in the library, and none for adults next to one that isn't.
 */
fun List<Entry>.similarTo(title: String, genres: Set<String>, kind: Kind? = null, mature: Boolean = false, own: Own = Own(), most: Int = 12): List<Entry> {
    if (genres.isEmpty() || isEmpty()) return emptyList()
    val count = HashMap<String, Int>()
    for (entry in this) for (genre in entry.genres) count.merge(genre, 1, Int::plus)
    fun weight(genre: String) = count[genre]?.let { ln(1 + size / it.toDouble()) } ?: 0.0
    fun length(some: Set<String>) = sqrt(some.sumOf { weight(it).let { one -> one * one } })
    val mine = length(genres)
    if (mine == 0.0) return emptyList()
    val name = titleKey(title)
    return mapNotNull { entry ->
        val shared = entry.genres.filter { it in genres }
        // One genre in common is chance, unless there is no other to have.
        if (shared.size < minOf(2, genres.size) || entry.titleKey == name || entry.mature && !mature || entry in own) return@mapNotNull null
        val alike = shared.sumOf { weight(it).let { one -> one * one } } / (mine * length(entry.genres))
        // Among those that are equally close: of the same kind, liked, and with something to read.
        val more = (if (kind != null && entry.kind == kind) 0.06 else 0.0) + (entry.rating ?: 5f) / 10 * 0.12 + (if ((entry.chapters ?: 0) >= 10) 0.04 else 0.0)
        entry to alike + more
    }.sortedWith(compareByDescending<Pair<Entry, Double>> { it.second }.thenBy { it.first.titleKey }).map { it.first }.distinctBy { it.titleKey }.take(most)
}
