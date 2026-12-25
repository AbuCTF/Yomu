package yomu.sources.open

import java.io.File
import java.io.IOException
import kotlinx.coroutines.withTimeoutOrNull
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
import yomu.sources.shelf.Inside
import yomu.sources.shelf.Kept
import yomu.sources.shelf.decode

/**
 * Pepper&Carrot by David Revoy, https://www.peppercarrot.com. CC BY 4.0.
 *
 * The site publishes one index file for apps and promises not to change its format. One series per
 * language, so the series id is the site's own language code.
 *
 * @param sharp the large files, about ten times the download. Off suits phones and slow lines.
 * @param inside has the first episodes and the index as it was when the app was made, for a first start without a connection
 * @param folder the newest index is kept there
 * @param patience how many milliseconds a screen waits for the site before it shows the index that is there
 */
class PepperCarrotSource(
    client: OkHttpClient,
    site: HttpUrl = "https://www.peppercarrot.com/".toHttpUrl(),
    private val languages: List<String> = listOf("en"),
    private val sharp: Boolean = false,
    override val limits: Limits = Limits(requestsPerSecond = 1.0, atOnce = 1),
    private val inside: Inside? = null,
    folder: File? = null,
    private val patience: Long = 2_000,
    private val now: () -> Long = System::currentTimeMillis,
) : ChapterSource {
    override val id = "peppercarrot"
    override val name = "Pepper&Carrot"

    private val client = SourceClient(client, site, limits = limits)
    private val files = site.newBuilder().addPathSegment("0_sources").build()
    private val kept = Kept(folder)

    override suspend fun browse(cursor: String?): Paged<SeriesCard> {
        val episodes = newestOrKnown()
        return Paged(languages.map { card(it, episodes) }.filter { it.chapterCount != 0 })
    }

    override suspend fun search(query: String, cursor: String?): Paged<SeriesCard> {
        val words = query.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() && it != "and" }
        if (words.isEmpty() || !words.all { word -> SEARCH_WORDS.any { it.startsWith(word) } }) return Paged(emptyList())
        // It is found without internet too. How many episodes there are is known later.
        return try { browse() } catch (_: IOException) { Paged(languages.map { card(it, emptyList()).copy(chapterCount = null) }) }
    }

    override suspend fun series(key: SeriesKey): Series = Series(
        // Its chapters are asked for right after this, and the site doesn't have to be waited for twice.
        card = card(key.series, known() ?: episodes()),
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
        // Somebody who has a list already is better off with "could not look" than with an older one.
        val chapters = (if (marker == null) newestOrKnown() else episodes()).filter { key.series in it.languages }.map { episode ->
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

    override fun isInside(chapter: ChapterKey): Boolean = pagesInside(chapter) != null

    /** Those are the small files. */
    private fun pagesInside(chapter: ChapterKey) = if (sharp) null else inside?.pages(chapter)

    override suspend fun pages(chapter: ChapterKey): List<PageRef> {
        pagesInside(chapter)?.let { return it }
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
        val index = try {
            client.json(files.newBuilder().addPathSegment(INDEX).build(), LIST, what = "the episode list").also { if (inOrder(it).isNotEmpty()) keep(it) }
        } catch (e: SourceException) {
            // Not for a passing fault: the older index gives other pages, and a download in progress would mix the two.
            if (e.problem != Problem.GONE) throw e
            client.running("The Pepper&Carrot site") {
                client.json(files.newBuilder().addPathSegment("episodes.json").build(), LIST, what = "the episode list")
            }
        }
        return inOrder(index)
    }

    /** After a site that didn't answer, the next look at the same screen doesn't wait for it once more. */
    @Volatile private var quietUntil = 0L

    /** For a look at what there is, an index from the last time will do when the site can't be reached or takes its time. */
    private suspend fun newestOrKnown(): List<Episode> {
        val known = known() ?: return episodes()
        if (quietUntil - now() in 1..QUIET) return known
        val found = try {
            withTimeoutOrNull(patience) { episodes() }
        } catch (_: IOException) { null } catch (_: SourceException) { null }
        if (found.isNullOrEmpty()) quietUntil = now() + QUIET
        return found?.ifEmpty { null } ?: known
    }

    /** The one from the last time or the one from the app, which can be the newer one after an update. */
    private fun known(): List<Episode>? = listOfNotNull(kept.read(KEPT), inside?.read("inside/$id/$INDEX"))
        .mapNotNull { decode(it, LIST) }.map(::inOrder).filter { it.isNotEmpty() }.maxByOrNull { it.size }

    private fun keep(index: List<Episode>) = kept.write(KEPT, SourceClient.lenient.encodeToString(LIST, index).encodeToByteArray())

    private fun inOrder(index: List<Episode>) = index.filter { it.number > 0 }.sortedBy { it.number }

    private companion object {
        const val INDEX = "episodes-v1.json"
        const val KEPT = "peppercarrot.json"
        const val QUIET = 60_000L
        val LIST = ListSerializer(Episode.serializer())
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
