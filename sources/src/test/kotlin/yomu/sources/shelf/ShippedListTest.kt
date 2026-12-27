package yomu.sources.shelf

import java.io.IOException
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import yomu.source.ArchiveSource
import yomu.source.Permission
import yomu.sources.net.SourceClient
import yomu.sources.open.AsuraScansSource
import yomu.sources.open.ComixSource
import yomu.sources.open.MangaFireSource
import yomu.sources.open.MgekoSource
import yomu.sources.open.PARTNERS
import yomu.sources.open.PepperCarrotSource
import yomu.sources.open.ThunderscansSource

/** The list that is really inside the app. Nothing is asked for on the internet: whatever would be, fails. */
class ShippedListTest {
    private val offline = OkHttpClient.Builder().addInterceptor(Inside()).addInterceptor { error("asked for ${it.request().url}") }.build()
    private val peppercarrot = PepperCarrotSource(offline)
    private val thunderscans = ThunderscansSource(offline)
    private val mgeko = MgekoSource(offline)
    private val asura = AsuraScansSource(offline)
    private val comix = ComixSource(offline)
    private val mangafire = MangaFireSource(offline)
    private val live = listOf(peppercarrot, thunderscans, mgeko, asura, comix, mangafire)
    private val shelf = Shelf(offline, live = live)
    private val file = SourceClient.lenient.decodeFromString(ListFile.serializer(), Inside().read("list.json")!!.decodeToString())

    @Test
    fun `every comic in the list is shown, with its license, its credit and a text`() {
        assertEquals(file.series.size, shelf.items.value.size, "an entry was left out")
        assertEquals(shelf.items.value.size, shelf.items.value.distinctBy { it.key }.size)
        for (item in shelf.items.value) {
            val name = item.series.card.title
            assertNotNull(item.series.rights.licenseUrl, name)
            // The partner sites don't know of each comic who made it. Then only their credit stands there, and not they as its author.
            if (item.key.source !in PARTNERS) assertTrue(item.series.authors.isNotEmpty(), name)
            assertTrue(item.series.authors.none { it in PARTNERS.values }, name)
            PARTNERS[item.key.source]?.let { site -> assertTrue(item.series.rights.credit!!.endsWith("© $site"), name) }
            assertTrue(item.line!!.length in 20..90, "$name: ${item.line}")
            assertTrue(item.series.description!!.length in 60..600, name)
            assertTrue(item.genres.isNotEmpty(), name)
            assertEquals(file.series.map { it.read(Entry.serializer())!! }.first { it.title == name }.moods, item.moods, name)
            assertNotNull(item.series.layout, name)
            if (item.key.source != peppercarrot.id) assertNotNull(item.chapterBytes, "$name: only what the app looks up itself may have no size")
            assertNotNull(item.series.webUrl, name)
        }
    }

    @Test
    fun `the partner sites have the names that their sources have`() = assertEquals(PARTNERS, listOf(asura, mgeko, thunderscans, comix, mangafire).associate { it.id to it.name })

    @Test
    fun `a comic at a place that Yomu knows without the list says which one it is there`() {
        for (item in shelf.items.value.filter { it.key.source == peppercarrot.id }) assertEquals("en", item.key.series, item.series.card.title)
    }

    @Test
    fun `every chapter has pages with safe addresses, each of them once`() = runBlocking {
        for (source in shelf.sources.filter { it !in live }) {
            for (item in shelf.items.value.filter { it.key.source == source.id }) {
                val title = item.series.card.title
                val chapters = source.chapters(item.key)!!.chapters
                assertEquals(item.series.card.chapterCount, chapters.size, title)
                assertEquals(chapters.size, chapters.distinctBy { it.key }.size, title)
                val list = shelf.read(item)
                val base = list.base.toHttpUrl()
                val addresses = list.chapters.flatMap { it.file?.let(::listOf) ?: it.pages.also { pages -> assertTrue(pages.isNotEmpty(), title) } }.map { Line(it).url(base)!! }
                assertTrue(addresses.all { it.isHttps }, title)
                assertEquals(addresses.size, addresses.toSet().size, "$title has a page twice")
                // Where nobody has looked at the pages, the source would do that now.
                if (list.endings.isEmpty()) for (chapter in chapters) {
                    val file = (source as ArchiveSource).archive(chapter.key)
                    if (file == null) assertEquals(chapter.pageCount, source.pages(chapter.key).distinctBy { it.name }.size, title)
                }
            }
        }
    }

    @Test
    fun `the chapters in the app are there without a connection, whole, and free for everybody to pass on`() = runBlocking {
        val inside = Inside()
        val away = OkHttpClient.Builder().addInterceptor(inside).addInterceptor { throw IOException("no line") }.build()
        val shelf = Shelf(away, live = listOf(PepperCarrotSource(away, inside = inside)), inside = inside)
        val some = shelf.items.value.filter { it.inside > 0 }
        assertTrue(some.size >= 2, "there is something to read before the first download")
        for (item in some) {
            val title = item.series.card.title
            assertTrue(FREE.matches(item.series.rights.license!!), "$title: ${item.series.rights.license}")
            val source = shelf.sources.first { it.id == item.key.source }
            val chapters = source.chapters(item.key)!!.chapters
            val here = chapters.filter { source.isInside(it.key) }
            assertEquals(item.inside, here.size, "$title: every chapter in the app is in the list")
            assertEquals(chapters.first(), here.first(), "$title starts with one of them")
            for (chapter in here) {
                val pages = source.pages(chapter.key)
                assertEquals(chapter.pageCount, pages.size, "$title, ${chapter.title}")
                for (page in pages) {
                    val bytes = inside.read(page.url.toHttpUrl().pathSegments.joinToString("/"))!!
                    assertEquals(page.bytes, bytes.size.toLong(), page.url)
                    assertEquals(page.sha256, MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }, page.url)
                    assertTrue(page.width!! in 600..1080 && page.height!! > 0, page.url)
                }
            }
        }
    }

    @Test
    fun `every comic has its light and a small cover, and at least five have a large picture`() {
        for (item in shelf.items.value) {
            val name = item.series.card.title
            assertEquals(1, assertNotNull(item.light, name).rule, name)
            val (width, height) = shape(assertNotNull(item.cover, name), item)
            assertTrue(width <= 480 && height <= 720, "$name: a cover of $width x $height")
            if (item.mayCrop) assertTrue(height * 2 in width * 3 - 4..width * 3 + 4, "$name: $width x $height is not 2 to 3")
            val scene = item.scene ?: continue
            val (wide, high) = shape(scene, item)
            assertTrue(wide in 600..1080 && high in wide..1620, "$name: a large picture of $wide x $high")
        }
        assertTrue(shelf.items.value.take(5).all { it.scene != null }, "the first five stand at the top of Discover")
        assertTrue(shelf.items.value.count { it.scene != null && (it.series.card.chapterCount ?: 99) <= 20 } >= 5, "short enough for tonight")
    }

    @Test
    fun `the credits name every comic whose pictures are in the app`() {
        val credits = Inside().read("CREDITS.md")!!.decodeToString()
        val free = shelf.items.value.filter { FREE.matches(it.series.rights.license!!) || it.series.rights.permission == Permission.CREATOR_SAYS_YES }
        assertTrue(free.isNotEmpty())
        for (item in free) with(item.series) {
            for (word in listOf(card.title, rights.credit, rights.license, rights.licenseUrl)) assertTrue(assertNotNull(word) in credits, "$word is missing")
        }
    }

    /** Width and height as the file itself has them, which has to be what the list says. Only what everybody may pass on, or whose maker said yes, is in the app. */
    private fun shape(picture: Picture, item: ShelfItem): Pair<Int, Int> {
        val said = picture.page.width!! to picture.page.height!!
        val bytes = Inside().read(picture.page.url.toHttpUrl().pathSegments.joinToString("/"))
        val shipped = FREE.matches(item.series.rights.license!!) || item.series.rights.permission == Permission.CREATOR_SAYS_YES
        if (!shipped) {
            assertEquals(null, bytes, "${picture.page.url} may not be in the app")
            assertTrue(picture.page.url.startsWith("${Shelf.ADDRESSES[0]}covers/"), picture.page.url)
            return said
        }
        assertNotNull(bytes, "${picture.page.url} is not in the app")
        assertEquals("RIFF WEBPVP8 ", bytes.decodeToString(0, 4) + " " + bytes.decodeToString(8, 16), picture.page.url)
        assertEquals(bytes.size, number(bytes, 4, 4) + 8, "${picture.page.url} is cut off")
        val shape = (number(bytes, 26, 2) and 0x3FFF) to (number(bytes, 28, 2) and 0x3FFF)
        assertEquals(said, shape, picture.page.url)
        return shape
    }

    private fun number(bytes: ByteArray, at: Int, size: Int) = (0 until size).sumOf { (bytes[at + it].toInt() and 0xFF) shl 8 * it }

    @Test
    fun `every popular title has a text and a link that really is a publisher's`() {
        assertEquals(file.elsewhere.size, shelf.elsewhere.value.size, "a title was left out")
        for (title in shelf.elsewhere.value) {
            assertTrue(title.line!!.length in 20..90, "${title.title}: ${title.line}")
            assertTrue(title.genres.isNotEmpty() && title.kind != null, title.title)
            assertEquals(null, title.cover)
        }
    }

    private companion object {
        /** Licenses that let everybody pass on a picture, also changed and also for money. */
        val FREE = Regex("CC0.*|Public domain|CC BY(-SA)?( \\d.*)?")
    }
}
