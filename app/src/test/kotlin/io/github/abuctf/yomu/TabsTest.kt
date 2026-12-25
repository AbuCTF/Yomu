package io.github.abuctf.yomu

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Sort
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
    fun `on Search the tabs are still there, and Discover is the one it belongs to`() {
        phone.press("Search")
        assertThat(phone.sees("Downloads")).isTrue()
        isOpen("Discover")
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
    fun `a message stays when somebody goes to another tab, and leaves by itself`() {
        phone.graph.isFull.tryEmit(Unit)
        phone.waitFor("Your phone is full")
        phone.tap("Discover")
        assertThat(phone.sees("Your phone is full")).isTrue()
        phone.settle(60)
        assertThat(phone.sees("Your phone is full")).isFalse()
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
