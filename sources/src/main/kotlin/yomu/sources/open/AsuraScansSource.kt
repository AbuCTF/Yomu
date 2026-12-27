package yomu.sources.open

import java.math.BigDecimal
import java.security.MessageDigest
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import yomu.sources.catalog.Genres
import yomu.sources.catalog.ListPage
import yomu.sources.catalog.Listed
import yomu.sources.net.SourceClient

/**
 * Asura Scans, https://asurascans.com.
 *
 * The site is built with Astro: each page carries its data as JSON in `astro-island` props. A series page has its
 * details and full chapter list; a chapter page has its pages, with their sizes, in order. Browse and search pages
 * have twenty series at a time.
 */
class AsuraScansSource(
    client: OkHttpClient,
    site: HttpUrl = "https://asurascans.com/".toHttpUrl(),
    override val limits: Limits = Limits(requestsPerSecond = 1.0, atOnce = 2),
    userAgent: String = "Yomu",
) : ChapterSource, WholeSource, Listed {
    override val id = "asurascans"
    override val name = "Asura Scans"

    private val base = site.newBuilder().build()
    private val client = SourceClient(client, base, limits = limits, userAgent = userAgent)

    override suspend fun browse(cursor: String?): Paged<SeriesCard> {
        val page = cursor?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val url = base.newBuilder().addPathSegment("browse").apply { if (page > 1) addQueryParameter("page", page.toString()) }.build()
        return listing(page(url), page)
    }

    override suspend fun search(query: String, cursor: String?): Paged<SeriesCard> {
        val words = query.trim()
        if (words.isEmpty()) return Paged(emptyList())
        seriesFromLink(words)?.let { key -> return Paged(listOf(series(key).run { card.copy(genres = genres) })) }
        val url = base.newBuilder().addPathSegment("browse").addQueryParameter("search", words)
            .apply { if (cursor != null) addQueryParameter("page", cursor) }.build()
        return listing(page(url), cursor?.toIntOrNull() ?: 1)
    }

    private fun seriesFromLink(text: String): SeriesKey? {
        val raw = LINK.find(text)?.value?.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '>') ?: return null
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!sameHost(url)) return null
        val parts = url.pathSegments.filter { it.isNotBlank() }
        val at = parts.indexOf("comics")
        if (at >= 0 && at + 1 < parts.size) return SeriesKey(id, parts[at + 1])
        return null
    }

    override suspend fun series(key: SeriesKey): Series = series(key, islands(page(seriesUrl(key.series))))

    override suspend fun whole(key: SeriesKey): Whole {
        val islands = islands(page(seriesUrl(key.series)))
        return Whole(series(key, islands), chapters(key, islands))
    }

    private fun series(key: SeriesKey, islands: List<JsonObject>): Series {
        val url = seriesUrl(key.series)
        val meta = islands.firstOrNull { it["title"] != null && it["author"] != null && it["chapterCount"] != null }
            ?: throw SourceException(Problem.GONE, "This series is no longer on Asura Scans")
        val title = text(meta, "title") ?: throw SourceException(Problem.GONE, "This series is no longer on Asura Scans")
        val alt = cleanAlt(text(meta, "alternativeTitles"))
        val author = text(meta, "author")
        val artist = text(meta, "artist")
        val authorNames = splitNames(author).ifEmpty { splitNames(artist) }
        val statusRaw = text(meta, "status").orEmpty()
        val finished = statusRaw.contains("complete", ignoreCase = true) || statusRaw.contains("finished", ignoreCase = true)
        val status = statusRaw.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() }
        val genres = (meta["genres"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { g -> text(g, "name") } }.orEmpty()
        val cover = text(meta, "coverUrl")?.toHttpUrlOrNull()?.let(client::image)
        val description = text(meta, "description")?.let(::plainText)?.takeIf { it.isNotEmpty() }
        val type = text(meta, "type")
        val chapterCount = (meta["chapterCount"] as? JsonPrimitive)?.intOrNull
        return Series(
            card = SeriesCard(key, title, alt, cover, chapterCount, finished),
            rights = Rights(
                Permission.CREATOR_SAYS_YES,
                license = "Used with permission",
                licenseUrl = "https://asurascans.com/",
                credit = "$title © Asura Scans",
                statedAt = url.toString(),
            ),
            authors = authorNames,
            description = description,
            language = "en",
            layout = if (type.equals("manga", ignoreCase = true)) Layout.RIGHT_TO_LEFT else null,
            finished = finished,
            webUrl = url.toString(),
            artist = artist?.takeIf { it.isNotBlank() && it !in authorNames },
            publisher = "Asura Scans",
            status = status,
            genres = genres,
        )
    }

    override suspend fun chapters(key: SeriesKey, marker: String?): ChapterList? = chapters(key, islands(page(seriesUrl(key.series)))).takeIf { it.marker != marker }

    private fun chapters(key: SeriesKey, islands: List<JsonObject>): ChapterList {
        val list = islands.firstOrNull { it["chapters"] is JsonArray }?.get("chapters")?.jsonArray ?: throw SourceException(Problem.BROKEN, "Could not read the chapters")
        val chapters = list.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val number = numberText(obj["number"]) ?: return@mapNotNull null
            val title = "Chapter $number"
            val pageCount = (obj["page_count"] as? JsonPrimitive)?.intOrNull
            val published = text(obj, "published_at")?.let { runCatching { Instant.parse(it) }.getOrNull() }
            Chapter(
                key = key.chapter(number),
                title = title,
                number = number,
                published = published,
                revision = pageCount?.toString(),
                pageCount = pageCount,
                bytes = null,
            )
        }.distinctBy { it.key }
            .sortedWith(compareBy({ it.number?.toBigDecimalOrNull() ?: BigDecimal(-1) }, { it.key.chapter }))
        return ChapterList(chapters, fingerprint(chapters.map { "${it.key.chapter} ${it.title} ${it.number} ${it.revision}" }))
    }

    override suspend fun pages(chapter: ChapterKey): List<PageRef> {
        val series = chapter.series.trim()
        val number = chapter.chapter.trim()
        if (series.isEmpty() || number.isEmpty() || '/' in series || '/' in number || '\\' in series || '\\' in number) {
            throw SourceException(Problem.BROKEN, "This chapter has no address on Asura Scans")
        }
        val html = page(chapterUrl(series, number))
        val data = islands(html).firstOrNull { it["pages"] is JsonArray }
            ?: throw SourceException(Problem.BROKEN, "This chapter has no pages on Asura Scans")
        if ((data["isLocked"] as? JsonPrimitive)?.booleanOrNull == true || (data["isPremium"] as? JsonPrimitive)?.booleanOrNull == true) {
            throw SourceException(Problem.NOT_ALLOWED, "This chapter isn’t available on Asura Scans")
        }
        val pages = (data["pages"] as? JsonArray)?.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val raw = text(obj, "url") ?: return@mapNotNull null
            val url = raw.toHttpUrlOrNull() ?: return@mapNotNull null
            url to Triple(text(obj, "url"), (obj["width"] as? JsonPrimitive)?.intOrNull, (obj["height"] as? JsonPrimitive)?.intOrNull)
        }.orEmpty()
        if (pages.isEmpty()) throw SourceException(Problem.BROKEN, "This chapter has no pages on Asura Scans")
        val names = pages.mapIndexed { i, (url, _) -> url.pathSegments.lastOrNull { it.isNotBlank() } ?: "${i + 1}.webp" }
        val counts = names.groupingBy { it }.eachCount()
        return pages.mapIndexed { i, (url, size) ->
            val name = if (counts[names[i]] == 1) names[i] else "${i + 1}-${names[i]}"
            client.image(url).copy(name = name, width = size.second, height = size.third)
        }.distinctBy { it.url }
    }

    override fun pageOf(chapter: ChapterKey): String? {
        val (series, number) = chapter.series.trim() to chapter.chapter.trim()
        return if (series.isEmpty() || number.isEmpty()) null else chapterUrl(series, number).toString()
    }

    private fun listing(html: String, currentPage: Int): Paged<SeriesCard> {
        val data = islands(html).firstOrNull { it["initialSeries"] is JsonArray } ?: return Paged(emptyList())
        val cards = (data["initialSeries"] as? JsonArray)?.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val publicUrl = text(obj, "public_url") ?: return@mapNotNull null
            val slug = publicUrl.trim('/').split('/').lastOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = text(obj, "title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val cover = (text(obj, "cover") ?: text(obj, "cover_url"))?.toHttpUrlOrNull()?.let(client::image)
            val status = text(obj, "status").orEmpty()
            SeriesCard(
                SeriesKey(id, slug), title, cover = cover,
                chapterCount = (obj["chapter_count"] as? JsonPrimitive)?.intOrNull,
                finished = status.contains("complete", ignoreCase = true) || status.contains("finished", ignoreCase = true),
                genres = genresOf(obj),
            )
        }.orEmpty()
        val total = (data["initialTotalPages"] as? JsonPrimitive)?.intOrNull ?: 0
        val current = (data["initialCurrentPage"] as? JsonPrimitive)?.intOrNull ?: currentPage
        return Paged(cards, next = if (total > current) (current + 1).toString() else null)
    }

    private fun genresOf(series: JsonObject): List<String> = (series["genres"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let { genre -> text(genre, "name") } }

    /** Its own order is the one with the newest chapters first. */
    override suspend fun listed(cursor: String?): ListPage {
        val page = cursor?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val data = islands(page(base.newBuilder().addPathSegment("browse").addQueryParameter("page", page.toString()).build())).firstOrNull { it["initialSeries"] is JsonArray }
        val items = (data?.get("initialSeries") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val pages = (data?.get("initialTotalPages") as? JsonPrimitive)?.intOrNull
        // The list may have become shorter since the page before. Any other page without a comic is a fault, and not the end.
        if (items.isEmpty() && (pages == null || pages == 0 || page <= pages)) throw SourceException(Problem.BROKEN, "Could not read the list of Asura Scans")
        val barred = HashSet<String>()
        val entries = items.mapNotNull { obj ->
            val slug = text(obj, "public_url")?.trim('/')?.split('/')?.lastOrNull()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val title = text(obj, "title")?.replace(SPACES, " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val genres = Genres.read(genresOf(obj))
            if (genres.barred) {
                barred += slug
                return@mapNotNull null
            }
            Entry(
                SeriesKey(id, slug), title,
                cover = (text(obj, "cover") ?: text(obj, "cover_url"))?.takeIf { it.toHttpUrlOrNull() != null },
                chapters = (obj["chapter_count"] as? JsonPrimitive)?.intOrNull,
                newest = text(obj, "last_chapter_at")?.let { runCatching { Instant.parse(it) }.getOrNull() },
                stand = stand(text(obj, "status")),
                kind = Genres.kindOf(text(obj, "type")) ?: genres.kind,
                genres = genres.genres,
                mature = genres.mature,
                rating = (obj["rating"] as? JsonPrimitive)?.floatOrNull?.takeIf { it > 0 },
                maker = splitNames(text(obj, "author")).ifEmpty { splitNames(text(obj, "artist")) }.joinToString(", ").takeIf { it.isNotEmpty() },
            )
        }
        return ListPage(entries, next = if ((pages ?: 0) > page) (page + 1).toString() else null, pages, barred)
    }

    override fun cover(address: String): PageRef = client.image(address.toHttpUrl())

    private suspend fun page(url: HttpUrl): String {
        val html = client.send(url, accept = "text/html,application/xhtml+xml", headers = BROWSER_HEADERS).text
        if (html.contains("Just a moment...") && html.contains("cf-mitigated") || html.contains("challenges.cloudflare.com")) {
            throw SourceException(Problem.BUSY, "Asura Scans is busy")
        }
        return html
    }

    private fun seriesUrl(slug: String): HttpUrl = base.newBuilder().addPathSegment("comics").addPathSegment(slug).build()

    private fun chapterUrl(series: String, number: String): HttpUrl = seriesUrl(series).newBuilder().addPathSegment("chapter").addPathSegment(number).build()

    private fun sameHost(url: HttpUrl): Boolean = url.host.removePrefix("www.") == base.host.removePrefix("www.")

    private fun islands(html: String): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        for (match in ISLAND.findAll(html)) {
            val raw = unescape(match.groupValues[1])
            val parsed = runCatching { JSON.parseToJsonElement(raw) }.getOrNull() ?: continue
            (unwrap(parsed) as? JsonObject)?.let(out::add)
        }
        return out
    }

    private fun unwrap(e: JsonElement): JsonElement = when (e) {
        is JsonArray -> {
            val first = (e.getOrNull(0) as? JsonPrimitive)?.contentOrNull
            when {
                e.size == 2 && first == "0" -> unwrap(e[1])
                e.size == 2 && first == "1" -> {
                    val list = e[1] as? JsonArray
                    JsonArray(list?.map { item ->
                        if (item is JsonArray && item.size == 2 && (item[0] as? JsonPrimitive)?.contentOrNull == "0") unwrap(item[1]) else unwrap(item)
                    }.orEmpty())
                }
                else -> JsonArray(e.map(::unwrap))
            }
        }
        is JsonObject -> JsonObject(e.mapValues { unwrap(it.value) })
        else -> e
    }

    private fun text(obj: JsonObject, key: String): String? = (obj[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotEmpty() }

    private fun numberText(value: JsonElement?): String? {
        val primitive = value as? JsonPrimitive ?: return null
        val raw = primitive.contentOrNull ?: return null
        return raw.removeSuffix(".0").takeIf { it.isNotBlank() }
    }

    private fun splitNames(value: String?): List<String> = value.orEmpty().split(Regex("""\s*/\s*|\s*,\s*""")).map(String::trim).filter { it.isNotEmpty() && it.lowercase() !in setOf("n/a", "na") }.distinct()

    private fun cleanAlt(value: String?): List<String> = value.orEmpty().split(Regex("""\s*[•|]\s*""")).map(String::trim).filter { it.isNotEmpty() }.distinct().take(8)

    private fun plainText(html: String): String = unescape(html.replace(BR, " ").replace(P, " ").replace(TAG, " ")).replace(SPACES, " ").trim()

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

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false; coerceInputValues = true }
        val BROWSER_HEADERS = mapOf(
            "Accept-Language" to "en-US,en;q=0.9",
            "Sec-Fetch-Dest" to "document",
            "Sec-Fetch-Mode" to "navigate",
            "Sec-Fetch-Site" to "none",
            "Upgrade-Insecure-Requests" to "1",
        )
        val ISLAND = Regex("""<astro-island[^>]*\bprops="([^"]*)"""", RegexOption.IGNORE_CASE)
        val TAG = Regex("""<[^>]+>""")
        val BR = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
        val P = Regex("""</p>""", RegexOption.IGNORE_CASE)
        val SPACES = Regex("""\s+""")
        val ENTITY = Regex("""&(#x[0-9a-fA-F]{1,6}|#\d{1,7}|\w+);""")
        val LINK = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    }
}
