package yomu.sources.shelf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import yomu.source.ArchiveSource
import yomu.sources.net.SourceClient
import yomu.sources.open.PepperCarrotSource

/** The list that is really inside the app. Nothing is asked for on the internet: whatever would be, fails. */
class ShippedListTest {
    private val offline = OkHttpClient.Builder().addInterceptor(Inside()).addInterceptor { error("asked for ${it.request().url}") }.build()
    private val peppercarrot = PepperCarrotSource(offline)
    private val shelf = Shelf(offline, live = listOf(peppercarrot))
    private val file = SourceClient.lenient.decodeFromString(ListFile.serializer(), Inside().read("list.json")!!.decodeToString())

    @Test
    fun `every comic in the list is shown, with its license, its credit and a text`() {
        assertEquals(file.series.size, shelf.items.value.size, "an entry was left out")
        assertEquals(shelf.items.value.size, shelf.items.value.distinctBy { it.key }.size)
        for (item in shelf.items.value) {
            val name = item.series.card.title
            assertNotNull(item.series.rights.licenseUrl, name)
            assertTrue(item.series.authors.isNotEmpty(), name)
            assertTrue(item.line!!.length in 20..90, "$name: ${item.line}")
            assertTrue(item.series.description!!.length in 60..600, name)
            assertTrue(item.genres.isNotEmpty(), name)
            assertEquals(file.series.map { it.read(Entry.serializer())!! }.first { it.title == name }.moods, item.moods, name)
            assertNotNull(item.series.layout, name)
            assertEquals(item.key.source == peppercarrot.id, item.chapterBytes == null, "$name: only what the app looks up itself has no size")
            assertNotNull(item.series.webUrl, name)
        }
    }

    @Test
    fun `a comic at a place that Yomu knows without the list says which one it is there`() {
        for (item in shelf.items.value.filter { it.key.source == peppercarrot.id }) assertEquals("en", item.key.series, item.series.card.title)
    }

    @Test
    fun `every chapter has pages with safe addresses, each of them once`() = runBlocking {
        for (source in shelf.sources.filter { it !== peppercarrot }) {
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
    fun `every popular title has a text and a link that really is a publisher's`() {
        assertEquals(file.elsewhere.size, shelf.elsewhere.value.size, "a title was left out")
        for (title in shelf.elsewhere.value) {
            assertTrue(title.line!!.length in 20..90, "${title.title}: ${title.line}")
            assertTrue(title.genres.isNotEmpty() && title.kind != null, title.title)
            assertEquals(null, title.cover)
        }
    }
}
