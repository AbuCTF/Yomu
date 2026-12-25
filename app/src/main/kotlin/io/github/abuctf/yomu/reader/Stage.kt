package io.github.abuctf.yomu.reader

import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntSize
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.look.LookAt
import io.github.abuctf.yomu.look.Night
import yomu.comic.Shape
import yomu.source.SeriesKey
import yomu.sources.shelf.ShelfItem

/** What everything in the reader needs from around it. */
internal class Around(
    val graph: Graph, val reader: Reader, val origin: Origin?, private val free: List<ShelfItem>,
    val onRead: (Long, Long) -> Unit, val onDiscover: () -> Unit, val onComic: (SeriesKey) -> Unit, val onBack: () -> Unit, val onNotice: (Notice) -> Unit,
) {
    val sourceName get() = origin?.sourceName ?: "The source"

    /** See [Origin.mayCrop]. */
    val mayCrop get() = origin?.mayCrop != false

    /** The comic in the list of the free ones, if it is one of them. */
    val known = free.firstOrNull { it.key.source == origin?.source && it.key.series == origin.series }

    /** What matters in its large picture. */
    val focus: LookAt? = known?.scene?.let { LookAt(it.focusX, it.focusY) }

    /** Another free comic by the same person, and who that is. */
    val moreBy: Pair<String, SeriesKey>?
        get() = known?.series?.authors?.firstNotNullOfOrNull { name -> free.firstOrNull { it !== known && name in it.series.authors }?.let { name to it.key } }
}

internal enum class Open { NOTHING, CHAPTERS, READING }

/** Where somebody is in a chapter: how much of it that is, and in words, such as "43%" or "page 9 of 24". */
internal class Where(val part: Float, val words: String)

/** The pages as the controls see them, and what the controls can do with them. A part is from 0 to 1. */
internal interface Below {
    val where: Where

    /** What is there, in the same words. */
    fun words(part: Float): String

    /** Somebody lets go of the slider there. */
    fun seek(part: Float)

    /** A finger on the slider rests there, or on null if it is gone. */
    fun look(part: Float?)

    /** Two pages side by side. */
    fun isWide(part: Float): Boolean = false

    /** What is on its way there, or null if it is here. */
    fun missing(part: Float): String?

    /** So many places the slider has between its ends, or 0 if it can be anywhere. */
    val places: Int get() = 0

    /** Draws what is there, as large as there is room. */
    fun DrawScope.small(part: Float)

    /** Moves by itself from now on, if it can. */
    val roll: (() -> Unit)? get() = null

    /** For a second, as fast as it would. */
    fun tryRoll() {}
}

/** What lies over the pages, and what it does right now. The two ways of reading talk to it, and neither knows the other. */
@Stable
internal class Stage(val night: Night) {
    /** The controls are on the screen. */
    var bars by mutableStateOf(false)
    var open by mutableStateOf(Open.NOTHING)
    var below by mutableStateOf<Below?>(null)

    /** Where a finger holds the slider. */
    var seeking by mutableStateOf<Float?>(null)

    /** It moved by itself until just now, and goes on with a tap. */
    var hasRolled by mutableStateOf(false)

    /** It moves by itself right now. */
    var isRolling by mutableStateOf(false)

    /** Somebody listens to the screen. Then the controls stay until they are sent away. */
    var isSpoken = false

    /** When a finger or a key was there the last time. */
    var touchedAt by mutableLongStateOf(SystemClock.elapsedRealtime())
        private set

    /** Movements come many times in a second, and one word of them is enough. */
    fun touched() {
        val now = SystemClock.elapsedRealtime()
        if (now - touchedAt > 500) touchedAt = now
    }

    fun toggle() {
        bars = !bars
        if (!bars) hasRolled = false
    }

    /** Somebody reads on, so the controls go. */
    fun readsOn() {
        if (!bars || isSpoken || seeking != null || open != Open.NOTHING) return
        bars = false
        hasRolled = false
    }
}

/** Where a tap moves on or back, if somebody has chosen that: the lower third and the upper fifth of a strip, or the sides of a page. Null is the middle. */
internal fun zoneAt(at: Offset, size: IntSize, shape: Shape, isOn: Boolean): Boolean? {
    if (!isOn || size.width == 0 || size.height == 0) return null
    val (x, y) = at.x / size.width to at.y / size.height
    return if (shape == Shape.STRIP) (if (y > 0.66f) true else if (y < 0.2f) false else null) else if (x > 0.7f) true else if (x < 0.3f) false else null
}
