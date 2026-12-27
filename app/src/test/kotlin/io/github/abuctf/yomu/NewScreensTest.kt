package io.github.abuctf.yomu

import android.graphics.Insets
import android.view.WindowInsets
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.filterToOne
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTextExactly
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.look.Look
import io.github.abuctf.yomu.search.isAtHome
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowDialog
import yomu.engine.Net
import yomu.sources.search.KnownTitle
import yomu.sources.search.OfficialPlace

/** Search, the sheet, picking and the Downloads tab, by hand and as pictures in app/build/shots. */
@RunWith(AndroidJUnit4::class)
class NewScreensTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val shelf = TestSource()
    private val home = TestSource("home", "My server", local = true)
    private lateinit var phone: Phone

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        val comics = listOf("Lantern Street" to "Mystery", "Salt Tower" to "Adventure", "Paper Tigers" to "Comedy", "Moss Kingdom" to "Fantasy", "Orbit Club" to "Science fiction", "Winter Line" to "Mystery", "Midnight Ramen" to "Everyday life", "Glass Harbor" to "Fantasy", "Kite Season" to "Everyday life", "The Lantern Courier" to "Fantasy")
        val strips = setOf("Midnight Ramen", "Kite Season", "Lantern Street", "The Lantern Courier")
        val far = listOf("Far away")
        val moods = mapOf("Midnight Ramen" to listOf("Quiet"), "Kite Season" to listOf("Funny"), "Glass Harbor" to listOf("Funny"), "Orbit Club" to far + "Funny", "Paper Tigers" to far + "Funny", "Salt Tower" to far, "Moss Kingdom" to far, "The Lantern Courier" to far, "Winter Line" to listOf("Dark"))
        val free = TestShelf(shelf, *comics.map { (title, genre) -> TestShelf.Comic(title, listOf(genre, "Adventure").distinct(), 6, if (title == "Winter Line") "CC BY-NC-ND 4.0" else "CC BY 4.0", mature = title == "Lantern Street", isStrip = title in strips, moods = moods[title].orEmpty()) }.toTypedArray())
        phone = Phone(compose, temporary.newFolder("Comics"), shelf, home, free = free)
        val strip = samplePages("The last letter")
        fun days(count: Int) = List(count) { "${it + 1}. ${listOf("The last letter", "The bridge is out", "The wrong address", "Rain on the roof")[it % 4]}" to strip.map { page -> page.named("$it") } }.toTypedArray()
        shelf.put("The Lantern Courier", *days(24))
        shelf.put("Lantern Street", *days(6))
        home.put("The Lantern Courier", *days(22))
        phone.lookup.titles += KnownTitle("1", "Lanterns Over Hwaseong", "화성의 등불", places = listOf(OfficialPlace("WEBTOON", "https://www.webtoons.com/en/", "en"), OfficialPlace("Tappytoon", "https://www.tappytoon.com/en/", "en")))
        phone.lookup.titles += KnownTitle("2", "The Lantern Keeper")
    }

    @After
    fun tearDown() {
        phone.close()
        shelf.close()
        home.close()
    }

    private fun all(name: String) {
        phone.size(320, 640)
        phone.shoot("$name-320")
        phone.size(360, 800, text = 2f)
        phone.shoot("$name-large")
        phone.size(1100, 840)
        phone.shoot("$name-840")
        phone.size(800, 360)
        phone.shoot("$name-lying")
        phone.size(360, 800, look = Look.DIMMED)
        phone.shoot("$name-dimmed")
        phone.size(360, 800)
    }

    @Test
    fun `search, download, and read what arrived`() {
        phone.size(360, 800)
        phone.start()
        phone.search()
        phone.shoot("search")
        phone.type("lantern")
        phone.waitFor("Lantern Street")
        phone.waitFor("Tappytoon")
        phone.shoot("results")
        all("results")
        phone.press("Download The Lantern Courier")
        phone.waitFor("Download 10 chapters")
        phone.shoot("sheet")
        all("sheet")
        phone.tap("All 24")
        phone.shoot("sheet-24")
        phone.tap("Download 24 chapters")
        phone.wasSaid("Downloading 24 chapters of The Lantern Courier")
        phone.shoot("taken")
        phone.back()
        phone.tap("Library")
        phone.waitFor("The Lantern Courier")
        ready("The Lantern Courier", 3)
        phone.shoot("library-arriving")
        phone.tap("The Lantern Courier", first = true)
        phone.shoot("series-after")
        phone.tap("Read chapter 1")
        phone.back()
        phone.back()
        // From the library too, and it still knows what was searched for.
        phone.press("Search")
        phone.tap("lantern")
        phone.waitFor("In your library")
        phone.shoot("results-mine")
    }

    @Test
    fun `a comic that Yomu knows from the start needs no search and no server`() {
        shelf.put("Winter Line", "1. Snow" to samplePages("The last letter"))
        phone.size(360, 800)
        phone.start()
        phone.tap("Library")
        phone.waitFor("Nothing here yet")
        phone.shoot("library-empty")
        // It outlives the comics.
        phone.press("History")
        phone.waitFor("Nothing read yet")
        phone.back()
        phone.tap("Find something to read")
        phone.waitFor("Finished, start to end")
        // The covers are inside the app here.
        repeat(20) { if (phone.graph.shelf.items.value.take(6).any { phone.graph.pictures.inMemory(it.cover!!.page) == null }) Thread.sleep(100) }
        phone.shoot("free")
        all("free")
        phone.scrollTo("Long strips")
        phone.scrollTo("What are you in the mood for?")
        phone.shoot("free-moods")
        phone.scrollTo("See all 10 comics")
        phone.tap("See all 10 comics")
        phone.waitFor("Their makers let everybody download and share them")
        phone.shoot("comics")
        all("comics")
        // It is beside the screen.
        compose.onNode(hasTextExactly("Mystery")).performScrollTo().performClick()
        phone.settle()
        phone.waitFor("Winter Line")
        assertThat(phone.sees("Paper Tigers")).isFalse()
        phone.tap("Lantern Street")
        phone.waitFor(" KB to download")
        assertThat(phone.sees("Not for children")).isTrue()
        phone.shoot("comic")
        all("comic")
        phone.scrollTo("Its own site")
        assertThat(phone.sees("Lantern Street by Hana Seo, CC BY 4.0")).isTrue()
        // At the top of the screen the bar with the way back would lie over it.
        phone.scrollTo("Read chapter 1", middle = true)
        phone.press("Choose how many chapters to download")
        phone.waitFor("All 6")
        assertThat(phone.sees("Not for children")).isTrue()
        phone.shoot("comic-sheet")
        phone.tap("Download 6 chapters")
        // Its page is open already, so the message doesn't name it, and leads nowhere.
        phone.wasSaid("Downloading 6 chapters")
        assertThat(phone.hasSaid("6 chapters of Lantern Street")).isFalse()
        ready("Lantern Street", 6)
        phone.wasSaid("Undo")
        phone.shoot("comic-taken")
        phone.back()
        phone.waitFor("In your library")
        phone.back()
        // Found by its name, it leads to the same page.
        phone.search()
        phone.type("winter")
        phone.waitFor("Winter Line")
        phone.shoot("free-found")
        phone.tap("Winter Line")
        phone.waitFor("By Hana Seo")
    }

    @Test
    fun `a mood leads to all comics that fit it, and to the others from there`() {
        phone.size(360, 800)
        phone.start()
        phone.waitFor("Finished, start to end")
        phone.scrollTo("What are you in the mood for?")
        phone.scrollTo("See all 10 comics")
        phone.tap("Dark")
        phone.waitFor("Winter Line")
        assertThat(phone.sees("All 10 comics")).isFalse()
        assertThat(phone.sees("Paper Tigers")).isFalse()
        phone.shoot("free-mood")
        phone.tap("Funny")
        assertThat(phone.sees("Paper Tigers")).isTrue()
        assertThat(phone.sees("Winter Line")).isFalse()
        phone.back()
        // Where somebody was before.
        compose.onNodeWithText("See all 10 comics").assertIsDisplayed()
    }

    @Test
    fun `a comic that only a server has opens its own page with its credit and chapters`() = test {
        home.authors["The Salt Road"] = listOf("Hana Seo")
        home.put("The Salt Road", *List(3) { i -> "${i + 1}. Day ${i + 1}" to samplePages("First wind") }.toTypedArray())
        phone.connect(home)
        phone.size(360, 800)
        phone.start()
        phone.search()
        phone.tap("My server")
        phone.waitFor("The Salt Road")
        phone.tap("The Salt Road", first = true)
        phone.waitFor("Read chapter 1")
        phone.waitFor("By Hana Seo")
        phone.waitFor("The Salt Road by Hana Seo, CC BY 4.0")
        phone.waitFor("Chapter 1")
        phone.shoot("comic-server")
        phone.back()
        phone.back()
        phone.type("salt road")
        phone.waitFor("The Salt Road")
        phone.tap("The Salt Road", first = true)
        phone.waitFor("Read chapter 1")
        phone.waitFor("By Hana Seo")
        phone.shoot("comic-server-search")
    }

    @Test
    fun `a comic in progress is at the top of Discover to continue`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        download("Lantern Street")
        ready("Lantern Street", 6)
        phone.graph.library.setRead(phone.series("Lantern Street"), phone.chapters("Lantern Street").take(1), true)
        phone.read("Lantern Street", 1, 1, 0.4)
        phone.tap("Discover")
        phone.waitFor("Continue reading")
        phone.waitFor("Lantern Street")
        phone.shoot("discover-continue")
        phone.tap("Lantern Street", first = true)
        compose.waitUntil(60_000) { !phone.sees("Continue reading") && !phone.sees("Library") }
    }

    @Test
    fun `a comic with new chapters has a row of its own on Discover, until somebody reads in it`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        for (title in listOf("Lantern Street", "The Lantern Courier")) download(title)
        ready("Lantern Street", 6)
        ready("The Lantern Courier", 24)
        phone.read("Lantern Street", 1, 1, 0.4)
        phone.growToday("Lantern Street")
        phone.read("The Lantern Courier", 2, 1, 0.3)
        phone.tap("Discover")
        phone.waitFor("New chapters")
        phone.waitFor("Chapter 3 · 30%")
        // There is only one of each, or this would fail.
        fun top(text: String) = compose.onNodeWithText(text, substring = true).fetchSemanticsNode().boundsInRoot.top
        assertThat(listOf("New chapters", "1 new\nChapter 2", "Continue reading", "Chapter 3 · 30%").map(::top)).isInStrictOrder()
        assertThat(phone.sees("Chapter 2 · 40%")).isFalse()
        phone.shootAll("discover-new")
        phone.tap("1 new", first = true)
        compose.waitUntil(60_000) { !phone.sees("Continue reading") && !phone.sees("Library") }
        phone.back()
        // A look of a moment isn't reading.
        phone.waitFor("1 new")
        phone.read("Lantern Street", 1, 2, 0.6)
        phone.waitFor("Chapter 2 · ")
        assertThat(phone.sees("Continue reading")).isTrue()
        assertThat(phone.sees("New chapters") || phone.sees("1 new")).isFalse()
    }

    @Test
    fun `swiping the covers of a row doesn't move the page below`() {
        phone.size(360, 800)
        phone.start()
        phone.waitFor("Finished, start to end")
        phone.scrollTo("What are you in the mood for?")
        val covers = compose.onAllNodes(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)).onLast()
        fun below() = compose.onNodeWithText("What are you in the mood for?").fetchSemanticsNode().boundsInRoot.top
        val before = below()
        for (title in listOf("Midnight Ramen", "Kite Season", "The Lantern Courier", "Lantern Street")) {
            covers.performScrollToNode(hasText(title))
            phone.settle()
            assertThat(below()).isEqualTo(before)
        }
    }

    @Test
    fun `a well-known title says where it is published, and has no download`() {
        phone.lookup.titles.clear()
        phone.size(360, 800)
        phone.start()
        phone.waitFor("Finished, start to end")
        phone.search()
        phone.type("tower of")
        phone.waitFor("On their official sites")
        phone.waitFor("Tower of God")
        phone.tap("Tower of God")
        phone.waitFor("Read on WEBTOON")
        assertThat(phone.sees("WEBTOON publishes it. A tap opens their page.")).isTrue()
        assertThat(phone.sees("Download")).isFalse()
        phone.shoot("title")
        all("title")
        phone.back()
        phone.waitFor("Tower of God")
        // Nothing here came from the service.
        assertThat(phone.sees("Titles and links from MangaBaka")).isFalse()
        phone.shoot("search-official")
    }

    private fun ready(title: String, count: Int) = runBlocking {
        withTimeout(60_000) { phone.graph.library.shelf.first { shelf -> shelf.any { it.series.title == title && it.ready + it.read >= count } } }
    }

    private suspend fun download(title: String): Long = phone.graph.downloads.take(phone.graph.downloads.look(shelf.search(title).items.first { it.title == title }), Keep.ALL, newToo = true)

    @Test
    fun `only the user removes something, and can take it back`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        val id = download("Lantern Street")
        ready("Lantern Street", 6)
        phone.graph.library.setRead(phone.series("Lantern Street"), phone.chapters("Lantern Street").take(4), true)
        phone.press("Settings")
        compose.onNodeWithText("Storage").performScrollTo()
        phone.shoot("settings-end-of-list")
        phone.tap("Storage")
        phone.waitFor("4 chapters. You can undo this for 10 seconds.")
        phone.shoot("storage")
        all("storage")
        phone.tap("Remove what I’ve read, frees", first = true)
        phone.waitFor("4 chapters removed")
        phone.waitFor("None of these are read yet.")
        phone.shoot("storage-undo")
        assertThat(phone.hardware.folder.walk().count { it.extension == "jpg" }).isEqualTo(36)
        phone.tap("Undo")
        phone.waitFor("4 chapters. You can undo this for 10 seconds.")
        assertThat(phone.chapters("Lantern Street").count { it.state == State.READY }).isEqualTo(6)

        phone.tap("Remove what I’ve read, frees", first = true)
        // The line at the bottom leaves after 8 seconds, and the files with it.
        repeat(10) { compose.mainClock.advanceTimeBy(1000) }
        withTimeout(60_000) { phone.graph.library.chapters(id).first { rows -> rows.count { it.chapter.state == State.AWAY } == 4 } }
        // A folder can go in the middle of the count, and then it has to begin again.
        fun pages() = try { phone.hardware.folder.walk().count { it.extension == "jpg" } } catch (_: AssertionError) { Int.MAX_VALUE }
        withTimeout(60_000) { while (pages() > 12) kotlinx.coroutines.delay(50) }
        assertThat(phone.graph.library.chapters(id).first().count { it.isRead }).isEqualTo(4)
    }

    @Test
    fun `a source that doesn't answer says so, and the others go on`() {
        home.trouble = java.io.IOException("off")
        phone.size(360, 800)
        phone.start()
        phone.search()
        phone.type("courier")
        phone.waitFor("My server")
        phone.waitFor("The Lantern Courier")
        phone.shoot("results-failed")
        phone.type("nothing like it")
        // Somebody who didn't answer could have it.
        phone.waitFor("Nothing so far")
        home.trouble = null
        phone.tap("Try again")
        phone.waitFor("No match for")
        phone.shoot("results-none")
    }

    @Test
    fun `what is typed goes to nobody else once that is switched off`() {
        phone.size(360, 800)
        phone.start()
        phone.search()
        phone.type("courier")
        phone.waitFor("The Lantern Courier")
        // What Yomu knows itself is there at once, and MangaBaka is asked when nobody types any more.
        compose.waitUntil(60_000) { "courier" in phone.lookup.asked }
        phone.press("Clear")
        phone.lookup.asked.clear()
        phone.scrollTo("Don’t ask MangaBaka")
        phone.tap("Don’t ask MangaBaka")
        phone.type("lantern")
        compose.waitUntil(60_000) { phone.graph.finder.state.value?.run { words == "lantern" && done } == true }
        assertThat(phone.sees("Lantern Street")).isTrue()
        assertThat(phone.lookup.asked).isEmpty()
        assertThat(phone.sees("Hwaseong")).isFalse()
    }

    @Test
    fun `the Downloads tab shows every page of the chapter that is arriving`() = test {
        phone.size(360, 800)
        shelf.speed = 60_000
        val offer = phone.graph.downloads.look(shelf.search("courier").items.single())
        phone.graph.downloads.take(offer, Keep.ALL, newToo = true)
        phone.start()
        phone.tap("Downloads")
        phone.waitFor(" pages")
        phone.waitFor("left")
        phone.shoot("downloads")
        all("downloads")
        phone.hardware.net.value = Net(online = false, wifi = false)
        phone.waitFor("No internet right now")
        phone.shoot("downloads-offline")
        phone.hardware.net.value = Net(online = true, metered = true, wifi = false)
        phone.waitFor("Use mobile data once")
        phone.shoot("downloads-wifi")
        phone.tap("Library")
        phone.tap("The Lantern Courier")
        phone.shoot("series-arriving")
        all("series-arriving")
    }

    private fun choose(title: String, words: String) {
        phone.start()
        phone.search()
        phone.type(words)
        phone.waitFor("Download $title")
        // The other place that has it may answer later.
        if (words == "courier") listOf("My server", "Open Shelf").forEach(phone::waitFor)
        phone.press("Download $title")
        phone.waitFor("How many chapters?")
        phone.waitFor("new chapters")
    }

    /** What is written in the field of that name. */
    private fun written(field: String) = compose.onNodeWithContentDescription(field).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun `any number of chapters, by hand and typed`() {
        phone.size(360, 800)
        choose("The Lantern Courier", "courier")
        assertThat(written("How many new chapters")).isEqualTo("10")
        assertThat(phone.sees("Chapters 1 to 10")).isTrue()
        phone.press("One more")
        assertThat(phone.sees("Download 11 chapters")).isTrue()
        repeat(2) { phone.press("One fewer") }
        assertThat(phone.sees("Download 9 chapters")).isTrue()
        phone.tap("5")
        assertThat(phone.sees("Chapters 1 to 5")).isTrue()
        assertThat(phone.sees("Stay this far ahead")).isTrue()
        phone.type("", into = "How many new chapters")
        phone.type("7", into = "How many new chapters")
        assertThat(phone.sees("Download 7 chapters")).isTrue()
        // There are only so many. And everything leaves nothing to stay ahead of.
        phone.type("900", into = "How many new chapters")
        assertThat(phone.sees("Download 24 chapters")).isTrue()
        assertThat(phone.sees("Stay this far ahead")).isFalse()
        phone.type("1", into = "How many new chapters")
        assertThat(phone.sees("Download 1 chapter")).isTrue()
        assertThat(phone.sees("new chapter")).isTrue()
        // A finger that stays there gets further with every step.
        compose.onNodeWithContentDescription("One more").performTouchInput {
            down(center)
            advanceEventTime(3000)
        }
        compose.mainClock.advanceTimeBy(3000)
        compose.onNodeWithContentDescription("One more").performTouchInput { up() }
        assertThat(written("How many new chapters").toInt()).isAtLeast(20)
    }

    @Test
    fun `exact chapters, from here to there and one by one`() {
        phone.size(360, 800)
        choose("The Lantern Courier", "courier")
        phone.tap("Pick exact ones")
        phone.waitFor("Which chapters?")
        phone.shoot("pick")
        all("pick")
        assertThat(phone.sees("Download 10 chapters")).isTrue()
        // The first tap is where it begins, and the second is where it ends.
        phone.press("Chapter 3")
        phone.press("Chapter 8")
        assertThat(phone.sees("Download 6 chapters")).isTrue()
        phone.tap("One by one")
        phone.press("Chapter 5")
        phone.press("Chapter 12")
        assertThat(phone.sees("Download 6 chapters")).isTrue()
        phone.shoot("pick-loose")
        for (i in listOf(3, 4, 6, 7, 8, 12)) phone.press("Chapter $i")
        assertThat(phone.sees("Nothing is chosen yet")).isTrue()
        phone.shoot("pick-none")
        phone.press("Chapter 2")
        phone.press("Chapter 9")
        // Android closes the app, and somebody comes back to it.
        phone.restart()
        assertThat(phone.sees("Download 2 chapters")).isTrue()
        phone.press("Back")
        assertThat(phone.sees("How many chapters?")).isTrue()
        phone.tap("Pick exact ones")
        phone.press("Chapter 2")
        phone.press("Chapter 3")
        phone.tap("Download 2 chapters")
        phone.waitFor("Downloading 2 chapters of The Lantern Courier")
        ready("The Lantern Courier", 2)
        val origin = runBlocking { phone.graph.downloads.origins.first().single() }
        assertThat(Triple(origin.keep, origin.newToo, origin.wished)).isEqualTo(Triple(Keep.PICKED, false, null))
        phone.tap("Undo")
        runBlocking { withTimeout(60_000) { phone.graph.library.shelf.first { it.isEmpty() } } }
    }

    @Test
    fun `a chapter that is chosen again right after it was removed stays, and is counted once`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        val offer = phone.graph.downloads.look(shelf.search("The Lantern Courier").items.first { it.title == "The Lantern Courier" })
        phone.graph.downloads.begin(offer, offer.list.chapters.take(3).mapTo(HashSet()) { it.key }, null)
        ready("The Lantern Courier", 3)
        phone.tap("The Lantern Courier", first = true)
        fun removeSecond() {
            phone.scrollTo("Chapter 2", part = true)
            compose.onAllNodesWithText("Chapter 2", substring = true)[0].performTouchInput { longClick() }
            phone.tap("Remove 1")
            phone.wasSaid("Chapter 2 removed")
        }
        removeSecond()
        phone.press("Choose how many chapters to download")
        phone.tap("Pick exact ones")
        repeat(2) { phone.press("Chapter 2") }
        phone.tap("Download 1 chapter")
        phone.wasSaid("1 chapter kept")
        assertThat(phone.hasSaid("removed")).isFalse()
        removeSecond()
        assertThat(phone.sees("2 chapters removed")).isFalse()
    }

    @Test
    fun `as many of the next chapters as one wants, and single ones`() = test {
        phone.size(411, 1500)
        choose("The Lantern Courier", "courier")
        phone.tap("5")
        phone.shoot("sheet-next")
        phone.tap("Download 5 chapters")
        phone.waitFor("Downloading 5 chapters of The Lantern Courier")
        phone.tap("Open")
        ready("The Lantern Courier", 5)
        phone.waitFor("1 to 5 are ready to read")
        val id = phone.series("The Lantern Courier").id
        fun here() = runBlocking { phone.graph.library.chapters(id).first() }.filter { it.chapter.state == State.READY }.map { it.chapter.number }
        assertThat(here()).isEqualTo((1..5).map { "$it" })

        // One tap on the arrow gets one chapter, and nothing opens.
        phone.press("Download chapter 9")
        ready("The Lantern Courier", 6)
        assertThat(here()).isEqualTo(listOf("1", "2", "3", "4", "5", "9"))
        phone.waitFor("Download chapter 8")
        phone.shoot("series-picked")

        // The sheet counts from what is here, and knows the number of the last time.
        phone.press("Choose how many chapters to download")
        phone.waitFor("more, 6 unread are here")
        assertThat(written("How many new chapters")).isEqualTo("5")
        assertThat(phone.sees("Chapters 6 to 11")).isTrue()
        phone.shoot("sheet-more")
        phone.back()

        phone.start()
        phone.tap("The Lantern Courier", first = true)
        phone.press("More")
        phone.tap("Stay ahead")
        phone.shoot("keep")
        phone.press("The next 10")
        ready("The Lantern Courier", 10)
        assertThat(here()).isEqualTo((1..10).map { "$it" })

        shelf.most = 0
        phone.press("More")
        phone.tap("Stay ahead")
        phone.tap("All chapters")
        withTimeout(60_000) { phone.graph.downloads.status.first { all -> all.values.count { it.state == yomu.engine.State.WANTED } == 14 } }
        phone.press("More")
        phone.tap("Stay ahead")
        phone.tap("Off")
        phone.waitFor("14 chapters won’t come")
        phone.shoot("series-fewer")
        phone.tap("Undo")
        withTimeout(60_000) { phone.graph.downloads.status.first { all -> all.values.count { it.state == yomu.engine.State.WANTED } == 14 } }
        phone.press("More")
        phone.waitFor("All chapters")
    }

    @Test
    fun `whoever turns on new chapters is asked once whether Yomu may show notifications`() = test {
        fun asked() = phone.ask { org.robolectric.Shadows.shadowOf(it).lastRequestedPermission?.requestedPermissions?.toList().orEmpty() }
        val id = phone.graph.downloads.take(phone.graph.downloads.look(shelf.search("courier").items.single()), Keep.PICKED, newToo = false)
        phone.size(360, 800)
        phone.start()
        phone.tap("The Lantern Courier", first = true)
        phone.press("More")
        phone.tap("Stay ahead")
        phone.waitFor("Tell me about new ones")
        phone.shoot("keep-tell")
        phone.size(320, 640, text = 2f)
        phone.shoot("keep-tell-200")
        phone.size(360, 800)
        assertThat(asked()).isEmpty()
        phone.tap("Get new chapters too")
        compose.waitUntil(60_000) { asked().isNotEmpty() }
        phone.settle()
        assertThat(asked()).containsExactly(android.Manifest.permission.POST_NOTIFICATIONS)
        // They come by themselves now, so there is nothing more to choose.
        assertThat(phone.sees("Tell me about new ones")).isFalse()
        assertWithMessage("a no is an answer").that(phone.graph.asks.mayAskNow()).isFalse()
        assertThat(phone.graph.library.origin(id).first()!!.newToo).isTrue()
    }

    @Test
    fun `the switch for hearing of new chapters is off for as long as no notification could say so`() = test {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val shade = org.robolectric.Shadows.shadowOf(context.getSystemService(android.app.NotificationManager::class.java))
        org.robolectric.Shadows.shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val id = phone.graph.downloads.take(phone.graph.downloads.look(shelf.search("courier").items.single()), Keep.PICKED, newToo = false)
        phone.graph.downloads.tellNew(id, true)
        shade.setNotificationsEnabled(false)
        phone.size(360, 800)
        phone.start()
        phone.tap("The Lantern Courier", first = true)
        phone.press("More")
        phone.tap("Stay ahead")
        phone.waitFor("Tell me about new ones")
        compose.onNode(hasText("Tell me about new ones")).assertIsOff()
        phone.tap("Tell me about new ones")
        phone.settle()
        assertThat(phone.ask { org.robolectric.Shadows.shadowOf(it).nextStartedActivity?.action }).isEqualTo(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
    }

    @Test
    fun `typing the end of a range doesn't move its beginning`() {
        phone.size(360, 800)
        choose("The Lantern Courier", "courier")
        phone.tap("Pick exact ones")
        phone.type("4", into = "From chapter")
        phone.type("1", into = "To chapter")
        phone.type("12", into = "To chapter")
        // What was typed counts once somebody goes on to something else.
        phone.tap("From and to")
        assertThat(phone.sees("Download 9 chapters")).isTrue()
        // And the same the other way round.
        phone.type("2", into = "From chapter")
        phone.type("20", into = "From chapter")
        phone.tap("From and to")
        assertThat(phone.sees("Download 1 chapter")).isTrue()
        phone.type("", into = "From chapter")
        phone.type("18", into = "From chapter")
        phone.tap("From and to")
        assertThat(phone.sees("Download 3 chapters")).isTrue()
    }

    @Test
    fun `a number typed with a finger replaces the old one, and counts at once`() {
        phone.size(360, 800)
        choose("The Lantern Courier", "courier")
        phone.write("5", into = "How many new chapters")
        assertThat(phone.sees("Download 5 chapters")).isTrue()
        // A quick amount after that is the last word, also in the field.
        phone.tap("10")
        assertThat(written("How many new chapters")).isEqualTo("10")
        assertThat(phone.sees("Download 10 chapters")).isTrue()
        phone.tap("Pick exact ones")
        phone.write("20", into = "To chapter")
        assertThat(phone.sees("Download 20 chapters")).isTrue()
        // It begins with what was typed, without anybody leaving the field first.
        phone.tap("One by one")
        assertThat(phone.sees("Download 20 chapters")).isTrue()
        phone.press("Chapter 20")
        assertThat(phone.sees("Download 19 chapters")).isTrue()
        phone.tap("From and to")
        // After the beginning was typed, a tap is for the end.
        phone.write("4", into = "From chapter")
        phone.press("Chapter 6")
        assertThat(phone.sees("Download 3 chapters")).isTrue()
        phone.write("12", into = "To chapter")
        assertThat(phone.sees("Download 9 chapters")).isTrue()
        // The same digit as the one that stands there is a digit too, wherever in the box the finger was.
        phone.write("1", into = "From chapter", left = 24.dp)
        assertThat(phone.sees("Download 12 chapters")).isTrue()
        compose.onNodeWithContentDescription("From chapter").performImeAction()
        phone.write("11", into = "From chapter", left = 24.dp)
        assertThat(written("From chapter")).isEqualTo("11")
        assertThat(phone.sees("Download 2 chapters")).isTrue()
        compose.onNodeWithContentDescription("From chapter").performImeAction()
        phone.write("4", into = "From chapter")
        phone.tap("Download 9 chapters")
        phone.wasSaid("Downloading 9 chapters of The Lantern Courier")
    }

    @Test
    fun `a list that changes while somebody picks`() = test {
        val pages = samplePages("The last letter")
        fun some(count: Int) = List(count) { "${it + 1}. Tea" to pages.map { page -> page.named("tea $it") } }.toTypedArray()
        shelf.put("Salt Tower", *some(12))
        phone.size(360, 800)
        phone.startInLibrary()
        val offer = phone.graph.downloads.look(shelf.search("Salt Tower").items.first { it.title == "Salt Tower" })
        phone.graph.downloads.begin(offer, setOf(offer.list.chapters[0].key), null)
        ready("Salt Tower", 1)
        phone.tap("Salt Tower", first = true)
        phone.press("Choose how many chapters to download")
        phone.tap("Pick exact ones")
        phone.tap("One by one")
        assertThat(phone.sees("Download 10 chapters")).isTrue()
        for (i in 2..11) phone.press("Chapter $i")
        phone.press("Chapter 4")
        phone.press("Chapter 7")
        phone.press("Chapter 9")
        assertThat(phone.sees("Download 3 chapters")).isTrue()
        shelf.put("Salt Tower", *some(13))
        phone.graph.downloads.lookForNew(rightNow = true)
        phone.waitFor("Chapter 13")
        assertThat(phone.sees("Download 3 chapters")).isTrue()
        // A chapter that comes in the meantime isn't picked any more.
        val id = phone.series("Salt Tower").id
        phone.graph.downloads.get(id, phone.chapters("Salt Tower").slice(listOf(3)))
        phone.waitFor("Download 2 chapters")
        // And when all of them are here there is nothing left to pick.
        phone.graph.downloads.get(id, phone.chapters("Salt Tower"))
        ready("Salt Tower", 13)
        phone.waitFor("All 13 chapters are on this phone already")
    }

    @Test
    fun `what was picked stays when a tablet is turned`() = test {
        phone.size(800, 1280)
        phone.startInLibrary()
        phone.graph.downloads.take(phone.graph.downloads.look(shelf.search("The Lantern Courier").items.first { it.title == "The Lantern Courier" }), Keep.NEXT, newToo = false, ahead = 2)
        ready("The Lantern Courier", 2)
        phone.tap("The Lantern Courier", first = true)
        phone.press("Choose how many chapters to download")
        phone.tap("Pick exact ones")
        phone.press("Chapter 5")
        phone.press("Chapter 8")
        assertThat(phone.sees("Download 4 chapters")).isTrue()
        phone.size(1280, 800)
        phone.waitFor("Download 4 chapters")
        phone.shoot("pick-turned")
        phone.size(800, 1280)
        phone.waitFor("Download 4 chapters")
    }

    @Test
    fun `what was chosen out of the list stays when the tablet is turned`() = test {
        shelf.put("Kite Season", *Array(3) { "${it + 1}. Snow" to samplePages("The last letter").map { page -> page.named("Kite Season $it") } })
        phone.size(1280, 800)
        phone.startInLibrary()
        download("Kite Season")
        ready("Kite Season", 3)
        phone.tap("Kite Season", first = true)
        phone.settle()
        compose.onAllNodesWithText("n this phone", substring = true)[1].performTouchInput { longClick() }
        phone.waitFor("1 chosen")
        phone.size(800, 1280)
        phone.waitFor("1 chosen")
        phone.press("Stop choosing")
        phone.waitFor("Read chapter 1")
    }

    @Test
    fun `what was picked in the sheet stays when the tablet is turned`() = test {
        phone.size(1280, 800)
        phone.startInLibrary()
        val offer = phone.graph.downloads.look(shelf.search("The Lantern Courier").items.first { it.title == "The Lantern Courier" })
        phone.graph.downloads.begin(offer, offer.list.chapters.take(2).mapTo(HashSet()) { it.key }, null)
        ready("The Lantern Courier", 2)
        phone.tap("The Lantern Courier", first = true)
        phone.press("Choose how many chapters to download")
        phone.tap("Pick exact ones")
        phone.press("Chapter 5")
        phone.press("Chapter 8")
        phone.waitFor("Download 4 chapters")
        phone.size(800, 1280)
        phone.waitFor("Download 4 chapters")
        phone.tap("Download 4 chapters")
        ready("The Lantern Courier", 6)
    }

    @Test
    fun `a series that was read to its end begins with the exact chapters, and with its sources`() = test {
        phone.size(360, 800)
        phone.start()
        val offer = phone.graph.downloads.look(shelf.search("The Lantern Courier").items.first { it.title == "The Lantern Courier" })
        val id = phone.graph.downloads.begin(offer, setOf(offer.list.chapters[0].key), null).series
        ready("The Lantern Courier", 1)
        phone.graph.library.setRead(phone.series("The Lantern Courier"), phone.chapters("The Lantern Courier"), true)
        phone.graph.downloads.remove(phone.chapters("The Lantern Courier"))
        phone.graph.library.remove(id)
        phone.search()
        phone.type("courier")
        phone.waitFor("Download The Lantern Courier")
        listOf("My server", "Open Shelf").forEach(phone::waitFor)
        phone.press("Download The Lantern Courier")
        phone.waitFor("Which chapters?")
        phone.shoot("pick-again")
        assertThat(phone.sees("How many chapters?")).isFalse()
        // There it is a series of its own, and nobody has read any of it.
        phone.tap("My server")
        phone.waitFor("How many chapters?")
        phone.waitFor("All 22")
    }

    @Test
    fun `picking on a phone that lies on its side`() {
        phone.size(360, 800)
        choose("The Lantern Courier", "courier")
        phone.size(740, 360)
        compose.onNodeWithText("Pick exact ones").performScrollTo()
        phone.tap("Pick exact ones")
        phone.shoot("pick-low")
        phone.write("22", into = "To chapter")
        compose.onNodeWithContentDescription("To chapter").performImeAction()
        phone.waitFor("Chapter 22")
        phone.shoot("pick-low-typed")
        assertThat(phone.sees("Download 22 chapters")).isTrue()
        phone.press("Chapter 20")
        assertThat(phone.sees("Download 3 chapters")).isTrue()
    }

    @Test
    fun `a series that is here as a whole goes back into the library`() = test {
        phone.size(360, 800)
        phone.start()
        val id = download("Lantern Street")
        ready("Lantern Street", 6)
        phone.search()
        phone.type("lantern street")
        phone.waitFor("Lantern Street")
        phone.graph.library.remove(id)
        phone.waitFor("Download Lantern Street")
        phone.press("Download Lantern Street")
        phone.wasSaid("Lantern Street is in your library again")
        assertThat(phone.graph.library.shelf.first().single().ready).isEqualTo(6)
    }

    @Test
    fun `a few chapters out of the list, for a download, as read, and to remove`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        val offer = phone.graph.downloads.look(shelf.search("The Lantern Courier").items.first { it.title == "The Lantern Courier" })
        val id = phone.graph.downloads.begin(offer, offer.list.chapters.take(3).mapTo(HashSet()) { it.key }, null).series
        ready("The Lantern Courier", 3)
        phone.tap("The Lantern Courier", first = true)
        fun hold(name: String) {
            phone.scrollTo("Chapter $name", part = true)
            compose.onAllNodesWithText("Chapter $name", substring = true)[0].performTouchInput { longClick() }
            phone.settle()
        }
        hold("5")
        phone.waitFor("1 chosen")
        // What is before a single one, up to the last that was read.
        phone.waitFor("Also pick 1 to 4")
        phone.scrollTo("Chapter 8", part = true)
        phone.tap("Chapter 8", first = true)
        phone.waitFor("Also pick 6 to 7")
        all("chosen")
        phone.tap("Also pick 6 to 7")
        phone.waitFor("4 chosen")
        phone.tap("Download 4")
        phone.wasSaid("Downloading 4 chapters")
        assertThat(phone.sees("4 chosen")).isFalse()
        ready("The Lantern Courier", 7)
        phone.graph.library.shelf.first()

        // Everything that is here can go again, and be taken back.
        hold("6")
        phone.waitFor("Remove 1")
        phone.shoot("chosen-here")
        phone.tap("Remove 1")
        phone.waitFor("Chapter 6 removed")
        phone.tap("Undo")
        ready("The Lantern Courier", 7)

        // The last one is still seen once the buttons have come up.
        phone.scrollTo("Chapter 24", part = true)
        compose.onAllNodesWithText("Chapter 24", substring = true)[0].performTouchInput { longClick() }
        phone.waitFor("1 chosen")
        phone.settle()
        compose.onAllNodesWithText("Chapter 24", substring = true)[0].assertIsDisplayed()
        phone.shoot("chosen-last")
        phone.back()

        // What is here goes together with what is on its way, and all of it comes back.
        shelf.most = 0
        phone.graph.downloads.get(id, phone.chapters("The Lantern Courier").slice(8..9))
        withTimeout(60_000) { phone.graph.downloads.status.first { all -> all.values.count { it.state == yomu.engine.State.WANTED } == 2 } }
        hold("6")
        phone.scrollTo("Chapter 10", part = true)
        phone.tap("Chapter 10", first = true)
        phone.tap("Also pick 7 to 9")
        phone.waitFor("5 chosen")
        assertThat(phone.sees("on this phone")).isTrue()
        phone.shoot("chosen-mixed")
        phone.tap("Remove 5")
        phone.waitFor("3 chapters removed, and 2 won’t come")
        withTimeout(60_000) { phone.graph.downloads.status.first { all -> all.values.none { it.state == yomu.engine.State.WANTED } } }
        phone.tap("Undo")
        withTimeout(60_000) { phone.graph.downloads.status.first { all -> all.values.count { it.state == yomu.engine.State.WANTED } == 2 } }
        shelf.most = Int.MAX_VALUE
        ready("The Lantern Courier", 9)

        // Read up to there: hold the last one and take the others along.
        hold("3")
        phone.tap("Also pick 1 to 2")
        phone.tap("Mark as read")
        withTimeout(60_000) { phone.graph.library.chapters(id).first { rows -> rows.map { it.isRead } == List(24) { it < 3 } } }
        // Back closes the choice, and not the screen.
        hold("7")
        phone.back()
        assertThat(phone.sees("1 chosen")).isFalse()
        assertThat(phone.sees("The wrong address")).isTrue()
    }

    @Test
    fun `making room says what goes, and can be taken back`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        val id = download("The Lantern Courier")
        ready("The Lantern Courier", 24)
        phone.graph.library.setRead(phone.series("The Lantern Courier"), phone.chapters("The Lantern Courier").take(6), true)
        phone.tap("The Lantern Courier", first = true)
        phone.press("More")
        phone.shoot("more")
        phone.tap("Remove from this phone")
        phone.waitFor("Chapters 1 to 6")
        phone.shoot("remove")
        all("remove")
        phone.tap("All but the next 10")
        phone.waitFor("Chapters 1 to 6 and 17 to 24")
        phone.shoot("remove-later")
        phone.tap("Remove 14 chapters")
        phone.waitFor("14 chapters removed")
        assertThat(phone.graph.downloads.origin(id).first()!!.let { it.keep to it.ahead }).isEqualTo(Keep.NEXT to 10)
        phone.tap("Undo")
        withTimeout(60_000) { phone.graph.downloads.origin(id).first { it!!.keep == Keep.ALL } }
        ready("The Lantern Courier", 24)

        phone.size(1280, 800)
        phone.press("More")
        phone.tap("Remove from this phone")
        phone.tap("Everything")
        phone.waitFor("24 chapters. The comic stays in your library")
        phone.waitFor("Remove 24 chapters")
        // Another page is built when the tablet is turned, and the choice stays.
        phone.size(800, 1280)
        phone.waitFor("Remove 24 chapters")
        phone.shoot("remove-turned")
        phone.tap("Remove 24 chapters")
        phone.wasSaid("24 chapters removed")
        phone.back()
        // The bar goes after ten seconds, and the chapters with it.
        compose.mainClock.advanceTimeBy(12_000)
        assertThat(phone.sees("24 chapters removed")).isFalse()
        withTimeout(60_000) { phone.graph.library.chapters(id).first { rows -> rows.all { it.chapter.state == State.AWAY } } }
        assertThat(phone.graph.library.chapters(id).first().count { it.isRead }).isEqualTo(6)
    }

    @Test
    fun `what was chosen in the sheet stays when somebody takes another source`() {
        phone.size(360, 800)
        choose("The Lantern Courier", "courier")
        phone.tap("5")
        phone.tap("Get new chapters too")
        phone.tap("My server")
        phone.waitFor("All 22")
        assertThat(phone.sees("Download 5 chapters")).isTrue()
        phone.tap("Download 5 chapters")
        phone.wasSaid("Downloading 5 chapters of The Lantern Courier")
        val origin = runBlocking { phone.graph.downloads.origins.first().single() }
        assertThat(origin.source).isEqualTo("home")
        assertThat(origin.keep).isEqualTo(Keep.NEXT)
        assertThat(origin.newToo).isFalse()
        assertThat(origin.ahead to origin.wished).isEqualTo(5 to 5)
    }

    @Test
    fun `the sheet stays open while another source is asked`() {
        phone.size(360, 800)
        choose("The Lantern Courier", "courier")
        phone.tap("5")
        val answer = kotlinx.coroutines.CompletableDeferred<Unit>()
        home.answer = answer
        phone.film("sheet-other", listOf(0, 100, 200, 300, 390, 600)) { phone.tap("My server") }
        compose.onNodeWithText("Asking My server for the chapters").assertIsDisplayed()
        phone.shoot("sheet-other-asked")
        compose.mainClock.advanceTimeBy(30_000)
        phone.waitFor("Try again")
        phone.shoot("sheet-other-long")
        phone.tap("Try again")
        phone.waitFor("Asking My server for the chapters")
        assertThat(phone.sees("Try again")).isFalse()
        home.answer = null
        answer.complete(Unit)
        phone.waitFor("All 22")
        phone.shoot("sheet-other-here")
        compose.onNodeWithText("All 22").assertIsDisplayed()
        phone.tap("Download 5 chapters")
        phone.wasSaid("Downloading 5 chapters of The Lantern Courier")
    }

    @Test
    fun `each time that somebody asks for a comic begins a time of its own`() {
        phone.size(360, 800)
        phone.start()
        phone.search()
        phone.type("lantern street")
        phone.waitFor("Download Lantern Street")
        shelf.answer = kotlinx.coroutines.CompletableDeferred()
        phone.press("Download Lantern Street")
        phone.waitFor("Asking Open Shelf for the chapters")
        repeat(3) { compose.mainClock.advanceTimeBy(10_000) }
        phone.waitFor("Open Shelf is slow to answer.")
        phone.closeSheet()
        assertThat(phone.sees("How many chapters?")).isFalse()

        // Most answers are there before anybody misses them, so nothing is said in the first moment.
        val answer = kotlinx.coroutines.CompletableDeferred<Unit>().also { shelf.answer = it }
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Download Lantern Street").performClick()
        compose.mainClock.advanceTimeBy(300)
        assertThat(phone.sees("How many chapters?")).isFalse()
        compose.mainClock.advanceTimeBy(700)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("Asking Open Shelf for the chapters").assertIsDisplayed()
        assertThat(phone.sees("Try again")).isFalse()
        // What was said fades out as it was.
        phone.film("sheet-answer", listOf(0, 17, 34, 50, 100, 200, 400)) {
            answer.complete(Unit)
            Thread.sleep(400)
        }
        compose.onNodeWithText("All 6").assertIsDisplayed()
    }

    @Test
    fun `a sheet that is wanted again while it leaves comes back`() {
        phone.size(360, 800)
        choose("The Lantern Courier", "courier")
        val finder = phone.graph.finder
        val was = finder.chosen.value!!
        compose.mainClock.autoAdvance = false
        finder.drop()
        compose.mainClock.advanceTimeBy(120)
        finder.choose(was.card, was.cards)
        compose.mainClock.advanceTimeBy(1_000)
        compose.mainClock.autoAdvance = true
        phone.waitFor("All 24")
        phone.settle()
        compose.onNodeWithText("All 24").assertIsDisplayed()
        phone.tap("Download 10 chapters")
        phone.wasSaid("Downloading 10 chapters of The Lantern Courier")
    }

    @Test
    fun `three chapters or fewer come at once, and can be taken back`() = test {
        shelf.put("Kite Season", *List(3) { "${it + 1}. Wind" to samplePages("The last letter").map { page -> page.named("kite $it") } }.toTypedArray())
        phone.size(360, 800)
        phone.start()
        phone.search()
        phone.type("kite")
        phone.waitFor("Download Kite Season")
        phone.press("Download Kite Season")
        phone.waitFor("Downloading 3 chapters of Kite Season")
        assertThat(phone.sees("How many chapters?")).isFalse()
        phone.shoot("few")
        ready("Kite Season", 3)
        phone.tap("Undo")
        withTimeout(60_000) { phone.graph.downloads.status.first { it.isEmpty() } }
        assertThat(phone.graph.library.shelf.first()).isEmpty()
    }

    @Test
    fun `on mobile data somebody chooses for these chapters only`() = test {
        phone.hardware.net.value = Net(online = true, metered = true, wifi = false)
        phone.size(360, 800)
        choose("The Lantern Courier", "courier")
        assertThat(phone.sees("Get new chapters too")).isFalse()
        phone.shoot("sheet-mobile")
        all("sheet-mobile")
        phone.tap("Use mobile data")
        phone.shoot("sheet-mobile-yes")
        phone.tap("Download 10 chapters")
        phone.wasSaid("Downloading 10 chapters of The Lantern Courier")
        phone.shoot("sheet-mobile-taken")
        ready("The Lantern Courier", 10)
        assertThat(phone.graph.settings.prefs.value.onlyWifi).isTrue()
        // The next one waits, and one tap is enough for it.
        shelf.put("Kite Season", "1. Wind" to samplePages("The last letter"))
        phone.type("kite")
        phone.waitFor("Download Kite Season")
        phone.isHeard()
        phone.press("Download Kite Season")
        phone.waitFor("Waiting for Wi-Fi with 1 chapter of Kite Season")
        phone.shoot("few-mobile")
        phone.tap("Use mobile data")
        ready("Kite Season", 1)
    }

    @Test
    fun `on mobile data both answers are in sight on every phone, also with large text`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        phone.graph.downloads.take(phone.graph.downloads.look(shelf.search("The Lantern Courier").items.first { it.title == "The Lantern Courier" }), Keep.NEXT, newToo = false, ahead = 2)
        ready("The Lantern Courier", 2)
        phone.hardware.net.value = Net(online = true, metered = true, wifi = false)
        phone.tap("The Lantern Courier", first = true)
        fun bounds(text: String) = compose.onNodeWithText(text, substring = true).fetchSemanticsNode().let { node -> node.boundsInRoot.also { assertWithMessage("all of “$text”").that(it.height).isAtLeast(node.size.height - 1f) } }
        for ((width, height) in listOf(320 to 640, 360 to 640, 360 to 800, 412 to 915, 800 to 360, 800 to 1280)) for (text in listOf(1f, 1.3f, 1.5f, 2f)) {
            phone.size(width, height, text)
            phone.press("Choose how many chapters to download")
            phone.waitFor("Wait for Wi-Fi")
            phone.shoot("answers-$width-$height-$text")
            val (mobile, wait, button) = listOf("Use mobile data", "Wait for Wi-Fi", "Download ").map(::bounds)
            assertThat(button.top).isAtLeast(maxOf(mobile.bottom, wait.bottom))
            if (width > height) assertThat(mobile.right).isAtMost(wait.left) else assertThat(mobile.bottom).isAtMost(wait.top)
            // What has no size is never read aloud.
            assertThat(compose.onNodeWithText("Starts by itself on Wi-Fi", useUnmergedTree = true).fetchSemanticsNode().size.height).isAtLeast(1)
            if (height >= 800) bounds("Pick exact ones")
            // There is room left for the number, with its buttons on both sides.
            compose.onNodeWithContentDescription("One more").performScrollTo()
            compose.onNodeWithContentDescription("One more").fetchSemanticsNode().let { assertWithMessage("$width by $height, $text").that(it.boundsInRoot.height).isAtLeast(it.size.height - 1f) }
            phone.press("One more")
            phone.tap("Use mobile data")
            assertThat(phone.graph.settings.prefs.value.useMobile).isTrue()
            phone.tap("Wait for Wi-Fi")
            assertThat(phone.graph.settings.prefs.value.useMobile).isFalse()
            phone.closeSheet()
        }
    }

    @Test
    fun `while somebody types the number, or beside another app, the answers for mobile data make room for it`() = test {
        phone.size(360, 640)
        phone.startInLibrary()
        phone.graph.downloads.take(phone.graph.downloads.look(shelf.search("The Lantern Courier").items.first { it.title == "The Lantern Courier" }), Keep.NEXT, newToo = false, ahead = 2)
        ready("The Lantern Courier", 2)
        phone.hardware.net.value = Net(online = true, metered = true, wifi = false)
        phone.tap("The Lantern Courier", first = true)
        fun isWhole(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().let { it.boundsInRoot.height >= it.size.height - 1f }
        val number = compose.onNodeWithContentDescription("How many new chapters")
        fun answer() = compose.onNodeWithText("Use mobile data", substring = true)
        phone.press("Choose how many chapters to download")
        phone.waitFor("Wait for Wi-Fi")
        number.performClick()
        fun keyboard(height: Int) {
            val type = WindowInsets.Type.ime()
            compose.runOnUiThread { ShadowDialog.getLatestDialog().window!!.decorView.dispatchApplyWindowInsets(WindowInsets.Builder().setInsets(type, Insets.of(0, 0, 0, height * 2)).setVisible(type, height > 0).build()) }
            compose.waitForIdle()
        }
        keyboard(260)
        phone.shoot("answers-typing")
        assertThat(isWhole(number)).isTrue()
        assertThat(compose.onNodeWithText("Download ", substring = true).fetchSemanticsNode().boundsInRoot.bottom).isAtMost((640 - 260) * 2f)
        assertThat(isWhole(answer())).isFalse()
        number.performTextReplacement("7")
        phone.waitFor("Download 7 chapters")
        assertWithMessage("what is typed stays in sight").that(isWhole(number)).isTrue()
        answer().performScrollTo()
        assertThat(isWhole(answer())).isTrue()
        keyboard(0)
        assertThat(isWhole(answer())).isTrue()
        phone.closeSheet()
        for ((height, text) in listOf(395 to 1f, 395 to 2f, 300 to 1f)) {
            phone.size(360, height, text)
            compose.onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).performScrollToNode(hasContentDescription("Choose how many chapters to download"))
            phone.press("Choose how many chapters to download")
            phone.waitFor("Wait for Wi-Fi")
            phone.shoot("answers-beside-$height-$text")
            assertWithMessage("$height, $text").that(isWhole(compose.onNodeWithContentDescription("One more"))).isTrue()
            for ((words, isMobile) in listOf("Use mobile data" to true, "Wait for Wi-Fi" to false)) {
                compose.onNodeWithText(words).performScrollTo()
                phone.tap(words)
                assertThat(phone.graph.settings.prefs.value.useMobile).isEqualTo(isMobile)
            }
            phone.closeSheet()
        }
    }

    @Test
    fun `on a phone that is nearly full the sheet leads to the storage`() {
        phone.hardware.room = 100L shl 20
        phone.size(360, 800)
        phone.start()
        phone.search()
        phone.type("courier")
        phone.waitFor("Download The Lantern Courier")
        phone.press("Download The Lantern Courier")
        phone.waitFor("Not enough space")
        phone.shoot("sheet-full")
        phone.tap("Open Storage")
        phone.waitFor("Storage")
    }

    private suspend fun until(what: suspend () -> Boolean) = withTimeout(60_000) { while (!what()) kotlinx.coroutines.delay(20) }

    @Test
    fun `a list goes on after a page with nothing new on it, and ends where it leads back`() = test {
        val lists = mapOf(null to listOf("A", "B"), "1" to listOf("B"), "2" to emptyList(), "3" to listOf("C"), "4" to listOf("A"))
        val next = mapOf(null to "1", "1" to "2", "2" to "3", "3" to "4", "4" to "1")
        for (title in listOf("A", "B", "C")) home.put(title)
        home.list = { cursor -> lists.getValue(cursor) to next[cursor] }
        val shelf = phone.graph.finder.browse("home")
        shelf.more()
        until { !shelf.state.value.loading }
        assertThat(shelf.state.value.items.map { it.title }).containsExactly("A", "B").inOrder()
        assertThat(shelf.state.value.isWhole).isFalse()
        shelf.more()
        until { !shelf.state.value.loading }
        assertThat(shelf.state.value.items.map { it.title }).containsExactly("A", "B", "C").inOrder()
        shelf.more()
        until { shelf.state.value.isWhole }
        assertThat(shelf.state.value.items).hasSize(3)
        assertThat(shelf.name).isEqualTo("My server")
    }

    @Test
    fun `a server of one's own, from its address to its chapters, and after it changed its key`() = test {
        TestKomga(samplePages("First wind")).use { komga ->
            phone.size(360, 800)
            phone.start()
            phone.search()
            phone.type("porter")
            phone.waitFor("No match for")
            phone.back()
            phone.scrollTo("Add your own comics")
            phone.tap("Add your own comics")
            phone.tap("Connect your own server")
            phone.type(komga.address, into = "Address")
            phone.type(komga.key, into = "API key")
            phone.type("Attic", into = "What to call it")
            phone.tap("Connect")
            phone.wasSaid("Connected to Attic")
            phone.waitFor("The Night Porter")
            phone.shoot("server-shelf")
            val id = phone.graph.downloads.sources.servers.first().single().id
            phone.press("Download The Night Porter")
            ready("The Night Porter", 3)

            // The key was changed on the server, and the list that was kept belongs to the old one.
            komga.key = "second-key"
            phone.back()
            phone.search()
            phone.type("porter")
            phone.waitFor("Sign in")
            phone.tap("Sign in")
            phone.type(komga.key, into = "API key")
            phone.tap("Connect")
            phone.wasSaid("Connected to Attic")
            phone.waitFor("The Night Porter")
            assertThat(phone.graph.downloads.sources.servers.first().single().id).isEqualTo(id)
            phone.back()
            phone.waitFor("In your library")
        }
    }

    @Test
    fun `a server that was disconnected can be connected again for the chapters that wait for it`() = test {
        TestKomga(samplePages("First wind")).use { komga ->
            val sources = phone.graph.downloads.sources
            val (server, _) = sources.add(yomu.sources.ServerKind.KOMGA, "Attic", komga.address, yomu.sources.net.Credential.ApiKey(komga.key))
            val offer = phone.graph.downloads.look(sources[server.id]!!.search("porter", null).items.single())
            sources.forget(server.id)
            phone.graph.downloads.take(offer, Keep.ALL, newToo = false)
            phone.size(360, 800)
            phone.start()
            phone.tap("Downloads")
            phone.waitFor("All 3 chapters")
            phone.shoot("downloads-sign-in")
            phone.tap("Connect it")
            phone.waitFor("Your waiting chapters come from a server that isn’t connected anymore.")
            phone.shoot("server-again")
            phone.type(komga.address, into = "Address")
            phone.type(komga.key, into = "API key")
            phone.tap("Connect")
            ready("The Night Porter", 3)
            assertThat(sources.servers.first().single().id).isEqualTo(server.id)
        }
    }

    private fun toServers() {
        phone.press("Settings")
        compose.onNodeWithText("Your own server").performScrollTo()
        phone.tap("Your own server")
    }

    @Test
    fun `the settings lead to where a server can be disconnected, also one that has to be signed in to again`() = test {
        val sources = phone.graph.downloads.sources
        suspend fun names() = sources.servers.first().map { it.name }
        TestKomga(samplePages("First wind")).use { komga ->
            sources.add(yomu.sources.ServerKind.KOMGA, "Attic", komga.address, yomu.sources.net.Credential.ApiKey(komga.key))
            // Its sign-in stayed on the phone before.
            TestSource("cellar", "Cellar").use(phone::connect)
            phone.size(360, 800)
            phone.startInLibrary()
            toServers()
            phone.tap("Attic")
            phone.waitFor("The Night Porter")
            phone.press("More")
            phone.tap("Disconnect")
            phone.waitFor("Attic is disconnected")
            assertThat(phone.sees("Keep the screen on")).isTrue()
            assertThat(names()).containsExactly("Cellar")
            phone.tap("Undo")
            until { names().size == 2 }

            phone.tap("Your own server")
            phone.tap("Cellar")
            phone.waitFor("Sign in again")
            phone.waitFor("Disconnect")
            compose.onNodeWithText("Disconnect").performScrollTo()
            compose.onNodeWithText("Disconnect").assertIsDisplayed()
            phone.shoot("server-lost")
            phone.size(320, 640, text = 2f)
            compose.onNodeWithText("Disconnect").performScrollTo()
            phone.shoot("server-lost-large")
            phone.size(360, 800)
            phone.tapTwice("Disconnect")
            phone.waitFor("Cellar is disconnected")
            assertThat(phone.sees("Keep the screen on")).isTrue()
            phone.shoot("server-gone")
            assertThat(names()).containsExactly("Attic")
            phone.tap("Undo")
            until { names().size == 2 }

            // One that is signed in has that on its list, and not twice.
            phone.tap("Your own server")
            phone.tap("Attic")
            phone.waitFor("The Night Porter")
            phone.press("More")
            phone.tap("Change the address or the sign-in")
            phone.waitFor("Sign in again")
            assertThat(phone.sees("Disconnect")).isFalse()
        }
    }

    @Test
    fun `the empty list of a server that is disconnected goes with it`() {
        TestSource("cellar", "Cellar").use(phone::connect)
        phone.size(360, 800)
        phone.startInLibrary()
        toServers()
        // Nobody has looked yet whether it can still be asked.
        phone.tap("192.168.1.20")
        phone.waitFor("Cellar wants you to sign in")
        phone.tap("Sign in")
        phone.waitFor("Disconnect")
        compose.onNodeWithText("Disconnect").performScrollTo()
        phone.tap("Disconnect")
        phone.waitFor("Cellar is disconnected")
        assertThat(phone.sees("wants you to sign in")).isFalse()
        assertThat(phone.sees("Keep the screen on")).isTrue()
    }

    @Test
    fun `on a tablet a comic and its chapters are side by side`() = test {
        phone.size(1280, 800)
        phone.startInLibrary()
        download("The Lantern Courier")
        ready("The Lantern Courier", 24)
        download("Lantern Street")
        ready("Lantern Street", 6)
        phone.graph.library.setRead(phone.series("The Lantern Courier"), phone.chapters("The Lantern Courier").take(15), read = true)
        phone.read("The Lantern Courier", 15, 2, 0.4)
        phone.tap("Lantern Street", first = true)
        phone.waitFor("Read chapter 1")
        fun left(text: String) = compose.onAllNodesWithText(text, substring = true)[0].fetchSemanticsNode().boundsInRoot.left
        for ((width, height) in listOf(1280 to 800, 1100 to 840, 840 to 600)) for (text in listOf(1f, 2f)) {
            phone.size(width, height, text)
            phone.shoot("tablet-$width${if (text > 1f) "-large" else ""}")
            assertWithMessage("$width").that(left("on this phone")).isGreaterThan(left(if (text > 1f) "Read" else "Read chapter 1"))
            compose.onNodeWithContentDescription("More").assertIsDisplayed()
        }
        phone.size(1280, 800, look = Look.DIMMED)
        phone.shoot("tablet-dimmed")
        // Folded up it is one screen, with the way back to the library.
        phone.size(411, 891)
        phone.shoot("tablet-folded")
        phone.waitFor("Read chapter 1")
        phone.back()
        phone.waitFor("Continue")
    }

    @Test
    fun `what is set in a sheet of the settings leads back to them`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        download("Lantern Street")
        ready("Lantern Street", 6)
        for ((row, inside) in listOf("Stay ahead" to "The number that a new comic starts with", "Backup file" to "Save a backup file", "Files and folders" to "Pick a folder")) {
            phone.press("Settings")
            assertThat(phone.sees("Never saved")).isTrue()
            compose.onNodeWithText(row).performScrollTo()
            phone.tap(row)
            phone.waitFor(inside)
            phone.shoot("settings-${row.substringBefore(' ').lowercase()}")
            // A sheet is a window of its own, so this leaves the settings with it.
            phone.back()
        }
    }

    @Test
    fun `every sheet can be scrolled on a small screen with large letters`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        download("Lantern Street")
        ready("Lantern Street", 6)
        phone.size(480, 320, text = 2f)
        fun reaches(text: String) {
            compose.onNodeWithText(text).performScrollTo()
            compose.onNodeWithText(text).assertIsDisplayed()
        }
        phone.press("Settings")
        compose.onNodeWithText("Background").performScrollTo()
        phone.tap("Background")
        reaches("Dark grey")
        phone.tap("Dark grey")
        compose.onNodeWithText("Storage").performScrollTo()
        phone.tap("Storage")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Lantern Street"))
        phone.tap("Lantern Street", first = true)
        // Its button stays below what scrolls.
        phone.waitFor("Remove 6 chapters")
        compose.onNodeWithText("Remove 6 chapters").assertIsDisplayed()
    }

    @Test
    fun `Android is only asked about the home network for a server that is there`() = test {
        for (address in listOf("http://192.168.1.20:25600", "10.0.0.4", "172.20.1.1:5000/opds", "http://[fd00::12]:25600", "http://[fe80::1]", "http://169.254.3.4")) assertWithMessage(address).that(isAtHome(address)).isTrue()
        for (address in listOf("https://1.1.1.1", "http://[2606:4700::1111]/opds", "127.0.0.1:8080", "http://")) assertWithMessage(address).that(isAtHome(address)).isFalse()
    }

    @Test
    fun `a server of one's own`() {
        phone.size(360, 800)
        phone.startInLibrary()
        phone.tap("Add your own comics")
        phone.tap("Connect your own server")
        phone.shoot("server")
        phone.tap("Connect")
        assertThat(phone.sees("Type the address first")).isTrue()
        all("server")
    }

    @Test
    fun `looking around at a source`() {
        phone.connect(home)
        phone.size(360, 800)
        phone.start()
        phone.search()
        phone.tap("My server")
        phone.waitFor("The Lantern Courier")
        phone.shoot("source")
    }
}
