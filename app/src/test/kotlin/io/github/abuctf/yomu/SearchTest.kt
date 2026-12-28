package io.github.abuctf.yomu

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.view.KeyEvent
import androidx.activity.BackEventCompat
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextRange
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.background.Notes
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.search.ServerLists
import io.github.abuctf.yomu.search.SourcePictures
import io.github.abuctf.yomu.search.mayKeep
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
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
import yomu.source.ChapterKey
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

        /** A comic that came with the app. */
        @Volatile var inside: String? = null

        override fun isInside(chapter: ChapterKey) = chapter.series == inside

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

    /** What a screen reader says about the search by itself. */
    private fun said() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion) and SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)).fetchSemanticsNodes()
        .joinToString { it.config[SemanticsProperties.ContentDescription].joinToString() }

    private fun hears(words: String) = try {
        until { said() == words }
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("It says “${said()}” and not “$words”.", e)
    }

    @Test
    fun `what comes of a search is read aloud, and not after every letter`() {
        for (title in listOf("Salt", "The Salt Road")) home.put(title, *chapters())
        slow.gate = CompletableDeferred()
        phone.start()
        phone.search()
        phone.type("salt")
        phone.waitFor("Salt Tower")
        assertThat(said()).isEmpty()
        hears("Asking Home server")
        compose.mainClock.advanceTimeBy(9_000)
        hears("Home server is slow to answer.")
        slow.gate!!.complete(Unit)
        hears("1 closer match")
        phone.tap("1 closer match")
        hears("3 comics found")
        phone.type("qqqq")
        assertThat(said()).isEmpty()
        hears("No match for “qqqq”. Try fewer words, or add comics you already have.")
        home.trouble = IOException("off")
        phone.type("zzzz")
        hears("Nothing so far. Home server didn’t answer.")
        phone.type("salt")
        hears("1 comic found. Home server didn’t answer.")
        phone.type("s")
        hears("Type at least two letters")
        phone.type("")
        assertThat(said()).isEmpty()
    }

    @Test
    fun `a comic of a server is one stop, read aloud and with a keyboard, and says that a tap opens it`() {
        for (title in listOf("The Salt Road", "The Salt Works")) home.put(title, *chapters())
        phone.connect(home)
        // Somebody who types and doesn't touch.
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        phone.start()
        phone.search()
        fun stops(title: String) = compose.onAllNodes(hasClickAction() and (hasText(title, substring = true) or hasContentDescription(title, substring = true))).fetchSemanticsNodes()
            .filter { SemanticsProperties.HideFromAccessibility !in it.config }.map { it.config[SemanticsActions.OnClick].label }
        phone.tap("Home server")
        phone.waitFor("The Salt Works")
        assertThat(stops("The Salt Road")).containsExactly("Open")
        compose.onNodeWithText("The Salt Road").requestFocus()
        phone.key(KeyEvent.KEYCODE_TAB)
        compose.onNodeWithText("The Salt Works").assertIsFocused()
        phone.back()
        phone.type("salt")
        phone.waitFor("The Salt Works")
        assertThat(stops("The Salt Works")).containsExactly("Open")
        // Here the card leads to a page, and only the button to the download.
        assertThat(stops("Salt Tower")).hasSize(2)
    }

    @Test
    fun `the last comic comes out from under a line at the lower edge`() {
        val titles = (10..24).map { "Comic $it" }
        for (title in titles) home.put(title, *chapters())
        phone.connect(home)
        phone.size(360, 500)
        phone.start()
        fun swipeUp() {
            // From above the line, which takes a finger for itself.
            compose.onRoot().performTouchInput { swipe(Offset(width / 2f, height * 0.6f), Offset(width / 2f, height * 0.1f), 200) }
            phone.settle()
        }
        fun check(place: String, some: List<String>) {
            repeat(10) { swipeUp() }
            phone.graph.isFull.tryEmit(Unit)
            phone.waitFor("Yomu couldn’t save that")
            swipeUp()
            phone.shoot("line-over-${place.replace(' ', '-')}")
            val lowest = some.filter { phone.sees(it) }.maxOf { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.bottom }
            assertWithMessage(place).that(lowest).isAtMost(compose.onNodeWithText("Yomu couldn’t save that", substring = true).fetchSemanticsNode().boundsInRoot.top)
            phone.settle(60)
        }
        phone.search()
        phone.scrollTo("Home server")
        phone.tap("Home server")
        phone.waitFor("Comic 10")
        check("the list of a server", titles)
        phone.back()
        phone.type("comic")
        phone.waitFor("Comic 10")
        check("the search", titles)
        phone.type("")
        // Here there was room for a line in small letters.
        phone.size(360, 500, text = 2f)
        phone.scrollTo("See all 4 comics")
        phone.tap("See all 4 comics")
        check("all comics", listOf("Orbit Club", "Paper Tigers", "Salt Tower", "Moss Kingdom"))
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

    /** So many that there is something to choose. */
    private fun many() = Array(8) { "${it + 1}. Night ${it + 1}" to samplePages("First wind").map { page -> page.named("$it") } }

    @Test
    fun `whoever wants to choose on Discover after all finds the sheet, and no reader over it`() = test {
        shelf.put("Orbit Club", *many())
        val gate = CompletableDeferred<Unit>().also { far.gate = it }
        phone.start()
        phone.tap("Read chapter 1")
        phone.waitFor("Getting the chapter")
        phone.film("discover-after-all", listOf(0, 100, 300, 500, 700)) { phone.press("Download Orbit Club") }
        phone.waitFor("Asking Open Shelf for the chapters")
        gate.complete(Unit)
        phone.waitFor("Get new chapters too")
        phone.settle(12)
        compose.onNodeWithText("Get new chapters too").assertIsDisplayed()
        assertThat(phone.graph.library.shelf.first()).isEmpty()
        phone.closeSheet()
        compose.onNodeWithText("Read chapter 1").assertIsDisplayed()
    }

    @Test
    fun `whoever swipes on to another comic gets no reader with the one before`() = test {
        for (title in listOf("Orbit Club", "Paper Tigers")) shelf.put(title, *many())
        val gate = CompletableDeferred<Unit>().also { far.gate = it }
        phone.start()
        phone.tap("Read chapter 1")
        phone.waitFor("Getting the chapter")
        compose.onRoot().performTouchInput { swipe(Offset(width * 0.9f, height * 0.3f), Offset(width * 0.2f, height * 0.3f), 150) }
        phone.waitFor("2 of 4")
        gate.complete(Unit)
        phone.settle(20)
        assertThat(phone.sees("2 of 4")).isTrue()
        assertThat(phone.graph.library.shelf.first()).isEmpty()
    }

    @Test
    fun `a swipe back that somebody takes back doesn't call off what they want to read`() {
        shelf.put("Orbit Club", *many())
        val gate = CompletableDeferred<Unit>().also { far.gate = it }
        phone.startInLibrary()
        phone.tap("Discover")
        phone.tap("Read chapter 1")
        phone.waitFor("Getting the chapter")
        fun at(far: Float) = BackEventCompat(20f + 300 * far, 800f, far, BackEventCompat.EDGE_LEFT)
        phone.ask { it.onBackPressedDispatcher.dispatchOnBackStarted(at(0f)) }
        phone.ask { it.onBackPressedDispatcher.dispatchOnBackProgressed(at(0.3f)) }
        phone.settle()
        phone.ask { it.onBackPressedDispatcher.dispatchOnBackCancelled() }
        phone.settle()
        assertThat(phone.sees("1 of 4")).isTrue()
        gate.complete(Unit)
        until { !phone.sees("1 of 4") }
    }

    @Test
    fun `what should come as soon as there is internet does so after a swipe too`() {
        for (title in listOf("Orbit Club", "Paper Tigers")) shelf.put(title, *many())
        val gate = CompletableDeferred<Unit>().also { far.gate = it }
        phone.hardware.net.value = Net(online = false, wifi = false)
        phone.start()
        phone.tap("Get it when I’m online")
        compose.onRoot().performTouchInput { swipe(Offset(width * 0.9f, height * 0.3f), Offset(width * 0.2f, height * 0.3f), 150) }
        phone.waitFor("2 of 4")
        gate.complete(Unit)
        phone.wasSaid("Waiting for internet with 1 chapter of Orbit Club")
    }

    @Test
    fun `whoever wants to read after all gets no sheet on top of that`() {
        shelf.put("Orbit Club", *many())
        far.gate = CompletableDeferred()
        phone.start()
        phone.waitFor("1 of 4")
        // The sheet comes only after a moment, and until then the button can still be reached.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Download Orbit Club").performClick()
        compose.mainClock.advanceTimeBy(150)
        compose.onNodeWithText("Read chapter 1").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.mainClock.autoAdvance = true
        phone.waitFor("Getting the chapter")
        assertThat(phone.sees("How many chapters?")).isFalse()
        far.gate!!.complete(Unit)
        until { !phone.sees("1 of 4") }
    }

    @Test
    fun `a sheet goes with the screen that it was opened on, and doesn't come up by itself later`() {
        shelf.put("Orbit Club", *many())
        phone.start()
        phone.waitFor("1 of 4")
        phone.press("Download Orbit Club")
        phone.waitFor("Get new chapters too")
        // A note leads somewhere else, whatever is open.
        phone.send(shadowOf(phone.graph.background.notes.open(1) { putExtra(Notes.TO, Notes.DOWNLOADS) }).savedIntent)
        until { !phone.sees("1 of 4") }
        phone.tap("Discover")
        phone.waitFor("1 of 4")
        phone.settle()
        assertThat(phone.sees("How many chapters?")).isFalse()
    }

    @Test
    fun `whoever opens a comic before its sheet has come gets its page, and no sheet over it`() {
        shelf.put("Orbit Club", *many())
        phone.start()
        phone.waitFor("1 of 4")
        far.gate = CompletableDeferred()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription("Download Orbit Club").performClick()
        compose.mainClock.advanceTimeBy(150)
        compose.onRoot().performTouchInput { down(Offset(width / 2f, height * 0.3f)); up() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.mainClock.autoAdvance = true
        phone.waitFor("Hana Seo")
        far.gate!!.complete(Unit)
        phone.waitFor("to download")
        phone.settle()
        assertThat(phone.sees("How many chapters?")).isFalse()
    }

    @Test
    fun `a sheet that is asked for while the screen before still leaves comes all the same`() {
        shelf.put("Orbit Club", *many())
        phone.start()
        phone.waitFor("1 of 4")
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(Offset(width / 2f, height * 0.3f)); up() }
        var frames = 0
        while (!phone.sees("Choose how many chapters to download") && frames++ < 60) compose.mainClock.advanceTimeByFrame()
        assertThat(phone.sees("1 of 4")).isTrue()
        compose.onNodeWithContentDescription("Choose how many chapters to download").performClick()
        compose.mainClock.advanceTimeBy(1_000)
        compose.mainClock.autoAdvance = true
        phone.waitFor("Get new chapters too")
        phone.settle()
        assertThat(phone.sees("1 of 4")).isFalse()
        compose.onNodeWithText("Get new chapters too").assertIsDisplayed()
    }

    @Test
    fun `without internet the button on Discover says what it can do, and does it`() {
        shelf.put("Orbit Club", *chapters())
        phone.hardware.net.value = Net(online = false, wifi = false)
        phone.start()
        phone.tap("Get it when I’m online")
        phone.wasSaid("Waiting for internet with 1 chapter of Orbit Club")
        phone.waitFor("1 of 4")
        // It is in line now, and its page says so.
        phone.tap("Waiting for internet")
        phone.waitFor("Hana Seo")
    }

    /** The library asks Android itself. */
    private fun goOffline() {
        shadowOf(ApplicationProvider.getApplicationContext<Context>().getSystemService(ConnectivityManager::class.java)).setDefaultNetworkActive(false)
        phone.hardware.net.value = Net(online = false, wifi = false)
    }

    /** The main button for Orbit Club, on each of the three screens that have one. */
    private fun onAllThree(look: (String) -> Unit) {
        phone.tap("Library")
        look("library")
        phone.tap("Orbit Club", first = true)
        phone.waitFor("Hana Seo")
        look("page")
        phone.back()
        phone.tap("Discover")
        look("discover")
    }

    private fun showsButton(words: String) {
        phone.waitFor(words)
        compose.onNodeWithText(words).assertIsDisplayed()
    }

    @Test
    fun `whoever gets a chapter for later hears of it when it is here, wherever they asked`() = test {
        shelf.put("Orbit Club", *chapters())
        phone.graph.downloads.run { begin(look(shelf.search("Orbit Club").items.single()), emptySet(), null) }
        goOffline()
        phone.start()
        val waitedFor = phone.graph.background.waitedFor
        onAllThree { screen ->
            phone.tap("Get it when I’m online")
            phone.waitFor("Waiting for internet with 1 chapter")
            assertWithMessage(screen).that(waitedFor.value).containsExactly(phone.chapters("Orbit Club").single().id)
            phone.tap("Undo")
            showsButton("Get it when I’m online")
            assertWithMessage("$screen, taken back").that(waitedFor.value).isEmpty()
        }
    }

    @Test
    fun `the pages that are here can be read without internet, and all three screens say so`() = test {
        shelf.put("Orbit Club", *chapters())
        shelf.letThrough("Orbit Club", 1, pages = 3)
        phone.graph.downloads.run { look(shelf.search("Orbit Club").items.single()).let { begin(it, setOf(it.list.chapters.single().key), null) } }
        phone.start()
        withTimeout(60_000) { phone.graph.downloads.status.first { all -> all.values.any { it.done == 3 } } }
        phone.tap("Discover")
        goOffline()
        onAllThree { screen ->
            showsButton("Read the 3 pages now")
            for ((name, width, text) in listOf(Triple("pages-here-$screen", 360, 1f), Triple("pages-here-$screen-200", 320, 2f))) {
                phone.size(width, if (width == 320) 640 else 800, text)
                phone.shoot(name)
            }
            phone.size(360, 800)
        }
        phone.tap("Library")
        phone.tap("Read the 3 pages now")
        until { !phone.sees("Read the 3 pages now") && !phone.sees("Discover") }
    }

    @Test
    fun `what came with the app needs no internet, and all three screens say so`() = test {
        shelf.put("Orbit Club", *chapters())
        far.inside = "Orbit Club"
        phone.graph.downloads.run { begin(look(shelf.search("Orbit Club").items.single()), emptySet(), null) }
        goOffline()
        phone.start()
        onAllThree { showsButton("Read chapter 1") }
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
        phone.search()
        phone.type("tower of")
        phone.waitFor("On their official sites")
        phone.waitFor("Tower of God")
        phone.tap("Tower of God")
        phone.tap("Read on WEBTOON")
        val opened = shadowOf(ApplicationProvider.getApplicationContext<TestApp>()).nextStartedActivity
        assertThat(opened.data.toString()).startsWith("https://www.webtoons.com/en/fantasy/tower-of-god")
        assertThat(opened.flags and Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER).isNotEqualTo(0)
        phone.back()
        phone.press("Clear")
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

    /** To the page of a server that has more than fits on the screen, and that somebody has seen before. This time it hasn't answered yet. */
    private fun toOldList(): CompletableDeferred<Unit> {
        for (i in 10..40) home.put("Comic $i", *chapters())
        phone.connect(home)
        phone.start()
        phone.search()
        phone.tap("Home server", first = true)
        phone.waitFor("Comic 10")
        phone.back()
        return CompletableDeferred<Unit>().also {
            slow.gate = it
            phone.tap("Home server", first = true)
            phone.waitFor("Comic 10")
        }
    }

    private fun CompletableDeferred<Unit>.fails() {
        completeExceptionally(IOException("off"))
        Thread.sleep(400)
    }

    @Test
    fun `an old list says that it is one where somebody sees it, and also while the server is asked once more`() {
        val first = toOldList()
        assertThat(phone.sees("This is its list from")).isFalse()
        phone.film("source-old", listOf(0, 50, 100, 150, 200, 300, 500)) { first.fails() }
        phone.waitFor("Home server didn’t answer. This is its list from")
        compose.onNodeWithText("Home server didn’t answer. This is its list from", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Comic 10").assertIsDisplayed()
        phone.size(320, 640, text = 1.5f)
        phone.shoot("source-old-large")
        phone.size(1280, 800)
        phone.shoot("source-old-1280")
        phone.size(360, 800)

        // The rows stay where they are, whatever comes of it.
        val second = CompletableDeferred<Unit>().also { slow.gate = it }
        val before = top("Comic 10")
        phone.film("source-old-again", listOf(0, 50, 200)) { phone.tap("Try again") }
        compose.onNodeWithText("Asking Home server. This is its list from", substring = true).assertIsDisplayed()
        assertThat(phone.sees("Try again")).isFalse()
        assertThat(top("Comic 10")).isEqualTo(before)
        repeat(3) { compose.mainClock.advanceTimeBy(10_000) }
        phone.waitFor("Home server is slow to answer. This is its list from")
        phone.shoot("source-old-slow")
        second.fails()
        phone.waitFor("Home server didn’t answer. This is its list from")
        compose.onNodeWithText("Home server didn’t answer. This is its list from", substring = true).assertIsDisplayed()
        assertThat(top("Comic 10")).isEqualTo(before)

        slow.gate = null
        phone.film("source-old-new", listOf(0, 50, 100, 200, 300)) {
            phone.tap("Try again")
            Thread.sleep(400)
        }
        until { !phone.sees("This is its list from") }
        compose.onNodeWithText("Comic 10").assertIsDisplayed()
    }

    @Test
    fun `whoever has scrolled down an old list keeps their place when the server doesn't answer`() {
        val gate = toOldList()
        compose.onRoot().performTouchInput { swipe(Offset(width / 2f, height * 0.8f), Offset(width / 2f, height * 0.3f), 200) }
        phone.settle()
        val seen = (10..40).map { "Comic $it" }.first { phone.sees(it) && top(it) > 300 }
        val before = top(seen)
        gate.fails()
        phone.settle()
        assertThat(top(seen)).isEqualTo(before)
        repeat(2) { compose.onRoot().performTouchInput { swipe(Offset(width / 2f, height * 0.3f), Offset(width / 2f, height * 0.9f), 200) } }
        phone.settle()
        compose.onNodeWithText("Home server didn’t answer. This is its list from", substring = true).assertIsDisplayed()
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
    fun `whoever goes to the browser to change a server finds what they typed, and not what it was before`() {
        TestKomga(samplePages("First wind")).use { komga ->
            toServer()
            phone.type(komga.address, into = "Address")
            phone.type(komga.key, into = "API key")
            phone.tap("Connect")
            phone.waitFor("The Night Porter")
            phone.press("More")
            phone.tap("Change the address or the sign-in")
            phone.waitFor("Sign in again")
            until { typed("Address") == komga.address }
            // Nobody has typed anything yet.
            phone.restart()
            until { typed("Address") == komga.address }
            phone.type("192.168.1.77:25600", into = "Address")
            phone.type("Attic", into = "What to call it")
            phone.tap("Password")
            phone.restart()
            phone.waitFor("Sign in again")
            phone.settle()
            assertThat(typed("Address")).isEqualTo("192.168.1.77:25600")
            assertThat(typed("What to call it")).isEqualTo("Attic")
            compose.onNodeWithContentDescription("Name or email").assertExists()
            phone.shoot("server-password")
            // This one could hold a key and isn't written down. The old one isn't what they want to reach.
            phone.type("http://192.168.1.77/opds/top-secret", into = "Address")
            phone.restart()
            phone.waitFor("Sign in again")
            phone.settle()
            assertThat(typed("Address")).isEmpty()
        }
    }

    @Test
    fun `whoever corrects the address while a server is looked for asks the new one`() {
        // Somebody is there, and says nothing.
        ServerSocket(0).use { silent ->
            TestKomga(samplePages("First wind")).use { komga ->
                toServer()
                phone.type("http://127.0.0.1:${silent.localPort}", into = "Address")
                phone.type("wrong-key", into = "API key")
                phone.tap("Connect")
                phone.waitFor("Stop")
                phone.shoot("server-asked")
                phone.film("server-corrected", listOf(0, 100, 300)) { phone.type(komga.address, into = "Address") }
                assertThat(phone.sees("Stop")).isFalse()
                assertThat(phone.sees("Nothing answers")).isFalse()
                phone.tap("Connect")
                phone.waitFor("Komga didn’t accept this key.")
                phone.type(komga.key, into = "API key")
                phone.tap("Connect")
                phone.waitFor("Connected to Home server")
            }
        }
    }

    @Test
    fun `the example of an address is read aloud for as long as nobody has typed one`() {
        toServer()
        fun example() = compose.onNodeWithContentDescription("Address").fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.StateDescription) { null }
        assertThat(example()).isEqualTo("For example 192.168.1.5:25600")
        phone.size(320, 640, text = 2f)
        phone.shoot("server-example-komga")
        phone.tap("OPDS")
        phone.shoot("server-example-opds")
        phone.tap("Kavita")
        assertThat(example()).isEqualTo("For example 192.168.1.5:5000")
        phone.type("1", into = "Address")
        assertThat(example()).isNull()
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
