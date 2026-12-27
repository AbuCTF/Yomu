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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

/** A glide is the weight of the page and no decoration, so it is the same for everybody, also for those who have turned animations off or made them faster. */
internal object AsItIs : MotionDurationScale { override val scaleFactor = 1f }

/** Where a strip is and how large it is shown. All movement goes through here. [dp] is how many pixels one of those has. */
@Stable
class StripState(private val scope: CoroutineScope, private val decay: DecayAnimationSpec<Float>, private val panelHeight: Int, private val dp: Float) {
    var parts by mutableStateOf<List<Part>>(emptyList())
        private set
    var layout by mutableStateOf(StripLayout(IntArray(0)))
        private set
    var view by mutableStateOf(IntSize.Zero)
        private set

    /** How wide the strip is before it is made larger. */
    var width = 0
        private set

    /** What a camera takes away of the screen at its top. The first panel begins below it. */
    private var head = 0

    /** The place in the strip at the top edge of the screen. */
    var offset by mutableDoubleStateOf(0.0)
        private set

    /** How many screens it has moved down so far, and below 0 for up. A jump isn't in it, nor what only keeps the page in its place when something comes in above. */
    var moved = 0.0
        private set
    var zoom by mutableFloatStateOf(1f)
        private set

    /** Where the left edge of the strip is on the screen. */
    var left by mutableFloatStateOf(0f)
        private set

    /** How far the strip is past one of its ends, and below 0 if that is the upper one. */
    var pull by mutableFloatStateOf(0f)
        private set

    /** What a finger has done for that. The strip follows it with more and more weight. */
    private var pulled = 0f

    /** There is a chapter after this one, and somebody can pull it up. */
    var mayPull = false

    /** The finger came down when the strip was at its end already. Only then a pull is meant. */
    private var isMeant = false

    /** Letting go now opens the next chapter. A glide that ends here never does. */
    val isPulledFar: Boolean get() = pull >= FAR * dp && isMeant
    var forward by mutableStateOf(true)
        private set

    /** It moves by itself, or will as soon as the finger is gone that holds it. */
    var isRolling by mutableStateOf(false)
        private set

    private val panels = IdentityHashMap<Part, Int>()
    private var sections: List<Pair<LoadedChapter, IntRange>> = emptyList()

    /** Where the strip should be. It holds until someone moves it, because panels further up may still turn out higher. */
    private var wish by mutableStateOf<Wish?>(null)

    /** [isTop] if its page begins at the top of the screen, and not where the eye is in that part of the chapter. */
    private data class Wish(val chapter: LoadedChapter, val place: Place, val isTop: Boolean = false) {
        /** The chapter can have fewer pages now than when somebody left it. Then the last one is nearest to where they were. */
        fun within(): Wish = if (place.page >= chapter.count && chapter.count > chapter.pages.size) copy(place = Place(chapter.count - 1, place.inPage)) else this
    }

    /** How far somebody has moved within the panel that says that their page is coming. With large text it can be higher than the screen. */
    private var into = 0.0

    /** The same for somebody who looks at what comes after a chapter, where it has no place: what is at the lower edge of the screen, and how far down in it that is. */
    private var foot: Pair<Part, Double>? = null
    private var movement: Job? = null

    /** Where the presses of a key lead that it is still on its way for. */
    private var target: Double? = null

    /** Pixels in a second, below 0 on the way up. */
    private var speed = 0f

    private val visibleHeight: Double get() = view.height / zoom.toDouble()
    private val highest: Double get() = -head / zoom.toDouble()

    val lowest: Double get() = (layout.height - visibleHeight).coerceAtLeast(highest)
    val isAtEnd: Boolean get() = offset >= lowest - 0.5

    // What is in it

    fun show(list: List<Part>) {
        var old = parts
        // What was there already stays the same part, so that nothing has to be measured again.
        val known = old.filterIsInstance<Part.OfPage>().associateByTo(IdentityHashMap()) { it.page }
        val new = list.map { part ->
            when (part) {
                is Part.OfPage -> known[part.page] ?: part
                is Part.Arriving -> old.firstOrNull { it is Part.Arriving && it.chapter === part.chapter } ?: part
                is Part.End -> old.firstOrNull { it is Part.End && it.chapter === part.chapter } ?: part
                is Part.Divider -> old.firstOrNull { it is Part.Divider && it.next === part.next } ?: part
            }
        }
        // Chapters go and come above, and nothing on the screen moves because of it. They are compared by chapter, because a late first page is another part once it is here.
        val before = layout
        val gone = old.indexOfFirst { it.sameChapterAs(new.firstOrNull()) }
        val come = if (gone < 0) new.indexOfFirst { it.sameChapterAs(old.firstOrNull()) } else 0
        if (gone > 0 && before.count == old.size) {
            old = old.drop(gone)
            layout = StripLayout(IntArray(old.size) { before.heightOf(it + gone) })
            shift(-before.top(gone))
        } else if (come > 0 && before.count == old.size) {
            old = new.take(come) + old
            layout = StripLayout(IntArray(old.size) { if (it < come) heightOf(old[it]) else before.heightOf(it - come) })
            shift(layout.top(come))
            // Whoever pulls at the upper end has something above it now.
            if (pull < 0) keepPull()
        }
        parts = new
        // The page that was announced there has come, and whoever waited for it sees where it begins.
        if (foot?.first is Part.Arriving && new.size > old.size) foot = null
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
        wish = wish?.within()
        // Somebody came back to a page that was here already, and sees it. From now on nothing moves because of what comes after it.
        wish?.let { (chapter, place) -> if (view.height > 0 && old.any { it is Part.OfPage && it.page.chapter === chapter && it.page.index == place.page && !it.page.isLate }) wish = null }
        if (old.firstOrNull().sameChapterAs(new.firstOrNull())) layOut(old) else {
            // Another chapter. What was measured of the last one is of no use.
            panels.clear()
            layout = StripLayout(IntArray(new.size) { heightOf(new[it]) })
            offset = highest
            target = null
        }
        fulfil()
        // The same at the lower end.
        if (pull > 0 && wish == null && foot == null && lowest > offset + 0.5) keepPull()
        // A line between two chapters knows the next one with all its pages, so what has gone isn't kept.
        panels.keys.retainAll(new.toHashSet())
    }

    /** Everything is this much further down in the strip, and at the same place on the screen. */
    private fun shift(by: Long) {
        offset += by
        target = target?.plus(by)
    }

    /** What was pulled past an end stays where it is, because that isn't the end any more. Whatever moves the strip goes on, and only what would bring it back stops. */
    private fun keepPull() {
        back?.cancel()
        back = null
        offset = (offset + pull / zoom).coerceIn(highest, lowest)
        pull = 0f
        pulled = 0f
    }

    private fun Part?.sameChapterAs(other: Part?) = this is Part.OfPage && other is Part.OfPage && page.chapter === other.page.chapter

    fun resize(view: IntSize, width: Int, head: Int = 0) {
        if (view == this.view && width == this.width && head == this.head) return
        val below = foot ?: if (wish == null) footOfScreen() else null
        val kept = if (below == null) wish ?: place()?.let { (chapter, place) -> Wish(chapter, place) } else null
        this.view = view
        this.width = width
        this.head = head
        zoom = 1f
        left = (view.width - width) / 2f
        target = null
        panels.clear()
        layout = StripLayout(IntArray(parts.size) { heightOf(parts[it]) })
        wish = kept
        into = 0.0
        foot = below
        fulfil()
    }

    /** What is at the lower edge once the last page has left it. Null in the middle of a chapter, and as long as nobody has moved. */
    private fun footOfScreen(): Pair<Part, Double>? {
        if (view.height == 0 || layout.count == 0) return null
        val section = chapterInView()?.let(::section) ?: return null
        val edge = plainOffset + view.height
        if (plainOffset <= startOf(section) + 0.5 || edge <= section.bottom + 0.5) return null
        val i = layout.at(edge - 0.001)
        return parts[i] to ((edge - layout.top(i)) / layout.heightOf(i).coerceAtLeast(1)).coerceAtMost(1.0)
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
        val page = (part as? Part.OfPage)?.page
        val size = page?.note?.size
        return if (size != null && width > 0) shownHeight(size, width) else if (page?.isInGap == true) 0 else panels[part] ?: panelHeight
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
            // A picture gets larger as a whole. A card grows and shrinks at its lower end, and what somebody reads on it stays there. What was a high page until now can be a card that ends above their eyes.
            val isCard = (parts[part] as? Part.OfPage)?.let { it.page.note.size == null && inside <= new.heightOf(part) } != false
            val moved = if (isInstead || isCard || old.heightOf(part) == new.heightOf(part) || old.heightOf(part) == 0) inside else inside / old.heightOf(part) * new.heightOf(part)
            layout = new
            // At the very top, new things below it change nothing.
            if (offset > highest) {
                val was = offset
                offset = (new.top(part) + moved - visibleHeight / 2).coerceIn(highest, lowest)
                target = target?.plus(offset - was)
            }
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

    fun progress(chapter: LoadedChapter): Double {
        val section = section(chapter) ?: return 0.0
        return if (chapter.hasLate) section.place(plainOffset).let { (it.page + it.inPage) / section.pages } else section.progress(plainOffset)
    }

    /** The other way round. As long as one card stands for many pages, only their number says how far down a place is, and not how high they are. */
    private fun Section.offsetIn(chapter: LoadedChapter, progress: Double): Double =
        // The slider only knows a place to a few digits, and the start of a page isn't the end of the one before it.
        if (chapter.hasLate) (progress.coerceIn(0.0, 1.0) * pages + 1e-4).let { at -> at.toInt().coerceAtMost(pages - 1).let { offset(Place(it, (at - it).coerceAtMost(1.0))) } } else offset(progress)

    private val LoadedChapter.hasLate: Boolean get() = isArriving && pages.any { it.isLate }

    /** The last page was on the screen down to its end. Not as long as something of the chapter is on its way. */
    fun hasSeenEnd(chapter: LoadedChapter): Boolean {
        val section = section(chapter) ?: return false
        if (parts.any { it is Part.Arriving && it.chapter === chapter }) return false
        return offset + visibleHeight >= section.bottom - 1
    }

    /** How many screens there are from the top edge of the screen down to that of this chapter, and below 0 if it is above. Null as long as the chapter isn't in here. Like the next two it is the same however large the strip is shown. */
    fun screensTo(chapter: LoadedChapter): Double? = if (view.height == 0) null else section(chapter)?.let { (it.top - plainOffset) / view.height }

    /** How many screens there are between the top edge of this chapter and that of the screen. */
    fun screensInto(chapter: LoadedChapter): Double = screensTo(chapter)?.let { -it } ?: 0.0

    /** How many screens of this chapter are still to come. */
    fun screensLeft(chapter: LoadedChapter): Double = if (view.height == 0) Double.MAX_VALUE else section(chapter)?.let { (it.bottom - plainOffset) / view.height - 1 } ?: Double.MAX_VALUE

    /** What stands between two chapters or after the last one, as far as it is on the screen. */
    fun endsInView(): List<Part> = if (layout.count == parts.size) partsInView().mapNotNull { i -> parts.getOrNull(i)?.takeIf { it is Part.End || it is Part.Divider } } else emptyList()

    /** True as long as the place that somebody comes back to isn't here yet. Until then, nothing of this is where they were. */
    val isShortOfPlace: Boolean get() = awaited != null

    /** The page that somebody comes back to and that isn't in here yet, counted from 0. */
    val awaited: Int? get() = wish?.place?.page?.takeIf { awaitedPart != null }

    /** Which part says that this page is coming: the last one, or a card that stands for pages in between. */
    private val awaitedPart: Int?
        get() {
            val (chapter, place) = wish ?: return null
            val own = sections.firstOrNull { it.first === chapter }?.second
            var i = (own?.first ?: parts.size) + place.page
            if (own == null || i > own.last) return parts.lastIndex.takeIf { (parts.lastOrNull() as? Part.Arriving)?.chapter === chapter }
            if ((parts[i] as? Part.OfPage)?.page?.isLate != true) return null
            while (i > own.first && (parts[i] as Part.OfPage).page.isInGap) i--
            return i
        }

    /** The place that somebody waits for, as long as its page isn't here. */
    val awaitedPlace: Place? get() = wish?.place?.takeIf { isShortOfPlace }

    /** How much of all its pages is above the middle of the screen. Whoever still waits for their page is there, and not at the end of the last one that is here. */
    fun partOf(chapter: LoadedChapter): Double = awaitedPlace?.let { (it.page + it.inPage) / chapter.count } ?: (progress(chapter) * chapter.here)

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

    /** With [isTop] the page begins at the top of the screen. */
    fun goTo(chapter: LoadedChapter, place: Place, isTop: Boolean = false) {
        stop()
        zoom = 1f
        left = (view.width - width) / 2f
        wish = Wish(chapter, place, isTop).within()
        into = 0.0
        foot = null
        fulfil()
    }

    private fun fulfil() {
        if (view.height == 0) return
        val was = offset
        findPlace()
        // A step that is still on its way goes on from there.
        target = target?.plus(offset - was)
    }

    private fun findPlace() {
        foot?.let { (part, inPart) ->
            val i = parts.indexOf(part)
            if (i >= 0) offset = (layout.top(i) + inPart * layout.heightOf(i) - view.height).coerceIn(highest, lowest)
        }
        val (chapter, place, isTop) = wish ?: return
        val section = section(chapter) ?: return
        offset = when {
            // What says that the page is coming, after the last one that is here.
            isShortOfPlace -> layout.top(awaitedPart!!) + into
            place == Place.Start || isTop -> startOf(section, place.page)
            else -> section.offset(place)
        }.coerceIn(highest, lowest)
    }

    /** Just below the camera. */
    private fun startOf(section: Section, page: Int = 0): Double = layout.top(section.first + page.coerceIn(0, section.pages - 1)) + highest

    fun goTo(chapter: LoadedChapter, progress: Double) {
        stop()
        wish = null
        foot = null
        val section = section(chapter) ?: return
        offset = (if (progress <= 0) startOf(section) else section.offsetIn(chapter, progress) + (view.height - visibleHeight) / 2).coerceIn(highest, lowest)
    }

    /** Moves the strip by [delta] pixels of the screen. False when it can't go any further. */
    private fun move(delta: Float): Boolean {
        val to = offset + delta / zoom
        val next = to.coerceIn(highest, lowest)
        // Whoever only moves on the panel of the page that is coming still waits for it, and so does whoever pulls at its end.
        val panel = awaitedPart
        val top = panel?.let(layout::top)?.toDouble()
        if (top == null || next < minOf(top, lowest) || panel < parts.lastIndex && next + visibleHeight / 2 > top + layout.heightOf(panel)) wish = null else into = (next - top).coerceAtLeast(0.0)
        foot = null
        if (delta != 0f) forward = delta > 0
        if (view.height > 0) moved += (next - offset) / view.height
        offset = next
        return to in highest..lowest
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

    /**
     * A finger has come down. It stops everything, and this says how fast that was. With [asksForMore] it is where a tap moves the strip
     * on: then a step that is still on its way goes on, and the tap adds the next one.
     */
    fun touch(asksForMore: Boolean = false): Float {
        if (asksForMore && target != null) return 0f
        onRaced = onTouch()
        // While it rolls, a touch anywhere is a tap.
        val was = if (movement?.isActive == true && !isRolling) abs(speed) else 0f
        movement?.cancel()
        movement = null
        target = null
        speed = 0f
        isMeant = mayPull && offset >= lowest - 24 * dp / zoom
        // Whatever was springing back stays under the finger.
        pulled = when {
            pull == 0f -> 0f
            isMeant && pull > 0 -> pull * 2
            else -> -sign(pull) * GIVE_WEIGHT * dp * ln(1 - (abs(pull) / (GIVE * dp)).coerceAtMost(0.99f))
        }
        return was
    }

    /** A finger moved by [by]. */
    fun drag(by: Offset) {
        if (target != null) touch()
        if (zoom > 1f) moveSideways(by.x)
        var up = -by.y
        if (pulled != 0f && sign(up) != sign(pulled)) {
            // Going back first undoes the pull.
            val back = minOf(abs(pulled), abs(up)) * sign(pulled)
            pulled -= back
            up += back
        }
        if (up != 0f) {
            val room = ((if (up > 0) lowest - offset else highest - offset) * zoom).toFloat()
            if (abs(up) > abs(room)) {
                move(room)
                forward = up > 0
                pulled += up - room
            } else move(up)
        }
        // The next chapter comes up at half the speed of the finger. Any other end only gives a little.
        pull = if (isMeant && pulled > 0) pulled / 2 else sign(pulled) * GIVE * dp * (1 - exp(-abs(pulled) / (GIVE_WEIGHT * dp)))
    }

    fun letGo(velocity: Velocity) {
        // Nothing took the step over that was on its way when the finger came down.
        if (target != null) return
        moves {
            // Two fingers that came back to nearly the usual size meant exactly that.
            if (zoom > 1f && zoom < 1.1f) zoomTo(1f, Offset(view.width / 2f, view.height / 2f)) else {
                if (zoom > 1f) launch { glide(velocity.x) { moveSideways(it) } }
                if (pull != 0f) giveBack() else {
                    var way = 0f
                    val hasRaced = onRaced
                    isGliding = true
                    try {
                        val hit = glide(-velocity.y) {
                            way += abs(it)
                            move(it)
                        }
                        if (hit != 0f) giveBack(hit / 5)
                    } finally {
                        isGliding = false
                        if (way > 5 * view.height) hasRaced()
                    }
                }
            }
        }
    }

    /** A finger has come down, and has not moved anything yet. The answer is for when its stroke goes past more than five screens, because nobody has read those. */
    var onTouch: () -> () -> Unit = { {} }
    private var onRaced: () -> Unit = {}

    /** It moves on after a stroke, and nobody knows yet how far. */
    var isGliding = false
        private set

    /** One movement takes the place of the last one. If it was rolling, it goes on with that a moment after the finger has gone, or after the movement if that takes longer. */
    private fun moves(block: suspend CoroutineScope.() -> Unit) {
        movement?.cancel()
        movement = scope.launch {
            coroutineScope {
                if (isRolling) launch { delay(600) }
                block()
            }
            if (isRolling) rollOn()
        }
    }

    /** Whatever is past an end comes back, or goes there first with [speed] and then comes back. */
    private suspend fun giveBack(speed: Float = 0f) = coroutineScope {
        pulled = 0f
        val most = 24 * dp
        back = launch { animate(pull, 0f, speed, spring(stiffness = 500f)) { value, _ -> pull = if (speed == 0f) value else value.coerceIn(-most, most) } }
    }

    /** Apart from the rest of a movement, because there may be nothing left to come back from, see [keepPull]. */
    private var back: Job? = null

    /** Gets slower by itself. The answer is how fast it still was when it came to an end, or 0. */
    private suspend fun glide(from: Float, step: (Float) -> Boolean): Float {
        var last = 0f
        var hit = 0f
        withContext(AsItIs) {
            AnimationState(0f, from).animateDecay(decay) {
                val delta = value - last
                last = value
                speed = velocity
                if (!step(delta)) {
                    hit = velocity
                    cancelAnimation()
                }
            }
        }
        speed = 0f
        return hit
    }

    /** Stops whatever is moving. */
    fun stop() {
        movement?.cancel()
        movement = null
        target = null
        speed = 0f
        pulled = 0f
        pull = 0f
        isRolling = false
    }

    /**
     * Down or up by a part of the screen, such as 0.8. Presses that come while it is still on its way add up. The first one after the
     * last page brings all of the end. False if there is nothing left in this direction, and nothing on its way there.
     */
    fun step(screens: Float): Boolean {
        val isDown = screens > 0
        val from = target?.takeIf { (it > offset) == isDown } ?: offset
        if (if (isDown) from >= lowest - 0.5 else from <= highest + 0.5) return abs(from - offset) > visibleHeight / 10
        val isEndNext = isDown && parts.last() !is Part.OfPage && from + visibleHeight >= layout.top(parts.lastIndex) - 1
        goOnTo(if (isEndNext) lowest else (from + visibleHeight * screens).coerceIn(highest, lowest), speed)
        return true
    }

    private fun goOnTo(to: Double, from: Float) {
        pulled = 0f
        pull = 0f
        target = to
        moves {
            var last = 0f
            animate(0f, ((to - offset) * zoom).toFloat(), from, spring(stiffness = 400f, visibilityThreshold = 0.5f)) { value, now ->
                speed = now
                move(value - last)
                last = value
            }
            // Something above it can have turned out higher in the meantime.
            target?.let { offset = it.coerceIn(highest, lowest) }
            target = null
            speed = 0f
        }
    }

    /** On into the next chapter, which was put below this one just now, as fast as the finger was, until that one begins at the top of the screen. */
    fun goOnInto(chapter: LoadedChapter, velocity: Float = 0f) {
        val section = section(chapter) ?: return
        // What the finger has pulled up already stays where it is.
        offset += pull / zoom
        goOnTo(startOf(section).coerceIn(highest, lowest), velocity)
    }

    /** A key is held: evenly down or up, until [letGoOfKey]. Never into another chapter. */
    fun holdKey(down: Boolean) {
        if (heldKey == down) return
        heldKey = down
        target = null
        moves { cruise(faster = 200, slower = { 200 }) { if (heldKey == down) (if (down) HELD else -HELD) * dp else 0f } }
    }

    fun letGoOfKey() {
        heldKey = null
    }

    private var heldKey: Boolean? = null

    // By itself

    /** How far it rolls in a second, in dp. */
    private var rollSpeed = 0f

    /** 0 while it goes on, or in how many ms it comes to rest. */
    private var rollEnds by mutableIntStateOf(0)

    /** Nothing is left but a page that is still on its way. */
    private val isAtArriving: Boolean get() = isAtEnd && parts.lastOrNull() is Part.Arriving

    /** The page whose missing rows the lower edge of the screen has come to, or will after [more] pixels. Whoever has got past them reads on below. */
    private fun shortOf(more: Double): Page? {
        if (layout.count == 0) return null
        val low = offset + visibleHeight
        return (layout.at(low)..layout.at(low + more)).firstNotNullOfOrNull { i ->
            (parts[i] as? Part.OfPage)?.takeIf { it.page.isPart && low + more >= layout.bottom(i) - restOf(it) && !isPassedOver(it.page) }?.page
        }
    }

    /** Nobody waits for rows that nobody brings, and not for those that can't come now if there is more to read below. */
    private fun isPassedOver(page: Page): Boolean = page.chapter.run { isStopped || isHeldUp && pages.drop(page.index + 1).any { it.file != null } }

    /** The page that it waits for while it moves by itself. */
    val heldBy: Page? get() = if (isRolling) shortOf(0.0) else null

    /** It has moved by itself to the end of everything, and [onRollEnd] says whether it goes on. */
    var isAtRollEnd by mutableStateOf(false)
        private set

    /** Asked at the end of everything. It can take its time, and says whether there is more below by now. */
    var onRollEnd: suspend () -> Boolean = { false }

    /** Moves down by itself, [speed] dp in a second, until a tap ends it or nothing is left. A finger only holds it, and so does a page that is still on its way. */
    fun roll(speed: Float) {
        stop()
        rollSpeed = speed
        rollEnds = 0
        onRest = null
        isRolling = true
        movement = scope.launch { rollOn() }
    }

    /** Comes to rest slowly, and doesn't go on. Then there is [then]. */
    fun endRoll(then: () -> Unit) {
        if (!isRolling) return
        rollEnds = 600
        onRest = then
    }

    private var onRest: (() -> Unit)? = null

    /** For a second, so that somebody sees how fast [speed] is. */
    fun tryRoll(speed: Float) {
        stop()
        movement = scope.launch {
            var isOver = false
            launch {
                delay(1000)
                isOver = true
            }
            cruise(faster = 400, slower = { 200 }) { if (isOver) 0f else speed * dp }
        }
    }

    private suspend fun rollOn() {
        // The rest of a page comes in many small pieces. It goes on once there is something to read, and not with each of them.
        var more = 0.0
        do {
            snapshotFlow { rollEnds == 0 && (isAtArriving || shortOf(more) != null) }.first { !it }
            cruise(faster = 400, slower = { rollEnds }) { if (rollEnds == 0 && shortOf(0.0) == null) rollSpeed * dp else 0f }
            more = visibleHeight / 2
        } while (rollEnds == 0 && (!isAtEnd || isAtArriving || goesFurther()))
        isRolling = false
        onRest?.invoke()
        onRest = null
    }

    /** What [onRollEnd] says, or that it ends here once nobody has touched the phone for too long. */
    private suspend fun goesFurther(): Boolean {
        isAtRollEnd = true
        try {
            return merge(flow { emit(onRollEnd()) }, snapshotFlow { rollEnds != 0 }.filter { it }.map { false }).first()
        } finally {
            isAtRollEnd = false
        }
    }

    /**
     * Moves evenly, so many pixels in a second as [goal] says, which is asked with every frame. All frames get the same whole number of
     * pixels, or thin lines would shimmer. It ends once the goal is 0 and reached, or when nothing is left.
     */
    private suspend fun cruise(faster: Int, slower: () -> Int, goal: () -> Float) {
        val times = ArrayDeque<Long>()
        var last = withFrameNanos { it }
        var passed = 0L
        var full = goal()
        var part = if (full == 0f) 0f else (speed / full).coerceIn(0f, 1f)
        while (true) {
            val now = withFrameNanos { it }
            // Whoever comes back after an hour isn't an hour further down.
            val since = (now - last).coerceIn(1, 100_000_000)
            last = now
            passed += since
            times += since
            if (times.size > 8) times.removeFirst()
            // What the display says of itself is not always how often it really draws. Above 75 times in a second only every second one moves
            // it, or the slower ones of the five speeds would all be one pixel each time.
            val frame = times.sorted()[times.size / 2]
            val turn = if (frame < 1_000_000_000 / 75) 2 * frame else frame
            if (passed < turn - frame / 2) continue
            val wanted = goal()
            if (wanted != 0f) full = wanted
            part = if (wanted != 0f) minOf(1f, part + passed / 1e6f / faster) else maxOf(0f, part - passed / 1e6f / slower().coerceAtLeast(1))
            speed = full * part
            if (part == 0f && wanted == 0f) break
            val even = Math.round(abs(full) * turn / 1e9f).coerceAtLeast(1) * Math.round(passed / turn.toFloat()).coerceAtLeast(1)
            if (!move(if (part < 1f) speed * passed / 1e9f else sign(full) * even)) break
            passed = 0
        }
        speed = 0f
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
        // There is nothing to look at more closely while somebody waits for their page.
        if (width == 0 || isShortOfPlace) return
        wish = null
        foot = null
        target = null
        val to = (zoom * factor).coerceIn(1f, LARGEST)
        val y = offset + around.y / zoom
        val x = (around.x - left) / zoom
        zoom = to
        offset = (y - (around.y + pan.y) / to).coerceIn(highest, lowest)
        left = keepIn(around.x + pan.x - x * to)
    }

    fun toggleZoom(at: Offset) {
        stop()
        val to = if (zoom > 1.05f) 1f else if (width < view.width) maxOf(2f, view.width / width.toFloat()) else 2f
        movement = scope.launch { zoomTo(to, at) }
    }

    private suspend fun zoomTo(to: Float, at: Offset) {
        animate(zoom, to, animationSpec = spring(stiffness = 500f, visibilityThreshold = 0.002f)) { value, _ -> zoomBy(value / zoom, at) }
        if (to == 1f) {
            zoom = 1f
            left = keepIn(left)
        }
    }

    // What is on the screen

    fun top(part: Int): Float = place(layout.top(part))
    fun bottom(part: Int): Float = place(layout.bottom(part))

    /** How high the lower part of a page is that isn't here yet. */
    fun restOf(part: Part.OfPage): Int {
        val size = part.page.note.size?.takeIf { part.page.isPart } ?: return 0
        val high = shownHeight(size, width)
        return high - Tiles.edge(part.page.rows.coerceAtMost(size.height), size.height, high)
    }

    /** Where a place of the strip is on the screen, in whole pixels, so that neighbors always share an edge. */
    private fun place(y: Long): Float = Math.round((y - offset) * zoom - pull).toFloat()

    fun edge(part: Int, inPart: Int): Float = place(layout.top(part) + inPart)

    /**
     * Where a small picture begins that has only room for [high] of a screen, for the place [progress] of [chapter]. At the start of it
     * that is the upper part of the screen, at the end the lower one, and in between what is in the middle.
     */
    fun topOfSmall(chapter: LoadedChapter, progress: Double, high: Double): Double =
        section(chapter)?.let { it.offsetIn(chapter, progress) + (view.height - high) * progress.coerceIn(0.0, 1.0) } ?: 0.0

    /** The page in the middle of the screen, if somebody were at [progress] of [chapter]. */
    fun pageAt(chapter: LoadedChapter, progress: Double): Page? =
        section(chapter)?.let { (parts.getOrNull(layout.at(it.offsetIn(chapter, progress) + view.height / 2.0).coerceIn(it.first, it.first + it.pages - 1)) as? Part.OfPage)?.page }

    /** A finger on the slider rests at this place of this chapter. */
    var sought by mutableStateOf<Pair<LoadedChapter, Double>?>(null)

    fun partsInView(extraScreens: Double = 0.0): IntRange =
        layout.between(offset - extraScreens * visibleHeight, offset + visibleHeight * (1 + extraScreens) + maxOf(pull, 0f) / zoom)

    /**
     * The page at the height [y] of the screen, where a finger rests, or the one in its middle, and what else of its chapter is to be seen. Null if there is something else, and as
     * long as it moves by itself. Under a finger a key can have moved it on, and then that finger rests on something else than it came down on.
     */
    internal fun picked(y: Float? = null): Picked? {
        if (isRolling || y != null && movement?.isActive == true || layout.count != parts.size || view.height == 0) return null
        val page = (if (y == null) pageInView() else (parts.getOrNull(layout.at(offset + (y + pull) / zoom)) as? Part.OfPage)?.page)?.takeIf { it.file != null && it.note.size != null && !it.isPart } ?: return null
        return Picked(page, partsInView().mapNotNull { i ->
            (parts.getOrNull(i) as? Part.OfPage)?.page?.takeIf { it.chapter === page.chapter }?.let { seenOf(it, left, top(i), left + width * zoom, bottom(i), view) }
        })
    }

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

    /** The pieces for a small picture at [progress] of [chapter], [scale] times as wide as the strip. */
    fun smallTiles(chapter: LoadedChapter, progress: Double, high: Double, scale: Float): List<Tile> = topOfSmall(chapter, progress, high).let { tiles(it, it + high, scale) }

    /** The pieces of the page that somebody waits for, once its chapter has it. Nothing until then. */
    fun awaitedTiles(): List<Tile> = wish?.takeIf { isShortOfPlace && it.place.page < it.chapter.pages.size }?.let { (chapter, place, isTop) -> tilesOf(chapter, place, 1.0, isTop) }.orEmpty()

    /** The first pieces that a chapter needs that isn't in here yet, so many [screens] from [place] on. For [isTop] see [goTo]. */
    fun tilesOf(chapter: LoadedChapter, place: Place, screens: Double, isTop: Boolean = false): List<Tile> {
        if (view.height == 0 || chapter.pages.isEmpty()) return emptyList()
        val alone = StripLayout(IntArray(chapter.pages.size) { i -> chapter.pages[i].note.size?.let { shownHeight(it, width) } ?: panelHeight })
        val from = if (isTop) alone.top(place.page).toDouble() else Section(alone, 0, alone.count, view.height).offset(place)
        return tiles(from, from + screens * view.height, 1f, alone, chapter.pages::getOrNull)
    }

    private fun tiles(from: Double, to: Double, scale: Float = zoom): List<Tile> = tiles(from, to, scale, layout) { (parts[it] as? Part.OfPage)?.page }

    private fun tiles(from: Double, to: Double, scale: Float, layout: StripLayout, pageAt: (Int) -> Page?): List<Tile> = buildList {
        for (i in layout.between(from.coerceAtLeast(0.0), to)) {
            val page = pageAt(i) ?: continue
            val size = page.note.size ?: continue
            if (page.file == null) continue
            val shown = layout.heightOf(i)
            val shrink = Pictures.shrinkFor(size, width * scale.toDouble())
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

        /** Past an end the strip follows the finger with more and more weight, and never further than this. In dp, like the next ones. */
        const val GIVE = 32f
        const val GIVE_WEIGHT = 64f

        /** As far as the next chapter has to come up, so that it opens. */
        const val FAR = 64f

        /** How far it moves in a second while a key is held. */
        const val HELD = 800f
    }
}
