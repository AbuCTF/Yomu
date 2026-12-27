package yomu.engine

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import yomu.source.ArchiveRef
import yomu.source.PageRef

class FetcherTest {
    private val server = MockWebServer().apply { start() }
    private val client = OkHttpClient()
    private val fetcher = HttpFetcher(client, patience = Duration.ofMillis(700))
    private val picture = Pictures.png(1, 20_000)

    @AfterTest fun close() { server.close(); client.dispatcher.executorService.shutdown() }

    private fun get(answer: MockResponse, f: Fetcher = fetcher, headers: Map<String, String> = emptyMap()): Reply { server.enqueue(answer); return runBlocking { f.get(PageRef(server.url("/1.png").toString(), headers = headers)) } }
    private fun half() = Buffer().write(picture, 0, picture.size / 2)

    @Test fun `a page arrives whole`() {
        assertContentEquals(picture, assertIs<Reply.Body>(get(MockResponse.Builder().body(Buffer().write(picture)).build(), headers = mapOf("Referer" to "http://x/"))).bytes)
        val r = server.takeRequest()
        assertEquals("identity", r.headers["Accept-Encoding"]); assertEquals("http://x/", r.headers["Referer"]); assertEquals("Yomu", r.headers["User-Agent"])
    }

    @Test fun `a short body is the line's fault, on http 1`() {
        val r = assertIs<Reply.Line>(get(MockResponse.Builder().body(half()).setHeader("Content-Length", picture.size).onResponseEnd(SocketEffect.CloseSocket()).build()))
        assertTrue(r.bytes > 0, "$r")
    }

    @Test fun `a short body is the line's fault, on http 2`() {
        MockWebServer().use { s ->
            s.protocols = listOf(Protocol.H2_PRIOR_KNOWLEDGE); s.start()
            val f = HttpFetcher(client.newBuilder().protocols(listOf(Protocol.H2_PRIOR_KNOWLEDGE)).build())
            s.enqueue(MockResponse.Builder().body(half()).setHeader("Content-Length", picture.size).build()) // ends politely, only too early
            assertIs<Reply.Line>(runBlocking { f.get(PageRef(s.url("/1.png").toString())) })
        }
    }

    @Test fun `a stalled page is given up, a slow one is not`() {
        val stalled = assertIs<Reply.Line>(get(MockResponse.Builder().body(half()).setHeader("Content-Length", picture.size).onResponseEnd(SocketEffect.Stall).build()))
        assertTrue(stalled.bytes > 0)
        val slow = MockResponse.Builder().body(Buffer().write(picture)).throttleBody(2_000, 150, TimeUnit.MILLISECONDS).build() // takes twice as long as the patience
        assertContentEquals(picture, assertIs<Reply.Body>(get(slow)).bytes)
    }

    @Test fun `a page that only drips is given up`() {
        val f = HttpFetcher(client, slowest = 50_000, patience = Duration.ofMillis(500))
        assertTrue("slower" in assertIs<Reply.Line>(get(MockResponse.Builder().body(Buffer().write(picture)).throttleBody(500, 100, TimeUnit.MILLISECONDS).build(), f)).why)
    }

    @Test fun `no server at all is the line's fault, with nothing received`() {
        val gone = MockWebServer().run { start(); url("/1.png").toString().also { close() } }
        assertEquals(0, assertIs<Reply.Line>(runBlocking { fetcher.get(PageRef(gone)) }).bytes)
    }

    @Test fun `refusals carry the wait the server asks for`() {
        assertEquals(Reply.No(429, 120_000), get(MockResponse.Builder().code(429).setHeader("Retry-After", "120").build()))
        assertEquals(Reply.No(404), get(MockResponse(404)))
        assertEquals(Reply.No(503, 0), get(MockResponse.Builder().code(503).setHeader("Retry-After", "Wed, 21 Oct 2015 07:28:00 GMT").build()))
        assertNull(assertIs<Reply.No>(get(MockResponse.Builder().code(503).setHeader("Retry-After", "soon").build())).retryAfterMs)
    }

    @Test fun `a page too big for memory is refused`() {
        val f = HttpFetcher(client, maxBytes = 10_000)
        assertIs<Reply.No>(get(MockResponse.Builder().body(Buffer().write(picture)).build(), f))
        assertIs<Reply.No>(get(MockResponse.Builder().chunkedBody(Buffer().write(picture), 1000).build(), f))
    }

    @Test fun `a bad address says so without repeating it`() {
        val r = runBlocking { fetcher.get(PageRef("nonsense?apiKey=secret")) }
        assertIs<Reply.No>(r); assertTrue("secret" !in r.toString())
    }

    @Test fun `the user's key does not follow a redirect to another server`() {
        MockWebServer().use { other ->
            other.start(); other.enqueue(MockResponse.Builder().body(Buffer().write(picture)).build())
            val key = mapOf("X-API-Key" to "secret", "Cookie" to "session=secret")
            assertIs<Reply.Body>(get(MockResponse.Builder().code(302).setHeader("Location", other.url("/elsewhere.png")).build(), headers = key))
            assertEquals("secret", server.takeRequest().headers["X-API-Key"])
            val there = other.takeRequest(); assertNull(there.headers["X-API-Key"]); assertNull(there.headers["Cookie"])
        }
        server.enqueue(MockResponse.Builder().code(302).setHeader("Location", "/moved.png").build()) // the same server may have it
        assertIs<Reply.Body>(get(MockResponse.Builder().body(Buffer().write(picture)).build(), headers = mapOf("X-API-Key" to "secret")))
        server.takeRequest(); assertEquals("secret", server.takeRequest().headers["X-API-Key"])
    }

    // ---- A page that was cut

    /** Half of the page has come, and then the line was cut. */
    private fun cut(answer: MockResponse.Builder.() -> Unit = {}): Half {
        server.enqueue(MockResponse.Builder().body(half()).setHeader("Content-Length", picture.size).onResponseEnd(SocketEffect.CloseSocket()).apply(answer).build()); val begun = Half()
        assertIs<Reply.Line>(runBlocking { fetcher.get(PageRef(server.url("/1.png").toString()), begun) }); server.takeRequest(); return begun
    }
    /** Asks for the rest. The server has these answers, one after the other. */
    private fun rest(begun: Half, vararg answers: MockResponse.Builder.() -> Unit): Pair<Reply, Long> {
        for (a in answers) server.enqueue(MockResponse.Builder().apply(a).build()); var n = 0L
        return runBlocking { fetcher.get(PageRef(server.url("/1.png").toString()), begun) { n = it } } to n
    }
    private fun MockResponse.Builder.from(at: Int, to: Int = picture.size, bytes: ByteArray = picture) { code(206); setHeader("Content-Range", "bytes $at-${bytes.size - 1}/${bytes.size}"); body(Buffer().write(bytes, at, to - at)); if (to < bytes.size) { setHeader("Content-Length", bytes.size - at); onResponseEnd(SocketEffect.CloseSocket()) } }

    @Test fun `the rest of a page is enough although the server promised more`() {
        val more = picture.size + 100; val begun = cut { setHeader("Content-Length", more) }; val at = begun.count - minOf(4096, begun.count)
        val (r, _) = rest(begun.next()!!, { code(206); setHeader("Content-Range", "bytes $at-${more - 1}/$more"); body(Buffer().write(picture, at, picture.size - at)); setHeader("Content-Length", more - at); onResponseEnd(SocketEffect.CloseSocket()) })
        whole(r)
    }

    @Test fun `a page that was cut goes on where it stopped`() {
        val begun = cut { setHeader("ETag", "\"v1\"") }; val have = begun.count; assertTrue(have > 0)
        val (r, arrived) = rest(begun.next()!!, { from(have) })
        whole(r); assertEquals(picture.size - have, (r as Reply.Body).fresh); assertEquals(r.fresh.toLong(), arrived); assertTrue(r.sure)
        val q = server.takeRequest(); assertEquals("bytes=$have-", q.headers["Range"]); assertEquals("\"v1\"", q.headers["If-Range"]); assertEquals("identity", q.headers["Accept-Encoding"])
        // Cut twice.
        val more = begun.next()!!; assertIs<Reply.Line>(rest(more, { from(have, have + 5000) }).first); assertEquals(have + 5000, more.count)
        whole(rest(more.next()!!, { from(have + 5000) }).first)
    }

    @Test fun `without a mark the end of what is here has to come again and be the same`() {
        val begun = cut(); val at = begun.count - 4096
        whole(rest(begun.next()!!, { from(at) }).first)
        val q = server.takeRequest(); assertEquals("bytes=$at-", q.headers["Range"]); assertNull(q.headers["If-Range"])
        val other = Pictures.png(2, 20_000).let { if (it.size >= picture.size) it.copyOf(picture.size) else it + ByteArray(picture.size - it.size) }
        val (r, arrived) = rest(begun.next()!!, { from(at, bytes = other) }, { body(Buffer().write(picture)) })
        whole(r); assertTrue(arrived >= picture.size); server.takeRequest(); assertNull(server.takeRequest().headers["Range"])
    }

    @Test fun `a server that has another page by now, or can't send the rest, sends all of it`() {
        val begun = cut { setHeader("ETag", "\"v1\"") }; val have = begun.count; val all: MockResponse.Builder.() -> Unit = { body(Buffer().write(picture)) }
        whole(rest(begun.next()!!, all).first); server.takeRequest()
        val odd = listOf<MockResponse.Builder.() -> Unit>({ code(416) }, { code(403) }, { code(400) }, { from(have + 1) }, { from(0) }, { code(206); body(part(have, picture.size)) }, { from(have, bytes = picture + 0) })
        for (o in odd) { val (r, _) = rest(begun.next()!!, o, all); whole(r); assertEquals("bytes=$have-", server.takeRequest().headers["Range"]); assertNull(server.takeRequest().headers["Range"]) }
        // The mark is right and the page isn't.
        val r = rest(begun.next()!!, { from(have); body(Buffer().write(ByteArray(picture.size - have))) }, all).first; whole(r)
        // A server that is busy is left alone, and what is here stays.
        repeat(2) { server.takeRequest() }; val left = begun.next()!!
        assertEquals(Reply.No(429, 60_000), rest(left, { code(429); setHeader("Retry-After", "60") }).first); assertEquals(have, left.next()!!.count)
        // So it does if the address has expired.
        assertEquals(Reply.No(403), rest(left, { code(403) }, { code(403) }).first); assertEquals(have, left.next()!!.count)
    }

    @Test fun `only what can be gone on with is kept`() {
        assertNull(cut { setHeader("Accept-Ranges", "none") }.next())
        val z = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(picture) } }.toByteArray()
        assertNull(cut { body(Buffer().write(z, 0, z.size / 2)); setHeader("Content-Length", z.size); setHeader("Content-Encoding", "gzip") }.next())
        assertNull(cut().next(least = picture.size))
        assertNull(Half().next()); assertNull(Half().apply { start(3, null); add(byteArrayOf(1, 2, 3), 3) }.next(), "it is whole")
    }

    private fun piece(at: Long, count: Int?, tag: String?, answer: MockResponse.Builder.() -> Unit): Pair<Reply, ByteArray> {
        server.enqueue(MockResponse.Builder().apply(answer).build()); val file = Buffer()
        return runBlocking { fetcher.piece(ArchiveRef(server.url("/1.cbz").toString()), at, count, tag) { from, b, n -> assertEquals(file.size, from); file.write(b, 0, n) } } to file.readByteArray()
    }
    private fun part(from: Int, to: Int) = Buffer().write(picture, from, to - from)

    @Test fun `a large file comes in pieces`() {
        val (r, _) = piece(5000, 1000, "\"v1\"") { code(206); setHeader("Content-Range", "bytes 5000-5999/${picture.size}"); setHeader("ETag", "\"v1\""); body(part(5000, 6000)) }
        assertIs<Reply.Piece>(r); assertContentEquals(picture.copyOfRange(5000, 6000), r.bytes); assertEquals(picture.size.toLong(), r.size); assertEquals("\"v1\"", r.tag)
        val q = server.takeRequest(); assertEquals("bytes=5000-5999", q.headers["Range"]); assertEquals("\"v1\"", q.headers["If-Range"])
        val (last, _) = piece(20_000, 1000, null) { code(206); setHeader("Content-Range", "bytes 20000-${picture.size - 1}/${picture.size}"); setHeader("ETag", "W/\"weak\""); body(part(20_000, picture.size)) }
        assertIs<Reply.Piece>(last); assertNull(last.tag); assertEquals(picture.size - 20_000, last.bytes.size)
    }

    @Test fun `a server without pieces sends all of it, once`() {
        val (r, file) = piece(0, 1000, null) { body(Buffer().write(picture)) }
        assertIs<Reply.Whole>(r); assertContentEquals(picture, file); assertEquals(sha256(picture), r.sha256)
        assertIs<Reply.Line>(piece(0, null, null) { body(half()); setHeader("Content-Length", picture.size); onResponseEnd(SocketEffect.CloseSocket()) }.first)
        assertIs<Reply.No>(piece(0, 1000, null) { body("<html>Sign in"); setHeader("Content-Type", "text/html") }.first)
    }

    @Test fun `another file, or another piece than asked for, is not mixed in`() {
        val (r, file) = piece(5000, 1000, "\"v1\"") { body(Buffer().write(picture)) }; assertEquals(Reply.Changed, r); assertEquals(0, file.size)
        assertEquals(Reply.Changed, piece(5000, 1000, null) { code(206); setHeader("Content-Range", "bytes 0-999/${picture.size}"); body(part(0, 1000)) }.first)
        assertEquals(Reply.Changed, piece(50_000, 1000, null) { code(416) }.first)
        assertIs<Reply.Line>(piece(5000, 1000, null) { code(206); setHeader("Content-Range", "bytes 5000-5999/${picture.size}"); body(part(5000, 5500)) }.first)
    }

    @Test fun `calling a page back cuts the connection`() = runBlocking {
        server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = MockResponse.Builder().body(Buffer().write(picture)).throttleBody(100, 200, TimeUnit.MILLISECONDS).build() }
        val job = async(Dispatchers.Default) { HttpFetcher(client, slowest = 0).get(PageRef(server.url("/1.png").toString())) }
        delay(600); job.cancelAndJoin()
        val end = System.nanoTime() + 3_000_000_000
        while (client.dispatcher.runningCallsCount() > 0 && System.nanoTime() < end) delay(20)
        assertEquals(0, client.dispatcher.runningCallsCount())
    }

    // ---- Servers that do odd things

    private fun always(answer: () -> MockResponse) { server.dispatcher = object : mockwebserver3.Dispatcher() { override fun dispatch(request: mockwebserver3.RecordedRequest) = answer() } }
    private fun whole(r: Reply) = assertContentEquals(picture, assertIs<Reply.Body>(r).bytes)

    @Test fun `redirects in a circle are an answer, not a dead line`() { always { MockResponse.Builder().code(302).setHeader("Location", "/1.png").build() }; assertIs<Reply.No>(runBlocking { fetcher.get(PageRef(server.url("/1.png").toString())) }) }

    @Test fun `the app's own cache is not used`() {
        val dir = java.nio.file.Files.createTempDirectory("cache").toFile(); val c = OkHttpClient.Builder().cache(okhttp3.Cache(dir, 50L shl 20)).build(); val f = HttpFetcher(c); var n = 0
        always { MockResponse.Builder().body(Buffer().write(if (n++ == 0) picture.copyOf(9000) else picture)).setHeader("Cache-Control", "public, max-age=31536000").build() }; val page = PageRef(server.url("/1.png?apiKey=SECRET123").toString())
        runBlocking { f.get(page); whole(f.get(page)) }; c.cache!!.flush(); assertTrue(dir.listFiles()!!.none { "SECRET123" in it.readText(Charsets.ISO_8859_1) })
    }

    @Test fun `a page that comes compressed although nobody asked is unpacked`() {
        val z = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(picture) } }.toByteArray(); whole(get(MockResponse.Builder().body(Buffer().write(z)).setHeader("Content-Encoding", "gzip").build()))
        assertIs<Reply.No>(get(MockResponse.Builder().body(Buffer().write(z.copyOf(500))).setHeader("Content-Encoding", "gzip").build()))
    }

    @Test fun `without a promised length nobody is sure that it was the end`() {
        val r = get(MockResponse.Builder().body(Buffer().write(picture, 0, 9000)).removeHeader("Content-Length").setHeader("Connection", "close").onResponseEnd(SocketEffect.ShutdownConnection).build()); assertEquals(false, assertIs<Reply.Body>(r).sure)
    }

    @Test fun `a whole picture is taken although the server promised more`() = whole(get(MockResponse.Builder().body(Buffer().write(picture)).setHeader("Content-Length", picture.size + 100).onResponseEnd(SocketEffect.CloseSocket()).build()))

    @Test fun `a date to come back at is measured by the server's clock`() {
        fun at(s: Long) = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(java.time.ZonedDateTime.of(2020, 1, 1, 0, 0, 0, 0, java.time.ZoneOffset.UTC).plusSeconds(s))
        assertEquals(120_000L, assertIs<Reply.No>(get(MockResponse.Builder().code(503).setHeader("Date", at(0)).setHeader("Retry-After", at(120)).build())).retryAfterMs)
    }

    @Test fun `the key follows a server from http to https, and nowhere else`() {
        fun same(a: String, b: String) = sameServer(a.toHttpUrl(), b.toHttpUrl())
        assertTrue(same("http://k.example/a", "https://k.example/b")); assertTrue(same("http://k.example:8080/a", "http://k.example:8080/b"))
        for (b in listOf("https://other.example/a", "https://k.example:8443/a", "http://k.example:81/a", "https://cdn.k.example/a")) assertTrue(!same("http://k.example/a", b), b); assertTrue(!same("https://k.example/a", "http://k.example/a"))
    }

    @Test fun `it says how much has arrived`() {
        server.enqueue(MockResponse.Builder().body(Buffer().write(picture)).build()); var n = 0L; runBlocking { fetcher.get(PageRef(server.url("/1.png").toString())) { n = it } }; assertEquals(picture.size.toLong(), n)
    }

    private fun get(f: HttpFetcher, answer: MockResponse) = get(answer, f)
    private fun slow(every: Long, bytes: Long = 2000) = MockResponse.Builder().body(Buffer().write(picture)).throttleBody(bytes, every, TimeUnit.MILLISECONDS).build()

    @Test fun `the app's own time limits do not cut a slow page`() {
        val app = OkHttpClient.Builder().callTimeout(Duration.ofMillis(400)).readTimeout(Duration.ofMillis(50)).build()
        assertContentEquals(picture, assertIs<Reply.Body>(get(HttpFetcher(app, patience = Duration.ofSeconds(5)), slow(100))).bytes)
    }

    /** A body that comes in steps of this many bytes after this many milliseconds. */
    private fun line(vararg steps: Pair<Int, Long>) = OkHttpClient.Builder().addInterceptor { chain ->
        val all = Buffer().write(picture); var i = 0
        val source = object : Source { override fun read(sink: Buffer, byteCount: Long): Long { if (all.exhausted()) return -1; val (n, wait) = steps[minOf(i++, steps.size - 1)]; Thread.sleep(wait); return all.read(sink, n.toLong()) }; override fun timeout() = Timeout.NONE; override fun close() {} }.buffer()
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(object : ResponseBody() { override fun contentType(): MediaType? = null; override fun contentLength() = picture.size.toLong(); override fun source(): BufferedSource = source }).build()
    }.build()

    @Test fun `the speed is measured anew every minute`() {
        // steady and just fast enough: 10,000 bytes a second, and 5000 are asked for
        assertIs<Reply.Body>(runBlocking { HttpFetcher(line(1000 to 100L), slowest = 5000, patience = Duration.ofMillis(300)).get(PageRef("http://x/1.png")) })
        // a quick start does not make up for a line that only drips afterwards
        assertIs<Reply.Line>(runBlocking { HttpFetcher(line(8000 to 0L, 8000 to 0L, 100 to 50L), slowest = 5000, patience = Duration.ofMillis(300)).get(PageRef("http://x/1.png")) })
    }

    @Test fun `a disk that fails while a file arrives does not leave the request hanging`() {
        server.enqueue(MockResponse.Builder().body(Buffer().write(picture)).build())
        assertIs<Reply.Line>(assertNotNull(runBlocking { withTimeoutOrNull(5000) { HttpFetcher(OkHttpClient()).piece(ArchiveRef(server.url("/1.cbz").toString()), 0, 1000, null) { _, _, _ -> throw IOException("no space left on device") } } }, "never came back"))
    }

    @Test fun `the date of a file marks its version when there is no better mark`() {
        server.enqueue(MockResponse.Builder().code(206).setHeader("Content-Range", "bytes 0-999/${picture.size}").setHeader("Last-Modified", "Wed, 21 Oct 2015 07:28:00 GMT").body(Buffer().write(picture, 0, 1000)).build())
        assertEquals("Wed, 21 Oct 2015 07:28:00 GMT", assertIs<Reply.Piece>(runBlocking { HttpFetcher(OkHttpClient()).piece(ArchiveRef(server.url("/1.cbz").toString()), 0, 1000, null) { _, _, _ -> } }).tag)
    }

    @Test fun `a page that unpacks to more than fits is refused`() {
        val z = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(ByteArray(100_000)) } }.toByteArray()
        assertIs<Reply.No>(get(HttpFetcher(OkHttpClient(), maxBytes = 10_000), MockResponse.Builder().body(Buffer().write(z)).setHeader("Content-Encoding", "gzip").build()))
    }

    @Test fun `a page of an absurd size is refused, and is not the line's fault`() {
        assertIs<Reply.No>(get(HttpFetcher(OkHttpClient()), MockResponse.Builder().body(Buffer().write(picture)).setHeader("Content-Length", 3_000_000_000L).build()))
    }
}
