package yomu.sources.kavita

import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import yomu.source.Problem
import yomu.source.SeriesKey
import yomu.sources.FakeServer
import yomu.sources.assertProblem
import yomu.sources.checkContract
import yomu.sources.net.Credential

class KavitaSourceTest {
    private val server = FakeServer()
    private val source = KavitaSource("home", "Kavita at home", server.client(Credential.ApiKey(KEY), "/kavita/"))
    private val series = SeriesKey("home", "7")

    @BeforeTest
    fun fill() {
        account("Download", "Login")
        server.on("POST /kavita/api/Series/v2") { request ->
            val page = request.url.queryParameter("PageNumber")
            val body = if (page == "1") """[${seriesJson(7, "Tower")},${seriesJson(8, "A novel", format = 3)}]""" else "[${seriesJson(9, "River")}]"
            FakeServer.answer(body, "Pagination" to """{"currentPage":$page,"itemsPerPage":100,"totalItems":3,"totalPages":2}""")
        }
        server.json("GET /kavita/api/Series/7", seriesJson(7, "Tower"))
        server.json("GET /kavita/api/Series/9", seriesJson(9, "River"))
        server.json(
            "GET /kavita/api/Series/metadata",
            """{"summary":"Up and up","language":"en","publicationStatus":2,"writers":[{"id":1,"name":"A. Writer"}],"pencillers":[{"id":1,"name":"A. Writer"},{"id":2,"name":"B. Artist"}]}""",
        )
        volumes(volume("1", 1f, chapter(11, "1"), chapter(12, "2")))
        server.on("GET /kavita/api/Series/chapter") { FakeServer.answer(chapter(it.url.queryParameter("chapterId")!!.toInt(), "1")) }
        shapes(0, 1, 2)
    }

    @AfterTest
    fun close() = server.close()

    @Test
    fun `keeps every promise a source makes`() = runBlocking {
        checkContract(source, listOf(KEY))
        assertTrue(server.requests.all { it.headers["X-API-Key"] == KEY })
        assertTrue(server.requests.none { KEY in it.url.toString() && "Reader/image" !in it.url.toString() })
    }

    @Test
    fun `every page has the key in its address, or Kavita turns it down`() = runBlocking {
        assertTrue(source.pages(series.chapter("11")).all { it.url.endsWith("&apiKey=$KEY") })
        val other = KavitaSource("home", "Kavita", server.client(Credential.Password("me", "secret"), "/kavita/"))
        assertProblem(Problem.SIGN_IN) { other.check() }
        assertProblem(Problem.SIGN_IN) { other.pages(series.chapter("11")) }
        Unit
    }

    @Test
    fun `says so when the address is some other server`() = runBlocking {
        val elsewhere = KavitaSource("home", "Kavita", server.client(Credential.ApiKey(KEY), "/komga/"))
        assertTrue("no Kavita" in assertProblem(Problem.BROKEN) { elsewhere.check() }.message!!)
    }

    @Test
    fun `leaves text books out of the list`() = runBlocking {
        val first = source.browse()
        assertEquals(listOf("Tower"), first.items.map { it.title })
        val second = source.browse(first.next)
        assertEquals(listOf("River"), second.items.map { it.title })
        assertNull(second.next)
    }

    @Test
    fun `reads a series`() = runBlocking {
        val found = source.series(series)
        assertEquals(listOf("탑"), found.card.otherTitles)
        assertEquals("Up and up", found.description)
        assertEquals(listOf("A. Writer", "B. Artist"), found.authors)
        assertEquals(true, found.finished)
        assertEquals(server.url("/kavita/library/3/series/7").toString(), found.webUrl)
        assertFalse(KEY in found.card.cover!!.url)
    }

    @Test
    fun `chapters follow Kavita's reading order`() = runBlocking {
        volumes(
            volume("-100000", -100_000f, chapter(31, "10.5", sort = 10.5f), chapter(30, "9", sort = 9f)),
            volume("100000", 100_000f, chapter(40, "Beach day", sort = 1f, special = true)),
            volume("2", 2f, chapter(21, "-100000", sort = -100_000f)),
            volume("1", 1f, chapter(12, "2", sort = 2f), chapter(11, "1", sort = 1f)),
        )
        val chapters = assertNotNull(source.chapters(series)).chapters
        assertEquals(listOf("11", "12", "21", "30", "31", "40"), chapters.map { it.key.chapter })
        assertEquals(listOf("1", "2", null, "9", "10.5", null), chapters.map { it.number })
        assertEquals(listOf("1", "1", "2", null, null, null), chapters.map { it.volume })
        assertEquals(listOf("Chapter 1", "Chapter 2", "Volume 2", "Chapter 9", "Chapter 10.5", "Beach day"), chapters.map { it.title })
        assertFalse(chapters.any { "100000" in it.toString() })
    }

    @Test
    fun `year 1 is no date`() = runBlocking {
        val chapters = assertNotNull(source.chapters(series)).chapters
        assertEquals(Instant.parse("2026-02-03T04:05:06.123Z"), chapters[0].published)
    }

    @Test
    fun `notices a swapped file`() = runBlocking {
        val before = assertNotNull(source.chapters(series)?.marker)
        volumes(volume("1", 1f, chapter(11, "1"), chapter(12, "2", bytes = 4001)))
        assertNotNull(source.chapters(series, before))
        Unit
    }

    @Test
    fun `asks for pages in a way that does not mark them read`() = runBlocking {
        val pages = source.pages(series.chapter("11"))
        assertEquals(listOf("0", "1", "2"), pages.map { it.name!!.substringAfter('/') })
        assertTrue(pages[1].url.startsWith(server.url("/kavita/api/Reader/image?chapterId=11&page=1").toString()))
        assertEquals(800 to 9000, pages[0].width to pages[0].height)
        assertTrue(pages.all { it.bytes == null && it.headers["X-API-Key"] == KEY })
    }

    @Test
    fun `a page Kavita cannot measure does not hide the ones after it`() = runBlocking {
        shapes(0)
        val pages = source.pages(series.chapter("11"))
        assertEquals(3, pages.size)
        assertNotNull(pages[0].width)
        assertNull(pages[1].width)
        shapes()
        assertEquals(3, source.pages(series.chapter("11")).size)
        // Also when the server cannot even send it.
        shapes(0)
        server.on("GET /kavita/api/Reader/image") { picture(minOf(it.url.queryParameter("page")!!.toInt(), 0), code = if (it.url.queryParameter("page") == "0") 206 else 500) }
        assertEquals(3, source.pages(series.chapter("11")).size)
    }

    @Test
    fun `a file that got shorter does not repeat its last page`() = runBlocking {
        // The chapter still says 3 until the next scan, and Kavita answers page 2 with page 1 again.
        shapes(0, 1)
        server.on("GET /kavita/api/Reader/image") { picture(minOf(it.url.queryParameter("page")!!.toInt(), 1)) }
        assertEquals(2, source.pages(series.chapter("11")).size)
        assertEquals(listOf("2", "1"), server.requests.filter { "image" in it.url.encodedPath }.map { it.url.queryParameter("page") })
        assertTrue(server.requests.filter { "image" in it.url.encodedPath }.all { it.headers["Range"] == "bytes=0-0" })
    }

    @Test
    fun `an old page count and a page that cannot be measured together`() = runBlocking {
        shapes(0)
        server.json("GET /kavita/api/Series/chapter", chapter(11, "1").replace("\"pages\":3", "\"pages\":6").also { assertTrue("\"pages\":6" in it) })
        server.on("GET /kavita/api/Reader/image") { picture(minOf(it.url.queryParameter("page")!!.toInt(), 3)) }
        assertEquals(4, source.pages(series.chapter("11")).size)
    }

    @Test
    fun `a chapter that says it has far too many pages is refused, and costs neither memory nor a request for each`() = runBlocking {
        for (count in listOf(2_000_000_000, 60_000)) {
            server.json("GET /kavita/api/Series/chapter", chapter(11, "1").replace("\"pages\":3", "\"pages\":$count"))
            server.on("GET /kavita/api/Reader/image") { picture(2) }
            assertTrue("$count pages" in withTimeout(20_000) { assertProblem(Problem.BROKEN) { source.pages(series.chapter("11")) } }.message!!)
        }
        assertTrue(server.requests.none { "image" in it.url.encodedPath })
    }

    @Test
    fun `no page is dropped when a proxy takes the tags away`() = runBlocking {
        shapes(0, 1)
        server.on("GET /kavita/api/Reader/image") { FakeServer.answer("x", code = 206) }
        assertEquals(3, source.pages(series.chapter("11")).size)
    }

    @Test
    fun `pages are asked for unpacked, or an empty one looks like a lost connection`() = runBlocking {
        assertTrue(source.pages(series.chapter("11")).all { it.headers["Accept-Encoding"] == "identity" })
    }

    @Test
    fun `a server that is starting does not make the chapter gone, an empty answer does`() = runBlocking {
        // Kavita up to 0.8.9 answers like this for a chapter it does not have.
        server.on("GET /kavita/api/Series/chapter") { FakeServer.answer("", code = 204) }
        assertProblem(Problem.GONE) { source.pages(series.chapter("11")) }
        server.on("GET /kavita/api/Account") { FakeServer.answer("404 page not found", code = 404) }
        assertProblem(Problem.BUSY) { source.pages(series.chapter("11")) }
        Unit
    }

    @Test
    fun `a damaged file is named as the reason`() = runBlocking {
        server.on("GET /kavita/api/Reader/file-dimensions") { FakeServer.answer("", code = 500) }
        assertTrue("could not read the file" in assertProblem(Problem.BROKEN) { source.pages(series.chapter("11")) }.message!!)
    }

    @Test
    fun `a file swapped during a download shows`() = runBlocking {
        val before = source.pages(series.chapter("11")).map { it.name }
        assertEquals(before, source.pages(series.chapter("11")).map { it.name })
        server.json("GET /kavita/api/Series/chapter", chapter(11, "1", bytes = 5000))
        assertTrue(source.pages(series.chapter("11")).map { it.name }.none { it in before })
    }

    @Test
    fun `reads the list of a long series of loose pictures`() = runBlocking {
        val files = (1..150).joinToString { """{"id":$it,"bytes":1,"filePath":"${"x".repeat(150_000)}"}""" }
        server.json("GET /kavita/api/Series/volumes", """[{"id":1,"minNumber":1,"name":"1","chapters":[{"id":11,"range":"1","minNumber":1,"files":[$files]}]}]""")
        assertEquals(150, source.chapters(series)?.chapters?.single()?.bytes)
    }

    @Test
    fun `pdf pages are drawn by the server, text books refused`() = runBlocking {
        server.json("GET /kavita/api/Series/chapter", chapter(11, "1", format = 4))
        assertTrue(source.pages(series.chapter("11")).all { "extractPdf=true" in it.url })
        server.json("GET /kavita/api/Series/chapter", chapter(11, "1", format = 3))
        assertProblem(Problem.BROKEN) { source.pages(series.chapter("11")) }
        Unit
    }

    @Test
    fun `an account without the Download role never sees a page`() = runBlocking {
        account("Login")
        assertProblem(Problem.NOT_ALLOWED) { source.pages(series.chapter("11")) }
        assertEquals(1, source.check().warnings.size)
        assertFalse(server.paths.any { "Reader" in it })
        account("Admin")
        assertEquals("0.9.2.1", source.check().version)
        assertTrue(source.check().warnings.isEmpty())
    }

    @Test
    fun `searches titles and skips text books`() = runBlocking {
        server.json(
            "GET /kavita/api/Search/search",
            """{"libraries":[],"series":[{"seriesId":7,"name":"Tower","originalName":"Tower","sortName":"Tower","localizedName":"탑","format":1,"libraryName":"Webtoons","libraryId":3},
            {"seriesId":8,"name":"Tower, the novel","originalName":"","sortName":"","localizedName":null,"format":3,"libraryName":"Books","libraryId":4}]}""",
        )
        val found = source.search("tower & co")
        assertEquals(listOf("7"), found.items.map { it.key.series })
        assertNull(found.next)
        assertEquals("tower & co", server.requests.single().url.queryParameter("queryString"))
        assertTrue(source.search(" ").items.isEmpty())
    }

    /** One byte of a page, with the tag Kavita makes from the file behind it. */
    private fun picture(page: Int, code: Int = 206) = FakeServer.answer("x", "ETag" to "\"tag-$page\"", code = code)

    private fun account(vararg roles: String) =
        server.json("GET /kavita/api/Account", """{"username":"reader","roles":[${roles.joinToString { "\"$it\"" }}],"kavitaVersion":"0.9.2.1"}""")

    private fun volumes(vararg volumes: String) = server.json("GET /kavita/api/Series/volumes", "[${volumes.joinToString()}]")

    private fun shapes(vararg pages: Int) = server.json(
        "GET /kavita/api/Reader/file-dimensions",
        pages.joinToString(prefix = "[", postfix = "]") { """{"width":800,"height":9000,"pageNumber":$it,"fileName":"$it.jpg","isWide":false}""" },
    )

    private companion object {
        const val KEY = "kavita-key-1234"

        fun seriesJson(id: Int, title: String, format: Int = 1) =
            """{"id":$id,"name":"$title","originalName":"$title","localizedName":"탑","sortName":"$title","pages":30,"format":$format,"libraryId":3,"libraryName":"Webtoons"}"""

        fun volume(name: String, number: Float, vararg chapters: String) =
            """{"id":1,"minNumber":$number,"maxNumber":$number,"name":"$name","chapters":[${chapters.joinToString()}]}"""

        fun chapter(id: Int, number: String, sort: Float = number.toFloatOrNull() ?: 0f, special: Boolean = false, bytes: Long = 4000, format: Int = 1) =
            """{"id":$id,"range":"$number","number":"$number","minNumber":${if (special) 100_000f else number.toFloat()},"maxNumber":0,"sortOrder":$sort,"pages":3,
            "isSpecial":$special,"title":"$number","titleName":"","releaseDate":"0001-01-01T00:00:00","createdUtc":"2026-02-03T04:05:06.123","format":$format,
            "files":[{"id":$id,"bytes":$bytes,"pages":3,"filePath":"/comics/$id.cbz"}]}"""
    }
}
