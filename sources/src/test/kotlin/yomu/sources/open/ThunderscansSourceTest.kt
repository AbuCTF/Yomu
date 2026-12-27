package yomu.sources.open

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import yomu.source.Layout
import yomu.source.Permission
import yomu.source.Problem
import yomu.source.SeriesKey
import yomu.sources.FakeServer
import yomu.sources.assertProblem
import yomu.sources.checkContract

class ThunderscansSourceTest {
    private val server = FakeServer()
    private val base = server.url().toString().trimEnd('/')
    private val key = SeriesKey("thunderscans", "chaebol")
    private val source = ThunderscansSource(server.http, server.url(), FakeServer.FAST)

    @BeforeTest
    fun fill() {
        server.on("GET /") { request ->
            FakeServer.answer(if (request.url.queryParameter("s") != null) searchPage() else homePage())
        }
        server.on("GET /comics/") { FakeServer.answer(homePage()) }
        server.on("GET /comics/chaebol/") { FakeServer.answer(seriesPage()) }
        server.on("GET /chaebol-chapter-1/") { FakeServer.answer(chapterPage(listOf("$base/pages/0002_b.jpg", "$base/pages/0001_a.jpg"))) }
        server.on("GET /chaebol-chapter-2/") { FakeServer.answer(chapterPage(listOf("$base/pages/0001_c.jpg"))) }
        server.on("GET /chaebol-chapter-locked/") { FakeServer.answer(chapterPage(listOf("$base/pages/0001_c.jpg"), isProtected = true)) }
        server.on("GET /chaebol-chapter-token/") { FakeServer.answer(chapterPage(listOf("$base/pages/0001_c.jpg"), token = "abc")) }
        server.on("GET /chaebol-chapter-broken/") { FakeServer.answer("<html><body>no reader here</body></html>") }
        server.on("GET /chaebol-chapter-bad/") { FakeServer.answer(chapterPage(listOf("not a url"))) }
        server.on("GET /chaebol-chapter-relative/") { FakeServer.answer(chapterPage(listOf("/pages/0001_a.jpg", "../pages/0002_b.jpg"))) }
    }

    @AfterTest
    fun close() = server.close()

    @Test
    fun `keeps every promise a source makes`() = runBlocking { checkContract(source) }

    @Test
    fun `reads the series details and puts the chapters in reading order`() = runBlocking {
        val series = source.series(key)
        assertEquals("The Chaebol Family’s Genius Monster", series.card.title)
        assertEquals(listOf("재벌집 천재 괴물", "The chaebol genius monster"), series.card.otherTitles)
        assertEquals(listOf("Nakdong Duck"), series.authors)
        assertNull(series.artist)
        assertEquals("Naver Webtoon", series.publisher)
        assertEquals("Ongoing", series.status)
        assertEquals(listOf("Drama", "Revenge"), series.genres)
        assertTrue(series.description!!.contains("1993 began again"))
        assertNull(series.layout)
        assertEquals(false, series.finished)
        assertEquals(Permission.CREATOR_SAYS_YES, series.rights.permission)
        assertEquals("Used with permission", series.rights.license)
        assertEquals("https://en-thunderscans.com/", series.rights.licenseUrl)
        assertEquals("The Chaebol Family’s Genius Monster © Thunderscans EN", series.rights.credit)
        assertTrue(series.rights.mayDownload)
        assertEquals("$base/comics/chaebol/", series.rights.statedAt)
        assertEquals("$base/comics/chaebol/", series.webUrl)
        assertEquals("$base/uploads/cover.jpeg", series.card.cover?.url)
        assertEquals(480, series.card.cover?.width)
        assertEquals(623, series.card.cover?.height)

        val list = assertNotNull(source.chapters(key))
        assertEquals(listOf("1", "2"), list.chapters.map { it.number })
        assertEquals(listOf("Chapter 1", "Chapter 2"), list.chapters.map { it.title })
        assertEquals(listOf("chaebol-chapter-1", "chaebol-chapter-2"), list.chapters.map { it.key.chapter })
        assertTrue(list.chapters.all { it.published != null })
        assertNotNull(list.marker)
        assertNull(source.chapters(key, list.marker))
        assertNotNull(source.chapters(key, "an old marker"))
    }

    @Test
    fun `the page of a comic is loaded once for what it says about it and for its chapters`() = runBlocking {
        val (series, list) = source.whole(key)
        assertEquals(listOf("GET /comics/chaebol/"), server.paths)
        assertEquals(source.series(key), series)
        assertEquals(source.chapters(key), list)
    }

    @Test
    fun `pages keep the order the chapter lists, not the order of their file names`() = runBlocking {
        val pages = source.pages(key.chapter("chaebol-chapter-1"))
        assertEquals(listOf("$base/pages/0002_b.jpg", "$base/pages/0001_a.jpg"), pages.map { it.url })
        assertEquals(listOf("0002_b.jpg", "0001_a.jpg"), pages.map { it.name })
        assertTrue(pages.all { it.headers["User-Agent"] == "Yomu" })
    }

    @Test
    fun `page addresses that are not whole are read against the chapter page`() = runBlocking {
        val pages = source.pages(key.chapter("chaebol-chapter-relative"))
        assertEquals(listOf("$base/pages/0001_a.jpg", "$base/pages/0002_b.jpg"), pages.map { it.url })
    }

    @Test
    fun `a new chapter changes the marker and brings the new list`() = runBlocking {
        val first = assertNotNull(source.chapters(key))
        assertEquals(listOf("1", "2"), first.chapters.map { it.number })
        server.on("GET /comics/chaebol/") { FakeServer.answer(seriesPage(extra = true)) }
        val after = assertNotNull(source.chapters(key, first.marker))
        assertEquals(listOf("1", "2", "3"), after.chapters.map { it.number })
        assertEquals("Chapter 3", after.chapters.last().title)
    }

    @Test
    fun `a locked chapter is refused`() = runBlocking {
        assertProblem(Problem.NOT_ALLOWED) { source.pages(key.chapter("chaebol-chapter-locked")) }
        assertProblem(Problem.NOT_ALLOWED) { source.pages(key.chapter("chaebol-chapter-token")) }
    }

    @Test
    fun `a chapter without a readable page list is broken`() = runBlocking {
        assertProblem(Problem.BROKEN) { source.pages(key.chapter("chaebol-chapter-broken")) }
        assertProblem(Problem.BROKEN) { source.pages(key.chapter("chaebol-chapter-bad")) }
    }

    @Test
    fun `browse shows each series once`() = runBlocking {
        val cards = source.browse(null).items
        assertEquals(listOf("chaebol"), cards.map { it.key.series })
        assertEquals("The Chaebol Family’s Genius Monster", cards.single().title)
        assertEquals("$base/covers/chaebol.jpg", cards.single().cover?.url)
    }

    @Test
    fun `search asks the site and returns its cards`() = runBlocking {
        val found = source.search("chaebol", null).items
        assertEquals(listOf("chaebol"), found.map { it.key.series })
        assertEquals("chaebol", server.requests.last().url.queryParameter("s"))
        assertTrue(source.search("   ", null).items.isEmpty())
    }

    @Test
    fun `a pasted link to a series opens that series`() = runBlocking {
        val found = source.search("$base/comics/chaebol/", null).items
        assertEquals(listOf("chaebol"), found.map { it.key.series })
        assertEquals("The Chaebol Family’s Genius Monster", found.single().title)
    }

    @Test
    fun `a pasted link to a chapter finds the series that it belongs to`() = runBlocking {
        val found = source.search("$base/chaebol-chapter-1/", null).items
        assertEquals(listOf("chaebol"), found.map { it.key.series })
        assertEquals("The Chaebol Family’s Genius Monster", found.single().title)
    }

    @Test
    fun `a link with www in its address is the same site`() = runBlocking {
        val link = "http://www.${server.url().host}:${server.url().port}/comics/chaebol/"
        assertEquals(listOf("chaebol"), source.search(link, null).items.map { it.key.series })
    }

    @Test
    fun `a link from another site is searched for as words`() = runBlocking {
        source.search("https://example.com/comics/chaebol/", null)
        assertEquals("https://example.com/comics/chaebol/", server.requests.last().url.queryParameter("s"))
    }

    private fun homePage() = """
        <html><body>
        <div class="bs">
        <a href="$base/comics/chaebol/" title="The Chaebol Family’s Genius Monster">
          <div class="limit"><img src="$base/covers/chaebol.jpg"></div>
          <div class="tt">The Chaebol Family’s Genius Monster</div>
          <div class="status"><span class="status-dot Ongoing"></span> <i>Ongoing</i></div>
        </a>
        </div>
        <a href="$base/comics/chaebol/" title="The Chaebol Family’s Genius Monster"><div class="tt">The Chaebol Family’s Genius Monster</div></a>
        </body></html>
    """.trimIndent()

    private fun searchPage() = """
        <html><body>
        <a href="$base/comics/chaebol/" title="The Chaebol Family’s Genius Monster"><div class="tt">The Chaebol Family’s Genius Monster</div></a>
        </body></html>
    """.trimIndent()

    private fun seriesPage(extra: Boolean = false) = """
        <html><body>
        <h1 class="entry-title" itemprop="name">The Chaebol Family’s Genius Monster</h1>
        <div class="alternative"><div class="desktop-titles">재벌집 천재 괴물 / The chaebol genius monster</div></div>
        <div class="numscore">8.5</div>
        <div class="status"><span class="status-dot Ongoing"></span> <i>Ongoing</i></div>
        <div class="genres-container"><a href="$base/genres/drama/" rel="tag">Drama</a> <a href="$base/genres/revenge/" rel="tag">Revenge</a></div>
        <div class="entry-content entry-content-single" itemprop="description">
        <p>1993 began again with his memories intact.</p>
        <p>The murdered chaebol heir Jo Jinhu awakens in the body of a securities firm employee.</p>
        </div>
        <div class="see-more">See More</div>
        <div class="thumb" itemprop="image"><img width="480" height="623" src="$base/uploads/cover.jpeg" alt="The Chaebol Family’s Genius Monster"></div>
        <div class="imptdt"><h1> Type </h1> <i>Manhwa</i></div>
        <div class="imptdt"><h1> Status </h1> <i>Ongoing</i></div>
        <div class="imptdt"><h1> Artist </h1> <i>Nakdong Duck</i></div>
        <div class="imptdt"><h1> Serialization </h1> <i>Naver Webtoon</i></div>
        <ul>
        ${if (extra) """
        <li data-num="3">
          <a href="$base/chaebol-chapter-3/" >
            <div class="chbox"><div class="eph-num">
              <span class="chapternum">Chapter 3</span>
              <span class="chapterdate">June 10, 2026</span>
            </div></div>
          </a>
        </li>
        """ else ""}
        <li data-num="2">
          <a href="$base/chaebol-chapter-2/" >
            <div class="chbox"><div class="eph-num">
              <span class="chapternum">Chapter 2</span>
              <span class="chapterdate">June 3, 2026</span>
            </div></div>
          </a>
        </li>
        <li data-num="1">
          <a href="$base/chaebol-chapter-1/" >
            <div class="chbox"><div class="eph-num">
              <span class="chapternum">Chapter 1</span>
              <span class="chapterdate">May 27, 2026</span>
            </div></div>
          </a>
        </li>
        </ul>
        </body></html>
    """.trimIndent()

    private fun chapterPage(images: List<String>, isProtected: Boolean = false, token: String? = null): String {
        val list = images.joinToString(",") { "\"$it\"" }
        val unlock = if (token == null) "null" else "\"$token\""
        return """
            <html><body>
            <a href="$base/comics/chaebol/">The Chaebol Family’s Genius Monster</a>
            <div id="readerarea"></div>
            <script>ts_reader.run({"post_id":205971,"prevUrl":"","nextUrl":"$base/chaebol-chapter-2/","mode":"full","sources":[{"source":"Server 1","images":[$list]}],"lazyload":false,"defaultSource":"Server 1","protected":$isProtected,"is_novel":false,"unlock_token":$unlock});</script>
            </body></html>
        """.trimIndent()
    }
}
