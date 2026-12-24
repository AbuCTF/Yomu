package io.github.abuctf.yomu

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTextExactly
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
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
        val free = TestShelf(shelf, *comics.map { (title, genre) -> TestShelf.Comic(title, listOf(genre, "Adventure").distinct(), 6, if (title == "Winter Line") "CC BY-NC-ND 4.0" else "CC BY 4.0", mature = title == "Lantern Street") }.toTypedArray())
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
        phone.size(360, 800, look = Look.DAY)
        phone.shoot("$name-day")
        phone.size(360, 800)
    }

    @Test
    fun `search, download, and read what arrived`() {
        phone.size(360, 800)
        phone.start()
        phone.tap("Search for a title")
        phone.shoot("search")
        phone.type("lantern")
        phone.waitFor("Lantern Street")
        phone.waitFor("Tappytoon")
        phone.shoot("results")
        all("results")
        phone.press("Download The Lantern Courier")
        phone.waitFor("24 chapters")
        phone.shoot("sheet")
        all("sheet")
        phone.tap("Download 24 chapters")
        phone.waitFor("Downloading The Lantern Courier")
        phone.shoot("taken")
        phone.tap("Library")
        phone.waitFor("The Lantern Courier")
        ready("The Lantern Courier", 3)
        phone.shoot("library-arriving")
        phone.tap("The Lantern Courier", first = true)
        phone.shoot("series-after")
        phone.tap("Read chapter 1")
        phone.back()
        phone.back()
        phone.tap("Search")
        assertThat(phone.sees("lantern")).isTrue()
        phone.waitFor("In your library")
        phone.shoot("results-mine")
    }

    @Test
    fun `a comic that Yomu knows from the start needs no search and no server`() {
        shelf.put("Winter Line", "1. Snow" to samplePages("The last letter"))
        phone.size(360, 800)
        phone.start()
        phone.shoot("library-empty")
        phone.tap("Free comics")
        phone.waitFor("Free to read")
        // The covers are inside the app here.
        repeat(20) { if (phone.graph.shelf.items.value.take(6).any { phone.graph.pictures.inMemory(it.cover!!.page) == null }) Thread.sleep(100) }
        phone.shoot("free")
        all("free")
        compose.onNode(hasTextExactly("Mystery")).performClick()
        phone.waitFor("Winter Line")
        assertThat(phone.sees("Paper Tigers")).isFalse()
        phone.tap("Lantern Street")
        phone.waitFor("Its own site")
        assertThat(phone.sees("Not for children")).isTrue()
        assertThat(phone.sees("Lantern Street by Hana Seo, CC BY 4.0")).isTrue()
        phone.shoot("comic")
        all("comic")
        phone.tap("Download")
        phone.waitFor("All 6 chapters")
        assertThat(phone.sees("Not for children")).isTrue()
        phone.shoot("comic-sheet")
        phone.tap("Download 6 chapters")
        phone.waitFor("Downloading Lantern Street")
        ready("Lantern Street", 6)
        phone.waitFor("Open")
        phone.shoot("comic-taken")
        phone.back()
        phone.waitFor("In your library")
        // Found by its name, it leads to the same page.
        phone.type("winter")
        phone.waitFor("Winter Line")
        phone.shoot("free-found")
        phone.tap("Winter Line")
        phone.waitFor("Its own site")
    }

    @Test
    fun `a well-known title says where it is published, and has no download`() {
        phone.lookup.titles.clear()
        phone.size(360, 800)
        phone.start()
        phone.tap("Search")
        phone.waitFor("Free to read")
        phone.scrollTo("2 well-known titles")
        phone.tap("2 well-known titles")
        phone.waitFor("Tower of God")
        phone.shoot("known")
        all("known")
        phone.tap("Manga")
        assertThat(phone.sees("Tower of God")).isFalse()
        assertThat(phone.sees("One Piece") && phone.sees("VIZ")).isTrue()
        phone.back()
        phone.type("tower of")
        phone.waitFor("WEBTOON")
        assertThat(phone.sees("Not available to download here")).isTrue()
        // Nothing here came from the service.
        assertThat(phone.sees("Titles and links from MangaBaka")).isFalse()
        phone.shoot("known-found")
    }

    private fun ready(title: String, count: Int) = runBlocking {
        withTimeout(30_000) { phone.graph.library.shelf.first { shelf -> shelf.any { it.series.title == title && it.ready + it.read >= count } } }
    }

    private suspend fun download(title: String): Long = phone.graph.downloads.take(phone.graph.downloads.look(shelf.search(title).items.first { it.title == title }), Keep.ALL, newToo = true)

    @Test
    fun `only the user removes something, and can take it back`() = test {
        phone.size(360, 800)
        phone.start()
        val id = download("Lantern Street")
        ready("Lantern Street", 6)
        phone.graph.library.setRead(phone.series("Lantern Street"), phone.chapters("Lantern Street").take(4), true)
        phone.press("Settings")
        compose.onNodeWithText("Storage").performScrollTo()
        phone.shoot("settings-end-of-list")
        phone.tap("Storage")
        phone.waitFor("4 chapters you have read")
        phone.shoot("storage")
        all("storage")
        phone.tap("Remove them, frees", first = true)
        phone.waitFor("4 chapters removed")
        phone.waitFor("Nothing you have read is still here")
        phone.shoot("storage-undo")
        assertThat(phone.hardware.folder.walk().count { it.extension == "jpg" }).isEqualTo(36)
        phone.tap("Undo")
        phone.waitFor("4 chapters you have read")
        assertThat(phone.chapters("Lantern Street").count { it.state == State.READY }).isEqualTo(6)

        phone.tap("Remove them, frees", first = true)
        // The line at the bottom leaves after 8 seconds, and the files with it.
        repeat(10) { compose.mainClock.advanceTimeBy(1000) }
        withTimeout(10_000) { phone.graph.library.chapters(id).first { rows -> rows.count { it.chapter.state == State.AWAY } == 4 } }
        withTimeout(10_000) { while (phone.hardware.folder.walk().count { it.extension == "jpg" } > 12) kotlinx.coroutines.delay(50) }
        assertThat(phone.graph.library.chapters(id).first().count { it.isRead }).isEqualTo(4)
    }

    @Test
    fun `a source that doesn't answer says so, and the others go on`() {
        home.trouble = java.io.IOException("off")
        phone.size(360, 800)
        phone.start()
        phone.tap("Search")
        phone.type("courier")
        phone.waitFor("My server")
        phone.waitFor("The Lantern Courier")
        phone.shoot("results-failed")
        phone.type("nothing like it")
        phone.waitFor("Retry")
        home.trouble = null
        phone.tap("Retry")
        phone.waitFor("Nothing found for")
        phone.shoot("results-none")
    }

    @Test
    fun `what is typed goes to nobody else once that is switched off`() {
        phone.size(360, 800)
        phone.start()
        phone.tap("Search")
        phone.type("courier")
        phone.waitFor("The Lantern Courier")
        assertThat(phone.lookup.asked).contains("courier")
        phone.press("Clear")
        phone.lookup.asked.clear()
        phone.scrollTo("Don’t ask MangaBaka")
        phone.tap("Don’t ask MangaBaka")
        phone.type("lantern")
        phone.waitFor("Lantern Street")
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
        phone.waitFor("pages checked")
        phone.waitFor("/s")
        phone.shoot("downloads")
        all("downloads")
        phone.hardware.net.value = Net(online = false, wifi = false)
        phone.waitFor("Waiting for internet")
        phone.shoot("downloads-offline")
        phone.hardware.net.value = Net(online = true, metered = true, wifi = false)
        phone.waitFor("Use mobile data once")
        phone.shoot("downloads-wifi")
        phone.tap("Library")
        phone.tap("The Lantern Courier")
        phone.shoot("series-arriving")
        all("series-arriving")
    }

    /** docs/pictures has copies of these. */
    @Test
    fun `the pictures of downloading in the README`() = test {
        val other = samplePages("First wind")
        shelf.put("Lantern Street", *List(6) { "${it + 1}. Street ${it + 1}" to other.map { page -> page.named("$it") } }.toTypedArray())
        phone.size(360, 780)
        phone.start()
        phone.tap("Search for a title")
        phone.type("lantern")
        phone.waitFor("Tappytoon")
        phone.waitFor("Lantern Street")
        phone.key(android.view.KeyEvent.KEYCODE_ESCAPE)
        phone.shoot("readme-search")
        phone.press("Download The Lantern Courier")
        phone.tap("Keep the next 20 ready")
        phone.press("The next 10")
        phone.shoot("readme-choose")
        phone.back()
        shelf.speed = 60_000
        download("The Lantern Courier")
        download("Lantern Street")
        phone.tap("Downloads")
        withTimeout(20_000) { phone.graph.downloads.status.first { all -> all.values.any { it.active && it.done in 2..4 } } }
        phone.waitFor("/s")
        phone.shoot("readme-downloads")
        ready("The Lantern Courier", 1)
        shelf.speed = 6_000
        phone.tap("Library")
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Read chapter 1")
        withTimeout(20_000) {
            while (!phone.sees("The bridge is out")) phone.key(android.view.KeyEvent.KEYCODE_PAGE_DOWN)
        }
        repeat(3) { phone.key(android.view.KeyEvent.KEYCODE_PAGE_DOWN) }
        phone.waitFor("Tell me when it’s ready")
        phone.waitFor("2 of 6 pages are here")
        phone.shoot("readme-next")
    }

    @Test
    fun `picking chapters by number`() {
        phone.size(360, 800)
        phone.start()
        phone.tap("Search for a title")
        phone.type("courier")
        phone.waitFor("Download The Lantern Courier")
        phone.press("Download The Lantern Courier")
        phone.tap("Pick chapters")
        phone.shoot("pick")
        all("pick")
        phone.tap("None")
        assertThat(phone.sees("None picked")).isTrue()
        phone.shoot("pick-none")
        phone.tap("The wrong address", first = true)
        assertThat(phone.sees("Download 1 chapter")).isTrue()
        phone.tap("All")
        assertThat(phone.sees("24 of 24 picked")).isTrue()
        assertThat(phone.sees("Download 24 chapters")).isTrue()
    }

    @Test
    fun `as many of the next chapters as one wants, and single ones`() = test {
        phone.size(411, 1500)
        phone.start()
        phone.tap("Search for a title")
        phone.type("courier")
        phone.waitFor("Download The Lantern Courier")
        phone.press("Download The Lantern Courier")
        phone.waitFor("24 chapters")
        phone.tap("Keep the next 20 ready")
        phone.press("The next 5")
        assertThat(phone.sees("Keep the next 5 ready")).isTrue()
        phone.shoot("sheet-next")
        phone.tap("Download 5 chapters")
        phone.waitFor("Downloading The Lantern Courier")
        assertThat(phone.graph.settings.prefs.value.ahead).isEqualTo(5)
        phone.tap("Open")
        ready("The Lantern Courier", 5)
        phone.waitFor("The next 5")
        val id = phone.series("The Lantern Courier").id
        fun here() = runBlocking { phone.graph.library.chapters(id).first() }.filter { it.chapter.state == State.READY }.map { it.chapter.number }
        assertThat(here()).isEqualTo((1..5).map { "$it" })

        // One tap on the arrow gets one chapter, and nothing opens.
        phone.press("Download chapter 9")
        ready("The Lantern Courier", 6)
        assertThat(here()).isEqualTo(listOf("1", "2", "3", "4", "5", "9"))
        phone.waitFor("Download chapter 8")
        phone.shoot("series-picked")

        phone.tap("Keep ready")
        phone.shoot("keep")
        phone.press("The next 10")
        ready("The Lantern Courier", 10)
        assertThat(here()).isEqualTo((1..10).map { "$it" })

        shelf.most = 0
        phone.tap("Keep ready")
        phone.tap("All chapters")
        withTimeout(10_000) { phone.graph.downloads.status.first { all -> all.values.count { it.state == yomu.engine.State.WANTED } == 14 } }
        phone.tap("Keep ready")
        phone.tap("Only what I pick")
        phone.waitFor("14 chapters are out of the queue")
        phone.shoot("series-fewer")
        phone.tap("Undo")
        withTimeout(10_000) { phone.graph.downloads.status.first { all -> all.values.count { it.state == yomu.engine.State.WANTED } == 14 } }
        phone.waitFor("All chapters")
    }

    @Test
    fun `typing the end of a range doesn't move its beginning`() {
        phone.size(360, 800)
        phone.start()
        phone.tap("Search for a title")
        phone.type("courier")
        phone.waitFor("Download The Lantern Courier")
        phone.press("Download The Lantern Courier")
        phone.tap("Pick chapters")
        phone.type("4", into = "From chapter")
        phone.type("1", into = "To chapter")
        assertThat(phone.sees("Download 1 chapter")).isTrue()
        phone.type("12", into = "To chapter")
        assertThat(phone.sees("Download 9 chapters")).isTrue()
        // And the same the other way round.
        phone.type("2", into = "From chapter")
        phone.type("20", into = "From chapter")
        assertThat(phone.sees("Download 1 chapter")).isTrue()
        phone.type("", into = "From chapter")
        phone.type("10", into = "From chapter")
        assertThat(phone.sees("Download 3 chapters")).isTrue()
    }

    @Test
    fun `what was chosen in the sheet stays when somebody takes another source`() {
        phone.size(360, 800)
        phone.start()
        phone.tap("Search for a title")
        phone.type("courier")
        phone.waitFor("Download The Lantern Courier")
        phone.press("Download The Lantern Courier")
        phone.tap("Keep the next 20 ready")
        phone.tap("Get new chapters too")
        phone.tap("My server")
        phone.waitFor("22 chapters")
        assertThat(phone.sees("Download 20 chapters")).isTrue()
        phone.tap("Download 20 chapters")
        phone.waitFor("Downloading The Lantern Courier")
        val origin = runBlocking { phone.graph.downloads.origins.first().single() }
        assertThat(origin.source).isEqualTo("home")
        assertThat(origin.keep).isEqualTo(Keep.NEXT)
        assertThat(origin.newToo).isFalse()
    }

    private suspend fun until(what: suspend () -> Boolean) = withTimeout(20_000) { while (!what()) kotlinx.coroutines.delay(20) }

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
            phone.tap("Search")
            phone.type("porter")
            phone.waitFor("Nothing found for")
            phone.press("Clear")
            phone.scrollTo("Connect your own server")
            phone.tap("Connect your own server")
            phone.type(komga.address, into = "Address")
            phone.type(komga.key, into = "API key")
            phone.type("Attic", into = "What to call it")
            phone.tap("Connect")
            phone.waitFor("Connected to Attic")
            phone.waitFor("The Night Porter")
            phone.shoot("server-shelf")
            val id = phone.graph.downloads.sources.servers.first().single().id
            phone.press("Download The Night Porter")
            phone.tap("Download 3 chapters")
            ready("The Night Porter", 3)

            // The key was changed on the server, and the list that was kept belongs to the old one.
            komga.key = "second-key"
            phone.back()
            phone.type("porter")
            phone.waitFor("Sign in")
            phone.tap("Sign in")
            phone.type(komga.key, into = "API key")
            phone.tap("Connect")
            phone.waitFor("Connected to Attic")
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
            phone.tap("Sign in")
            phone.waitFor("Connect the server again that the waiting chapters come from.")
            phone.shoot("server-again")
            phone.type(komga.address, into = "Address")
            phone.type(komga.key, into = "API key")
            phone.tap("Connect")
            ready("The Night Porter", 3)
            assertThat(sources.servers.first().single().id).isEqualTo(server.id)
        }
    }

    @Test
    fun `a long series begins near the chapter to read next, and the ones before are a tap away`() = test {
        phone.size(360, 800)
        phone.start()
        download("The Lantern Courier")
        ready("The Lantern Courier", 24)
        val library = phone.graph.library
        library.setRead(phone.series("The Lantern Courier"), phone.chapters("The Lantern Courier").take(15), read = true)
        phone.tap("The Lantern Courier", first = true)
        phone.waitFor("Show 14 earlier chapters")
        phone.shoot("series-long")
        assertThat(phone.sees("Read chapter 16")).isTrue()
        compose.onNode(hasTextExactly("14", "The bridge is out", "Read")).assertDoesNotExist()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Show 14 earlier chapters"))
        phone.tap("Show 14 earlier chapters")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTextExactly("1", "The last letter", "Read"))
        assertThat(phone.sees("Show 14 earlier chapters")).isFalse()
        phone.shoot("series-long-all")
        // From far away there is a way back to where one was.
        phone.tap("Go to 16")
        compose.onNode(hasTextExactly("16", "Rain on the roof")).assertIsDisplayed()
        phone.shoot("series-long-back")
    }

    @Test
    fun `on a tablet the library and a series are side by side`() = test {
        phone.size(1280, 800)
        phone.start()
        download("The Lantern Courier")
        ready("The Lantern Courier", 24)
        download("Lantern Street")
        ready("Lantern Street", 6)
        phone.graph.library.setRead(phone.series("The Lantern Courier"), phone.chapters("The Lantern Courier").take(15), read = true)
        phone.read("The Lantern Courier", 15, 2, 0.4)
        phone.tap("Lantern Street", first = true)
        phone.waitFor("Read chapter 1")
        for ((width, height) in listOf(1280 to 800, 1100 to 840, 840 to 600)) for (text in listOf(1f, 2f)) {
            phone.size(width, height, text)
            phone.shoot("tablet-$width${if (text > 1f) "-large" else ""}")
            assertWithMessage("$width").that(phone.sees("Read chapter 1") && phone.sees("The Lantern Courier")).isTrue()
            compose.onNodeWithContentDescription("More").assertIsDisplayed()
        }
        phone.size(1280, 800, look = Look.DAY)
        phone.shoot("tablet-day")
        // Folded up it is one screen, with the way back to the library.
        phone.size(411, 891)
        phone.shoot("tablet-folded")
        phone.waitFor("Read chapter 1")
        phone.back()
        phone.waitFor("Continue")
    }

    @Test
    fun `new chapters are a filter of their own until the series was opened`() = test {
        phone.size(360, 800)
        phone.start()
        download("Lantern Street")
        ready("Lantern Street", 6)
        phone.tap("New 0")
        phone.waitFor("No series has new chapters since you last read it")
        phone.shoot("library-new-none")
        for ((row, inside) in listOf("Keep ready" to "For the next series you download", "Backup file" to "Save a backup file", "Add files or a folder" to "Pick a folder")) {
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
        phone.start()
        download("Lantern Street")
        ready("Lantern Street", 6)
        phone.size(480, 320, text = 2f)
        fun reaches(text: String) {
            compose.onNodeWithText(text).performScrollTo()
            compose.onNodeWithText(text).assertIsDisplayed()
        }
        phone.press("Sort")
        reaches("Last added")
        phone.tap("Last added")
        phone.press("Settings")
        compose.onNodeWithText("End of a chapter").performScrollTo()
        phone.tap("End of a chapter")
        reaches("Flow on")
        phone.tap("Flow on")
        compose.onNodeWithText("Storage").performScrollTo()
        phone.tap("Storage")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Lantern Street"))
        phone.tap("Lantern Street", first = true)
        reaches("Remove all 6 chapters")
    }

    @Test
    fun `Android is only asked about the home network for a server that is there`() = test {
        for (address in listOf("http://192.168.1.20:25600", "10.0.0.4", "172.20.1.1:5000/opds", "http://[fd00::12]:25600", "http://[fe80::1]", "http://169.254.3.4")) assertWithMessage(address).that(isAtHome(address)).isTrue()
        for (address in listOf("https://1.1.1.1", "http://[2606:4700::1111]/opds", "127.0.0.1:8080", "http://")) assertWithMessage(address).that(isAtHome(address)).isFalse()
    }

    @Test
    fun `a server of one's own`() {
        phone.size(360, 800)
        phone.start()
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
        phone.tap("Search")
        phone.tap("My server")
        phone.waitFor("The Lantern Courier")
        phone.shoot("source")
    }
}
