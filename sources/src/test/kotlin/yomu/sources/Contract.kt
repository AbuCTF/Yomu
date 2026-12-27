package yomu.sources

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import yomu.source.ChapterSource
import yomu.source.PageRef
import yomu.source.SeriesCard
import yomu.source.Whole
import yomu.source.whole

/** What the engine and the screens rely on, whatever the source. Every source's tests run it against a full fake catalog. */
suspend fun checkContract(source: ChapterSource, secrets: List<String> = emptyList()) {
    val cards = mutableListOf<SeriesCard>()
    var cursor: String? = null
    var turns = 0
    do {
        val page = source.browse(cursor)
        cards += page.items
        cursor = page.next
        assertTrue(++turns < 100, "browse never ends")
    } while (cursor != null)
    assertTrue(cards.isNotEmpty(), "nothing to browse")
    assertEquals(cards.size, cards.map { it.key }.toSet().size, "the same series twice")

    val told = StringBuilder().append(source.name).append(source)
    for (card in cards) {
        assertEquals(source.id, card.key.source)
        assertTrue(card.title.isNotBlank())
        val series = source.series(card.key)
        assertEquals(card.key, series.card.key)
        assertTrue(series.rights.mayDownload)

        val list = assertNotNull(source.chapters(card.key))
        val chapters = list.chapters
        assertEquals(chapters.size, chapters.map { it.key }.toSet().size, "the same chapter twice")
        assertEquals(chapters, source.chapters(card.key)?.chapters, "a second look gives another list")
        assertEquals(Whole(series, list), source.whole(card.key), "both at once say something else")
        if (list.marker != null) assertNull(source.chapters(card.key, list.marker), "nothing changed, so null")
        assertNotNull(source.chapters(card.key, "an old marker"))
        told.append(series).append(list)

        for (chapter in chapters) {
            assertEquals(card.key.source, chapter.key.source)
            assertEquals(card.key.series, chapter.key.series)
            assertTrue(chapter.title.isNotBlank())
            val pages = source.pages(chapter.key)
            assertTrue(pages.isNotEmpty())
            assertEquals(pages, source.pages(chapter.key), "resuming gives other pages")
            val names = pages.mapNotNull(PageRef::name)
            assertTrue(names.isEmpty() || names.size == pages.size, "names for some pages only")
            assertEquals(names.size, names.toSet().size, "two pages with one name")
            assertEquals(pages.size, pages.map { it.url }.toSet().size, "two pages with one address")
            told.append(pages).append(source.pageOf(chapter.key))
        }
    }
    secrets.forEach { secret ->
        assertFalse(secret in told, "a secret was printed")
        cards.forEach { assertFalse(secret in it.key.series, "a secret in an id") }
    }
}
