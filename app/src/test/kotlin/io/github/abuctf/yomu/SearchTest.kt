package io.github.abuctf.yomu

import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import io.github.abuctf.yomu.search.ServerLists
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import yomu.engine.Net
import yomu.source.ChapterSource
import yomu.source.Paged
import yomu.source.PageRef
import yomu.source.SeriesCard
import yomu.source.SeriesKey

/** What Discover, the search and the servers do under a finger, and while somebody else is slow to answer. */
@RunWith(AndroidJUnit4::class)
class SearchTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val shelf = TestSource()
    private val home = TestSource("home", "Home server")

    /** Answers a search only when a test lets it. */
    private val slow = object : ChapterSource by home {
        val asked = AtomicInteger()

        @Volatile var gate: CompletableDeferred<Unit>? = null

        override suspend fun search(query: String, cursor: String?): Paged<SeriesCard> {
            asked.incrementAndGet()
            gate?.await()
            return home.search(query, cursor)
        }
    }
    private lateinit var phone: Phone

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        val free = TestShelf(shelf, *listOf("Orbit Club", "Paper Tigers", "Salt Tower", "Moss Kingdom").map { TestShelf.Comic(it, listOf("Adventure"), 6, hasScene = true) }.toTypedArray())
        phone = Phone(compose, temporary.newFolder("Comics"), shelf, slow, free = free)
        phone.size(360, 800)
    }

    @After
    fun tearDown() {
        phone.close()
        shelf.close()
        home.close()
    }

    private fun until(what: () -> Boolean) = compose.waitUntil(15_000) { what() }
    private fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
    private fun chapters() = arrayOf("1. Night 1" to samplePages("First wind"))

    @Test
    fun `a swipe that begins on the button goes to the next comic, and a slow one back goes back by one`() {
        phone.start()
        phone.waitFor("1 of 4")
        compose.onNodeWithText("Read chapter 1").performTouchInput { swipe(center, center - Offset(500f, 0f), 150) }
        phone.waitFor("2 of 4")
        compose.onRoot().performTouchInput { swipe(Offset(width * 0.9f, height * 0.3f), Offset(width * 0.2f, height * 0.3f), 150) }
        phone.waitFor("3 of 4")
        compose.onNodeWithText("Read chapter 1").performTouchInput { swipe(Offset(0f, centerY), Offset(width * 0.95f, centerY), 1500) }
        phone.waitFor("2 of 4")
    }

    @Test
    fun `what lies over the pictures leaves a tap to the comic that is in sight`() {
        phone.start()
        phone.waitFor("1 of 4")
        compose.onNodeWithText("Read chapter 1").performTouchInput { swipe(center, center - Offset(500f, 0f), 150) }
        phone.waitFor("Paper Tigers")
        compose.onRoot().performTouchInput { down(Offset(width / 2f, height * 0.3f)); up() }
        phone.waitFor("Hana Seo")
        assertThat(phone.sees("Paper Tigers")).isTrue()
    }

    @Test
    fun `better matches wait until somebody asks for them, and the others come in below`() {
        for (title in listOf("Salt", "The Salt Road")) home.put(title, *chapters())
        slow.gate = CompletableDeferred()
        phone.start()
        phone.search()
        phone.type("salt")
        // What the phone knows is there before anybody has answered.
        phone.waitFor("Salt Tower")
        assertThat(phone.sees("The Salt Road")).isFalse()
        until { slow.asked.get() == 1 }
        phone.waitFor("Asking Home server")
        val before = top("Salt Tower")
        compose.onRoot().performTouchInput { down(Offset(width / 2f, height * 0.75f)); up() }
        slow.gate!!.complete(Unit)
        phone.waitFor("1 closer match")
        phone.shoot("search-closer")
        assertThat(top("Salt Tower")).isEqualTo(before)
        assertThat(top("The Salt Road")).isGreaterThan(before)
        phone.tap("1 closer match")
        assertThat(top("Salt")).isLessThan(top("Salt Tower"))
        assertThat(phone.sees("closer match")).isFalse()
    }

    @Test
    fun `a server that is silent is left alone until something changes`() {
        home.put("The Old Tower", *chapters())
        home.trouble = IOException("off")
        phone.start()
        phone.search()
        phone.type("tower")
        phone.waitFor("Home server didn’t answer.")
        phone.type("old tower")
        phone.waitFor("Nothing so far")
        assertThat(slow.asked.get()).isEqualTo(1)
        phone.tap("Try again")
        until { slow.asked.get() == 2 }
        phone.waitFor("Home server didn’t answer.")
        phone.hardware.net.value = Net(online = false, wifi = false)
        phone.waitFor("No internet. This is from your phone and Yomu’s own list.")
        home.trouble = null
        phone.hardware.net.value = Net(online = true)
        phone.waitFor("The Old Tower")
        assertThat(slow.asked.get()).isEqualTo(3)
    }

    @Test
    fun `one letter asks nobody, and says so when it finds nothing here`() {
        phone.start()
        phone.search()
        phone.type("q")
        phone.waitFor("Type at least two letters")
        assertThat(slow.asked.get()).isEqualTo(0)
        assertThat(phone.lookup.asked).isEmpty()
    }

    @Test
    fun `a title that was opened on its official site is found again in the search`() {
        phone.start()
        phone.scrollTo("See all 2 titles")
        phone.tap("Tower of God")
        phone.tap("Read on WEBTOON")
        val opened = shadowOf(ApplicationProvider.getApplicationContext<TestApp>()).nextStartedActivity
        assertThat(opened.data.toString()).startsWith("https://www.webtoons.com/en/fantasy/tower-of-god")
        assertThat(opened.flags and Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER).isNotEqualTo(0)
        phone.back()
        phone.scrollTo("Search for a title")
        phone.tap("Search for a title")
        phone.waitFor("On WEBTOON")
        phone.shoot("search-opened")
        phone.press("Open Tower of God on WEBTOON")
        assertThat(shadowOf(ApplicationProvider.getApplicationContext<TestApp>()).nextStartedActivity.data).isEqualTo(opened.data)
    }

    @Test
    fun `a server that doesn't answer still shows what it had the last time`() {
        TestKomga(samplePages("First wind")).use { komga ->
            phone.startInLibrary()
            phone.tap("Add your own comics")
            phone.tap("Connect your own server")
            phone.shoot("server")
            phone.type(komga.address, into = "Address")
            phone.type("wrong-key", into = "API key")
            phone.tap("Connect")
            phone.waitFor("Komga didn’t accept this key.")
            phone.shoot("server-wrong-key")
            phone.type(komga.key, into = "API key")
            phone.tap("Connect")
            // Nobody has given it a name.
            phone.waitFor("Connected to Home server")
            phone.waitFor("The Night Porter")
            phone.shoot("source")
            phone.back()
        }
        phone.search()
        phone.tap("Home server", first = true)
        phone.waitFor("Home server didn’t answer. This is its list from")
        assertThat(phone.sees("The Night Porter")).isTrue()
        phone.shoot("source-off")
    }

    @Test
    fun `the list that is kept of a server has no address in it`() {
        val folder = temporary.newFolder("servers")
        val lists = ServerLists(folder) { 1000 }
        lists.keep("attic", List(70) { SeriesCard(SeriesKey("attic", "series/$it"), "Comic $it", cover = PageRef("https://attic.example/api/opds/top-secret-key/$it.jpg", headers = mapOf("X-API-Key" to "top-secret-key")), chapterCount = it) })
        val text = folder.listFiles()!!.single().readText()
        assertThat(text).doesNotContain("secret")
        assertThat(text).doesNotContain("attic.example")
        val old = lists.of("attic")!!
        assertThat(old.at).isEqualTo(1000)
        assertThat(old.items).hasSize(60)
        assertThat(old.items[7].run { Triple(title, chapterCount, key) }).isEqualTo(Triple("Comic 7", 7, SeriesKey("attic", "series/7")))
        lists.forget("attic")
        assertThat(lists.of("attic")).isNull()
    }
}
