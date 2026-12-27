package io.github.abuctf.yomu

import android.graphics.Color
import android.graphics.Insets
import android.view.KeyEvent
import android.view.WindowInsets
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import java.io.File
import java.time.Duration
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowSystemClock
import yomu.comic.Shape

/** The real app, read with a finger. */
@RunWith(AndroidJUnit4::class)
class ReaderTest {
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
    fun tearDown() {
        TestStorage.notYet = null
        phone.close()
    }

    /** Moves the page by this many pixels and lets go when the finger is still. */
    private fun drag(by: Float) {
        compose.onRoot().performTouchInput {
            down(Offset(centerX, height * 0.8f))
            val steps = 20
            repeat(steps) {
                advanceEventTime(16)
                moveBy(Offset(0f, -by / steps))
            }
            advanceEventTime(400)
            moveBy(Offset.Zero)
            up()
        }
        phone.settle()
    }

    /** All of what is below the last page. */
    private fun toEnd() = repeat(2) { phone.key(KeyEvent.KEYCODE_SPACE) }

    private fun tapMiddle() {
        compose.onRoot().performTouchInput {
            down(center)
            up()
        }
        phone.waitFor("Chapters")
    }

    private fun startAt(title: String, chapter: Int, page: Int, part: Double) {
        phone.addComics()
        phone.read(title, chapter, page, part)
        phone.start()
        phone.tap("Continue")
    }

    @Test
    fun `the place stays the same when the phone turns, the app is closed by Android, and the reader opens again`() {
        startAt(courier, 1, 2, 0.4)
        drag(400f)
        phone.leave()
        val place = phone.progress(courier, 1)!!
        assertThat(place.page).isEqualTo(2)
        assertThat(place.inPage).isGreaterThan(0.45)

        phone.size(800, 360)
        phone.leave()
        phone.size(360, 800)
        phone.leave()
        phone.progress(courier, 1)!!.let {
            assertThat(it.page).isEqualTo(place.page)
            assertThat(it.inPage).isWithin(0.004).of(place.inPage)
        }
        phone.restart()
        phone.leave()
        phone.progress(courier, 1)!!.let {
            assertThat(it.page).isEqualTo(place.page)
            assertThat(it.inPage).isWithin(0.004).of(place.inPage)
        }
        phone.back()
        phone.back()
        phone.tap("Continue")
        phone.back()
        assertThat(phone.progress(courier, 1)!!.inPage).isWithin(0.004).of(place.inPage)
    }

    @Test
    fun `at the end the next chapter is offered, and one more pull opens it`() {
        startAt(courier, 0, 5, 0.97)
        toEnd()
        assertThat(phone.sees("The bridge is out")).isTrue()
        assertThat(phone.progress(courier, 0)!!.finished).isTrue()
        assertThat(phone.progress(courier, 1)).isNull()
        drag(700f)
        tapMiddle()
        assertThat(phone.sees(", chapter 2")).isTrue()
    }

    @Test
    fun `a phone that turns at the end of a chapter still offers the next one`() {
        startAt(courier, 0, 5, 0.97)
        toEnd()
        compose.onNodeWithText("Read chapter 2").assertIsDisplayed()
        for ((width, height) in listOf(800 to 360, 360 to 800)) {
            phone.size(width, height)
            phone.settle()
            compose.onNodeWithText("Read chapter 2").assertIsDisplayed()
        }
    }

    @Test
    fun `when chapters flow, the second one follows without a stop and both keep their place`() {
        phone.graph.settings.change { it.copy(flow = true) }
        startAt(courier, 0, 5, 0.97)
        repeat(6) { drag(1000f) }
        phone.leave()
        assertThat(phone.progress(courier, 0)!!.finished).isTrue()
        assertThat(phone.progress(courier, 1)!!.finished).isFalse()
        tapMiddle()
        assertThat(phone.sees(", chapter 2")).isTrue()
    }

    @Test
    fun `when chapters flow, one that somebody jumped to the end of is read once they go on into the next`() {
        phone.graph.settings.change { it.copy(flow = true) }
        startAt(courier, 0, 2, 0.4)
        tapMiddle()
        compose.onNode(hasContentDescription("Place in the chapter")).performSemanticsAction(SemanticsActions.SetProgress) { it(0.92f) }
        phone.waitFor("Back to ")
        tapMiddleAway()
        phone.leave()
        assertThat(phone.progress(courier, 0)!!.finished).isFalse()
        repeat(3) { drag(1000f) }
        phone.leave()
        assertThat(phone.progress(courier, 0)!!.let { it.part to it.finished }).isEqualTo(1.0 to true)
        tapMiddle()
        assertThat(phone.sees(", chapter 2")).isTrue()
    }

    @Test
    fun `a book from right to left goes on when the finger moves to the right`() {
        phone.addComics()
        phone.read(kites, 0, 0, 0.0)
        phone.start()
        phone.tap("Read chapter 1")
        repeat(3) {
            compose.onRoot().performTouchInput { swipeRight(startX = width * 0.2f, endX = width * 0.9f) }
            phone.settle()
        }
        phone.leave()
        assertThat(phone.progress(kites, 0)!!.page).isEqualTo(3)
        compose.onRoot().performTouchInput { swipeLeft(startX = width * 0.9f, endX = width * 0.2f) }
        phone.settle()
        phone.leave()
        assertThat(phone.progress(kites, 0)!!.page).isEqualTo(2)
    }

    @Test
    fun `two pages lie side by side, and the place stays when they become one again`() {
        phone.graph.settings.change { it.copy(stayUpright = true, tapToMove = true) }
        startAt(kites, 1, 3, 0.4)
        phone.waitFor("Page 4 of")
        phone.size(800, 480)
        phone.waitFor("Page 4 of")
        tapMiddle()
        assertThat(phone.sees("Page 4 of")).isTrue()
        turnTwoPages()
        phone.waitFor("Pages 4 and 5 of")
        assertThat(phone.sees("Pages 4 and 5 of")).isTrue()
        phone.shoot("two-pages-controls")
        tapMiddleAgain()
        phone.shoot("two-pages")
        // It is a manga, so on the left is what comes next.
        compose.onRoot().performTouchInput {
            down(Offset(width * 0.05f, centerY))
            up()
        }
        phone.leave()
        assertThat(phone.progress(kites, 1)!!.page).isEqualTo(5)
        tapMiddle()
        turnTwoPages()
        phone.leave()
        assertThat(phone.progress(kites, 1)!!.page).isEqualTo(5)
        assertThat(phone.sees("Page 6 of")).isTrue()
    }

    @Test
    fun `a phone that turns after the last page of a book still offers the next chapter, also with two pages side by side`() {
        phone.graph.settings.change { it.copy(twoPages = true) }
        startAt(kites, 0, 7, 0.9)
        phone.waitFor("Page 8 of 8")
        compose.onNode(hasStateDescription("Page 8 of 8")).assertIsDisplayed()
        compose.onRoot().performTouchInput { swipeRight(startX = width * 0.2f, endX = width * 0.9f) }
        phone.settle()
        compose.onNodeWithText("Read chapter 2").assertIsDisplayed()
        for ((width, height) in listOf(800 to 480, 360 to 800)) {
            phone.size(width, height)
            phone.settle(12)
            compose.onNode(hasStateDescription("Page 8 of 8")).assertIsNotDisplayed()
        }
        compose.onNodeWithText("Read chapter 2").assertIsDisplayed()
    }

    @Test
    fun `a phone that is turned and turned back shows the same page again, although it was the second of two in between`() {
        phone.graph.settings.change { it.copy(twoPages = true) }
        startAt(kites, 1, 4, 0.6)
        phone.waitFor("Page 5 of 7")
        phone.size(800, 480)
        phone.waitFor("Pages 4 and 5 of 7")
        phone.settle(12)
        phone.size(360, 800)
        phone.settle(12)
        compose.onNode(hasStateDescription("Page 5 of 7")).assertIsDisplayed()
        phone.leave()
        assertThat(phone.progress(kites, 1)!!.page).isEqualTo(4)
    }

    @Test
    fun `a screen reader leads through two pages side by side in both directions`() {
        phone.graph.settings.change { it.copy(twoPages = true) }
        startAt(kites, 1, 3, 0.4)
        // Two would only be small ones here.
        phone.waitFor("Page 4 of")
        phone.size(800, 480)
        phone.waitFor("Pages 4 and 5 of")
        tapMiddle()
        val last = phone.chapters(kites)[1].pages - 1f
        fun stepTo(page: Int) {
            compose.onNode(hasContentDescription("Place in the chapter")).performSemanticsAction(SemanticsActions.SetProgress) { it((page - 1) / last) }
            phone.settle()
        }
        stepTo(4)
        phone.waitFor("Pages 2 and 3 of")
        stepTo(4)
        phone.waitFor("Pages 4 and 5 of")
        stepTo(6)
        phone.waitFor("Pages 6 and 7 of")
    }

    @Test
    fun `the brightness and the place can be changed with keys alone`() {
        startAt(courier, 1, 2, 0.4)
        tapMiddle()
        val before = part(courier, 1)
        compose.onNode(hasContentDescription("Place in the chapter")).performSemanticsAction(SemanticsActions.RequestFocus)
        phone.key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertThat(part(courier, 1)).isWithin(0.01).of(before + 0.05)
        phone.press("Reading settings")
        val slider = compose.onAllNodes(hasContentDescription("Brightness")).onLast()
        slider.performSemanticsAction(SemanticsActions.RequestFocus)
        // The sheet has a window of its own.
        slider.performKeyInput { pressKey(Key.DirectionLeft) }
        phone.settle()
        assertThat(phone.graph.settings.prefs.value.light).isWithin(0.001f).of(0.95f)
        slider.performKeyInput { pressKey(Key.DirectionRight) }
        phone.settle()
        assertThat(phone.graph.settings.prefs.value.light).isEqualTo(1f)
        // Down goes on to the next one, and changes nothing.
        slider.performKeyInput { pressKey(Key.DirectionDown) }
        slider.performKeyInput { pressKey(Key.DirectionLeft) }
        phone.settle()
        assertThat(phone.graph.settings.prefs.value.light).isEqualTo(1f)
    }

    private fun part(title: String, chapter: Int): Double {
        phone.leave()
        return phone.progress(title, chapter)!!.part
    }

    @Test
    fun `whoever tries out the brightness sees the page, and nothing in front of it`() {
        startAt(courier, 1, 2, 0.4)
        val page = phone.screen()
        fun isPage() = phone.screen().let { now -> (0 until now.height / 3 step 7).all { y -> (0 until now.width step 11).all { x -> now.getPixel(x, y) == page.getPixel(x, y) } } }
        tapMiddle()
        phone.press("Reading settings")
        assertThat(isPage()).isFalse()
        val slider = compose.onAllNodes(hasContentDescription("Brightness")).onLast()
        // Where it is already, so that the page stays as bright as it was.
        slider.performTouchInput { down(Offset(width - 1f, centerY)) }
        phone.settle()
        assertThat(isPage()).isTrue()
        slider.performTouchInput { up() }
        phone.settle(12)
        assertThat(isPage()).isFalse()
        assertThat(phone.sees("For every comic")).isTrue()
    }

    @Test
    fun `the very first time the controls are there already, and leave as soon as somebody reads`() {
        phone.addComics()
        phone.graph.settings.hasRead = false
        phone.start()
        phone.tap(courier)
        phone.tap("Read chapter 1")
        phone.waitFor("Reading settings")
        drag(300f)
        phone.settle(12)
        assertThat(phone.sees("Reading settings")).isFalse()
        phone.back()
        phone.tap("chapter 1", first = true)
        phone.settle(12)
        assertThat(phone.sees("Reading settings")).isFalse()
    }

    @Test
    fun `whoever has read before an update isn't shown the controls`() {
        phone.graph.settings.hasRead = false
        startAt(courier, 1, 2, 0.4)
        phone.settle(12)
        assertThat(phone.sees("Reading settings")).isFalse()
        assertThat(phone.graph.settings.hasRead).isTrue()
    }

    @Test
    fun `whoever only answered a message is back in the chapter, and after hours in the library`() {
        startAt(courier, 1, 2, 0.4)
        drag(400f)
        phone.leave()
        val place = phone.progress(courier, 1)!!
        phone.startAgain()
        tapMiddle()
        assertThat(phone.sees(", chapter 2")).isTrue()
        assertThat(part(courier, 1)).isWithin(0.004).of(place.part)

        // Two steps lead out of it, as always.
        phone.startAgain()
        phone.back()
        phone.waitFor("More")
        phone.back()
        phone.waitFor("Continue")
        phone.startAgain()
        phone.waitFor("Continue")

        phone.startAgain(leftOpen = phone.chapters(courier)[1].id to System.currentTimeMillis() - 3 * 60 * 60_000)
        phone.waitFor("Continue")
        phone.startAgain(leftOpen = 4711L to System.currentTimeMillis())
        phone.waitFor("Continue")
    }

    @Test
    fun `the bars of the phone bring the controls of a strip, and one swipe from the side leaves it`() {
        startAt(courier, 1, 2, 0.4)
        fun behavior() = phone.ask { WindowCompat.getInsetsController(it.window, it.window.decorView).systemBarsBehavior }
        fun statusBar(isThere: Boolean) {
            val bar = WindowInsets.Type.statusBars()
            phone.ask { it.window.decorView.dispatchApplyWindowInsets(WindowInsets.Builder().setInsets(bar, Insets.of(0, if (isThere) 48 else 0, 0, 0)).setVisible(bar, isThere).build()) }
            phone.settle()
        }
        assertThat(behavior()).isEqualTo(WindowInsetsControllerCompat.BEHAVIOR_DEFAULT)
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        statusBar(false)
        assertThat(phone.sees("Reading settings")).isFalse()
        statusBar(true)
        phone.waitFor("Reading settings")
        // Page by page the first swipe from the side turns the page, and must not close the book.
        phone.press("Reading settings")
        phone.tap("Page by page")
        assertThat(behavior()).isEqualTo(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE)
    }

    @Test
    fun `several missing pages share one card, and reading goes on after them`() {
        val pages = samplePages("The last letter")
        phone.card.putCbz("Moss/Moss 1.cbz", *((1..35) - (2..4)).map { "$it.jpg" to pages[it % pages.size] }.toTypedArray())
        startAt("Moss", 0, 1, 0.3)
        phone.waitFor("Pages 2 to 4 are missing")
        assertThat(phone.sees("Page 3 is missing")).isFalse()
        repeat(3) { drag(1000f) }
        phone.leave()
        assertThat(phone.sees("are missing")).isFalse()
        assertThat(phone.progress("Moss", 0)!!.page).isAtLeast(4)
    }

    @Test
    fun `whoever listens hears the chapter and the place, and has everything without looking for it`() {
        startAt(courier, 1, 2, 0.4)
        val strip = compose.onNode(hasContentDescription("The bridge is out, chapter 2"))
        val percent = Math.round(part(courier, 1) * 100)
        compose.waitUntil(60_000) { strip.fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.StateDescription) { null } == "$percent percent" }
        fun actions() = strip.fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertThat(actions().map { it.label }).containsExactly("Next chapter", "Previous chapter", "Chapters", "Reading settings", "Save or share this page").inOrder()
        phone.ask { actions().first { it.label == "Reading settings" }.action() }
        phone.waitFor("For every comic")
        phone.closeSheet()
        phone.ask { actions().first().action() }
        phone.waitFor(", chapter 3")
    }

    private fun turnTwoPages() {
        phone.press("Reading settings")
        phone.tap("Two pages")
        closeSheet()
    }

    /** With a tap beside it, as nearly everybody does. On a phone on its side there is only room at the left and right. */
    private fun closeSheet() {
        compose.onAllNodes(androidx.compose.ui.test.isRoot()).onLast().performTouchInput { click(Offset(4f, 8f)) }
        phone.settle(12)
        assertThat(phone.sees("For every comic")).isFalse()
    }

    private fun tapMiddleAgain() {
        compose.onRoot().performTouchInput {
            down(center)
            up()
        }
        phone.settle()
    }

    @Test
    fun `a strip that moves by itself goes on until it is touched`() {
        startAt(courier, 1, 1, 0.2)
        phone.leave()
        val before = phone.progress(courier, 1)!!.part
        tapMiddle()
        // It moves for as long as there is something left, and the test would wait for that.
        phone.press("Reading settings")
        compose.mainClock.autoAdvance = false
        phone.tap("Start")
        repeat(3) { phone.settle() }
        assertThat(phone.sees("For every comic")).isFalse()
        assertThat(phone.sees("Chapters")).isFalse()
        repeat(100) { compose.mainClock.advanceTimeByFrame() }
        phone.settle()
        assertThat(phone.ask { activity -> activity.window.decorView.let { root -> generateSequence(listOf(root)) { views -> views.flatMap { v -> (v as? android.view.ViewGroup)?.let { g -> List(g.childCount, g::getChildAt) }.orEmpty() }.ifEmpty { null } }.flatten().any { it.keepScreenOn } } }).isTrue()
        compose.onRoot().performTouchInput {
            down(center)
            up()
        }
        phone.settle()
        compose.mainClock.autoAdvance = true
        phone.settle()
        phone.leave()
        val there = phone.progress(courier, 1)!!.part
        assertThat(there).isGreaterThan(before)
        phone.settle(20)
        phone.leave()
        assertThat(phone.progress(courier, 1)!!.part).isEqualTo(there)
    }

    @Test
    fun `changing from pages to a strip and back stays on the page`() {
        startAt(kites, 1, 4, 0.6)
        tapMiddle()
        phone.press("Reading settings")
        phone.tap("Long strip")
        phone.leave()
        assertThat(phone.series(kites).chosenShape).isEqualTo(Shape.STRIP)
        assertThat(phone.progress(kites, 1)!!.page).isEqualTo(4)
        phone.tap("Page by page")
        phone.leave()
        assertThat(phone.progress(kites, 1)!!.page).isEqualTo(4)
    }

    @Test
    fun `volume keys move the strip once they are turned on`() {
        startAt(courier, 1, 2, 0.4)
        phone.key(KeyEvent.KEYCODE_VOLUME_DOWN)
        phone.leave()
        val before = phone.progress(courier, 1)!!.part
        phone.graph.settings.change { it.copy(volumeKeys = true) }
        phone.key(KeyEvent.KEYCODE_VOLUME_DOWN)
        phone.leave()
        val after = phone.progress(courier, 1)!!.part
        assertThat(after).isGreaterThan(before + 0.03)
        phone.key(KeyEvent.KEYCODE_VOLUME_UP)
        phone.leave()
        assertThat(phone.progress(courier, 1)!!.part).isWithin(0.003).of(before)
    }

    @Test
    fun `pages join without a gap on every width`() {
        // Pages of one flat colour. Any line between them, or beside them, would have another one.
        val page = java.io.ByteArrayOutputStream().also { out ->
            android.graphics.Bitmap.createBitmap(720, 211, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 60, 40)) }
                .compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        }.toByteArray()
        File(phone.card, courier).deleteRecursively()
        phone.card.putCbz("Flat/Flat 1.cbz", *(1..60).map { "%03d.png".format(it) to page }.toTypedArray())
        startAt("Flat", 0, 20, 0.3)
        for (width in listOf(320, 333, 347, 360, 393, 411)) {
            phone.size(width, 800)
            val screen = phone.screen()
            val odd = (0 until screen.height).filter { y -> listOf(0, screen.width / 2, screen.width - 1).any { x -> screen.getPixel(x, y).let { Color.red(it) !in 190..210 || Color.green(it) !in 50..70 } } }
            assertThat(odd).isEmpty()
        }
    }

    @Test
    fun `a missing page and a damaged one are shown at their place, and reading goes on`() {
        val pages = samplePages("The last letter")
        phone.card.putCbz("Moss/Moss 1.cbz", "1.jpg" to pages[0], "3.jpg" to pages[1].copyOf(pages[1].size / 2), "4.jpg" to pages[2], "5.jpg" to pages[3])
        startAt("Moss", 0, 1, 0.3)
        phone.waitFor("Page 2")
        drag(700f)
        assertThat(phone.sees("Page 3")).isTrue()
        repeat(8) { drag(1000f) }
        assertThat(phone.progress("Moss", 0)!!.finished).isTrue()
    }

    @Test
    fun `a chapter whose file is gone says so and leads back`() {
        phone.addComics()
        File(phone.card, courier).listFiles()!!.forEach { it.delete() }
        phone.start()
        phone.tap("The Lantern Courier")
        phone.tap("Read chapter 1")
        phone.shoot("gone")
        assertThat(phone.sees("isn’t there anymore") || phone.sees("gone")).isTrue()
    }

    /** Until nothing else opens the files, neither for a check nor for a picture. */
    private fun rest() = kotlinx.coroutines.runBlocking { phone.graph.library.rest() }
    private fun timesOpened(name: String) = TestStorage.opened.count { name in it }

    @Test
    fun `a file that takes long to open has its name on the screen meanwhile, and a way back`() {
        phone.addComics()
        rest()
        phone.start()
        phone.tap(courier, first = true)
        TestStorage.notYet = "bridge"
        phone.tap("The bridge is out", first = true)
        phone.waitFor("Opening")
        phone.settle()
        compose.onNodeWithText("Opening").assertIsDisplayed()
        compose.onNodeWithText("The bridge is out").assertIsDisplayed()
        phone.shoot("reader-opening")
        // It says that it is still at it.
        compose.mainClock.advanceTimeBy(8000)
        phone.waitFor("Still opening")
        phone.press("Back to the series")
        phone.waitFor("on this phone")

        phone.tap("The bridge is out", first = true)
        phone.waitFor("Opening")
        TestStorage.notYet = null
        phone.waitFor(" percent")
        phone.settle()
        assertThat(phone.sees("Opening")).isFalse()
        assertThat(phone.sees("Back to the series")).isFalse()
    }

    @Test
    fun `a file that opens at once never says that it is being opened`() {
        phone.addComics()
        rest()
        phone.start()
        phone.tap(courier, first = true)
        compose.mainClock.autoAdvance = false
        compose.onAllNodes(androidx.compose.ui.test.hasText("The bridge is out", substring = true))[0].performClick()
        repeat(100) {
            compose.mainClock.advanceTimeByFrame()
            assertThat(phone.sees("Opening")).isFalse()
            Thread.sleep(5)
        }
        compose.mainClock.autoAdvance = true
        phone.waitFor(" percent")
    }

    @Test
    fun `whoever goes on to a file that takes long to open sees that it is coming, and what was done ahead counts`() {
        phone.addComics()
        rest()
        phone.read(courier, 0, 5, 0.97)
        phone.start()
        TestStorage.opened.clear()
        // The reader opens it ahead, near the end of the one before it.
        TestStorage.notYet = "bridge"
        phone.tap("Continue")
        compose.waitUntil(60_000) { timesOpened("bridge") == 1 }
        toEnd()
        assertThat(phone.sees("Opening")).isFalse()
        phone.tap("Read chapter 2")
        phone.waitFor("Opening chapter 2")
        phone.settle()
        // The button itself says so, and nothing else.
        compose.onNodeWithText("Opening chapter 2").assertIsDisplayed()
        assertThat(phone.sees("Read chapter 2")).isFalse()
        phone.shoot("reader-opening-next")
        // Below the controls nobody would see it.
        tapMiddle()
        phone.settle()
        compose.onAllNodesWithText("Opening chapter 2").assertCountEquals(2).onLast().assertIsDisplayed()
        phone.shoot("reader-opening-next-controls")
        TestStorage.notYet = null
        phone.waitFor(", chapter 2")
        phone.settle()
        assertThat(phone.sees("Opening chapter 2")).isFalse()
        assertThat(timesOpened("bridge")).isEqualTo(1)
        phone.leave()
        assertThat(phone.progress(courier, 0)!!.finished).isTrue()
    }

    @Test
    fun `when chapters flow, one that somebody goes on to before it is open begins at its beginning, and isn't opened twice`() {
        phone.graph.settings.change { it.copy(flow = true) }
        phone.addComics()
        rest()
        phone.read(courier, 0, 5, 0.97)
        phone.start()
        TestStorage.opened.clear()
        TestStorage.notYet = "bridge"
        phone.tap("Continue")
        compose.waitUntil(60_000) { timesOpened("bridge") == 1 }
        tapMiddle()
        phone.press("Next chapter")
        phone.waitFor("Opening chapter 2")
        TestStorage.notYet = null
        phone.waitFor(", chapter 2")
        phone.settle(12)
        assertThat(timesOpened("bridge")).isEqualTo(1)
        phone.leave()
        phone.progress(courier, 1).let { assertThat((it?.page ?: 0) to (it?.inPage ?: 0.0)).isEqualTo(0 to 0.0) }
    }

    @Test
    fun `when chapters flow, one that is open below isn't opened a second time`() {
        phone.graph.settings.change { it.copy(flow = true) }
        phone.addComics()
        rest()
        phone.read(courier, 0, 5, 0.97)
        phone.start()
        TestStorage.opened.clear()
        phone.tap("Continue")
        phone.waitFor(" percent")
        compose.waitUntil(60_000) { timesOpened("bridge") == 1 }
        phone.settle(20)
        tapMiddle()
        phone.press("Next chapter")
        phone.waitFor(", chapter 2")
        phone.settle(12)
        assertThat(timesOpened("bridge")).isEqualTo(1)
        phone.leave()
        phone.progress(courier, 1).let { assertThat((it?.page ?: 0) to (it?.inPage ?: 0.0)).isEqualTo(0 to 0.0) }
    }

    @Test
    fun `a chapter whose end was seen is read, also if somebody moves in it while the next one opens`() {
        phone.addComics()
        rest()
        phone.read(courier, 0, 2, 0.4)
        phone.start()
        TestStorage.notYet = "bridge"
        phone.tap("Continue")
        phone.waitFor(" percent")
        tapMiddle()
        phone.settle()
        compose.onNode(hasContentDescription("Place in the chapter")).performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
        phone.waitFor("Back to")
        tapMiddleAway()
        phone.key(KeyEvent.KEYCODE_SPACE)
        // Until the place at the end is written down.
        compose.mainClock.advanceTimeBy(1500)
        phone.tap("Read chapter 2")
        phone.waitFor("Opening chapter 2")
        repeat(2) { compose.onRoot().performTouchInput { swipe(Offset(width / 2f, height * 0.3f), Offset(width / 2f, height * 0.8f), 400) } }
        phone.settle()
        TestStorage.notYet = null
        phone.waitFor(", chapter 2")
        phone.leave()
        assertThat(phone.progress(courier, 0)!!.finished).isTrue()
    }

    @Test
    fun `in the middle of a chapter it is said too that another one is being opened, and nobody has to wait for that`() {
        phone.addComics()
        rest()
        phone.read(courier, 0, 2, 0.4)
        phone.start()
        TestStorage.notYet = "bridge"
        phone.tap("Continue")
        phone.waitFor(" percent")
        tapMiddle()
        phone.press("Chapters")
        phone.tap("The bridge is out", first = true)
        phone.waitFor("Opening chapter 2")
        phone.settle()
        compose.onNodeWithText("Opening chapter 2").assertIsDisplayed()
        phone.shoot("reader-opening-other")
        phone.film("reader-opening-other-controls") {
            compose.onRoot().performTouchInput {
                down(center)
                up()
            }
        }
        compose.onNodeWithText("Opening chapter 2").assertIsDisplayed()
        phone.press("Chapters")
        phone.tap("The wrong address", first = true)
        phone.waitFor("The wrong address, chapter 3")
        phone.settle()
        assertThat(phone.sees("Opening")).isFalse()
        TestStorage.notYet = null
        phone.settle(12)
        assertThat(phone.sees("The wrong address, chapter 3")).isTrue()
    }

    @Test
    fun `Try again says that it is trying, also if that fails at once`() {
        phone.addComics()
        rest()
        val file = File(phone.card, courier).listFiles()!!.first { "bridge" in it.name }
        val aside = file.readBytes()
        file.delete()
        phone.start()
        phone.tap(courier, first = true)
        phone.tap("The bridge is out", first = true)
        phone.waitFor("Chapter 2 isn’t there anymore")
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Try again").performClick()
        compose.waitUntil(60_000) {
            compose.mainClock.advanceTimeByFrame()
            phone.sees("Trying again")
        }
        // By now it is known that the file still isn't there. But somebody has to be able to read it.
        repeat(20) {
            Thread.sleep(15)
            compose.mainClock.advanceTimeByFrame()
        }
        compose.onNodeWithText("Trying again").assertIsDisplayed()
        compose.mainClock.autoAdvance = true
        phone.waitFor("Try again")
        assertThat(phone.sees("Chapter 2 isn’t there anymore")).isTrue()

        // It is there again, but it takes its time.
        file.writeBytes(aside)
        TestStorage.notYet = "bridge"
        phone.tap("Try again")
        phone.settle(12)
        compose.onNodeWithText("Trying again").assertIsDisplayed()
        phone.shoot("reader-trying-again")
        assertThat(phone.sees("Opening")).isFalse()
        TestStorage.notYet = null
        phone.waitFor(" percent")
        assertThat(phone.sees("Trying again")).isFalse()
    }

    @Test
    fun `a file from another app opens in the reader`() {
        val tree = TestStorage.show(phone.card)
        phone.open(TestStorage.file(tree, "Salt Tower/Salt Tower 002.cbz"))
        tapMiddle()
        assertThat(phone.sees("Salt Tower")).isTrue()
        phone.back()
        assertThat(phone.sees("1 chapter")).isTrue()
    }

    @Test
    fun `after Android closed the app, the reader is in the chapter that was being read`() {
        startAt(courier, 0, 5, 0.97)
        toEnd()
        repeat(3) { drag(700f) }
        phone.leave()
        val place = phone.progress(courier, 1)!!
        phone.restart()
        phone.leave()
        tapMiddle()
        assertThat(phone.sees(", chapter 2")).isTrue()
        assertThat(phone.progress(courier, 1)!!.part).isWithin(0.004).of(place.part)
    }

    @Test
    fun `a next chapter that can't be opened says so on an empty screen`() {
        File(phone.card, courier).listFiles()!!.first { "bridge" in it.name }.writeText("Rar!")
        startAt(courier, 0, 5, 0.97)
        toEnd()
        drag(700f)
        phone.waitFor("Chapter 2 can’t be opened")
        assertThat(phone.sees("Page ")).isFalse()
        assertThat(phone.sees("Read chapter 2")).isFalse()
    }

    @Test
    fun `a file from another app takes the place of the open one, and the reader stays as it should`() {
        startAt(courier, 1, 2, 0.4)
        phone.graph.settings.change { it.copy(volumeKeys = true) }
        phone.handOver(TestStorage.file(TestStorage.show(phone.card), "Salt Tower/" + File(phone.card, "Salt Tower").list()!!.min()))
        val awake = phone.ask { activity -> activity.window.decorView.let { root -> generateSequence(listOf(root)) { views -> views.flatMap { v -> (v as? android.view.ViewGroup)?.let { g -> List(g.childCount, g::getChildAt) }.orEmpty() }.ifEmpty { null } }.flatten().any { it.keepScreenOn } } }
        assertThat(awake).isTrue()
        assertThat(phone.ask { it.requestedOrientation }).isEqualTo(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)
        val before = compose.onRoot().let { phone.screen() }
        phone.key(KeyEvent.KEYCODE_VOLUME_DOWN)
        assertThat(phone.screen().sameAs(before)).isFalse()
        // One step back is the series, and the next one the library.
        phone.back()
        phone.waitFor("More")
        assertThat(phone.sees("Salt Tower")).isTrue()
        phone.back()
        phone.waitFor("Library")
    }

    @Test
    fun `the controls open from a card, with a key and without a touch`() {
        val pages = samplePages("The last letter")
        phone.card.putCbz("Moss/Moss 1.cbz", "1.jpg" to pages[0], "3.jpg" to pages[1], "4.jpg" to pages[2], "5.jpg" to pages[3])
        phone.addComics()
        kotlinx.coroutines.runBlocking { phone.graph.library.chooseShape(phone.series("Moss").id, Shape.PAGES) }
        phone.read("Moss", 0, 1, 0.3)
        phone.start()
        phone.tap("Continue")
        phone.waitFor("Page 2 is missing")
        tapMiddle()
        phone.key(KeyEvent.KEYCODE_DPAD_DOWN)
        tapMiddleAway()
        phone.key(KeyEvent.KEYCODE_ENTER)
        assertThat(phone.sees("Chapters")).isTrue()
        tapMiddleAway()
        compose.onNode(hasStateDescription("Page 3 of 5")).performSemanticsAction(SemanticsActions.OnClick)
        phone.settle()
        assertThat(phone.sees("Chapters")).isTrue()
    }

    private fun tapMiddleAway() {
        compose.onRoot().performTouchInput {
            down(center)
            up()
        }
        phone.settle(12)
        assertThat(phone.sees("Chapters")).isFalse()
    }

    @Test
    fun `a phone in Arabic turns the pages the way the book says`() {
        phone.size(360, 800, language = "ar")
        phone.addComics()
        phone.read(kites, 0, 0, 0.0)
        phone.start()
        phone.tap("Read chapter 1")
        compose.onRoot().performTouchInput { swipeRight(startX = width * 0.2f, endX = width * 0.9f) }
        phone.settle()
        phone.leave()
        assertThat(phone.progress(kites, 0)!!.page).isEqualTo(1)
    }

    @Test
    fun `a chapter of one short picture counts as read once it was on the screen`() {
        phone.card.putCbz("Notice/Notice 1.cbz", "1.jpg" to samplePages("The last letter")[0].let { page ->
            val whole = android.graphics.BitmapFactory.decodeByteArray(page, 0, page.size)
            java.io.ByteArrayOutputStream().also { android.graphics.Bitmap.createBitmap(whole, 0, 0, whole.width, whole.width / 2).compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        })
        phone.card.putCbz("Notice/Notice 2.cbz", *numbered(samplePages("The last letter")))
        phone.addComics()
        kotlinx.coroutines.runBlocking { phone.graph.library.chooseShape(phone.series("Notice").id, Shape.STRIP) }
        phone.read("Notice", 0, 0, 0.0)
        phone.start()
        phone.tap("Read chapter 1")
        phone.leave()
        assertThat(phone.progress("Notice", 0)!!.finished).isTrue()
    }

    /** The controls without a finger, as a screen reader opens them. */
    private fun controlsWithoutTouch() = compose.onAllNodes(androidx.compose.ui.test.SemanticsMatcher("shows the controls") {
        it.config.getOrElseNullable(SemanticsActions.OnClick) { null }?.label == "show the controls"
    })[0].performSemanticsAction(SemanticsActions.OnClick)

    @Test
    fun `a chapter with nothing to see doesn't count as read`() {
        phone.card.putCbz("Moss/Moss 1.cbz", "1.jpg" to "no".toByteArray(), "2.jpg" to "picture".toByteArray())
        phone.card.putCbz("Moss/Moss 2.cbz", *numbered(samplePages("The last letter")))
        phone.addComics()
        kotlinx.coroutines.runBlocking { phone.graph.library.chooseShape(phone.series("Moss").id, Shape.STRIP) }
        phone.start()
        phone.handOver(TestStorage.file(TestStorage.show(phone.card), "Moss/Moss 1.cbz"))
        phone.waitFor("Page 1 isn’t a picture")
        repeat(2) { drag(700f) }
        phone.leave()
        assertThat(phone.progress("Moss", 0)).isNull()
    }

    @Test
    fun `the next book starts at its first page, not where the last one ended`() {
        phone.addComics()
        val last = phone.chapters(kites)[0].pages - 1
        phone.read(kites, 0, last, 0.9)
        phone.start()
        phone.tap("Continue")
        // This book goes from right to left.
        compose.onRoot().performTouchInput { swipeRight(startX = width * 0.2f, endX = width * 0.9f) }
        phone.settle()
        phone.tap("Read chapter 2")
        phone.settle(12)
        phone.leave()
        assertThat(phone.progress(kites, 0)!!.finished).isTrue()
        phone.progress(kites, 1).let { assertThat((it?.page ?: 0) to (it?.finished ?: false)).isEqualTo(0 to false) }
    }

    @Test
    fun `after Android closed the app at the end of a chapter, the reader is at the end`() {
        startAt(courier, 0, 5, 0.97)
        repeat(2) { drag(500f) }
        phone.leave()
        val place = phone.progress(courier, 0)!!
        assertThat(place.finished).isTrue()
        phone.restart()
        phone.leave()
        assertThat(phone.progress(courier, 0)!!.let { it.page to it.finished }).isEqualTo(place.page to true)
        assertThat(place.page).isEqualTo(5)
    }

    @Test
    fun `two quick taps open one reader, and the same file twice opens it again`() {
        phone.addComics()
        phone.read(courier, 1, 2, 0.4)
        phone.start()
        phone.waitFor("Continue")
        phone.tapTwice("Continue")
        phone.back()
        // The Library, and not a second reader below the first.
        assertThat(phone.sees("Library")).isTrue()

        val file = TestStorage.file(TestStorage.show(phone.card), "Salt Tower/" + File(phone.card, "Salt Tower").list()!!.min())
        phone.handOver(file)
        phone.handOver(file)
        tapMiddle()
        assertThat(phone.sees("Salt Tower")).isTrue()
    }

    @Test
    fun `Enter hides the controls again, and a screen reader can open them`() {
        phone.addComics()
        phone.read(kites, 0, 0, 0.1)
        phone.start()
        phone.tap("Continue")
        phone.key(KeyEvent.KEYCODE_ENTER)
        assertThat(phone.sees("Chapters")).isTrue()
        phone.key(KeyEvent.KEYCODE_MENU)
        phone.settle(12)
        assertThat(phone.sees("Chapters")).isFalse()
        controlsWithoutTouch()
        phone.settle()
        assertThat(phone.sees("Chapters")).isTrue()
    }

    private fun lookAgain() {
        kotlinx.coroutines.runBlocking { phone.graph.library.lookAgain() }
        phone.settle(12)
    }

    @Test
    fun `a chapter that is moved to another series while it is open keeps its place there`() {
        startAt(courier, 1, 2, 0.4)
        val file = File(phone.card, courier).listFiles()!!.first { "bridge" in it.name }
        TestStorage.move("$courier/${file.name}", "Salt Tower/${file.name}")
        lookAgain()
        drag(500f)
        phone.leave()
        assertThat(phone.chapters("Salt Tower").map { it.number }).containsExactly("1", "2", "2").inOrder()
        val place = phone.progress("Salt Tower", 2)!!
        assertThat(place.page).isAtLeast(2)
        phone.restart()
        phone.leave()
        phone.progress("Salt Tower", 2)!!.let {
            assertThat(it.page).isEqualTo(place.page)
            assertThat(it.inPage).isWithin(0.004).of(place.inPage)
        }
        tapMiddle()
        assertThat(phone.sees(", chapter 2")).isTrue()
        phone.press("Chapters")
        assertThat(phone.sees("3 chapters")).isTrue()
    }

    @Test
    fun `back from a series that isn't there anymore leads to the library`() {
        phone.addComics()
        phone.start()
        phone.tap(courier, first = true)
        phone.waitFor("on this phone")
        phone.tap("Read chapter 1", first = true)
        phone.settle(12)
        for (name in File(phone.card, courier).list()!!) TestStorage.move("$courier/$name", "Salt Tower/$name")
        lookAgain()
        phone.back()
        phone.settle(12)
        phone.waitFor("Kite Season")
        assertThat(phone.sees(courier)).isFalse()
    }
}
