package io.github.abuctf.yomu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.view.KeyEvent
import androidx.activity.BackEventCompat
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.core.content.edit
import androidx.core.graphics.get
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Sort
import io.github.abuctf.yomu.look.Frames
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** The three tabs, and what holds from one screen to the next. */
@RunWith(AndroidJUnit4::class)
class TabsTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val shelf = TestSource()
    private lateinit var phone: Phone
    private val titles = List(40) { "Comic %02d".format(it + 1) }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        val free = TestShelf(shelf, *List(12) { TestShelf.Comic("Free %02d".format(it + 1), listOf(listOf("Mystery", "Fantasy", "Comedy")[it % 3]), 6, moods = listOf(listOf("Funny", "Quiet")[it % 2])) }.toTypedArray())
        phone = Phone(compose, temporary.newFolder("Comics"), shelf, free = free)
        phone.size(360, 640)
        val page = samplePages("The last letter").first()
        for (title in titles) phone.card.putCbz("$title/$title - Chapter 1.cbz", "1.jpg" to page.named(title))
        phone.addComics()
        phone.graph.settings.change { it.copy(sort = Sort.TITLE) }
        phone.start()
    }

    @After
    fun tearDown() {
        phone.close()
        shelf.close()
    }

    private fun swipe() {
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.2f) }
        phone.settle()
    }

    private fun isOpen(tab: String) = compose.onNode(hasText(tab) and hasClickAction() and isSelectable()).assertIsSelected()
    private fun seen() = titles.filter { phone.sees(it) }

    /** What only the top of the Library has. A comic can be there twice: in its place, and as the one to go on with. */
    private fun isAtTop() = phone.sees("All ${titles.size}")

    private fun isDiscover() = phone.sees("Search for a title")

    @Test
    fun `each tab is where somebody left it`() {
        assertThat(isAtTop()).isTrue()
        repeat(3) { swipe() }
        val seen = seen()
        assertThat(isAtTop()).isFalse()
        phone.tap("Discover")
        repeat(2) { swipe() }
        val rows = listOf("Mystery", "Fantasy", "Comedy", "Add your own comics", "Open files on this phone").filter { phone.sees(it) }
        phone.tap("Downloads")
        phone.tap("Library")
        assertThat(seen()).isEqualTo(seen)
        phone.tap("Discover")
        assertThat(listOf("Mystery", "Fantasy", "Comedy", "Add your own comics", "Open files on this phone").filter { phone.sees(it) }).isEqualTo(rows)
    }

    @Test
    fun `a filter stays until the app is closed`() {
        phone.read(titles[5], 0, 0, 1.0, finished = true)
        phone.tap("Finished")
        // That one, and the one to go on with.
        val seen = seen()
        assertThat(seen).contains(titles[5])
        assertThat(seen.size).isAtMost(2)
        phone.tap("Discover")
        phone.tap("Library")
        assertThat(seen()).isEqualTo(seen)
        // And also if Android closes it in the meantime.
        phone.restart()
        assertThat(seen()).isEqualTo(seen)
    }

    @Test
    fun `a tap on the tab that is open goes back to its top`() {
        repeat(8) { swipe() }
        assertThat(isAtTop()).isFalse()
        phone.tap("Library")
        phone.settle(12)
        assertThat(isAtTop()).isTrue()
        // It is a list again after that, and stays where it is.
        swipe()
        val seen = seen()
        phone.settle()
        assertThat(seen()).isEqualTo(seen)
    }

    @Test
    fun `on Search the tab it was opened from stays lit, and a tap on it goes back there`() {
        phone.press("Search")
        assertThat(phone.sees("Downloads")).isTrue()
        assertThat(isAtTop()).isFalse()
        isOpen("Library")
        phone.tap("Library")
        isOpen("Library")
        assertThat(isAtTop()).isTrue()
        phone.search()
        isOpen("Discover")
        phone.tap("Discover")
        // It has left the search, so there is only one step back to the first tab.
        phone.back()
        isOpen("Library")
    }

    @Test
    fun `where a comic is open there are no tabs, and back leads to where the tab was`() {
        repeat(2) { swipe() }
        val seen = seen()
        phone.tap(seen[seen.size / 2], first = true)
        assertThat(phone.sees("Discover")).isFalse()
        phone.back()
        assertThat(seen()).isEqualTo(seen)
        isOpen("Library")
    }

    @Test
    fun `back leads from any tab to the first one, and only then out of the app`() {
        phone.tap("Downloads")
        phone.tap("Discover")
        phone.back()
        isOpen("Library")
        assertThat(isAtTop()).isTrue()
    }

    @Test
    fun `every screen says its name when it comes`() {
        phone.connect(shelf)
        fun says(name: String) = assertWithMessage(name).that(compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle)).fetchSemanticsNodes().map { it.config[SemanticsProperties.PaneTitle] }).containsExactly(name)
        says("Library")
        phone.press("Settings")
        says("Settings")
        for ((row, name) in listOf("When Yomu is closed" to "Keep your downloads going", "Storage" to "Storage", "Credits and licenses" to "Credits and licenses")) {
            compose.onNodeWithText(row).performScrollTo()
            phone.tap(row)
            says(name)
            phone.back()
        }
        phone.back()
        phone.tap("Downloads")
        says("Downloads")
        phone.tap("Discover")
        says("Discover")
        phone.tap("Search for a title")
        says("Search")
        phone.scrollTo("Open Shelf")
        phone.tap("Open Shelf")
        says("Open Shelf")
        phone.press("More")
        phone.tap("Change the address or the sign-in")
        phone.waitFor("Sign in again")
        says("Sign in again")
        phone.back()
        phone.back()
        phone.scrollTo("See all 12 comics")
        phone.tap("See all 12 comics")
        says("All 12 comics")
        phone.back()
        phone.back()
        phone.tap("Search for a title")
        says("Search")
        phone.type("tower of")
        phone.waitFor("On their official sites")
        phone.waitFor("Tower of God")
        phone.tap("Tower of God")
        says("Tower of God")
    }

    private fun press(code: Int, meta: Int = 0) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) phone.ask { it.dispatchKeyEvent(KeyEvent(0, 0, action, code, 0, meta)) }
        phone.settle()
    }

    @Test
    fun `on a keyboard Escape goes back, and Ctrl with F opens Search from everywhere`() {
        phone.tap(titles[1], first = true)
        press(KeyEvent.KEYCODE_F, KeyEvent.META_CTRL_ON)
        phone.waitFor("Downloads")
        assertThat(isAtTop()).isFalse()
        press(KeyEvent.KEYCODE_ESCAPE)
        assertWithMessage("back on the page of the comic").that(phone.sees("Discover")).isFalse()
        press(KeyEvent.KEYCODE_ESCAPE)
        isOpen("Library")
        phone.search()
        press(KeyEvent.KEYCODE_ESCAPE)
        isOpen("Discover")
        assertWithMessage("and one step for one press").that(phone.ask { it.isFinishing }).isFalse()
    }

    @Test
    fun `what was read shows as soon as the chapter is closed, and the library isn't counted after every page`() = test {
        val graph = phone.graph
        val series = phone.series(titles[3])
        val seen = java.util.concurrent.CopyOnWriteArrayList<Double>()
        fun place() = graph.known.library.value?.second?.get(series.id)?.part
        val watching = launch(Dispatchers.Default) { graph.known.library.collect { all -> all?.second?.get(series.id)?.part?.let(seen::addIfAbsent) } }
        graph.isReading.value = true
        phone.read(titles[3], 0, 0, 0.1)
        withTimeout(60_000) { while (place() != 0.1) delay(20) }
        for (part in 2..6) {
            phone.read(titles[3], 0, 0, part / 10.0)
            // Whoever asks the database hears of it, so there was time for the others too.
            graph.library.nexts.first { it.getValue(series.id).part == part / 10.0 }
        }
        graph.isReading.value = false
        withTimeout(60_000) { while (place() != 0.6) delay(20) }
        watching.cancel()
        // The first can have been on its way twice.
        assertThat(seen.size).isAtMost(3)
    }

    @Test
    fun `a file from another app is still there after Android closed Yomu, until somebody is done with it`() {
        val folder = phone.card.resolve("Moss").apply { mkdirs() }
        File(folder, "Moonlit 04.cbz").writeBytes("Rar!".toByteArray() + ByteArray(5000))
        phone.handOver(TestStorage.file(TestStorage.show(phone.card), "Moss/Moonlit 04.cbz"))
        phone.waitFor("This is a CBR file")
        phone.restart()
        phone.waitFor("This is a CBR file")
        phone.tap("Close")
        phone.restart()
        assertThat(phone.sees("This is a CBR file")).isFalse()
        isOpen("Library")
    }

    @Test
    fun `the three steps come by themselves, and then nothing else is asked in this visit`() = test {
        org.robolectric.shadows.ShadowBuild.setManufacturer("INFINIX")
        phone.read(titles[3], 0, 0, 0.1)
        val page = samplePages("The last letter").first()
        shelf.put("Free 01", *Array(12) { "${it + 1}. Night ${it + 1}" to listOf(page.named("$it")) })
        phone.tap("Discover")
        phone.scrollTo("Free 01")
        phone.tap("Free 01", first = true)
        phone.waitFor("Hana Seo")
        phone.press("Choose how many chapters to download")
        phone.tap("Download 10 chapters")
        phone.waitFor("Lock it in recent apps")
        compose.onNodeWithText("Lock it in recent apps").assertIsDisplayed()
        assertWithMessage("nobody asked to hear of these").that(phone.graph.background.waitedFor.value).isEmpty()
        phone.shoot("steps-after-download")
        phone.size(320, 640, text = 2f)
        phone.shoot("steps-after-download-200")
        assertThat(phone.graph.asks.mayAsk(Ask.NOTES)).isFalse()
    }

    @Test
    fun `the three steps don't come over a chapter, and not to somebody who has opened them before`() {
        org.robolectric.shadows.ShadowBuild.setManufacturer("INFINIX")
        val trial = phone.graph.background.beat.trial
        phone.read(titles[3], 0, 0, 0.1)
        phone.tap("Read chapter 1")
        compose.waitUntil(60_000) { phone.graph.isReading.value }
        trial.offer()
        phone.settle(60)
        assertThat(phone.sees("Lock it in recent apps")).isFalse()
        phone.back()
        phone.waitFor("Lock it in recent apps")
        assertThat(trial.isWanted.value).isFalse()
    }

    @Test
    fun `whoever has found the three steps in the settings doesn't get them once more`() {
        org.robolectric.shadows.ShadowBuild.setManufacturer("INFINIX")
        val trial = phone.graph.background.beat.trial
        phone.press("Settings")
        compose.onNodeWithText("When Yomu is closed").performScrollTo().performClick()
        phone.waitFor("Lock it in recent apps")
        phone.back()
        trial.offer()
        assertThat(trial.isWanted.value).isFalse()
    }

    @Test
    fun `a message stays when somebody goes to another tab, and leaves by itself`() {
        phone.graph.isFull.tryEmit(Unit)
        phone.waitFor("Yomu couldn’t save that")
        phone.tap("Discover")
        assertThat(phone.sees("Yomu couldn’t save that")).isTrue()
        phone.settle(60)
        assertThat(phone.sees("Yomu couldn’t save that")).isFalse()
    }

    /** The screen at this very moment, without waiting for anything. */
    private fun frame(): Bitmap {
        val file = File("build/shots/frame.png")
        captureScreenRoboImage(file.path)
        return BitmapFactory.decodeFile(file.path)
    }

    /** How much of two pictures differs so that somebody sees it, in percent. */
    private fun differs(one: Bitmap, other: Bitmap, from: Int = 0, to: Int = one.height): Double {
        fun far(a: Int, b: Int) = maxOf(abs(Color.red(a) - Color.red(b)), abs(Color.green(a) - Color.green(b)), abs(Color.blue(a) - Color.blue(b))) > 24
        val points = (0 until one.width step 4).flatMap { x -> (from until to step 4).map { x to it } }
        return 100.0 * points.count { (x, y) -> far(one[x, y], other[x, y]) } / points.size
    }

    /** What is seen of it after [ms] milliseconds each, one after the other. */
    private fun film(vararg ms: Long, start: () -> Unit): List<Bitmap> {
        compose.mainClock.autoAdvance = false
        start()
        val seen = ms.map { long ->
            // What a page shows is read on other threads meanwhile.
            repeat((long / 16).toInt()) {
                compose.waitForIdle()
                compose.mainClock.advanceTimeByFrame()
                Thread.sleep(10)
            }
            frame()
        }
        compose.mainClock.autoAdvance = true
        return seen
    }

    @Test
    fun `a comic opens out of the card that was touched and closes into it, and nothing jumps at the end`() {
        phone.scrollTo(titles[4])
        val list = phone.screen()
        val card = compose.onNodeWithContentDescription(titles[4], substring = true)
        val height = card.fetchSemanticsNode().boundsInRoot.run { top.toInt() to bottom.toInt() }
        val opening = film(48, 600) { card.performClick() }
        // What isn't near the card is still there when the plain fade would already have taken it away.
        assertThat(differs(list, opening[0], if (height.first > list.height - height.second) 0 else (height.second + list.height) / 2, if (height.first > list.height - height.second) height.first / 2 else list.height)).isLessThan(10.0)
        assertThat(differs(opening[1], phone.screen())).isLessThan(1.0)
        val closing = film(600) { phone.ask { it.onBackPressedDispatcher.onBackPressed() } }
        assertThat(differs(closing[0], phone.screen())).isLessThan(1.0)
        assertThat(differs(list, phone.screen())).isLessThan(1.0)
        // A finger that swipes back and thinks better of it leaves all as it was, and after that the page still finds its card.
        card.performClick()
        val page = phone.screen()
        fun at(far: Float) = BackEventCompat(20f + 300 * far, 800f, far, BackEventCompat.EDGE_LEFT)
        phone.ask { it.onBackPressedDispatcher.dispatchOnBackStarted(at(0f)) }
        phone.ask { it.onBackPressedDispatcher.dispatchOnBackProgressed(at(0.6f)) }
        assertThat(differs(page, phone.screen())).isGreaterThan(20.0)
        phone.ask { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
        assertThat(differs(page, phone.screen())).isLessThan(1.0)
        val again = film(304, 600) { phone.ask { it.onBackPressedDispatcher.onBackPressed() } }
        assertThat(differs(list, again[0])).isLessThan(3.0)
        assertThat(differs(list, again[1])).isLessThan(1.0)
    }

    @Test
    fun `a tap right after going back opens the cover that it hits, and never something on the page that is closing`() {
        phone.scrollTo(titles[4])
        fun at(title: String) = compose.onNodeWithContentDescription(title, substring = true).fetchSemanticsNode().boundsInRoot
        val card = at(titles[4])
        // The one to go on with has its name at the top, and no cover down here.
        fun isCover(title: String) = compose.onAllNodesWithContentDescription(title, substring = true).fetchSemanticsNodes().size == 1
        val other = titles.filter { it != titles[4] && isCover(it) && at(it).height > card.height - 1 }.maxBy { (at(it).center - card.center).getDistance() }
        val there = at(other).center
        fun touch(where: Offset) = compose.onRoot().performTouchInput { click(where) }
        fun open() {
            compose.onNodeWithContentDescription(titles[4], substring = true).performClick()
            phone.waitFor("Back")
            phone.settle()
        }
        // Nearly all of the page is still there. Its buttons are not where they seem to be, so none of them does anything.
        open()
        film(48) { phone.ask { it.onBackPressedDispatcher.onBackPressed() } }
        film(16) { touch(card.center) }
        phone.settle()
        assertThat(phone.sees("Back")).isFalse()
        assertThat(at(titles[4])).isEqualTo(card)
        open()
        film(208) { phone.ask { it.onBackPressedDispatcher.onBackPressed() } }
        film(16) { touch(there) }
        phone.settle()
        assertThat(phone.sees("Back")).isTrue()
        assertThat(phone.sees(other)).isTrue()
        assertThat(phone.sees(titles[4])).isFalse()
    }

    @Test
    fun `a phone that draws a growing page too late gets the plain fade, until the next update`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val frames = Frames(context)
        frames.add(many = 2, all = 20)
        repeat(3) { frames.add(many = 8, all = 20) }
        assertThat(frames.areInTime).isFalse()
        assertThat(Frames(context).areInTime).isFalse()
        // Another version may be faster.
        context.getSharedPreferences("frames", Context.MODE_PRIVATE).edit { putInt("version", 1) }
        assertThat(Frames(context).areInTime).isTrue()
    }

    @Test
    fun `no frame between two tabs is empty`() {
        phone.tap("Discover")
        compose.mainClock.autoAdvance = false
        for ((tab, isThere) in listOf("Library" to ::isAtTop, "Discover" to ::isDiscover)) {
            compose.onNodeWithText(tab).performClick()
            repeat(6) { frame ->
                compose.waitForIdle()
                compose.mainClock.advanceTimeByFrame()
                assertWithMessage("$tab, frame $frame").that(isAtTop() || isDiscover()).isTrue()
            }
            assertWithMessage(tab).that(isThere()).isTrue()
        }
        compose.mainClock.autoAdvance = true
    }
}
