package yomu.sources.open

import java.io.ByteArrayOutputStream
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.JsonElement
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
 * MangaFire, https://mangafire.to.
 *
 * A SPA over a signed `/api/v2`. Every request carries a `vrf` token (a short HMAC of the path and a ten-minute
 * period) and answers with `x-enc: 1` are AES-256-GCM over raw deflate. The signing and data keys rotate with
 * the site's build and are read from its own polyfill by [SiteKeyProvider]; this source signs and decrypts
 * natively.
 */
class MangaFireSource(
    client: OkHttpClient,
    site: HttpUrl = "https://mangafire.to/".toHttpUrl(),
    private val keys: SiteKeyProvider = NoSiteKeyProvider,
    override val limits: Limits = Limits(requestsPerSecond = 1.0, atOnce = 2),
    userAgent: String = MOBILE_AGENT,
) : ChapterSource {
    override val id = "mangafire"
    override val name = "MangaFire"

    private val base = site.newBuilder().build()
    private val client = SourceClient(client, base, limits = limits, userAgent = userAgent)
    private var cached: CachedKeys? = null

    private class CachedKeys(val prefix: String, val sign: ByteArray, val data: ByteArray, val host: String)

    override suspend fun browse(cursor: String?): Paged<SeriesCard> {
        val page = cursor?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val url = api("titles").newBuilder()
            .addQueryParameter("order[views_30d]", "desc")
            .addCommonFilters()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", "30")
            .build()
        return listing(url, page)
    }

    override suspend fun search(query: String, cursor: String?): Paged<SeriesCard> {
        val words = query.trim()
        if (words.isEmpty()) return Paged(emptyList())
        seriesFromLink(words)?.let { key -> return Paged(listOf(series(key).card)) }
        val page = cursor?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val url = api("titles").newBuilder()
            .addQueryParameter("keyword", words)
            .addCommonFilters()
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", "30")
            .build()
        return listing(url, page)
    }

    private fun HttpUrl.Builder.addCommonFilters() = apply {
        addQueryParameter("languages[]", "en")
        addQueryParameter("content_ratings[]", "safe")
        addQueryParameter("content_ratings[]", "suggestive")
        for (type in listOf("manga", "manhua", "manhwa", "other")) addQueryParameter("types[]", type)
    }

    private suspend fun listing(url: HttpUrl, page: Int): Paged<SeriesCard> {
        val response = LENIENT.decodeFromJsonElement<MangaFireList<MangaFireCard>>(apiJson(url, "/"))
        val cards = response.data.mapNotNull { item ->
            val title = item.title.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val hid = item.id?.takeIf { it.isNotBlank() } ?: hidOf(item.url) ?: return@mapNotNull null
            val cover = item.poster?.large?.toHttpUrlOrNull() ?: item.poster?.large?.let { base.resolve(it) }
            SeriesCard(
                key = SeriesKey(id, hid),
                title = title,
                cover = cover?.let(client::image),
                chapterCount = item.latestChapter?.toInt()?.takeIf { it > 0 },
                finished = item.status.equals("finished", ignoreCase = true),
            )
        }
        val next = if (response.meta?.hasMore == true) (page + 1).toString() else null
        return Paged(cards, next)
    }

    private fun seriesFromLink(text: String): SeriesKey? {
        val raw = LINK.find(text)?.value?.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '>') ?: return null
        val url = raw.toHttpUrlOrNull() ?: return null
        if (!sameHost(url)) return null
        val parts = url.pathSegments.filter { it.isNotBlank() }
        if (parts.firstOrNull() != "title" || parts.size < 2) return null
        val hid = hidOf("/title/${parts[1]}") ?: return null
        return SeriesKey(id, hid)
    }

    override suspend fun series(key: SeriesKey): Series {
        val url = api("titles").newBuilder().addPathSegment(key.series).build()
        val manga = LENIENT.decodeFromJsonElement<MangaFireResponse<MangaFireDetails>>(apiJson(url, "/")).data
        val title = manga.title.trim().takeIf { it.isNotEmpty() }
            ?: throw SourceException(Problem.GONE, "This series is no longer on MangaFire")
        val cover = manga.poster?.large?.toHttpUrlOrNull() ?: manga.poster?.large?.let { base.resolve(it) }
        val status = statusWords(manga.status)
        val finished = manga.status.equals("finished", ignoreCase = true)
        val authors = manga.authors.orEmpty().map { it.name }.filter { it.isNotBlank() }.distinct()
        val artists = manga.artists.orEmpty().map { it.name }.filter { it.isNotBlank() }.distinct()
        val genres = buildList {
            manga.type?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() }?.let(::add)
            addAll(manga.genres.orEmpty().map { it.name })
            addAll(manga.demographics.orEmpty().map { it.name })
            addAll(manga.themes.orEmpty().map { it.name })
            addAll(manga.formats.orEmpty().map { it.name })
        }.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val longStrip = manga.formats.orEmpty().any { it.name.equals("Long Strip", ignoreCase = true) }
        val web = base.resolve(manga.url.takeIf { it.isNotBlank() } ?: "/title/${key.series}")?.toString()
        return Series(
            card = SeriesCard(
                key = key,
                title = title,
                otherTitles = manga.altTitles.orEmpty().filter { it.isNotBlank() && it != title }.distinct(),
                cover = cover?.let(client::image),
                chapterCount = manga.latestChapter?.toInt()?.takeIf { it > 0 },
                finished = finished,
            ),
            rights = Rights(
                Permission.CREATOR_SAYS_YES,
                license = "Used with permission",
                licenseUrl = "https://mangafire.to/",
                credit = "$title © MangaFire",
                statedAt = web ?: base.toString(),
            ),
            authors = authors,
            description = plainText(manga.synopsisHtml.orEmpty()).takeIf { it.isNotEmpty() },
            language = "en",
            layout = when {
                longStrip -> Layout.VERTICAL
                manga.type.equals("manga", ignoreCase = true) -> Layout.RIGHT_TO_LEFT
                else -> null
            },
            finished = finished,
            webUrl = web,
            artist = artists.joinToString(", ").takeIf { it.isNotEmpty() && it != authors.joinToString(", ") },
            publisher = "MangaFire",
            status = status,
            genres = genres,
        )
    }

    override suspend fun chapters(key: SeriesKey, marker: String?): ChapterList? {
        val first = chapterPage(key.series, 1)
        val last = (first.meta?.lastPage ?: 1).coerceAtLeast(1)
        val items = first.data.toMutableList()
        for (page in 2..last.coerceAtMost(100)) items += chapterPage(key.series, page).data
        val chapters = items
            .asSequence()
            .groupBy { it.number }
            .values
            .map { same -> same.maxWith(compareBy<MangaFireChapter>({ it.type.equals("official", ignoreCase = true) }, { it.updatedAt ?: it.createdAt ?: 0L }, { it.id })) }
            .sortedWith(compareBy({ it.number ?: BigDecimal.ZERO }, { it.id }))
            .map { item ->
                val numberText = numberText(item.number ?: 0.0)
                Chapter(
                    key = key.chapter(item.id),
                    title = "Chapter $numberText",
                    number = numberText,
                    volume = item.volume?.toInt()?.takeIf { it > 0 }?.toString(),
                    published = item.createdAt?.let { Instant.ofEpochSecond(it) },
                    revision = item.updatedAt?.toString() ?: item.type,
                    pageCount = null,
                    bytes = null,
                )
            }
            .distinctBy { it.key }
        if (chapters.isEmpty()) throw SourceException(Problem.BROKEN, "Could not read the chapters on MangaFire")
        val now = fingerprint(chapters.joinToString("|") { "${it.key.chapter}:${it.number}:${it.revision}" })
        return if (now == marker) null else ChapterList(chapters, now)
    }

    private suspend fun chapterPage(hid: String, page: Int): MangaFireList<MangaFireChapter> {
        val url = api("titles").newBuilder().addPathSegment(hid).addPathSegment("chapters")
            .addQueryParameter("language", "en")
            .addQueryParameter("order", "desc")
            .addQueryParameter("page", page.toString())
            .addQueryParameter("limit", "200")
            .addQueryParameter("with_total", "1")
            .build()
        return LENIENT.decodeFromJsonElement<MangaFireList<MangaFireChapter>>(apiJson(url, "/title/$hid"))
    }

    override suspend fun pages(chapter: ChapterKey): List<PageRef> {
        val id = chapter.chapter.trim()
        if (id.isEmpty() || !id.all { it.isLetterOrDigit() }) throw SourceException(Problem.BROKEN, "This chapter has no address on MangaFire")
        val url = api("chapters").newBuilder().addPathSegment(id).build()
        val data = LENIENT.decodeFromJsonElement<MangaFirePagesResponse>(apiJson(url, "/title/${chapter.series}")).data
        val pages = data.pages.items.mapNotNull { page ->
            val raw = page.url.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val link = raw.toHttpUrlOrNull() ?: base.resolve(raw) ?: return@mapNotNull null
            client.image(link).copy(width = page.width?.takeIf { it > 0 }, height = page.height?.takeIf { it > 0 })
        }.distinctBy { it.url }
        if (pages.isEmpty()) throw SourceException(Problem.BROKEN, "This chapter has no pages on MangaFire")
        return pages
    }

    private fun api(vararg segments: String): HttpUrl {
        val builder = base.newBuilder().addPathSegment("api").addPathSegment("v2")
        for (segment in segments) builder.addPathSegment(segment)
        return builder.build()
    }

    private suspend fun apiJson(url: HttpUrl, referer: String): JsonElement {
        var retried = false
        while (true) {
            val cached = key()
            val signed = sign(url, cached)
            val reply = client.send(
                signed,
                accept = "application/json",
                headers = BROWSER_HEADERS + mapOf(
                    "Accept" to "application/json",
                    "Referer" to (base.resolve(referer)?.toString() ?: base.toString()),
                    "Origin" to "${base.scheme}://${base.host}",
                ),
                raw = true,
            )
            if (reply.code !in 200..299) {
                if (!retried && reply.code == 403) {
                    this.cached = null
                    retried = true
                    continue
                }
                throw when (reply.code) {
                    401, 403 -> SourceException(Problem.NOT_ALLOWED, "This title isn’t available on MangaFire")
                    404, 410 -> SourceException(Problem.GONE, "This title is no longer on MangaFire")
                    408, 429, 502, 503, 504 -> SourceException(Problem.BUSY, "MangaFire is busy")
                    else -> SourceException(Problem.BROKEN, "MangaFire answered with error ${reply.code}")
                }
            }
            val text = if (reply.header("x-enc") == "1") decrypt(cached, reply.body) else reply.text
            return try {
                LENIENT.parseToJsonElement(text)
            } catch (e: Exception) {
                throw SourceException(Problem.BROKEN, "Could not read the answer from MangaFire", cause = e)
            }
        }
    }

    private fun sign(url: HttpUrl, keys: CachedKeys): HttpUrl {
        val period = ((System.currentTimeMillis() + serverTimeOffset) / 600_000L).toString(36)
        val target = url.encodedPath + (url.encodedQuery?.let { "?$it" } ?: "")
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(keys.sign, "HmacSHA256")) }.doFinal("$period\n$target".toByteArray())
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(mac).take(16)
        return url.newBuilder().addQueryParameter("vrf", "${keys.prefix}.$period.$token").build()
    }

    private fun decrypt(keys: CachedKeys, body: ByteArray): String {
        if (body.size <= IV_SIZE) throw SourceException(Problem.BROKEN, "MangaFire sent an answer that could not be read")
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keys.data, "AES"), GCMParameterSpec(128, body.copyOfRange(0, IV_SIZE)))
            val deflated = cipher.doFinal(body, IV_SIZE, body.size - IV_SIZE)
            val inflater = Inflater(true)
            try {
                inflater.setInput(deflated)
                val out = ByteArrayOutputStream(deflated.size * 2)
                val buffer = ByteArray(8192)
                while (!inflater.finished()) {
                    val count = inflater.inflate(buffer)
                    if (count == 0) {
                        if (inflater.needsInput() || inflater.needsDictionary()) break
                        continue
                    }
                    out.write(buffer, 0, count)
                }
                if (!inflater.finished()) throw SourceException(Problem.BROKEN, "MangaFire sent an answer that could not be read")
                out.toString(Charsets.UTF_8.name())
            } finally {
                inflater.end()
            }
        } catch (e: SourceException) {
            throw e
        } catch (e: Exception) {
            throw SourceException(Problem.BROKEN, "MangaFire sent an answer that could not be read", cause = e)
        }
    }

    private suspend fun key(): CachedKeys {
        val host = base.host
        cached?.takeIf { it.host == host }?.let { return it }
        val home = client.send(base, accept = "text/html,application/xhtml+xml", headers = mapOf("Accept" to "text/html,application/xhtml+xml"))
        home.header("Date")?.let { date ->
            runCatching {
                val at = ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
                serverTimeOffset = at - System.currentTimeMillis()
            }
        }
        val polyfill = POLYFILL.find(home.text)?.value
            ?: throw SourceException(Problem.BROKEN, "Could not find MangaFire's scripts")
        val keys = keys.mangaFire(base.toString(), polyfill)
            ?: throw SourceException(Problem.BROKEN, "Could not read MangaFire's keys")
        return CachedKeys(keys.prefix, keys.sign, keys.data, host).also { cached = it }
    }

    private var serverTimeOffset = 0L

    private fun sameHost(url: HttpUrl): Boolean {
        val host = url.host.removePrefix("www.")
        return host == base.host.removePrefix("www.") || host == "mangafire.to"
    }

    private fun hidOf(url: String): String? {
        val last = url.trimEnd('/').substringAfterLast('/')
        if (last.isBlank()) return null
        return when {
            last.contains(".") -> last.substringBefore('.').takeIf { it.isNotBlank() }
            last.contains("-") -> last.substringBefore('-').takeIf { it.isNotBlank() }
            else -> last
        }
    }

    private fun statusWords(status: String?): String = when (status?.lowercase()) {
        "releasing" -> "Ongoing"
        "finished" -> "Completed"
        "on_hiatus" -> "On hiatus"
        "discontinued" -> "Discontinued"
        "not_yet_released" -> "Upcoming"
        else -> status?.replaceFirstChar { it.uppercase() }.orEmpty()
    }

    private fun plainText(html: String): String {
        if (html.isBlank()) return ""
        return html.replace(BR, " ").replace(TAG, " ")
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&#039;", "'").replace("&#39;", "'")
            .replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">")
            .replace(SPACES, " ").trim()
    }

    private fun numberText(value: Double): String = if (value == Math.floor(value) && !value.isInfinite()) value.toLong().toString() else value.toString()

    private fun fingerprint(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray())
        .take(8).joinToString("") { "%02x".format(it) }

    @Serializable
    private data class MangaFireResponse<T>(val data: T)

    @Serializable
    private data class MangaFireList<T>(
        val data: List<T> = emptyList(),
        val meta: MangaFireMeta? = null,
    )

    @Serializable
    private data class MangaFireMeta(
        val page: Int = 1,
        val limit: Int = 50,
        @SerialName("has_more") val hasMore: Boolean = false,
        val total: Int = 0,
        @SerialName("last_page") val lastPage: Int = 1,
    )

    @Serializable
    private data class MangaFireCard(
        val id: String? = null,
        val url: String = "",
        val title: String = "",
        val type: String = "",
        val status: String = "",
        val poster: MangaFirePoster? = null,
        @SerialName("latest_chapter") val latestChapter: Double? = null,
    )

    @Serializable
    private data class MangaFireDetails(
        val id: String? = null,
        val url: String = "",
        val title: String = "",
        val type: String? = null,
        val status: String? = null,
        @SerialName("content_rating") val contentRating: String? = null,
        val poster: MangaFirePoster? = null,
        @SerialName("latest_chapter") val latestChapter: Double? = null,
        @SerialName("alt_titles") val altTitles: List<String>? = null,
        @SerialName("synopsis_html") val synopsisHtml: String? = null,
        val authors: List<MangaFireEntity>? = null,
        val artists: List<MangaFireEntity>? = null,
        val genres: List<MangaFireEntity>? = null,
        val themes: List<MangaFireEntity>? = null,
        val demographics: List<MangaFireEntity>? = null,
        val formats: List<MangaFireEntity>? = null,
        val year: Int? = null,
    )

    @Serializable
    private data class MangaFirePoster(val small: String? = null, val medium: String? = null, val large: String? = null)

    @Serializable
    private data class MangaFireEntity(val id: Int? = null, val name: String = "")

    @Serializable
    private data class MangaFireChapter(
        val id: String = "",
        val number: Double? = null,
        val name: String? = null,
        val volume: Double? = null,
        val language: String? = null,
        val type: String? = null,
        @SerialName("created_at") val createdAt: Long? = null,
        @SerialName("updated_at") val updatedAt: Long? = null,
    )

    @Serializable
    private data class MangaFirePagesResponse(val data: MangaFireChapterData)

    @Serializable
    private data class MangaFireChapterData(val pages: MangaFirePageList = MangaFirePageList())

    @Serializable
    private data class MangaFirePageList(val items: List<MangaFirePage> = emptyList())

    @Serializable
    private data class MangaFirePage(val url: String = "", val width: Int? = null, val height: Int? = null)

    companion object {
        private const val IV_SIZE = 12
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
        private val LENIENT = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false; coerceInputValues = true }
        private val POLYFILL = Regex("""https:[^"]+/polyfill-[^"]+\.js""")
        private val LINK = Regex("""https?://[^\s<>"']+""")
        private val BR = Regex("""(?i)<br\s*/?>""")
        private val TAG = Regex("""<[^>]+>""")
        private val SPACES = Regex("""\s+""")
    }
}
