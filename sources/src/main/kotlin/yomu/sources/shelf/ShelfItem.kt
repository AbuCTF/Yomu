package yomu.sources.shelf

import java.time.LocalDate
import yomu.source.PageRef
import yomu.source.Series

/** A comic to show to somebody who hasn't asked for it: all a screen needs for that, without the internet. */
data class ShelfItem(
    /** With the credit line and the license, which have to be shown with the comic. */
    val series: Series,
    /** For a card: "A witch, a cat and far too many potions." */
    val line: String? = null,
    /** The most fitting one first. */
    val genres: List<String> = emptyList(),
    /** At most two of Funny, Quiet, Dark and Far away. */
    val moods: List<String> = emptyList(),
    val cover: Picture? = null,
    /** A large picture for behind the name: up to 1080 wide, and higher than wide. Without words in it if [mayCrop]. Most series have one. */
    val scene: Picture? = null,
    /** The colors of the screens about this comic. Null until somebody has made its small cover. */
    val light: Light? = null,
    /** What a chapter costs on average, for "about 6 MB each". */
    val chapterBytes: Long? = null,
    /** When a chapter was added the last time, as far as the list knows. */
    val changed: LocalDate? = null,
    /** So many of its chapters are in the app and need no download. */
    val inside: Int = 0,
    /** Strong violence, or nothing for children for another reason. Say so before somebody downloads it. */
    val mature: Boolean = false,
    /** False when the license allows no changes. Then its pictures are shown whole, never cut to fill a space. */
    val mayCrop: Boolean = true,
    /** What the list calls it. It stays the same, wherever the comic is found. */
    val id: String = "",
) {
    val key get() = series.card.key
}

/**
 * @property focusX the spot that has to stay in sight when the picture is cut to another shape: 0 is left, 1 is right
 * @property focusY 0 is the top, 1 is the bottom
 */
data class Picture(val page: PageRef, val focusX: Float = 0.5f, val focusY: Float = 0.5f)

/**
 * The color of a comic's page and the color of the lamp on it. Hues go from 0 to 360 and strengths are chroma, all in OKLCH.
 * Everything is 0 for a comic in black and white.
 *
 * @property rule the number of the rule that made them out of the scene, or of the cover of a comic without one. With another number than the app's own rule has, it is time to work them out again
 */
data class Light(val page: Float, val pageStrength: Float, val lamp: Float, val lampStrength: Float, val rule: Int)
