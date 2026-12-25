package io.github.abuctf.yomu

import android.graphics.Color
import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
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
    fun tearDown() = phone.close()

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
        assertThat(phone.sees("Chapter 2, ")).isTrue()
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
        assertThat(phone.sees("Chapter 2, ")).isTrue()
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
        assertThat(phone.sees("Chapter 2, page 4 of")).isTrue()
        turnTwoPages()
        phone.waitFor("Pages 4 and 5 of")
        assertThat(phone.sees("Chapter 2, pages 4 and 5 of")).isTrue()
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
        assertThat(phone.sees("Chapter 2, ")).isTrue()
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
        compose.onNode(androidx.compose.ui.test.hasContentDescription("Page 3 of 5")).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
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
        it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsActions.OnClick) { null }?.label == "Show or hide the controls"
    })[0].performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)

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
        assertThat(phone.sees("Chapter 2, ")).isTrue()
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
