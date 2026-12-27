package yomu.sources.komga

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
import yomu.source.Layout
import yomu.source.Permission
import yomu.source.Problem
import yomu.source.SeriesKey
import yomu.sources.FakeServer
import yomu.sources.assertProblem
import yomu.sources.checkContract
import yomu.sources.net.Credential

class KomgaSourceTest {
    private val server = FakeServer()
    private val source = KomgaSource("home", "Komga at home", server.client(Credential.ApiKey(KEY), "/komga/"))
    private val series = SeriesKey("home", "S1")

    @BeforeTest
    fun fill() {
        server.json("GET /komga/api/v2/users/me", user("FILE_DOWNLOAD", "PAGE_STREAMING", "USER"))
        server.on("POST /komga/api/v1/series/list") { request ->
            when (request.url.queryParameter("page")) {
                "0" -> FakeServer.answer("""{"content":[${seriesJson("S1", "Tower")},${seriesJson("S9", "Gone", deleted = true)}],"last":false,"number":0}""")
                else -> FakeServer.answer("""{"content":[${seriesJson("S2", "River")}],"last":true,"number":1}""")
            }
        }
        server.json("GET /komga/api/v1/series/S1", seriesJson("S1", "Tower"))
        server.json("GET /komga/api/v1/series/S2", seriesJson("S2", "River"))
        books(book("B1", "1"), book("B2", "2"))
        server.json("GET /komga/api/v1/books/B1", book("B1", "1"))
        server.json("GET /komga/api/v1/books/B2", book("B2", "2"))
        listOf("B1", "B2").forEach { server.json("GET /komga/api/v1/books/$it/pages", PAGES) }
    }

    @AfterTest
    fun close() = server.close()

    @Test
    fun `keeps every promise a source makes`() = runBlocking {
        checkContract(source, listOf(KEY))
        assertTrue(server.requests.all { it.headers["X-API-Key"] == KEY && KEY !in it.url.toString() })
    }

    @Test
    fun `reads a series`() = runBlocking {
        val found = source.series(series)
        assertEquals("Tower", found.card.title)
        assertEquals(listOf("탑"), found.card.otherTitles)
        assertEquals(Layout.VERTICAL, found.layout)
        assertEquals("ko", found.language)
        assertEquals(false, found.finished)
        assertEquals(listOf("A. Writer"), found.authors)
        assertEquals(Permission.OWN_SERVER, found.rights.permission)
        assertEquals(server.url("/komga/series/S1").toString(), found.webUrl)
        assertEquals(KEY, found.card.cover?.headers?.get("X-API-Key"))
    }

    @Test
    fun `reads chapters over several pages of the list, once each`() = runBlocking {
        server.on("POST /komga/api/v1/books/list") { request ->
            when (request.url.queryParameter("page")) {
                "0" -> FakeServer.answer("""{"content":[${book("B1", "1")},${book("B2", "2")}],"last":false,"totalElements":3}""")
                else -> FakeServer.answer("""{"content":[${book("B2", "2")},${book("B3", "10.10")}],"last":true,"totalElements":3}""")
            }
        }
        val chapters = assertNotNull(source.chapters(series)).chapters
        assertEquals(listOf("B1", "B2", "B3"), chapters.map { it.key.chapter })
        assertEquals("10.10", chapters.last().number)
        assertEquals(3, chapters[0].pageCount)
        assertEquals(5_000_000, chapters[0].bytes)
        assertEquals(Instant.parse("2026-01-02T00:00:00Z"), chapters[0].published)
        val asked = server.requests.first { it.url.encodedPath.endsWith("books/list") }
        assertEquals("metadata.numberSort,asc", asked.url.queryParameter("sort"))
        assertTrue("\"S1\"" in asked.body!!.utf8())
    }

    @Test
    fun `a book removed while we read the list hides no other`() = runBlocking {
        var books = (1..5).map { book("B$it", "$it") }
        var asked = 0
        server.on("POST /komga/api/v1/books/list") { request ->
            val from = request.url.queryParameter("page")!!.toInt() * 2
            val part = books.drop(from).take(2)
            val answer = """{"content":[${part.joinToString()}],"last":${from + 2 >= books.size},"totalElements":${books.size}}"""
            if (asked++ == 0) books = books.drop(1)
            FakeServer.answer(answer)
        }
        assertEquals(listOf("B2", "B3", "B4", "B5"), source.chapters(series)?.chapters?.map { it.key.chapter })
    }

    @Test
    fun `a list that never stands still is tried again later`() = runBlocking {
        var total = 10
        server.on("POST /komga/api/v1/books/list") { FakeServer.answer("""{"content":[${book("B1", "1")}],"last":false,"totalElements":${total++}}""") }
        assertNotNull(assertProblem(Problem.BUSY) { source.chapters(series) }.retryAfterMs)
        assertEquals(6, server.requests.size)
    }

    @Test
    fun `a list that never ends is no series, and is not read for ever`() = runBlocking {
        // The same books, whatever part of the list is asked for.
        server.on("POST /komga/api/v1/books/list") { FakeServer.answer("""{"content":[${book("B1", "1")},${book("B2", "2")}],"last":false,"totalElements":5}""") }
        val thrown = withTimeout(20_000) { assertProblem(Problem.BROKEN) { source.chapters(series) } }
        assertTrue("too long" in thrown.message!!)
        assertEquals(2, server.requests.size)
        // And new ones each time.
        var asked = 0
        server.on("POST /komga/api/v1/books/list") { FakeServer.answer("""{"content":[${(1..5000).joinToString { n -> """{"id":"B${asked * 5000 + n}"}""" }}],"last":false,"totalElements":5}""").also { asked++ } }
        withTimeout(60_000) { assertProblem(Problem.BROKEN) { source.chapters(series) } }
        assertEquals(11, asked)
    }

    @Test
    fun `a last page with nothing but a book that was there already is an end like any other`() = runBlocking {
        // Komga sorts by number, and books with the same number can change places between two parts of the list.
        server.on("POST /komga/api/v1/books/list") { request ->
            when (request.url.queryParameter("page")) {
                "0" -> FakeServer.answer("""{"content":[${book("B1", "1")},${book("B2", "2")}],"last":false,"totalElements":3}""")
                else -> FakeServer.answer("""{"content":[${book("B2", "2")}],"last":true,"totalElements":3}""")
            }
        }
        assertEquals(listOf("B1", "B2"), source.chapters(series)?.chapters?.map { it.key.chapter })
    }

    @Test
    fun `notices a new, swapped or removed file`() = runBlocking {
        val before = assertNotNull(source.chapters(series)?.marker)
        assertNull(source.chapters(series, before))
        books(book("B1", "1"), book("B2", "2", size = 5_000_001))
        assertNotNull(source.chapters(series, before))
        books(book("B1", "1"))
        assertNotNull(source.chapters(series, before))
        books(book("B1", "1"), book("B2", "2"), book("B3", "3"))
        assertNotNull(source.chapters(series, before))
        books(book("B1", "1"), book("B2", "2"))
        assertNull(source.chapters(series, before))
    }

    @Test
    fun `pages are the original files, in order, with their sizes`() = runBlocking {
        val pages = source.pages(series.chapter("B1"))
        assertEquals(listOf("1/a.jpg", "2/b.jpg", "3/b.jpg"), pages.map { it.name })
        assertEquals(server.url("/komga/api/v1/books/B1/pages/2?contentNegotiation=false").toString(), pages[1].url)
        assertEquals(listOf<Long?>(1000, 2000, null), pages.map { it.bytes })
        assertEquals(800 to 12000, pages[0].width to pages[0].height)
        assertNull(pages[2].width)
        assertTrue(pages.all { it.headers["X-API-Key"] == KEY })
    }

    @Test
    fun `a pdf page has no size or shape to check, because the server draws it`() = runBlocking {
        server.json("GET /komga/api/v1/books/B1", book("B1", "1", profile = "PDF"))
        val pages = source.pages(series.chapter("B1"))
        assertTrue(pages.all { it.bytes == null && it.width == null && it.height == null })
        server.json("GET /komga/api/v1/books/B1", book("B1", "1", profile = "PDF", size = 5_000_001))
        assertTrue(source.pages(series.chapter("B1")).zip(pages).none { (new, old) -> new.name == old.name }, "a swapped file shows")
    }

    @Test
    fun `two different pages with one name are refused, because Komga sends the first one twice`() = runBlocking {
        server.json("GET /komga/api/v1/books/B1/pages", """[{"number":1,"fileName":"2.jpg","sizeBytes":4628},{"number":2,"fileName":"2.jpg","sizeBytes":4911}]""")
        assertTrue("same name" in assertProblem(Problem.BROKEN) { source.pages(series.chapter("B1")) }.message!!)
    }

    @Test
    fun `a file with a damaged page is refused, because Komga hides the hole`() = runBlocking {
        server.json("GET /komga/api/v1/books/B1", book("B1", "1", comment = "ERR_1007 [002.jpg, info, 1.txt]"))
        assertTrue("002.jpg" in assertProblem(Problem.BROKEN) { source.pages(series.chapter("B1")) }.message!!)
        for (harmless in listOf("ERR_1007 [notes.txt]", "ERR_1005")) {
            server.json("GET /komga/api/v1/books/B1", book("B1", "1", comment = harmless))
            assertEquals(3, source.pages(series.chapter("B1")).size, harmless)
        }
    }

    @Test
    fun `a server that is starting does not make the chapter gone`() = runBlocking {
        // What a proxy answers while the server behind it is not up.
        server.on("GET /komga/api/v2/users/me") { FakeServer.answer("404 page not found", code = 404) }
        assertProblem(Problem.BUSY) { source.pages(series.chapter("B1")) }
        Unit
    }

    @Test
    fun `a book in Komga's trash is gone, though it still lists its pages`() = runBlocking {
        server.json("GET /komga/api/v1/books/B1", book("B1", "1", deleted = true))
        assertProblem(Problem.GONE) { source.pages(series.chapter("B1")) }
        Unit
    }

    @Test
    fun `text books and unreadable files say so`() = runBlocking {
        server.json("GET /komga/api/v1/books/B1", book("B1", "1", profile = "EPUB"))
        assertTrue("text book" in assertProblem(Problem.BROKEN) { source.pages(series.chapter("B1")) }.message!!)
        server.json("GET /komga/api/v1/books/B1", book("B1", "1", profile = ""))
        assertProblem(Problem.BROKEN) { source.pages(series.chapter("B1")) }
        server.json("GET /komga/api/v1/books/B2/pages", "[]")
        assertProblem(Problem.BROKEN) { source.pages(series.chapter("B2")) }
        Unit
    }

    @Test
    fun `a file Komga is still reading is worth another try, one it gave up on is not`() = runBlocking {
        for ((status, problem) in listOf("UNKNOWN" to Problem.BUSY, "OUTDATED" to Problem.BUSY, "ERROR" to Problem.BROKEN, "UNSUPPORTED" to Problem.BROKEN)) {
            server.json("GET /komga/api/v1/books/B1", book("B1", "1", status = status))
            assertProblem(problem) { source.pages(series.chapter("B1")) }
        }
    }

    @Test
    fun `an account without downloads never sees a page`() = runBlocking {
        for (roles in listOf(arrayOf("PAGE_STREAMING"), arrayOf("FILE_DOWNLOAD"), arrayOf("ADMIN"))) {
            server.json("GET /komga/api/v2/users/me", user(*roles))
            assertProblem(Problem.NOT_ALLOWED) { source.pages(series.chapter("B1")) }
            assertEquals(1, source.check().warnings.size)
        }
        assertFalse(server.paths.any { it.endsWith("/pages") })
    }

    @Test
    fun `the page of a chapter is the one of its book on the server, without the key`() {
        assertEquals(server.url().toString() + "komga/book/B1", source.pageOf(series.chapter("B1")))
        assertEquals(emptyList(), server.paths)
    }

    @Test
    fun `a working server has nothing to warn about`() = runBlocking {
        val check = source.check()
        assertEquals("Komga", check.serverName)
        assertTrue(check.warnings.isEmpty())
        val elsewhere = KomgaSource("home", "Komga", server.client(Credential.ApiKey(KEY), "/kavita/"))
        assertTrue("no Komga" in assertProblem(Problem.BROKEN) { elsewhere.check() }.message!!)
    }

    @Test
    fun `searches by relevance and leaves blank words alone`() = runBlocking {
        assertEquals("Tower", source.search(" tower ").items.single().title)
        val asked = server.requests.single()
        assertNull(asked.url.queryParameter("sort"))
        assertEquals("""{"fullTextSearch":"tower"}""", asked.body!!.utf8())
        assertTrue(source.search("  ").items.isEmpty())
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `signs in a title are not taken for search commands`() = runBlocking {
        source.search("Re:Zero [Is it?] a/b OR NOT")
        assertEquals("""{"fullTextSearch":"re\\:zero \\[is it\\?\\] a\\/b or not"}""", server.requests.single().body!!.utf8())
    }

    private fun books(vararg books: String) =
        server.json("POST /komga/api/v1/books/list", """{"content":[${books.joinToString()}],"last":true,"totalElements":${books.size}}""")

    private companion object {
        const val KEY = "komga-key-1234"

        fun user(vararg roles: String) = """{"id":"U","email":"reader@example.com","roles":[${roles.joinToString { "\"$it\"" }}]}"""

        fun seriesJson(id: String, title: String, deleted: Boolean = false) =
            """{"id":"$id","libraryId":"L","name":"folder","booksCount":2,"deleted":$deleted,"oneshot":false,
            "metadata":{"status":"ONGOING","title":"$title","titleSort":"$title","summary":"","readingDirection":"WEBTOON","language":"ko",
            "ageRating":null,"alternateTitles":[{"label":"Korean","title":"탑"}]},
            "booksMetadata":{"authors":[{"name":"A. Writer","role":"writer"},{"name":"A. Writer","role":"penciller"}],"summary":"From the first book"}}"""

        fun book(
            id: String, number: String, size: Long = 5_000_000, profile: String = "DIVINA", status: String = "READY",
            comment: String = "", deleted: Boolean = false,
        ) =
            """{"id":"$id","seriesId":"S1","name":"file $number","created":"2026-02-03T04:05:06Z","lastModified":"2026-02-03T04:05:06Z",
            "fileLastModified":"2026-01-01T00:00:00Z","sizeBytes":$size,"fileHash":"","deleted":$deleted,
            "media":{"status":"$status","mediaType":"application/zip","comment":"$comment","pagesCount":3,"mediaProfile":"$profile","epubDivinaCompatible":false},
            "metadata":{"title":"Chapter $number","number":"$number","numberSort":1.0,"releaseDate":"2026-01-02"}}"""

        const val PAGES = """[
            {"number":1,"fileName":"a.jpg","mediaType":"image/jpeg","width":800,"height":12000,"sizeBytes":1000,"size":"1000 B"},
            {"number":3,"fileName":"b.jpg","mediaType":"image/jpeg","width":null,"height":null,"sizeBytes":null,"size":""},
            {"number":2,"fileName":"b.jpg","mediaType":"image/jpeg","width":800,"height":9000,"sizeBytes":2000,"size":"2 KB"}]"""
    }
}
