package io.github.abuctf.yomu

import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import io.github.abuctf.yomu.data.State
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

/** The pictures in the README: the app as it comes, with the three comics that have chapters inside it, their own names and their own pages. */
@RunWith(AndroidJUnit4::class)
class ReadmePicturesTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private lateinit var phone: Phone

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        phone = Phone(compose, temporary.newFolder("Comics"), isReal = true)
        phone.size(360, 800)
    }

    @After
    fun tearDown() = phone.close()

    private suspend fun get(title: String, count: Int) {
        val card = phone.graph.shelf.items.value.first { it.series.card.title == title }.series.card
        val offer = phone.graph.downloads.look(card)
        phone.graph.downloads.begin(offer, offer.list.chapters.take(count).mapTo(HashSet()) { it.key }, null)
        // The cover is the one in the app too, and not the first page, which is often only a title.
        withTimeout(60_000) { phone.graph.library.shelf.first { shelf -> shelf.any { it.series.title == title && it.ready >= count && it.series.coverOf == 0L && it.series.scene > 0 } } }
    }

    @Test
    fun `the comics inside the app, from finding one to reading it`() = runBlocking {
        phone.start()
        phone.waitFor("The Chaebol Family’s Genius Monster")
        phone.shoot("readme-discover")
        get("Coded Resistance", 1)
        get("MiniFantasyTheater", 1)
        get("Pepper&Carrot", 3)
        phone.graph.library.setRead(phone.series("Pepper&Carrot"), phone.chapters("Pepper&Carrot").take(1), read = true)
        phone.read("Pepper&Carrot", 1, 2, 0.35)
        phone.read("MiniFantasyTheater", 0, 1, 0.4)
        assertThat(phone.chapters("Pepper&Carrot").count { it.state == State.READY }).isEqualTo(3)
        phone.settle(40)
        phone.tap("Library")
        phone.shoot("readme-library")
        phone.tap("Downloads")
        phone.shoot("readme-downloads")
        phone.tap("Library")
        phone.scrollTo("MiniFantasyTheater")
        phone.shoot("readme-library-below")
        phone.tap("Library")
        phone.size(1280, 800)
        phone.shoot("readme-tablet")
    }

    @Test
    fun `its page, the sheet and the reader`() = runBlocking {
        phone.start()
        get("Pepper&Carrot", 3)
        phone.graph.library.setRead(phone.series("Pepper&Carrot"), phone.chapters("Pepper&Carrot").take(1), read = true)
        phone.read("Pepper&Carrot", 1, 2, 0.35)
        phone.settle(40)
        phone.tap("Library")
        phone.tap("Pepper&Carrot")
        phone.waitFor("Continue chapter 2")
        phone.shoot("readme-page")
        phone.press("Choose how many chapters to download")
        phone.waitFor("How many chapters?")
        phone.shoot("readme-sheet")
        phone.closeSheet()
        phone.tap("Continue chapter 2")
        phone.shoot("readme-reader")
        repeat(6) {
            phone.key(android.view.KeyEvent.KEYCODE_PAGE_DOWN)
            phone.shoot("readme-reader-$it")
            if (it == 1) {
                compose.onRoot().performTouchInput { click(center) }
                phone.shoot("readme-reader-bars")
                compose.onRoot().performTouchInput { click(center) }
                phone.settle()
            }
        }
    }
}
