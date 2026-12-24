package yomu.sources.search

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
}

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
)

/** [name] comes from the list in this app, not from the service. [language] is that of the edition there: "en", "pt-BR". */
data class OfficialPlace(val name: String, val url: String, val language: String? = null)
