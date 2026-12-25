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
    /** A picture out of the comic for a large card, without words in it. Most series have none. */
    val scene: Picture? = null,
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
) {
    val key get() = series.card.key
}

/**
 * @property tone the comic's own color, taken from the picture, for what is around it and until it is here
 * @property focusX the spot that has to stay in sight when the picture is cut to another shape: 0 is left, 1 is right
 * @property focusY 0 is the top, 1 is the bottom
 */
data class Picture(val page: PageRef, val tone: Tone? = null, val focusX: Float = 0.5f, val focusY: Float = 0.5f)

/** Hue in degrees and strength, both in OKLCH. A strength of 0 is black and white. */
data class Tone(val hue: Float, val strength: Float)
