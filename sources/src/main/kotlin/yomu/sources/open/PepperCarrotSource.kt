package yomu.sources.open

import java.io.IOException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import yomu.source.Chapter
import yomu.source.ChapterKey
import yomu.source.ChapterList
import yomu.source.ChapterSource
import yomu.source.Layout
import yomu.source.Limits
import yomu.source.PageRef
import yomu.source.Paged
import yomu.source.Permission
import yomu.source.Problem
import yomu.source.Rights
import yomu.source.Series
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.source.SourceException
import yomu.sources.marker
import yomu.sources.net.SourceClient

/**
 * Pepper&Carrot by David Revoy, https://www.peppercarrot.com. CC BY 4.0.
 *
 * The site publishes one index file for apps and promises not to change its format. One series per
 * language, so the series id is the site's own language code.
 *
 * @param sharp the large files, about ten times the download. Off suits phones and slow lines.
 */
class PepperCarrotSource(
    client: OkHttpClient,
    site: HttpUrl = "https://www.peppercarrot.com/".toHttpUrl(),
    private val languages: List<String> = listOf("en"),
    private val sharp: Boolean = false,
    override val limits: Limits = Limits(requestsPerSecond = 1.0, atOnce = 1),
) : ChapterSource {
    override val id = "peppercarrot"
    override val name = "Pepper&Carrot"

    private val client = SourceClient(client, site, limits = limits)
    private val files = site.newBuilder().addPathSegment("0_sources").build()

    override suspend fun browse(cursor: String?): Paged<SeriesCard> {
        val episodes = episodes()
        return Paged(languages.map { card(it, episodes) }.filter { it.chapterCount != 0 })
    }

    override suspend fun search(query: String, cursor: String?): Paged<SeriesCard> {
        val words = query.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() && it != "and" }
        if (words.isEmpty() || !words.all { word -> SEARCH_WORDS.any { it.startsWith(word) } }) return Paged(emptyList())
        // It is found without internet too. How many episodes there are is known later.
        return try { browse() } catch (_: IOException) { Paged(languages.map { card(it, emptyList()).copy(chapterCount = null) }) }
    }

    override suspend fun series(key: SeriesKey): Series = Series(
        card = card(key.series, episodes()),
        rights = Rights(
            Permission.OPEN_LICENSE,
            license = "CC-BY-4.0",
            licenseUrl = "https://creativecommons.org/licenses/by/4.0/",
            credit = "Pepper&Carrot by David Revoy, peppercarrot.com, CC BY 4.0",
            statedAt = "https://www.peppercarrot.com/en/license/index.html",
        ),
        authors = listOf("David Revoy"),
        description = "Pepper, a young witch, and her cat Carrot live in a world of potions, magic and creatures.",
        language = key.series,
        layout = Layout.LEFT_TO_RIGHT,
        finished = false,
        webUrl = "https://www.peppercarrot.com/${key.series}/webcomics/peppercarrot.html",
    )

    override suspend fun chapters(key: SeriesKey, marker: String?): ChapterList? {
        val chapters = episodes().filter { key.series in it.languages }.map { episode ->
            Chapter(
                key = key.chapter(episode.name),
                title = episode.title,
                number = episode.number.toString(),
                revision = "${episode.lastPage}${if (sharp) "/sharp" else ""}",
                pageCount = episode.pageFiles()?.size,
            )
        }
        return ChapterList(chapters, chapters.marker()).takeIf { it.marker != marker }
    }

    override suspend fun pages(chapter: ChapterKey): List<PageRef> {
        val episode = episodes().firstOrNull { it.name == chapter.chapter && chapter.series in it.languages }
            ?: throw SourceException(Problem.GONE, "This episode is not available in this language")
        // A chapter with a hole in it must not count as complete.
        val files = episode.pageFiles() ?: throw SourceException(Problem.BROKEN, "The site lists a page Yomu cannot read")
        return files.map { file ->
            client.image(image(episode, chapter.series, file)).copy(name = file)
        }
    }

    private fun card(language: String, episodes: List<Episode>): SeriesCard {
        val mine = episodes.filter { language in it.languages }
        return SeriesCard(
            key = SeriesKey(id, language),
            title = "Pepper&Carrot",
            otherTitles = listOf("Pepper and Carrot"),
            cover = mine.lastOrNull()?.let { client.image(image(it, language, it.coverFile())) },
            chapterCount = mine.size,
            finished = false,
        )
    }

    private fun image(episode: Episode, language: String, file: String): HttpUrl = files.newBuilder()
        .addPathSegment(episode.name)
        .addPathSegment(if (sharp) "hi-res" else "low-res")
        .addPathSegment("${language}_$file")
        .build()

    /** The fuller index names every file. The older, documented one is enough when it is missing. */
    private suspend fun episodes(): List<Episode> {
        val list = ListSerializer(Episode.serializer())
        val index = try {
            client.json(files.newBuilder().addPathSegment("episodes-v1.json").build(), list, what = "the episode list")
        } catch (e: SourceException) {
            // Not for a passing fault: the older index gives other pages, and a download in progress would mix the two.
            if (e.problem != Problem.GONE) throw e
            client.running("The Pepper&Carrot site") {
                client.json(files.newBuilder().addPathSegment("episodes.json").build(), list, what = "the episode list")
            }
        }
        return index.filter { it.number > 0 }.sortedBy { it.number }
    }

    private companion object {
        val SEARCH_WORDS = listOf("pepper", "carrot", "peppercarrot", "david", "revoy")
    }
}

@Serializable
private class Episode(
    val name: String,
    @SerialName("total_pages") val lastPage: Int = 0,
    @SerialName("translated_languages") val languages: Set<String> = emptySet(),
    val pages: Map<String, String> = emptyMap(),
) {
    /** "ep04_Stroke-of-genius" is episode 4. */
    val number: Int get() = name.removePrefix("ep").takeWhile { it.isDigit() }.toIntOrNull() ?: 0
    val title: String get() = name.substringAfter('_', name).replace('-', ' ')

    private val stem: String get() = "Pepper-and-Carrot_by-David-Revoy_E${twoDigits(number)}"

    fun coverFile(): String = safe(pages["cover"]) ?: "$stem.jpg"

    /** Title strip, story, credits. The page total counts the credits but not the title strip. Null when a page has a name we cannot use. */
    fun pageFiles(): List<String>? {
        if (pages.isEmpty()) return (0..lastPage).map { "${stem}P${twoDigits(it)}.jpg" }
        val story = pages.keys.filter { it.firstOrNull()?.isDigit() == true }
        if (story.any { it.toIntOrNull() == null }) return null
        val names = listOf("title") + story.sortedBy { it.toInt() } + "credits"
        return names.mapNotNull { pages[it] }.map { safe(it) ?: return null }.distinct()
    }

    /** Not `format`, which writes other digits on a phone set to Arabic or Persian. */
    private fun twoDigits(number: Int) = number.toString().padStart(2, '0')

    /** A file name from the index goes into an address, so it has to be a plain name. */
    private fun safe(file: String?): String? = file?.takeIf { it.isNotEmpty() && '/' !in it && '\\' !in it && !it.startsWith('.') }
}
