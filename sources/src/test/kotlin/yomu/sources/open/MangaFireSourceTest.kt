package yomu.sources.open

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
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

class MangaFireSourceTest {
    private val server = FakeServer()
    private val base = server.url().toString().trimEnd('/')
    private val key = SeriesKey("mangafire", "test")
    private val signKey = ByteArray(32) { i -> (i + 1).toByte() }
    private val dataKey = ByteArray(32) { i -> (i + 33).toByte() }
    private var providerCalls = 0
    private val provider = object : SiteKeyProvider {
        override suspend fun comix(baseUrl: String, secureScript: String): ComixSiteKeyMaterial? = null
        override suspend fun mangaFire(baseUrl: String, polyfillUrl: String): MangaFireSiteKeys {
            providerCalls++
            return MangaFireSiteKeys("tst", signKey, dataKey)
        }
    }
    private val source = MangaFireSource(server.http, server.url(), provider, limits = FakeServer.FAST, userAgent = "Yomu")

    @BeforeTest
    fun fill() {
        server.on("GET /") { FakeServer.answer("""<link rel="preload" href="https://cdn.example/polyfill-test.js">""") }
        server.on("GET /api/v2/titles") { FakeServer.answerBytes(encrypted(listing()), "x-enc" to "1") }
        server.on("GET /api/v2/titles/test") { FakeServer.answerBytes(encrypted(details()), "x-enc" to "1") }
        server.on("GET /api/v2/titles/test/chapters") { FakeServer.answerBytes(encrypted(chapters()), "x-enc" to "1") }
        for (id in listOf("c2", "c3")) server.on("GET /api/v2/chapters/$id") {
            FakeServer.answerBytes(encrypted(pages()), "x-enc" to "1")
        }
    }

    @AfterTest
    fun close() = server.close()

    @Test
    fun `keeps every promise a source makes`() = runBlocking { checkContract(source) }

    @Test
    fun `signs every API request and decrypts its answer`() = runBlocking {
        val found = source.browse()
        assertEquals(listOf("test"), found.items.map { it.key.series })
        assertEquals("Test Comic", found.items.single().title)
        val request = server.requests.first { it.url.encodedPath == "/api/v2/titles" }
        val vrf = assertNotNull(request.url.queryParameter("vrf"))
        assertTrue(vrf.startsWith("tst."))
        assertEquals(3, vrf.split('.').size)
        assertTrue(providerCalls >= 1)
        assertNull(found.next)
    }

    @Test
    fun `reads the series details and credits`() = runBlocking {
        val series = source.series(key)
        assertEquals("Test Comic", series.card.title)
        assertEquals(listOf("Alt One", "Alt Two"), series.card.otherTitles)
        assertEquals(listOf("Some Author"), series.authors)
        assertEquals("Some Artist", series.artist)
        assertEquals("MangaFire", series.publisher)
        assertEquals("Completed", series.status)
        assertEquals(listOf("Manhwa", "Action", "Drama", "Long Strip"), series.genres)
        assertEquals(true, series.finished)
        assertTrue(series.description!!.contains("A hero wakes"))
        assertEquals(Permission.CREATOR_SAYS_YES, series.rights.permission)
        assertEquals("Used with permission", series.rights.license)
        assertEquals("https://mangafire.to/", series.rights.licenseUrl)
        assertEquals("Test Comic © MangaFire", series.rights.credit)
        assertEquals("$base/title/test-comic", series.rights.statedAt)
        assertEquals("$base/images/poster/test.webp", series.card.cover?.url)
    }

    @Test
    fun `puts chapters in reading order, keeps official uploads and changes its marker`() = runBlocking {
        val list = assertNotNull(source.chapters(key))
        assertEquals(listOf("1", "2"), list.chapters.map { it.number })
        assertEquals(listOf("Chapter 1", "Chapter 2"), list.chapters.map { it.title })
        assertEquals(listOf("c2", "c3"), list.chapters.map { it.key.chapter })
        assertNotNull(list.marker)
        assertNull(source.chapters(key, list.marker))
        assertNotNull(source.chapters(key, "an old marker"))
    }

    @Test
    fun `pages keep the order and sizes the site gives`() = runBlocking {
        val pages = source.pages(key.chapter("c2"))
        assertEquals(listOf("https://cdn.example/1.jpg", "https://cdn.example/2.jpg"), pages.map { it.url })
        assertEquals(listOf(800 to 1200, 801 to 1201), pages.map { it.width to it.height })
        assertTrue(pages.all { it.headers["User-Agent"] == "Yomu" })
    }

    @Test
    fun `a pasted link to a series or chapter opens that series`() = runBlocking {
        assertEquals(listOf("test"), source.search("$base/title/test-comic", null).items.map { it.key.series })
        assertEquals(listOf("test"), source.search("$base/title/test-comic/chapter/c2", null).items.map { it.key.series })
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
        var failedOnce = false
        server.on("GET /api/v2/titles/test") {
            if (!failedOnce) {
                failedOnce = true
                FakeServer.answer("""{"message":"This page is out of date","code":"key_retired"}""", code = 403)
            } else {
                FakeServer.answerBytes(encrypted(details()), "x-enc" to "1")
            }
        }
        val series = source.series(key)
        assertEquals("Test Comic", series.card.title)
        assertTrue(providerCalls >= 2)
    }

    @Test
    fun `a locked or missing chapter says so`() = runBlocking {
        server.on("GET /api/v2/chapters/locked") { FakeServer.answer("""{"message":"Forbidden"}""", code = 403) }
        assertProblem(Problem.NOT_ALLOWED) { source.pages(key.chapter("locked")) }
        assertProblem(Problem.BROKEN) { source.pages(key.chapter("not valid")) }
    }

    private fun listing() = """{"data":[{"id":"test","slug":"test-comic","url":"/title/test-comic","title":"Test Comic","type":"manhwa","status":"finished","content_rating":"safe","poster":{"small":"/s.webp","medium":"/m.webp","large":"$base/images/poster/test.webp"},"latest_chapter":2}],"meta":{"page":1,"limit":30,"has_more":false,"total":1,"last_page":1}}"""

    private fun details() = """{"data":{"id":"test","slug":"test-comic","url":"/title/test-comic","title":"Test Comic","type":"manhwa","status":"finished","content_rating":"safe","poster":{"small":"/s.webp","medium":"/m.webp","large":"$base/images/poster/test.webp"},"latest_chapter":2,"alt_titles":["Alt One","Alt Two"],"synopsis_html":"<p>A hero wakes in another world.</p>","authors":[{"id":1,"name":"Some Author"}],"artists":[{"id":2,"name":"Some Artist"}],"genres":[{"id":3,"name":"Action"}],"themes":[],"demographics":[{"id":4,"name":"Drama"}],"formats":[{"id":5,"name":"Long Strip"}],"tags":[]}}"""

    private fun chapters() = """{"data":[{"id":"c1","number":1,"name":null,"volume":null,"language":"en","type":"unofficial","created_at":100,"updated_at":100},{"id":"c2","number":1,"name":null,"volume":null,"language":"en","type":"official","created_at":90,"updated_at":90},{"id":"c3","number":2,"name":null,"volume":null,"language":"en","type":"official","created_at":110,"updated_at":110}],"meta":{"page":1,"limit":200,"has_more":false,"total":3,"last_page":1}}"""

    private fun pages() = """{"data":{"pages":{"items":[{"url":"https://cdn.example/1.jpg","width":800,"height":1200},{"url":"https://cdn.example/2.jpg","width":801,"height":1201}]}}}"""

    private fun encrypted(json: String): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
        deflater.setInput(json.encodeToByteArray())
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
        deflater.end()
        val deflated = out.toByteArray()
        val iv = ByteArray(12) { i -> (i + 7).toByte() }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(dataKey, "AES"), GCMParameterSpec(128, iv))
        return iv + cipher.doFinal(deflated)
    }
}
