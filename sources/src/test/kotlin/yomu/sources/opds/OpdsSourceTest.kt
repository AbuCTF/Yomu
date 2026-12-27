package yomu.sources.opds

import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.SocketEffect
import yomu.source.Chapter
import yomu.source.Permission
import yomu.source.Problem
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.source.SourceException
import yomu.sources.net.Credential
import yomu.sources.search.TitleSearch

class OpdsSourceTest {
    private val server = FakeCatalog()
    private val key = "0f4c2d7e-91aa-4c0b"

    @AfterTest
    fun close() = server.close()

    private fun fails(problem: Problem, block: suspend () -> Unit): SourceException =
        assertFailsWith<SourceException> { runBlocking { block() } }.also { assertEquals(problem, it.problem, it.message) }

    private suspend fun OpdsSource.browseAll(): List<SeriesCard> = buildList {
        var cursor: String? = null
        do {
            val page = browse(cursor)
            addAll(page.items)
            cursor = page.next
        } while (cursor != null)
    }

    private suspend fun OpdsSource.chapters(series: String): List<Chapter> = chapters(SeriesKey("cat", series))!!.chapters

    /** Modelled on Komga: full addresses, every link called navigation, no covers on series. */
    private fun komga(series: Int = 2): OpdsSource {
        fun at(path: String) = server.url("/opds/v1.2/$path").toString()
        server.xml(
            "/opds/v1.2/catalog",
            feed(
                "Komga OPDS catalog",
                link("self", at("catalog")), link("start", at("catalog")),
                link("search", at("search"), "application/opensearchdescription+xml"),
                link("alternate", server.url("/opds/v2/catalog").toString(), "application/opds+json"),
                folder("Keep Reading", at("keep-reading"), "keepReading"),
                folder("All series", at("series"), "allSeries"),
                folder("Latest series", at("series/latest"), "latestSeries"),
                folder("All libraries", at("libraries"), "allLibraries"),
            ),
        )
        server.xml("/opds/v1.2/keep-reading", feed("Keep Reading", komgaBook("Solo 2: Two", "B2")))
        val all = (1..series).toList()
        all.chunked(20).forEachIndexed { page, some ->
            val more = if ((page + 1) * 20 < series) next(at("series?page=${page + 1}")) else ""
            server.xml(
                if (page == 0) "/opds/v1.2/series" else "/opds/v1.2/series?page=$page",
                feed("All series", more, *some.map { folder("Series $it", at("series/S$it"), "S$it") }.toTypedArray()),
            )
        }
        val latest = all.reversed().take(20).map { folder("Series $it", at("series/S$it"), "S$it") }.toTypedArray()
        server.xml("/opds/v1.2/series/latest", feed("Latest series", if (series > 20) next(at("series/latest?page=1")) else "", *latest))
        server.xml("/opds/v1.2/libraries", feed("All libraries", folder("Webtoons", at("libraries/L1"), "L1")))
        server.xml("/opds/v1.2/libraries/L1", feed("Webtoons", if (series > 20) next(at("libraries/L1?page=1")) else "", *latest))
        for (i in all) {
            server.xml("/opds/v1.2/series/S$i", feed("Series $i", komgaBook("One", "B1"), next(at("series/S$i?page=1"))))
            server.xml("/opds/v1.2/series/S$i?page=1", feed("Series $i", link("previous", at("series/S$i?page=0")), komgaBook("Two", "B2")))
        }
        server.xml(
            "/opds/v1.2/search",
            """<OpenSearchDescription xmlns="http://a9.com/-/spec/opensearch/1.1/"><ShortName>Search</ShortName>
<Url template="${at("series")}?search={searchTerms}" type="application/atom+xml;profile=opds-catalog;kind=acquisition"/></OpenSearchDescription>""",
        )
        server.xml("/opds/v1.2/series?search=solo%20%26%20co", feed("All series", folder("Series 2", at("series/S2"), "S2")))
        return server.source("/opds/v1.2/catalog", Credential.Password("me", "hunter2"))
    }

    private fun komgaBook(title: String, id: String) = book(
        title, id,
        link("http://opds-spec.org/image/thumbnail", server.url("/opds/v1.2/books/$id/thumbnail/small").toString(), "image/jpeg"),
        file(server.url("/opds/v1.2/books/$id/file/$title.cbz").toString()),
        stream(server.url("/opds/v1.2/books/$id/pages/").toString() + "{pageNumber}?convert=jpeg", 31),
        more = "<content>cbz - 123 MiB</content><author><name>A. Writer</name></author>",
    )

    /** Modelled on Kavita: the key in every path, short addresses, small numbers as ids. */
    private fun kavita(): OpdsSource {
        val at = "/api/opds/$key"
        fun cover(what: String) = link("http://opds-spec.org/image", "/api/image/$what&amp;apiKey=$key", "image/jpeg")
        fun chapter(id: Int, title: String) = book(
            title, "$id", cover("chapter-cover?chapterId=$id"),
            file("$at/series/7/volume/3/chapter/$id/download/$id.cbz", "application/x-cbz", "$FILE/open-access", "pse:count=\"12\""),
            stream("$at/image?libraryId=1&amp;seriesId=7&amp;volumeId=3&amp;chapterId=$id&amp;pageNumber={pageNumber}", 12),
        )
        server.xml(
            at,
            feed(
                "Kavita",
                link("self", "$at"), link("start", at), link("search", "$at/search", "application/opensearchdescription+xml"),
                folder("Libraries", "$at/libraries", "allLibraries"),
                folder("Collections", "$at/collections", "allCollections"),
            ),
        )
        server.xml("$at/libraries", feed("Libraries", folder("Manhwa", "$at/libraries/1", "1", cover("library-cover?libraryId=1"))))
        server.xml("$at/libraries/1", feed("Manhwa", folder("Tower", "$at/series/7", "7", cover("series-cover?seriesId=7"))))
        server.xml("$at/collections", feed("Collections"))
        server.xml(
            "$at/series/7",
            feed(
                "Tower - Storyline",
                cover("series-cover?seriesId=7"),
                chapter(102, "◔ Continue Reading from: Chapter 2").replace("◔ C", "C"),
                chapter(101, "⬤ Chapter 1"), chapter(102, "◔ Chapter 2"), chapter(103, "⭘ Chapter 3"),
            ),
        )
        return server.source(at)
    }

    @Test
    fun `finds the series of a Komga catalog once, and lists of recent books last`() = runBlocking {
        val cards = komga().browseAll()
        assertEquals(listOf("Series 1", "Series 2", "Keep Reading"), cards.map { it.title })
        assertEquals(listOf("../series/S1", "../series/S2", "../keep-reading"), cards.map { it.key.series })
        assertEquals(server.asked.distinct(), server.asked)
    }

    @Test
    fun `reads a long list page by page without opening every series`() = runBlocking {
        val source = komga(series = 65)
        val first = source.browse()
        assertTrue(first.items.size in 20..40)
        assertTrue(server.asked.size <= 6, "${server.asked}")
        server.forget()
        val all = source.browseAll()
        assertEquals((1..65).map { "Series $it" } + "Keep Reading", all.map { it.title })
        // Only the first series of the long list was opened, and the lists in another order were dropped after one page.
        assertEquals(1, server.asked.count { "/series/S" in it })
        assertFalse(server.asked.any { "latest?page" in it || "L1?page" in it })
    }

    @Test
    fun `chapters come from every page in the order of the feed`() = runBlocking {
        val source = komga()
        val chapters = source.chapters("../series/S1")
        assertEquals(listOf("B1" to "One", "B2" to "Two"), chapters.map { it.key.chapter to it.title })
        assertEquals(31, chapters[0].pageCount)
        assertNull(chapters[0].revision)
        val series = source.series(SeriesKey("cat", "../series/S1"))
        assertEquals("Series 1", series.card.title)
        assertEquals(Permission.OWN_SERVER, series.rights.permission)
        assertEquals(listOf("A. Writer"), series.authors)
        assertEquals(server.url("/opds/v1.2/books/B1/thumbnail/small").toString(), series.card.cover?.url)
    }

    @Test
    fun `says nothing changed when nothing did`() = runBlocking {
        val source = komga()
        val series = SeriesKey("cat", "../series/S1")
        val marker = assertNotNull(source.chapters(series)).marker
        assertNull(source.chapters(series, marker))
        server.xml("/opds/v1.2/series/S1?page=1", feed("Series 1", komgaBook("Two", "B2"), komgaBook("Three", "B3")))
        assertEquals(3, source.chapters(series, marker)?.chapters?.size)
    }

    @Test
    fun `hands out the file with the sign-in and never single pages`() = runBlocking {
        val source = komga()
        val chapter = source.chapters("../series/S1")[1].key
        val file = assertNotNull(source.archive(chapter))
        assertEquals(server.url("/opds/v1.2/books/B2/file/Two.cbz").toString(), file.url)
        assertEquals("Basic bWU6aHVudGVyMg==", file.headers["Authorization"])
        assertEquals(CBZ, file.mediaType)
        assertEquals(31, file.pageCount)
        assertNull(file.bytes)
        assertTrue("one file" in fails(Problem.BROKEN) { source.pages(chapter) }.message!!)
    }

    @Test
    fun `reads the feed once for a run of chapters, and again when one is asked for twice`() = runBlocking {
        val source = komga()
        val chapters = source.chapters("../series/S1")
        server.forget()
        chapters.forEach { source.archive(it.key) }
        assertEquals(0, server.asked.size)
        source.archive(chapters[0].key)
        assertEquals(2, server.asked.size)
    }

    @Test
    fun `a chapter that left the catalog is gone`() = runBlocking {
        val source = komga()
        fails(Problem.GONE) { source.archive(SeriesKey("cat", "../series/S1").chapter("B9")) }
        fails(Problem.GONE) { source.archive(SeriesKey("cat", "../series/S9").chapter("B1")) }
        // Unless the whole catalog is away, as while the server starts behind a proxy.
        server.answer("/opds/v1.2/catalog") { MockResponse(404) }
        fails(Problem.BUSY) { source.archive(SeriesKey("cat", "../series/S9").chapter("B1")) }
        assertTrue("no OPDS catalog" in fails(Problem.BROKEN) { source.check() }.message!!)
    }

    @Test
    fun `searches through the description`() = runBlocking {
        val source = komga()
        val found = source.search(" solo & co ")
        assertEquals(listOf("../series/S2"), found.items.map { it.key.series })
        assertNull(found.next)
        source.search("solo & co")
        assertEquals(1, server.asked.count { it == "/opds/v1.2/search" })
        assertEquals(0, source.search("  ").items.size)
    }

    @Test
    fun `finds the series of a Kavita catalog`() = runBlocking {
        val cards = kavita().browseAll()
        assertEquals(listOf("Tower"), cards.map { it.title })
        assertEquals("series/7", cards[0].key.series)
        assertEquals(3, cards[0].chapterCount)
        assertEquals(server.url("/api/image/series-cover?seriesId=7&apiKey=$key").toString(), cards[0].cover?.url)
    }

    @Test
    fun `leaves out the repeated chapter and the reading circles of Kavita`() = runBlocking {
        val source = kavita()
        val chapters = source.chapters("series/7")
        assertEquals(listOf("101" to "Chapter 1", "102" to "Chapter 2", "103" to "Chapter 3"), chapters.map { it.key.chapter to it.title })
        assertEquals("Tower", source.series(SeriesKey("cat", "series/7")).card.title)
        assertEquals(12, source.archive(chapters[2].key)?.pageCount)
    }

    @Test
    fun `the key is in no id, cursor, message or printed object`() = runBlocking {
        val source = kavita()
        server.xml("/api/opds/$key/search", """<OpenSearchDescription xmlns="http://a9.com/-/spec/opensearch/1.1/">
<Url type="application/atom+xml;profile=opds-catalog;kind=acquisition" rel="results" template="/api/opds/$key/series?query={searchTerms}"/></OpenSearchDescription>""")
        server.xml("/api/opds/$key/series?query=tower", feed("tower", next("/api/opds/$key/series?query=tower&amp;pageNumber=2"), folder("Tower", "/api/opds/$key/series/7", "7")))
        // The server's own ids hold the key here, so they cannot be used.
        server.xml(
            "/api/opds/$key/series/8",
            feed("Leaky", book("One", "http://kavita/api/opds/$key/1", file("/api/opds/$key/series/8/download/1.cbz")), book("Two", "x?apiKey=other", file("/api/opds/$key/series/8/download/2.cbz?apiKey=$key"))),
        )
        val found = source.search("tower")
        assertEquals("series?query=tower&pageNumber=2", found.next)
        val chapters = source.chapters("series/7") + source.chapters("series/8")
        assertEquals(listOf("series/8/download/1.cbz", "series/8/download/2.cbz"), chapters.takeLast(2).map { it.key.chapter })
        val archive = source.archive(chapters.last().key)
        assertTrue(key in archive!!.url)
        val page = source.browse()
        val series = source.series(SeriesKey("cat", "series/7"))
        val errors = listOf(
            fails(Problem.GONE) { source.chapters("series/404") },
            fails(Problem.BROKEN) { source.pages(chapters[0].key) },
            fails(Problem.BROKEN) { source.chapters("libraries") },
        )
        for (shown in listOf(source, found, chapters, archive, page, series, source.check()) + errors.flatMap { listOf(it, it.cause) }) {
            assertFalse(key in shown.toString(), shown.toString())
        }
    }

    @Test
    fun `only streaming means not allowed`() = runBlocking {
        server.xml("/opds", feed("Comics", book("One", "1", stream("/opds/1/{pageNumber}"))))
        val source = server.source("/opds")
        val chapter = source.chapters(".").single().key
        assertNull(source.archive(chapter))
        fails(Problem.NOT_ALLOWED) { source.pages(chapter) }
        Unit
    }

    @Test
    fun `names a kind of file it cannot open`() = runBlocking {
        server.xml("/opds", feed("Comics", book("One", "1", file("/1.cbr", "application/vnd.comicbook-rar"), stream("/opds/1/{pageNumber}"))))
        val source = server.source("/opds")
        val chapter = source.chapters(".").single().key
        assertNull(source.archive(chapter))
        assertTrue("CBR" in fails(Problem.BROKEN) { source.pages(chapter) }.message!!)
    }

    @Test
    fun `only takes comics that are free to keep`() = runBlocking {
        server.xml(
            "/opds",
            feed(
                "Shop",
                book("Buy", "1", file("/1.cbz", rel = "$FILE/buy")),
                book("Borrow", "2", file("/2.cbz", rel = "$FILE/borrow")),
                book("Subscribe", "3", file("/3.cbz", rel = "$FILE/subscribe")),
                book("Sample", "4", file("/4.cbz", rel = "$FILE/sample")),
                book("Locked", "5", file("/5.lcpl", "application/vnd.readium.lcp.license.v1.0+json")),
                book("Indirect", "6", file("/6", inside = """<opds:indirectAcquisition type="application/zip"/>""")),
                book("Priced", "7", file("/7.cbz", inside = """<opds:price currencycode="EUR">3.00</opds:price>""")),
                book("Novel", "8", file("/8.epub", "application/epub+zip")),
                book("Free", "9", file("/9.epub", "application/epub+zip"), file("/9.cbz", "Application/ZIP; charset=binary")),
                book("Open", "10", file("/10.cbz", "application/x-cbz", "$FILE/open-access")),
            ),
        )
        val source = server.source("/opds")
        assertEquals(listOf("Free", "Open"), source.chapters(".").map { it.title })
        assertEquals("/9.cbz", source.archive(SeriesKey("cat", ".").chapter("9"))?.url?.substringAfterLast(':')?.dropWhile { it != '/' })
    }

    @Test
    fun `follows no link to another server`() = runBlocking {
        FakeCatalog().use { other ->
            other.xml("/opds/a", feed("Elsewhere", book("One", "1", file("/1.cbz"))))
            val away = other.url("/opds/a").toString()
            server.xml(
                "/opds",
                feed(
                    "Mixed", next(away), link("search", "$away?q={searchTerms}", "application/atom+xml"),
                    folder("Elsewhere", away),
                    folder("Here", "/opds/here", "h", link("http://opds-spec.org/image", away, "image/jpeg")),
                ),
            )
            server.xml("/opds/here", feed("Here", book("Theirs", "1", file(away)), book("Ours", "2", file("/2.cbz"))))
            val source = server.source("/opds", Credential.ApiKey("s3cret"))
            val cards = source.browseAll()
            assertEquals(listOf("Here"), cards.map { it.title })
            assertNull(cards[0].cover)
            assertEquals(listOf("Ours"), source.chapters("here").map { it.title })
            fails(Problem.BROKEN) { source.search("x") }
            assertTrue(other.url("/").host in source.check().warnings.single())
            assertEquals(0, other.asked.size)
            assertTrue(server.requests.all { it.headers["X-API-Key"] == "s3cret" })
        }
    }

    @Test
    fun `a catalog that moves to another server is not read`() = runBlocking {
        FakeCatalog().use { other ->
            other.xml("/opds", feed("Elsewhere", book("One", "1", file("/1.cbz"))))
            server.answer("/opds") { MockResponse.Builder().code(302).setHeader("Location", other.url("/opds")).build() }
            fails(Problem.BROKEN) { server.source("/opds", Credential.ApiKey("s3cret")).browse() }
            assertTrue(other.requests.none { "X-API-Key" in it.headers.names() })
        }
    }

    @Test
    fun `folders that lead in circles are opened once`() = runBlocking {
        server.xml("/opds", feed("Root", folder("A", "/opds/a"), folder("Root again", "/opds")))
        server.xml("/opds/a", feed("A", folder("B", "/opds/a/b"), folder("Up", "/opds")))
        server.xml("/opds/a/b", feed("B", folder("A", "/opds/a"), folder("C", "/opds/a/b/c")))
        server.xml("/opds/a/b/c", feed("C", book("One", "1", file("/1.cbz")), folder("A", "/opds/a")))
        val source = server.source("/opds")
        assertEquals(listOf("C"), source.browseAll().map { it.title })
        assertEquals(4, server.asked.size)
    }

    @Test
    fun `stops at a depth and at a number of requests`() = runBlocking {
        for (i in 0..50) server.xml("/opds" + "/x".repeat(i), feed("Deep", folder("Deeper", "/opds" + "/x".repeat(i + 1))))
        assertEquals(emptyList(), server.source("/opds").browseAll())
        assertEquals(7, server.asked.size)
        server.forget()
        // Thirty folders in each of thirty folders, all empty.
        server.xml("/wide", feed("Wide", *Array(30) { folder("$it", "/wide/$it") }))
        for (i in 0 until 30) server.xml("/wide/$i", feed("$i", *Array(30) { folder("$i-$it", "/wide/$i/$it") }))
        val page = server.source("/wide").browse()
        assertEquals(0, page.items.size)
        assertNotNull(page.next)
        assertEquals(40, server.asked.size)
    }

    @Test
    fun `a next page that never ends is noticed`() = runBlocking {
        server.xml("/a", feed("Self", book("One", "1", file("/1.cbz")), next("/a")))
        server.xml("/b", feed("Two", book("One", "1", file("/1.cbz")), next("/b?p=2")))
        server.xml("/b?p=2", feed("Two", book("Two", "2", file("/2.cbz")), next("/b")))
        server.xml("/c", feed("Same", book("One", "1", file("/1.cbz")), next("/c?p=2")))
        for (i in 2..9) server.xml("/c?p=$i", feed("Same", book("One", "1", file("/1.cbz")), next("/c?p=${i + 1}")))
        assertEquals(1, server.source("/a").chapters(".").size)
        assertEquals(2, server.source("/b").chapters(".").size)
        server.forget()
        assertEquals(1, server.source("/c").chapters(".").size)
        assertEquals(2, server.asked.size)
    }

    @Test
    fun `a page without comics does not end the list`() = runBlocking {
        server.xml("/opds", feed("Mixed", book("One", "1", file("/1.cbz")), next("/opds?p=2")))
        server.xml("/opds?p=2", feed("Mixed", book("Novel", "2", file("/2.epub", "application/epub+zip")), next("/opds?p=3")))
        server.xml("/opds?p=3", feed("Mixed", book("Three", "3", file("/3.cbz"))))
        assertEquals(listOf("One", "Three"), server.source("/opds").chapters(".").map { it.title })
    }

    @Test
    fun `a very large feed is read, an absurd one is refused`() = runBlocking {
        server.xml("/big", feed("Big", *Array(5000) { book("Chapter $it", "$it", file("/$it.cbz")) }))
        assertEquals(5000, server.source("/big").chapters(".").size)
        server.xml("/absurd", feed("Absurd", "<x/>".repeat(250_000)))
        fails(Problem.BROKEN) { server.source("/absurd").chapters(".") }
        server.answer("/endless") { MockResponse.Builder().body("<feed>" + " ".repeat(17 * 1024 * 1024)).build() }
        fails(Problem.BROKEN) { server.source("/endless").chapters(".") }
        Unit
    }

    @Test
    fun `refuses document types`() {
        server.xml("/opds", """<?xml version="1.0"?><!DOCTYPE feed [<!ENTITY x SYSTEM "file:///etc/passwd">]><feed xmlns="http://www.w3.org/2005/Atom"><title>&x;</title></feed>""")
        fails(Problem.BROKEN) { server.source("/opds").browse() }
    }

    @Test
    fun `says what it found instead of a catalog`() {
        server.answer("/html") { MockResponse.Builder().body("<!DOCTYPE html><html><body>Sign in</body></html>").build() }
        server.answer("/v2") { MockResponse.Builder().body("""{"metadata":{"title":"Komga"}}""").build() }
        server.answer("/rss") { MockResponse.Builder().body("<rss><channel/></rss>").build() }
        server.answer("/locked") { MockResponse(401) }
        assertTrue("web page" in fails(Problem.BROKEN) { server.source("/html").check() }.message!!)
        assertTrue("OPDS 1.2" in fails(Problem.BROKEN) { server.source("/v2").check() }.message!!)
        fails(Problem.BROKEN) { server.source("/rss").check() }
        fails(Problem.SIGN_IN) { server.source("/locked").check() }
    }

    @Test
    fun `books without an id or with the same id are told apart by their address`() = runBlocking {
        server.xml(
            "/opds",
            feed(
                "Ids",
                book("A", null, file("/files/a.cbz")), book("B", "", file("/files/b.cbz")),
                book("C", "same", file("/files/c.cbz?v=1&amp;token=abc")), book("D", "same", file("/files/d.cbz")),
                book("E", "own", file("/files/e.cbz")), book("F", server.url("/opds/f").toString(), file("/files/f.cbz")),
            ),
        )
        val ids = server.source("/opds").chapters(".").map { it.key.chapter }
        assertEquals(listOf("../files/a.cbz", "../files/b.cbz", "../files/c.cbz?v=1", "../files/d.cbz", "own", "f"), ids)
    }

    @Test
    fun `reads links relative to the page they are on`() = runBlocking {
        server.xml("/opds/", feed("Root", """<entry><title type="html">Up &amp;amp; away</title><link type="application/atom+xml;profile=opds-catalog" href="shelf/7"/></entry>"""))
        server.xml("/opds/shelf/7", feed("Up", book("One", "1", file("../../files/1.cbz")), book("Two", "2", file("2.cbz"))))
        val source = server.source("/opds/")
        val series = source.browseAll().single()
        assertEquals("shelf/7", series.key.series)
        assertEquals(listOf("/files/1.cbz", "/opds/shelf/2.cbz"), source.chapters("shelf/7").map { server.url("/").resolve(source.archive(it.key)!!.url)!!.encodedPath })
    }

    @Test
    fun `reads what a feed says about a book`() = runBlocking {
        val more = "<published>2020-04-01T00:00:00+02:00</published><dcterms:language>ko</dcterms:language>"
        server.xml("/opds", feed("Facts", book("One", "1", file("/1.cbz", more = "length=\"52428800\""), more = more)))
        val source = server.source("/opds")
        val chapter = source.chapters(".").single()
        assertEquals(Instant.parse("2020-03-31T22:00:00Z"), chapter.published)
        assertEquals(52_428_800, chapter.bytes)
        assertEquals("52428800", chapter.revision)
        // Only a hint, so the download must not be held to it.
        assertNull(source.archive(chapter.key)?.bytes)
        assertEquals("ko", source.series(SeriesKey("cat", ".")).language)
    }

    @Test
    fun `a catalog without search says so instead of finding nothing`() = runBlocking {
        server.xml("/opds", feed("Plain", folder("Solo Leveling", "/opds/a")))
        val source = server.source("/opds")
        val why = fails(Problem.BROKEN) { source.search("tower") }
        assertTrue(why is NoSearch && "no search" in why.message!!)
        val end = TitleSearch(listOf(source)).search("solo leveling").last()
        assertEquals(listOf("cat"), end.failed.map { it.source })
    }

    @Test
    fun `searches again without signs when a title with signs finds nothing`() = runBlocking {
        server.xml("/opds", feed("Komga", link("search", "/opds/series?search={searchTerms}", "application/atom+xml")))
        listOf("Re%3AZero", "Re%20Zero%20%5BEx%5D", "Nobody").forEach { server.xml("/opds/series?search=$it", feed("none")) }
        server.xml("/opds/series?search=Re%20Zero", feed("found", folder("Re:Zero", "/opds/series/1", "1")))
        val source = server.source("/opds")
        assertEquals(listOf("Re:Zero"), source.search("Re:Zero").items.map { it.title })
        server.forget()
        assertEquals(0, source.search("Nobody").items.size)
        assertEquals(1, server.asked.size)
    }

    @Test
    fun `a chapter in a format Yomu cannot open is listed all the same`() = runBlocking {
        server.xml(
            "/opds",
            feed(
                "Tower",
                book("Tower 1", "1", file("/opds/download/1/cbz/", "application/x-cbz")),
                book("Tower 2", "2", file("/opds/download/2/cbr/", "application/x-cbr")),
                book("Tower 3", "3", file("/opds/download/3/cb7/", "application/x-7z-compressed")),
                book("Tower 4", "4", file("/opds/download/4/cbt/", "application/x-tar")),
                book("Novel", "5", file("/opds/download/5/epub/", "application/epub+zip")),
                book("For sale", "6", file("/opds/download/6/cbr/", "application/x-cbr", inside = "<price currencycode=\"EUR\">3</price>")),
            ),
        )
        val source = server.source("/opds")
        val chapters = source.chapters(".")
        assertEquals(listOf("Tower 1", "Tower 2", "Tower 3", "Tower 4"), chapters.map { it.title })
        for ((chapter, kind) in chapters.drop(1) zip listOf("CBR", "CB7", "CBT")) {
            assertNull(source.archive(chapter.key))
            assertTrue(kind in fails(Problem.BROKEN) { source.pages(chapter.key) }.message!!)
        }
    }

    @Test
    fun `takes the type Kavita gives a zip file`() = runBlocking {
        server.xml("/opds", feed("Tower", book("Chapter 1", "1", file("/d/1.zip", "application/x-zip-compressed", "$FILE/open-access"), stream("/image?p={pageNumber}"))))
        val source = server.source("/opds")
        assertNotNull(source.archive(source.chapters(".").single().key))
        Unit
    }

    @Test
    fun `takes a chapter that is a folder of pictures on Kavita, but no single picture`() = runBlocking {
        fun pictures(count: Int) = book("Chapter $count", "$count", file("/d/$count/001.jpg", "image/jpeg", "$FILE/open-access", "pse:count=\"$count\""), stream("/image?p={pageNumber}"))
        server.xml("/opds", feed("Tower", pictures(20), pictures(1)))
        val source = server.source("/opds")
        val (many, one) = source.chapters(".")
        assertEquals(20 to null, source.archive(many.key)?.let { it.pageCount to it.mediaType })
        assertNull(source.archive(one.key))
    }

    @Test
    fun `an empty answer does not make a chapter gone`() = runBlocking {
        server.xml("/opds", feed("Calibre-Web", book("One", "1", file("/1.cbz"))))
        val source = server.source("/opds")
        val key = source.chapters(".").single().key
        assertNotNull(source.archive(key))
        server.xml("/opds", feed("Calibre-Web"))
        fails(Problem.BROKEN) { source.archive(key) }
        Unit
    }

    @Test
    fun `a renamed series shows its new name, and Korean is ko`() = runBlocking {
        server.xml("/opds", feed("Komga", folder("Old", "/opds/series/1")))
        fun named(name: String) = server.xml("/opds/series/1", feed(name, book("One", "1", file("/1.cbz"), more = "<dcterms:language>kor</dcterms:language>")))
        named("Old")
        val source = server.source("/opds")
        source.browseAll()
        named("New")
        assertEquals("New" to "ko", source.series(SeriesKey("cat", "series/1")).let { it.card.title to it.language })
    }

    @Test
    fun `an author in the address is no secret, a sign-in is`() = runBlocking {
        server.xml("/opds", feed("Authors", folder("Asano", "/opds/books?author=Asano&amp;auth=s3cret"), folder("Urasawa", "/opds/books?author=Urasawa&amp;authToken=s3cret")))
        server.xml("/opds/books?author=Asano&auth=s3cret", feed("Asano", book("Solanin", "1", file("/1.cbz"))))
        server.xml("/opds/books?author=Urasawa&authToken=s3cret", feed("Urasawa", book("Monster", "2", file("/2.cbz"))))
        val cards = server.source("/opds").browseAll()
        assertEquals(listOf("Asano" to "books?author=Asano", "Urasawa" to "books?author=Urasawa"), cards.map { it.title to it.key.series })
    }

    @Test
    fun `a list whose next page has only a token goes on`() = runBlocking {
        server.xml("/opds", feed("Shelf", book("One", "1", file("/1.cbz")), next("/opds?pageToken=b")))
        server.xml("/opds?pageToken=b", feed("Shelf", book("Two", "2", file("/2.cbz"))))
        assertEquals(listOf("One", "Two"), server.source("/opds").chapters(".").map { it.title })
    }

    @Test
    fun `browsing gets further with every try on a line that drops`() = runBlocking {
        var asked = 0
        fun put(target: String, body: String) = server.answer(target) {
            val cut = ++asked % 10 == 0
            MockResponse.Builder().body(if (cut) "x".repeat(100_000) else body).apply { if (cut) onResponseBody(SocketEffect.CloseSocket()) }.build()
        }
        put("/opds", feed("Root", *Array(25) { folder("S$it", "/opds/$it") }))
        for (i in 0 until 25) put("/opds/$i", feed("S$i", book("One", "$i", file("/$i.cbz"))))
        val source = server.source("/opds")
        val tries = generateSequence { runCatching { runBlocking { source.browse().items.size } } }.take(5).toList()
        assertTrue(tries.any { (it.getOrNull() ?: 0) > 0 }, "$tries")
    }

    @Test
    fun `a failed refresh does not spoil the list on the screen`() = runBlocking {
        var up = true
        fun put(target: String, body: String) = server.answer(target) { if (up) MockResponse.Builder().body(body).build() else MockResponse(503) }
        put("/opds", feed("Root", next("/opds?p=2"), *Array(25) { folder("S$it", "/opds/$it") }))
        put("/opds?p=2", feed("Root", *Array(25) { folder("T$it", "/opds/t$it") }))
        put("/opds/0", feed("S0", book("One", "1", file("/1.cbz"))))
        val source = server.source("/opds")
        val first = source.browse()
        up = false
        repeat(3) { fails(Problem.BUSY) { source.browse() } }
        up = true
        assertEquals(25, source.browse(first.next).items.size)
    }

    @Test
    fun `shows the series of calibre-web first, under their own names`() = runBlocking {
        fun comic(n: Int) = book("Tower $n", "urn:uuid:$n", file("/opds/download/$n/cbz/", "application/x-cbz"))
        // Every feed carries the name of the installation.
        fun put(target: String, vararg parts: String) = server.xml(target, feed("Calibre-Web", *parts))
        put("/opds", folder("Alphabetical Books", "/opds/books"), folder("Recently added Books", "/opds/new"), folder("Authors", "/opds/author"), folder("Series", "/opds/series"))
        put("/opds/books", folder("All", "/opds/books/letter/00"), folder("T", "/opds/books/letter/T"))
        listOf("/opds/books/letter/00", "/opds/books/letter/T", "/opds/new", "/opds/author/1").forEach { put(it, comic(2), comic(1)) }
        put("/opds/author", folder("SIU", "/opds/author/1"))
        put("/opds/series", folder("All", "/opds/series/letter/00"))
        put("/opds/series/letter/00", folder("Tower", "/opds/series/1"))
        put("/opds/series/1", comic(1), comic(2))
        val source = server.source("/opds")
        val first = source.browseAll().first()
        assertEquals("Tower", first.title)
        assertEquals("Tower", source.series(first.key).card.title)
    }

    @Test
    fun `finds a series that comes after a page of known ones`() = runBlocking {
        val names = (1..25).map { "S$it" }
        names.forEach { server.xml("/opds/series/$it", feed(it, book("One", "$it-1", file("/$it.cbz")))) }
        fun items(some: List<String>) = some.map { folder(it, "/opds/series/$it", it) }.toTypedArray()
        val total = "<opensearch:totalResults>25</opensearch:totalResults>"
        server.xml("/opds", feed("Kavita", folder("On Deck", "/opds/on-deck"), folder("Libraries", "/opds/libraries")))
        server.xml("/opds/on-deck", feed("On Deck", *items(names.take(20).reversed())))
        server.xml("/opds/libraries", feed("Libraries", folder("Manga", "/opds/libraries/1")))
        server.xml("/opds/libraries/1", feed("Manga", total, next("/opds/libraries/1?pageNumber=2"), *items(names.take(20))))
        server.xml("/opds/libraries/1?pageNumber=2", feed("Manga", total, *items(names.drop(20))))
        assertEquals(names.toSet(), server.source("/opds").browseAll().map { it.title }.toSet())
    }

    @Test
    fun `finds it too when another library was longer`() = runBlocking {
        val names = (1..85).map { "S$it" }
        names.forEach { server.xml("/opds/series/$it", feed(it, book("One", "$it-1", file("/$it.cbz")))) }
        fun list(at: String, some: List<String>) = some.chunked(20).forEachIndexed { i, part ->
            val more = if ((i + 1) * 20 < some.size) next("$at?pageNumber=${i + 2}") else ""
            val total = "<opensearch:totalResults>${some.size}</opensearch:totalResults>"
            server.xml(if (i == 0) at else "$at?pageNumber=${i + 1}", feed("List", total, more, *part.map { folder(it, "/opds/series/$it", it) }.toTypedArray()))
        }
        server.xml("/opds", feed("Kavita", folder("On Deck", "/opds/on-deck"), folder("Libraries", "/opds/libraries")))
        server.xml("/opds/libraries", feed("Libraries", folder("A", "/opds/libraries/1"), folder("B", "/opds/libraries/2")))
        list("/opds/on-deck", names.take(20).reversed())
        list("/opds/libraries/1", names.drop(25))
        list("/opds/libraries/2", names.take(25))
        assertEquals(names.toSet(), server.source("/opds").browseAll().map { it.title }.toSet())
    }

    @Test
    fun `a broken page of a long list is said once before the rest is given up`() = runBlocking {
        server.xml("/opds", feed("Root", folder("All series", "/opds/all"), folder("Other", "/opds/other")))
        server.xml("/opds/all", feed("All", next("/opds/all?page=1"), *Array(25) { folder("S$it", "/opds/s/$it") }))
        server.xml("/opds/s/0", feed("S0", book("One", "1", file("/1.cbz"))))
        server.answer("/opds/all?page=1") { MockResponse(500) }
        server.xml("/opds/other", feed("Other", book("Two", "2", file("/2.cbz"))))
        val source = server.source("/opds")
        val first = source.browse()
        fails(Problem.BROKEN) { source.browse(first.next) }
        assertEquals(listOf("Other"), source.browse(first.next).items.map { it.title })
    }

    @Test
    fun `reads Kavita's list that writes a number behind each title last`() = runBlocking {
        server.xml("/opds", feed("Kavita", folder("Recently Updated", "/opds/recently-updated"), folder("Libraries", "/opds/libraries")))
        server.xml("/opds/recently-updated", feed("Recently Updated", folder("Tower (3)", "/opds/series/7", "7"), folder("River (1)", "/opds/series/8", "8")))
        server.xml("/opds/libraries", feed("Libraries", folder("Tower", "/opds/series/7", "7")))
        server.xml("/opds/series/7", feed("Tower - Storyline", book("One", "1", file("/1.cbz"))))
        server.xml("/opds/series/8", feed("River - Storyline", book("One", "2", file("/2.cbz"))))
        assertEquals(listOf("Tower", "River (1)"), server.source("/opds").browseAll().map { it.title })
    }

    @Test
    fun `a Kavita collection is no search result`() = runBlocking {
        server.xml("/opds", feed("Kavita", link("search", "/opds/series?query={searchTerms}", "application/atom+xml")))
        server.xml("/opds/series?query=tower", feed("tower", folder("Tower", "/opds/collections/5", "5", link("http://opds-spec.org/image", "/api/image/collection-cover?collectionId=5", "image/jpeg")), folder("Tower", "/opds/series/7", "7")))
        assertEquals(listOf("series/7"), server.source("/opds").search("tower").items.map { it.key.series })
    }

    @Test
    fun `says why links are not followed when only the port differs`() = runBlocking {
        val here = server.url("/")
        server.xml("/opds", feed("Komga", folder("All series", "http://${here.host}:1/opds/v1.2/series")))
        val warning = server.source("/opds").check().warnings.first()
        assertTrue("links to ${here.host}:1." in warning && "to ${here.host}:${here.port}," in warning, warning)
    }

    @Test
    fun `search that answers with chapters gives one entry holding them, page by page`() = runBlocking {
        server.xml("/opds", feed("Books", """<link rel="search" type="application/atom+xml" href="/opds/search/{searchTerms}?p={startPage?}&amp;x={opds:author?}"/>"""))
        server.xml("/opds/search/a%2Fb%20c?p=1&x=", feed("Search", book("One", "1", file("/1.cbz")), next("/opds/search/a%2Fb%20c?p=2&amp;x=")))
        server.xml("/opds/search/a%2Fb%20c?p=2&x=", feed("Search", book("Two", "2", file("/2.cbz"))))
        val source = server.source("/opds")
        val found = source.search("a/b c")
        assertEquals("Results for \"a/b c\"", found.items.single().title)
        assertEquals(listOf("One", "Two"), source.chapters(found.items.single().key.series).map { it.title })
        assertEquals(0, source.search("a/b c", found.next).items.size)
    }

    @Test
    fun `one broken folder does not hide the rest, a lost connection loses nothing`() = runBlocking {
        server.xml("/opds", feed("Root", folder("Locked", "/opds/locked"), folder("Fine", "/opds/fine"), folder("Busy", "/opds/busy")))
        server.answer("/opds/locked") { MockResponse(403) }
        server.xml("/opds/fine", feed("Fine", book("One", "1", file("/1.cbz"))))
        server.answer("/opds/busy") { MockResponse.Builder().code(503).setHeader("Retry-After", "7").build() }
        val source = server.source("/opds")
        assertEquals(7000, fails(Problem.BUSY) { source.browse() }.retryAfterMs)
        server.xml("/opds/busy", feed("Busy", book("Two", "2", file("/2.cbz"))))
        assertEquals(listOf("Fine", "Busy"), source.browseAll().map { it.title })
    }

    @Test
    fun `the same cursor can be used again, an old one is refused`() = runBlocking {
        val source = komga(series = 65)
        val first = source.browse()
        val second = source.browse(first.next)
        assertEquals(second.items.map { it.key }, source.browse(first.next).items.map { it.key }.take(second.items.size))
        fails(Problem.BROKEN) { source.browse("77/3") }
        fails(Problem.BROKEN) { source.browse("nonsense") }
        Unit
    }

    @Test
    fun `a folder is not mistaken for a series without chapters`() = runBlocking {
        kavita().let { source -> fails(Problem.BROKEN) { source.chapters("libraries") } }
        Unit
    }
}
