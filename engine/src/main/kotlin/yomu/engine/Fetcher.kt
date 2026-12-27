package yomu.engine

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ProtocolException
import java.security.MessageDigest
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream
import yomu.source.ArchiveRef
import yomu.source.PageRef
import kotlin.coroutines.resume

/** What came back for one page. The difference between [Line] and the rest decides whether it counts as a failure. */
sealed interface Reply {
    /** All the bytes the server promised. If it promised no number, [sure] is false: a cut looks like the end then. */
    class Body(val bytes: ByteArray, val sure: Boolean = true, val fresh: Int = bytes.size) : Reply

    /** One piece of a file, which is [size] bytes long in all. [fresh] is how much of it came with this answer. */
    class Piece(val bytes: ByteArray, val size: Long, val tag: String?, val fresh: Int = bytes.size) : Reply

    /** All of a file. The bytes have been handed over already. If the server promised no length, [sure] is false: a cut looks like the end then. */
    class Whole(val size: Long, val sha256: String, val sure: Boolean = true) : Reply

    /** All of a file would have come, and it is longer than was allowed. Nothing, or not much, was read. */
    class TooBig(val size: Long) : Reply

    /** The file at the server is not the one the other pieces came from, or the server cannot do pieces after all. */
    data object Changed : Reply

    /** The server answered, but not with a page. */
    data class No(val status: Int, val retryAfterMs: Long? = null, val why: String = "HTTP $status") : Reply

    /** Something went wrong on the way. [bytes] is how much had arrived: 0 means no connection, or a dead one. [part] is the good beginning of a piece. The server has said nothing at all if it isn't [isAnswered]. */
    data class Line(val why: String, val bytes: Long = 0, val part: Piece? = null, val isAnswered: Boolean = true) : Reply
}

/**
 * What has come of a page so far. It is filled while the page comes, so it is still there when the line is cut or the request is called back, and the
 * next one goes on behind it. That one gets it from [next], because a request that was called back can still write for a moment.
 */
class Half {
    private var bytes = ByteArray(0)
    @get:Synchronized var count = 0; private set
    /** How long all of it is. -1 if the server hasn't said so, or can't send only the rest. */
    @get:Synchronized var size = -1L; private set
    /** The server's mark for this version of the page. */
    @get:Synchronized var tag: String? = null; private set
    /** The server has said that it can send only the rest. Others may be able to as well. */
    @get:Synchronized var isSure = false; private set

    /** The first byte comes next, and there are [size] of them. */
    @Synchronized fun start(size: Long, tag: String?, isSure: Boolean = false) { bytes = ByteArray(0); count = 0; this.size = size; this.tag = tag; this.isSure = isSure }

    @Synchronized fun add(b: ByteArray, n: Int, from: Int = 0) {
        if (count + n > bytes.size) bytes = bytes.copyOf(maxOf(count + n, if (size > 0) size.toInt() else maxOf(bytes.size * 2, 64 shl 10)))
        System.arraycopy(b, from, bytes, count, n); count += n
    }

    @Synchronized fun all(): ByteArray = if (count == bytes.size) bytes else bytes.copyOf(count)

    /** The last [n] bytes. */
    @Synchronized fun end(n: Int): ByteArray = bytes.copyOfRange(count - n, count)

    /** For the next request. Null if there is nothing to go on from, or less than [least], because then it is quicker to start again. */
    @Synchronized fun next(least: Int = 1): Half? = if (count < least || count >= size) null else Half().also { it.start(size, tag, isSure); it.bytes = bytes.copyOf(count); it.count = count }
}

interface Fetcher {
    /**
     * [begun] is what an earlier request has got of the page, and then only the rest is fetched, if the server still has the same one. What comes goes in there too.
     * [arrived] hears how many bytes have come in now, on another thread.
     */
    suspend fun get(page: PageRef, begun: Half = Half(), arrived: (Long) -> Unit = {}): Reply

    /**
     * Up to [count] bytes of a large file, from [at] on. A null [count] asks for all of it in one go.
     * A server that cannot do pieces sends everything when asked for the first one. That goes to [write], as it arrives, on another thread,
     * unless it is longer than [most].
     */
    suspend fun piece(file: ArchiveRef, at: Long, count: Int?, tag: String?, arrived: (Long) -> Unit = {}, most: Long = Int.MAX_VALUE.toLong(), write: (at: Long, bytes: ByteArray, count: Int) -> Unit): Reply
}

/** Tuned for a slow line: no limit on how long a page takes, only on how long nothing arrives. */
class HttpFetcher(
    client: OkHttpClient,
    private val maxBytes: Int = 32 shl 20,
    private val slowest: Long = 1024,
    private val patience: Duration = Duration.ofSeconds(60),
    private val userAgent: String = "Yomu",
) : Fetcher {
    private val client = client.newBuilder()
        .callTimeout(Duration.ZERO).connectTimeout(Duration.ofSeconds(30))
        .readTimeout(patience).writeTimeout(Duration.ofSeconds(30))
        .retryOnConnectionFailure(true)
        .cache(null) // it would hand out the same broken page again, and write addresses to the disk
        .addNetworkInterceptor { chain ->
            // Page headers can hold the user's key. A redirect to another server must not take them along.
            val now = chain.request(); val first = now.tag(First::class.java)
            chain.proceed(when {
                first == null || first.url == now.url -> now
                sameServer(first.url, now.url) -> now.newBuilder().apply { for ((k, v) in first.headers) header(k, v) }.build() // OkHttp drops a password on the way from http to https
                else -> now.newBuilder().apply { first.headers.keys.forEach(::removeHeader); header("User-Agent", userAgent) }.build()
            })
        }.build()

    private class First(val url: HttpUrl, val headers: Map<String, String>)

    override suspend fun get(page: PageRef, begun: Half, arrived: (Long) -> Unit): Reply {
        var before = 0L
        if (begun.count > 0) rest(page, begun) { before = it; arrived(it) }?.let { return it }
        return ask(page.url, page.headers, emptyMap()) { r -> if (r.code == 200) all(r, begun, before) { arrived(before + it) } else no(r) }
    }

    private fun all(r: Response, begun: Half, before: Long, arrived: (Long) -> Unit): Reply {
        val length = r.body.contentLength(); val packed = r.header("Content-Encoding").equals("gzip", true)
        if (length > maxBytes) return Reply.No(200, why = "too big: $length bytes")
        val ranges = r.header("Accept-Ranges"); begun.start(if (packed || ranges.equals("none", true)) -1 else length, mark(r), isSure = ranges.equals("bytes", true))
        val short = drain(r, maxBytes.toLong(), arrived) { b, n -> begun.add(b, n) }
        val bytes = begun.all(); val fresh = (before + bytes.size).toInt()
        // Some servers promise a few bytes more than they have. If the picture is whole, so be it.
        if (short is Reply.Line && ImageCheck.check(bytes) is Check.Whole) return Reply.Body(bytes, fresh = fresh)
        if (short != null) return if (short is Reply.Line) Reply.Line(short.why, before + short.bytes) else short
        if (!packed) return Reply.Body(bytes, sure = length >= 0, fresh)
        val plain = try { GZIPInputStream(bytes.inputStream()).use { it.readNBytesUpTo(maxBytes + 1) } } catch (_: IOException) { return Reply.No(200, why = "cannot be unpacked") }
        return if (plain.size > maxBytes) Reply.No(200, why = "too big") else Reply.Body(plain)
    }

    /** What is missing of a page. Null if it can't be had alone, or doesn't fit. Then only all of it once more will do. */
    private suspend fun rest(page: PageRef, begun: Half, arrived: (Long) -> Unit): Reply? {
        val have = begun.count; val size = begun.size; val tag = begun.tag
        // Without a mark, the end of what is here has to come once more, and has to be the same.
        val lap = if (tag == null) begun.end(minOf(LAP, have)) else ByteArray(0); val at = have - lap.size; var isOther = false; var isNo = false
        val reply = ask(page.url, page.headers, mapOf("Range" to "bytes=$at-") + if (tag == null) emptyMap() else mapOf("If-Range" to tag)) { r ->
            if (r.code == 200) return@ask all(r, begun, 0, arrived)
            // Some servers refuse every request like this one. And an old address is refused with it or without.
            if (r.code != 206) { isOther = r.code == 416; isNo = r.code != 429 && r.code != 503; return@ask no(r) }
            isOther = range(r) != Triple(at.toLong(), size - 1, size) || r.header("Content-Encoding").equals("gzip", true)
            if (isOther) return@ask Reply.Changed
            var seen = 0
            val short = drain(r, size - at, arrived) { b, n ->
                val again = minOf(lap.size - seen, n)
                for (i in 0 until again) if (b[i] != lap[seen + i]) { isOther = true; throw IOException("another page") }
                seen += again; if (n > again) begun.add(b, n - again, again)
            }
            // As in [all].
            if (short is Reply.Line && ImageCheck.check(begun.all()) is Check.Whole) return@ask Reply.Body(begun.all(), fresh = begun.count - at)
            // The two parts were sent at different times. If they don't make a picture, nobody knows whose fault that is.
            if (short == null && ImageCheck.check(begun.all()) !is Check.Whole) isOther = true
            short ?: Reply.Body(begun.all(), fresh = (size - at).toInt())
        }
        if (isOther) begun.start(-1, null)
        return reply.takeIf { !isOther && !isNo }
    }

    override suspend fun piece(file: ArchiveRef, at: Long, count: Int?, tag: String?, arrived: (Long) -> Unit, most: Long, write: (Long, ByteArray, Int) -> Unit): Reply {
        val range = if (count == null) emptyMap() else mapOf("Range" to "bytes=$at-${at + count - 1}") + if (tag == null) emptyMap() else mapOf("If-Range" to tag)
        return ask(file.url, file.headers, range) { r ->
            val packed = r.header("Content-Encoding").equals("gzip", true)
            when (r.code) {
                206 -> {
                    val (from, to, size) = range(r) ?: return@ask Reply.Changed
                    // Another place, or more or less than was asked for: this server does not do pieces in a way that can be relied on.
                    if (count == null || packed || from != at || to != minOf(at + count, size) - 1) return@ask Reply.Changed
                    val out = ByteArrayOutputStream(count)
                    val short = drain(r, count.toLong(), arrived) { b, n -> out.write(b, 0, n) }
                    val piece = Reply.Piece(out.toByteArray(), size, mark(r))
                    if (piece.fresh.toLong() == to + 1 - at) piece else short as? Reply.No ?: Reply.Line((short as? Reply.Line)?.why ?: "a short piece", piece.fresh.toLong(), piece)
                }
                200 -> {
                    if (r.body.contentType()?.type == "text") return@ask Reply.No(200, why = "a web page")
                    if (at > 0) return@ask Reply.Changed
                    if (r.body.contentLength() > most) return@ask Reply.TooBig(r.body.contentLength())
                    val sha = MessageDigest.getInstance("SHA-256"); var n = 0L
                    val short = drain(r, most, arrived, packed) { b, count -> write(n, b, count); sha.update(b, 0, count); n += count }
                    if (short is Reply.No) Reply.TooBig(most + 1) else short ?: Reply.Whole(n, hex(sha.digest()), sure = packed || r.body.contentLength() >= 0)
                }
                416 -> Reply.Changed
                else -> no(r)
            }
        }
    }

    private suspend fun ask(address: String, headers: Map<String, String>, range: Map<String, String>, read: (Response) -> Reply): Reply {
        val request = try {
            val url = address.toHttpUrl()
            Request.Builder().url(url).tag(First::class.java, First(url, headers.filterKeys { !it.equals("Accept-Encoding", true) })).apply {
                header("User-Agent", userAgent)
                header("Accept-Encoding", "identity") // so that the promised length is the length of the file
                for ((k, v) in headers + range) header(k, v)
            }.build()
        } catch (_: IllegalArgumentException) { return Reply.No(0, why = "bad address") } // not the address itself: it can hold a key
        val call = client.newCall(request)
        return suspendCancellableCoroutine { c ->
            c.invokeOnCancellation { call.cancel() } // also cuts off a body that is still arriving
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) { c.resume(if (e is ProtocolException) Reply.No(0, why = "no sensible answer") else Reply.Line(e.message ?: e.javaClass.simpleName, isAnswered = false)) } // such as redirects in a circle
                override fun onResponse(call: Call, response: Response) {
                    c.resume(try { response.use(read) } catch (e: Exception) { Reply.Line(e.message ?: e.javaClass.simpleName) } catch (_: OutOfMemoryError) { Reply.No(200, why = "too big") })
                }
            })
        }
    }

    private fun no(r: Response) = Reply.No(r.code, retryAfter(r))

    /** The first and the last byte of what comes, and how many there are in all. */
    private fun range(r: Response): Triple<Long, Long, Long>? = RANGE.matchEntire(r.header("Content-Range").orEmpty())?.destructured?.toList()?.map { it.toLongOrNull() ?: return null }?.let { (from, to, size) -> Triple(from, to, size) }

    /** What tells one version of a file from the next. Weak marks and odd ones cannot be sent back. */
    private fun mark(r: Response): String? = listOf("ETag", "Last-Modified").firstNotNullOfOrNull { h -> r.header(h)?.takeIf { v -> !v.startsWith("W/") && v.all { it in ' '..'~' } } }

    /** Reads to the end. Null means everything the server promised has arrived. */
    private fun drain(r: Response, most: Long, arrive: (Long) -> Unit, packed: Boolean = false, take: (ByteArray, Int) -> Unit): Reply? {
        val length = if (packed) -1 else r.body.contentLength(); val buffer = ByteArray(64 shl 10)
        var total = 0L; var since = System.nanoTime(); var arrived = 0L
        val stream = r.body.byteStream().let { if (packed) GZIPInputStream(it) else it }
        while (true) {
            val n = try { stream.read(buffer) } catch (e: IOException) { return Reply.Line(e.message ?: "cut", total) }
            if (n < 0) break
            total += n; arrived += n
            if (total > most) return Reply.No(200, why = "too big")
            take(buffer, n); arrive(total)
            val took = System.nanoTime() - since
            if (took >= patience.toNanos()) {
                if (arrived * 1_000_000_000 / took < slowest) return Reply.Line("slower than $slowest bytes a second", total)
                since = System.nanoTime(); arrived = 0
            }
        }
        // OkHttp notices a short body on HTTP/1.1, but not on every HTTP/2 connection.
        return if (length >= 0 && total != length) Reply.Line("cut at $total of $length bytes", total) else null
    }

    private fun retryAfter(r: Response): Long? {
        val v = r.header("Retry-After")?.trim() ?: return null
        v.toLongOrNull()?.let { return it.coerceIn(0, 1_000_000_000) * 1000 }
        // Measured by the server's own clock, because the phone's may be wrong.
        return time(v)?.let { Duration.between(r.header("Date")?.let(::time) ?: ZonedDateTime.now(), it).toMillis().coerceAtLeast(0) }
    }
    private fun time(v: String) = runCatching { ZonedDateTime.parse(v.trim(), DateTimeFormatter.RFC_1123_DATE_TIME) }.getOrNull()

    /** InputStream.readNBytes came with Android 13. */
    private fun InputStream.readNBytesUpTo(most: Int): ByteArray {
        val out = ByteArrayOutputStream(); val b = ByteArray(64 shl 10)
        while (out.size() < most) { val n = read(b, 0, minOf(b.size, most - out.size())); if (n < 0) break; out.write(b, 0, n) }
        return out.toByteArray()
    }

    private companion object { val RANGE = Regex("bytes (\\d+)-(\\d+)/(\\d+)"); const val LAP = 4 shl 10 }
}

/** Whether the user's key may go to [now] when it was meant for [first]: the same server, or the same one that has moved from http to https. */
internal fun sameServer(first: HttpUrl, now: HttpUrl) = now.host == first.host &&
    (now.port == first.port && now.scheme == first.scheme || first.scheme == "http" && first.port == 80 && now.scheme == "https" && now.port == 443)
