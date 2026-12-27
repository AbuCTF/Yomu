package yomu.sources.open

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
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
import yomu.sources.catalog.Entry
import yomu.sources.catalog.Kind
import yomu.sources.catalog.Stand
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
    fun `the page of a chapter is known without asking the site`() {
        assertEquals("$base/chaebol-chapter-locked/", source.pageOf(key.chapter("chaebol-chapter-locked")))
        assertEquals(emptyList(), server.paths)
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

    /** As the site writes a card of its list, with the parts that it has put into comments. */
    private fun card(slug: String, title: String, number: String = "12", type: String = "Manhwa", status: String = "Ongoing", isNovel: Boolean = false) = """
        <div class="bs"><div class="bsx">
        <a href="$base/comics/$slug/" title="$title">
        <div class="limit"><div class="ply"></div>
        <!-- <span class="type $type"></span> -->
        ${if (isNovel) """<span class="novelabel"><i class="fas fa-book"></i> Novel</span>""" else ""}<img src="$base/covers/$slug.webp" class="ts-post-image" width="200" height="300"/></div>
        <div class="bigor"><div class="adds"><!-- <div class="epxs">Chapter $number</div> -->
        <div class="rt"><div class="rating"><div class="numscore">8.5</div></div></div></div>
        <div class="tt">$title</div>
        <div class="extra-info"><div class="imptdt"><div class="status"><span class="status-dot $status"></span> <i>$status</i></div></div></div></div>
        </a></div></div>
    """

    @Test
    fun `the list for the phone has the newest chapters first and leaves out the novels`() = runBlocking {
        server.on("GET /comics/") { request ->
            FakeServer.answer(
                if (request.url.queryParameter("page") == "3") "<html>nothing</html>" else if (request.url.queryParameter("page") == "43") EMPTY
                else """<html>${card("chaebol", "The Chaebol Family’s Genius Monster", "53.2")}${card("words", "Only Words [Novel]", isNovel = true)}${card("magical-%e2%98%85-hero", "Magical ★ Hero", "100-[END]", "Manga", "Completed")}
                <a href="$base/comics/aside/" title="Beside the list"><img src="x.jpg"></a>
                <a href="/comics/?page=1&#038;order=update">1</a><a href="/comics/?page=42&amp;order=update">42</a></html>"""
            )
        }
        val page = source.listed()
        assertEquals("page=1&order=update", server.requests.last().url.query)
        assertEquals(
            listOf(
                Entry(key, "The Chaebol Family’s Genius Monster", "$base/covers/chaebol.webp", 53, "53.2", null, Stand.GOES_ON, Kind.MANHWA, rating = 8.5f),
                Entry(SeriesKey("thunderscans", "magical-★-hero"), "Magical ★ Hero", "$base/covers/magical-%e2%98%85-hero.webp", 100, "100", null, Stand.FINISHED, Kind.MANGA, rating = 8.5f),
            ),
            page.entries,
        )
        assertEquals("2" to 42, page.next to page.pages)
        assertNull(source.listed("42").next)
        assertProblem(Problem.BROKEN) { source.listed("3") }
        // The list has become shorter meanwhile.
        assertEquals(emptyList<Entry>() to null, source.listed("43").run { entries to next })
    }

    @Test
    fun `the comics of a genre are asked for by its number`() = runBlocking {
        server.on("GET /comics/") { FakeServer.answer(card("chaebol", "The Chaebol") + card("magical-%e2%98%85-hero", "Magical") + """<a href="/comics/?genre%5B0%5D=29&#038;order=latest&#038;page=2">2</a>""") }
        val action = source.genresApart.first { it.words == "Action" }
        val page = source.ofGenre(action.id)
        assertEquals("29", server.requests.last().url.queryParameter("genre[]"))
        assertEquals("latest", server.requests.last().url.queryParameter("order"))
        assertEquals(listOf("chaebol", "magical-★-hero"), page.items)
        assertEquals("2", page.next)
        assertNull(source.ofGenre(action.id, "2").next)
        // Only the site's own page can say that a genre has no comics.
        server.on("GET /comics/") { FakeServer.answer(EMPTY) }
        assertEquals(emptyList<String>() to null, source.ofGenre(action.id).run { items to next })
        server.on("GET /comics/") { FakeServer.answer("<html>We are back soon</html>") }
        assertProblem(Problem.BROKEN) { source.ofGenre(action.id) }
        // Nobody has to be asked whether a comic may be shown after it was.
        assertEquals(listOf("Lolicon", "Adult", "Mature"), source.genresApart.take(3).map { it.words })
        assertEquals(source.genresApart.size, source.genresApart.distinctBy { it.id }.size)
    }

    @Test
    fun `the front page says when the newest chapters came`() = runBlocking {
        val now = Instant.parse("2026-12-27T12:00:00Z")
        val source = ThunderscansSource(server.http, server.url(), FakeServer.FAST, clock = Clock.fixed(now, ZoneOffset.UTC))
        server.on("GET /") {
            FakeServer.answer(
                """<div class="bsx"><a href="$base/comics/popular/" title="Popular"><div class="bigor"></div></a></div>
                <div class="bsx"><a href="$base/comics/chaebol/" title="The Chaebol"><div class="limit"></div></a><div class="bigor"><a href="$base/comics/chaebol/"><div class="tt">The Chaebol</div></a>
                <div class="chapter-list"><a href="$base/chaebol-chapter-36/"><div class="epxs">Chapter 36</div><div class="epxdate">2 hours</div></a><a href="$base/chaebol-chapter-35/"><div class="epxs">Chapter 35</div><div class="epxdate">4 weeks</div></a></div></div></div>"""
            )
        }
        assertEquals(mapOf("chaebol" to now - Duration.ofHours(2)), source.lately())
    }

    /** What the site shows for a page after the last one. */
    private val EMPTY = """<html><div class="listupd">
        </div><div class="hpage"><a href="?page=42&#038;order=update" class="l">Previous</a></div></html>"""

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
