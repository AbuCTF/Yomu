package yomu.sources.open

import java.math.BigDecimal
import java.security.MessageDigest
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.SerialName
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
import yomu.source.Whole
import yomu.source.WholeSource
import yomu.sources.catalog.Entry
import yomu.sources.catalog.GenreApart
import yomu.sources.catalog.Genres
import yomu.sources.catalog.ListPage
import yomu.sources.catalog.Listed
import yomu.sources.net.SourceClient

/**
 * Thunderscans EN, https://en-thunderscans.com.
 *
 * A WordPress site with the mangareader theme. The series page has the details and the chapter list as plain HTML;
 * a chapter page has its pages in one `ts_reader.run({...})` JSON block. The pages are kept in the order that block
 * lists them, because the numbers in their file names are not always that order.
 *
 * @param site the address of the site, so that tests can point it at a fake one
 * @param limits the site is asked slowly and by one or two at a time, as its rules say
 */
class ThunderscansSource(
    client: OkHttpClient,
    site: HttpUrl = "https://en-thunderscans.com/".toHttpUrl(),
    override val limits: Limits = Limits(requestsPerSecond = 1.0, atOnce = 2),
    userAgent: String = "Yomu",
    private val clock: Clock = Clock.systemUTC(),
) : ChapterSource, WholeSource, Listed {
    override val id = "thunderscans"
    override val name = "Thunderscans EN"

    private val base = site.newBuilder().build()
    private val client = SourceClient(client, base, limits = limits, userAgent = userAgent)

    override suspend fun browse(cursor: String?): Paged<SeriesCard> {
        val page = cursor?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val url = base.newBuilder().addPathSegment("comics").addPathSegment("")
            .apply { if (page > 1) addQueryParameter("page", page.toString()) }.build()
        val html = page(url)
        val last = PAGE.findAll(html).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: page
        return Paged(cards(html), next = if (page < last) (page + 1).toString() else null)
    }

    override suspend fun search(query: String, cursor: String?): Paged<SeriesCard> {
        val words = query.trim()
        if (words.isEmpty()) return Paged(emptyList())
        seriesFromLink(words)?.let { key -> return Paged(listOf(series(key).run { card.copy(genres = genres) })) }
        return Paged(cards(page(base.newBuilder().addQueryParameter("s", words).build())))
    }

    /** A pasted link to the site, or to one of its chapters, becomes the series that it leads to. */
    private suspend fun seriesFromLink(text: String): SeriesKey? {
        val raw = LINK.find(text)?.value?.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '>') ?: return null
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!sameHost(url)) return null
        val parts = url.pathSegments.filter { it.isNotBlank() }
        val at = parts.indexOf("comics")
        if (at >= 0 && at + 1 < parts.size) return SeriesKey(id, parts[at + 1])
        if (at >= 0 || parts.isEmpty()) return null
        // A chapter page has a link back to its series.
        val html = page(url)
        for (match in SERIES_LINK.findAll(html)) {
            val href = unescape(match.groupValues[2])
            val link = href.toHttpUrlOrNull() ?: base.resolve(href) ?: continue
            if (!sameHost(link)) continue
            val path = link.pathSegments.filter { it.isNotBlank() }
            val series = path.indexOf("comics")
            if (series >= 0 && series + 1 < path.size) return SeriesKey(id, path[series + 1])
        }
        return null
    }

    override suspend fun series(key: SeriesKey): Series = series(key, page(seriesUrl(key.series)))

    override suspend fun whole(key: SeriesKey): Whole {
        val html = page(seriesUrl(key.series))
        return Whole(series(key, html), chapters(key, html))
    }

    private fun series(key: SeriesKey, html: String): Series {
        val url = seriesUrl(key.series)
        val title = plainText(field(TITLE, html).orEmpty())
        if (title.isEmpty()) throw SourceException(Problem.GONE, "This series is no longer on Thunderscans")

        val info = info(html)
        val status = info["status"] ?: plainText(field(STATUS, html).orEmpty())
        val finished = when {
            status.contains("ongoing", ignoreCase = true) -> false
            status.contains("complete", ignoreCase = true) || status.contains("finished", ignoreCase = true) -> true
            else -> null
        }
        val authorNames = info["author"]?.split(',')?.map(String::trim)?.filter { it.isNotEmpty() }.orEmpty()
        val artist = info["artist"]?.trim()?.takeIf { it.isNotEmpty() }
        val authors = authorNames.ifEmpty { listOfNotNull(artist) }
        val publisher = info["serialization"]?.trim()?.takeIf { it.isNotEmpty() } ?: "Thunderscans EN"
        val cover = coverOn(html)
        val alt = field(ALT, html)?.let { plainText(it) }?.split(" / ")?.map(String::trim)?.filter { it.isNotEmpty() && it != title }?.distinct().orEmpty()
        val genres = GENRE.findAll(html).map { plainText(it.groupValues[1]) }.filter { it.isNotEmpty() }.distinct().toList()
        val description = field(ABOUT, html)?.let { plainText(it) }?.takeIf { it.isNotEmpty() }

        return Series(
            card = SeriesCard(key, title, alt, cover, chapterCount = null, finished = finished),
            rights = Rights(
                Permission.CREATOR_SAYS_YES,
                license = "Used with permission",
                licenseUrl = "https://en-thunderscans.com/",
                credit = "$title © Thunderscans EN",
                statedAt = url.toString(),
            ),
            authors = authors,
            description = description,
            language = "en",
            // Most are long strips, but some are pages and a few mix both. The check of the pages says which.
            layout = if (info["type"]?.trim().equals("Manga", ignoreCase = true) == true) Layout.RIGHT_TO_LEFT else null,
            finished = finished,
            webUrl = url.toString(),
            artist = artist?.takeIf { it !in authors },
            publisher = publisher,
            status = status.takeIf { it.isNotEmpty() },
            genres = genres,
        )
    }

    override suspend fun chapters(key: SeriesKey, marker: String?): ChapterList? = chapters(key, page(seriesUrl(key.series))).takeIf { it.marker != marker }

    private fun chapters(key: SeriesKey, html: String): ChapterList {
        val chapters = chapterEntries(html).map { entry ->
            Chapter(
                key = key.chapter(entry.slug),
                title = entry.title,
                number = entry.number,
                published = entry.published,
                revision = null,
                pageCount = null,
                bytes = null,
            )
        }.distinctBy { it.key }
            .sortedWith(compareBy({ it.number?.toBigDecimalOrNull() ?: BigDecimal(-1) }, { it.key.chapter }))
        return ChapterList(chapters, fingerprint(chapters.map { "${it.key.chapter} ${it.title} ${it.number}" }))
    }

    override suspend fun pages(chapter: ChapterKey): List<PageRef> {
        val slug = chapter.chapter.trim()
        if (slug.isEmpty() || '/' in slug || '\\' in slug) throw SourceException(Problem.BROKEN, "This chapter has no address on Thunderscans")
        val chapterPage = chapterUrl(slug)
        val config = readerConfig(page(chapterPage))
        if (config.isProtected || !config.unlockToken.isNullOrBlank()) {
            throw SourceException(Problem.NOT_ALLOWED, "This chapter isn’t available on Thunderscans")
        }
        val chosen = config.sources.firstOrNull { it.source == config.defaultSource && it.images.isNotEmpty() }
            ?: config.sources.firstOrNull { it.images.isNotEmpty() }
        val images = chosen?.images.orEmpty()
        if (images.isEmpty()) throw SourceException(Problem.BROKEN, "This chapter has no pages on Thunderscans")

        val urls = images.map { raw ->
            raw.toHttpUrlOrNull() ?: chapterPage.resolve(raw) ?: throw SourceException(Problem.BROKEN, "The chapter lists a page Yomu cannot read")
        }
        val bases = urls.mapIndexed { index, url -> url.pathSegments.lastOrNull { it.isNotBlank() }?.takeIf { it.length <= 120 } ?: "${index + 1}.jpg" }
        val counts = bases.groupingBy { it }.eachCount()
        return urls.mapIndexed { index, url ->
            val name = if (counts[bases[index]] == 1) bases[index] else "${index + 1}-${bases[index]}"
            client.image(url).copy(name = name)
        }.distinctBy { it.url }
    }

    override fun pageOf(chapter: ChapterKey): String? = chapter.chapter.trim().takeIf { it.isNotEmpty() }?.let { chapterUrl(it).toString() }

    private suspend fun page(url: HttpUrl): String = client.send(url, accept = "text/html,application/xhtml+xml").text

    private fun seriesUrl(slug: String): HttpUrl = base.newBuilder().addPathSegment("comics").addPathSegment(slug).addPathSegment("").build()

    private fun chapterUrl(slug: String): HttpUrl = base.newBuilder().addPathSegment(slug).addPathSegment("").build()

    private fun readerConfig(html: String): ReaderConfig {
        val at = html.indexOf(READER)
        val end = if (at < 0) -1 else html.indexOf("</script>", at)
        if (at < 0 || end < 0) throw SourceException(Problem.BROKEN, "The chapter page has no list of pages")
        val json = html.substring(at + READER.length, end).trim()
            .removeSuffix(";").trim()
            .removeSuffix(")").trim()
        return try {
            LENIENT.decodeFromString(ReaderConfig.serializer(), json)
        } catch (e: SerializationException) {
            throw SourceException(Problem.BROKEN, "Could not read the list of pages", cause = e)
        }
    }

    private class Entry(val slug: String, val number: String, val title: String, val published: Instant?)

    private fun chapterEntries(html: String): List<Entry> = CHAPTER_ITEM.findAll(html).mapNotNull { match ->
        val number = plainText(match.groupValues[1])
        val href = unescape(match.groupValues[2])
        val inner = match.groupValues[3]
        val link = href.toHttpUrlOrNull() ?: base.resolve(href) ?: return@mapNotNull null
        if (!sameHost(link)) return@mapNotNull null
        val slug = link.pathSegments.lastOrNull { it.isNotBlank() } ?: return@mapNotNull null
        val title = plainText(field(CHAPTER_TITLE, inner).orEmpty()).ifEmpty { "Chapter $number" }
        val published = date(plainText(field(CHAPTER_DATE, inner).orEmpty()))
        Entry(slug, number, title, published)
    }.toList()

    private fun cards(html: String): List<SeriesCard> {
        val out = ArrayList<SeriesCard>()
        val seen = HashSet<String>()
        for (match in SERIES_LINK.findAll(html)) {
            val open = match.groupValues[1]
            val href = unescape(match.groupValues[2])
            val inner = match.groupValues[3]
            val url = href.toHttpUrlOrNull() ?: base.resolve(href) ?: continue
            if (!sameHost(url)) continue
            val parts = url.pathSegments
            val at = parts.indexOf("comics")
            if (at < 0 || at + 1 >= parts.size) continue
            val slug = parts[at + 1].takeIf { it.isNotBlank() } ?: continue
            if (!seen.add(slug)) continue
            val title = plainText(field(TITLE_ATTR, open).orEmpty()).ifEmpty { plainText(field(CARD_TITLE, inner).orEmpty()) }
            if (title.isEmpty()) continue
            val cover = IMG.find(inner)?.value?.let(::imageSource)?.let(::unescape)?.let { source ->
                (source.toHttpUrlOrNull() ?: base.resolve(source))?.let(client::image)
            }
            val status = plainText(field(CARD_STATUS, inner).orEmpty())
            val finished = when {
                status.contains("ongoing", ignoreCase = true) -> false
                status.contains("complete", ignoreCase = true) || status.contains("finished", ignoreCase = true) -> true
                else -> null
            }
            out += SeriesCard(SeriesKey(id, slug), title, cover = cover, chapterCount = null, finished = finished)
        }
        return out
    }

    /** It says nothing of genres and dates. Those come from [ofGenre] and [lately]. Its novels have no pictures to read, so they are left out. */
    override suspend fun listed(cursor: String?): ListPage {
        val page = cursor?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val html = page(base.newBuilder().addPathSegment("comics").addPathSegment("").addQueryParameter("page", page.toString()).addQueryParameter("order", "update").build())
        val seen = HashSet<String>()
        val all = SERIES_LINK.findAll(html).filter { CARD in it.groupValues[3] }.mapNotNull { match ->
            val slug = slugOf(match.groupValues[2])?.takeIf(seen::add) ?: return@mapNotNull null
            val inner = match.groupValues[3]
            val title = plainText(field(TITLE_ATTR, match.groupValues[1]).orEmpty()).ifEmpty { plainText(field(CARD_TITLE, inner).orEmpty()) }.ifEmpty { return@mapNotNull null }
            val number = field(CARD_CHAPTER, inner)?.let { NUMBER.find(plainText(it))?.value }
            val isNovel = NOVEL in inner || title.endsWith("[Novel]", ignoreCase = true) || field(CARD_TYPE, inner).equals("Novel", ignoreCase = true)
            isNovel to Entry(
                SeriesKey(id, slug), title,
                cover = IMG.find(inner)?.value?.let(::imageSource)?.let(::unescape)?.let { it.toHttpUrlOrNull() ?: base.resolve(it) }?.toString(),
                chapters = number?.toDoubleOrNull()?.toInt(),
                last = number,
                stand = stand(plainText(field(CARD_STATUS, inner).orEmpty())),
                kind = Genres.kindOf(field(CARD_TYPE, inner)),
                rating = field(CARD_SCORE, inner)?.trim()?.toFloatOrNull()?.takeIf { it > 0 },
            )
        }.toList()
        if (all.isEmpty()) {
            // The list has become shorter since the page before.
            if (page > 1 && LIST in html) return ListPage(emptyList())
            throw SourceException(Problem.BROKEN, "Could not read the list of Thunderscans")
        }
        val last = PAGE_NUMBER.findAll(html).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: page
        return ListPage(all.filterNot { it.first }.map { it.second }, next = if (page < last) (page + 1).toString() else null, pages = maxOf(page, last))
    }

    override fun cover(address: String): PageRef = client.image(address.toHttpUrl())

    override val genresApart: List<GenreApart> = GENRES

    override suspend fun ofGenre(genre: String, cursor: String?): Paged<String> {
        val page = cursor?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val html = page(base.newBuilder().addPathSegment("comics").addPathSegment("").addQueryParameter("page", page.toString()).addQueryParameter("order", "latest").addQueryParameter("genre[]", genre).build())
        val slugs = SERIES_LINK.findAll(html).filter { CARD in it.groupValues[3] }.mapNotNull { slugOf(it.groupValues[2]) }.distinct().toList()
        // A genre can be empty, but only the site's own page can say that. Any other one would open what is kept back by its genre.
        if (slugs.isEmpty()) return if (LIST in html) Paged(emptyList()) else throw SourceException(Problem.BROKEN, "Could not read a genre of Thunderscans")
        val last = PAGE_NUMBER.findAll(html).mapNotNull { it.groupValues[1].toIntOrNull() }.maxOrNull() ?: page
        return Paged(slugs, next = if (page < last) (page + 1).toString() else null)
    }

    /** The front page says it of the comics that had a new chapter last. */
    override suspend fun lately(): Map<String, Instant> {
        val now = clock.instant()
        return page(base).split(CARD_START).drop(1).mapNotNull { card ->
            val slug = SERIES_LINK.find(card)?.let { slugOf(it.groupValues[2]) } ?: return@mapNotNull null
            // The newest chapter is the first.
            val since = field(CARD_AGE, card)?.let { ago(plainText(it), now) } ?: return@mapNotNull null
            slug to since
        }.toMap()
    }

    private fun slugOf(href: String): String? {
        val address = unescape(href)
        val url = address.toHttpUrlOrNull() ?: base.resolve(address) ?: return null
        if (!sameHost(url)) return null
        val at = url.pathSegments.indexOf("comics")
        return url.pathSegments.getOrNull(at + 1)?.takeIf { at >= 0 && it.isNotBlank() }
    }

    private fun coverOn(html: String): PageRef? {
        val tag = field(COVER, html) ?: return null
        val source = imageSource(tag)?.let(::unescape) ?: return null
        val url = source.toHttpUrlOrNull() ?: base.resolve(source) ?: return null
        return client.image(url).copy(
            width = field(WIDTH, tag)?.toIntOrNull(),
            height = field(HEIGHT, tag)?.toIntOrNull(),
        )
    }

    private fun imageSource(tag: String): String? = field(IMG_SRC, tag) ?: field(IMG_DATA_SRC, tag)

    private fun sameHost(url: HttpUrl): Boolean = url.host.removePrefix("www.") == base.host.removePrefix("www.")

    private fun info(html: String): Map<String, String> = INFO.findAll(html).mapNotNull { match ->
        val key = plainText(match.groupValues[1]).lowercase(Locale.ROOT)
        val value = plainText(match.groupValues[2])
        if (key.isEmpty() || value.isEmpty()) null else key to value
    }.toMap()

    private fun date(text: String): Instant? {
        if (text.isEmpty()) return null
        for (format in DATE_FORMATS) {
            runCatching { LocalDate.parse(text, format) }.getOrNull()?.let { return it.atStartOfDay(ZoneOffset.UTC).toInstant() }
        }
        runCatching { Instant.parse(text) }.getOrNull()?.let { return it }
        return null
    }

    private fun field(pattern: Regex, text: String): String? = pattern.find(text)?.groupValues?.get(1)

    private fun plainText(html: String): String = unescape(html.replace(BR, " ").replace(P, " ").replace(TAG, " ")).replace(SPACES, " ").trim()

    private fun unescape(text: String): String = ENTITY.replace(text) { match ->
        val name = match.groupValues[1]
        when {
            name.startsWith("#x", ignoreCase = true) -> name.drop(2).toIntOrNull(16)?.let(::char) ?: match.value
            name.startsWith("#") -> name.drop(1).toIntOrNull()?.let(::char) ?: match.value
            else -> when (name) {
                "amp" -> "&"
                "lt" -> "<"
                "gt" -> ">"
                "quot" -> "\""
                "apos" -> "'"
                "nbsp" -> " "
                "hellip" -> "…"
                "mdash" -> "—"
                "ndash" -> "–"
                "rsquo" -> "’"
                "lsquo" -> "‘"
                "ldquo" -> "“"
                "rdquo" -> "”"
                "copy" -> "©"
                else -> match.value
            }
        }
    }

    private fun char(code: Int): String = if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else ""

    private fun fingerprint(lines: List<String>): String =
        MessageDigest.getInstance("SHA-256").digest(lines.joinToString("\n").encodeToByteArray()).take(9).joinToString("") { "%02x".format(it) }

    @Serializable
    private class ReaderConfig(
        val sources: List<ReaderSource> = emptyList(),
        val defaultSource: String? = null,
        @SerialName("protected") val isProtected: Boolean = false,
        @SerialName("unlock_token") val unlockToken: String? = null,
    )

    @Serializable
    private class ReaderSource(val source: String = "", val images: List<String> = emptyList())

    private companion object {
        const val READER = "ts_reader.run("

        val LENIENT = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            explicitNulls = false
            isLenient = true
        }

        val TITLE = Regex("""<h1[^>]*entry-title[^>]*>(.*?)</h1>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val ALT = Regex("""<div[^>]*class="[^"]*desktop-titles[^"]*"[^>]*>(.*?)</div>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val ABOUT = Regex("""<div[^>]*class="[^"]*entry-content[^"]*"[^>]*>(.*?)</div>\s*<div[^>]*class="[^"]*see-more""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val STATUS = Regex("""<span[^>]*class="[^"]*status-dot[^"]*"[^>]*></span>\s*<i[^>]*>(.*?)</i>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val INFO = Regex("""<div[^>]*class="[^"]*imptdt[^"]*"[^>]*>\s*<h1[^>]*>(.*?)</h1>\s*<i[^>]*>(.*?)</i>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val COVER = Regex("""<div[^>]*class="thumb"[^>]*>.*?(<img[^>]*>)""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val GENRE = Regex("""<a[^>]*href="[^"]*/genres/[^"]*"[^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val IMG = Regex("""<img[^>]*>""", RegexOption.IGNORE_CASE)
        val IMG_SRC = Regex("\\bsrc=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
        val IMG_DATA_SRC = Regex("\\bdata-src=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
        val WIDTH = Regex("\\bwidth=\"(\\d+)\"", RegexOption.IGNORE_CASE)
        val HEIGHT = Regex("\\bheight=\"(\\d+)\"", RegexOption.IGNORE_CASE)

        val CHAPTER_ITEM = Regex("""<li[^>]*data-num="([^"]+)"[^>]*>\s*<a[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val CHAPTER_TITLE = Regex("""<span[^>]*class="[^"]*chapternum[^"]*"[^>]*>(.*?)</span>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val CHAPTER_DATE = Regex("""<span[^>]*class="[^"]*chapterdate[^"]*"[^>]*>(.*?)</span>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

        val SERIES_LINK = Regex("""(<a[^>]*href="([^"]*?/comics/[^"/?#]+/)"[^>]*>)(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val TITLE_ATTR = Regex("\\btitle=\"([^\"]*)\"", RegexOption.IGNORE_CASE)
        val CARD_TITLE = Regex("""<div[^>]*class="[^"]*tt[^"]*"[^>]*>(.*?)</div>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val CARD_STATUS = Regex("""<div[^>]*class="[^"]*status[^"]*"[^>]*>(.*?)</div>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

        const val CARD = "class=\"bigor\""

        /** Around the cards of a list, also when there are none. */
        const val LIST = "<div class=\"listupd\">"
        const val CARD_START = "class=\"bsx\""
        const val NOVEL = "novelabel"
        val CARD_TYPE = Regex("""<span[^>]*class="type\s+([^"]*)"""", RegexOption.IGNORE_CASE)
        val CARD_CHAPTER = Regex("""<div[^>]*class="epxs"[^>]*>(.*?)</div>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val CARD_SCORE = Regex("""<div[^>]*class="numscore"[^>]*>(.*?)</div>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val CARD_AGE = Regex("""<(?:div|span)[^>]*class="epxdate"[^>]*>(.*?)</""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        val NUMBER = Regex("""\d+(?:\.\d+)?""")
        val PAGE_NUMBER = Regex("""[?&;]page=(\d+)""")

        /** The numbers that the site has for its genres. It has more than a hundred, and those left out are other ways to write one of these, or have a comic or two. */
        val GENRES = listOf(
            "1499" to "Lolicon", "1234" to "Adult", "167" to "Mature", "502" to "Manhwa Hot", "57" to "Ecchi", "552" to "Gore", "80" to "Bloody",
            "31" to "Fantasy", "29" to "Action", "128" to "Romance", "79" to "Comedy", "34" to "Adventure", "30" to "Drama", "32" to "Martial Arts", "258" to "Murim", "213" to "Isekai",
            "1123" to "Another World", "561" to "Reincarnation", "194" to "Rebirth", "757" to "Regression", "1179" to "Returner", "62" to "System", "55" to "School Life", "228" to "Academy", "84" to "Game",
            "210" to "Dungeon", "1401" to "Dungeons", "696" to "Hunter", "252" to "Magic", "211" to "Monster", "229" to "Monsters", "125" to "Cultivation", "1178" to "Overpowered",
            "328" to "Revenge", "453" to "Mystery", "35" to "Supernatural", "423" to "Slice of Life", "58" to "Sci-fi", "698" to "SF", "53" to "Horror", "379" to "Thriller", "168" to "Psychological",
            "323" to "Tragedy", "42" to "Historical", "243" to "Sports", "407" to "Survival", "222" to "Apocalypse", "94" to "Harem", "33" to "Shounen", "131" to "Seinen", "163" to "Shoujo", "165" to "Josei",
            "1160" to "Yuri", "1159" to "Shoujo Ai", "1294" to "Dark Fantasy", "474" to "Cooking", "219" to "time travel", "1113" to "Necromancer",
        ).map { (id, words) -> GenreApart(id, words) }

        val TAG = Regex("""<[^>]+>""")
        val BR = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
        val P = Regex("""</p>""", RegexOption.IGNORE_CASE)
        val SPACES = Regex("""\s+""")
        val ENTITY = Regex("""&(#x[0-9a-fA-F]{1,6}|#\d{1,7}|\w+);""")

        val LINK = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
        val PAGE = Regex("""/comics/\?page=(\d+)""")

        val DATE_FORMATS = listOf(
            DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH),
            DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH),
        )
    }
}
