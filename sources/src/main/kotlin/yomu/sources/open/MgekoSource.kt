package yomu.sources.open

import java.math.BigDecimal
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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
import yomu.sources.catalog.Entry
import yomu.sources.catalog.Genres
import yomu.sources.catalog.ListPage
import yomu.sources.catalog.Listed
import yomu.sources.net.SourceClient

/**
 * Mgeko, https://www.mgeko.cc.
 *
 * Series pages are server-rendered HTML. A series' chapters are all on its `all-chapters` page, and a reader page
 * lists its pictures as image tags. Browse and search pages carry their results as one JSON block.
 */
class MgekoSource(
    client: OkHttpClient,
    site: HttpUrl = "https://www.mgeko.cc/".toHttpUrl(),
    override val limits: Limits = Limits(requestsPerSecond = 1.0, atOnce = 2),
    userAgent: String = "Yomu",
    private val clock: Clock = Clock.systemUTC(),
) : ChapterSource, Listed {
    override val id = "mgeko"
    override val name = "Mgeko"

    private val base = site.newBuilder().build()
    private val client = SourceClient(client, base, limits = limits, userAgent = userAgent)

    override suspend fun browse(cursor: String?): Paged<SeriesCard> = listing(cursor)

    override suspend fun search(query: String, cursor: String?): Paged<SeriesCard> {
        val words = query.trim()
        if (words.isEmpty()) return Paged(emptyList())
        seriesFromLink(words)?.let { key -> return Paged(listOf(series(key).run { card.copy(genres = genres) })) }
        val url = base.newBuilder().addPathSegment("browse-comics").addPathSegment("")
            .apply { if (cursor != null) encodedQuery(cursor.removePrefix("?")) else addQueryParameter("q", words) }
            .build()
        return listing(url)
    }

    private suspend fun listing(cursor: String?): Paged<SeriesCard> {
        val url = if (cursor == null) base.newBuilder().addPathSegment("browse-comics").addPathSegment("").build()
        else base.newBuilder().addPathSegment("browse-comics").addPathSegment("").encodedQuery(cursor.removePrefix("?")).build()
        return listing(url)
    }

    private suspend fun listing(url: HttpUrl): Paged<SeriesCard> {
        val html = page(url)
        val found = listingJson(html) ?: return Paged(emptyList())
        return Paged(found.results.mapNotNull { item ->
            val slug = item.url.trim('/').split('/').lastOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val cover = item.cover?.takeIf { it.isNotBlank() }?.toHttpUrlOrNull()?.let(client::image)
            SeriesCard(
                SeriesKey(id, slug), item.title.trim(), cover = cover,
                chapterCount = item.chapters?.toIntOrNull(),
                finished = item.status?.contains("complete", ignoreCase = true) ?: false,
                genres = item.genres,
            )
        }, found.next?.takeIf { it.isNotBlank() })
    }

    /** The site leaves out what is only for adults, unless somebody asks it not to. Yomu says it each time, so that this stays so. */
    override suspend fun listed(cursor: String?): ListPage {
        val html = page(base.newBuilder().addPathSegment("browse-comics").addPathSegment("").encodedQuery((cursor ?: LATEST).removePrefix("?")).build())
        val found = listingJson(html)
        // The list may have become shorter since the page before. Any other page without a comic is a fault, and not the end.
        val isBeyond = PAGE.find(cursor.orEmpty())?.let { asked -> found?.pages?.let { asked.groupValues[1].toInt() > it } } == true
        if (found == null || found.results.isEmpty() && !isBeyond) throw SourceException(Problem.BROKEN, "Could not read the list of Mgeko")
        val now = clock.instant()
        val barred = HashSet<String>()
        val entries = found.results.mapNotNull { item ->
            val slug = item.url.trim('/').split('/').lastOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = item.title.replace(SPACES, " ").trim().ifEmpty { return@mapNotNull null }
            val genres = Genres.read(item.genres)
            if (genres.barred) {
                barred += slug
                return@mapNotNull null
            }
            Entry(
                SeriesKey(id, slug), title,
                cover = item.cover?.takeIf { it.toHttpUrlOrNull() != null },
                chapters = item.chapters?.trim()?.toDoubleOrNull()?.toInt(),
                // Chapter 34.5 is a new one after chapter 34.
                last = item.chapters?.trim()?.takeIf { it.isNotEmpty() && it.toIntOrNull() == null },
                newest = item.updated?.let { ago(it, now) },
                stand = stand(item.status),
                kind = genres.kind,
                genres = genres.genres,
                mature = genres.mature,
                // Out of five, and zero for one that nobody has said anything about.
                rating = item.rating?.takeIf { it > 0 }?.times(2)?.toFloat(),
            )
        }
        return ListPage(entries, found.next?.takeIf { it.isNotBlank() && found.results.isNotEmpty() }?.let(::safe), found.pages, barred)
    }

    override fun cover(address: String): PageRef = client.image(address.toHttpUrl())

    private fun safe(next: String) = if ("safe_mode=1" in next) next else "$next&safe_mode=1"

    private suspend fun seriesFromLink(text: String): SeriesKey? {
        val raw = LINK.find(text)?.value?.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '>') ?: return null
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!sameHost(url)) return null
        val parts = url.pathSegments.filter { it.isNotBlank() }
        val manga = parts.indexOf("manga")
        if (manga >= 0 && manga + 1 < parts.size) return SeriesKey(id, parts[manga + 1])
        if (parts.firstOrNull() == "reader") {
            val html = page(url)
            val found = MANGA_LINK.find(html)?.groupValues?.get(1)?.takeIf { it.isNotBlank() } ?: return null
            return SeriesKey(id, found)
        }
        return null
    }

    override suspend fun series(key: SeriesKey): Series {
        val url = seriesUrl(key.series)
        val html = page(url)
        val title = plainText(field(TITLE, html).orEmpty())
        if (title.isEmpty()) throw SourceException(Problem.GONE, "This series is no longer on Mgeko")
        val alt = field(ALT, html)?.let { plainText(it) }?.split(',')?.map(String::trim)?.filter { it.isNotEmpty() && it != title }?.distinct().orEmpty()
        val author = field(AUTHOR, html)?.let { plainText(it) }?.takeIf { it.isNotEmpty() && it.lowercase() != "updating" && it.lowercase() != "n/a" }
        val status = field(STATUS, html)?.let { plainText(it) }?.takeIf { it.isNotEmpty() }
        val genres = GENRE.findAll(html).map { plainText(it.groupValues[1]) }.filter { it.isNotEmpty() && it.lowercase() !in TYPES }.distinct().toList()
        val description = field(DESCRIPTION, html)?.let { plainText(it) }
            ?.substringAfter("The Summary is", "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.lowercase() != "soon!" }
        val cover = COVER.find(html)?.groupValues?.get(1)?.let(::unescape)?.toHttpUrlOrNull()?.let(client::image)
        val finished = status?.contains("complete", ignoreCase = true) == true || status?.contains("finished", ignoreCase = true) == true
        return Series(
            card = SeriesCard(key, title, alt, cover, chapterCount = null, finished = finished),
            rights = Rights(
                Permission.CREATOR_SAYS_YES,
                license = "Used with permission",
                licenseUrl = "https://www.mgeko.cc/",
                credit = "$title © Mgeko",
                statedAt = url.toString(),
            ),
            authors = listOfNotNull(author),
            description = description,
            language = "en",
            layout = null,
            finished = finished,
            webUrl = url.toString(),
            publisher = "Mgeko",
            status = status,
            genres = genres,
        )
    }

    override suspend fun chapters(key: SeriesKey, marker: String?): ChapterList? {
        val html = page(seriesUrl(key.series).newBuilder().addPathSegment("all-chapters").addPathSegment("").build())
        val links = CHAPTER_LINK.findAll(html).toList()
        val chapters = links.asSequence().mapIndexedNotNull { i, match ->
            val slug = match.groupValues[1].trim('/')
            if (slug.isEmpty()) return@mapIndexedNotNull null
            val raw = NUMBER.find(slug)?.groupValues?.get(1) ?: slug.substringAfterLast("chapter-", slug)
            val number = if (raw.startsWith("0-")) "0" else raw.replace('-', '.')
            Chapter(
                key = key.chapter(slug),
                title = "Chapter $number",
                number = number,
                // It stands between the link and the next one.
                published = field(CHAPTER_DATE, html.substring(match.range.last, links.getOrNull(i + 1)?.range?.first ?: html.length))?.let { date(plainText(it)) },
                revision = null,
                pageCount = null,
                bytes = null,
            )
        }.distinctBy { it.key }
            .sortedWith(compareBy({ it.number?.toBigDecimalOrNull() ?: BigDecimal(-1) }, { it.key.chapter }))
            .toList()
        val now = fingerprint(chapters.map { "${it.key.chapter} ${it.title} ${it.number}" })
        return if (now == marker) null else ChapterList(chapters, now)
    }

    override suspend fun pages(chapter: ChapterKey): List<PageRef> {
        val slug = chapter.chapter.trim()
        if (slug.isEmpty() || '/' in slug || '\\' in slug) throw SourceException(Problem.BROKEN, "This chapter has no address on Mgeko")
        val html = page(readerUrl(slug))
        val marked = MGR_IMAGE.findAll(html).mapNotNull { match ->
            SRC.find(match.value)?.groupValues?.get(1)?.let(::unescape)
        }.toList()
        val urls = (marked.ifEmpty {
            IMAGE.findAll(html).map { unescape(it.groupValues[1]) }
                .filter { it.contains("cdn_mangaraw") || it.contains("imgsrv5.com/mg1/") || it.contains("imgsrv5.com/mg2/") || it.contains("images.mgeko.cc") }
                .toList()
        }).distinct()
        if (urls.isEmpty()) throw SourceException(Problem.BROKEN, "This chapter has no pages on Mgeko")
        val names = urls.mapIndexed { i, raw -> raw.toHttpUrlOrNull()?.pathSegments?.lastOrNull { it.isNotBlank() } ?: "${i + 1}.jpg" }
        val counts = names.groupingBy { it }.eachCount()
        return urls.mapIndexedNotNull { i, raw ->
            val url = raw.toHttpUrlOrNull() ?: return@mapIndexedNotNull null
            val name = if (counts[names[i]] == 1) names[i] else "${i + 1}-${names[i]}"
            client.image(url).copy(name = name)
        }
    }

    override fun pageOf(chapter: ChapterKey): String? = chapter.chapter.trim().takeIf { it.isNotEmpty() }?.let { readerUrl(it).toString() }

    private suspend fun page(url: HttpUrl): String = client.send(url, accept = "text/html,application/xhtml+xml", headers = BROWSER_HEADERS).text

    private fun seriesUrl(slug: String): HttpUrl = base.newBuilder().addPathSegment("manga").addPathSegment(slug).addPathSegment("").build()

    private fun readerUrl(slug: String): HttpUrl = base.newBuilder().addPathSegment("reader").addPathSegment("en").addPathSegment(slug).addPathSegment("").build()

    private fun sameHost(url: HttpUrl): Boolean = url.host.removePrefix("www.") == base.host.removePrefix("www.")

    private fun listingJson(html: String): Listing? {
        val at = html.indexOf("\"results\"")
        if (at < 0) return null
        val start = html.lastIndexOf('{', at)
        val end = html.indexOf("</script>", at).let { if (it < 0) html.length else it }
        val text = html.substring(start, end).trim().trimEnd(';')
        return try {
            LENIENT.decodeFromString(Listing.serializer(), text)
        } catch (_: SerializationException) {
            null
        }
    }

    /** "Dec. 27, 2026, 8:41 a.m.", as the site writes it. The day is enough, because it doesn't say of which place the hour is. */
    private fun date(text: String): Instant? {
        val (month, day, year) = DATE.find(text)?.destructured ?: return null
        val number = MONTHS.indexOf(month.lowercase().take(3)) + 1
        return runCatching { LocalDate.of(year.toInt(), number, day.toInt()) }.getOrNull()?.atStartOfDay(ZoneOffset.UTC)?.toInstant()
    }

    private fun field(pattern: Regex, text: String): String? = pattern.find(text)?.groupValues?.get(1)

    private fun plainText(html: String): String = unescape(html.replace(TAG, " ")).replace(SPACES, " ").trim()

    private fun unescape(text: String): String = ENTITY.replace(text) { match ->
        val name = match.groupValues[1]
        when {
            name.startsWith("#x", ignoreCase = true) -> name.drop(2).toIntOrNull(16)?.let(::char) ?: match.value
            name.startsWith("#") -> name.drop(1).toIntOrNull()?.let(::char) ?: match.value
            else -> when (name) {
                "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "
                "hellip" -> "…"; "mdash" -> "—"; "ndash" -> "–"; "rsquo" -> "’"; "lsquo" -> "‘"
                "ldquo" -> "“"; "rdquo" -> "”"; "copy" -> "©"
                else -> match.value
            }
        }
    }

    private fun char(code: Int): String = if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else ""

    private fun fingerprint(lines: List<String>): String =
        MessageDigest.getInstance("SHA-256").digest(lines.joinToString("\n").encodeToByteArray()).take(9).joinToString("") { "%02x".format(it) }

    @Serializable
    private class Listing(val results: List<Item> = emptyList(), val next: String? = null, val pages: Int? = null)

    @Serializable
    private class Item(
        val url: String = "",
        val title: String = "",
        val cover: String? = null,
        val status: String? = null,
        val chapters: String? = null,
        val genres: List<String> = emptyList(),
        val updated: String? = null,
        val rating: Double? = null,
    )

    private companion object {
        const val LATEST = "?sort=latest&safe_mode=1"
        val PAGE = Regex("""\bpage=(\d+)""")
        val LENIENT = Json { ignoreUnknownKeys = true; coerceInputValues = true; explicitNulls = false; isLenient = true }
        val BROWSER_HEADERS = mapOf(
            "Accept-Language" to "en-US,en;q=0.9",
            "Sec-Fetch-Dest" to "document",
            "Sec-Fetch-Mode" to "navigate",
            "Sec-Fetch-Site" to "none",
            "Upgrade-Insecure-Requests" to "1",
        )
        val TITLE = Regex("""<h1[^>]*class="[^"]*novel-title[^"]*"[^>]*>(.*?)</h1>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val ALT = Regex("""<h2[^>]*class="[^"]*alternative-title[^"]*"[^>]*>(.*?)</h2>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val AUTHOR = Regex("""<span[^>]*itemprop="author"[^>]*>(.*?)</span>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val STATUS = Regex("""<strong[^>]*class="(?:ongoing|completed|hiatus)[^"]*"[^>]*>(.*?)</strong>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val GENRE = Regex("""<a[^>]*href="/browse-comics/\?[^"]*"[^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val DESCRIPTION = Regex("""<p[^>]*class="[^"]*description[^"]*"[^>]*>(.*?)</p>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val COVER = Regex("""<meta[^>]+property="og:image"[^>]+content="([^"]+)"""", RegexOption.IGNORE_CASE)
        val CHAPTER_LINK = Regex("""<a[^>]*href="/reader/en/([^"]+)"[^>]*>""", RegexOption.IGNORE_CASE)
        val CHAPTER_DATE = Regex("""<time[^>]*\bdatetime="([^"]*)"""", RegexOption.IGNORE_CASE)
        val DATE = Regex("""([A-Za-z]{3,9})\.?\s+(\d{1,2}),\s+(\d{4})""")
        val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
        val MANGA_LINK = Regex("""href="/manga/([^"/]+)/""", RegexOption.IGNORE_CASE)
        val NUMBER = Regex("""chapter-([0-9]+(?:-[0-9]+)?)-eng-li""", RegexOption.IGNORE_CASE)
        val IMAGE = Regex("""<img[^>]*\bsrc="([^"]+)"[^>]*>""", RegexOption.IGNORE_CASE)
        val MGR_IMAGE = Regex("""<img[^>]*class="[^"]*mgr-page[^"]*"[^>]*>""", RegexOption.IGNORE_CASE)
        val SRC = Regex("\\bsrc=\"([^\"]+)\"", RegexOption.IGNORE_CASE)
        val TAG = Regex("""<[^>]+>""")
        val SPACES = Regex("""\s+""")
        val ENTITY = Regex("""&(#x[0-9a-fA-F]{1,6}|#\d{1,7}|\w+);""")
        val TYPES = setOf("manhwa", "manhua", "manga", "webtoon", "webtoons")
        val LINK = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    }
}
