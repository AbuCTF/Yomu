package yomu.source

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SourceApiTest {
    private val series = SeriesKey("home", "s1")

    @Test
    fun `an address or header never reaches a log`() {
        val secret = "k3y-of-the-user"
        val page = PageRef("https://home.example/$secret/1", "1", mapOf("X-API-Key" to secret), bytes = 10)
        val archive = ArchiveRef("https://home.example/$secret/1.cbz", mapOf("X-API-Key" to secret))
        val card = SeriesCard(series, "A series", cover = page)
        val all = listOf(page, archive, card, Series(card, Rights(Permission.OWN_SERVER)), Paged(listOf(card)))
        all.forEach { assertFalse(secret in it.toString(), it::class.simpleName) }
        // Still told apart, so a log line is of some use.
        assertTrue("name=1" in page.toString() && "bytes=10" in page.toString())
    }

    @Test
    fun `only a known permission allows a download`() {
        Permission.entries.forEach { assertEquals(it != Permission.UNKNOWN, Rights(it).mayDownload, it.name) }
    }

    @Test
    fun `chapter numbers are text`() {
        fun chapter(number: String?) = Chapter(series.chapter("c"), "Title", number)
        assertNotEquals(chapter("10.1"), chapter("10.10"))
        assertEquals(chapter("10.1").numberValue?.compareTo(chapter("10.10").numberValue), 0)
        assertEquals("12.5", chapter(" 12.5 ").numberValue?.toPlainString())
        listOf(null, "", "Extra", "3-4").forEach { assertNull(chapter(it).numberValue, "$it") }
    }

    @Test
    fun `a chapter key leads back to its series`() {
        assertEquals(series, series.chapter("c1").seriesKey)
        assertEquals(ChapterKey("home", "s1", "c1"), series.chapter("c1"))
    }

    @Test
    fun `a source that says nothing gets the careful pace`() {
        val source = object : PageSource {
            override val id = "x"
            override suspend fun pages(chapter: ChapterKey) = emptyList<PageRef>()
        }
        assertEquals(Limits(requestsPerSecond = 1.0, atOnce = 2, local = false), source.limits)
    }
}
