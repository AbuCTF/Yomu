package io.github.abuctf.yomu

import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.search.ServerLists
import io.github.abuctf.yomu.search.SourcePictures
import io.github.abuctf.yomu.search.mayKeep
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import yomu.engine.Net
import yomu.source.ChapterSource
import yomu.source.PageRef
import yomu.source.Paged
import yomu.source.Series
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.sources.ServerKind

/** What Discover, the search and the servers do under a finger, and while somebody else is slow to answer. */
@RunWith(AndroidJUnit4::class)
class SearchTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val shelf = TestSource()
    private val home = TestSource("home", "Home server")

    /** Answers only when a test lets it. */
    private val slow = object : ChapterSource by home {
        val asked = AtomicInteger()

        @Volatile var gate: CompletableDeferred<Unit>? = null

        override suspend fun search(query: String, cursor: String?): Paged<SeriesCard> {
            asked.incrementAndGet()
            gate?.await()
            return home.search(query, cursor)
        }

        override suspend fun browse(cursor: String?): Paged<SeriesCard> {
            asked.incrementAndGet()
            gate?.await()
            return home.browse(cursor)
        }
    }

    /** The free comics, whose chapters can be a long way off. */
    private val far = object : ChapterSource by shelf {
        @Volatile var gate: CompletableDeferred<Unit>? = null

        override suspend fun series(key: SeriesKey): Series {
            gate?.await()
            return shelf.series(key)
        }
    }
    private lateinit var phone: Phone

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        val free = TestShelf(shelf, *listOf("Orbit Club", "Paper Tigers", "Salt Tower", "Moss Kingdom").map { TestShelf.Comic(it, listOf("Adventure"), 6, hasScene = true) }.toTypedArray())
        phone = Phone(compose, temporary.newFolder("Comics"), far, slow, free = free)
        phone.size(360, 800)
    }

    @After
    fun tearDown() {
        phone.close()
        shelf.close()
        home.close()
    }

    private fun until(what: () -> Boolean) = compose.waitUntil(60_000) { what() }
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
        phone.waitFor("No internet. From your phone and Yomu’s own list.")
        home.trouble = null
        phone.hardware.net.value = Net(online = true)
        phone.waitFor("The Old Tower")
        assertThat(slow.asked.get()).isEqualTo(3)
    }

    @Test
    fun `the way out of a long wait on Discover is the button itself`() {
        shelf.put("Orbit Club", *chapters())
        far.gate = CompletableDeferred()
        phone.start()
        phone.waitFor("1 of 4")
        phone.tap("Read chapter 1")
        phone.waitFor("Getting the chapter")
        repeat(3) { compose.mainClock.advanceTimeBy(10_000) }
        phone.tap("Stop")
        phone.waitFor("Read chapter 1")
        far.gate = null
        phone.tap("Read chapter 1")
        until { !phone.sees("1 of 4") }
    }

    @Test
    fun `without internet the button on Discover says what it can do, and does it`() {
        shelf.put("Orbit Club", *chapters())
        phone.hardware.net.value = Net(online = false, wifi = false)
        phone.start()
        phone.tap("Get it when I’m online")
        phone.waitFor("Waiting for internet with 1 chapter of Orbit Club")
        phone.waitFor("1 of 4")
        // It is in line now, and its page says so.
        phone.tap("Waiting for internet")
        phone.waitFor("Hana Seo")
    }

    @Test
    fun `without internet a comic that is read to its end begins again from this phone`() = runBlocking<Unit> {
        shelf.put("Orbit Club", *chapters())
        phone.start()
        val id = phone.graph.downloads.let { it.take(it.look(shelf.search("Orbit Club").items.single { card -> card.title == "Orbit Club" }), Keep.ALL, newToo = false) }
        withTimeout(60_000) { phone.graph.library.shelf.first { all -> all.any { it.series.id == id && it.away == 0 && it.unchecked == 0 } } }
        phone.graph.library.setRead(phone.series("Orbit Club"), phone.chapters("Orbit Club"), read = true)
        phone.hardware.net.value = Net(online = false, wifi = false)
        phone.tap("Discover")
        phone.waitFor("Read chapter 1")
        assertThat(phone.sees("Get it when I’m online")).isFalse()
    }

    @Test
    fun `a server that sleeps is given time, and then there is a way out`() {
        home.put("The Old Tower", *chapters())
        slow.gate = CompletableDeferred()
        phone.connect(home)
        phone.start()
        phone.search()
        phone.tap("Home server")
        phone.waitFor("Asking Home server")
        phone.shoot("source-asking")
        compose.mainClock.advanceTimeBy(9_000)
        phone.waitFor("A server that sleeps can take half a minute.")
        compose.mainClock.advanceTimeBy(20_000)
        phone.waitFor("Change the address")
        phone.shoot("source-slow")
        val before = slow.asked.get()
        phone.tap("Try again")
        until { slow.asked.get() == before + 1 }
        slow.gate!!.complete(Unit)
        phone.waitFor("The Old Tower")
        assertThat(phone.sees("Change the address")).isFalse()
    }

    @Test
    fun `the keyboard goes when somebody scrolls, and an old search has the cursor at its end`() {
        phone.graph.settings.change { it.copy(searches = List(8) { i -> "salt $i" }) }
        phone.size(360, 500)
        phone.start()
        phone.search()
        val field = compose.onNodeWithContentDescription("Search for a title")
        field.assertIsFocused()
        compose.onRoot().performTouchInput { swipe(Offset(width / 2f, height * 0.7f), Offset(width / 2f, height * 0.5f), 200) }
        phone.settle()
        field.assertIsNotFocused()
        compose.onRoot().performTouchInput { swipe(Offset(width / 2f, height * 0.4f), Offset(width / 2f, height * 0.9f), 200) }
        phone.tap("salt 1")
        assertThat(field.fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange]).isEqualTo(TextRange(6))
        phone.waitFor("Salt Tower")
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

    /** To the screen that connects a server, with nothing typed yet. */
    private fun toServer() {
        phone.startInLibrary()
        phone.tap("Add your own comics")
        phone.tap("Connect your own server")
    }

    private fun typed(into: String) = compose.onNodeWithContentDescription(into).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    @Test
    fun `whoever goes to the browser for the key finds the address again, and nothing that opens the server was written down`() {
        toServer()
        phone.type("http://192.168.1.20:25600", into = "Address")
        phone.type("top-secret", into = "API key")
        phone.type("Attic", into = "What to call it")
        phone.restart()
        assertThat(typed("Address")).isEqualTo("http://192.168.1.20:25600")
        assertThat(typed("What to call it")).isEqualTo("Attic")
        assertThat(typed("API key")).isEmpty()
        // Here the address can be all that somebody needs.
        phone.tap("OPDS")
        phone.type("https://attic.example/api/opds/top-secret", into = "Address")
        phone.restart()
        assertThat(typed("Address")).isEmpty()
        assertThat(mayKeep(ServerKind.KAVITA, "https://reader:top-secret@attic.example")).isFalse()
        assertThat(mayKeep(ServerKind.KOMGA, "https://attic.example/?key=top-secret")).isFalse()
        assertWithMessage("an OPDS address before its kind was chosen").that(mayKeep(ServerKind.KAVITA, "https://attic.example/api/opds/top-secret")).isFalse()
        assertThat(mayKeep(ServerKind.KOMGA, "https://attic.example/4f1c9a7e")).isFalse()
        assertThat(mayKeep(ServerKind.KOMGA, "https://attic.example/komga")).isTrue()
        assertThat(mayKeep(ServerKind.KOMGA, "192.168.1.20:25600")).isTrue()
    }

    @Test
    fun `an address without encryption says who can read the sign-in`() {
        toServer()
        assertThat(phone.sees("only this server gets them")).isTrue()
        phone.type("192.168.1.20:25600", into = "Address")
        phone.waitFor("others in the same network can read them")
        // At home that is usual, and nothing has to change.
        assertThat(phone.sees("Use https://")).isFalse()
        phone.type("http://attic.example:25600", into = "Address")
        compose.onNodeWithContentDescription("API key").requestFocus()
        phone.waitFor("Use https://")
        phone.shoot("server-open")
        phone.tap("Use https://")
        assertThat(typed("Address")).isEqualTo("https://attic.example:25600")
        phone.waitFor("only this server gets them")
        assertThat(phone.sees("isn’t encrypted")).isFalse()
    }

    private fun picture(width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    @Test
    fun `a whole strip as the cover doesn't fill the memory, and an ordinary one is as large as it is shown`() = runBlocking {
        val (strip, cover) = PageRef("https://attic.example/strip.png") to PageRef("https://attic.example/cover.png")
        val pictures = SourcePictures(temporary.newFolder("covers")) { if (it == strip) picture(400, 20_000) else picture(1400, 2100) }
        assertThat(pictures.get(strip)!!.height).isAtMost(8192)
        // 180 dp, on a phone with two dots for each of them.
        assertThat(pictures.get(cover)!!.run { width to height }).isEqualTo(360 to 540)
    }

    @Test
    fun `a picture that is needed at two places comes once`() = runBlocking {
        val asked = AtomicInteger()
        val gate = CompletableDeferred<Unit>()
        val pictures = SourcePictures(temporary.newFolder("covers")) {
            asked.incrementAndGet()
            gate.await()
            picture(400, 600)
        }
        val cover = PageRef("https://attic.example/cover.png")
        val both = List(2) { async(Dispatchers.Default) { pictures.get(cover) } } + async(Dispatchers.Default) { pictures.light(cover) }
        until { asked.get() == 1 }
        gate.complete(Unit)
        both.forEach { assertThat(it.await()).isNotNull() }
        assertThat(asked.get()).isEqualTo(1)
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
