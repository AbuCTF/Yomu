package io.github.abuctf.yomu

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.SeriesRow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** Later, Paused, Dropped and "Wait for 10" on the screen: the sheet, the page of the comic, the library and Discover. */
@RunWith(AndroidJUnit4::class)
class StatusScreensTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val source = TestSource()
    private lateinit var phone: Phone
    private val graph get() = phone.graph

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        phone = Phone(compose, temporary.newFolder("Comics").also { samples.resolve("Kite Season").copyRecursively(it.resolve("Kite Season")) }, source)
        for (title in TITLES) put(title, 4)
        phone.size(360, 800)
    }

    @After
    fun tearDown() {
        phone.close()
        source.close()
    }

    private fun put(title: String, count: Int) {
        val pages = samplePages("The last letter")
        source.put(title, *List(count) { i -> "Chapter ${i + 1}" to pages.take(2).map { it.named("$title $i") } }.toTypedArray())
    }

    private suspend fun take(title: String): Long = graph.downloads.take(graph.downloads.look(source.search(title).items.single { it.title == title }), Keep.ALL, newToo = true).also { id -> row(id) { it.ready == 4 } }
    private suspend fun row(id: Long, what: (SeriesRow) -> Boolean) = withTimeout(60_000) { graph.library.shelf.first { all -> all.any { it.series.id == id && what(it) } } }.single { it.series.id == id }

    private fun status(name: String) {
        phone.press("More")
        phone.tap("Status")
        phone.waitFor("What’s on this phone stays")
        phone.tap(name)
    }

    @Test
    fun `a comic is paused with one tap, its page says so, and one more tap goes on`() = test {
        phone.start()
        val id = take("Salt Tower")
        phone.tap("Library")
        phone.tap("Salt Tower", first = true)
        phone.press("More")
        phone.tap("Status")
        phone.waitFor("What’s on this phone stays")
        phone.shootAll("status", wide = false)
        phone.tap("Paused")
        phone.wasSaid("Salt Tower is paused")
        row(id) { it.aim == Aim.PAUSED && it.ready == 4 }
        put("Salt Tower", 6)
        graph.downloads.lookForNew(rightNow = true)
        phone.waitFor("Paused. New chapters wait until you go on.")
        phone.shootAll("series-paused")
        phone.tap("Go on with it")
        phone.wasSaid("Salt Tower goes on, with 2 chapters on the way")
        row(id) { it.aim == Aim.READING && it.ready == 6 }
        phone.waitFor("Chapter 1")
        assertThat(phone.sees("Paused. New chapters wait")).isFalse()
        status("Dropped")
        phone.wasSaid("Salt Tower is dropped")
        phone.waitFor("Dropped. New chapters don’t come.")
        phone.waitFor("Undo")
        phone.tap("Undo")
        row(id) { it.aim == Aim.READING }
    }

    @Test
    fun `the library shows what somebody means to do with each comic, and Continue leaves those alone that stand still`() = test {
        phone.start()
        val (orbit, glass, salt, ember, moss) = TITLES.map { take(it) }
        // Somebody is in the middle of each of them.
        for (title in TITLES) graph.library.setRead(phone.series(title), phone.chapters(title).take(1), read = true)
        for (id in listOf(moss, ember, salt, glass, orbit)) graph.library.opened(id)
        graph.downloads.aim(orbit, Aim.PAUSED)
        graph.downloads.aim(glass, Aim.LATER)
        graph.downloads.aim(salt, Aim.GATHERS)
        graph.downloads.aim(moss, Aim.DROPPED)
        put(TITLES[2], 8)
        graph.downloads.lookForNew(rightNow = true)
        row(salt) { it.gathered == 4 }
        phone.tap("Library")
        phone.waitFor("Wait for 10")
        // The last one opened that doesn't stand still.
        assertThat(phone.sees(TITLES[2])).isTrue()
        phone.shootAll("library-status")
        phone.scrollTo("4 of 10")
        for (words in listOf("Paused", "Later", "Dropped")) phone.scrollTo(words)
        phone.filter("Dropped")
        phone.scrollTo(TITLES[4])
        assertThat(phone.sees(TITLES[1])).isFalse()
        phone.tap("Discover")
        phone.waitFor("Continue reading")
        for (still in listOf(TITLES[0], TITLES[1], TITLES[4])) assertWithMessage(still).that(phone.sees(still)).isFalse()
    }

    @Test
    fun `somebody's own files have a status too, without a word about downloads`() = test {
        phone.addComics()
        phone.startInLibrary()
        phone.tap("Kite Season", first = true)
        phone.press("More")
        phone.tap("Status")
        phone.waitFor("Until you go on with it")
        assertThat(phone.sees("Wait for 10")).isFalse()
        phone.tap("Paused")
        phone.wasSaid("Kite Season is paused")
        row(phone.series("Kite Season").id) { it.aim == Aim.PAUSED }
        phone.waitFor("Go on with it")
        phone.tap("Go on with it")
        row(phone.series("Kite Season").id) { it.aim == Aim.READING }
    }

    @Test
    fun `a comic that somebody finds goes into the library for later, and nothing of it is downloaded`() = test {
        phone.start()
        phone.search()
        phone.type("Salt")
        phone.tap("Salt Tower", first = true)
        phone.waitFor("Read chapter 1")
        phone.press("More")
        phone.waitFor("Keep it for later")
        phone.shoot("later-new")
        phone.tap("Keep it for later")
        phone.wasSaid("Salt Tower is in your library for later")
        phone.waitFor("Kept for later.")
        phone.shoot("series-later")
        row(phone.series("Salt Tower").id) { it.aim == Aim.LATER && it.here == 0 }
        assertThat(graph.downloads.status.value).isEmpty()
        assertThat(source.asked).isEmpty()
    }

    private companion object {
        val TITLES = listOf("Orbit Club", "Glass Harbor", "Salt Tower", "The Ember Road", "Moss Kingdom")
    }
}
