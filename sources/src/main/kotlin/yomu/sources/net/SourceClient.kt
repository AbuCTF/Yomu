package yomu.sources.net

import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.Buffer
import yomu.source.Limits
import yomu.source.PageRef
import yomu.source.Problem
import yomu.source.SourceException

/** Something answers at the address, but it isn't the kind of server that somebody took it for. */
class OtherKind(message: String, cause: Throwable? = null) : SourceException(Problem.BROKEN, message, cause = cause)

/**
 * Sends one source's list and detail requests: signs them, keeps the pace, follows redirects without
 * leaking the sign-in, and turns bad answers into [SourceException]. Page images go through the download engine.
 *
 * @param address what the user added; the sign-in only ever goes to this server
 */
class SourceClient(
    client: OkHttpClient,
    val address: HttpUrl,
    credential: Credential = Credential.None,
    val limits: Limits = Limits(),
    private val userAgent: String = "Yomu",
    private val maxBytes: Long = 16L * 1024 * 1024,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    // No cache: an address can hold the user's key, and an old list would hide new chapters. No cookies: one
    // account's session must not travel with another account's key.
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .cache(null).cookieJar(CookieJar.NO_COOKIES).build()
    private val signIn = credential.headers()

    /** For Kavita, which wants the key in the address of every page as well. */
    internal val apiKey: String? = (credential as? Credential.ApiKey)?.clean()
    private val slots = Semaphore(limits.atOnce)
    private val turn = Mutex()
    private var nextStart = Long.MIN_VALUE

    class Reply(val code: Int, val url: HttpUrl, private val response: Response, val body: ByteArray) {
        fun header(name: String): String? = response.header(name)
        val text: String get() = body.decodeToString()
    }

    /** Headers for a page the download engine fetches. Empty for any server but the user's own. */
    fun headersFor(url: HttpUrl): Map<String, String> =
        if (address.sameServer(url)) signIn + ("User-Agent" to userAgent) else mapOf("User-Agent" to userAgent)

    fun image(url: HttpUrl): PageRef = PageRef(url.toString(), headers = headersFor(url))

    /** For the first request to a server the user just typed in: there "not found" means it is not a [kind] at all. */
    internal suspend fun <T> expecting(kind: String, ask: suspend () -> T): T = try {
        ask()
    } catch (e: SourceException) {
        if (e.cause is SerializationException) throw OtherKind(e.message.orEmpty(), e)
        if (e.problem != Problem.GONE) throw e
        throw OtherKind("There is no $kind at this address. Check the address and the kind of server", e)
    }

    /** For the request before a download: there "not found" speaks of the whole server, not of the chapter, so the chapter is not gone. */
    internal suspend fun <T> running(kind: String, ask: suspend () -> T): T = try {
        ask()
    } catch (e: SourceException) {
        if (e.problem != Problem.GONE) throw e
        throw SourceException(Problem.BUSY, "$kind does not answer at its address right now", cause = e)
    }

    suspend fun <T> json(url: HttpUrl, type: DeserializationStrategy<T>, post: String? = null, maxBytes: Long = this.maxBytes, what: String): T =
        read(send(url, post, accept = "application/json", maxBytes = maxBytes), type, what)

    fun <T> read(reply: Reply, type: DeserializationStrategy<T>, what: String): T = try {
        // How Kavita up to 0.8.9 says that something is gone.
        if (reply.code == 204) throw SourceException(Problem.GONE, "No longer on the server")
        lenient.decodeFromString(type, reply.text.removePrefix("\uFEFF"))
    } catch (e: SerializationException) {
        val page = reply.text.trimStart().startsWith("<")
        val why = if (page) "The server answered with a web page. Check the address, or sign in to the Wi-Fi first" else "Could not read $what"
        throw SourceException(Problem.BROKEN, why, cause = e)
    }

    /** Whether there is such a file, without fetching it. Null if the server does not say. */
    internal suspend fun has(url: HttpUrl): Boolean? = try {
        send(url, head = true)
        true
    } catch (e: SourceException) {
        when (e.problem) {
            Problem.GONE -> false
            Problem.BUSY -> throw e
            else -> null
        }
    }

    /** Returns 2xx, and 304 when [headers] asked for it. */
    suspend fun send(
        url: HttpUrl,
        post: String? = null,
        accept: String? = null,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Long = this.maxBytes,
        head: Boolean = false,
        raw: Boolean = false,
    ): Reply = slots.withPermit {
        var at = url
        var hops = 0
        while (true) {
            waitForTurn()
            val request = Request.Builder().url(at).apply {
                headersFor(at).forEach { (name, value) -> header(name, value) }
                headers.forEach { (name, value) -> header(name, value) }
                if (accept != null) header("Accept", accept)
                if (post != null) post(post.toRequestBody(JSON_TYPE))
                if (head) head()
            }.build()
            val reply = http.newCall(request).await(maxBytes)
            if (reply.code !in REDIRECTS) {
                if (reply.code in setOf(401, 403) && signIn.isNotEmpty() && !address.sameServer(at)) {
                    // It never got the sign-in, so blaming the key would send the user the wrong way.
                    throw SourceException(Problem.BROKEN, "The server sent us to ${at.origin()}. If that is its new address, change it")
                }
                return@withPermit if (raw) reply else reply.orThrow()
            }
            val next = reply.header("Location")?.let(at::resolve)
                ?: throw SourceException(Problem.BROKEN, "The server sent us nowhere")
            if (++hops > 5) throw SourceException(Problem.BROKEN, "The server keeps sending us in circles")
            if (at.isHttps && !next.isHttps) throw SourceException(Problem.BROKEN, "The server tried to switch off encryption")
            // Following a changed POST as a GET would quietly ask for something else.
            if (post != null && reply.code !in setOf(307, 308)) {
                val why = if (next.encodedPath == at.encodedPath) {
                    "The server has moved to ${next.origin()}. Change its address"
                } else {
                    "Something sent us to ${next.origin()} instead. Sign in to the Wi-Fi first, or check the address"
                }
                throw SourceException(Problem.BROKEN, why)
            }
            at = next
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    private suspend fun waitForTurn() {
        val gap = if (limits.requestsPerSecond.isInfinite() || limits.requestsPerSecond <= 0) 0L else (1e9 / limits.requestsPerSecond).toLong()
        if (gap == 0L) return
        // Waiting inside the lock: somebody who gives up while waiting then takes no turn from the others.
        turn.withLock {
            val wait = if (nextStart == Long.MIN_VALUE) 0 else nextStart - nanoTime()
            if (wait > 0) delay(wait / 1_000_000 + 1)
            nextStart = nanoTime() + gap
        }
    }

    private fun Reply.orThrow(): Reply = when (code) {
        in 200..299, 304 -> this
        401 -> throw SourceException(Problem.SIGN_IN, "The server did not accept the sign-in")
        403 -> throw SourceException(
            Problem.NOT_ALLOWED,
            if (signIn.isEmpty()) "The server refused the request" else "Your account on this server can’t do that",
        )
        404, 410 -> throw SourceException(Problem.GONE, "No longer on the server")
        // The last ones come from what stands in front of a home server while that restarts or is slow.
        408, 429, 503, 502, 504, in 520..524, 530 -> throw SourceException(Problem.BUSY, "The server is busy", retryAfterMs(header("Retry-After")))
        else -> throw SourceException(Problem.BROKEN, "The server answered with error $code")
    }

    companion object {
        @OptIn(ExperimentalSerializationApi::class)
        internal val lenient = Json {
            // Otherwise the message quotes the answer, and Kavita's account answer holds the user's key.
            exceptionsWithDebugInfo = false
            ignoreUnknownKeys = true
            coerceInputValues = true
            explicitNulls = false
        }
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)

        /** Seconds or an HTTP date. Null when missing, unreadable, already past or more than a week away. */
        fun retryAfterMs(header: String?, now: Instant = Instant.now()): Long? {
            val text = header?.trim() ?: return null
            val wait = text.toLongOrNull()?.let { Duration.ofSeconds(it.coerceIn(-1, Int.MAX_VALUE.toLong())) }
                ?: runCatching { Duration.between(now, ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()) }.getOrNull()
            return wait?.takeIf { !it.isNegative && it <= LONGEST_WAIT }?.toMillis()
        }

        private val LONGEST_WAIT = Duration.ofDays(7)
    }
}

private suspend fun Call.await(maxBytes: Long): SourceClient.Reply = suspendCancellableCoroutine { waiting ->
    waiting.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (waiting.isActive) waiting.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            val result = runCatching {
                response.use {
                    val source = it.body.source()
                    val kept = Buffer()
                    while (source.read(kept, 64L * 1024) != -1L) {
                        if (kept.size > maxBytes) throw SourceException(Problem.BROKEN, "The server's answer is far too long")
                    }
                    // Over HTTP/2 OkHttp does not notice a cut answer by itself.
                    val announced = it.body.contentLength()
                    if (it.isSuccessful && it.request.method != "HEAD" && announced != -1L && kept.size != announced) throw IOException("The answer was cut short")
                    SourceClient.Reply(it.code, it.request.url, it, kept.readByteArray())
                }
            }
            if (waiting.isActive) result.fold(waiting::resume, waiting::resumeWithException)
        }
    })
}
