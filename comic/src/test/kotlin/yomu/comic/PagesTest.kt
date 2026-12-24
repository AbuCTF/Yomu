package yomu.comic

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PagesTest {
    private fun missing(names: List<String>) = pagesOf(names) { it }.filterIsInstance<Slot.Missing>().map { it.number }
    private fun numbered(count: Int, vararg without: Int, name: (Int) -> String = { "%03d.jpg".format(it) }) = (1..count).filter { it !in without }.map(name)

    @Test
    fun `pages are in the order a person would put them`() {
        val slots = pagesOf(listOf("p10.jpg", "p9.jpg", "p1.jpg")) { it }
        assertThat(slots.map { (it as Slot.File).file }).containsExactly("p1.jpg", "p9.jpg", "p10.jpg").inOrder()
        assertThat(slots.map { it.number }).containsExactly(1, 2, 3).inOrder()
    }

    @Test
    fun `a number that is left out is a missing page`() {
        assertThat(missing(numbered(48, 23))).containsExactly(23)
        assertThat(missing(numbered(48, 23) { "Lantern_44_$it.png" })).containsExactly(23)
        assertThat(missing(numbered(48, 1))).containsExactly(1)
        assertThat(pagesOf(numbered(48, 23)) { it }).hasSize(48)
    }

    @Test
    fun `counting from zero is fine`() {
        assertThat(missing((0..20).map { "$it.jpg" })).isEmpty()
        assertThat(missing((0..20).filter { it != 7 }.map { "$it.jpg" })).containsExactly(8)
    }

    @Test
    fun `two pages on one picture are not a gap`() {
        assertThat(missing(listOf("001.jpg", "002-003.jpg", "004.jpg", "005.jpg", "006.jpg"))).isEmpty()
    }

    @Test
    fun `other ways of naming files give no false alarm`() {
        assertThat(missing(listOf("001.jpg", "002.jpg", "003.jpg", "004.jpg", "999.jpg"))).isEmpty()
        assertThat(missing(listOf("cover.jpg", "001.jpg", "002.jpg", "004.jpg", "005.jpg"))).isEmpty()
        assertThat(missing(listOf("120.jpg", "122.jpg", "123.jpg", "125.jpg"))).isEmpty()
        assertThat(missing((1..40 step 2).map { "$it.jpg" })).isEmpty()
        assertThat(missing(listOf("a/1.jpg", "a/2.jpg", "b/1.jpg", "b/3.jpg", "b/4.jpg"))).isEmpty()
        assertThat(missing(listOf("1a9f.jpg", "77.jpg", "3.jpg", "x.jpg", "2.jpg"))).isEmpty()
        assertThat(missing(listOf("1.jpg", "3.jpg"))).isEmpty()
    }

    @Test
    fun `tall pages are a strip and book pages are pages`() {
        assertThat(shapeOf(List(20) { ImageSize(800, 1200 + it * 300) })).isEqualTo(Shape.STRIP)
        assertThat(shapeOf(List(20) { ImageSize(800, 12_000) })).isEqualTo(Shape.STRIP)
        assertThat(shapeOf(List(20) { ImageSize(1100, 1600 + it % 3) })).isEqualTo(Shape.PAGES)
        assertThat(shapeOf(List(20) { if (it == 7) ImageSize(2200, 1600) else ImageSize(1100, 1600) })).isEqualTo(Shape.PAGES)
        assertThat(shapeOf(List(40) { ImageSize(800, 800 + (it % 5) * 150) })).isEqualTo(Shape.STRIP)
        assertThat(shapeOf(emptyList())).isEqualTo(Shape.PAGES)
    }

    @Test
    fun `ComicInfo gives series, number and reading direction`() {
        val xml = """<?xml version="1.0"?><ComicInfo xmlns:xsi="x"><Title>Rain &amp; salt &#8211; 1</Title><Series>Salt Tower</Series>
            <Number>12.5</Number><Volume>2</Volume><Manga>YesAndRightToLeft</Manga></ComicInfo>"""
        assertThat(readComicInfo(xml)).isEqualTo(ComicInfo("Salt Tower", "12.5", "2", "Rain & salt – 1", rightToLeft = true))
        assertThat(readComicInfo("not xml <Series>")).isEqualTo(ComicInfo())
        assertThat(readComicInfo("<Tags>Drama, Webtoon</Tags>").strip).isTrue()
        assertThat(readComicInfo("<Title>&#99999999; &nope;</Title>").title).isEqualTo("&#99999999; &nope;")
    }

    @Test(timeout = 5000)
    fun `a ComicInfo that never closes its tags doesn't hold anything up`() {
        assertThat(readComicInfo("<Series ".repeat(125_000))).isEqualTo(ComicInfo())
    }
}
