package yomu.sources.open

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assumptions.assumeTrue
import yomu.source.Layout
import yomu.source.SeriesKey

/**
 * Reads the real site from end to end. Skipped unless asked for:
 * `YOMU_THUNDERSCANS=1 ./gradlew :sources:test --tests "*ThunderscansLiveTest*"`.
 */
class ThunderscansLiveTest {
    @Test
    fun `reads the chaebol series and its first chapter from the real site`() = runBlocking {
        assumeTrue(System.getenv("YOMU_THUNDERSCANS") != null, "YOMU_THUNDERSCANS is not set")
        val source = ThunderscansSource(OkHttpClient())
        val key = SeriesKey("thunderscans", "the-chaebol-familys-genius-monster")

        val series = source.series(key)
        assertEquals("The Chaebol Family’s Genius Monster", series.card.title)
        assertNull(series.layout)
        assertTrue(series.card.otherTitles.isNotEmpty())
        assertTrue(series.authors.isNotEmpty())
        assertNotNull(series.card.cover)
        assertTrue(series.description!!.contains("1993 began again"))
        assertEquals("Used with permission", series.rights.license)
        assertEquals("https://en-thunderscans.com/", series.rights.licenseUrl)

        val chapters = assertNotNull(source.chapters(key)).chapters
        assertTrue(chapters.size >= 35, "only ${chapters.size} chapters")
        val first = chapters.first()
        assertEquals("1", first.number)
        assertEquals("Chapter 1", first.title)

        val pages = source.pages(first.key)
        assertEquals(18, pages.size)
        assertEquals("0013_b060f654.jpg", pages.first().name)
        assertEquals("0012_0cc740b9.jpg", pages.last().name)

        assertTrue(source.browse(null).items.isNotEmpty())
        assertTrue(source.search("chaebol", null).items.any { it.key == key })
        assertTrue(source.search("https://en-thunderscans.com/comics/the-chaebol-familys-genius-monster/", null).items.any { it.key == key })
        assertTrue(source.search("https://en-thunderscans.com/the-chaebol-familys-genius-monster-chapter-1/", null).items.any { it.key == key })
    }
}
