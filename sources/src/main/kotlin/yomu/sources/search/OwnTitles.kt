package yomu.sources.search

import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The titles in Yomu's own list first, and then what the [service] adds to them. The list is on the phone, so it also
 * answers without the internet, and when the service is switched off ([service] is null) or can't answer.
 *
 * @param patience how long the service may keep the list's own answer waiting. Less than [TitleSearch] waits for both
 */
class OwnTitles(private val service: TitleLookup?, private val patience: Long = 5_000, private val list: () -> List<KnownTitle>) : TitleLookup {
    override val name = service?.name ?: "Yomu"
    override val credit = service?.credit.orEmpty()

    override suspend fun find(words: String): List<KnownTitle> {
        val typed = Title(words)
        if (typed.words.isEmpty()) return emptyList()
        val own = list().map { it to it.names().minOf { name -> fit(typed, name) } }.filter { it.second != Fit.REST }.sortedBy { it.second }.map { it.first }.take(MOST)
        if (own.isEmpty()) return service?.find(words).orEmpty()
        val more = try {
            withTimeoutOrNull(patience) { service?.find(words) }.orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        val left = more.toMutableList()
        val joined = own.map { title ->
            val keys = title.names().mapTo(HashSet()) { it.key }
            // One of them at most. A second one with the same name is another series.
            val same = left.filter { it.kind == null || title.kind == null || it.kind == title.kind }
            val twin = same.firstOrNull { titleKey(it.title) in keys || it.original?.let(::titleKey) in keys } ?: same.firstOrNull { other -> other.names().any { it.key in keys } }
            if (twin == null) title else title.with(twin).also { left -= twin }
        }
        return joined + left
    }

    private fun KnownTitle.names() = (listOfNotNull(title, original, romanized) + otherTitles).map(::Title).filter { it.key.isNotEmpty() }

    /** The other names count too: a server may have the series under one of them. */
    private fun KnownTitle.with(twin: KnownTitle) = copy(
        original = original ?: twin.original,
        romanized = romanized ?: twin.romanized,
        otherTitles = (otherTitles + twin.title + twin.otherTitles).distinct(),
        places = (places + twin.places).distinctBy { it.name to it.language },
        webUrl = twin.webUrl,
    )

    companion object {
        private const val MOST = 10

        /** Whether all of [title] is from the list, so that no service has to be credited for it. The list has no pages about its titles. */
        fun isOwn(title: KnownTitle) = title.id.startsWith("yomu:") && title.webUrl == null
    }
}
