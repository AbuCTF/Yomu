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

class AsuraScansSourceTest {
    private val server = FakeServer()
    private val base = server.url().toString().trimEnd('/')
    private val key = SeriesKey("asurascans", "test-comic-abc123")
    private val source = AsuraScansSource(server.http, server.url(), FakeServer.FAST)

    @BeforeTest
    fun fill() {
        server.on("GET /browse") { request ->
            FakeServer.answer(if (request.url.queryParameter("search") != null) browsePage() else browsePage())
        }
        server.on("GET /comics/test-comic-abc123") { FakeServer.answer(seriesPage()) }
        server.on("GET /comics/test-comic-abc123/chapter/0") { FakeServer.answer(chapterPage(0, listOf("https://cdn.asurascans.com/chapters/test/0/001.webp" to (800 to 1200)))) }
        server.on("GET /comics/test-comic-abc123/chapter/1") {
            FakeServer.answer(chapterPage(1, listOf("https://cdn.asurascans.com/chapters/test/1/002.webp" to (800 to 1500), "https://cdn.asurascans.com/chapters/test/1/001.webp" to (720 to 3459))))
        }
        server.on("GET /comics/test-comic-abc123/chapter/2") { FakeServer.answer(chapterPage(2, listOf("https://cdn.asurascans.com/chapters/test/2/001.webp" to (800 to 1200)))) }
        server.on("GET /comics/test-comic-abc123/chapter/9") { FakeServer.answer(chapterPage(9, listOf("https://cdn.asurascans.com/chapters/test/9/001.webp" to (800 to 1200)), locked = true)) }
        server.on("GET /comics/test-comic-abc123/chapter/10") { FakeServer.answer(chapterPage(10, listOf("https://cdn.asurascans.com/chapters/test/10/001.webp" to (800 to 1200)), premium = true)) }
    }

    @AfterTest
    fun close() = server.close()

    @Test
    fun `keeps every promise a source makes`() = runBlocking { checkContract(source) }

    @Test
    fun `reads the series details and credits`() = runBlocking {
        val series = source.series(key)
        assertEquals("Test Comic", series.card.title)
        assertEquals(listOf("Alt One", "Alt Two"), series.card.otherTitles)
        assertEquals(listOf("Author One", "Author Two"), series.authors)
        assertEquals("Artist One", series.artist)
        assertEquals("Asura Scans", series.publisher)
        assertEquals("Ongoing", series.status)
        assertEquals(listOf("Action", "Fantasy"), series.genres)
        assertEquals(false, series.finished)
        assertEquals(3, series.card.chapterCount)
        assertTrue(series.description!!.contains("A hero wakes in another world"))
        assertEquals(Permission.CREATOR_SAYS_YES, series.rights.permission)
        assertEquals("Used with permission", series.rights.license)
        assertEquals("https://asurascans.com/", series.rights.licenseUrl)
        assertEquals("Test Comic © Asura Scans", series.rights.credit)
        assertEquals("$base/comics/test-comic-abc123", series.rights.statedAt)
        assertEquals("https://cdn.example/cover.webp", series.card.cover?.url)
    }

    @Test
    fun `puts the chapters in reading order and changes its marker when there is a new one`() = runBlocking {
        val list = assertNotNull(source.chapters(key))
        assertEquals(listOf("0", "1", "2"), list.chapters.map { it.number })
        assertEquals(listOf("Chapter 0", "Chapter 1", "Chapter 2"), list.chapters.map { it.title })
        assertEquals(listOf(5, 12, 10), list.chapters.map { it.pageCount })
        assertTrue(list.chapters.all { it.published != null })
        assertNotNull(list.marker)
        assertNull(source.chapters(key, list.marker))
        assertNotNull(source.chapters(key, "an old marker"))
    }

    @Test
    fun `the page of a comic is loaded once for what it says about it and for its chapters`() = runBlocking {
        val (series, list) = source.whole(key)
        assertEquals(listOf("GET /comics/test-comic-abc123"), server.paths)
        assertEquals(source.series(key), series)
        assertEquals(source.chapters(key), list)
    }

    @Test
    fun `pages keep the order of the chapter page, with their sizes`() = runBlocking {
        val pages = source.pages(key.chapter("1"))
        assertEquals(
            listOf(
                "https://cdn.asurascans.com/chapters/test/1/002.webp",
                "https://cdn.asurascans.com/chapters/test/1/001.webp",
            ),
            pages.map { it.url },
        )
        assertEquals(listOf("002.webp", "001.webp"), pages.map { it.name })
        assertEquals(listOf(800, 720), pages.map { it.width })
        assertEquals(listOf(1500, 3459), pages.map { it.height })
    }

    @Test
    fun `a locked or premium chapter is refused`() = runBlocking {
        assertProblem(Problem.NOT_ALLOWED) { source.pages(key.chapter("9")) }
        assertProblem(Problem.NOT_ALLOWED) { source.pages(key.chapter("10")) }
    }

    @Test
    fun `a pasted link to a series or a chapter opens that series`() = runBlocking {
        assertEquals(listOf("test-comic-abc123"), source.search("$base/comics/test-comic-abc123", null).items.map { it.key.series })
        assertEquals(listOf("test-comic-abc123"), source.search("$base/comics/test-comic-abc123/chapter/1", null).items.map { it.key.series })
    }

    @Test
    fun `search asks the site and returns its cards`() = runBlocking {
        val found = source.search("test", null).items
        assertEquals(listOf("test-comic-abc123"), found.map { it.key.series })
        assertEquals("Test Comic", found.single().title)
        assertEquals("test", server.requests.last().url.queryParameter("search"))
        assertTrue(source.search("   ", null).items.isEmpty())
    }

    @Test
    fun `a chapter without pages is broken`() = runBlocking {
        server.on("GET /comics/test-comic-abc123/chapter/1") { FakeServer.answer(island("""{"pages":[1,[]],"isLocked":[0,false],"isPremium":[0,false]}""")) }
        assertProblem(Problem.BROKEN) { source.pages(key.chapter("1")) }
    }

    private fun island(props: String): String {
        val escaped = props.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
        return """<astro-island uid="x" props="$escaped"></astro-island>"""
    }

    private fun seriesPage() = """
        <html><body>
        ${island("""{"title":[0,"Test Comic"],"alternativeTitles":[0,"Alt One • Alt Two"],"description":[0,"<p>A hero wakes in another world.</p>"],"coverUrl":[0,"https://cdn.example/cover.webp"],"status":[0,"ongoing"],"type":[0,"manhwa"],"author":[0,"Author One/ Author Two"],"artist":[0,"Artist One"],"genres":[1,[[0,{"name":[0,"Action"]}],[0,{"name":[0,"Fantasy"]}]]],"chapterCount":[0,3]}""")}
        ${island("""{"chapters":[1,[[0,{"number":[0,2],"title":[0,"Two"],"page_count":[0,10],"published_at":[0,"2026-01-02T00:00:00Z"],"is_premium":[0,false]}],[0,{"number":[0,0],"title":[0,"Prologue"],"page_count":[0,5],"published_at":[0,"2026-01-01T00:00:00Z"],"is_premium":[0,false]}],[0,{"number":[0,1],"title":[0,"One"],"page_count":[0,12],"published_at":[0,"2026-01-01T12:00:00Z"],"is_premium":[0,false]}]]],"seriesSlug":[0,"test-comic-abc123"],"totalChapters":[0,3],"publicUrl":[0,"/comics/test-comic-abc123"]}""")}
        </body></html>
    """.trimIndent()

    private fun chapterPage(number: Int, images: List<Pair<String, Pair<Int, Int>>>, locked: Boolean = false, premium: Boolean = false): String {
        val list = images.joinToString(",") { (url, size) -> """[0,{"url":[0,"$url"],"width":[0,${size.first}],"height":[0,${size.second}]}]""" }
        return """
            <html><body>
            ${island("""{"seriesSlug":[0,"test-comic-abc123"],"seriesName":[0,"Test Comic"],"chapterNumber":[0,$number],"pages":[1,[$list]],"isLocked":[0,$locked],"isPremium":[0,$premium]}""")}
            </body></html>
        """.trimIndent()
    }

    private fun browsePage() = """
        <html><body>
        ${island("""{"initialSeries":[1,[[0,{"public_url":[0,"/comics/test-comic-abc123"],"title":[0,"Test Comic"],"cover":[0,"https://cdn.example/cover.webp"],"chapter_count":[0,3],"status":[0,"ongoing"],"type":[0,"manhwa"]}]]],"initialTotalPages":[0,1],"initialCurrentPage":[0,1],"totalCount":[0,1]}""")}
        </body></html>
    """.trimIndent()
}
