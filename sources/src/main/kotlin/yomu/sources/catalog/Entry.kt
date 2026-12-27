package yomu.sources.catalog

import java.time.Instant
import yomu.source.PageRef
import yomu.source.Paged
import yomu.source.SeriesKey
import yomu.sources.search.Names
import yomu.sources.search.titleKey

/** Where a comic was drawn, as its site says it. That mostly also says how it is read. */
enum class Kind { MANHWA, MANHUA, MANGA, COMIC }

/** Whether there will be more of it. */
enum class Stand { GOES_ON, PAUSED, ENDED_EARLY, FINISHED }

/** What the list of a partner says of one of its comics. Null, or nothing, is what it doesn't say. */
data class Entry(
    val key: SeriesKey,
    val title: String,
    /** The address of its cover. [Listed.cover] says how to ask for it. */
    val cover: String? = null,
    /** How many chapters it has. Some sites only say the number of the newest one, which is close to that. */
    val chapters: Int? = null,
    /** The number of the newest one, where a site says that instead: "53.2". */
    val last: String? = null,
    /** When the newest chapter came. */
    val newest: Instant? = null,
    val stand: Stand? = null,
    val kind: Kind? = null,
    /** As [Genres] writes them, so that all partners have the same words. */
    val genres: Set<String> = emptySet(),
    /** Not for children, by its genres. */
    val mature: Boolean = false,
    /** What the readers of the site give it, of ten. */
    val rating: Float? = null,
    /** Its author, or who drew it. */
    val maker: String? = null,
    /** Its place in the site's own order. One with a newer chapter has a higher one. Only for comics of the same site. */
    val rank: Long = 0,
) {
    /** Made ready to be compared with what somebody types. Only for those that are looked at like that. */
    internal val names: Names by lazy(LazyThreadSafetyMode.PUBLICATION) { Names(title) }

    /** The same for the same title, however it is written. */
    internal val titleKey: String by lazy(LazyThreadSafetyMode.PUBLICATION) { titleKey(title) }
}

/** One page of a list. [pages] is how many there are, if the site says so. [barred] is what is on it and has no place in Yomu. */
class ListPage(val entries: List<Entry>, val next: String? = null, val pages: Int? = null, val barred: Set<String> = emptySet())

/** A genre that a list is silent about. Its comics are asked for by the [id] that the site has for it. */
class GenreApart(val id: String, val words: String) {
    /** Its comics have no place in Yomu. */
    internal val bars = Genres.read(listOf(words)).barred

    /** Whether a comic of it is shown to everybody, or at all, hangs on this. */
    internal val decides = bars || Genres.read(listOf(words)).mature
}

/**
 * A partner whose whole list fits on the phone. Then somebody can look through it in every way at once, also without internet, and the site is
 * asked for each page only now and then, instead of at every tap.
 */
interface Listed {
    val id: String
    val name: String

    /** The comics with the newest chapters first. [cursor] is [ListPage.next] of the page before, handed back unread. */
    suspend fun listed(cursor: String? = null): ListPage

    fun cover(address: String): PageRef

    /** What the list doesn't say of the genres. Those that decide whether a comic is shown at all come first. */
    val genresApart: List<GenreApart> get() = emptyList()

    /** The ids of the comics in one of [genresApart], those that came to the site last first. */
    suspend fun ofGenre(genre: String, cursor: String? = null): Paged<String> = Paged(emptyList())

    /** When the newest chapters came, by the ids of their comics, for a site whose list doesn't say it. */
    suspend fun lately(): Map<String, Instant> = emptyMap()
}
