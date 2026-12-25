package io.github.abuctf.yomu

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.look.Look
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** The page of a comic, by hand and as pictures in app/build/shots, for each kind of picture that a comic can have. */
@RunWith(AndroidJUnit4::class)
class ComicPageTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val shelf = TestSource()
    private lateinit var phone: Phone

    private val names = listOf("The last letter", "The bridge is out", "The wrong address", "Rain on the roof")
    private fun days(count: Int, isNamed: Boolean = true): Array<Pair<String, List<ByteArray>>> {
        val pages = listOf("The last letter", "First wind").map(::samplePages)
        return Array(count) { (if (isNamed) "${it + 1}. ${names[it % 4]}" else "Chapter ${it + 1}") to pages[it % 2].map { page -> page.named("$it") } }
    }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        val free = TestShelf(
            shelf,
            TestShelf.Comic("Salt Tower", listOf("Adventure"), 8),
            TestShelf.Comic("Orbit Club", listOf("Mystery"), 5, hasScene = true, mature = true),
            TestShelf.Comic("Winter Line", listOf("Mystery"), 3, "CC BY-NC-ND 4.0"),
            TestShelf.Comic("Nobody Drew This One Yet", listOf("Mystery"), 3),
        )
        phone = Phone(compose, temporary.newFolder("Comics"), shelf, free = free)
        shelf.put("Salt Tower", *days(8, isNamed = false))
        shelf.put("Orbit Club", *days(5))
        shelf.put("Winter Line", *days(3))
        shelf.put("Nobody Drew This One Yet", *days(3))
        shelf.put("The Lantern Courier", *days(24))
    }

    @After
    fun tearDown() {
        phone.close()
        shelf.close()
    }

    private fun all(name: String) {
        phone.shoot("page-$name")
        phone.size(320, 640)
        phone.shoot("page-$name-320")
        phone.size(360, 800, text = 1.5f)
        phone.shoot("page-$name-large")
        phone.size(1280, 800)
        phone.shoot("page-$name-1280")
        phone.size(720, 1000)
        phone.shoot("page-$name-720")
        phone.size(800, 360)
        phone.shoot("page-$name-lying")
        phone.size(360, 800, look = Look.DIMMED)
        phone.shoot("page-$name-dimmed")
        phone.size(360, 800)
    }

    private fun open(title: String) {
        phone.size(360, 800)
        phone.start()
        phone.tap("Discover")
        phone.scrollTo("See all 4 comics")
        phone.tap("See all 4 comics")
        phone.scrollTo(title)
        phone.tap(title)
        phone.waitFor("By Hana Seo")
    }

    private fun ready(title: String, count: Int) = runBlocking {
        withTimeout(30_000) { phone.graph.library.shelf.first { shelf -> shelf.any { it.series.title == title && it.ready + it.read >= count } } }
    }

    private suspend fun download(title: String, count: Int): Long {
        val downloads = phone.graph.downloads
        val offer = downloads.look(shelf.search(title).items.first { it.title == title })
        return downloads.begin(offer, offer.list.chapters.take(count).mapTo(HashSet()) { it.key }, null).series.also { if (count > 0) ready(title, count) }
    }

    @Test
    fun `one with only a cover`() {
        open("Salt Tower")
        phone.waitFor("0.2 MB to download")
        all("cover")
    }

    @Test
    fun `one with a large picture says that it isn't for children, and can be read at once`() = test {
        open("Orbit Club")
        phone.waitFor("The bridge is out")
        assertThat(phone.sees("5 chapters, finished.")).isTrue()
        assertThat(phone.sees("Not for children")).isTrue()
        assertThat(phone.sees("CC BY 4.0")).isTrue()
        all("scene")
        // Only looking at it leaves the library as it is.
        assertThat(phone.graph.library.shelf.first()).isEmpty()
        phone.tap("Read chapter 1")
        withTimeout(10_000) { phone.graph.library.shelf.first { it.size == 1 } }
        ready("Orbit Club", 1)
        val origin = phone.graph.library.origin(phone.series("Orbit Club").id).first()!!
        assertThat(origin.keep).isEqualTo(Keep.PICKED)
        assertThat(origin.newToo).isFalse()
        phone.back()
        phone.waitFor("Chapter 1, on this phone")
        phone.shoot("page-scene-mine")
        assertThat(phone.sees("Not for children")).isTrue()
    }

    @Test
    fun `one that may not be changed stands whole`() {
        open("Winter Line")
        phone.waitFor("0.5 MB to download")
        assertThat(phone.sees("CC BY-NC-ND 4.0")).isTrue()
        all("whole")
    }

    @Test
    fun `one without a picture has its name in its place`() {
        open("Nobody Drew This One Yet")
        phone.waitFor("The bridge is out")
        all("name")
    }

    @Test
    fun `chapters can be chosen before the comic is in the library`() = test {
        open("Salt Tower")
        phone.waitFor("0.2 MB to download")
        phone.press("More")
        phone.waitFor("Its license")
        phone.tap("Choose chapters")
        phone.waitFor("Tap the chapters you want")
        assertWithMessage("nothing to do with nothing").that(phone.sees("Download 1")).isFalse()
        phone.press("Stop choosing")
        compose.onAllNodesWithText("Chapter 2", substring = true)[0].performTouchInput { longClick() }
        phone.waitFor("1 chosen")
        phone.tap("Chapter 4", first = true)
        phone.waitFor("2 chosen")
        phone.waitFor("Also pick chapter 3")
        phone.back()
        assertWithMessage("back only ends the choosing").that(phone.sees("chosen")).isFalse()
        assertThat(phone.graph.library.shelf.first()).isEmpty()
        compose.onAllNodesWithText("Chapter 2", substring = true)[0].performTouchInput { longClick() }
        phone.tap("Chapter 4", first = true)
        phone.tap("Download 2")
        ready("Salt Tower", 2)
        assertThat(phone.chapters("Salt Tower").filter { it.state == State.READY }.map { it.position }).containsExactly(1, 3)
        val origin = phone.graph.library.origin(phone.series("Salt Tower").id).first()!!
        assertThat(origin.keep).isEqualTo(Keep.PICKED)
        // It is still the same page, and it can be left from here.
        // The number may stand beside it, or in the same line.
        phone.waitFor("n this phone")
        phone.press("Back")
        phone.waitFor("All 4 comics")
    }

    @Test
    fun `turning a tablet at the top stays at the top`() {
        open("Salt Tower")
        phone.waitFor("0.2 MB to download")
        phone.size(1280, 800)
        phone.size(800, 1280)
        assertThat(phone.sees("Read chapter 1")).isTrue()
        phone.size(360, 800)
        assertThat(phone.sees("Read chapter 1")).isTrue()
    }

    @Test
    fun `without an answer it says so, and tries again`() {
        shelf.trouble = java.io.IOException()
        open("Salt Tower")
        phone.waitFor("Try again")
        phone.shoot("page-no-answer")
        shelf.trouble = null
        phone.tap("Try again")
        phone.waitFor("0.2 MB to download")
    }

    @Test
    fun `what was read is folded away, and any chapter is two taps away`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        download("The Lantern Courier", 20)
        phone.graph.library.setRead(phone.series("The Lantern Courier"), phone.chapters("The Lantern Courier").take(12), read = true)
        phone.read("The Lantern Courier", 12, 2, 0.4)
        shelf.most = 0
        phone.graph.downloads.get(phone.series("The Lantern Courier").id, phone.chapters("The Lantern Courier").slice(20..21))
        phone.tap("The Lantern Courier", first = true)
        phone.waitFor("Continue chapter 13")
        phone.waitFor("Show 12 read")
        assertThat(phone.sees("24 chapters, from Open Shelf. 13 to 20 are ready to read.")).isTrue()
        assertThat(phone.sees("Chapter 13, 3 of 6 pages read")).isTrue()
        assertThat(phone.sees("Chapter 12, read")).isFalse()
        all("mine")
        phone.tap("Show 12 read")
        phone.scrollTo("Chapter 12, read")
        phone.shoot("page-mine-unfolded")
        assertWithMessage("the bar stays at the top").that(phone.sees("Hide 12 read")).isTrue()
        phone.tap("Hide 12 read")
        phone.tap("Go to")
        phone.shoot("page-go-to")
        // One of those that were folded away.
        phone.type("9", into = "Go to chapter")
        phone.waitFor("Chapter 9, read")
        compose.onNode(hasText("Chapter 9, read", substring = true)).assertIsDisplayed()
        phone.shoot("page-go-to-9")
        phone.type("45", into = "Go to chapter")
        phone.waitFor("There’s no chapter 45. This is 24.")
        phone.shoot("page-go-to-45")
        phone.press("Close")
        compose.onNode(hasText("Chapter 24, ", substring = true)).assertIsDisplayed()
        phone.shoot("page-mine-end")
        phone.press("Back")
        phone.waitFor("Continue")
    }

    @Test
    fun `undo brings back the place in a chapter that was only started`() = test {
        phone.startInLibrary()
        download("The Lantern Courier", 6)
        phone.read("The Lantern Courier", 3, 2, 0.4)
        val before = phone.progress("The Lantern Courier", 3)!!
        phone.tap("The Lantern Courier", first = true)
        phone.press("More")
        phone.tap("Mark as read up to a chapter")
        phone.type("5", into = "Chapter")
        phone.tap("Mark 5 chapters as read")
        phone.waitFor("5 chapters marked as read")
        assertThat(phone.progress("The Lantern Courier", 3)!!.finished).isTrue()
        phone.tap("Undo")
        compose.waitUntil(10_000) { phone.progress("The Lantern Courier", 3)?.finished == false }
        assertThat(phone.progress("The Lantern Courier", 3)).isEqualTo(before)
        assertThat(phone.progress("The Lantern Courier", 4)).isNull()
    }

    @Test
    fun `everything else is behind one button`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        val id = download("The Lantern Courier", 6)
        phone.tap("The Lantern Courier", first = true)
        phone.press("More")
        phone.shoot("page-more")
        phone.size(320, 640, text = 1.5f)
        phone.shoot("page-more-large")
        phone.size(360, 800)
        phone.tap("Stay ahead")
        phone.shoot("page-keep")
        phone.tap("All chapters")
        assertThat(phone.graph.library.origin(id).first { it?.keep != Keep.PICKED }?.keep).isEqualTo(Keep.ALL)
        ready("The Lantern Courier", 24)
        phone.press("More")
        phone.tap("Reading settings")
        phone.shoot("page-reading")
        phone.tap("Pages")
        phone.press("More")
        phone.tap("Mark as read up to a chapter")
        phone.type("45", into = "Chapter")
        phone.waitFor("There is no such chapter")
        phone.type("10", into = "Chapter")
        phone.shoot("page-up-to")
        phone.tap("Mark 10 chapters as read")
        phone.waitFor("10 chapters marked as read")
        phone.waitFor("Read chapter 11")
        phone.tap("Undo")
        phone.waitFor("Read chapter 1")
        phone.press("More")
        phone.tap("Choose chapters")
        phone.waitFor("Tap the chapters you want")
        phone.shoot("page-choosing")
        phone.tap("Chapter 2, on this phone")
        phone.tap("Chapter 4, on this phone")
        phone.waitFor("Also pick chapter 3")
        phone.shoot("page-choosing-2")
        phone.size(1280, 800)
        phone.shoot("page-choosing-1280")
        phone.size(320, 640, text = 1.5f)
        phone.shoot("page-choosing-large")
    }

    @Test
    fun `a long comic has a handle, and rows that are lower`() = test {
        shelf.put("The Long Road", *Array(140) { "${it + 1}. ${names[it % 4]}" to samplePages("The last letter").take(1).map { page -> page.named("long $it") } })
        phone.size(360, 800)
        phone.startInLibrary()
        download("The Long Road", 3)
        phone.tap("The Long Road", first = true)
        phone.waitFor("140 chapters, from Open Shelf. 1 to 3 are ready to read.")
        phone.shoot("page-long")
        phone.scrollTo("Chapter 90, 50 KB")
        phone.shoot("page-long-90")
        compose.onAllNodesWithText("Chapter 90, ", substring = true)[0].performTouchInput { longClick() }
        phone.waitFor("1 chosen")
        assertWithMessage("held").that(phone.sees("More")).isTrue()
        phone.shoot("page-long-held")
        phone.press("More about this chapter")
        phone.shoot("page-chapter")
        phone.tap("Mark everything up to here as read")
        withTimeout(10_000) { phone.graph.library.chapters(phone.series("The Long Road").id).first { rows -> rows.map { it.isRead } == List(140) { it < 90 } } }
    }
}
