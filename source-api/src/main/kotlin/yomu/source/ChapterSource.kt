package yomu.source

import java.math.BigDecimal
import java.time.Instant

data class SeriesKey(val source: String, val series: String) {
    fun chapter(id: String) = ChapterKey(source, series, id)
}

val ChapterKey.seriesKey: SeriesKey get() = SeriesKey(source, series)

/**
 * A place chapters come from: one server the user added, or one open catalog.
 * Throws the same things as [PageSource.pages].
 */
interface ChapterSource : PageSource {
    /** What the user sees: "Komga at home", "Pepper&Carrot". */
    val name: String

    suspend fun series(key: SeriesKey): Series

    /**
     * All chapters, first to last, or null when nothing changed since [marker].
     *
     * An empty list for a series that had chapters is a fault at the source. Never delete anything because of it.
     *
     * @param marker from the last [ChapterList], to make the check for new chapters cheap. Empty for all chapters as they are now. Null for
     *   somebody who sees the series for the first time: a source that has an older list may give that one when it can't ask
     */
    suspend fun chapters(key: SeriesKey, marker: String? = null): ChapterList?

    /** Series in the source's own order. [cursor] is [Paged.next] of the page before, handed back unread. */
    suspend fun browse(cursor: String? = null): Paged<SeriesCard>

    suspend fun search(query: String, cursor: String? = null): Paged<SeriesCard>

    /**
     * Where a browser shows [chapter], for somebody who wants to read one there that this source doesn't hand out. Null where nobody can
     * tell. It asks nobody, and never holds a password or a key.
     */
    fun pageOf(chapter: ChapterKey): String? = null

    /** Tries the address and the sign-in. Run it when the user adds the source, and show the warnings. */
    suspend fun check(): SourceCheck = SourceCheck()
}

/** A source whose site has both on one page, and so is asked for that only once. */
interface WholeSource {
    suspend fun whole(key: SeriesKey): Whole
}

/** What the source says of a series, and all of its chapters. */
suspend fun ChapterSource.whole(key: SeriesKey): Whole {
    if (this is WholeSource) return whole(key)
    val series = series(key)
    // Nobody needs the chapters of one that may not be downloaded.
    return Whole(series, if (series.rights.mayDownload) chapters(key) ?: ChapterList(emptyList()) else ChapterList(emptyList()))
}

/** [next] is null on the last page. */
data class Paged<out T>(val items: List<T>, val next: String? = null)

data class SourceCheck(val serverName: String? = null, val version: String? = null, val warnings: List<String> = emptyList())

data class ChapterList(val chapters: List<Chapter>, val marker: String? = null)

data class Whole(val series: Series, val list: ChapterList)

/** A series as it looks in a list. [otherTitles] lets one search match the English, romanized and original name. */
data class SeriesCard(
    val key: SeriesKey,
    val title: String,
    val otherTitles: List<String> = emptyList(),
    val cover: PageRef? = null,
    val chapterCount: Int? = null,
    /** Null where the source doesn't say. */
    val finished: Boolean? = null,
    /** As the source writes them, if it says them in a list already. */
    val genres: List<String> = emptyList(),
)

enum class Layout { VERTICAL, LEFT_TO_RIGHT, RIGHT_TO_LEFT }

data class Series(
    val card: SeriesCard,
    val rights: Rights,
    val authors: List<String> = emptyList(),
    val description: String? = null,
    /** "en", "pt-BR", "zh-Hant". */
    val language: String? = null,
    /** Null when the source does not say. The reader then decides from the page shapes. */
    val layout: Layout? = null,
    val finished: Boolean? = null,
    val webUrl: String? = null,
    /** Who drew it, when the source names them apart from the author. */
    val artist: String? = null,
    /** The publisher, the serialization, or the place it comes from. */
    val publisher: String? = null,
    /** "Ongoing", "Completed". */
    val status: String? = null,
    /** Genres and themes, in the source's own words. */
    val genres: List<String> = emptyList(),
)

/**
 * Chapters are ordered by their place in the list. [number] is only a label, and text, because
 * 10.1 and 10.10 are two chapters but the same decimal.
 */
data class Chapter(
    val key: ChapterKey,
    val title: String,
    val number: String? = null,
    val volume: String? = null,
    val published: Instant? = null,
    /** Different when the pages are different. Null when the source cannot tell. */
    val revision: String? = null,
    val pageCount: Int? = null,
    /** Known before the download starts, for "this needs 340 MB". */
    val bytes: Long? = null,
) {
    val numberValue: BigDecimal? get() = number?.trim()?.toBigDecimalOrNull()
}
