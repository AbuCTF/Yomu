package io.github.abuctf.yomu

import com.google.common.truth.Truth.assertThat
import io.github.abuctf.yomu.data.Arriving
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.PageFile
import io.github.abuctf.yomu.data.PageNote
import io.github.abuctf.yomu.data.PageTrouble
import io.github.abuctf.yomu.reader.LoadedChapter
import io.github.abuctf.yomu.reader.Page
import io.github.abuctf.yomu.reader.spreadsOf
import io.github.abuctf.yomu.reader.words
import org.junit.Test
import yomu.comic.ImageSize
import yomu.comic.Slot

/** Which pages of a book lie side by side. */
class SpreadsTest {
    private val file = object : PageFile {
        override val name = "1.jpg"
        override fun read() = ByteArray(0)
        override fun head(count: Int) = ByteArray(0)
    }

    private fun pages(vararg notes: PageNote): List<Page> {
        val chapter = LoadedChapter(Chapter(id = 1, seriesId = 1, position = 0, kind = Kind.DOWNLOAD, place = "yomu:a/b/c", fileName = "c", key = "1", addedAt = 0))
        chapter.arrived(Arriving(List(notes.size) { Slot.File(it + 1, file) }, emptySet(), notes.size), notes.withIndex().associate { (i, note) -> i to note })
        return chapter.pages
    }

    private fun page(width: Int, height: Int) = PageNote(ImageSize(width, height))
    private fun places(pages: List<Page>, two: Boolean = true) = spreadsOf(pages, two).map { spread -> spread.pages.map { it.index } }

    @Test
    fun `the cover is alone, and then two pages lie side by side`() {
        assertThat(places(pages(*Array(6) { page(800, 1200) }))).containsExactly(listOf(0), listOf(1, 2), listOf(3, 4), listOf(5)).inOrder()
        assertThat(places(pages(*Array(3) { page(800, 1200) }), two = false)).containsExactly(listOf(0), listOf(1), listOf(2)).inOrder()
        assertThat(places(pages())).isEmpty()
    }

    @Test
    fun `a wide page and one that can't be shown have the screen for themselves`() {
        val some = pages(page(800, 1200), page(800, 1200), page(1600, 1200), page(800, 1200), page(800, 1200), PageNote(null, PageTrouble.MISSING), page(800, 1200))
        assertThat(places(some)).containsExactly(listOf(0), listOf(1), listOf(2), listOf(3, 4), listOf(5), listOf(6)).inOrder()
    }

    @Test
    fun `several missing pages in a row share one place`() {
        val gone = PageNote(null, PageTrouble.MISSING)
        val some = pages(page(800, 1200), gone, gone, gone, page(800, 1200), page(800, 1200), gone)
        for (two in listOf(true, false)) assertThat(places(some, two).filter { it.any { i -> some[i].isMissing } }).containsExactly(listOf(1, 2, 3), listOf(6)).inOrder()
        assertThat(spreadsOf(some, two = true)[1].words()).isEqualTo("Pages 2 to 4 of 7")
        assertThat(spreadsOf(some, two = true)[1].pieces).hasSize(1)
        // Damaged is something else, and each of those says so itself.
        val damaged = pages(page(800, 1200), PageNote(null, PageTrouble.DAMAGED), PageNote(null, PageTrouble.DAMAGED))
        assertThat(places(damaged)).containsExactly(listOf(0), listOf(1), listOf(2)).inOrder()
    }

    @Test
    fun `both pages are as high as the higher one, and the first is on the right in a manga`() {
        val spread = spreadsOf(pages(page(800, 1200), page(800, 1200), page(400, 600)), two = true)[1]
        assertThat(spread.size).isEqualTo(ImageSize(1600, 1200))
        assertThat(spread.sides(rightToLeft = false).map { (page, from, to) -> Triple(page.index, from, to) }).containsExactly(Triple(1, 0f, 0.5f), Triple(2, 0.5f, 1f)).inOrder()
        assertThat(spread.sides(rightToLeft = true).map { (page, from, to) -> Triple(page.index, from, to) }).containsExactly(Triple(2, 0f, 0.5f), Triple(1, 0.5f, 1f)).inOrder()
    }
}
