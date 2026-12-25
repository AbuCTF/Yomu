package io.github.abuctf.yomu

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.look.Shine
import kotlin.math.pow
import org.junit.Test

class ComicLightTest {
    private fun Int.hex() = "#%06X".format(this and 0xFFFFFF)
    private fun List<Int>.hex() = joinToString(" ") { it.hex() }

    /** As the drawings have them. */
    @Test
    fun `the four numbers of a comic give all its colors`() {
        fun colors(page: Float, pageStrength: Float, lamp: Float, lampStrength: Float): String {
            val light = ComicLight(page, pageStrength, lamp, lampStrength)
            return light.shine().run { listOf(this.page, card, button, light.shine(dim = true).page, this.lamp) }.hex()
        }
        assertThat(colors(243f, .121f, 81f, .151f)).isEqualTo("#076CA5 #065B8B #054C73 #00395B #FFC75E")
        assertThat(colors(242f, .045f, 59f, .155f)).isEqualTo("#486277 #3C5264 #324553 #233442 #FEC395")
        assertThat(colors(185f, .08f, 74f, .155f)).isEqualTo("#1F756C #1A625B #16524C #003F39 #FFC576")
        assertThat(colors(156f, .125f, 156f, .04f)).isEqualTo("#027A47 #02663C #015532 #004123 #D7F4E0")
        assertThat(colors(0f, 0f, 0f, 0f)).isEqualTo("#4A4A4A #3E3E3E #343434 #292929 #EBEBEB")
    }

    @Test
    fun `a name always has the same light, and one was picked by eye`() {
        assertThat(ComicLight.of("Vattu")).isEqualTo(ComicLight(328f, .1f, 148f, .13f))
        assertThat(ComicLight.of("Pepper&Carrot")).isEqualTo(ComicLight.PEPPER_AND_CARROT)
        assertThat(ComicLight.of("Pepper and Carrot")).isEqualTo(ComicLight.PEPPER_AND_CARROT)
        for (title in listOf("", "夜明け前の図書館", "Ω")) assertThat(ComicLight.of(title)).isEqualTo(ComicLight.ofName(title))
        assertThat(ComicLight.posterOf("Solo Leveling")).isEqualTo(7)
        assertThat(ComicLight.posterOf("Tower of God")).isEqualTo(8)
    }

    @Test
    fun `words can be read in every light`() {
        fun part(v: Int) = (v / 255.0).let { if (it <= .04045) it / 12.92 else ((it + .055) / 1.055).pow(2.4) }
        fun bright(color: Int) = .2126 * part(color shr 16 and 255) + .7152 * part(color shr 8 and 255) + .0722 * part(color and 255)
        fun contrast(a: Int, b: Int) = listOf(bright(a), bright(b)).sorted().let { (low, high) -> (high + .05) / (low + .05) }
        fun Shine.check(what: String) {
            for ((name, low, value) in listOf(
                Triple("white on the page", 5.3, contrast(-1, page)), Triple("soft on the page", 4.6, contrast(soft, page)),
                Triple("on the lamp", 10.0, contrast(onLamp, lamp)), Triple("the lamp on the page", 3.3, contrast(lamp, page)), Triple("on white", 7.0, contrast(onWhite, -1)),
            )) assertWithMessage("$name, $what").that(value).isAtLeast(low)
        }
        for (hue in 0 until 360 step 5) for (strength in listOf(0f, .03f, .06f, .09f, .125f)) for (dim in listOf(false, true)) {
            ComicLight(hue.toFloat(), strength, (hue + 180) % 360f, .155f).shine(dim).check("$hue $strength $dim")
        }
    }

    @Test
    fun `the page has the color that fills the cover, and the lamp another one`() {
        val blue = 0xFF2060C0.toInt()
        val yellow = 0xFFFFC020.toInt()
        val light = ComicLight.of(IntArray(1024) { if (it < 900) blue else yellow })
        assertThat(light.page).isWithin(12f).of(258f)
        assertThat(light.lamp).isWithin(12f).of(84f)
        // A little color on a gray cover is its title. The page stays gray, and the color becomes the lamp.
        val title = ComicLight.of(IntArray(1024) { if (it < 200) blue else 0xFF808080.toInt() })
        assertThat(title.pageStrength).isEqualTo(0f)
        assertThat(title.lamp).isWithin(12f).of(258f)
        assertThat(title.lampStrength).isAtLeast(.125f)
        // Yellow has to fill more than half of it.
        assertThat(ComicLight.of(IntArray(1024) { if (it < 500) yellow else 0xFF808080.toInt() }).pageStrength).isEqualTo(0f)
        // Only one color, and none at all.
        assertThat(ComicLight.of(IntArray(1024) { blue }).lampStrength).isEqualTo(.04f)
        assertThat(ComicLight.of(IntArray(1024) { if (it % 2 == 0) -1 else 0xFF000000.toInt() })).isEqualTo(ComicLight(0f, 0f, 0f, 0f))
    }
}
