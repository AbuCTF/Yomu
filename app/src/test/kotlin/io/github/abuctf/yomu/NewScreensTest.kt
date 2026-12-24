package io.github.abuctf.yomu

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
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
        phone = Phone(compose, temporary.newFolder("Comics"), shelf, home)
        val strip = samplePages("The last letter")
        fun days(count: Int) = List(count) { "${it + 1}. ${listOf("The last letter", "The bridge is out", "The wrong address", "Rain on the roof")[it % 4]}" to strip.map { page -> page.named("$it") } }.toTypedArray()
        shelf.put("The Lantern Courier", *days(24))
        shelf.put("Lantern Street", *days(6))
        home.put("The Lantern Courier", *days(20))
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
        phone.size(360, 800)
        phone.start()
        phone.tap("Search")
        phone.tap("My server")
        phone.waitFor("The Lantern Courier")
        phone.shoot("source")
    }
}
