package yomu.sources.open

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assumptions.assumeTrue
import yomu.source.SeriesKey

/** Reads the partner sites from end to end. Skipped unless asked for: `YOMU_MGEKO=1` or `YOMU_ASURA=1`. */
class PartnerLiveTest {
    @Test
    fun `reads a real Mgeko series`() = runBlocking {
        assumeTrue(System.getenv("YOMU_MGEKO") != null, "YOMU_MGEKO is not set")
        val source = MgekoSource(OkHttpClient())
        val key = SeriesKey("mgeko", "i-was-mistaken-as-a-monstrous-genius-actor")
        val series = source.series(key)
        assertTrue(series.card.title.contains("Monstrous Genius Actor"))
        assertNotNull(series.card.cover)
        assertEquals("Mgeko", series.publisher)
        val chapters = assertNotNull(source.chapters(key)).chapters
        assertTrue(chapters.size >= 100, "only ${chapters.size} chapters")
        val pages = source.pages(chapters.first().key)
        assertTrue(pages.isNotEmpty())
        assertTrue(source.browse(null).items.isNotEmpty())
        assertTrue(source.search("genius", null).items.isNotEmpty())
        assertTrue(source.search("https://www.mgeko.cc/manga/i-was-mistaken-as-a-monstrous-genius-actor/", null).items.any { it.key == key })
    }

    @Test
    fun `reads a real Asura Scans series`() = runBlocking {
        assumeTrue(System.getenv("YOMU_ASURA") != null, "YOMU_ASURA is not set")
        val source = AsuraScansSource(OkHttpClient())
        val key = SeriesKey("asurascans", "overgeared-6e0e08db")
        val series = source.series(key)
        assertEquals("Overgeared", series.card.title)
        assertEquals(listOf("LEE Dong Wook", "PARK Saenal"), series.authors)
        assertEquals("REDICE Studio", series.artist)
        assertEquals("Asura Scans", series.publisher)
        assertEquals("Ongoing", series.status)
        assertNotNull(series.card.cover)
        val chapters = assertNotNull(source.chapters(key)).chapters
        assertTrue(chapters.size >= 300, "only ${chapters.size} chapters")
        val pages = source.pages(chapters.first { it.number == "1" }.key)
        assertTrue(pages.size >= 20)
        assertTrue(pages.all { it.width != null && it.height != null })
        assertTrue(source.browse(null).items.isNotEmpty())
        assertTrue(source.search("overgeared", null).items.any { it.key == key })
        assertTrue(source.search("https://asurascans.com/comics/overgeared-6e0e08db/chapter/1", null).items.any { it.key == key })
    }
}
