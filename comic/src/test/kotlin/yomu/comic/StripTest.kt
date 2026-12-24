package yomu.comic

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.util.Random

class StripTest {
    private val sizes = listOf(ImageSize(800, 1200), ImageSize(800, 15_000), ImageSize(720, 333), ImageSize(1600, 2560), ImageSize(800, 1))
    private fun layout(width: Int, panel: Int = 300) = StripLayout((sizes.map { shownHeight(it, width) } + panel).toIntArray())

    @Test
    fun `finds the part at any place`() {
        val strip = StripLayout(intArrayOf(100, 50, 200))
        assertThat(strip.height).isEqualTo(350)
        assertThat(listOf(-5.0, 0.0, 99.9, 100.0, 149.0, 150.0, 349.0, 900.0).map(strip::at)).containsExactly(0, 0, 0, 1, 1, 2, 2, 2).inOrder()
        assertThat(strip.between(50.0, 100.0)).isEqualTo(0..0)
        assertThat(strip.between(50.0, 101.0)).isEqualTo(0..1)
    }

    @Test
    fun `going to a kept place lands on the same pixel`() {
        for (width in listOf(320, 720, 1080, 1440)) {
            val section = Section(layout(width), 0, sizes.size, viewport = 2100)
            val end = section.offset(1.0)
            var offset = 0.0
            while (offset <= end) {
                assertWithMessage("$width wide, at $offset").that(section.offset(section.place(offset))).isWithin(0.01).of(offset)
                offset += 97.3
            }
        }
    }

    @Test
    fun `a kept place is the same page on another screen`() {
        val random = Random(3)
        val phone = Section(layout(1080), 0, sizes.size, viewport = 2100)
        val tablet = Section(layout(1200), 0, sizes.size, viewport = 1500)
        repeat(1000) {
            val place = phone.place(random.nextDouble() * phone.offset(1.0))
            val there = tablet.place(tablet.offset(place))
            assertThat(there.page).isEqualTo(place.page)
            assertThat(there.inPage).isWithin(0.01).of(place.inPage)
        }
    }

    @Test
    fun `the top is 0 percent and the last pixel is 100`() {
        val section = Section(layout(1080), 0, sizes.size, viewport = 2100)
        assertThat(section.progress(0.0)).isEqualTo(0.0)
        assertThat(section.progress(section.bottom - 2100.0)).isEqualTo(1.0)
        assertThat(section.place(0.0)).isEqualTo(Place.Start)
        assertThat(section.place(section.offset(1.0)).page).isEqualTo(sizes.lastIndex)
    }

    @Test
    fun `a chapter shorter than the screen starts unread`() {
        val section = Section(StripLayout(intArrayOf(500, 300)), 0, 1, viewport = 2000)
        assertThat(section.progress(0.0)).isEqualTo(0.0)
        assertThat(section.offset(1.0)).isEqualTo(0.0)
        assertThat(Section(StripLayout(intArrayOf(300)), 0, 0, viewport = 2000).place(0.0)).isEqualTo(Place.Start)
    }

    @Test
    fun `the pieces of a page meet exactly and cover all of it`() {
        for (size in sizes) for (width in listOf(320, 719, 1080, 1441)) {
            val shown = shownHeight(size, width)
            var row = 0
            var edge = 0
            for (tile in 0 until Tiles.count(size.height)) {
                val rows = Tiles.rows(tile, size.height)
                assertThat(rows.first).isEqualTo(row)
                assertThat(Tiles.edge(rows.first, size.height, shown)).isEqualTo(edge)
                row = rows.last + 1
                edge = Tiles.edge(row, size.height, shown)
            }
            assertThat(row).isEqualTo(size.height)
            assertThat(edge).isEqualTo(shown)
        }
    }

    @Test
    fun `pages are only read smaller if the screen still gets a pixel for each of its own`() {
        assertThat(Tiles.shrink(800, 1080.0)).isEqualTo(1)
        assertThat(Tiles.shrink(1600, 1080.0)).isEqualTo(1)
        assertThat(Tiles.shrink(2160, 1080.0)).isEqualTo(2)
        assertThat(Tiles.shrink(2160, 2160.0)).isEqualTo(1)
        assertThat(Tiles.shrink(9000, 1080.0)).isEqualTo(8)
    }
}
