package yomu.sources.search

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import yomu.source.Limits
import yomu.source.Paged
import yomu.source.Problem
import yomu.source.SourceException
import yomu.sources.net.SourceClient

/**
 * Titles, official links and charts from MangaBaka (https://mangabaka.org). No account.
 *
 * Its own data is under CC BY-NC-SA 4.0. Open source apps that earn nothing may use it if they show the credit, and nobody
 * may collect the catalog, so answers stay in memory only, for a day at most (about/data-license and
 * about/data-license-noncommercial there, read on 2026-12-26). Its about/acceptable-use also forbids a "competing service" or
 * a mirror and doesn't say what the first one is. It allowed 30 searches a minute from one connection.
 *
 * @param adult also return titles it rates pornographic. It returns them to everybody unless told otherwise
 */
class MangaBakaLookup(
    client: OkHttpClient,
    address: HttpUrl = "https://api.mangabaka.org/".toHttpUrl(),
    private val adult: Boolean = false,
    private val nanoTime: () -> Long = System::nanoTime,
) : TitleLookup, TitleCharts {
    override val name = "MangaBaka"
    override val credit = CREDIT

    // The pace is kept here instead, because there a search the user has already typed over still uses up a turn.
    private val client = SourceClient(client, address, limits = Limits(requestsPerSecond = Double.POSITIVE_INFINITY, atOnce = 1))
    private val endpoint = address.newBuilder().addPathSegments("v1/series/search").build()
    private val oneAtATime = Mutex()
    private var nextAt: Long? = null
    private val seen = LinkedHashMap<String, Answer>()

    private class Answer(val titles: List<KnownTitle>, val at: Long)

    override suspend fun find(words: String): List<KnownTitle> {
        if (words.isBlank()) return emptyList()
        return ask(titleKey(words)) {
            addQueryParameter("q", words.trim())
            addQueryParameter("limit", "10")
        }
    }

    override suspend fun chart(chart: Chart, kind: TitleKind?, cursor: String?): Paged<KnownTitle> {
        val page = cursor?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val titles = ask("$chart $kind $page", unasked = true) {
            if (kind != null) addQueryParameter("type", kind.name.lowercase())
            // Popularity is a rank there, so the smallest number is the most popular.
            addQueryParameter("sort_by", when (chart) { Chart.POPULAR -> "popularity_asc"; Chart.RISING -> "trending_7d"; Chart.BEST_RATED -> "score_desc" })
            addQueryParameter("content_rating", "safe")
            addQueryParameter("content_rating", "suggestive")
            addQueryParameter("page", page.toString())
            addQueryParameter("limit", "$PAGE")
        }
        // Should the service not know one of these words, it answers with anything.
        val fitting = titles.filter { kind == null || it.kind == null || it.kind == kind }
        return Paged(fitting, next = (page + 1).toString().takeIf { titles.size >= PAGE / 2 && page < PAGES })
    }

    /** @param unasked nobody typed for these, so only what may stand on a first screen */
    private suspend fun ask(key: String, unasked: Boolean = false, question: HttpUrl.Builder.() -> Unit): List<KnownTitle> =
        oneAtATime.withLock {
            seen[key]?.takeIf { nanoTime() - it.at < KEEP }?.let { return@withLock it.titles }
            val wait = nextAt?.let { it - nanoTime() } ?: 0
            // A long wait only comes from the service itself, after it said "too many".
            if (wait > 2 * GAP) throw SourceException(Problem.BUSY, "$name is busy", retryAfterMs = wait / 1_000_000)
            if (wait > 0) delay(wait / 1_000_000 + 1)
            nextAt = nanoTime() + GAP
            val titles = send(endpoint.newBuilder().apply(question).addQueryParameter("type_not", "novel").build(), unasked)
            seen.remove(key)
            seen[key] = Answer(titles, nanoTime())
            if (seen.size > 50) seen.remove(seen.keys.first())
            titles
        }

    private suspend fun send(url: HttpUrl, unasked: Boolean): List<KnownTitle> {
        val reply = try {
            client.json(url, Results.serializer(), what = "the answer from $name")
        } catch (e: SourceException) {
            if (e.problem == Problem.BUSY) nextAt = nanoTime() + (e.retryAfterMs ?: 10_000) * 1_000_000
            throw e
        }
        // One by one: a single odd entry must not cost the others.
        return reply.data.mapNotNull { it.read(Record.serializer()) }.filter { !unasked || it.rating != "erotica" && it.rating != "pornographic" }
            .mapNotNull { it.known() }.distinctBy { it.id }
    }

    private fun Record.known(): KnownTitle? {
        val id = (id as? JsonPrimitive)?.contentOrNull?.ifBlank { null } ?: return null
        // A merged record is a leftover that points at the one that replaced it.
        if (!adult && rating == "pornographic") return null
        if (type == "novel" || (state != null && state != "active")) return null
        val all = titles.mapNotNull { it.read(Name.serializer()) }.filter { it.title.isNotBlank() }
        fun best(test: (Name) -> Boolean) = all.filter(test).minByOrNull { it.order }?.title?.trim()
        // The three single fields are on their way out, so they only fill what the list leaves open.
        val plain = title?.trim()?.ifEmpty { null }
        val latin = best { it.language.endsWith("-Latn") } ?: romanized?.trim()?.ifEmpty { null }
        val original = best { "native" in it.traits && !it.language.endsWith("-Latn") } ?: native?.trim()?.ifEmpty { null }
        val main = best { it.language == "en" } ?: plain ?: latin ?: original ?: best { true } ?: return null
        return KnownTitle(
            id = id,
            title = main,
            original = original,
            romanized = latin,
            otherTitles = (listOfNotNull(plain, original, latin) + all.map { it.title.trim() }).filter { it != main }.distinct().take(60),
            places = links.mapNotNull { it.read(Link.serializer()) }
                .mapNotNull { officialPlace(it.url, it.type, it.language) }.distinctBy { it.url },
            webUrl = id.toLongOrNull()?.let { "https://mangabaka.org/$it" },
            kind = TitleKind.entries.firstOrNull { it.name.equals(type, ignoreCase = true) },
            authors = authors.mapNotNull { it.words() }.distinct(),
            description = description?.trim()?.ifEmpty { null },
            genres = genres.mapNotNull { it.words() }.map { word -> word.replace('_', ' ').replaceFirstChar { it.titlecase() } }.distinct(),
            finished = when (status) { "completed", "cancelled" -> true; "releasing", "hiatus", "upcoming" -> false; else -> null },
            cover = (template?.replace("{width}", "$COVER")?.replace("{format}", "jpg") ?: cover?.picture())?.toHttpUrlOrNull()
                // Only from the service itself. Whatever else stands there isn't its to give.
                ?.takeIf { it.isHttps && (it.host.endsWith(".mangabaka.org") || it.host.endsWith(".mangabaka.dev")) }?.let(client::image),
        )
    }

    /** A name on its own, or an entry with one in it. */
    private fun JsonElement.words(): String? = when (this) {
        is JsonPrimitive -> contentOrNull
        is JsonObject -> (this["name"] as? JsonPrimitive)?.contentOrNull
        else -> null
    }?.trim()?.ifEmpty { null }

    /** The older answers have several sizes, one inside the other. A small one is enough. */
    private fun JsonElement.picture(): String? = when (this) {
        is JsonPrimitive -> contentOrNull
        is JsonObject -> listOf("x350", "x250", "x150", "x1", "url", "raw").firstNotNullOfOrNull { this[it]?.picture() }
        else -> null
    }

    private fun <T> JsonElement.read(type: KSerializer<T>): T? = runCatching { SourceClient.lenient.decodeFromJsonElement(type, this) }.getOrNull()

    companion object {
        const val CREDIT = "Titles and links from MangaBaka and its data providers, mangabaka.org"

        /** Two seconds apart is 30 a minute. */
        private const val GAP = 2_000_000_000L
        private const val KEEP = 24L * 3600 * 1_000_000_000

        /** The most it gives at once. */
        private const val PAGE = 25

        /** Enough to look around. Everything beyond would be collecting its catalog. */
        private const val PAGES = 20

        /** One of the widths it has. */
        private const val COVER = 360
    }
}

@Serializable
private class Results(val data: List<JsonElement> = emptyList())

@Serializable
private class Record(
    val id: JsonElement? = null,
    val state: String? = null,
    val type: String? = null,
    @SerialName("content_rating") val rating: String? = null,
    val title: String? = null,
    @SerialName("native_title") val native: String? = null,
    @SerialName("romanized_title") val romanized: String? = null,
    val titles: List<JsonElement> = emptyList(),
    @SerialName("links_v2") val links: List<JsonElement> = emptyList(),
    val authors: List<JsonElement> = emptyList(),
    val description: String? = null,
    val genres: List<JsonElement> = emptyList(),
    val status: String? = null,
    @SerialName("cover_url_template") val template: String? = null,
    val cover: JsonElement? = null,
)

@Serializable
private class Name(
    val title: String,
    val language: String = "",
    val traits: List<String> = emptyList(),
    @SerialName("is_primary") val primary: Boolean = false,
) {
    val order: Int get() = if (primary) 0 else if ("official" in traits) 1 else if ("native" in traits) 2 else 3
}

@Serializable
private class Link(val url: String, val type: String? = null, val language: String? = null)
