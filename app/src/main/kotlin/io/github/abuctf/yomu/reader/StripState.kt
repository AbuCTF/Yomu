package io.github.abuctf.yomu.reader

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import java.util.IdentityHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import yomu.comic.Place
import yomu.comic.Section
import yomu.comic.StripLayout
import yomu.comic.Tiles
import yomu.comic.shownHeight

/** What a strip is made of, from top to bottom. */
sealed interface Part {
    class OfPage(val page: Page) : Part

    /** Between two chapters that flow into each other. */
    class Divider(val next: LoadedChapter) : Part

    /** After the last page. */
    class End(val chapter: LoadedChapter) : Part

    /** After the last page that is here, while the others are on their way. */
    class Arriving(val chapter: LoadedChapter) : Part
}

/** Where a strip is and how large it is shown. All movement goes through here. */
@Stable
class StripState(private val scope: CoroutineScope, private val decay: DecayAnimationSpec<Float>, private val panelHeight: Int, private val pullDistance: Float) {
    var parts by mutableStateOf<List<Part>>(emptyList())
        private set
    var layout by mutableStateOf(StripLayout(IntArray(0)))
        private set
    var view by mutableStateOf(IntSize.Zero)
        private set

    /** How wide the strip is before it is made larger. */
    var width = 0
        private set

    /** The place in the strip at the top edge of the screen. */
    var offset by mutableDoubleStateOf(0.0)
        private set
    var zoom by mutableFloatStateOf(1f)
        private set

    /** Where the left edge of the strip is on the screen. */
    var left by mutableFloatStateOf(0f)
        private set

    /** How far the strip was pulled past its end. */
    var pull by mutableFloatStateOf(0f)
        private set

    val isPulledFar: Boolean get() = pull >= pullDistance
    var forward by mutableStateOf(true)
        private set

    private val panels = IdentityHashMap<Part, Int>()
    private var sections: List<Pair<LoadedChapter, IntRange>> = emptyList()

    /** Where the strip should be. It holds until someone moves it, because panels further up may still turn out higher. */
    private var wish: Pair<LoadedChapter, Place>? = null
    private var movement: Job? = null

    private val visibleHeight: Double get() = view.height / zoom.toDouble()
    val lowest: Double get() = (layout.height - visibleHeight).coerceAtLeast(0.0)
    val isAtEnd: Boolean get() = offset >= lowest - 0.5

    // What is in it

    fun show(list: List<Part>) {
        val old = parts
        // What was there already stays the same part, so that nothing has to be measured again.
        val known = old.filterIsInstance<Part.OfPage>().associateByTo(IdentityHashMap()) { it.page }
        val coming = old.lastOrNull() as? Part.Arriving
        val new = list.map { part ->
            when (part) {
                is Part.OfPage -> known[part.page] ?: part
                is Part.Arriving -> coming?.takeIf { it.chapter === part.chapter } ?: part
                else -> part
            }
        }
        parts = new
        var from = 0
        sections = buildList {
            while (from < new.size) {
                val page = (new[from] as? Part.OfPage)?.page
                if (page == null) {
                    from++
                    continue
                }
                var to = from
                while (to + 1 < new.size && (new[to + 1] as? Part.OfPage)?.page?.chapter === page.chapter) to++
                add(page.chapter to from..to)
                from = to + 1
            }
        }
        // Somebody came back to a page that was here already, and sees it. From now on nothing moves because of what comes after it.
        wish?.let { (chapter, place) -> if (view.height > 0 && old.any { it is Part.OfPage && it.page.chapter === chapter && it.page.index == place.page && !it.page.isLate }) wish = null }
        if (old.firstOrNull().sameChapterAs(new.firstOrNull())) layOut(old) else {
            // Another chapter. What was measured of the last one is of no use.
            panels.clear()
            layout = StripLayout(IntArray(new.size) { heightOf(new[it]) })
            offset = 0.0
        }
        fulfil()
    }

    private fun Part?.sameChapterAs(other: Part?) = this is Part.OfPage && other is Part.OfPage && page.chapter === other.page.chapter

    fun resize(view: IntSize, width: Int) {
        if (view == this.view && width == this.width) return
        val kept = wish ?: place()
        this.view = view
        this.width = width
        zoom = 1f
        left = (view.width - width) / 2f
        panels.clear()
        layout = StripLayout(IntArray(parts.size) { heightOf(parts[it]) })
        wish = kept
        fulfil()
    }

    /** A panel was laid out and is as high as it turned out to be. */
    fun measured(part: Part, height: Int) {
        if (panels[part] == height) return
        panels[part] = height
        layOut()
        fulfil()
    }

    /** The size of a page became known, or it turned out to be broken. */
    fun pageChanged() = layOut()

    private fun heightOf(part: Part): Int {
        val size = (part as? Part.OfPage)?.page?.note?.size
        return if (size != null && width > 0) shownHeight(size, width) else panels[part] ?: panelHeight
    }

    /** Lays everything out again, and keeps what is in the middle of the screen where it is. [before] is what was there until now. */
    private fun layOut(before: List<Part> = parts) {
        val old = layout
        val new = StripLayout(IntArray(parts.size) { heightOf(parts[it]) })
        if (old.count > 0 && new.count > 0 && view.height > 0) {
            val middle = offset + visibleHeight / 2
            val part = old.at(middle).coerceAtMost(new.count - 1)
            val inside = middle - old.top(part)
            // Pages that have come begin where it said that they were on their way.
            val announced = before.getOrNull(part).let { it is Part.Arriving || it is Part.OfPage && it.page.isLate }
            val isInstead = announced && parts[part] !== before[part]
            val moved = if (isInstead || old.heightOf(part) == new.heightOf(part) || old.heightOf(part) == 0) inside else inside / old.heightOf(part) * new.heightOf(part)
            layout = new
            // At the very top, new things below it change nothing.
            if (offset > 0) offset = (new.top(part) + moved - visibleHeight / 2).coerceIn(0.0, lowest)
        } else {
            layout = new
        }
    }

    // Where the reader is

    /** The chapter that takes up the middle of the screen. */
    fun chapterInView(): LoadedChapter? {
        if (layout.count == 0) return null
        val part = layout.at(offset + visibleHeight / 2)
        return sections.lastOrNull { it.second.first <= part }?.first ?: sections.firstOrNull()?.first
    }

    /** As if nothing were made larger, so that a place is the same with and without zoom. */
    private val plainOffset: Double get() = if (zoom == 1f) offset else offset + visibleHeight / 2 - view.height / 2.0

    private fun section(chapter: LoadedChapter): Section? =
        sections.firstOrNull { it.first === chapter }?.second?.let { Section(layout, it.first, it.last - it.first + 1, view.height) }

    fun progress(chapter: LoadedChapter): Double = section(chapter)?.progress(plainOffset) ?: 0.0

    /** The last page was on the screen down to its end. Not as long as something of the chapter is on its way. */
    fun hasSeenEnd(chapter: LoadedChapter): Boolean {
        val section = section(chapter) ?: return false
        if (parts.any { it is Part.Arriving && it.chapter === chapter }) return false
        return offset + visibleHeight >= section.bottom - 1
    }

    /** True as long as the place that somebody comes back to isn't here yet. Until then, nothing of this is where they were. */
    val isShortOfPlace: Boolean get() = wish?.let { (chapter, place) -> chapter.isArriving && place.page >= chapter.pages.size } == true

    fun place(): Pair<LoadedChapter, Place>? {
        val chapter = chapterInView() ?: return null
        return section(chapter)?.let { chapter to it.place(plainOffset) }
    }

    /** The page that the middle of the screen is on, counted from 0. */
    fun pageInView(): Page? {
        if (layout.count == 0) return null
        val middle = layout.at(offset + visibleHeight / 2)
        return (parts.getOrNull(middle) as? Part.OfPage)?.page ?: (parts.take(middle).lastOrNull { it is Part.OfPage } as? Part.OfPage)?.page
    }

    // Going somewhere

    fun goTo(chapter: LoadedChapter, place: Place) {
        stop()
        zoom = 1f
        left = (view.width - width) / 2f
        wish = chapter to place
        fulfil()
    }

    private fun fulfil() {
        val (chapter, place) = wish ?: return
        if (view.height == 0) return
        val section = section(chapter) ?: return
        offset = section.offset(place).coerceIn(0.0, lowest)
    }

    fun goTo(chapter: LoadedChapter, progress: Double) {
        stop()
        wish = null
        val section = section(chapter) ?: return
        offset = (section.offset(progress) + (view.height - visibleHeight) / 2).coerceIn(0.0, lowest)
    }

    /** Moves the strip by [delta] pixels of the screen. False when it can't go any further. */
    private fun move(delta: Float): Boolean {
        wish = null
        if (delta != 0f) forward = delta > 0
        val to = offset + delta / zoom
        offset = to.coerceIn(0.0, lowest)
        return to in 0.0..lowest
    }

    private fun moveSideways(delta: Float): Boolean {
        val to = left + delta
        left = keepIn(to)
        return left == to
    }

    private fun keepIn(left: Float): Float {
        val shown = width * zoom
        return if (shown <= view.width) (view.width - shown) / 2 else left.coerceIn(view.width - shown, 0f)
    }

    /** A finger moved by [by]. */
    fun drag(by: Offset) {
        if (zoom > 1f) moveSideways(by.x)
        var up = -by.y
        if (pull > 0f && up < 0f) {
            // Going back first undoes the pull.
            val back = minOf(pull, -up * PULL_WEIGHT)
            pull -= back
            up += back / PULL_WEIGHT
        }
        if (up == 0f) return
        val room = ((lowest - offset) * zoom).toFloat()
        if (up > room) {
            move(room)
            forward = true
            pull += (up - room) * PULL_WEIGHT
        } else {
            move(up)
        }
    }

    fun letGo(velocity: Velocity) {
        if (pull > 0f) {
            movement = scope.launch { animate(pull, 0f, animationSpec = spring(stiffness = 500f)) { value, _ -> pull = value } }
            return
        }
        movement = scope.launch {
            launch { glide(-velocity.y) { move(it) } }
            if (zoom > 1f) launch { glide(velocity.x) { moveSideways(it) } }
        }
    }

    private suspend fun glide(velocity: Float, step: (Float) -> Boolean) {
        var last = 0f
        AnimationState(0f, velocity).animateDecay(decay) {
            val delta = value - last
            last = value
            if (!step(delta)) cancelAnimation()
        }
    }

    /** Stops whatever is moving. True if something was. */
    fun stop(): Boolean {
        val moving = movement?.isActive == true
        movement?.cancel()
        movement = null
        if (pull > 0f) pull = 0f
        return moving
    }

    /** Down or up by a part of the screen, such as 0.8. */
    fun step(screens: Float) {
        stop()
        val distance = view.height * screens
        movement = scope.launch {
            var last = 0f
            animate(0f, distance, animationSpec = spring(stiffness = 300f, visibilityThreshold = 0.5f)) { value, _ ->
                move(value - last)
                last = value
            }
        }
    }

    /** Moves down by itself, [speed] pixels a second, until a finger or a key stops it or nothing is left. Then it says [onEnd]. */
    fun roll(speed: Float, onEnd: () -> Unit) {
        stop()
        movement = scope.launch {
            try {
                var last = withFrameNanos { it }
                while (true) {
                    val now = withFrameNanos { it }
                    // Whoever comes back after an hour isn't an hour further down.
                    val goesOn = move(speed * (now - last).coerceAtMost(100_000_000) / 1e9f)
                    last = now
                    if (!goesOn) break
                }
            } finally {
                onEnd()
            }
        }
    }

    fun scrollNow(by: Float): Float {
        stop()
        val before = offset
        move(by)
        return ((offset - before) * zoom).toFloat()
    }

    // Larger and smaller

    /** The point under the fingers stays under the fingers. */
    fun zoomBy(factor: Float, around: Offset, pan: Offset = Offset.Zero) {
        if (width == 0) return
        wish = null
        val to = (zoom * factor).coerceIn(1f, LARGEST)
        val y = offset + around.y / zoom
        val x = (around.x - left) / zoom
        zoom = to
        offset = (y - (around.y + pan.y) / to).coerceIn(0.0, lowest)
        left = keepIn(around.x + pan.x - x * to)
    }

    fun toggleZoom(at: Offset) {
        stop()
        val from = zoom
        val to = if (zoom > 1.05f) 1f else if (width < view.width) maxOf(2f, view.width / width.toFloat()) else 2f
        movement = scope.launch {
            animate(from, to, animationSpec = spring(stiffness = 500f, visibilityThreshold = 0.002f)) { value, _ -> zoomBy(value / zoom, at) }
            if (to == 1f) {
                zoom = 1f
                left = keepIn(left)
            }
        }
    }

    // What is on the screen

    fun top(part: Int): Float = place(layout.top(part))
    fun bottom(part: Int): Float = place(layout.bottom(part))

    /** Where a place of the strip is on the screen, in whole pixels, so that neighbors always share an edge. */
    private fun place(y: Long): Float = Math.round((y - offset) * zoom - pull).toFloat()

    fun edge(part: Int, inPart: Int): Float = place(layout.top(part) + inPart)

    fun partsInView(extraScreens: Double = 0.0): IntRange =
        layout.between(offset - extraScreens * visibleHeight, offset + visibleHeight * (1 + extraScreens) + pull)

    /** Changes a few times per screen, whenever other pieces of pages should be read. */
    val wantKey: List<Any>
        get() = listOf((offset / (visibleHeight / 4).coerceAtLeast(1.0)).toInt(), forward, layout, (zoom * 4).toInt())

    /** The pieces on the screen first, then what comes next in the direction of reading, then what was just there. */
    fun wantedTiles(ahead: Double, behind: Double): List<Tile> {
        if (view.height == 0 || layout.count == 0) return emptyList()
        val top = offset
        val bottom = offset + visibleHeight
        val screen = visibleHeight
        val now = tiles(top, bottom)
        val below = tiles(bottom, bottom + screen * if (forward) ahead else behind)
        val above = tiles(top - screen * if (forward) behind else ahead, top).asReversed()
        return (if (forward) now + below + above else now + above + below).distinct()
    }

    private fun tiles(from: Double, to: Double): List<Tile> = buildList {
        for (i in layout.between(from.coerceAtLeast(0.0), to)) {
            val page = (parts[i] as? Part.OfPage)?.page ?: continue
            val size = page.note.size ?: continue
            if (page.file == null) continue
            val shown = layout.heightOf(i)
            val shrink = Pictures.shrinkFor(size, width * zoom.toDouble())
            for (tile in 0 until Tiles.count(size.height)) {
                val rows = Tiles.rows(tile, size.height)
                val start = layout.top(i) + Tiles.edge(rows.first, size.height, shown)
                val end = layout.top(i) + Tiles.edge(rows.last + 1, size.height, shown)
                if (end > from && start < to) add(Tile(page, tile, shrink))
            }
        }
    }

    private companion object {
        const val LARGEST = 4f

        /** Pulling past the end feels heavier than scrolling. */
        const val PULL_WEIGHT = 0.5f
    }
}

