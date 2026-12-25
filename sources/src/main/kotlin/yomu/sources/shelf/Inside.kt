package yomu.sources.shelf

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import yomu.source.ChapterKey
import yomu.source.PageRef
import yomu.source.SeriesKey
import yomu.sources.net.SourceClient

/**
 * The files that came with the app: the list, small covers and a few chapters.
 *
 * Add it to the app's OkHttpClient with `addInterceptor`. Then a cover or page from inside the app is fetched like any
 * other, only without a connection. Its address ends in ".invalid", which no server can ever have.
 *
 * A picture that is not in the app comes from the first of the [addresses], and from the next one where a network blocks that.
 */
class Inside internal constructor(
    private val open: (String) -> InputStream?,
    private val addresses: List<HttpUrl>,
    private val now: () -> Long,
) : Interceptor {
    constructor(open: (String) -> InputStream? = ::resource) : this(open, Shelf.ADDRESSES, System::currentTimeMillis)

    /** Null when the app came without it. */
    internal fun read(path: String): ByteArray? = if (isPlain(path)) open(path)?.use { it.readBytes() } else null

    internal fun has(path: String): Boolean = isPlain(path) && open(path)?.close() != null

    /** The pages of each chapter of each "source/series", out of `inside.json`. The downloader asks for them often, so they are worked out once. */
    private val chapters: Map<String, Map<String, List<PageRef>>> by lazy {
        read(INDEX)?.let { decode(it, INDEX_TYPE) }.orEmpty().mapValues { (series, some) ->
            some.mapNotNull { (chapter, lines) ->
                val pages = lines.mapNotNull { Line(it).page(address("inside/$series/$chapter/"), exact = true, headers = emptyMap()) }
                if (pages.isEmpty() || pages.size < lines.size) null else chapter to pages
            }.toMap()
        }
    }

    /** How many chapters of this series came with the app. */
    internal fun count(series: SeriesKey): Int = chapters["${series.source}/${series.series}"]?.size ?: 0

    /** Null for a chapter that has to be fetched. */
    internal fun pages(chapter: ChapterKey): List<PageRef>? = chapters["${chapter.source}/${chapter.series}"]?.get(chapter.chapter)

    internal fun address(path: String): HttpUrl = HttpUrl.Builder().scheme("https").host(HOST).addPathSegments(path).build()

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.host != HOST) return elsewhere(chain)
        val path = request.url.pathSegments.joinToString("/")
        val bytes = try { read(path) } catch (e: Exception) { throw IOException("A file in the app cannot be read", e) }
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(if (bytes == null) 404 else 200).message(if (bytes == null) "Not in the app" else "OK")
            .body((bytes ?: ByteArray(0)).toResponseBody(TYPES[path.substringAfterLast('.')]?.toMediaTypeOrNull())).build()
    }

    /** Which of the [addresses] to ask first until [until], so that not every picture waits for one that is blocked. */
    private class Choice(val which: Int, val until: Long)
    @Volatile private var choice = Choice(0, 0)

    /** The ones that have answered since the app was started. */
    private val proven = ConcurrentHashMap.newKeySet<Int>()

    private fun elsewhere(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val path = addresses.firstOrNull()?.let { request.url.below(it) } ?: return chain.proceed(request)
        val first = choice.takeIf { it.until - now() in 1..REMEMBERED }?.which ?: 0
        var trouble: IOException? = null
        for (turn in addresses.indices) {
            val which = (first + turn) % addresses.size
            val last = turn == addresses.lastIndex
            val next = Choice((which + 1) % addresses.size, now() + REMEMBERED)
            val url = addresses[which].newBuilder().addEncodedPathSegments(COVERS + path).encodedQuery(request.url.encodedQuery).build()
            // Some networks let a blocked address hang and never say so. One that has never answered doesn't get a minute for each try.
            val line = if (last || which in proven) chain
                else chain.withConnectTimeout(short(chain.connectTimeoutMillis()), TimeUnit.MILLISECONDS).withReadTimeout(short(chain.readTimeoutMillis()), TimeUnit.MILLISECONDS)
            val asked = System.nanoTime()
            try {
                val response = line.proceed(request.newBuilder().url(url).build())
                if (response.isSuccessful) proven += which
                if (response.isSuccessful && turn > 0) choice = Choice(which, now() + REMEMBERED)
                if (response.isSuccessful || last) return response
                response.close()
            } catch (e: IOException) {
                if (chain.call().isCanceled()) {
                    // Whoever scrolls past a cover doesn't wait for the answer. The next cover shouldn't start with the same silence.
                    if (which !in proven && System.nanoTime() - asked > SILENT) choice = next
                    throw e
                }
                trouble = trouble ?: e
            }
        }
        throw trouble ?: IOException("There is no address for ${request.url}")
    }

    /** 0 is without an end. */
    private fun short(millis: Int) = if (millis == 0) SHORT else minOf(millis, SHORT)

    /** What comes after "covers/", or null for any other address. */
    private fun HttpUrl.below(address: HttpUrl): String? =
        if (scheme != address.scheme || host != address.host || port != address.port) null
        else encodedPath.takeIf { it.startsWith(address.encodedPath + COVERS) }?.removePrefix(address.encodedPath + COVERS)?.ifEmpty { null }

    internal companion object {
        private const val COVERS = "covers/"
        private const val REMEMBERED = 10L * 60 * 1000
        private const val SHORT = 12_000
        private const val SILENT = 1_500_000_000L
        const val HOST = "inside.yomu.invalid"
        private const val INDEX = "inside.json"
        private val INDEX_TYPE = MapSerializer(String.serializer(), MapSerializer(String.serializer(), ListSerializer(String.serializer())))
        private val TYPES = mapOf("webp" to "image/webp", "jpg" to "image/jpeg", "png" to "image/png", "json" to "application/json")

        /** No way out of the folder. */
        fun isPlain(path: String) = path.isNotEmpty() && path.split('/').all { it.isNotEmpty() && it != "." && it != ".." && '\\' !in it }
    }
}

private fun resource(path: String): InputStream? = Inside::class.java.getResourceAsStream("/yomu/shelf/$path")
