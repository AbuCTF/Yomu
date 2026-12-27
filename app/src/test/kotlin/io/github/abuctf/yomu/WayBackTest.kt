package io.github.abuctf.yomu

import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowSystemClock
import yomu.comic.Shape

/** Whoever is suddenly somewhere else gets back with one tap. */
@RunWith(AndroidJUnit4::class)
class WayBackTest {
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
        phone.graph.library.files.near += TestStorage.tree("").authority!!
    }

    @After
    fun tearDown() = phone.close()

    private fun startAt(title: String, chapter: Int, page: Int, part: Double) {
        phone.addComics()
        runBlocking { phone.graph.library.rest() }
        phone.read(title, chapter, page, part)
        phone.start()
        phone.tap("Continue")
        phone.waitFor("chapter ${chapter + 1}")
        phone.settle(12)
    }

    private fun touch() {
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.5f, height * 0.4f))
            up()
        }
        phone.waitFor("Chapters")
    }

    private fun waitUntil(what: () -> Boolean) = compose.waitUntil(60_000) {
        phone.settle(1)
        what()
    }

    /** One stroke as fast as a finger can do it. */
    private fun race(down: Boolean = true) {
        compose.onRoot().performTouchInput {
            val (low, high) = height * 0.9f to height * 0.1f
            down(Offset(width * 0.5f, if (down) low else high))
            repeat(4) { moveBy(Offset(0f, (high - low) / 4 * if (down) 1 else -1), 8) }
            up()
        }
        phone.settle(30)
    }

    private fun unread(chapter: Int) = phone.progress(courier, chapter)?.finished != true

    /** Three chapters of so many screens that one stroke doesn't come to the end of them. */
    private fun longRoad(): String {
        val pages = samplePages("The last letter") + samplePages("The bridge is out")
        for (i in 1..3) phone.card.putCbz("Long Road/Long Road $i.cbz", *numbered(pages.drop(i - 1)))
        return "Long Road"
    }

    @Test
    fun `whoever goes to another chapter in the middle of one gets back to the very same line`() {
        startAt(courier, 1, 2, 0.4)
        val above = phone.above()
        touch()
        phone.press("Next chapter")
        phone.waitFor(", chapter 3")
        phone.waitFor("Back to chapter 2, 4")
        phone.shoot("back-chapter")
        // A second jump, and the first place is still the one that counts.
        phone.press("Previous chapter")
        phone.waitFor(", chapter 2")
        phone.press("Previous chapter")
        phone.waitFor(", chapter 1")
        phone.waitFor("Back to chapter 2, 4")
        phone.tap(phone.wayBack()!!)
        phone.waitFor(", chapter 2")
        phone.settle(12)
        assertThat(phone.above()).isWithin(2f).of(above)
        assertThat(phone.wayBack()).isNull()
        phone.leave()
        assertThat(phone.progress(courier, 1)!!.page).isEqualTo(2)
    }

    @Test
    fun `whoever lands at that place by themselves needs no way back`() {
        startAt(courier, 1, 2, 0.4)
        // It is written down once somebody reads there.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        phone.scroll(40f)
        phone.leave()
        touch()
        phone.press("Next chapter")
        phone.waitFor("Back to chapter 2, 4")
        phone.press("Previous chapter")
        phone.waitFor(", chapter 2")
        waitUntil { phone.wayBack() == null }
    }

    @Test
    fun `three screens further on somebody reads there, and the way back goes`() {
        startAt(courier, 0, 2, 0.4)
        touch()
        phone.press("Next chapter")
        phone.waitFor("Back to chapter 1, 4")
        phone.scroll(1600f)
        assertThat(phone.wayBack()).isNotNull()
        phone.scroll(1700f)
        phone.scroll(1700f)
        waitUntil { phone.wayBack() == null }
    }

    @Test
    fun `a chapter that was read to its end, or hardly begun, needs no way back`() {
        startAt(courier, 0, 5, 0.97)
        phone.key(KeyEvent.KEYCODE_SPACE)
        touch()
        phone.press("Next chapter")
        phone.waitFor(", chapter 2")
        phone.settle(12)
        assertThat(phone.wayBack()).isNull()
        phone.press("Next chapter")
        phone.waitFor(", chapter 3")
        phone.settle(12)
        assertThat(phone.wayBack()).isNull()
    }

    @Test
    fun `a book says on which page that was`() {
        startAt(kites, 0, 4, 0.5)
        touch()
        phone.press("Next chapter")
        phone.waitFor("Back to chapter 1, page 5")
        phone.tap(phone.wayBack()!!)
        phone.waitFor("Page 5 of")
    }

    @Test
    fun `a chapter after a jump is read like any other, also a short one`() {
        startAt(courier, 0, 2, 0.4)
        touch()
        phone.press("Next chapter")
        phone.waitFor(", chapter 2")
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        phone.scroll(phone.below())
        phone.settle(20)
        phone.leave()
        assertThat(unread(1)).isFalse()
    }

    @Test
    fun `one wild stroke can be taken back, and the chapters that it ran through aren't read`() {
        phone.graph.settings.change { it.copy(flow = true) }
        startAt(courier, 0, 3, 0.6)
        waitUntil { phone.below() > 9000 }
        val above = phone.above()
        phone.leave()
        val before = phone.progress(courier, 0)!!
        race()
        phone.leave()
        waitUntil { !unread(0) }
        touch()
        phone.waitFor("Back to chapter 1, ")
        phone.shoot("back-race")
        phone.tap(phone.wayBack()!!)
        phone.waitFor(", chapter 1")
        phone.settle(12)
        assertThat(phone.above()).isWithin(2f).of(above)
        waitUntil { unread(0) }
        assertThat(phone.progress(courier, 0)!!.page).isEqualTo(before.page)
    }

    @Test
    fun `a stroke back up into the chapter above is no reading there`() {
        val road = longRoad()
        phone.graph.settings.change { it.copy(flow = true) }
        startAt(road, 1, 0, 0.12)
        waitUntil { phone.above() > 12_000 }
        race(down = false)
        phone.leave()
        assertWithMessage("they still read the second one").that(phone.graph.settings.leftOpen!!.first).isEqualTo(phone.chapters(road)[1].id)
        assertThat(phone.progress(road, 0)).isNull()
        touch()
        phone.tap(phone.wayBack()!!)
        phone.waitFor(", chapter 2")
    }

    @Test
    fun `it is there too if the other chapter opens far down, and after Android closed the app`() {
        phone.addComics()
        phone.read(courier, 0, 5, 0.9)
        startAt(courier, 1, 2, 0.4)
        touch()
        phone.press("Previous chapter")
        phone.waitFor(", chapter 1")
        phone.settle(12)
        assertWithMessage("more than three screens into it").that(phone.above()).isGreaterThan(4800f)
        phone.waitFor("Back to chapter 2, 4")
        phone.restart()
        phone.settle(12)
        assertThat(phone.above()).isGreaterThan(4800f)
        if (phone.wayBack() == null) touch()
        phone.waitFor("Back to chapter 2, 4")
    }

    @Test
    fun `a chapter whose end somebody only slid over after a jump is unread again`() {
        phone.graph.settings.change { it.copy(flow = true) }
        startAt(courier, 0, 2, 0.4)
        waitUntil { phone.below() > 7000 }
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        phone.scroll(1300f)
        phone.waitFor(", chapter 2")
        phone.leave()
        waitUntil { !unread(0) }
        touch()
        phone.tap(phone.wayBack()!!)
        phone.waitFor(", chapter 1")
        waitUntil { unread(0) }
        assertThat(phone.progress(courier, 0)!!.page).isEqualTo(2)
    }

    @Test
    fun `that is so too if it only counted as read as somebody left, and Android closed the app then`() {
        startAt(courier, 0, 2, 0.4)
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        phone.settle(20)
        assertThat(unread(0)).isTrue()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        phone.restart()
        waitUntil { !unread(0) }
        if (phone.wayBack() == null) touch()
        phone.tap(phone.wayBack()!!)
        waitUntil { unread(0) }
        assertThat(phone.progress(courier, 0)!!.page).isEqualTo(2)
    }

    /** Races until the end of [chapter] is behind it, and that is written down. */
    private fun raceThrough(chapter: Int) {
        for (i in 1..6) {
            if (!unread(chapter)) return
            waitUntil { phone.below() > 6000 }
            race()
            phone.leave()
        }
        waitUntil { !unread(chapter) }
    }

    @Test
    fun `a place in a chapter that a stroke ran through is there again after the way back`() {
        phone.graph.settings.change { it.copy(flow = true) }
        phone.addComics()
        phone.read(courier, 1, 2, 0.4)
        startAt(courier, 0, 3, 0.6)
        val before = phone.progress(courier, 1)!!
        raceThrough(0)
        raceThrough(1)
        touch()
        phone.waitFor("Back to chapter 1, ")
        phone.tap(phone.wayBack()!!)
        phone.waitFor(", chapter 1")
        waitUntil { unread(0) && unread(1) }
        phone.progress(courier, 1)!!.let { assertThat(listOf(it.page, it.inPage, it.part)).isEqualTo(listOf(before.page, before.inPage, before.part)) }
    }

    @Test
    fun `whoever comes back to that place by themselves has read nothing of what ran through`() {
        phone.graph.settings.change { it.copy(flow = true) }
        startAt(courier, 0, 0, 0.1)
        phone.scroll(-phone.above())
        raceThrough(0)
        touch()
        phone.waitFor("Back to chapter 1, 0")
        // The first one of several places counts, and this isn't it.
        phone.press("Previous chapter")
        phone.waitFor(", chapter 2")
        phone.waitFor("Back to chapter 1, 0")
        phone.press("Previous chapter")
        phone.waitFor(", chapter 1")
        waitUntil { phone.wayBack() == null }
        waitUntil { unread(0) && unread(1) }
        phone.leave()
        assertThat(unread(0) to unread(1)).isEqualTo(true to true)
    }

    @Test
    fun `whoever has read in the chapter above for a while gets back to there`() {
        phone.graph.settings.change { it.copy(flow = true) }
        startAt(longRoad(), 1, 0, 0.12)
        waitUntil { phone.above() > 12_000 }
        phone.scroll(-1300f)
        phone.waitFor(", chapter 1")
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        race(down = false)
        touch()
        waitUntil { phone.wayBack() != null }
        assertThat(phone.wayBack()).doesNotContain("chapter 2")
    }

    @Test
    fun `it goes in short chapters too, once somebody has read on for three pages`() {
        val pages = samplePages("No wind")
        for (i in 1..5) phone.card.putCbz("Moss/Moss $i.cbz", *numbered(pages.drop(i).take(3)))
        phone.addComics()
        runBlocking { phone.graph.library.chooseShape(phone.series("Moss").id, Shape.PAGES) }
        startAt("Moss", 0, 1, 0.5)
        touch()
        phone.press("Next chapter")
        phone.waitFor("Back to chapter 1, page 2")
        repeat(8) { phone.key(KeyEvent.KEYCODE_PAGE_DOWN) }
        phone.settle(12)
        waitUntil { phone.wayBack() == null }
        touch()
        assertThat(phone.sees(", chapter 2")).isFalse()
        assertThat(phone.wayBack()).isNull()
    }

    @Test
    fun `each stroke knows where it began, also if the next one comes before it is over`() = with(Strip()) {
        val began = ArrayList<Double>()
        val raced = ArrayList<Double>()
        state.onTouch = {
            val at = state.offset
            began += at
            { raced += at }
        }
        stroke(100f, speed = 60_000f)
        wait(4)
        assertThat(state.isGliding).isTrue()
        val second = state.offset
        state.touch()
        wait(1)
        assertThat(state.isGliding).isFalse()
        assertThat(began).containsExactly(0.0, second).inOrder()
        assertThat(raced.all { it == 0.0 }).isTrue()
    }

    @Test
    fun `a short stroke is no race`() = with(Strip()) {
        var hasRaced = false
        state.onTouch = { { hasRaced = true } }
        stroke(100f, speed = 1000f)
        wait(300)
        assertThat(hasRaced to state.isGliding).isEqualTo(false to false)
        stroke(100f, speed = 60_000f)
        wait(600)
        assertThat(hasRaced to state.isGliding).isEqualTo(true to false)
    }
}
