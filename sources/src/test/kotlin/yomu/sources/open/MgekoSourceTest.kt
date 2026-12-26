package yomu.sources.open

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import yomu.source.Permission
import yomu.source.Problem
import yomu.source.SeriesKey
import yomu.sources.FakeServer
import yomu.sources.assertProblem
import yomu.sources.checkContract

class MgekoSourceTest {
    private val server = FakeServer()
    private val base = server.url().toString().trimEnd('/')
    private val key = SeriesKey("mgeko", "test-comic")
    private val source = MgekoSource(server.http, server.url(), FakeServer.FAST)

    @BeforeTest
    fun fill() {
        server.on("GET /browse-comics/") { request ->
            FakeServer.answer(if (request.url.queryParameter("q") != null) listing("Test Comic") else listing())
        }
        server.on("GET /manga/test-comic/") { FakeServer.answer(seriesPage()) }
        server.on("GET /manga/test-comic/all-chapters/") { FakeServer.answer(allChapters()) }
        server.on("GET /reader/en/test-comic-chapter-0-1-eng-li/") { FakeServer.answer(readerPage("chapter-0-1", listOf("1.jpg"))) }
        server.on("GET /reader/en/test-comic-chapter-1-eng-li/") { FakeServer.answer(readerPage("chapter-1", listOf("2.jpg", "1.jpg"))) }
        server.on("GET /reader/en/test-comic-chapter-2-eng-li/") { FakeServer.answer(readerPage("chapter-2", listOf("1.jpg"))) }
    }

    @AfterTest
    fun close() = server.close()

    @Test
    fun `keeps every promise a source makes`() = runBlocking { checkContract(source) }

    @Test
    fun `reads the series details and credits`() = runBlocking {
        val series = source.series(key)
        assertEquals("Test Comic", series.card.title)
        assertEquals(listOf("Test Comic Alt", "Another Name"), series.card.otherTitles)
        assertEquals(listOf("Some Author"), series.authors)
        assertEquals("Mgeko", series.publisher)
        assertEquals("Ongoing", series.status)
        assertEquals(listOf("Action", "Fantasy"), series.genres)
        assertEquals(false, series.finished)
        assertTrue(series.description!!.contains("A hero wakes in another world"))
        assertEquals(Permission.CREATOR_SAYS_YES, series.rights.permission)
        assertEquals("Used with permission", series.rights.license)
        assertEquals("https://www.mgeko.cc/", series.rights.licenseUrl)
        assertEquals("Test Comic © Mgeko", series.rights.credit)
        assertEquals("$base/manga/test-comic/", series.rights.statedAt)
        assertEquals("https://cdn.example/cover.jpg", series.card.cover?.url)
    }

    @Test
    fun `puts the chapters in reading order and changes its marker when there is a new one`() = runBlocking {
        val list = assertNotNull(source.chapters(key))
        assertEquals(listOf("0", "1", "2"), list.chapters.map { it.number })
        assertEquals(listOf("Chapter 0", "Chapter 1", "Chapter 2"), list.chapters.map { it.title })
        assertEquals(listOf("test-comic-chapter-0-1-eng-li", "test-comic-chapter-1-eng-li", "test-comic-chapter-2-eng-li"), list.chapters.map { it.key.chapter })
        assertNotNull(list.marker)
        assertNull(source.chapters(key, list.marker))
        assertNotNull(source.chapters(key, "an old marker"))
    }

    @Test
    fun `pages keep the order of the reader page`() = runBlocking {
        val pages = source.pages(key.chapter("test-comic-chapter-1-eng-li"))
        assertEquals(
            listOf(
                "https://imgsrv5.com/mg1/fastcdn/cdn_mangaraw/test-comic/chapter-1/2.jpg",
                "https://imgsrv5.com/mg1/fastcdn/cdn_mangaraw/test-comic/chapter-1/1.jpg",
            ),
            pages.map { it.url },
        )
        assertEquals(listOf("2.jpg", "1.jpg"), pages.map { it.name })
        assertTrue(pages.all { it.headers["User-Agent"] == "Yomu" })
    }

    @Test
    fun `a pasted link to a series or a chapter opens that series`() = runBlocking {
        assertEquals(listOf("test-comic"), source.search("$base/manga/test-comic/", null).items.map { it.key.series })
        assertEquals(listOf("test-comic"), source.search("$base/reader/en/test-comic-chapter-1-eng-li/", null).items.map { it.key.series })
    }

    @Test
    fun `search asks the site and returns its cards`() = runBlocking {
        val found = source.search("test", null).items
        assertEquals(listOf("test-comic"), found.map { it.key.series })
        assertEquals("Test Comic", found.single().title)
        assertEquals("test", server.requests.last().url.queryParameter("q"))
        assertTrue(source.search("   ", null).items.isEmpty())
    }

    @Test
    fun `a chapter without pictures is broken`() = runBlocking {
        server.on("GET /reader/en/test-comic-chapter-1-eng-li/") { FakeServer.answer("<html><body>no pages</body></html>") }
        assertProblem(Problem.BROKEN) { source.pages(key.chapter("test-comic-chapter-1-eng-li")) }
    }

    private fun seriesPage() = """
        <html><head><meta property="og:image" content="https://cdn.example/cover.jpg"></head><body>
        <h1 class="novel-title text2row">Test Comic</h1>
        <h2 class="alternative-title text1row">Test Comic Alt, Another Name</h2>
        <div class="author"><span>Author:</span><a href="#"><span itemprop="author">Some Author</span></a></div>
        <div class="header-stats"><span><strong class="ongoing">Ongoing</strong> <small>Status</small></span></div>
        <div class="categories"><ul>
        <li><a href="/browse-comics/?genre_included=Action " title="Action Genre">Action</a></li>
        <li><a href="/browse-comics/?genre_included=Fantasy " title="Fantasy Genre">Fantasy</a></li>
        <li><a href="/browse-comics/?genre_included=Manhwa " title="Manhwa Genre">Manhwa</a></li>
        </ul></div>
        <p class="description">Test Comic is a Manga. The Summary is <br><br> A hero wakes in another world. </p>
        </body></html>
    """.trimIndent()

    private fun allChapters() = """
        <html><body>
        <a href="/reader/en/test-comic-chapter-2-eng-li/">2-eng-li</a>
        <a href="/reader/en/test-comic-chapter-0-1-eng-li/">0-1-eng-li</a>
        <a href="/reader/en/test-comic-chapter-1-eng-li/">1-eng-li</a>
        </body></html>
    """.trimIndent()

    private fun readerPage(chapter: String, files: List<String>) = """
        <html><body>
        <a href="/manga/test-comic/">Test Comic</a>
        ${files.joinToString("\n") { """<img src="https://imgsrv5.com/mg1/fastcdn/cdn_mangaraw/test-comic/$chapter/$it">""" }}
        </body></html>
    """.trimIndent()

    private fun listing(title: String = "Test Comic") = """
        <html><body><script>{"results":[{"url":"/manga/test-comic/","title":"$title","cover":"https://cdn.example/cover.jpg","status":"Ongoing","chapters":"3","genres":["Action"]}],"next":null}</script></body></html>
    """.trimIndent()
}
