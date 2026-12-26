package io.github.abuctf.yomu

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** The page of a comic and its sheets as pictures in app/build/shots, with the real comics. Nothing is compared: a person looks at them. */
@RunWith(AndroidJUnit4::class)
class PageShotsTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val source = TestSource()
    private val free = RealShelf(source)
    private lateinit var phone: Phone

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        phone = Phone(compose, temporary.newFolder("Comics"), source, free = free)
        val pages = painted()
        free.fill(source) { count -> List(count) { i -> "${i + 1}. ${NAMES[i % NAMES.size]}" to List(3) { pages[(i * 3 + it) % pages.size].named("$i $it") } } }
        source.put("The Ninth Sword", *Array(186) { i -> "Chapter ${i + 1}" to listOf(pages[i % pages.size].named("sword $i")) })
        source.put("Winter Line", *Array(1100) { i -> "Chapter ${i + 1}" to listOf(pages[i % pages.size].named("winter $i")) })
        source.put("The Extraordinarily Long Afternoon of Professor Wintergreen", *Array(12) { i -> "Chapter ${i + 1}" to listOf(pages[i].named("long $i")) })
        source.put("겨울의 노래", *Array(24) { i -> "Chapter ${i + 1}" to listOf(pages[i % pages.size].named("song $i")) })
    }

    @After
    fun tearDown() {
        phone.close()
        source.close()
    }

    /** Pages of the comics inside the app, for pictures of the chapters that look like some. */
    private fun painted() = listOf("ep01_Potion-of-Flight" to 1..3, "ep02_Rainbow-potions" to 1..7, "ep03_The-secret-ingredients" to 1..6).flatMap { (at, numbers) ->
        numbers.mapNotNull { n -> javaClass.getResourceAsStream("/yomu/shelf/inside/peppercarrot/en/$at/${"%03d".format(n)}.webp")?.use { it.readBytes() } }
    }.ifEmpty { samplePages("First wind") }

    private fun ready(title: String, count: Int) = runBlocking { withTimeout(60_000) { phone.graph.library.shelf.first { shelf -> shelf.any { it.series.title == title && it.ready + it.read >= count } } } }

    private suspend fun download(title: String, count: Int) {
        val downloads = phone.graph.downloads
        val offer = downloads.look(source.search(title).items.first { it.title == title })
        downloads.begin(offer, offer.list.chapters.take(count).mapTo(HashSet()) { it.key }, null)
        if (count > 0) ready(title, count)
    }

    private fun open(title: String) {
        phone.size(360, 800)
        phone.start()
        phone.tap("Discover")
        phone.scrollTo("See all 20 free comics")
        phone.tap("See all 20 free comics")
        phone.waitFor("All 20 free comics")
        phone.scrollTo(title)
        phone.tap(title)
        phone.waitFor("Read chapter 1")
    }

    private fun largest(name: String) {
        phone.size(360, 640, text = 2f)
        phone.shoot("$name-largest")
        phone.size(360, 800)
    }

    private fun inLibrary(title: String) {
        phone.tap("Library")
        phone.tap(title, first = true)
    }

    @Test
    fun `comics that nobody has read yet`() {
        open("Pepper&Carrot")
        phone.shootAll("series-new")
        phone.size(800, 360)
        phone.shoot("series-lying")
        phone.size(360, 800)
        phone.press("More")
        phone.shoot("series-new-more")
        phone.tap("Choose chapters")
        phone.waitFor("Tap the chapters you want")
        phone.press("Stop choosing")
        for ((title, name) in listOf("Order of Tales" to "series-grey", "Vattu" to "series-not-for-children", "Gaia" to "series-whole-picture", "Theft! A History of Music" to "series-cover-only")) {
            phone.press("Back")
            phone.scrollTo(title)
            phone.tap(title)
            phone.waitFor("Read chapter 1")
            phone.shootAll(name)
        }
    }

    @Test
    fun `one that somebody is reading`() = test {
        phone.size(360, 800)
        phone.start()
        download("Pepper&Carrot", 20)
        phone.graph.library.setRead(phone.series("Pepper&Carrot"), phone.chapters("Pepper&Carrot").take(12), true)
        phone.read("Pepper&Carrot", 12, 1, 0.42)
        inLibrary("Pepper&Carrot")
        phone.waitFor("Show 12 read")
        phone.shootAll("series")
        largest("series")
        phone.press("More")
        phone.shoot("series-more")
        phone.tap("Remove from this phone")
        phone.waitFor("What I’ve read")
        phone.shootAll("how-remove")
        phone.tap("Everything")
        phone.shoot("how-remove-everything")
        phone.closeSheet()
        phone.press("Choose how many chapters to download")
        phone.waitFor("How many chapters?")
        phone.shootAll("how-39")
        largest("how-39")
        phone.tap("Pick exact ones")
        phone.waitFor("Which chapters?")
        phone.shootAll("how-exact")
        largest("how-exact")
    }

    @Test
    fun `chapters chosen out of the list`() = test {
        phone.size(360, 800)
        phone.start()
        download("Pepper&Carrot", 16)
        phone.graph.library.setRead(phone.series("Pepper&Carrot"), phone.chapters("Pepper&Carrot").take(12), true)
        inLibrary("Pepper&Carrot")
        phone.waitFor("Show 12 read")
        phone.scrollTo("Autumn Clearout")
        phone.scrollTo("The Encounter")
        compose.onAllNodesWithText("Chapter 17", substring = true)[0].performTouchInput { longClick() }
        phone.waitFor("1 chosen")
        phone.tap("Chapter 18", first = true)
        phone.tap("Chapter 22", first = true)
        phone.shootAll("series-choosing")
    }

    @Test
    fun `long ones and ones without a picture`() = test {
        phone.size(360, 800)
        phone.start()
        download("The Ninth Sword", 56)
        phone.graph.library.setRead(phone.series("The Ninth Sword"), phone.chapters("The Ninth Sword").take(31), true)
        inLibrary("The Ninth Sword")
        phone.waitFor("Show 31 read")
        phone.shootAll("series-long")
        phone.press("Choose how many chapters to download")
        phone.waitFor("more, 25 unread are here")
        phone.shootAll("how-186")
        phone.tap("Pick exact ones")
        phone.waitFor("Which chapters?")
        // It begins in the middle, and still says of which chapters.
        compose.onNodeWithText("51 to 100").assertIsDisplayed()
        phone.shootAll("how-exact-long")
        largest("how-exact-long")
        phone.closeSheet()
        phone.press("Back")
        for ((title, name) in listOf("The Extraordinarily Long Afternoon of Professor Wintergreen" to "series-long-name", "겨울의 노래" to "series-other-script")) {
            download(title, 1)
            phone.tap(title, first = true)
            phone.waitFor("Read chapter 1")
            phone.shootAll(name)
            phone.press("Back")
        }
    }

    @Test
    fun `how it moves`() = test {
        phone.size(360, 800)
        phone.start()
        phone.tap("Discover")
        phone.scrollTo("See all 20 free comics")
        phone.tap("See all 20 free comics")
        phone.waitFor("All 20 free comics")
        phone.scrollTo("Pepper&Carrot")
        phone.film("moves-series-opening") { phone.tap("Pepper&Carrot", first = true) }
        phone.waitFor("Read chapter 1")
        phone.film("moves-how-opening") { phone.press("Choose how many chapters to download") }
        phone.waitFor("How many chapters?")
        phone.film("moves-how-number") { phone.tap("25") }
        phone.film("moves-how-closing") { phone.tap("Download 25 chapters") }
        ready("Pepper&Carrot", 25)
        phone.film("moves-series-closing") { phone.press("Back") }
    }

    private companion object {
        val NAMES = listOf(
            "The Potion of Flight", "Rainbow Potions", "The Secret Ingredients", "Stroke of Genius", "Special Holiday Episode", "The Potion Contest", "The Wish", "Pepper’s Birthday Party", "The Remedy", "Summer Special",
            "The Witches of Chaosah", "Autumn Clearout", "The Pyjama Party", "The Dragon’s Tooth", "The Crystal Ball", "The Sage of the Mountain", "A Fresh Start", "The Encounter", "Pollution", "The Picnic",
        )
    }
}
