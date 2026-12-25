package yomu.sources.search

import yomu.source.PageRef
import yomu.source.Paged

/**
 * An outside service that knows a series by all its names and knows where it is officially published. It has no chapters.
 *
 * The typed words are sent to it. Tell the user so before the first search, and give them a switch: off means
 * [TitleSearch] gets null instead.
 */
interface TitleLookup {
    val name: String

    /** Shown wherever its answers are shown. The services ask for it. */
    val credit: String

    /** Best match first. Throws the same things as a source. */
    suspend fun find(words: String): List<KnownTitle>

    /** The same for a lookup that asks more than one place, and may know something although one of them didn't answer. */
    suspend fun ask(words: String): Answer = Answer(find(words))

    /** [trouble] is why there could be more than these [titles]. */
    class Answer(val titles: List<KnownTitle>, val trouble: Exception? = null)
}

/**
 * What many people read, whether Yomu can get it or not. For everything that isn't also a [yomu.sources.shelf.ShelfItem] there is
 * no download: show the title, what it is about and [KnownTitle.places], and nothing that looks like a way to get it.
 *
 * The same credit and the same switch as for [TitleLookup]. No typed words are sent, only what was picked here.
 */
interface TitleCharts {
    /** [cursor] is [Paged.next] of the page before, handed back unread. */
    suspend fun chart(chart: Chart, kind: TitleKind? = null, cursor: String? = null): Paged<KnownTitle>
}

enum class Chart { POPULAR, RISING, BEST_RATED }

enum class TitleKind { MANHWA, MANGA, MANHUA }

data class KnownTitle(
    /** The service's own id. */
    val id: String,
    val title: String,
    /** In the language it was made in: "나 혼자만 레벨업". */
    val original: String? = null,
    /** The original in Latin letters: "Na Honjaman Level Up". */
    val romanized: String? = null,
    val otherTitles: List<String> = emptyList(),
    /** Official places to read or buy it. Empty means none is known, not that there is none. */
    val places: List<OfficialPlace> = emptyList(),
    /** The service's page about it. */
    val webUrl: String? = null,
    val kind: TitleKind? = null,
    val authors: List<String> = emptyList(),
    /** For a card. Only the titles in Yomu's own list have one. */
    val line: String? = null,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    val finished: Boolean? = null,
    val mature: Boolean = false,
    /**
     * The publisher's cover, from the service. It is only there to be shown small next to the title: never put one into the
     * app, a screenshot or anything else that is handed on.
     */
    val cover: PageRef? = null,
)

/** [name] comes from the list in this app, not from the service. [language] is that of the edition there: "en", "pt-BR". */
data class OfficialPlace(val name: String, val url: String, val language: String? = null)
