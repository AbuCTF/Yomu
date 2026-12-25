package io.github.abuctf.yomu.look

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The light of a comic: the color of its page, and the color of the lamp on it.
 * Four numbers, stored with the comic. Hues go from 0 to 360. Pages with a strength of 0 are gray.
 */
data class ComicLight(val page: Float, val pageStrength: Float, val lamp: Float, val lampStrength: Float) {

    /** Every color a screen needs. [dim] is the darker one of the two lights. */
    fun shine(dim: Boolean = false, strong: Boolean = false): Shine {
        val gray = maxOf(0.0, 1 - pageStrength / .06)
        val lightness = if (dim) .33 - .05 * gray else (.51 - .1 * gray).coerceAtMost(if (strong) .42 else 1.0)
        val ground = oklch(lightness, if (dim) pageStrength * .75 else pageStrength.toDouble(), page.toDouble())
        return Shine(
            page = ground,
            card = mix(ground, BLACK, .16),
            button = mix(ground, BLACK, .3),
            line = mix(ground, WHITE, if (dim) .5 else .62),
            soft = mix(ground, WHITE, .9),
            lamp = oklch(if (lampStrength <= .05f) .94 else .86, lampStrength.toDouble(), lamp.toDouble()),
            onLamp = oklch(.24, min(.06, lampStrength * .5), lamp.toDouble()),
            onWhite = oklch(.26, min(.06, pageStrength * .7), page.toDouble()),
        )
    }

    companion object {
        /** Change this when the rule below changes, and work out the stored numbers again. */
        const val RULE = 1

        /** For the first evening, before any comic was opened. Picked by eye, and never worked out from a picture. */
        val PEPPER_AND_CARROT = ComicLight(243f, .121f, 81f, .151f)

        /** Works out the light of a cover from a copy of 32 by 32, as ARGB pixels. */
        fun of(pixels: IntArray): ComicLight {
            val page = strongest(pixels, { l, c, _ -> l > .15 && l < .97 && c > .012 }) { _, c, h ->
                // A yellow page looks muddy, so yellow has to fill nearly everything to win.
                sqrt(c) * if (h > 56 && h < 124) .22 else 1.0
            }
            if (page.seen < pixels.size * .05) return ComicLight(0f, 0f, 0f, 0f)
            // A little color on a gray cover is its title, not its page. The page stays gray, and that color becomes the lamp.
            val isYellow = page.hue > 56 && page.hue < 124
            if (page.seen < pixels.size * .25 || isYellow && page.seen < pixels.size * .6) {
                return ComicLight(0f, 0f, whole(lampHue(page.hue)), thousandth((page.chroma * 1.25).coerceIn(.125, .155)))
            }
            val lamp = strongest(pixels, { l, c, h -> l > .5 && c > .05 && apart(h, page.hue) > 45 }) { l, c, h ->
                c * c * l * if (h > 40 && h < 112) 2.2 else 1.0
            }
            val hue = pageHue(page.hue)
            val strength = thousandth((page.chroma * 1.45).coerceIn(.045, .125))
            // Without a second color the lamp is nearly white, with a touch of the page.
            if (lamp.seen < pixels.size * .01) return ComicLight(whole(hue), strength, whole(hue), .04f)
            return ComicLight(whole(hue), strength, whole(lampHue(lamp.hue)), thousandth((lamp.chroma * 1.25).coerceIn(.125, .155)))
        }

        /** Until its cover was looked at, a comic has the light of its name. One that was picked by eye keeps that. */
        fun of(title: String): ComicLight = picked(title) ?: ofName(title)

        fun picked(title: String): ComicLight? = PEPPER_AND_CARROT.takeIf { title.filter(Char::isLetter).lowercase() in setOf("peppercarrot", "pepperandcarrot") }

        /** For a comic without a picture. The same name always gets the same light. */
        fun ofName(title: String): ComicLight {
            val q = title.codePoints().sum() * 287 % 292
            val hue = (if (q >= 56) q + 68 else q).toDouble()
            return ComicLight(whole(pageHue(hue)), .1f, whole(lampHue((hue + 180) % 360)), .13f)
        }

        /** The color of a popular title's poster: one of twelve. */
        fun posterOf(title: String): Int = title.codePoints().sum() % 12

        /** The poster itself, and what is written on it. */
        fun tileOf(title: String): Pair<Int, Int> = posterOf(title).let { TILES[it] to if (it in setOf(1, 4, 6, 9)) INK else WHITE }

        /**
         * The page of a popular title, in the color of its poster. The four light posters get a darker page,
         * so that white text and the phone's own icons can be read on it. It's the same in both lights.
         */
        fun poster(number: Int): Shine {
            val ground = POSTER_PAGES[number]
            return Shine(
                page = ground,
                card = mix(ground, BLACK, .16),
                button = mix(ground, BLACK, .3),
                line = mix(ground, WHITE, .62),
                soft = mix(ground, WHITE, .9),
                lamp = WHITE,
                onLamp = INK,
                onWhite = INK,
            )
        }
    }
}

/**
 * Opaque ARGB colors. Text is white, second text is [soft].
 * [lamp] is for the next thing to do, the big number and progress. Text on it is [onLamp].
 * Something chosen is white, with text in [onWhite].
 */
data class Shine(
    val page: Int,
    val card: Int,
    val button: Int,
    val line: Int,
    val soft: Int,
    val lamp: Int,
    val onLamp: Int,
    val onWhite: Int,
) {
    /**
     * For the picture of a chapter that isn't on the phone: its light and dark at 45%, in the color of the page.
     * Twenty numbers for `ColorFilter.colorMatrix(ColorMatrix(...))`, so it needs no layer and no second file.
     */
    fun notHere(): FloatArray = notHere(page)
}

internal fun notHere(page: Int): FloatArray {
    val (r, g, b) = listOf(16, 8, 0).map { (page shr it and 0xFF).toFloat() }
    val own = .3f * r + .59f * g + .11f * b
    fun row(part: Float) = listOf(.2126f * .45f, .7152f * .45f, .0722f * .45f, 0f, part - .45f * own)
    return (row(r) + row(g) + row(b) + listOf(0f, 0f, 0f, 1f, 0f)).toFloatArray()
}

private const val BLACK = 0xFF000000.toInt()
private const val WHITE = 0xFFFFFFFF.toInt()

/** Cyan is dull at this lightness, so it moves toward blue. */
private fun pageHue(hue: Double) = if (hue > 190 && hue < 236) hue + (236 - hue) * .75 else hue

/** A light red is pink, so red and orange lamps move toward gold. */
private fun lampHue(hue: Double): Double {
    val turned = if (hue > 340) hue - 360 else hue
    return if (turned < 78) 78 - (78 - turned) * .35 else hue
}

private fun apart(a: Double, b: Double) = abs(a - b).let { min(it, 360 - it) }
private fun whole(hue: Double) = hue.roundToInt().toFloat()
private fun thousandth(strength: Double) = ((strength * 1000).roundToInt() / 1000.0).toFloat()

private class Found(val hue: Double, val chroma: Double, val seen: Int)

/** The strongest of 24 slices of the color wheel. Each slice also counts half of its two neighbors. */
private fun strongest(
    pixels: IntArray,
    keep: (lightness: Double, chroma: Double, hue: Double) -> Boolean,
    worth: (lightness: Double, chroma: Double, hue: Double) -> Double,
): Found {
    val weight = DoubleArray(24)
    val east = DoubleArray(24)
    val north = DoubleArray(24)
    val count = IntArray(24)
    var seen = 0
    for (pixel in pixels) {
        val r = linear((pixel shr 16 and 0xFF) / 255.0)
        val g = linear((pixel shr 8 and 0xFF) / 255.0)
        val b = linear((pixel and 0xFF) / 255.0)
        val l = cbrt(.4122214708 * r + .5363325363 * g + .0514459929 * b)
        val m = cbrt(.2119034982 * r + .6806995451 * g + .1073969566 * b)
        val s = cbrt(.0883024619 * r + .2817188376 * g + .6299787005 * b)
        val lightness = .2104542553 * l + .793617785 * m - .0040720468 * s
        val x = 1.9779984951 * l - 2.428592205 * m + .4505937099 * s
        val y = .0259040371 * l + .7827717662 * m - .808675766 * s
        val chroma = hypot(x, y)
        val hue = degrees(x, y)
        if (!keep(lightness, chroma, hue)) continue
        val slice = (hue / 15).toInt().coerceAtMost(23)
        seen++
        count[slice]++
        weight[slice] += worth(lightness, chroma, hue)
        east[slice] += x
        north[slice] += y
    }
    if (seen == 0) return Found(0.0, 0.0, 0)
    val best = (0..23).filter { count[it] > 0 }
        .maxBy { weight[it] + .5 * (weight[(it + 23) % 24] + weight[(it + 1) % 24]) }
    return Found(degrees(east[best], north[best]), hypot(east[best], north[best]) / count[best], seen)
}

private fun degrees(x: Double, y: Double) = (atan2(y, x) * 180 / PI + 360) % 360

/** The nearest sRGB color, as opaque ARGB. A color that sRGB can't show loses strength, never lightness. */
internal fun oklch(lightness: Double, strength: Double, hue: Double): Int {
    var c = strength
    var rgb = linearOf(lightness, c, hue)
    while (c > 0 && rgb.any { it < -.0005 || it > 1.0005 }) {
        c -= .002
        rgb = linearOf(lightness, c, hue)
    }
    val (r, g, b) = rgb.map { (gamma(it.coerceIn(0.0, 1.0)) * 255).roundToInt() }
    return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
}

private fun linearOf(lightness: Double, chroma: Double, hue: Double): List<Double> {
    val x = chroma * cos(hue * PI / 180)
    val y = chroma * sin(hue * PI / 180)
    val l = (lightness + .3963377774 * x + .2158037573 * y).pow(3)
    val m = (lightness - .1055613458 * x - .0638541728 * y).pow(3)
    val s = (lightness - .0894841775 * x - 1.291485548 * y).pow(3)
    return listOf(
        4.0767416621 * l - 3.3077115913 * m + .2309699292 * s,
        -1.2684380046 * l + 2.6097574011 * m - .3413193965 * s,
        -.0041960863 * l - .7034186147 * m + 1.707614701 * s,
    )
}

private fun gamma(v: Double) = if (v <= .0031308) v * 12.92 else 1.055 * v.pow(1 / 2.4) - .055
private fun linear(v: Double) = if (v <= .04045) v / 12.92 else ((v + .055) / 1.055).pow(2.4)

private fun mix(from: Int, to: Int, share: Double): Int {
    fun part(shift: Int) = ((from shr shift and 0xFF) * (1 - share) + (to shr shift and 0xFF) * share).roundToInt() shl shift
    return (0xFF shl 24) or part(16) or part(8) or part(0)
}

private const val INK = 0xFF0B0D0E.toInt()

private val TILES = longArrayOf(
    0xFF862723, 0xFFF4BF3F, 0xFF1B4A76, 0xFF0E6549, 0xFFF9A782, 0xFF462E69,
    0xFF9FDADD, 0xFF904016, 0xFF0C3D3F, 0xFFC3DC9B, 0xFF892B49, 0xFF343C77,
).map { it.toInt() }

/** The tiles 1, 4, 6 and 9 are light, so their pages are darker than the tile. All the others are the tile's color. */
private val POSTER_PAGES = longArrayOf(
    0xFF862723, 0xFF6C5005, 0xFF1B4A76, 0xFF0E6549, 0xFF7E4328, 0xFF462E69,
    0xFF255F62, 0xFF904016, 0xFF0C3D3F, 0xFF495E20, 0xFF892B49, 0xFF343C77,
).map { it.toInt() }
