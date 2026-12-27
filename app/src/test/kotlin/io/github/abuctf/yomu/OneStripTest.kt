package io.github.abuctf.yomu

import android.graphics.Insets
import android.view.KeyEvent
import android.view.WindowInsets
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.State
import java.io.File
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

/** All chapters of a comic as one strip, down and up, in the real app. A chapter of the Lantern Courier is about 4.9 screens high. */
@RunWith(AndroidJUnit4::class)
class OneStripTest {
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
        // The files are on the phone itself, and no app has to fetch them first.
        phone.graph.library.files.near += TestStorage.tree("").authority!!
    }

    @After
    fun tearDown() {
        TestStorage.notYet = null
        phone.close()
    }

    private fun rest() = runBlocking { phone.graph.library.rest() }
    private fun timesOpened(name: String) = TestStorage.opened.count { name in it }
    private fun flows(yes: Boolean = true) = phone.graph.settings.change { it.copy(flow = yes) }

    /** Everything has been looked at, so whatever is opened from now on is opened for the reader. */
    private fun startAt(title: String, chapter: Int, page: Int, part: Double) {
        phone.addComics()
        rest()
        phone.read(title, chapter, page, part)
        phone.start()
        TestStorage.opened.clear()
        phone.tap("Continue")
        phone.waitFor(" percent")
    }

    /** All of what is below the last page. */
    private fun toEnd() = repeat(2) { phone.key(KeyEvent.KEYCODE_SPACE) }

    /** To the end of the chapter and as far as it goes, wherever somebody is. */
    private fun toLowest() {
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        repeat(2) { phone.scroll(phone.below()) }
    }

    private fun tapMiddle() {
        compose.onRoot().performTouchInput {
            down(center)
            up()
        }
        phone.waitFor("Chapters")
    }

    private fun waitUntil(what: () -> Boolean) = compose.waitUntil(60_000) {
        phone.settle(1)
        what()
    }

    @Test
    fun `the chapter before comes in above, and nothing on the screen changes`() {
        flows()
        phone.addComics()
        rest()
        // The last one, so that nothing comes in below at the same time.
        phone.read(courier, 2, 0, 0.08)
        phone.start()
        TestStorage.opened.clear()
        TestStorage.notYet = "bridge"
        phone.tap("Continue")
        phone.waitFor(" percent")
        waitUntil { timesOpened("bridge") == 1 }
        phone.settle(12)
        val (before, above, below) = Triple(phone.screen(), phone.above(), phone.below())
        TestStorage.notYet = null
        waitUntil { phone.above() > above + 7000 }
        phone.settle(12)
        assertThat(phone.below()).isWithin(0.1f).of(below)
        assertThat(phone.screen().sameAs(before)).isTrue()
        assertWithMessage("that one is five screens away").that(timesOpened("letter")).isEqualTo(0)
        phone.leave()
        assertThat(phone.progress(courier, 1)).isNull()
    }

    @Test
    fun `whoever waits at the end sees nothing move when the next chapter is there, and the strip goes on below`() {
        flows()
        phone.addComics()
        rest()
        phone.read(courier, 0, 5, 0.97)
        phone.start()
        TestStorage.opened.clear()
        TestStorage.notYet = "bridge"
        phone.tap("Continue")
        phone.waitFor(" percent")
        waitUntil { timesOpened("bridge") == 1 }
        toEnd()
        compose.onNodeWithText("Read chapter 2").assertIsDisplayed()
        phone.settle(12)
        val (before, above, below) = Triple(phone.screen(), phone.above(), phone.below())
        TestStorage.notYet = null
        waitUntil { phone.below() > below + 5000 }
        phone.settle(12)
        assertThat(phone.above()).isWithin(0.1f).of(above)
        assertThat(phone.screen().sameAs(before)).isTrue()
        phone.tap("Read chapter 2")
        phone.waitFor(", chapter 2")
        phone.leave()
        assertThat(phone.progress(courier, 0)!!.finished).isTrue()
    }

    @Test
    fun `chapters of one screen follow each other without an end between them`() {
        for (i in 1..8) phone.card.putCbz("Short/Short $i.cbz", "1.jpg" to blank(720, 1600).named("$i"))
        flows()
        phone.addComics()
        rest()
        runBlocking { phone.graph.library.chooseShape(phone.series("Short").id, Shape.STRIP) }
        phone.read("Short", 3, 0, 0.1)
        phone.start()
        phone.tap("Continue")
        waitUntil { phone.above() > 3000 && phone.below() > 4000 }
        assertThat(phone.sees("Read chapter")).isFalse()
        repeat(8) { phone.scroll(400f) }
        waitUntil { phone.above() > 3000 }
        assertThat(phone.sees("Read chapter 6")).isFalse()
    }

    @Test
    fun `a chapter goes once it is far above, and comes back when somebody goes up again`() {
        flows()
        startAt(courier, 0, 5, 0.97)
        waitUntil { phone.below() > 7000 }
        waitUntil {
            if (!phone.sees(", chapter 3")) phone.scroll(1500f)
            phone.sees(", chapter 3")
        }
        phone.scroll(1000f)
        waitUntil {
            if (phone.above() > 11_500) phone.scroll(300f)
            phone.above() < 11_500
        }
        val before = timesOpened("letter")
        phone.settle(20)
        assertWithMessage("it doesn't come and go all the time").that(timesOpened("letter")).isEqualTo(before)
        waitUntil {
            if (timesOpened("letter") == before) phone.scroll(-1000f)
            timesOpened("letter") == before + 1
        }
        waitUntil { phone.above() > 7000 }
        assertThat(phone.sees(", chapter 1")).isFalse()
    }

    @Test
    fun `a chapter that another app may have to fetch comes in above only once somebody goes up`() {
        phone.graph.library.files.near = emptySet()
        flows()
        startAt(courier, 2, 0, 0.08)
        phone.scroll(300f)
        phone.settle(20)
        assertThat(timesOpened("bridge")).isEqualTo(0)
        phone.scroll(-200f)
        waitUntil { phone.above() > 7000 }
        assertThat(timesOpened("bridge")).isEqualTo(1)
    }

    /** A camera that looks through the top of the screen. */
    private fun hasCamera() {
        phone.ask { it.window.decorView.dispatchApplyWindowInsets(WindowInsets.Builder().setInsets(WindowInsets.Type.displayCutout(), Insets.of(0, 64, 0, 0)).build()) }
        phone.settle()
    }

    @Test
    fun `beside a camera a strip can get much shorter while a line between two chapters is near`() {
        for ((i, pages) in listOf(12, 3, 1).withIndex()) phone.card.putCbz("Moss/Moss ${i + 1}.cbz", *numbered(List(pages) { page -> blank(720, 1600).named("$i $page") }))
        flows()
        phone.addComics()
        rest()
        runBlocking { phone.graph.library.chooseShape(phone.series("Moss").id, Shape.STRIP) }
        phone.read("Moss", 1, 0, 0.05)
        phone.start()
        phone.tap("Continue")
        phone.waitFor(" percent")
        hasCamera()
        waitUntil { phone.above() > 12_000 }
        phone.scroll(-100f)
        tapMiddle()
        phone.press("Next chapter")
        phone.waitFor(", chapter 3")
        phone.settle(12)
        assertThat(phone.sees(", chapter 3")).isTrue()
    }

    @Test
    fun `without the setting a chapter that was read goes as before, and none comes in above`() {
        startAt(courier, 0, 5, 0.97)
        toEnd()
        phone.tap("Read chapter 2")
        phone.waitFor(", chapter 2")
        assertThat(phone.above()).isGreaterThan(7000f)
        phone.scroll(4900f)
        waitUntil { phone.above() < 5500 }
        phone.scroll(-6000f)
        phone.settle(20)
        assertThat(phone.above()).isLessThan(1f)
    }

    @Test
    fun `turning the setting off lets the next chapter come with a pull again`() {
        flows()
        startAt(courier, 0, 2, 0.4)
        waitUntil { phone.below() > 7000 }
        val above = phone.above()
        flows(false)
        waitUntil { phone.below() < 6000 }
        assertThat(phone.above()).isEqualTo(above)
        toLowest()
        compose.onNodeWithText("Read chapter 2").assertIsDisplayed()
        assertWithMessage("it is still open").that(timesOpened("bridge")).isEqualTo(1)
        phone.tap("Read chapter 2")
        phone.waitFor(", chapter 2")
        assertThat(timesOpened("bridge")).isEqualTo(1)
    }

    /** From the beginning of chapter 2 up to the end of chapter 1. */
    private fun lookUp() {
        waitUntil { phone.above() > 7800 }
        phone.scroll(-1700f)
        phone.waitFor(", chapter 1")
    }

    /** Somebody is at the beginning of chapter 2, and has started with chapter 1 before. */
    private fun startInSecond() {
        flows()
        phone.addComics()
        rest()
        phone.read(courier, 0, 1, 0.3)
        Thread.sleep(5)
        phone.read(courier, 1, 0, 0.06)
        phone.start()
        phone.tap("Continue")
        phone.waitFor(", chapter 2")
    }

    @Test
    fun `a look into the chapter before isn't reading, and Yomu opens again where somebody really was`() {
        startInSecond()
        val before = phone.progress(courier, 0)!!
        lookUp()
        phone.leave()
        assertThat(phone.graph.settings.leftOpen!!.first).isEqualTo(phone.chapters(courier)[1].id)
        phone.scroll(1700f)
        phone.waitFor(", chapter 2")
        phone.leave()
        assertThat(phone.progress(courier, 0)).isEqualTo(before)
        lookUp()
        phone.restart()
        phone.waitFor(", chapter 2")
        lookUp()
        phone.startAgain()
        phone.waitFor(", chapter 2")
        assertThat(phone.progress(courier, 0)).isEqualTo(before)
    }

    @Test
    fun `whoever stays in the chapter before for 20 seconds reads there, also without a movement`() {
        startInSecond()
        val before = phone.progress(courier, 0)!!
        lookUp()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(21))
        phone.restart()
        phone.waitFor(", chapter 1")
        assertThat(phone.progress(courier, 0)!!.part).isGreaterThan(before.part)
    }

    @Test
    fun `whoever comes back after Android closed the app has the chapters around theirs again, at the same place`() {
        flows()
        startAt(courier, 1, 2, 0.4)
        fun hasBoth() = waitUntil { phone.above() > 9000 && phone.below() > 9000 }
        hasBoth()
        phone.leave()
        val place = phone.progress(courier, 1)!!
        phone.restart()
        hasBoth()
        phone.leave()
        fun isThere() = phone.progress(courier, 1)!!.let {
            assertThat(it.page).isEqualTo(place.page)
            assertThat(it.inPage).isWithin(0.004).of(place.inPage)
        }
        isThere()
        phone.size(800, 360)
        phone.leave()
        phone.size(360, 800)
        phone.settle(12)
        phone.leave()
        isThere()
    }

    @Test
    fun `a next chapter that can't be opened isn't tried again and again, and the strip ends before it`() {
        flows()
        phone.addComics()
        rest()
        // After it was checked, so nobody knows yet.
        File(phone.card, courier).listFiles()!!.first { "bridge" in it.name }.writeText("Rar!")
        phone.read(courier, 0, 5, 0.97)
        phone.start()
        TestStorage.opened.clear()
        phone.tap("Continue")
        phone.waitFor(" percent")
        waitUntil { phone.chapters(courier)[1].state == State.BROKEN }
        phone.settle(20)
        rest()
        val before = timesOpened("bridge")
        phone.settle(40)
        assertThat(timesOpened("bridge")).isEqualTo(before)
        toEnd()
        phone.waitFor("Its file can’t be read")
    }

    @Test
    fun `the next chapter doesn't wait for the one before, and whoever taps that one gets it once`() {
        flows()
        phone.addComics()
        rest()
        phone.read(courier, 1, 0, 0.06)
        phone.start()
        TestStorage.opened.clear()
        TestStorage.notYet = "letter"
        phone.tap("Continue")
        phone.waitFor(" percent")
        waitUntil { timesOpened("letter") == 1 }
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        waitUntil { phone.below() > 7000 }
        assertThat(phone.above()).isLessThan(8000f)
        TestStorage.notYet = null
        phone.key(KeyEvent.KEYCODE_MOVE_HOME)
        waitUntil { phone.above() > 7000 }
    }

    @Test
    fun `whoever taps the chapter that is just coming in above gets it, opened once`() {
        flows()
        phone.addComics()
        rest()
        phone.read(courier, 2, 0, 0.06)
        phone.start()
        TestStorage.opened.clear()
        TestStorage.notYet = "bridge"
        phone.tap("Continue")
        phone.waitFor(" percent")
        waitUntil { timesOpened("bridge") == 1 }
        tapMiddle()
        phone.press("Previous chapter")
        phone.waitFor("Opening chapter 2")
        TestStorage.notYet = null
        phone.waitFor(", chapter 2")
        phone.settle(12)
        assertThat(timesOpened("bridge")).isEqualTo(1)
    }

    @Test
    fun `the way back leads into the chapter above, and somebody reads there at once`() {
        flows()
        startAt(courier, 0, 2, 0.4)
        waitUntil { phone.below() > 7000 }
        val above = phone.above()
        phone.leave()
        val before = phone.progress(courier, 0)!!
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        phone.scroll(1300f)
        phone.waitFor(", chapter 2")
        tapMiddle()
        phone.tap(phone.wayBack()!!)
        phone.waitFor(", chapter 1")
        assertThat(phone.above()).isWithin(2f).of(above)
        phone.scroll(300f)
        phone.leave()
        phone.progress(courier, 0)!!.let {
            assertThat(it.page).isEqualTo(before.page)
            assertThat(it.inPage).isGreaterThan(before.inPage)
        }
        assertThat(phone.graph.settings.leftOpen!!.first).isEqualTo(phone.chapters(courier)[0].id)
    }

    @Test
    fun `whoever listens hears which chapter they have come into`() {
        startInSecond()
        phone.waitFor(" percent")
        assertThat(phone.sees("chapter 2, ")).isFalse()
        lookUp()
        waitUntil { phone.sees("chapter 1, ") }
    }

    @Test
    fun `a strip that becomes a book keeps the chapter that is on the screen, and the next one behind its end`() {
        flows()
        startAt(courier, 1, 2, 0.4)
        waitUntil { phone.above() > 9000 && phone.below() > 9000 }
        runBlocking { phone.graph.library.chooseShape(phone.series(courier).id, Shape.PAGES) }
        phone.waitFor("Page 3 of")
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        phone.settle(12)
        repeat(3) {
            phone.key(KeyEvent.KEYCODE_SPACE)
            phone.settle()
        }
        phone.waitFor(", chapter 3")
    }

    // The offer

    private val offer = "Make it one endless strip"

    @Test
    fun `one tap at the end of a chapter makes it one endless strip, and one more takes that back`() {
        phone.isHeard()
        startAt(courier, 0, 5, 0.97)
        toEnd()
        phone.tap(offer)
        phone.waitFor("One endless strip is on, for every comic")
        assertThat(phone.graph.settings.prefs.value.flow).isTrue()
        phone.waitFor(", chapter 2")
        phone.settle(12)
        phone.shoot("reader-end-offer-taken")
        phone.tap("Undo")
        assertThat(phone.graph.settings.prefs.value.flow).isFalse()
        phone.leave()
        assertThat(phone.progress(courier, 0)!!.finished).isTrue()
        phone.progress(courier, 1).let { assertThat((it?.page ?: 0) to (it?.inPage ?: 0.0)).isEqualTo(0 to 0.0) }
        toLowest()
        phone.waitFor("Read chapter 3")
        assertWithMessage("they know it now").that(phone.sees(offer)).isFalse()
    }

    @Test
    fun `the offer stands at the end of three chapters and then never again`() {
        for (i in 1..5) phone.card.putCbz("Moss/Moss $i.cbz", *numbered(samplePages("The last letter").map { it.named("$i") }))
        phone.addComics()
        rest()
        runBlocking { phone.graph.library.chooseShape(phone.series("Moss").id, Shape.STRIP) }
        phone.read("Moss", 0, 0, 0.1)
        phone.start()
        phone.tap("Continue")
        phone.waitFor(" percent")
        for (i in 1..4) {
            toLowest()
            phone.waitFor("Read chapter ${i + 1}")
            assertWithMessage("at the end of chapter $i").that(phone.sees(offer)).isEqualTo(i <= 3)
            // Going back up to the pages and down again is no other chapter.
            phone.scroll(-1500f)
            phone.scroll(phone.below())
            phone.tap("Read chapter ${i + 1}")
            phone.waitFor("chapter ${i + 1}")
            phone.settle(12)
        }
    }

    @Test
    fun `a book has no offer`() {
        phone.addComics()
        rest()
        phone.read(kites, 0, 2, 0.3)
        phone.start()
        phone.tap("Continue")
        phone.waitFor("Page 3 of")
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        phone.key(KeyEvent.KEYCODE_SPACE)
        phone.waitFor("Read chapter 2")
        assertThat(phone.sees(offer)).isFalse()
    }

    private fun SemanticsNodeInteraction.isWhole() = fetchSemanticsNode().run { boundsInRoot.height == size.height.toFloat() }

    @Test
    fun `the button that goes on is on the screen together with the offer, on small phones too`() {
        startAt(courier, 0, 5, 0.97)
        toEnd()
        for ((width, height, text) in listOf(Triple(360, 800, 1f), Triple(320, 640, 1f), Triple(320, 640, 2f), Triple(640, 320, 1f), Triple(640, 320, 2f))) {
            phone.size(width, height, text)
            phone.settle(12)
            assertWithMessage("$width by $height, text at $text").that(compose.onNodeWithText("Read chapter 2").isWhole()).isTrue()
            phone.shoot("reader-end-offer-$width-$height-${(text * 100).toInt()}")
        }
    }
}
