package yomu.comic

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StretchTest {
    private val width = 90

    /** Rows of art have many colors, the others are all of one. */
    private fun page(vararg parts: Pair<Int, Int?>): IntArray =
        parts.flatMap { (rows, color) -> List(rows * width) { at -> color ?: (0x203040 + (at * 7919 % 0x90) * 0x010101) } }.toIntArray()

    private fun art(rows: Int) = rows to null
    private fun space(rows: Int, color: Int = 0xFFFFFF) = rows to color

    @Test
    fun `the picture is the middle of the longest stretch of art`() {
        val found = stretchOf(page(space(40), art(80), space(200), art(300), space(60)), width, 1.5f)!!
        assertThat(found.middle).isWithin(0.01f).of((320 + 150) / 680f)
        assertThat(found.room).isGreaterThan(4.9f)
    }

    @Test
    fun `a page of words has no picture`() {
        assertThat(stretchOf(page(space(400)), width, 1.5f)).isNull()
        assertThat(stretchOf(page(space(400, 0x101010)), width, 1.5f)).isNull()
        // Black on white, and every row has some of both.
        assertThat(stretchOf(IntArray(width * 300) { if (it % 7 == 0) 0x111111 else 0xFAFAFA }, width, 1.5f)).isNull()
    }

    @Test
    fun `a panel that is too low for the picture is left out`() {
        assertThat(stretchOf(page(space(50), art(40), space(50), art(40), space(50)), width, 1.5f)).isNull()
    }

    @Test
    fun `a thin line of one color in the art does no harm`() {
        assertThat(stretchOf(page(space(20), art(40), space(2, 0x202020), art(40), space(20)), width, 1.5f)).isNotNull()
    }

    @Test
    fun `a page that is wider than the picture is there from top to bottom`() {
        assertThat(stretchOf(page(art(20)), width, 1.5f)).isEqualTo(Stretch(0.5f, 1f))
    }

    @Test
    fun `the noise of a saved picture is still one color`() {
        assertThat(stretchOf(IntArray(width * 300) { 0x808080 + (it * 31 % 12) * 0x010101 }, width, 1.5f)).isNull()
    }

    @Test
    fun `nothing has no picture`() {
        assertThat(stretchOf(IntArray(0), width, 1.5f)).isNull()
    }
}
