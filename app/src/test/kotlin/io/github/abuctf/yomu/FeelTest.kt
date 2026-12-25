package io.github.abuctf.yomu

import android.view.KeyEvent
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Arriving
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.PageFile
import io.github.abuctf.yomu.data.PageNote
import io.github.abuctf.yomu.reader.LoadedChapter
import io.github.abuctf.yomu.reader.Part
import io.github.abuctf.yomu.reader.StripState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import yomu.comic.ImageSize
import yomu.comic.Place
import yomu.comic.Shape
import yomu.comic.Slot

/** How reading feels in the hand: what a tap, a stroke and a key do, and how fast. */
@RunWith(AndroidJUnit4::class)
class FeelTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private lateinit var phone: Phone
    private val courier = "The Lantern Courier"
    private val kites = "Kite Season"

    @Before
    fun setUp() {
        phone = Phone(compose, temporary.newFolder("Comics"))
        samples.copyRecursively(phone.card)
        phone.size(360, 800)
    }

    @After
    fun tearDown() = phone.close()

    /** A strip without a screen, on a phone of 100 by 1000 that shows 60 pictures in a second. It has ten pages of 1000 and an end of 300. */
    private class Strip(scale: Float = 1f, head: Int = 0) {
        private val clock = BroadcastFrameClock()
        private var time = 0L
        private val speed = object : MotionDurationScale { override val scaleFactor = scale }
        private val file = object : PageFile {
            override val name = "1.jpg"
            override fun read() = ByteArray(0)
            override fun head(count: Int) = ByteArray(0)
        }

        fun chapter(id: Long) = LoadedChapter(Chapter(id = id, seriesId = 1, position = 0, kind = Kind.DOWNLOAD, place = "yomu:a/b/$id", fileName = "c", key = "$id", addedAt = 0)).also { chapter ->
            val now = Arriving(List(10) { Slot.File(it + 1, file) }, emptySet(), 10)
            chapter.arrived(now, chapter.newIn(now).associateWith { PageNote(ImageSize(100, 1000)) })
        }

        val first = chapter(1)
        val state = StripState(CoroutineScope(Dispatchers.Unconfined + clock + speed), exponentialDecay(), panelHeight = 300, dp = 1f)

        init {
            state.resize(IntSize(100, 1000), 100, head)
            state.show(first.pages.map { Part.OfPage(it) } + Part.End(first))
            state.goTo(first, Place.Start)
        }

        /** So many pictures later. */
        fun wait(frames: Int) = repeat(frames) {
            time += 16_666_667
            clock.sendFrame(time)
        }

        fun stroke(by: Float, speed: Float = 0f) {
            state.touch()
            state.drag(Offset(0f, -by))
            state.letGo(Velocity(0f, -speed))
        }
    }

    @Test
    fun `three quick presses go exactly three steps`() = with(Strip()) {
        repeat(3) {
            assertThat(state.step(0.8f)).isTrue()
            wait(3)
        }
        wait(200)
        assertThat(state.offset).isWithin(0.5).of(2400.0)
        state.step(0.8f)
        wait(3)
        // The other way counts from where the strip is.
        val here = state.offset
        state.step(-0.8f)
        wait(200)
        assertThat(state.offset).isWithin(0.5).of(here - 800)
    }

    @Test
    fun `a stroke glides just as far and as long with every speed of animations`() {
        fun glide(scale: Float) = with(Strip(scale)) {
            stroke(100f, speed = 3000f)
            List(60) {
                wait(1)
                state.offset
            }
        }
        val usual = glide(1f)
        assertThat(usual[20]).isGreaterThan(usual[5] + 50)
        for (scale in listOf(0f, 0.5f, 5f)) assertWithMessage("animations at $scale").that(glide(scale)).isEqualTo(usual)
    }

    @Test
    fun `only a finger that comes down at the end pulls the next chapter, and no glide ever does`() = with(Strip()) {
        state.mayPull = true
        state.goTo(first, 1.0)
        val end = state.lowest
        stroke(-500f)
        wait(100)
        // This one runs into the end, and pulls on past it.
        state.touch()
        state.drag(Offset(0f, -1500f))
        assertThat(state.offset).isEqualTo(end)
        assertThat(state.pull).isLessThan(33f)
        assertThat(state.isPulledFar).isFalse()
        state.letGo(Velocity.Zero)
        wait(100)
        assertThat(state.pull).isEqualTo(0f)
        stroke(-900f)
        wait(100)
        stroke(0f, speed = 20_000f)
        repeat(100) {
            wait(1)
            assertThat(state.isPulledFar).isFalse()
            assertThat(state.pull).isAtMost(24f)
        }
        assertThat(state.offset).isEqualTo(end)

        state.touch()
        state.drag(Offset(0f, -120f))
        assertThat(state.isPulledFar).isFalse()
        state.drag(Offset(0f, -10f))
        assertThat(state.isPulledFar).isTrue()
    }

    @Test
    fun `a camera doesn't cover the first panel, and the strip still runs behind it`() = with(Strip(head = 32)) {
        assertThat(state.offset).isEqualTo(-32.0)
        assertThat(state.place()!!.second).isEqualTo(Place.Start)
        stroke(200f)
        wait(100)
        assertThat(state.offset).isEqualTo(168.0)
        stroke(-900f)
        wait(100)
        assertThat(state.offset).isEqualTo(-32.0)
        state.goTo(first, 0.5)
        state.goTo(first, 0.0)
        assertThat(state.offset).isEqualTo(-32.0)
        // The next chapter begins below it as well, with the end of this one above.
        val second = chapter(2)
        state.show(first.pages.map { Part.OfPage(it) } + Part.End(first) + second.pages.map { Part.OfPage(it) } + Part.End(second))
        state.goOnInto(second)
        wait(200)
        assertThat(state.offset).isWithin(0.5).of(10_300.0 - 32)
        // The first one goes, and nothing moves because of that.
        state.show(second.pages.map { Part.OfPage(it) } + Part.End(second))
        assertThat(state.offset).isWithin(0.5).of(-32.0)
        assertThat(state.chapterInView()).isSameInstanceAs(second)
    }

    @Test
    fun `a phone that turns at the end of a chapter still shows what comes after it`() = with(Strip()) {
        state.goTo(first, 1.0)
        stroke(400f)
        wait(100)
        assertThat(state.offset).isEqualTo(state.lowest)
        state.resize(IntSize(300, 600), 300, 0)
        assertThat(state.offset).isEqualTo(state.lowest)
        state.resize(IntSize(100, 1000), 100, 0)
        assertThat(state.offset).isEqualTo(state.lowest)
        // Half of it is on the screen, and stays there.
        stroke(-150f)
        wait(100)
        val hidden = state.lowest - state.offset
        assertThat(hidden).isWithin(0.5).of(150.0)
        state.resize(IntSize(300, 600), 300, 0)
        assertThat(state.lowest - state.offset).isWithin(1.0).of(hidden)
    }

    // On a phone

    private fun startAt(title: String, chapter: Int, page: Int, part: Double) {
        phone.addComics()
        phone.read(title, chapter, page, part)
        phone.start()
        phone.tap("Continue")
    }

    private fun touch(y: Float, ms: Long = 40) = compose.onRoot().performTouchInput {
        down(Offset(centerX, height * y))
        advanceEventTime(ms)
        up()
    }

    private fun part(title: String, chapter: Int): Double {
        phone.leave()
        return phone.progress(title, chapter)!!.part
    }

    @Test
    fun `a resting thumb does nothing, and a tap hides the controls at once`() {
        startAt(courier, 1, 2, 0.4)
        touch(0.5f, ms = 600)
        phone.settle()
        assertThat(phone.sees("Reading settings")).isFalse()
        touch(0.5f)
        phone.waitFor("Reading settings")
        phone.settle()
        compose.mainClock.autoAdvance = false
        touch(0.5f)
        // As long as they take to go, and no longer.
        compose.mainClock.advanceTimeBy(200)
        compose.mainClock.autoAdvance = true
        assertThat(phone.sees("Reading settings")).isFalse()
    }

    @Test
    fun `two quick taps at the bottom are two steps, and don't make the page larger`() {
        startAt(courier, 1, 0, 0.1)
        phone.graph.settings.change { it.copy(tapToMove = true) }
        phone.settle()
        val start = part(courier, 1)
        touch(0.9f)
        phone.settle()
        val one = part(courier, 1) - start
        assertThat(one).isGreaterThan(0.0)
        repeat(2) {
            touch(0.9f)
            compose.mainClock.advanceTimeBy(64)
        }
        phone.settle()
        assertThat(part(courier, 1) - start).isWithin(0.01).of(one * 3)
        assertThat(phone.sees("Reading settings")).isFalse()
    }

    @Test
    fun `three quick presses of a volume key turn three pages`() {
        startAt(kites, 1, 2, 0.2)
        phone.graph.settings.change { it.copy(volumeKeys = true) }
        phone.settle()
        compose.mainClock.autoAdvance = false
        repeat(3) {
            phone.ask { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)) }
            phone.ask { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_DOWN)) }
            compose.mainClock.advanceTimeBy(48)
        }
        compose.mainClock.autoAdvance = true
        phone.settle()
        phone.leave()
        assertThat(phone.series(kites).shape).isEqualTo(Shape.PAGES)
        assertThat(phone.progress(kites, 1)!!.page).isEqualTo(5)
    }

    @Test
    fun `whoever reads on has no controls in the way`() {
        startAt(courier, 1, 2, 0.4)
        touch(0.5f)
        phone.waitFor("Reading settings")
        compose.onRoot().performTouchInput {
            down(center)
            repeat(10) {
                advanceEventTime(16)
                moveBy(Offset(0f, -20f))
            }
            advanceEventTime(300)
            up()
        }
        phone.settle()
        assertThat(phone.sees("Reading settings")).isFalse()
    }

    @Test
    fun `a look at the end doesn't read the chapter, and one tap leads back`() {
        startAt(courier, 1, 2, 0.4)
        val before = part(courier, 1)
        touch(0.5f)
        phone.waitFor("Reading settings")
        val slider = compose.onNode(hasContentDescription("Place in the chapter"))
        slider.performTouchInput {
            down(Offset(width * 0.3f, centerY))
            moveTo(Offset(width * 0.7f, centerY))
        }
        phone.settle()
        assertWithMessage("the page stays while a finger looks around").that(part(courier, 1)).isWithin(0.001).of(before)
        slider.performTouchInput {
            moveTo(Offset(width * 1f, centerY))
            up()
        }
        phone.settle()
        assertThat(part(courier, 1)).isEqualTo(1.0)
        assertThat(phone.progress(courier, 1)!!.finished).isFalse()
        val back = "Back to ${Math.round(before * 100)}%"
        phone.waitFor(back)
        phone.shoot("reader-way-back")
        phone.tap(back)
        assertThat(part(courier, 1)).isWithin(0.0001).of(before)
        assertThat(phone.sees(back)).isFalse()
        assertThat(phone.progress(courier, 1)!!.finished).isFalse()
    }

    private fun jumpToEnd() {
        touch(0.5f)
        phone.waitFor("Reading settings")
        compose.onNode(hasContentDescription("Place in the chapter")).performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
    }

    @Test
    fun `the way back says which chapter it leads to, once another one is open`() {
        startAt(courier, 1, 2, 0.4)
        val before = part(courier, 1)
        jumpToEnd()
        val place = "${Math.round(before * 100)}%"
        phone.waitFor("Back to $place")
        phone.press("Next chapter")
        phone.waitFor(", chapter 3")
        compose.onNodeWithText("Back to chapter 2, $place").assertIsDisplayed()
        phone.shoot("reader-way-back-chapter")
        phone.size(320, 640, text = 2f)
        phone.shoot("reader-way-back-chapter-small-large")
        phone.size(360, 800)
        phone.tap("Back to chapter 2, $place")
        phone.waitFor(", chapter 2")
        assertThat(part(courier, 1)).isWithin(0.0001).of(before)

    }

    @Test
    fun `the way back out of another chapter of a book names the page too`() {
        startAt(kites, 0, 2, 0.3)
        jumpToEnd()
        phone.waitFor("Back to page 3")
        phone.press("Next chapter")
        phone.waitFor("Page 1 of")
        phone.settle()
        compose.onNodeWithText("Back to chapter 1, page 3").assertIsDisplayed()
    }

    @Test
    fun `the screen goes dark five minutes after the last touch`() {
        fun isAwake() = phone.ask { activity ->
            generateSequence(listOf(activity.window.decorView)) { views -> views.flatMap { v -> (v as? android.view.ViewGroup)?.let { g -> List(g.childCount, g::getChildAt) }.orEmpty() }.ifEmpty { null } }.flatten().any { it.keepScreenOn }
        }
        startAt(courier, 1, 2, 0.4)
        assertThat(isAwake()).isTrue()
        compose.mainClock.advanceTimeBy(4 * 60_000L)
        assertThat(isAwake()).isTrue()
        compose.mainClock.advanceTimeBy(2 * 60_000L)
        compose.waitForIdle()
        assertThat(isAwake()).isFalse()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(6))
        touch(0.5f)
        phone.settle()
        assertThat(isAwake()).isTrue()
    }
}
