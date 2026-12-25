package yomu.sources.open

import java.io.IOException
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import yomu.source.Permission
import yomu.source.Problem
import yomu.source.SeriesKey
import yomu.source.SourceException
import yomu.sources.FakeServer
import yomu.sources.assertProblem
import yomu.sources.checkContract
import yomu.sources.shelf.Inside

class PepperCarrotSourceTest {
    private val server = FakeServer()
    private val english = SeriesKey("peppercarrot", "en")

    private fun source(vararg languages: String = arrayOf("en"), sharp: Boolean = false) =
        PepperCarrotSource(server.http, server.url(), languages.toList(), sharp, FakeServer.FAST)

    @BeforeTest
    fun fill() = server.json("GET /0_sources/episodes-v1.json", INDEX)

    @AfterTest
    fun close() = server.close()

    @Test
    fun `keeps every promise a source makes`() = runBlocking { checkContract(source("en", "fr")) }

    @Test
    fun `lists episodes in order with the page count a reader sees`() = runBlocking {
        val chapters = assertNotNull(source().chapters(english)).chapters
        assertEquals(listOf("1", "4"), chapters.map { it.number })
        assertEquals(listOf("Potion of Flight", "Stroke of genius"), chapters.map { it.title })
        assertEquals("ep01_Potion-of-Flight", chapters[0].key.chapter)
        assertEquals(listOf(5, 4), chapters.map { it.pageCount })
    }

    @Test
    fun `pages run from the title strip to the credits`() = runBlocking {
        val pages = source().pages(english.chapter("ep04_Stroke-of-genius"))
        val stem = "Pepper-and-Carrot_by-David-Revoy_E04"
        assertEquals(listOf("${stem}P00.jpg", "${stem}P01.jpg", "${stem}P05.gif", "${stem}P08.jpg"), pages.map { it.name })
        assertEquals(server.url("/0_sources/ep04_Stroke-of-genius/low-res/en_${stem}P05.gif").toString(), pages[2].url)
    }

    @Test
    fun `sharp pages come from the large folder and count as another edition`() = runBlocking {
        val pages = source(sharp = true).pages(english.chapter("ep01_Potion-of-Flight"))
        assertTrue(pages.all { "/hi-res/en_" in it.url })
        val small = source().chapters(english)?.chapters?.first()?.revision
        val large = source(sharp = true).chapters(english)?.chapters?.first()?.revision
        assertTrue(small != large)
    }

    @Test
    fun `an untranslated episode is not offered`() = runBlocking {
        val french = SeriesKey("peppercarrot", "fr")
        assertEquals(listOf("1"), source("fr").chapters(french)?.chapters?.map { it.number })
        assertProblem(Problem.GONE) { source("fr").pages(french.chapter("ep04_Stroke-of-genius")) }
        Unit
    }

    @Test
    fun `one entry per chosen language, none for a language without episodes`() = runBlocking {
        val cards = source("en", "fr", "xx").browse().items
        assertEquals(listOf("en" to 2, "fr" to 1), cards.map { it.key.series to it.chapterCount })
        assertTrue(cards[0].cover!!.url.endsWith("/ep04_Stroke-of-genius/low-res/en_Pepper-and-Carrot_by-David-Revoy_E04.jpg"))
    }

    @Test
    fun `gives credit as the license asks`() = runBlocking {
        val rights = source().series(english).rights
        assertEquals(Permission.OPEN_LICENSE, rights.permission)
        assertEquals("CC-BY-4.0", rights.license)
        assertTrue("David Revoy" in rights.credit!!)
    }

    @Test
    fun `falls back to the older index, in any phone language`() = runBlocking {
        server.on("GET /0_sources/episodes-v1.json") { FakeServer.answer("", code = 404) }
        server.json("GET /0_sources/episodes.json", """[{"name":"ep01_Potion-of-Flight","total_pages":4,"translated_languages":["en"]}]""")
        val phone = Locale.getDefault()
        val pages = try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
            source().pages(english.chapter("ep01_Potion-of-Flight"))
        } finally {
            Locale.setDefault(phone)
        }
        assertEquals((0..4).map { "Pepper-and-Carrot_by-David-Revoy_E01P0$it.jpg" }, pages.map { it.name })
    }

    @Test
    fun `a busy site is left alone`() = runBlocking {
        server.on("GET /0_sources/episodes-v1.json") { FakeServer.answer("", "Retry-After" to "60", code = 503) }
        assertEquals(60_000, assertProblem(Problem.BUSY) { source().browse() }.retryAfterMs)
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `a site that is away or says no is told apart from an episode that is gone`() = runBlocking {
        for ((code, problem) in listOf(404 to Problem.BUSY, 403 to Problem.NOT_ALLOWED)) {
            for (file in listOf("episodes-v1", "episodes")) server.on("GET /0_sources/$file.json") { FakeServer.answer("", code = code) }
            val thrown = assertProblem(problem) { source().pages(english.chapter("ep04_Stroke-of-genius")) }
            assertTrue("account" !in thrown.message!!)
        }
    }

    @Test
    fun `a passing fault does not switch to the older index, which has other pages`() = runBlocking {
        server.json("GET /0_sources/episodes.json", """[{"name":"ep04_Stroke-of-genius","total_pages":8,"translated_languages":["en"]}]""")
        for ((code, problem) in listOf(500 to Problem.BROKEN, 502 to Problem.BUSY)) {
            server.on("GET /0_sources/episodes-v1.json") { FakeServer.answer("", code = code) }
            assertProblem(problem) { source().pages(english.chapter("ep04_Stroke-of-genius")) }
        }
        server.json("GET /0_sources/episodes-v1.json", INDEX.take(INDEX.length / 2))
        assertProblem(Problem.BROKEN) { source().pages(english.chapter("ep04_Stroke-of-genius")) }
        Unit
    }

    @Test
    fun `an episode with a page we cannot name is refused, not shortened`() = runBlocking {
        val odd = listOf(
            INDEX.replace("Pepper-and-Carrot_by-David-Revoy_E01P02.jpg", "../../evil.jpg"),
            INDEX.replace("\"2\":", "\"2b\":"),
        )
        for (index in odd) {
            assertTrue(index != INDEX)
            server.json("GET /0_sources/episodes-v1.json", index)
            assertProblem(Problem.BROKEN) { source().pages(english.chapter("ep01_Potion-of-Flight")) }
            assertEquals(listOf(null, 4), source().chapters(english)?.chapters?.map { it.pageCount }, "the others still work")
        }
    }

    @Test
    fun `found by its own name and nothing else`() = runBlocking {
        for (words in listOf("Pepper", "pepper & carrot", "Pepper and Carrot", "PEPPERCARROT", "revoy")) {
            assertEquals(1, source().search(words).items.size, words)
        }
        val before = server.requests.size
        for (words in listOf("", " ", "tower", "carrot cake", "&")) assertTrue(source().search(words).items.isEmpty(), words)
        assertEquals(before, server.requests.size, "asked the site for nothing")
    }

    @Test
    fun `unchanged means null`() = runBlocking {
        val marker = assertNotNull(source().chapters(english)?.marker)
        assertNull(source().chapters(english, marker))
    }

    @Test
    fun `the first start needs no connection, and what came with the app is there at once`() = runBlocking {
        val app = mapOf(
            "inside.json" to """{"peppercarrot/en": {"ep01_Potion-of-Flight": ["1.jpg 7 992x1300 ${"a".repeat(64)}", "2.jpg 7 992x1300"]}}""",
            "inside/peppercarrot/episodes-v1.json" to INDEX,
        )
        val inside = Inside { path -> app[path]?.byteInputStream() }
        val first = english.chapter("ep01_Potion-of-Flight")
        val away = OkHttpClient.Builder().addInterceptor { throw IOException("no line") }.build()
        val source = PepperCarrotSource(away, server.url(), limits = FakeServer.FAST, inside = inside)

        val list = assertNotNull(source.chapters(english))
        assertEquals(listOf("1", "4"), list.chapters.map { it.number })
        assertEquals("Pepper&Carrot", source.series(english).card.title)
        assertEquals(listOf(true, false), list.chapters.map { source.isInside(it.key) })
        assertEquals(listOf("https://inside.yomu.invalid/inside/peppercarrot/en/ep01_Potion-of-Flight/1.jpg", "https://inside.yomu.invalid/inside/peppercarrot/en/ep01_Potion-of-Flight/2.jpg"), source.pages(first).map { it.url })
        assertFailsWith<IOException> { source.pages(english.chapter("ep04_Stroke-of-genius")) }
        assertFailsWith<IOException>("whoever has a list hears that nobody could look") { source.chapters(english, list.marker) }

        assertEquals(list.marker, source().chapters(english)?.marker, "the same list from the site is nothing new")
        assertFalse(PepperCarrotSource(away, server.url(), sharp = true, inside = inside).isInside(first), "the large files are not in the app")
    }

    @Test
    fun `without a connection the index from the last time is good enough to look at`() = runBlocking {
        val folder = Files.createTempDirectory("index").toFile()
        try {
            var online = true
            val http = server.http.newBuilder().addInterceptor { if (online) it.proceed(it.request()) else throw IOException("no line") }.build()
            fun source() = PepperCarrotSource(http, server.url(), limits = FakeServer.FAST, folder = folder)
            val list = source().chapters(english)
            online = false
            assertEquals(list, source().chapters(english))
            assertEquals(2, source().browse().items.single().chapterCount)
            online = true
            server.on("GET /0_sources/episodes-v1.json") { FakeServer.answer("", code = 503) }
            assertEquals(list, source().chapters(english), "a busy site is no reason for an empty screen")
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun `a site that takes its time holds up the first screen once, and an empty answer changes nothing`(): Unit = runBlocking {
        val folder = Files.createTempDirectory("index").toFile()
        try {
            var time = 0L
            fun source() = PepperCarrotSource(server.http, server.url(), limits = FakeServer.FAST, folder = folder, patience = 300) { time }
            val list = source().chapters(english)
            server.on("GET /0_sources/episodes-v1.json") { FakeServer.answer(INDEX).newBuilder().headersDelay(20, TimeUnit.SECONDS).build() }
            val source = source()
            val started = System.nanoTime()
            assertEquals(2, source.series(english).card.chapterCount)
            assertEquals(list, source.chapters(english))
            assertTrue(System.nanoTime() - started < 5_000_000_000, "nobody waits for twenty seconds")
            assertEquals(2, server.paths.size, "once for the list, and once in vain")
            server.json("GET /0_sources/episodes-v1.json", "[]")
            assertEquals(list, source.chapters(english), "still quiet")
            time += 61_000
            assertEquals(list, source.chapters(english))
            assertEquals(3, server.paths.size)
            assertEquals(list, source().chapters(english), "the good index is still there")
            server.on("GET /0_sources/episodes-v1.json") { FakeServer.answer("", code = 503) }
            assertEquals(list, source().chapters(english))
            assertFailsWith<SourceException>("somebody who has the list wants to know what is new") { source().chapters(english, marker = "") }
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun `whoever opens it waits for the site once, and not for its name and then for its chapters`(): Unit = runBlocking {
        val folder = Files.createTempDirectory("index").toFile()
        try {
            fun source() = PepperCarrotSource(server.http, server.url(), limits = FakeServer.FAST, folder = folder)
            source().chapters(english)
            val source = source()
            assertEquals(2, source.series(english).card.chapterCount)
            assertEquals(2, source.chapters(english)?.chapters?.size)
            assertEquals(2, server.paths.size, "once for the list, and once to look for more")
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun `asks the real site one thing a second`() {
        val real = PepperCarrotSource(server.http)
        assertEquals(1.0, real.limits.requestsPerSecond)
        assertEquals(1, real.limits.atOnce)
    }

    private companion object {
        fun files(episode: Int, pages: String) = "Pepper-and-Carrot_by-David-Revoy_E%02d".format(episode).let { stem ->
            pages.split(' ').joinToString(prefix = "{", postfix = "}") { page ->
                val (key, file) = page.split('=')
                "\"$key\":\"$stem$file\""
            }
        }

        val INDEX = """[
            {"name":"ep04_Stroke-of-genius","pages":${files(4, "1=P01.jpg 5=P05.gif cover=.jpg credits=P08.jpg title=P00.jpg")},"total_pages":8,"translated_languages":["en","de"]},
            {"name":"ep01_Potion-of-Flight","pages":${files(1, "2=P02.jpg 1=P01.jpg 3=P03.jpg cover=.jpg credits=P04.jpg title=P00.jpg")},"total_pages":4,"translated_languages":["en","fr"]},
            {"name":"new-ep_unfinished","pages":{},"total_pages":0,"translated_languages":["en"]}]"""
    }
}
