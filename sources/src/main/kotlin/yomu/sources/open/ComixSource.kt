package yomu.sources.open

import java.math.BigDecimal
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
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
import yomu.sources.net.SourceClient

/**
 * Comix, https://comix.li.
 *
 * A React SPA over `/api/v1`. Browse and search answers are plain JSON; the site's detail, chapter list and page
 * list answers are signed with a rotating site key and encrypted (`x-enc: 3`). The key is read from the site's
 * secure module by [SiteKeyProvider]; [ComixSiteKey] signs and decrypts natively.
 */
class ComixSource(
    client: OkHttpClient,
    site: HttpUrl = "https://comix.li/".toHttpUrl(),
    private val keys: SiteKeyProvider = NoSiteKeyProvider,
    override val limits: Limits = Limits(requestsPerSecond = 1.0, atOnce = 2),
    userAgent: String = MOBILE_AGENT,
) : ChapterSource {
    override val id = "comix"
    override val name = "Comix"

    private val base = site.newBuilder().build()
    private val client = SourceClient(client, base, limits = limits, userAgent = userAgent)
    private var cached: CachedKey? = null

    private class CachedKey(val key: ComixSiteKey, val build: String, val host: String)

    override suspend fun browse(cursor: String?): Paged<SeriesCard> {
        val page = cursor?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val url = api("manga").newBuilder()
            .addQueryParameter("order[score]", "desc")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", "28")
            .addContentRatings()
            .build()
        return listing(url, page)
    }

    override suspend fun search(query: String, cursor: String?): Paged<SeriesCard> {
        val words = query.trim()
        if (words.isEmpty()) return Paged(emptyList())
        seriesFromLink(words)?.let { key -> return Paged(listOf(series(key).card)) }
        val page = cursor?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val url = api("manga").newBuilder()
            .addQueryParameter("keyword", words)
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", "28")
            .addContentRatings()
            .build()
        return listing(url, page)
    }

    private fun HttpUrl.Builder.addContentRatings() = apply {
        addQueryParameter("content_rating[]", "safe")
        addQueryParameter("content_rating[]", "suggestive")
    }

    private suspend fun listing(url: HttpUrl, page: Int): Paged<SeriesCard> {
        val response = LENIENT.decodeFromJsonElement<ComixResponse<ComixItems>>(apiJson(url, "/browse"))
        val items = response.result.items.mapNotNull { item ->
            val title = item.title.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val hid = item.hid?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val cover = item.poster?.let { it.large ?: it.medium }?.toHttpUrlOrNull()
                ?: item.poster?.let { it.large ?: it.medium }?.let { base.resolve(it) }
            SeriesCard(
                key = SeriesKey(id, hid),
                title = title,
                otherTitles = item.altTitles.filter { it.isNotBlank() && it != title }.distinct(),
                cover = cover?.let(client::image),
                chapterCount = item.latestChapter?.toInt()?.takeIf { it > 0 },
                finished = item.status.equals("finished", ignoreCase = true),
            )
        }
        val last = response.result.meta.lastPage
        return Paged(items, next = if (page < last) (page + 1).toString() else null)
    }

    private fun seriesFromLink(text: String): SeriesKey? {
        val raw = LINK.find(text)?.value?.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '>') ?: return null
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!sameHost(url)) return null
        val parts = url.pathSegments.filter { it.isNotBlank() }
        if (parts.firstOrNull() != "title" || parts.size < 2) return null
        val hid = parts[1].substringBefore('-').takeIf { it.isNotBlank() } ?: return null
        return SeriesKey(id, hid)
    }

    override suspend fun series(key: SeriesKey): Series {
        val url = api("manga").newBuilder().addPathSegment(key.series).build()
        val manga = LENIENT.decodeFromJsonElement<ComixResponse<ComixManga>>(apiJson(url, "/title/${key.series}")).result
        val title = manga.title.trim().takeIf { it.isNotEmpty() }
            ?: throw SourceException(Problem.GONE, "This series is no longer on Comix")
        val cover = manga.poster?.let { it.large ?: it.medium }?.let { raw ->
            raw.toHttpUrlOrNull() ?: base.resolve(raw)
        }
        val status = statusWords(manga.status)
        val finished = manga.status.equals("finished", ignoreCase = true)
        val authors = manga.authors.orEmpty().map { it.title }.filter { it.isNotBlank() }.distinct()
        val artists = manga.artists.orEmpty().map { it.title }.filter { it.isNotBlank() }.distinct()
        val publisher = manga.publishers.orEmpty().map { it.title }.filter { it.isNotBlank() }.joinToString(", ").takeIf { it.isNotEmpty() } ?: "Comix"
        val genres = buildList {
            addAll(manga.genres.orEmpty().map { it.title })
            addAll(manga.demographics.orEmpty().map { it.title })
            addAll(manga.formats.orEmpty().map { it.title })
            addAll(manga.tags.orEmpty().map { it.title })
        }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val web = base.resolve(manga.url.takeIf { it.isNotBlank() } ?: "/title/${key.series}")?.toString()
        return Series(
            card = SeriesCard(
                key = key,
                title = title,
                otherTitles = manga.altTitles.filter { it.isNotBlank() && it != title }.distinct(),
                cover = cover?.let(client::image),
                chapterCount = manga.latestChapter?.toInt()?.takeIf { it > 0 },
                finished = finished,
            ),
            rights = Rights(
                Permission.CREATOR_SAYS_YES,
                license = "Used with permission",
                licenseUrl = "https://comix.li/",
                credit = "$title © Comix",
                statedAt = web ?: base.toString(),
            ),
            authors = authors,
            description = manga.synopsis?.trim()?.takeIf { it.isNotEmpty() },
            language = "en",
            layout = if (manga.type.equals("manga", ignoreCase = true)) Layout.RIGHT_TO_LEFT else null,
            finished = finished,
            webUrl = web,
            artist = artists.joinToString(", ").takeIf { it.isNotEmpty() && it != authors.joinToString(", ") },
            publisher = publisher,
            status = status,
            genres = genres,
        )
    }

    override suspend fun chapters(key: SeriesKey, marker: String?): ChapterList? {
        val first = chapterPage(key.series, 1)
        val pages = first.result.meta.lastPage.coerceAtLeast(1)
        val items = first.result.items.toMutableList()
        for (page in 2..pages) items += chapterPage(key.series, page).result.items
        val chapters = items
            .asSequence()
            .filter { it.language == null || it.language.equals("en", ignoreCase = true) }
            .groupBy { it.number }
            .values
            .map { same -> same.maxWith(compareBy<ComixChapter>({ it.isOfficial }, { it.votes }, { it.id })) }
            .sortedWith(compareBy({ it.number ?: BigDecimal.ZERO }, { it.id }))
            .map { item ->
                val numberText = numberText(item.number ?: 0.0)
                Chapter(
                    key = key.chapter(item.id.toString()),
                    title = if (item.volume > 0) "Vol. ${item.volume} Chapter $numberText" else "Chapter $numberText",
                    number = numberText,
                    volume = item.volume.takeIf { it > 0 }?.toString(),
                    published = null,
                    revision = "${item.votes}:${item.isOfficial}:${item.group?.id ?: item.creator?.id}",
                    pageCount = null,
                    bytes = null,
                )
            }
            .distinctBy { it.key }
        if (chapters.isEmpty()) throw SourceException(Problem.BROKEN, "Could not read the chapters on Comix")
        val now = fingerprint(chapters.joinToString("|") { "${it.key.chapter}:${it.number}:${it.revision}" })
        return if (now == marker) null else ChapterList(chapters, now)
    }

    private suspend fun chapterPage(hid: String, page: Int): ComixResponse<ComixChapters> {
        val url = api("manga").newBuilder().addPathSegment(hid).addPathSegment("chapters")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", "100")
            .addQueryParameter("order[number]", "desc")
            .addQueryParameter("v", "0")
            .addQueryParameter("w", "0")
            .build()
        return LENIENT.decodeFromJsonElement<ComixResponse<ComixChapters>>(apiJson(url, "/title/$hid"))
    }

    override suspend fun pages(chapter: ChapterKey): List<PageRef> {
        val id = chapter.chapter.trim()
        if (id.isEmpty() || !id.all(Char::isDigit)) throw SourceException(Problem.BROKEN, "This chapter has no address on Comix")
        val url = api("chapters").newBuilder().addPathSegment(id)
            .addQueryParameter("v", "0")
            .addQueryParameter("w", "0")
            .build()
        val result = LENIENT.decodeFromJsonElement<ComixResponse<ComixPagesResult>>(apiJson(url, "/title/${chapter.series}")).result
        val pages = result.pages.items.mapNotNull { page ->
            val raw = page.url.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val link = raw.toHttpUrlOrNull() ?: base.resolve(raw) ?: return@mapNotNull null
            client.image(link).copy(width = page.width?.takeIf { it > 0 }, height = page.height?.takeIf { it > 0 })
        }.distinctBy { it.url }
        if (pages.isEmpty()) throw SourceException(Problem.BROKEN, "This chapter has no pages on Comix")
        return pages
    }

    private fun api(vararg segments: String): HttpUrl {
        val builder = base.newBuilder().addPathSegment("api").addPathSegment("v1")
        for (segment in segments) builder.addPathSegment(segment)
        return builder.build()
    }

    private suspend fun apiJson(url: HttpUrl, referer: String): JsonElement {
        var retried = false
        while (true) {
            val cached = key()
            val signed = url.newBuilder().addQueryParameter("_", cached.key.sign(url)).build()
            val requestHeaders = BROWSER_HEADERS + mapOf(
                "Accept" to "application/json",
                "X-Requested-With" to "XMLHttpRequest",
                "X-Rt" to "0",
                "Referer" to (base.resolve(referer)?.toString() ?: base.toString()),
                "Origin" to "${base.scheme}://${base.host}",
            )
            val reply = client.send(
                signed,
                accept = "application/json",
                headers = requestHeaders,
                raw = true,
            )
            var body = reply.body
            var enc = reply.header("x-enc")
            var buildId = reply.header("x-build-id")
            if (reply.code !in 200..299) {
                val error = runCatching { LENIENT.parseToJsonElement(reply.text).jsonObject }.getOrNull()
                val code = error?.get("code")?.jsonPrimitive?.contentOrNull
                val errorName = error?.get("error")?.jsonPrimitive?.contentOrNull
                if (!retried && code in KEY_REFUSALS) {
                    this.cached = null
                    retried = true
                    continue
                }
                if (errorName == "captcha_required") {
                    val fetched = keys.comixFetch(base.toString(), signed.toString(), requestHeaders)
                    if (fetched != null && fetched.code in 200..299) {
                        body = fetched.body
                        enc = fetched.headers["x-enc"]
                        buildId = fetched.headers["x-build-id"]
                    } else {
                        throw SourceException(Problem.BUSY, "Comix asked for a site check")
                    }
                } else {
                    throw when (reply.code) {
                        401, 403 -> SourceException(Problem.NOT_ALLOWED, "This title isn’t available on Comix")
                        404, 410 -> SourceException(Problem.GONE, "This title is no longer on Comix")
                        408, 429, 502, 503, 504 -> SourceException(Problem.BUSY, "Comix is busy")
                        else -> SourceException(Problem.BROKEN, "Comix answered with error ${reply.code}")
                    }
                }
            }
            buildId?.let { build -> noteBuild(cached, build) }
            val text = if (enc == "3") cached.key.decrypt(body) else body.decodeToString()
            return try {
                LENIENT.parseToJsonElement(text)
            } catch (e: Exception) {
                throw SourceException(Problem.BROKEN, "Could not read the answer from Comix", cause = e)
            }
        }
    }

    private fun noteBuild(cached: CachedKey, build: String) {
        if (this.cached !== cached || build.isBlank()) return
        val theirs = build.toLongOrNull(36) ?: return
        val ours = cached.build.toLongOrNull(36) ?: return
        if (theirs > ours) this.cached = null
    }

    private suspend fun key(): CachedKey {
        val host = base.host
        cached?.takeIf { it.host == host }?.let { return it }
        val home = client.send(base, accept = "text/html,application/xhtml+xml").text
        val mainSrc = MAIN_SCRIPT.find(home)?.groupValues?.get(1)
            ?: throw SourceException(Problem.BROKEN, "Could not find Comix's scripts")
        val mainUrl = base.resolve(mainSrc) ?: throw SourceException(Problem.BROKEN, "Could not find Comix's scripts")
        val build = BUILD_ID.find(mainUrl.pathSegments.last())?.groupValues?.get(1) ?: "0"
        val mainJs = client.send(mainUrl, accept = "text/javascript").text
        val secureName = SECURE_IMPORT.find(mainJs)?.groupValues?.get(1)
            ?: throw SourceException(Problem.BROKEN, "Could not read Comix's key")
        val secureUrl = mainUrl.resolve("./$secureName") ?: throw SourceException(Problem.BROKEN, "Could not read Comix's key")
        val secureScript = client.send(secureUrl, accept = "text/javascript").text
        val material = keys.comix(base.toString(), secureScript)
            ?: throw SourceException(Problem.BROKEN, "Could not read Comix's key")
        val key = ComixSiteKey.of(material.id, material.bytes)
        return CachedKey(key, build, host).also { cached = it }
    }

    private fun sameHost(url: HttpUrl): Boolean {
        val host = url.host.removePrefix("www.")
        return host == base.host.removePrefix("www.") || host in SITE_HOSTS
    }

    private fun statusWords(status: String): String = when (status.lowercase()) {
        "releasing" -> "Ongoing"
        "finished" -> "Completed"
        "on_hiatus" -> "On hiatus"
        "discontinued" -> "Discontinued"
        else -> status.replaceFirstChar { it.uppercase() }
    }

    private fun numberText(value: Double): String = if (value == Math.floor(value) && !value.isInfinite()) value.toLong().toString() else value.toString()

    private fun fingerprint(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray())
        .take(8).joinToString("") { "%02x".format(it) }

    @Serializable
    private data class ComixResponse<T>(val result: T)

    @Serializable
    private data class ComixItems(
        val items: List<ComixManga> = emptyList(),
        val meta: ComixMeta = ComixMeta(),
    )

    @Serializable
    private data class ComixChapters(
        val items: List<ComixChapter> = emptyList(),
        val meta: ComixMeta = ComixMeta(),
    )

    @Serializable
    private data class ComixMeta(val page: Int = 1, val lastPage: Int = 1)

    @Serializable
    private data class ComixManga(
        val hid: String? = null,
        val title: String = "",
        val altTitles: List<String> = emptyList(),
        val synopsis: String? = null,
        val type: String = "",
        val poster: ComixPoster? = null,
        val status: String = "",
        val latestChapter: Double? = null,
        val authors: List<ComixTerm>? = null,
        val artists: List<ComixTerm>? = null,
        val genres: List<ComixTerm>? = null,
        val tags: List<ComixTerm>? = null,
        val demographics: List<ComixTerm>? = null,
        val formats: List<ComixTerm>? = null,
        val publishers: List<ComixTerm>? = null,
        val url: String = "",
    )

    @Serializable
    private data class ComixPoster(val medium: String? = null, val large: String? = null)

    @Serializable
    private data class ComixTerm(val title: String = "")

    @Serializable
    private data class ComixChapter(
        val id: Int = 0,
        val url: String = "",
        val number: Double? = null,
        val volume: Int = 0,
        val name: String? = null,
        val language: String? = null,
        val isOfficial: Boolean = false,
        val votes: Int = 0,
        val createdAtFormatted: String = "",
        val group: ComixUploader? = null,
        val creator: ComixUploader? = null,
    )

    @Serializable
    private data class ComixUploader(val id: Int? = null, val name: String? = null)

    @Serializable
    private data class ComixPagesResult(val pages: ComixPages = ComixPages())

    @Serializable
    private data class ComixPages(val items: List<ComixPage> = emptyList())

    @Serializable
    private data class ComixPage(val url: String = "", val width: Int? = null, val height: Int? = null)

    companion object {
        private val LENIENT = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false; coerceInputValues = true }
        private val MAIN_SCRIPT = Regex("""<script[^>]*src="([^"]*/dist/main-[^"]+\.js)""")
        private val BUILD_ID = Regex("""^main-([a-z0-9]+)-""")
        private val SECURE_IMPORT = Regex("""\./(secure-[\w-]+\.js)""")
        private val LINK = Regex("""https?://[^\s<>"']+""")
        private val KEY_REFUSALS = setOf("key_retired", "invalid_token")
        private val SITE_HOSTS = setOf("comix.li", "comix.st", "comix.ws", "comix.to")
        private const val MOBILE_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"
        private val BROWSER_HEADERS = mapOf(
            "Accept-Language" to "en-US,en;q=0.9",
            "Sec-Fetch-Dest" to "empty",
            "Sec-Fetch-Mode" to "cors",
            "Sec-Fetch-Site" to "same-origin",
            "sec-ch-ua" to "\"Chromium\";v=\"131\", \"Not_A Brand\";v=\"24\"",
            "sec-ch-ua-mobile" to "?1",
            "sec-ch-ua-platform" to "\"Android\"",
        )
    }
}
