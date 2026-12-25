package yomu.engine

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.jupiter.api.io.TempDir
import yomu.source.ArchiveRef
import yomu.source.ArchiveSource
import yomu.source.ChapterKey
import yomu.source.Limits
import yomu.source.PageRef
import yomu.source.PageSource

/** Odd servers for chapters that come as one file. The real fetcher, a real server and a real disk. */
class ArchiveServerTest {
    @TempDir lateinit var root: Path
    private val server = MockWebServer().apply { start() }
    private val client = OkHttpClient()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @AfterTest fun close() { scope.cancel(); server.close(); client.dispatcher.executorService.shutdown() }

    private val zip: ByteArray = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { z -> z.setLevel(0); for (i in 0 until 20) { z.putNextEntry(ZipEntry("$i.png").apply { time = 0 }); z.write(Pictures.png(i, 5000)); z.closeEntry() } } }.toByteArray()
    private val ledger = World().ledger
    private val label = Label(ChapterKey("s", "x", "1"))
    val sent = AtomicLong(); val asked = AtomicInteger()

    /** A server that does pieces the way most do. [odd] may answer instead. */
    private fun serve(tag: String? = "\"v1\"", odd: (n: Int, from: Int, to: Int, q: RecordedRequest) -> MockResponse? = { _, _, _, _ -> null }) { server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest): MockResponse {
        val n = asked.incrementAndGet(); val range = request.headers["Range"]
        val (from, to) = range?.removePrefix("bytes=")?.split("-")?.map { it.toInt() } ?: listOf(0, zip.size - 1)
        odd(n, from, to, request)?.let { return it }
        return if (range == null) all(tag) else part(from, to, tag)
    } } }
    fun part(from: Int, to: Int, tag: String?, size: Int = zip.size): MockResponse { val end = minOf(to, zip.size - 1); sent.addAndGet(end - from + 1L); return MockResponse.Builder().code(206).setHeader("Content-Range", "bytes $from-$end/$size").apply { if (tag != null) addHeaderLenient("ETag", tag) }.body(Buffer().write(zip, from, end - from + 1)).build() }
    fun all(tag: String?): MockResponse { sent.addAndGet(zip.size.toLong()); return MockResponse.Builder().apply { if (tag != null) addHeaderLenient("ETag", tag) }.body(Buffer().write(zip)).build() }

    private fun run(seconds: Int = 40, limits: Limits = Limits(1000.0, 1), asideFirst: Long = 500, done: (Status) -> Boolean = { it.state == State.READY }): Status = runBlocking {
        val source = object : PageSource, ArchiveSource { override val id = "s"; override val limits = limits; override suspend fun pages(chapter: ChapterKey): List<PageRef> = error("no"); override suspend fun archive(chapter: ChapterKey) = ArchiveRef(server.url("/1.cbz").toString()) }
        val clock = object : Clock { override fun running() = System.nanoTime() / 1_000_000; override fun wall() = System.currentTimeMillis() }
        val disk = FileDisk(root)
        // Everything the engine waits for goes a hundred times faster, or so.
        val e = Engine(disk, ledger, HttpFetcher(client, patience = Duration.ofSeconds(5)), { source }, MutableStateFlow(Net(true)), MutableStateFlow(Settings()), clock, 1, openArchive = { TestArchive(disk.read(it)!!) },
            rules = Rules(piece = 1000, firstWait = 1, longestWait = 5, busyFirst = 100, asideFirst = asideFirst, asideLongest = maxOf(asideFirst, 1000), pauseFirst = 50, pauseLongest = 100, look = 50, beat = 50), onError = { it.printStackTrace() })
        scope.launch { e.work() }; e.add(listOf(label)); val end = System.nanoTime() + seconds * 1_000_000_000L
        while (System.nanoTime() < end && e.chapters.value[label.key]?.let(done) != true) delay(20)
        e.chapters.value.getValue(label.key)
    }

    @Test fun `a plain server`() { serve(); assertEquals(State.READY, run().state); assertTrue(sent.get() == zip.size.toLong()) }

    @Test fun `a RAR file from a server that sends all of it at once is stopped where it begins`() {
        // At this pace all of it would take an hour.
        serve { _, _, _, _ -> MockResponse.Builder().body(Buffer().write("Rar!".toByteArray()).write(ByteArray(4_000_000))).throttleBody(1000, 1, TimeUnit.SECONDS).build() }
        assertEquals(Why.NOT_A_CBZ, run { it.why != null }.why)
    }

    @Test fun `a portal page in the middle does not throw away what has arrived`() {
        serve { n, from, _, _ -> if (n == 95) MockResponse.Builder().setHeader("Content-Type", "text/html").body("<html>Welcome to our Wi-Fi. Please sign in").build() else null }
        assertEquals(State.READY, run().state); assertTrue(sent.get() < zip.size * 1.2, "${sent.get()} for ${zip.size}")
    }

    @Test fun `after two such pages it still comes in pieces`() {
        val rnd = Random(1); var portals = 0
        serve { n, from, to, q ->
            if (from > 50_000 && portals < 2) { portals++; MockResponse.Builder().setHeader("Content-Type", "text/html").body("<html>Welcome to our Wi-Fi").build() }
            // the line cuts every 30 KB or so
            else if (q.headers["Range"] == null) { val k = rnd.nextInt(60_000); sent.addAndGet(k.toLong()); MockResponse.Builder().body(Buffer().write(zip, 0, k)).setHeader("Content-Length", zip.size).onResponseEnd(SocketEffect.CloseSocket()).build() }
            else null
        }
        assertEquals(State.READY, run().state)
    }

    @Test fun `a server that leaves out the mark when it is still the same`() {
        serve { n, from, to, q -> val r = part(from, to, null); if (q.headers["Range"] == null) null else if (q.headers["If-Range"] == null) r.newBuilder().setHeader("Last-Modified", "Wed, 21 Oct 2015 07:28:00 GMT").build() else r }
        assertEquals(State.READY, run().state); assertTrue(sent.get() < zip.size * 1.1, "${sent.get()} for ${zip.size}")
    }

    @Test fun `a server that gives smaller pieces than asked for`() {
        serve { _, from, to, q -> if (q.headers["Range"] != null) part(from, minOf(to, from + 511), "\"v1\"") else null }
        assertEquals(State.READY, run().state)
    }

    @Test fun `a server that ignores where the piece ends`() {
        serve { _, from, _, q -> if (q.headers["Range"] != null) part(from, zip.size - 1, "\"v1\"") else null }
        assertEquals(State.READY, run().state)
    }

    @Test fun `a mark with a letter that is not English`() {
        serve(tag = "\"第1話-1234\""); assertEquals(State.READY, run().state)
    }

    @Test fun `a file that comes compressed although nobody asked`() {
        val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(zip) } }.toByteArray()
        serve { _, _, _, _ -> sent.addAndGet(gz.size.toLong()); MockResponse.Builder().setHeader("Content-Encoding", "gzip").body(Buffer().write(gz)).build() }
        assertEquals(State.READY, run().state)
    }

    @Test fun `a server that answers 416 when the end is past the file`() {
        val small = zip.size; serve { _, from, to, q -> if (q.headers["Range"] != null && to >= small) MockResponse(416) else null }
        assertEquals(State.READY, run().state)
    }

    @Test fun `a file without a length that was cut once is a cut and not a damaged file`() {
        server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest): MockResponse { val n = asked.incrementAndGet(); val count = if (n == 1) zip.size * 6 / 10 else zip.size
            return MockResponse.Builder().body(Buffer().write(zip, 0, count)).removeHeader("Content-Length").setHeader("Connection", "close").onResponseEnd(SocketEffect.CloseSocket()).build() } }
        assertEquals(State.READY, run(asideFirst = 3_600_000).state)
    }

    @Test fun `more than two gigabytes in one go are refused before they come`() {
        val size = (2L shl 30) + (100L shl 20); var sent = 0L; 
        ServerSocket(0).use { ss ->
            thread(isDaemon = true) { while (true) { val s = try { ss.accept() } catch (_: IOException) { break }; thread(isDaemon = true) { try { val i = s.getInputStream().bufferedReader(); while (i.readLine().isNotEmpty()) {}; val o = s.getOutputStream()
                o.write("HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nContent-Length: $size\r\n\r\n".toByteArray()); val b = ByteArray(1 shl 20); while (sent < size) { o.write(b); sent += b.size } } catch (_: IOException) {} } } }
            var written = 0L; val c = OkHttpClient()
            val r = runBlocking { HttpFetcher(c).piece(ArchiveRef("http://localhost:${ss.localPort}/1.cbz"), 0, 1 shl 20, null) { _, _, n -> written += n } }
            c.dispatcher.executorService.shutdown()
            assertEquals(size, assertIs<Reply.TooBig>(r).size); assertEquals(0, written)
        }
    }

    /** "Transfer-Encoding: chunked" has an end mark of its own, so here nothing was cut on the way. The file at the server lacks its end. */
    @Test fun `a file that lacks its end at the source, sent in chunks`() {
        val zip = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { z -> z.setLevel(0); for (i in 0 until 20) { z.putNextEntry(ZipEntry("$i.png").apply { time = 0 }); z.write(Pictures.png(i, 5000)); z.closeEntry() } } }.toByteArray().let { it.copyOf(it.size * 6 / 10) }; val asked = AtomicInteger()
        server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest): MockResponse { asked.incrementAndGet(); return MockResponse.Builder().chunkedBody(Buffer().write(zip), 8192).build() } }
        val source = object : PageSource, ArchiveSource { override val id = "s"; override val limits = Limits(1000.0, 1); override suspend fun pages(chapter: ChapterKey): List<PageRef> = error("no"); override suspend fun archive(chapter: ChapterKey) = ArchiveRef(server.url("/1.cbz").toString()) }
        val clock = object : Clock { override fun running() = System.nanoTime() / 1_000_000; override fun wall() = System.currentTimeMillis() }; val disk = FileDisk(root); val label = Label(ChapterKey("s", "x", "1"))
        val e = Engine(disk, World().ledger, HttpFetcher(client, patience = Duration.ofSeconds(5)), { source }, MutableStateFlow(Net(true)), MutableStateFlow(Settings()), clock, 1, openArchive = { TestArchive(disk.read(it)!!) },
            rules = Rules(piece = 1000, firstWait = 1, longestWait = 5, look = 50, beat = 50), onError = { it.printStackTrace() })
        runBlocking { scope.launch { e.work() }; e.add(listOf(label)); val end = System.nanoTime() + 10_000_000_000L; while (System.nanoTime() < end && e.chapters.value[label.key]?.why == null) delay(20); delay(500) }
        assertTrue(asked.get() <= 2, "downloaded ${asked.get()} times in the first seconds"); assertEquals(Why.FILE_DAMAGED, e.chapters.value.getValue(label.key).why)
    }
}
