package yomu.sources.shelf

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import yomu.source.ArchiveSource
import yomu.source.ChapterSource
import yomu.source.Layout
import yomu.source.Permission
import yomu.source.Problem
import yomu.source.SeriesKey
import yomu.sources.FakeServer
import yomu.sources.assertProblem
import yomu.sources.checkContract
import yomu.sources.search.OfficialPlace
import yomu.sources.search.TitleKind
import yomu.sources.search.TitleSearch

class ShelfTest {
    private val server = FakeServer()
    private val folder = Files.createTempDirectory("shelf").toFile()
    private val app = mutableMapOf(
        "list.json" to list(),
        "covers/aurora-1.webp" to "a cover",
        "series/aurora.json" to AURORA,
        "series/mines.json" to MINES,
        "inside.json" to """{"harbour/aurora": {"1": ["1.webp 7 1080x1920 ${"a".repeat(64)}", "2.webp"]}}""",
        "inside/harbour/aurora/1/1.webp" to "page 1!",
    )
    private var time = 0L

    @AfterTest
    fun close() {
        server.close()
        folder.deleteRecursively()
    }

    private val inside = Inside({ path -> app[path]?.byteInputStream() }, listOf(server.url("/one/"), server.url("/two/"))) { time }

    private fun shelf(live: List<ChapterSource> = emptyList(), folder: File? = this.folder) =
        Shelf(server.http, folder, live, inside, listOf(server.url("/one/"), server.url("/two/"))) { time }

    private fun Shelf.source(id: String) = sources.first { it.id == id }

    private val aurora = SeriesKey("harbour", "aurora")
    private val mines = SeriesKey("archive", "mines")

    @Test
    fun `every site keeps the promises a source makes`() = runBlocking {
        app["series/mines.json"] = MINES.replace("\"file\": \"Mines%20002.cbz 167032158 32\"", "\"pages\": [\"002.jpg\"]")
        val shelf = shelf()
        assertEquals(listOf("harbour", "archive"), shelf.sources.map { it.id })
        shelf.sources.forEach { checkContract(it) }
        assertEquals(emptyList(), server.paths.filter { "list.json" !in it }, "all of it is in the app, and only a newer list is asked for")
    }

    @Test
    fun `everything a screen shows is there without the internet`() {
        val item = shelf().items.value.first()
        assertEquals("Aurora Line", item.series.card.title)
        assertEquals("A night train that never arrives.", item.line)
        assertEquals("The long version.", item.series.description)
        assertEquals(listOf("Mystery", "Drama"), item.genres)
        assertEquals(listOf("Dark", "Quiet"), item.moods, "two of the four that the app knows")
        assertEquals(listOf("Mira Holt"), item.series.authors)
        assertEquals(Layout.VERTICAL, item.series.layout)
        assertEquals(false, item.series.finished)
        assertEquals(2, item.series.card.chapterCount)
        assertEquals(1500, item.chapterBytes)
        assertEquals(LocalDate.of(2026, 12, 20), item.changed)
        assertEquals(1, item.inside)
        val rights = item.series.rights
        assertEquals(Permission.OPEN_LICENSE, rights.permission)
        assertEquals("CC-BY-4.0", rights.license)
        assertEquals("Aurora Line by Mira Holt, CC BY 4.0", rights.credit)
        assertEquals("https://aurora.example/about", rights.statedAt)
    }

    @Test
    fun `a cover comes from the app and knows its shape and what must stay in sight`() {
        val cover = assertNotNull(shelf().items.value.first().cover)
        assertEquals("https://inside.yomu.invalid/covers/aurora-1.webp", cover.page.url)
        assertEquals(400 to 600, cover.page.width to cover.page.height)
        assertEquals(0.5f to 0.25f, cover.focusX to cover.focusY)
        assertEquals(cover.page, shelf().items.value.first().series.card.cover)
    }

    @Test
    fun `a comic knows its light, and by which rule it was made`() {
        val (aurora, mines) = shelf().items.value
        assertEquals(Light(243f, 0.121f, 81f, 0.4f, rule = 1), aurora.light, "nothing that no screen can show")
        assertNull(mines.light, "nobody has made its cover yet")
        app["list.json"] = list().replace("\"rule\": 1, ", "")
        assertEquals(listOf(null, null), shelf().items.value.map { it.light }, "half a light doesn't cost the comic")
    }

    @Test
    fun `a cover that is not in the app comes from where the list comes from`() {
        assertEquals(server.url("/one/covers/mines-1.webp").toString(), shelf().items.value[1].cover?.page?.url)
        app["list.json"] = list().replace("\"file\": \"covers/mines-1.webp\"", "\"url\": \"https://library.example/mines/001.jpg\"")
        assertEquals("https://library.example/mines/001.jpg", shelf().items.value[1].cover?.page?.url, "or from the comic's own site")
        app["list.json"] = list().replace("covers/mines-1.webp", "../../secret")
        assertNull(shelf().items.value[1].cover)
    }

    @Test
    fun `files in the app are fetched like any other, without a connection`() {
        val http = server.http.newBuilder().addInterceptor(inside).build()
        fun get(url: String) = http.newCall(Request.Builder().url(url).build()).execute().use { it.code to it.body.string() }
        assertEquals(200 to "a cover", get("https://inside.yomu.invalid/covers/aurora-1.webp"))
        assertEquals(404, get("https://inside.yomu.invalid/covers/no.webp").first)
        assertEquals(404, get("https://inside.yomu.invalid/covers%2F..%2Flist.json").first, "no way around")
        server.on("GET /else") { FakeServer.answer("from outside") }
        assertEquals(200 to "from outside", get(server.url("/else").toString()))
    }

    @Test
    fun `a cover comes from the second address where a network blocks the first`() {
        val http = server.http.newBuilder().addInterceptor(inside).build()
        fun get(path: String) = http.newCall(Request.Builder().url(server.url(path)).build()).execute().use { it.code to it.body.string() }
        server.on("GET /two/covers/mines-1.webp") { FakeServer.answer("from the second") }
        assertEquals(200 to "from the second", get("/one/covers/mines-1.webp"))
        assertEquals(200 to "from the second", get("/one/covers/mines-1.webp"))
        assertEquals(listOf("GET /one/covers/mines-1.webp", "GET /two/covers/mines-1.webp", "GET /two/covers/mines-1.webp"), server.paths, "the first is left alone for a while")
        server.on("GET /one/covers/new.webp") { FakeServer.answer("from the first") }
        assertEquals(200 to "from the first", get("/one/covers/new.webp"), "and still asked for what the second hasn't got")
        time += 11L * 60 * 1000
        get("/one/covers/mines-1.webp")
        assertEquals(listOf("GET /one/covers/mines-1.webp", "GET /two/covers/mines-1.webp"), server.paths.takeLast(2))
        assertEquals(404, get("/one/covers/none.webp").first)
        assertEquals(404, get("/one/list.json").first, "only pictures: the shelf itself knows where the lists are")
        assertFalse("GET /two/list.json" in server.paths)
    }

    @Test
    fun `an address that says nothing is not waited for by every cover`() {
        val http = server.http.newBuilder().readTimeout(700, TimeUnit.MILLISECONDS).addInterceptor(inside).build()
        val request = Request.Builder().url(server.url("/one/covers/mines-1.webp")).build()
        server.on("GET /one/covers/mines-1.webp") { FakeServer.answer("").newBuilder().headersDelay(20, TimeUnit.SECONDS).build() }
        server.on("GET /two/covers/mines-1.webp") { FakeServer.answer("from the second") }
        assertEquals("from the second", http.newCall(request).execute().use { it.body.string() })

        // Somebody scrolls past it before that.
        val patient = server.http.newBuilder().addInterceptor(Inside({ null }, listOf(server.url("/one/"), server.url("/two/"))) { time }).build()
        val call = patient.newCall(request)
        thread { Thread.sleep(2_000); call.cancel() }
        assertFailsWith<IOException> { call.execute() }
        val started = System.nanoTime()
        assertEquals("from the second", patient.newCall(request).execute().use { it.body.string() })
        assertTrue(System.nanoTime() - started < 5_000_000_000)
    }

    @Test
    fun `only an address that starts like a cover's goes to the second address`() {
        val http = server.http.newBuilder().addInterceptor(inside).build()
        server.on("GET /home") { FakeServer.answer("from home") }
        server.on("GET /two/covers/a%20b.webp") { FakeServer.answer(it.url.query.orEmpty()) }
        fun get(path: String) = http.newCall(Request.Builder().url(server.url(path)).header("Authorization", "secret").build()).execute().use { it.body.string() }
        assertEquals("from home", get("/home?of=${server.url("/one/covers/a.webp")}"))
        assertEquals(listOf("GET /home"), server.paths)
        assertEquals("v=2", get("/one/covers/a%20b.webp?v=2"))
        get("/one/covers/")
        assertEquals("GET /one/covers/", server.paths.last())
    }

    @Test
    fun `an old copy on the internet does not replace a longer list`() = runBlocking {
        val short = AURORA.replace("\"r1\"", "\"r0\"").substringBefore("{\"id\": \"2\"").trimEnd().removeSuffix(",") + "]}"
        app["list.json"] = list().replace("\"rev\": \"r1\"", "\"rev\": \"r9\"")
        app["series/aurora.json"] = AURORA
        server.json("GET /one/series/aurora.json", short)
        assertEquals(2, shelf().source("harbour").chapters(aurora)?.chapters?.size)
        assertTrue("GET /one/series/aurora.json" in server.paths, "it was asked for")
        assertFalse(File(folder, "series/aurora.json").exists())
        server.json("GET /one/series/aurora.json", short.replace("\"r0\"", "\"r9\""))
        assertEquals(1, shelf().source("harbour").chapters(aurora)?.chapters?.size, "the newest one counts, also when it is shorter")
    }

    @Test
    fun `without a connection the longer one of two old lists is shown`() = runBlocking {
        val short = AURORA.replace("\"r1\"", "\"r0\"").substringBefore("{\"id\": \"2\"").trimEnd().removeSuffix(",") + "]}"
        File(folder, "series").mkdirs()
        File(folder, "series/aurora.json").writeText(short)
        app["list.json"] = list().replace("\"rev\": \"r1\"", "\"rev\": \"r9\"")
        assertEquals(2, shelf().source("harbour").chapters(aurora)?.chapters?.size, "an update of the app brought the longer one")
        File(folder, "series/aurora.json").writeText(AURORA.replace("\"r1\"", "\"r2\""))
        app["series/aurora.json"] = short
        assertEquals(2, shelf().source("harbour").chapters(aurora)?.chapters?.size)
    }

    @Test
    fun `genres are counted, the most common one first`() = assertEquals(listOf("Drama", "Horror", "Mystery"), shelf().genres())

    @Test
    fun `chapters have numbers, dates, page counts and sizes`() = runBlocking {
        val chapters = assertNotNull(shelf().source("harbour").chapters(aurora)).chapters
        assertEquals(listOf("Departure", "The empty car"), chapters.map { it.title })
        assertEquals(listOf("1", "2"), chapters.map { it.number })
        assertEquals(Instant.parse("2026-12-01T00:00:00Z"), chapters[0].published)
        assertEquals(listOf(2, 1), chapters.map { it.pageCount })
        assertEquals(listOf(3000L, null), chapters.map { it.bytes }, "one size is not known")
    }

    @Test
    fun `a page that has been measured is still the same page`() = runBlocking {
        val before = assertNotNull(shelf().source("harbour").chapters(aurora))
        app["series/aurora.json"] = AURORA.replace("1/01.jpg 1000 900x9000", "1/01.jpg").replace("1/02.jpg 2000", "1/02.jpg 2100")
        assertNull(shelf().source("harbour").chapters(aurora, before.marker))
        app["series/aurora.json"] = AURORA.replace("0a1b2c3d", "ffffffff")
        val after = assertNotNull(shelf().source("harbour").chapters(aurora, before.marker))
        assertEquals(listOf(true, false), before.chapters.zip(after.chapters) { a, b -> a.revision == b.revision })
    }

    @Test
    fun `pages have full addresses and names that change when the file does`() = runBlocking {
        val pages = shelf().source("harbour").pages(aurora.chapter("2"))
        assertEquals(listOf("https://aurora.example/comics/2/01.jpg"), pages.map { it.url })
        assertEquals("2/01.jpg#0a1b2c3d", pages[0].name)
        assertEquals(900 to 12000, pages[0].width to pages[0].height)
        assertNull(pages[0].bytes, "a creator may put a typo right")
        assertNull(pages[0].sha256)
        assertEquals("Yomu", pages[0].headers["User-Agent"])
    }

    @Test
    fun `a page that nobody has looked at is looked for with its other endings, each of them once`() = runBlocking {
        app["series/aurora.json"] = """{"id": "aurora", "rev": "r1", "base": "${server.url("/c/")}", "endings": ["png"], "chapters": [
            {"id": "2", "title": "Rain", "pages": ["01.jpg", "02.jpg", "03.jpg", "04.jpg 1000 800x1200", "05.jpg"]},
            {"id": "3", "title": "Snow", "pages": ["06.jpg"]}]}"""
        server.on("HEAD /c/01.jpg") { FakeServer.answer("", "Content-Length" to "5000") }
        server.on("HEAD /c/02.png") { FakeServer.answer("") }
        server.on("HEAD /c/05.jpg") { FakeServer.answer("", code = 405) }
        server.on("HEAD /c/06.jpg") { FakeServer.answer("", code = 503) }
        val source = shelf().source("harbour")
        val pages = source.pages(aurora.chapter("2"))
        assertEquals(listOf("01.jpg", "02.png", "03.jpg", "04.jpg", "05.jpg"), pages.map { it.name }, "03 is nowhere, and 05 does not say")
        assertTrue(pages[1].url.endsWith("/c/02.png"))
        assertEquals(pages, source.pages(aurora.chapter("2")))
        assertEquals(listOf("01.jpg", "02.jpg", "02.png", "03.jpg", "03.png", "05.jpg").map { "HEAD /c/$it" }, server.paths.sorted(), "04 is known to be there")
        assertProblem(Problem.BUSY) { source.pages(aurora.chapter("3")) }
        Unit
    }

    @Test
    fun `files that nobody changes any more have to match exactly`() = runBlocking {
        val page = shelf().source("archive").pages(mines.chapter("one")).first()
        assertEquals(1200, page.bytes)
        assertEquals("b".repeat(64), page.sha256)
    }

    @Test
    fun `a chapter can be one file`() = runBlocking {
        val source = shelf().source("archive")
        val file = assertNotNull((source as ArchiveSource).archive(mines.chapter("two")))
        assertEquals("https://library.example/mines/Mines%20002.cbz", file.url)
        assertEquals(167_032_158, file.bytes)
        assertEquals(32, file.pageCount)
        assertNull(source.archive(mines.chapter("one")), "this one has pages")
        val chapter = assertNotNull(source.chapters(mines)).chapters[1]
        assertEquals(32 to 167_032_158L, chapter.pageCount to chapter.bytes)
    }

    @Test
    fun `a chapter in the app needs no connection`() = runBlocking {
        val source = shelf().source("harbour")
        assertTrue(source.isInside(aurora.chapter("1")))
        assertFalse(source.isInside(aurora.chapter("2")))
        val pages = source.pages(aurora.chapter("1"))
        assertEquals("https://inside.yomu.invalid/inside/harbour/aurora/1/1.webp", pages[0].url)
        assertEquals(7, pages[0].bytes)
        assertEquals(2, pages.size)
    }

    @Test
    fun `a comic without a full record of its permission is left out`() {
        for (missing in listOf("permission", "license", "credit", "statedAt")) {
            app["list.json"] = list().replaceFirst("\"$missing\"", "\"x\"")
            assertEquals(listOf("The Mines"), shelf().items.value.map { it.series.card.title }, missing)
        }
        app["list.json"] = list().replaceFirst("\"license\"", "\"unknown\"")
        assertEquals(1, shelf().items.value.size)
    }

    @Test
    fun `an odd entry costs only itself`() {
        app["list.json"] = list().replaceFirst("\"series\": [", """"series": [7, {"id": "../../etc", "title": "Out", "place": "harbour"}, {"title": "No id"}, """)
        assertEquals(2, shelf().items.value.size)
    }

    @Test
    fun `search finds a title, another name and the author`() = runBlocking {
        val source = shelf().source("harbour")
        for (words in listOf("aurora", "Aurora Line", "nordlicht", "mira holt")) assertEquals(listOf(aurora), source.search(words).items.map { it.key }, words)
        for (words in listOf("mines", "", "!", "aurora borealis")) assertEquals(emptyList(), source.search(words).items, words)
        assertEquals(1, TitleSearch(shelf().sources).search("aurora line").toList().last().found.size)
    }

    @Test
    fun `a newer list takes the place of the old one and is still there after a restart`() = runBlocking {
        server.json("GET /one/list.json", list(made = "2026-12-25", more = NEW))
        val shelf = shelf()
        assertTrue(shelf.refresh())
        assertEquals(listOf("Aurora Line", "The Mines", "Tide"), shelf.items.value.map { it.series.card.title })
        assertEquals(3, shelf().items.value.size, "from the phone")
    }

    @Test
    fun `a site that is new in the list comes with the next start of the app`() = runBlocking {
        val shelf = shelf()
        assertEquals(2, shelf.items.value.size)
        server.json("GET /one/list.json", list("2027-01-01T00:00:00Z").replace("\"archive\"", "\"attic\""))
        assertTrue(shelf.refresh())
        assertEquals(listOf("harbour"), shelf.items.value.map { it.key.source })
        assertEquals(listOf("harbour", "archive"), shelf.sources.map { it.id })
        assertEquals(listOf("harbour", "attic"), shelf().items.value.map { it.key.source })
        assertEquals(listOf("harbour", "attic"), shelf().sources.map { it.id })
    }

    @Test
    fun `an older list, a broken one and one for a later Yomu change nothing`() = runBlocking {
        for (answer in listOf(list(made = "2026-12-23"), list(), "{", "<html>Sign in to the Wi-Fi</html>", """{"format":1,"made":"2027"}""", list(made = "2027").replace("\"format\": 1", "\"format\": 2"))) {
            time += 24L * 3600 * 1000
            server.json("GET /one/list.json", answer)
            val shelf = shelf()
            assertFalse(shelf.refresh(), answer.take(40))
            assertEquals(2, shelf.items.value.size)
        }
        assertFalse(File(folder, "list.json").exists())
    }

    @Test
    fun `an update of the app can bring a newer list than the one that was fetched`() = runBlocking {
        server.json("GET /one/list.json", list(made = "2026-12-25", more = NEW))
        shelf().refresh()
        app["list.json"] = list(made = "2026-12-26")
        assertEquals(2, shelf().items.value.size)
    }

    @Test
    fun `the list is asked for twice a day at most, also after a restart and when there is none`() = runBlocking {
        val shelf = shelf()
        assertFalse(shelf.refresh())
        server.json("GET /one/list.json", list(made = "2026-12-25"))
        val before = server.requests.size
        assertFalse(shelf.refresh())
        assertFalse(shelf().refresh())
        assertEquals(before, server.requests.size)
        time += 13L * 3600 * 1000
        assertTrue(shelf().refresh())
        assertEquals(before + 1, server.requests.size)
        // Somebody corrects a clock that was years ahead.
        time -= 400L * 24 * 3600 * 1000
        shelf().refresh()
        assertEquals(before + 2, server.requests.size)
    }

    @Test
    fun `a look that reached nobody is repeated after a while, not each time the shelf is opened`() = runBlocking {
        var tries = 0
        val dead = OkHttpClient.Builder().addInterceptor { tries++; throw java.io.IOException("no line") }.build()
        val shelf = Shelf(dead, folder, now = { time })
        assertFalse(shelf.refresh())
        assertEquals(2, tries, "both addresses")
        assertFalse(shelf.refresh())
        assertEquals(2, tries)
        time += 16L * 60 * 1000
        shelf.refresh()
        assertEquals(4, tries)
    }

    @Test
    fun `a second address is there for networks that block the first`() = runBlocking {
        server.on("GET /one/list.json") { FakeServer.answer("no", code = 403) }
        server.json("GET /two/list.json", list(made = "2026-12-25", more = NEW))
        assertTrue(shelf().refresh())
    }

    @Test
    fun `new chapters are fetched once the list says that there are some`() = runBlocking {
        val shelf = shelf()
        val before = assertNotNull(shelf.source("harbour").chapters(aurora))
        server.json("GET /one/list.json", list(made = "2026-12-25").replace("\"rev\": \"r1\"", "\"rev\": \"r2\""))
        server.json("GET /one/series/aurora.json", AURORA.replace("\"r1\"", "\"r2\"").replace("\"chapters\": [", """"chapters": [{"id": "0", "title": "Before", "pages": ["0/01.jpg"]}, """))
        shelf.refresh()
        val after = assertNotNull(shelf.source("harbour").chapters(aurora, before.marker))
        assertEquals(listOf("0", "1", "2"), after.chapters.map { it.key.chapter })
        assertNull(shelf.source("harbour").chapters(aurora, after.marker))
        assertEquals(1, server.paths.count { "aurora" in it }, "asked for once")
        val again = shelf()
        assertEquals(3, again.source("harbour").chapters(aurora)?.chapters?.size)
        assertEquals(1, server.paths.count { "aurora" in it }, "and kept on the phone")
    }

    @Test
    fun `a look for new chapters looks for a newer list first, also if nobody opens the shelf`() = runBlocking {
        val source = shelf().source("harbour")
        server.json("GET /one/list.json", list(made = "2026-12-25").replace("\"rev\": \"r1\"", "\"rev\": \"r2\""))
        server.json("GET /one/series/aurora.json", AURORA.replace("\"r1\"", "\"r2\"").replace("\"chapters\": [", """"chapters": [{"id": "0", "title": "Before", "pages": ["0/01.jpg"]}, """))
        val before = assertNotNull(source.chapters(aurora))
        assertEquals(0, server.requests.size, "to show a comic nobody has to wait for that")
        val after = assertNotNull(source.chapters(aurora, before.marker))
        assertEquals(listOf("0", "1", "2"), after.chapters.map { it.key.chapter })
        val asked = server.requests.size
        assertNull(source.chapters(aurora, after.marker))
        assertEquals(asked, server.requests.size)
    }

    @Test
    fun `without a connection the chapters that were known are still there`() = runBlocking {
        val shelf = shelf()
        server.json("GET /one/list.json", list(made = "2026-12-25").replace("\"rev\": \"r1\"", "\"rev\": \"r2\""))
        shelf.refresh()
        assertEquals(2, shelf.source("harbour").chapters(aurora)?.chapters?.size)
        assertEquals(1, shelf.source("harbour").pages(aurora.chapter("2")).size)
    }

    @Test
    fun `a series that is only on the internet says so when there is none`() = runBlocking {
        app -= "series/aurora.json"
        assertProblem(Problem.GONE) { shelf().source("harbour").chapters(aurora) }
        Unit
    }

    @Test
    fun `what is not in the list any more is gone, and a page without a safe address stops the chapter`() = runBlocking {
        val source = shelf().source("harbour")
        assertProblem(Problem.GONE) { source.series(SeriesKey("harbour", "no")) }
        assertProblem(Problem.GONE) { source.chapters(SeriesKey("harbour", "no")) }
        assertProblem(Problem.GONE) { source.pages(aurora.chapter("9")) }
        app["series/aurora.json"] = AURORA.replace("2/01.jpg", "http://aurora.example/2/01.jpg")
        assertProblem(Problem.BROKEN) { shelf().source("harbour").pages(aurora.chapter("2")) }
        Unit
    }

    @Test
    fun `a series can belong to a source with chapters of its own`() = runBlocking {
        val harbour = shelf().source("harbour")
        app["list.json"] = list().replaceFirst("\"id\": \"aurora\",", "\"id\": \"aurora-line\", \"at\": \"aurora\",")
        val shelf = shelf(live = listOf(harbour))
        assertEquals(listOf("archive", "harbour"), shelf.sources.map { it.id })
        assertTrue(shelf.source("harbour") === harbour)
        assertEquals(aurora, shelf.items.value.first().key)
    }

    @Test
    fun `a site with comics of many makers is never named as the one who made them`() {
        app["list.json"] = list(more = """, {"id": "tide", "title": "Tide", "place": "site", "authors": ["The Site", "Ana"], "permission": "creator", "license": "Own words", "credit": "Tide © The Site", "statedAt": "https://tide.example/"}, {"id": "ebb", "title": "Ebb", "place": "site", "authors": ["The Site"], "permission": "creator", "license": "Own words", "credit": "Ebb © The Site", "statedAt": "https://tide.example/"}""")
        val site = object : ChapterSource by shelf().source("harbour") {
            override val id = "site"
            override val name = "The Site"
        }
        val items = shelf(live = listOf(site)).items.value.associateBy { it.id }
        assertEquals(listOf("Ana"), items.getValue("tide").series.authors)
        assertEquals(emptyList(), items.getValue("ebb").series.authors)
        assertEquals("Ebb © The Site", items.getValue("ebb").series.rights.credit, "it is still credited")
    }

    @Test
    fun `popular titles have a text and official links, and nothing else`() {
        val title = shelf().elsewhere.value.single()
        assertEquals("Omniscient Reader", title.title)
        assertEquals("The only reader of a novel wakes up inside it.", title.line)
        assertEquals(TitleKind.MANHWA, title.kind)
        assertEquals(listOf(OfficialPlace("WEBTOON", "https://www.webtoons.com/en/action/omniscient-reader/list?title_no=2154", "en")), title.places)
        assertNull(title.cover)
        assertEquals(emptyList(), runBlocking { shelf().sources.flatMap { it.search("omniscient reader").items } }, "no source has it")
    }

    @Test
    fun `a license that allows no changes says so, for pictures that would be cut`() {
        assertTrue(shelf().items.value.first().mayCrop)
        app["list.json"] = list().replace("CC-BY-4.0", "CC-BY-NC-ND-3.0").replaceFirst("\"line\"", "\"mature\": true, \"line\"")
        assertFalse(shelf().items.value.first().mayCrop)
        assertTrue(shelf().items.value.first().mature)
    }

    @Test
    fun `many can look at once`() = runBlocking {
        val shelf = shelf()
        val answers = List(20) { async(kotlinx.coroutines.Dispatchers.Default) { shelf.source(if (it % 2 == 0) "harbour" else "archive").chapters(if (it % 2 == 0) aurora else mines)?.chapters?.size } }.awaitAll()
        assertTrue(answers.all { it == 2 })
    }

    @Test
    fun `without any list there is nothing, and no fault`() = runBlocking {
        val shelf = Shelf(server.http, null, emptyList(), Inside { null as InputStream? }, emptyList())
        assertEquals(emptyList(), shelf.items.value)
        assertEquals(emptyList(), shelf.sources)
        assertFalse(shelf.refresh())
    }

    private fun list(made: String = "2026-12-24", more: String = "") = """
        {"format": 1, "made": "$made",
         "places": [{"id": "harbour", "name": "Harbour", "perSecond": 2, "atOnce": 2}, {"id": "archive", "name": "The Archive"}, {"name": "no id"}],
         "series": [
          {"id": "aurora", "title": "Aurora Line", "place": "harbour", "also": ["Nordlicht"], "authors": ["Mira Holt"],
           "line": "A night train that never arrives.", "about": "The long version.", "genres": ["Mystery", "Drama"], "moods": ["Dark", "Sad", "Quiet", "Funny"],
           "language": "en", "layout": "strip", "finished": false,
           "permission": "license", "license": "CC-BY-4.0", "licenseUrl": "https://creativecommons.org/licenses/by/4.0/",
           "credit": "Aurora Line by Mira Holt, CC BY 4.0", "statedAt": "https://aurora.example/about", "web": "https://aurora.example/",
           "cover": {"file": "covers/aurora-1.webp", "y": 0.25, "width": 400, "height": 600},
           "light": {"rule": 1, "page": 243, "pageStrength": 0.121, "lamp": 441, "lampStrength": 9},
           "chapters": 2, "bytes": 3000, "changed": "2026-12-20", "rev": "r1", "something": "new"},
          {"id": "mines", "title": "The Mines", "place": "archive", "genres": ["Horror", "Drama"], "permission": "public domain",
           "license": "Public domain in the US", "credit": "The Mines, 1947", "statedAt": "https://library.example/mines",
           "cover": {"file": "covers/mines-1.webp"}, "rev": "m1"}$more
         ],
         "elsewhere": [
          {"title": "Omniscient Reader", "also": ["전지적 독자 시점"], "kind": "manhwa", "genres": ["Action"], "line": "The only reader of a novel wakes up inside it.",
           "places": [{"url": "https://scans.example/orv"}, {"url": "https://www.webtoons.com/en/action/omniscient-reader/list?title_no=2154", "language": "en"}]},
          {"title": "Only copied", "places": [{"url": "https://scans.example/x"}]}, {"places": []}
         ]}
    """

    private companion object {
        const val NEW = """, {"id": "tide", "title": "Tide", "place": "archive", "permission": "creator", "license": "Own words", "credit": "Tide by Ana", "statedAt": "https://tide.example/"}"""
        const val AURORA = """
            {"id": "aurora", "rev": "r1", "base": "https://aurora.example/comics/", "chapters": [
             {"id": "1", "title": "Departure", "number": "1", "date": "2026-12-01", "pages": ["1/01.jpg 1000 900x9000", "1/02.jpg 2000 900x9000"]},
             {"id": "2", "title": "The empty car", "number": "2", "pages": ["2/01.jpg - 900x12000 0a1b2c3d"]}]}
        """
        val MINES = """
            {"id": "mines", "rev": "m1", "base": "https://library.example/mines/", "exact": true, "chapters": [
             {"id": "one", "title": "Issue 1", "pages": ["001.jpg 1200 800x1100 ${"b".repeat(64)}"]},
             {"id": "two", "title": "Issue 2", "file": "Mines%20002.cbz 167032158 32"}]}
        """
    }
}
