package yomu.sources.open

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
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

class ComixSourceTest {
    private val server = FakeServer()
    private val base = server.url().toString().trimEnd('/')
    private val key = SeriesKey("comix", "test")
    private val material = ByteArray(1088) { i -> (i * 37 + 13).toByte() }
    private val provider = object : SiteKeyProvider {
        override suspend fun comix(baseUrl: String, secureScript: String) = ComixSiteKeyMaterial("test", material)
        override suspend fun mangaFire(baseUrl: String, polyfillUrl: String): MangaFireSiteKeys? = null
    }
    private val source = ComixSource(server.http, server.url(), provider, limits = FakeServer.FAST, userAgent = "Yomu")

    @BeforeTest
    fun fill() {
        server.on("GET /") { FakeServer.answer("""<script type="module" src="/assets/build/x/dist/main-t0001-abc.js"></script>""") }
        server.on("GET /assets/build/x/dist/main-t0001-abc.js") { FakeServer.answer("""import("./secure-t0001-xyz.js")""") }
        server.on("GET /assets/build/x/dist/secure-t0001-xyz.js") { FakeServer.answer("secure module") }
        server.on("GET /api/v1/manga") { request ->
            FakeServer.answer(listing(if (request.url.queryParameter("keyword") != null) "Test Comic" else "Test Comic"))
        }
        server.on("GET /api/v1/manga/test") { FakeServer.answerBytes(encrypted(details()), "x-enc" to "3") }
        server.on("GET /api/v1/manga/test/chapters") { FakeServer.answerBytes(encrypted(chapters()), "x-enc" to "3") }
        for (id in listOf(12, 13, 14)) server.on("GET /api/v1/chapters/$id") {
            FakeServer.answerBytes(encrypted(pages()), "x-enc" to "3")
        }
    }

    @AfterTest
    fun close() = server.close()

    @Test
    fun `keeps every promise a source makes`() = runBlocking { checkContract(source) }

    @Test
    fun `signs and decrypts with the site key`() = runBlocking {
        val site = ComixSiteKey.of("test", material)
        val url = server.url("/api/v1/manga/test/chapters?page=1&limit=100&order%5Bnumber%5D=desc&v=0&w=0")
        assertEquals("test~ni6-bNkBjc-_gqlj", site.sign(url))
        assertEquals("""{"status":"ok","result":{"hello":"world"}}""", site.decrypt(encrypted("""{"status":"ok","result":{"hello":"world"}}""")))
    }

    @Test
    fun `reads the series details and credits`() = runBlocking {
        val series = source.series(key)
        assertEquals("Test Comic", series.card.title)
        assertEquals(listOf("Alt One", "Alt Two"), series.card.otherTitles)
        assertEquals(listOf("Some Author"), series.authors)
        assertEquals("Some Artist", series.artist)
        assertEquals("Comix", series.publisher)
        assertEquals("Completed", series.status)
        assertEquals(listOf("Action", "Drama", "Long Strip"), series.genres)
        assertEquals(true, series.finished)
        assertTrue(series.description!!.contains("A hero wakes"))
        assertEquals(Permission.CREATOR_SAYS_YES, series.rights.permission)
        assertEquals("Used with permission", series.rights.license)
        assertEquals("https://comix.li/", series.rights.licenseUrl)
        assertEquals("Test Comic © Comix", series.rights.credit)
        assertEquals("$base/title/test-comic", series.rights.statedAt)
        assertEquals("$base/images/covers/test.jpg", series.card.cover?.url)
    }

    @Test
    fun `puts chapters in reading order, keeps one upload per number and changes its marker`() = runBlocking {
        val list = assertNotNull(source.chapters(key))
        assertEquals(listOf("0", "1", "2"), list.chapters.map { it.number })
        assertEquals(listOf("Chapter 0", "Chapter 1", "Chapter 2"), list.chapters.map { it.title })
        assertEquals(listOf("14", "12", "13"), list.chapters.map { it.key.chapter })
        assertNotNull(list.marker)
        assertNull(source.chapters(key, list.marker))
        assertNotNull(source.chapters(key, "an old marker"))
        assertTrue(server.requests.any { it.url.encodedPath == "/api/v1/manga/test/chapters" && it.url.queryParameter("_")!!.startsWith("test~") })
    }

    @Test
    fun `pages keep the order and sizes the site gives`() = runBlocking {
        val pages = source.pages(key.chapter("12"))
        assertEquals(listOf("https://cdn.example/1.jpg", "https://cdn.example/2.jpg"), pages.map { it.url })
        assertEquals(listOf(800 to 1200, 801 to 1201), pages.map { it.width to it.height })
        assertTrue(pages.all { it.headers["User-Agent"] == "Yomu" })
    }

    @Test
    fun `a pasted link to a series or chapter opens that series`() = runBlocking {
        assertEquals(listOf("test"), source.search("$base/title/test-comic", null).items.map { it.key.series })
        assertEquals(listOf("test"), source.search("$base/title/test-comic/12-chapter-1", null).items.map { it.key.series })
    }

    @Test
    fun `search asks the site and returns its cards`() = runBlocking {
        val found = source.search("test", null).items
        assertEquals(listOf("test"), found.map { it.key.series })
        assertEquals("Test Comic", found.single().title)
        assertEquals("test", server.requests.last().url.queryParameter("keyword"))
        assertTrue(source.search("   ", null).items.isEmpty())
    }

    @Test
    fun `a retired key is read again once`() = runBlocking {
        var calls = 0
        var failedOnce = false
        val rotating = object : SiteKeyProvider {
            override suspend fun comix(baseUrl: String, secureScript: String): ComixSiteKeyMaterial {
                calls++
                return ComixSiteKeyMaterial("test", material)
            }
            override suspend fun mangaFire(baseUrl: String, polyfillUrl: String): MangaFireSiteKeys? = null
        }
        val rotatingSource = ComixSource(server.http, server.url(), rotating, limits = FakeServer.FAST, userAgent = "Yomu")
        server.on("GET /api/v1/manga/test") {
            if (!failedOnce) {
                failedOnce = true
                FakeServer.answer("""{"message":"Missing token.","code":"key_retired"}""", code = 403)
            } else {
                FakeServer.answerBytes(encrypted(details()), "x-enc" to "3")
            }
        }
        val series = rotatingSource.series(key)
        assertEquals("Test Comic", series.card.title)
        assertTrue(calls >= 2)
    }

    @Test
    fun `a site check falls back to the browser fetch`() = runBlocking {
        val browser = object : SiteKeyProvider {
            override suspend fun comix(baseUrl: String, secureScript: String) = ComixSiteKeyMaterial("test", material)
            override suspend fun mangaFire(baseUrl: String, polyfillUrl: String): MangaFireSiteKeys? = null
            override suspend fun comixFetch(baseUrl: String, url: String, headers: Map<String, String>) =
                WebAnswer(200, mapOf("x-enc" to "3"), encrypted(details()))
        }
        server.on("GET /api/v1/manga/test") { FakeServer.answer("""{"error":"captcha_required"}""", code = 403) }
        val source = ComixSource(server.http, server.url(), browser, limits = FakeServer.FAST, userAgent = "Yomu")
        assertEquals("Test Comic", source.series(key).card.title)
    }

    @Test
    fun `a locked or missing chapter says so`() = runBlocking {
        server.on("GET /api/v1/chapters/99") { FakeServer.answer("""{"message":"Forbidden"}""", code = 403) }
        assertProblem(Problem.NOT_ALLOWED) { source.pages(key.chapter("99")) }
        assertProblem(Problem.BROKEN) { source.pages(key.chapter("not-a-number")) }
    }

    private fun listing(title: String) = """{"status":"ok","result":{"items":[{"id":1,"hid":"test","title":"$title","altTitles":["Alt One","Alt Two"],"type":"manhwa","status":"finished","poster":{"medium":"/images/covers/test@280.jpg","large":"/images/covers/test.jpg"},"latestChapter":2}],"meta":{"page":1,"lastPage":1}}}"""

    private fun details() = """{"status":"ok","result":{"id":1,"hid":"test","title":"Test Comic","altTitles":["Alt One","Alt Two"],"synopsis":"A hero wakes in another world.","type":"manhwa","status":"finished","poster":{"medium":"/images/covers/test@280.jpg","large":"/images/covers/test.jpg"},"latestChapter":2,"authors":[{"id":1,"title":"Some Author"}],"artists":[{"id":2,"title":"Some Artist"}],"genres":[{"id":3,"title":"Action"}],"demographics":[{"id":4,"title":"Drama"}],"formats":[{"id":5,"title":"Long Strip"}],"publishers":[],"tags":[],"url":"/title/test-comic"}}"""

    private fun chapters() = """{"status":"ok","result":{"items":[{"id":11,"url":"/title/test-comic/11-chapter-1","number":1,"volume":0,"language":"en","isOfficial":false,"votes":2,"groupId":5,"group":{"id":5,"name":"Group A"}},{"id":12,"url":"/title/test-comic/12-chapter-1","number":1,"volume":0,"language":"en","isOfficial":true,"votes":0,"groupId":10702,"group":{"id":10702,"name":"Official"}},{"id":13,"url":"/title/test-comic/13-chapter-2","number":2,"volume":0,"language":"en","isOfficial":false,"votes":0,"groupId":5,"group":{"id":5,"name":"Group A"}},{"id":14,"url":"/title/test-comic/14-chapter-0","number":0,"volume":0,"language":"en","isOfficial":false,"votes":0,"groupId":5,"group":{"id":5,"name":"Group A"}}],"meta":{"page":1,"lastPage":1}}}"""

    private fun pages() = """{"status":"ok","result":{"pages":{"items":[{"url":"https://cdn.example/1.jpg","width":800,"height":1200},{"url":"https://cdn.example/2.jpg","width":801,"height":1201}]}}}"""

    private fun encrypted(json: String): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        deflater.setInput(json.encodeToByteArray())
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
        deflater.end()
        val deflated = out.toByteArray()
        val mask = material.copyOfRange(64, 64 + 1024)
        return ByteArray(2 + deflated.size) { i ->
            when {
                i < 2 -> 0
                else -> (deflated[i - 2].toInt() xor mask[(i - 2) % 1024].toInt()).toByte()
            }
        }
    }
}
