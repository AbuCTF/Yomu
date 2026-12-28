package io.github.abuctf.yomu

import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.navigation3.runtime.NavKey
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.search.Answers
import io.github.abuctf.yomu.search.AtHome
import io.github.abuctf.yomu.search.Hit
import io.github.abuctf.yomu.search.ListHelp
import io.github.abuctf.yomu.search.PartnerLists
import io.github.abuctf.yomu.search.agoWords
import io.github.abuctf.yomu.search.filtersOf
import io.github.abuctf.yomu.search.lineOf
import io.github.abuctf.yomu.search.listStatus
import io.github.abuctf.yomu.search.staying
import io.github.abuctf.yomu.search.stoppedWords
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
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
import yomu.source.Problem
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.source.SourceException
import yomu.sources.catalog.Catalog
import yomu.sources.catalog.Entry
import yomu.sources.catalog.Kind
import yomu.sources.catalog.Length
import yomu.sources.catalog.Order
import yomu.sources.catalog.Stand
import yomu.sources.catalog.Wanted
import yomu.sources.catalog.fitting
import yomu.sources.search.Found
import yomu.sources.search.Place
import yomu.sources.search.SearchState

/** What the partners have, by hand and as pictures: choosing from it, finding it by its name, and what the page of a comic makes of it. */
@RunWith(AndroidJUnit4::class)
class PartnerListsTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val here = TestSource()
    private val first = TestSource("mgeko", "Mgeko")
    private val second = TestSource("asurascans", "Asura Scans")
    /** Nobody can ask this one for all that it has. */
    private val third = TestSource("thunderscans", "Thunderscans EN")
    private val mgeko = TestPartner(first)
    private val asura = TestPartner(second, size = 4)
    private lateinit var phone: Phone

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        phone = Phone(compose, temporary.newFolder("Comics"), here, mgeko, asura, third, free = TestShelf(here, TestShelf.Comic("Quiet Harbor", listOf("Drama"), 3), TestShelf.Comic("Paper Boats", listOf("Drama"), 3)))
        val pages = samplePages("The last letter")
        for (source in listOf(here, first, second)) for (title in listOf("Quiet Harbor", "Salt Tower", "Kite Season", "Moss Kingdom")) source.put(title, *Array(3) { "Chapter ${it + 1}" to pages.map { page -> page.named("$title $it") } })
        here.put("Paper Boats", *Array(3) { "Chapter ${it + 1}" to pages.map { page -> page.named("Paper Boats $it") } })
        third.put("Open Gate", "Chapter 1" to pages.map { page -> page.named("Open Gate") })
        // The words of the site itself, and one of them says nothing about a story.
        first.about["Salt Tower"] = { copy(authors = emptyList(), genres = listOf("fantasy", "Martial Arts", "Webtoon"), status = "Ongoing") }
        mgeko.list("Salt Tower", "Fantasy", "Action", chapters = 120, days = 300, rating = 9.4f)
        mgeko.list("Kite Season", "Fantasy", "Action", chapters = 45, days = 301, rating = 8.8f)
        mgeko.list("Moss Kingdom", "Fantasy", "Action", chapters = 210, days = 302, rating = 9.8f, stand = Stand.FINISHED)
        for (title in listOf("Glass Harbor", "Lantern Street", "Midnight Ramen", "Orbit Club", "Paper Tigers", "Winter Line")) mgeko.list(title, "Romance", "Drama", chapters = 20, days = 310, kind = Kind.MANHUA)
        repeat(6) { mgeko.list("Sword Number ${it + 1}", "Action", "Fantasy", chapters = 40 + it, days = 320) }
        mgeko.list("Red Evening", "Gore", "Action", days = 330, mature = true)
        asura.list("Salt Tower", "Fantasy", "Action", chapters = 130, days = 2, rating = 9.0f)
        for (i in 1..5) asura.list("Blue Gate $i", "Fantasy", "Romance", chapters = 8, days = 2L + i, kind = Kind.MANGA)
        phone.size(360, 800)
    }

    @After
    fun tearDown() {
        phone.close()
        listOf(here, first, second, third).forEach { it.close() }
    }

    /** Of Mgeko 15 for everybody and one that isn't, and of Asura Scans 6. One title is in both. */
    private val all = 20

    private fun open(row: String = "Filter and sort") {
        phone.start()
        phone.tap("Discover")
        phone.scrollTo(row)
        phone.tap(row)
    }

    /** The sheet lies over the page, and is asked after it. */
    private fun choose(words: String) {
        compose.waitUntil(60_000) { compose.onAllNodesWithText(words).fetchSemanticsNodes().isNotEmpty() }
        val node = compose.onAllNodesWithText(words).onLast()
        // The buttons at the bottom of it are always in sight, and in no list.
        try { node.performScrollTo() } catch (_: AssertionError) {}
        node.performClick()
        phone.settle()
    }

    @Test
    fun `all partners stand together, and can be looked through by genre, by partner and in another order`() {
        open()
        phone.waitFor("$all comics, newest chapter first")
        phone.shootAll("catalog")
        // The one with a new chapter two days ago is the one that has the most of it.
        assertThat(phone.sees("Salt Tower")).isTrue()
        assertThat(phone.sees("2 days ago")).isTrue()
        phone.tap("Filter")
        phone.waitFor("Filter and sort")
        choose("Romance")
        phone.waitFor("Show 11 comics")
        phone.shootAll("catalog-filter")
        choose("Romance")
        phone.waitFor("Show 9 comics")
        choose("Best rated")
        phone.closeSheet()
        phone.waitFor("9 comics, best rated first")
        phone.waitFor("9.8 of 10")
        phone.waitFor("No Romance")
        phone.shoot("catalog-filtered")
        phone.tap("Mgeko")
        phone.waitFor("9 comics, best rated first")
        // What stands there as a filter goes with a tap.
        phone.tap("No Romance")
        phone.waitFor("15 comics, best rated first")
        assertThat(phone.sees("No Romance")).isFalse()
        // The order is kept, and what was looked for isn't.
        assertThat(phone.graph.settings.prefs.value.listOrder).isEqualTo(Order.BEST)
    }

    @Test
    fun `a partner whose list isn’t kept here opens as its own site shows it`() {
        phone.start()
        phone.tap("Discover")
        phone.scrollTo("Filter and sort")
        assertThat(phone.sees("Asura Scans and Mgeko in one list")).isTrue()
        phone.scrollTo("Thunderscans EN")
        phone.shoot("discover-partners")
        phone.tap("Thunderscans EN")
        phone.waitFor("Open Gate")
    }

    @Test
    fun `without internet the lists are still there, and the app that starts anew has them too`() {
        open("Mgeko")
        phone.waitFor("15 comics, newest chapter first")
        assertThat(mgeko.asked.toList()).isEqualTo(listOf(1, 2))
        phone.hardware.net.value = Net(online = false)
        phone.waitFor("No internet. This is from your phone")
        assertThat(phone.sees("Salt Tower")).isTrue()
        phone.shoot("catalog-offline")
        val anew = phone.anew().lists
        anew.begin()
        val state = runBlocking { withTimeout(30_000) { anew.state.first { it != null } } }!!
        assertThat(state.entries).hasSize(22)
        assertThat(state[SeriesKey("asurascans", "Salt Tower")]?.chapters).isEqualTo(130)
        // Nobody was asked again for what is there.
        assertThat(mgeko.asked.toList()).isEqualTo(listOf(1, 2))
    }

    @Test
    fun `nothing is there yet without internet, and it says so`() {
        phone.hardware.net.value = Net(online = false)
        open()
        phone.waitFor("Nothing here yet")
        assertThat(mgeko.asked).isEmpty()
        phone.shoot("catalog-nothing")
        phone.hardware.net.value = Net(online = true)
        phone.waitFor("$all comics, newest chapter first")
    }

    @Test
    fun `a site that says nothing leaves the others as they are, and can be asked again`() {
        mgeko.silence = IOException("gone")
        open()
        phone.waitFor("Mgeko didn’t answer, so a part of its list is still missing.")
        phone.waitFor("6 comics, newest chapter first")
        phone.shoot("catalog-silent")
        mgeko.silence = null
        phone.tapIfSeen("Try again")
        phone.waitFor("$all comics, newest chapter first")
    }

    @Test
    fun `what is in the library can be left out, and what isn’t for children has to be asked for`() {
        runBlocking {
            val downloads = phone.graph.downloads
            downloads.start()
            downloads.begin(downloads.look(SeriesCard(SeriesKey("mgeko", "Kite Season"), "Kite Season")), emptySet(), null)
        }
        open()
        phone.waitFor("$all comics, newest chapter first")
        phone.scrollTo("In your library")
        assertThat(phone.sees("Red Evening")).isFalse()
        // The button beside the search is there for whoever is far down.
        phone.press("Filter")
        choose("Hide what’s in my library")
        phone.waitFor("Show ${all - 1} comics")
        choose("Show comics for adults")
        phone.waitFor("Show $all comics")
        choose("Clear all")
        phone.waitFor("Show $all comics")
        assertThat(phone.graph.settings.prefs.value.run { hidesOwn || showsMature }).isFalse()
        choose("Finished")
        phone.waitFor("Show 1 comic")
        choose("Under 30")
        phone.waitFor("Nothing fits")
        phone.closeSheet()
        phone.shoot("catalog-none")
        phone.tap("Clear all filters")
        phone.waitFor("$all comics, newest chapter first")
        phone.back()
        // As many as somebody finds there, so without the one for adults.
        phone.scrollTo("Asura Scans")
        phone.waitFor("15 comics")
    }

    @Test
    fun `the page of a comic leads to its genres and to others like it, and says when its last chapter came`() {
        open("Mgeko")
        phone.waitFor("15 comics, newest chapter first")
        phone.tap("Salt Tower")
        phone.waitFor("More like this")
        // One name for a genre, as everywhere else, and also those that only the list knows.
        for (genre in listOf("Fantasy", "Action")) assertWithMessage(genre).that(phone.sees(genre)).isTrue()
        assertThat(phone.sees("Webtoon")).isFalse()
        phone.waitFor("Nothing new for 9 months, so it may have stopped")
        phone.shootAll("comic-around")
        phone.tap("More like this", first = true)
        phone.waitFor("By their genres, from the lists of our partners.")
        phone.shoot("comic-similar")
        // Those with the same genres, and none of love and drama.
        assertThat(phone.sees("Winter Line")).isFalse()
        choose("Kite Season")
        phone.waitFor("Nothing new for 9 months, so it may have stopped")
        assertThat(phone.sees("By their genres, from the lists of our partners.")).isFalse()
        phone.back()
        phone.waitFor("Nothing new for 9 months, so it may have stopped")
        phone.tap("Fantasy")
        // Nine of Mgeko and six of Asura Scans, and the one that both have.
        phone.waitFor("14 comics, newest chapter first")
        assertThat(phone.sees("Filter, 1 on")).isTrue()
    }

    @Test
    fun `a title is found in the lists without internet, even if it isn’t written right`() {
        open()
        phone.waitFor("$all comics, newest chapter first")
        phone.hardware.net.value = Net(online = false)
        phone.press("Search")
        phone.type("lantrn stret")
        phone.waitFor("Lantern Street")
        phone.waitFor("On Mgeko")
        phone.type("salt tower")
        phone.waitFor("On Asura Scans and Mgeko")
        phone.shoot("search-lists")
        // Nobody has asked for those that are for adults, and the search says why it shows nothing.
        phone.type("red evening")
        phone.waitFor("Nothing so far")
        phone.waitFor("1 comic for adults isn’t shown.")
        phone.shoot("search-adults")
        phone.tap("Show comics for adults")
        phone.waitFor("Red Evening")
        assertThat(phone.graph.settings.prefs.value.showsMature).isTrue()
    }

    @Test
    fun `what turns out to be for adults while somebody looks at it goes, and the search says so below everything`() {
        val gate = CompletableDeferred<Unit>()
        mgeko.list("Salt Bath", "Romance", days = 340)
        mgeko.finds = { gate.await(); listOf(SeriesCard(SeriesKey("mgeko", "Salt Bath"), "Salt Bath", genres = listOf("Smut"))) }
        open()
        phone.waitFor("${all + 1} comics, newest chapter first")
        phone.press("Search")
        phone.type("salt")
        phone.waitFor("Salt Bath")
        // From here on nothing moves by itself.
        compose.onRoot().performTouchInput { down(center); cancel() }
        phone.settle()
        gate.complete(Unit)
        phone.waitFor("1 comic for adults isn’t shown.")
        assertThat(phone.sees("Salt Bath")).isFalse()
        fun top(words: String) = compose.onAllNodesWithText(words).onFirst().fetchSemanticsNode().positionInRoot.y
        assertThat(top("1 comic for adults isn’t shown.")).isGreaterThan(top("Salt Tower"))
        phone.tap("Show comics for adults")
        phone.waitFor("Salt Bath")
    }

    @Test
    fun `whoever comes back from a comic finds the list where it was, and a genre that is tapped again begins anew`() {
        phone.graph.settings.change { it.copy(listOrder = Order.NAME) }
        open()
        phone.waitFor("$all comics, from A to Z")
        assertThat(phone.sees("Blue Gate 1")).isTrue()
        phone.scrollTo("Salt Tower")
        assertThat(phone.sees("Blue Gate 1")).isFalse()
        phone.tap("Salt Tower")
        phone.waitFor("More like this")
        phone.back()
        phone.waitFor("Salt Tower")
        assertThat(compose.onNodeWithText("Salt Tower").isDisplayed()).isTrue()
        assertThat(phone.sees("Blue Gate 1")).isFalse()
        phone.tap("Salt Tower")
        phone.waitFor("More like this")
        phone.tap("Fantasy")
        phone.waitFor("14 comics, from A to Z")
        phone.tap("Mgeko")
        phone.waitFor("9 comics, from A to Z")
        phone.tap("Kite Season")
        phone.waitFor("Nothing new for 9 months, so it may have stopped")
        // Here somebody wants all of that genre, and not what they chose there before.
        phone.tap("Fantasy")
        phone.waitFor("14 comics, from A to Z")
        // Back through the two comics, and not through the same list once more.
        repeat(3) { phone.back() }
        phone.waitFor("Salt Tower")
        assertThat(phone.sees("Blue Gate 1")).isFalse()
        assertThat(phone.sees("Filter, 1 on")).isFalse()
    }

    @Test
    fun `below a finger nothing moves, and what has come meanwhile is there after it`() {
        mgeko.list("Zero Hour", "Action", days = 0)
        mgeko.silence = IOException("gone")
        open()
        phone.waitFor("6 comics, newest chapter first")
        fun place() = compose.onNodeWithText("Salt Tower").fetchSemanticsNode().positionInRoot
        val before = place()
        compose.onNodeWithText("Salt Tower").performTouchInput { down(center) }
        mgeko.silence = null
        phone.graph.lists.again()
        phone.waitFor("${all + 1} comics, newest chapter first")
        phone.settle()
        assertThat(phone.sees("Zero Hour")).isFalse()
        // Also not by the height of the line that said that Mgeko was silent.
        assertThat(place()).isEqualTo(before)
        compose.onNodeWithText("Salt Tower").performTouchInput { cancel() }
        phone.waitFor("Zero Hour")
        assertThat(phone.sees("didn’t answer")).isFalse()
    }

    @Test
    fun `what belongs further up waits for whoever is far down, and a button leads there`() {
        repeat(12) { asura.list("Blue Door ${it + 1}", "Drama", days = 50) }
        mgeko.list.clear()
        mgeko.list("Zero Hour", "Action", days = 0)
        mgeko.list("Old Road", "Action", days = 300)
        mgeko.silence = IOException("gone")
        open()
        phone.waitFor("18 comics, newest chapter first")
        phone.scrollTo("Blue Door 12")
        mgeko.silence = null
        phone.graph.lists.again()
        phone.waitFor("1 more comic")
        assertThat(phone.sees("Zero Hour")).isFalse()
        assertThat(phone.sees("Blue Door 12")).isTrue()
        phone.shoot("catalog-waiting")
        phone.tap("1 more comic")
        phone.waitFor("Zero Hour")
        assertThat(phone.sees("1 more comic")).isFalse()
    }

    @Test
    fun `whoever turns the phone still sees the same comics`() {
        for (i in 10..49) mgeko.list("Zone $i", "Drama", days = 340)
        phone.graph.settings.change { it.copy(listOrder = Order.NAME) }
        open()
        phone.waitFor("${all + 40} comics, from A to Z")
        phone.scrollTo("Zone 20")
        // As for the screen: one counts while more than half of it is in sight.
        fun inSight() = (10..49).filter { i -> compose.onAllNodesWithText("Zone $i").fetchSemanticsNodes().any { it.boundsInRoot.height > it.size.height / 2f } }
        val before = inSight()
        assertThat(before).contains(20)
        phone.size(800, 360)
        phone.settle()
        assertThat(inSight()).contains(before.first())
        // And it doesn't creep away when that happens more than once.
        repeat(2) {
            phone.size(360, 800)
            phone.settle()
            assertThat(inSight().first()).isEqualTo(before.first())
            phone.size(800, 360)
            phone.settle()
        }
        assertThat(inSight()).contains(before.first())
    }

    @Test
    fun `a comic that is here from one partner opens as it is here, also if another one has more of it`() {
        runBlocking {
            val downloads = phone.graph.downloads
            downloads.start()
            downloads.begin(downloads.look(SeriesCard(SeriesKey("mgeko", "Salt Tower"), "Salt Tower")), emptySet(), null)
        }
        open()
        phone.waitFor("$all comics, newest chapter first")
        phone.waitFor("In your library")
        phone.tap("Salt Tower")
        phone.waitFor("More like this")
        assertThat(second.described).isEmpty()
    }

    @Test
    fun `whoever goes on to other comics while a chapter is still asked for gets no reader for it later`() {
        open()
        phone.waitFor("$all comics, newest chapter first")
        phone.press("Search")
        phone.type("paper boat")
        here.answer = CompletableDeferred()
        phone.tap("Paper Boats")
        phone.tap("Read chapter 1")
        phone.waitFor("Getting chapter 1")
        phone.tap("Drama")
        phone.waitFor("6 comics, newest chapter first")
        here.answer!!.complete(Unit)
        phone.settle()
        phone.back()
        phone.waitFor("Read chapter 1")
        phone.settle()
        assertThat(phone.sees("Read chapter 1")).isTrue()
        assertThat(runBlocking { phone.graph.library.shelf.first() }).isEmpty()
    }

    @Test
    fun `without internet a comic that two partners have opens its page, because nobody could say which chapters they have`() {
        phone.close()
        phone = Phone(compose, temporary.newFolder("Others"), here, mgeko, asura, free = TestShelf(first, TestShelf.Comic("Salt Tower", listOf("Action"), 3)))
        phone.size(360, 800)
        open()
        phone.waitFor("$all comics, newest chapter first")
        phone.hardware.net.value = Net(online = false)
        phone.press("Search")
        phone.type("salt towr")
        phone.tap("Salt Tower")
        phone.waitFor("A courier carries one letter")
    }

    // What a site says about one comic

    private fun lists(what: (Catalog.State) -> Boolean): Catalog.State = runBlocking { withTimeout(30_000) { phone.graph.lists.state.first { it != null && what(it) }!! } }

    @Test
    fun `a comic whose own page says that it has no place here gets no further, whatever leads to it`() {
        val key = SeriesKey("asurascans", "Kite Season")
        second.about["Kite Season"] = { copy(genres = listOf("Action", "Shota")) }
        val why = runCatching { runBlocking { phone.graph.downloads.look(SeriesCard(key, "Kite Season")) } }.exceptionOrNull()
        assertThat((why as SourceException).problem).isEqualTo(Problem.NOT_ALLOWED)
        // The lists know it from then on, and so does the search.
        phone.graph.lists.open()
        lists { it.isBarred(key) }
        assertThat(phone.graph.lists.state.value!!.isBarred(SeriesKey("mgeko", "Kite Season"))).isFalse()
    }

    @Test
    fun `the date of a new chapter comes with it, also for a comic in the library`() {
        open("Mgeko")
        phone.waitFor("15 comics, newest chapter first")
        val key = SeriesKey("mgeko", "Kite Season")
        val before = phone.graph.lists.state.value!![key]!!.newest!!
        runBlocking { phone.graph.downloads.run { begin(look(SeriesCard(key, "Kite Season")), emptySet(), null) } }
        val pages = samplePages("The last letter")
        first.put("Kite Season", *Array(4) { "Chapter ${it + 1}" to pages.map { page -> page.named("Kite Season $it") } })
        first.published["kite-season-chapter-4"] = Instant.now()
        runBlocking { phone.graph.downloads.lookForNew(phone.series("Kite Season").id, rightNow = true) }
        lists { it[key]!!.newest!! > before }
        phone.tap("Kite Season")
        phone.waitFor("Today")
        assertThat(phone.sees("Nothing new for")).isFalse()
    }

    @Test
    fun `every way back has an end, whatever leads to what`() {
        fun after(vararg to: NavKey) = mutableListOf<NavKey>(ToDiscover).apply { for (one in to) lead(one) }.drop(1)
        val (a, b) = ToComic("mgeko", "a") to ToComic("mgeko", "b")
        assertThat(after(a, b, a)).isEqualTo(listOf(b, a))
        // The one that somebody comes to again begins at its top.
        assertThat(after(a, b, a.copy(visit = 3))).isEqualTo(listOf(b, a.copy(visit = 3)))
        assertThat(after(a, ToCatalog(genre = "Action", visit = 1), b, ToCatalog(genre = "Action", visit = 2))).isEqualTo(listOf(a, b, ToCatalog(genre = "Action", visit = 2)))
        assertThat(after(ToCatalog(genre = "Action", visit = 1), a, ToCatalog(genre = "Drama", visit = 2))).hasSize(3)
        // The search twice, one after the other, would look as if "back" did nothing.
        assertThat(after(ToSearch, ToCatalog(visit = 1), ToSearch, ToCatalog(visit = 2))).isEqualTo(listOf(ToSearch, ToCatalog(visit = 2)))
    }

    // Who is asked, and when

    private class Lines(val partner: TestPartner, folder: java.io.File, pauses: PartnerLists.Pauses, net: Net = Net(online = true)) : AutoCloseable {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val net = MutableStateFlow(net)
        val isSeen = MutableStateFlow(true)
        val isReading = MutableStateFlow(false)
        val lists = PartnerLists({ Catalog(folder, listOf(partner)) }, scope, isSeen, isReading, { this.net }, pauses)

        fun waitFor(what: () -> Boolean) = runBlocking { withTimeout(30_000) { while (!what()) delay(5) } }
        override fun close() = scope.cancel()
    }

    private val quick = PartnerLists.Pauses(usual = 5, watched = 5, idle = 50, failed = 60_000, refused = 60_000, longest = 60_000)
    private fun long(count: Int) = TestPartner(first, size = 1).apply { repeat(count) { list("Comic $it", "Action") } }

    @Test
    fun `nobody is asked while somebody reads, or once Yomu is closed`() {
        Lines(long(400), temporary.newFolder(), quick).use { now ->
            now.isReading.value = true
            now.lists.begin()
            Thread.sleep(200)
            assertThat(now.partner.asked).isEmpty()
            now.isReading.value = false
            now.waitFor { now.partner.asked.size > 3 }
            now.isSeen.value = false
            Thread.sleep(100)
            val then = now.partner.asked.size
            Thread.sleep(200)
            assertThat(now.partner.asked.size).isEqualTo(then)
            assertThat(then).isLessThan(400)
        }
    }

    @Test
    fun `what is on the phone is read without asking anybody`() {
        val folder = temporary.newFolder()
        Lines(long(3), folder, quick).use { now ->
            now.lists.open()
            now.waitFor { now.lists.state.value != null }
            Thread.sleep(100)
            assertThat(now.partner.asked).isEmpty()
            now.lists.begin()
            now.waitFor { now.lists.state.value!!.sites.single().isWhole }
        }
        Lines(long(3), folder, quick).use { now ->
            now.lists.open()
            now.waitFor { now.lists.state.value != null }
            assertThat(now.lists.state.value!!.entries).hasSize(3)
            assertThat(now.partner.asked).isEmpty()
        }
    }

    @Test
    fun `one page comes at a time, with a pause after it`() {
        Lines(long(400), temporary.newFolder(), quick.copy(usual = 300, watched = 300)).use { now ->
            now.lists.watch()
            Thread.sleep(1_000)
            assertThat(now.partner.asked.size).isIn(1..4)
        }
    }

    @Test
    fun `on mobile data only the newest come, until somebody wants all of them`() {
        Lines(long(30), temporary.newFolder(), quick, Net(online = true, metered = true, wifi = false)).use { now ->
            now.lists.begin()
            now.waitFor { now.partner.asked.size == 20 }
            Thread.sleep(200)
            assertThat(now.partner.asked.size).isEqualTo(20)
            now.lists.getAll()
            now.waitFor { now.lists.state.value?.entries?.size == 30 }
            assertThat(now.lists.state.value!!.sites.single().isWhole).isTrue()
        }
    }

    @Test
    fun `a site that is busy is left alone for as long as it says`() {
        Lines(long(3), temporary.newFolder(), quick.copy(refused = 10, longest = 20)).use { now ->
            now.partner.silence = SourceException(Problem.BUSY, "Too many questions", retryAfterMs = 60_000)
            now.lists.begin()
            now.waitFor { now.lists.trouble.value.isNotEmpty() }
            now.lists.again()
            now.net.value = Net(online = true, metered = true)
            Thread.sleep(200)
            assertThat(now.partner.asked.toList()).isEqualTo(listOf(1))
        }
        // One that couldn't be reached is asked again as soon as there is another connection.
        Lines(long(3), temporary.newFolder(), quick).use { now ->
            now.partner.silence = IOException("no way there")
            now.lists.begin()
            now.waitFor { now.lists.trouble.value.isNotEmpty() }
            now.partner.silence = null
            now.net.value = Net(online = true, tunnel = true)
            now.waitFor { now.lists.state.value?.entries?.size == 3 }
            assertThat(now.lists.trouble.value).isEmpty()
        }
    }

    // Words

    private val noon = Instant.parse("2026-12-27T12:00:00Z")
    private fun ago(days: Long) = noon - Duration.ofDays(days)

    @Test
    fun `a date says how long ago that is, and whether a comic may have stopped`() {
        fun words(days: Long) = agoWords(ago(days), noon, ZoneOffset.UTC)
        assertThat(listOf(0L, 1, 2, 13, 14, 69, 70, 400).map(::words)).isEqualTo(listOf("Today", "Yesterday", "2 days ago", "13 days ago", "2 weeks ago", "9 weeks ago", "October 2026", "November 2025"))
        // A site can be some hours ahead.
        assertThat(agoWords(noon + Duration.ofHours(20), noon, ZoneOffset.UTC)).isEqualTo("Today")
        fun stopped(days: Long, stand: Stand? = null, finished: Boolean? = null) = stoppedWords(ago(days), stand, finished, noon, ZoneOffset.UTC)
        assertThat(stopped(100)).isNull()
        assertThat(stopped(200)).isEqualTo("Nothing new for 6 months, so it may have stopped")
        assertThat(stopped(800, Stand.GOES_ON, false)).isEqualTo("Nothing new for 2 years, so it may have stopped")
        assertThat(stopped(800, Stand.FINISHED)).isNull()
        assertThat(stopped(800, Stand.PAUSED)).isNull()
        assertThat(stopped(800, finished = true)).isNull()
        assertThat(stoppedWords(null, null, null)).isNull()
    }

    @Test
    fun `what somebody is looking at stays, unless it has left the lists or turns out to be for adults`() {
        fun entry(source: String, title: String, mature: Boolean = false, chapters: Int = 5) = Entry(SeriesKey(source, title), title, chapters = chapters, mature = mature)
        val (tower, road, night) = listOf("Salt Tower", "Salt Road", "Salt Night").map { entry("mgeko", it) }
        fun List<Entry>.now(wanted: Wanted = Wanted()) = fitting(wanted) to Catalog.State(this, emptyList(), emptySet())
        val shown = listOf(tower, road, night).now().first
        fun after(showsMature: Boolean = false, vararg some: Entry) = some.toList().now(Wanted(showsMature = showsMature)).let { (fit, lists) -> staying(shown, fit, lists, showsMature).map { it.entry.key.source to it.entry.title } }
        assertThat(after(false, tower, road, night)).isEqualTo(shown.map { "mgeko" to it.entry.title })
        assertThat(after(false, tower, night.copy(mature = true))).containsExactly("mgeko" to "Salt Tower")
        assertThat(after(true, tower, night.copy(mature = true))).containsExactly("mgeko" to "Salt Tower", "mgeko" to "Salt Night")
        // Somebody else has it too, and more of it. It is the same card, and not a second one.
        assertThat(after(false, tower, road, night, entry("asurascans", "Salt Road", chapters = 50))).containsExactly("mgeko" to "Salt Tower", "asurascans" to "Salt Road", "mgeko" to "Salt Night")
    }

    @Test
    fun `below a name stands what the order goes by`() {
        val entry = Entry(SeriesKey("mgeko", "a"), "A", chapters = 1, newest = ago(3), rating = 8.75f)
        assertThat(Order.entries.map { lineOf(entry, it, noon) }).isEqualTo(listOf("3 days ago", "8.8 of 10", "1 chapter", "1 chapter"))
        val bare = Entry(SeriesKey("mgeko", "a"), "A")
        assertThat(Order.entries.map { lineOf(bare, it, noon) }).isEqualTo(listOf("", "No rating", "", ""))
        assertThat(lineOf(bare.copy(chapters = 12), Order.NEWEST, noon)).isEqualTo("12 chapters")
    }

    @Test
    fun `every filter that is on has its words, and goes alone`() {
        val wanted = Wanted(setOf("mgeko"), setOf("Action"), setOf("Romance"), setOf(Kind.MANHWA), finished = true, length = Length.LONG, hidesOwn = true, showsMature = true, order = Order.NAME)
        val on = filtersOf(wanted)
        assertThat(on.map { it.first }).isEqualTo(listOf("Action", "No Romance", "Manhwa", "Finished", "100 or more chapters", "Not in my library", "For adults too"))
        for ((words, without) in on) {
            assertWithMessage(words).that(without.count).isEqualTo(wanted.count - 1)
            assertWithMessage(words).that(without.partners to without.order).isEqualTo(wanted.partners to wanted.order)
        }
        assertThat(filtersOf(Wanted())).isEmpty()
    }

    @Test
    fun `how much of the lists is here is said only as long as it matters`() {
        fun site(name: String, part: Float, count: Int = (part * 100).toInt(), genres: Float = 1f) = Catalog.Site(name.lowercase(), name, count, part, part == 1f, genres, if (count > 0) noon else null)
        fun says(vararg sites: Catalog.Site, trouble: Set<String> = emptySet(), offline: Boolean = false, sparing: Boolean = false, genres: Boolean = false) = listStatus(sites.toList(), trouble, offline, sparing, genres, noon.toEpochMilli())
        assertThat(says(site("A", 1f), site("B", 1f))).isNull()
        assertThat(says(site("A", 1f), site("B", .4f))!!.words).isEqualTo("Getting the list of B, 40% so far. You can look around meanwhile.")
        assertThat(says(site("A", 0f), site("B", 0f))!!.words).isEqualTo("Getting the lists of A and B, 1% so far.")
        assertThat(says(site("A", .2f), site("B", .4f), trouble = setOf("b"))!!.run { words to help }).isEqualTo("B didn’t answer, so a part of its list is still missing." to ListHelp.AGAIN)
        assertThat(says(site("A", .2f), sparing = true)!!.run { words to help }).isEqualTo("To save mobile data, only the newest comics of A are here." to ListHelp.ALL)
        assertThat(says(site("A", 1f), site("B", .4f), offline = true)!!.words).isEqualTo("Only a part of the list of B is here. The rest comes as soon as you’re online.")
        assertThat(says(site("A", 0f), offline = true)).isNull()
        assertThat(says(site("A", 1f), offline = true)!!.words).startsWith("No internet. This is from your phone, as it was at ")
        assertThat(says(site("A", 1f, genres = .5f))).isNull()
        assertThat(says(site("A", 1f, genres = .5f), genres = true)!!.words).isEqualTo("The genres of A are still coming, 50% so far. Until then some comics can be missing here.")
        assertThat(says(site("A", 1f, genres = .5f), genres = true, sparing = true)!!.run { words to help }).isEqualTo("To save mobile data, not all genres of A are here, and some comics can be missing." to ListHelp.ALL)
        assertThat(says(site("A", 1f, genres = .5f), genres = true, trouble = setOf("a"))!!.run { words to help }).isEqualTo("A didn’t answer, so some of its genres are still missing, and some comics can be missing here." to ListHelp.AGAIN)
        assertThat(says(site("A", 1f, genres = .5f), trouble = setOf("a"), sparing = true)).isNull()
    }

    @Test
    fun `what the lists know and what a site answers is one card, and what has no place here is none`() {
        fun entry(source: String, title: String, chapters: Int) = Entry(SeriesKey(source, title), title, chapters = chapters)
        val site = { id: String, name: String -> Catalog.Site(id, name, 2, 1f, true, 1f, noon) }
        val lists = Catalog.State(listOf(entry("mgeko", "Salt Tower", 10), entry("asurascans", "Salt Tower", 12), entry("mgeko", "Salt Road", 5)), listOf(site("mgeko", "Mgeko"), site("asurascans", "Asura Scans")), setOf(SeriesKey("mgeko", "Salt Lake")))
        val home = AtHome(emptyList(), emptyList(), emptyList(), emptyList(), lists)
        val before = home.answers("salt", null).hits
        assertThat(before.map { (it as Hit.Served).found.title }).containsExactly("Salt Tower", "Salt Road").inOrder()
        assertThat((before.first { (it as Hit.Served).found.title == "Salt Tower" } as Hit.Served).found.places.map { it.sourceName }).containsExactly("Asura Scans", "Mgeko")
        fun said(title: String, vararg genres: String) = Found(title, title, emptyList(), listOf(Place("Mgeko", SeriesCard(SeriesKey("mgeko", title), title, genres = genres.toList()))))
        val after = home.answers("salt", SearchState("salt", listOf(said("Salt Mine"), said("Salt Road"), said("Salt Lake"), said("Salt Doll", "Action", "Loli")), emptyList(), emptyList(), emptyList(), null, true)).hits
        // Nothing moves on the screen for it. What only the site knows comes after what was there.
        assertThat(after.map { (it as Hit.Served).found.title }).containsExactly("Salt Tower", "Salt Road", "Salt Mine").inOrder()
        assertThat(after.map { it.id }.take(2)).isEqualTo(before.map { it.id })
        // The answer of the site doesn't say how many chapters there are. The list does, and that stays.
        assertThat((after[1] as Hit.Served).found.places.single().card.chapterCount).isEqualTo(5)
    }

    @Test
    fun `a comic on somebody’s own server and at a partner is one card, whoever answers first`() {
        fun entry(source: String, title: String) = Entry(SeriesKey(source, title), title, chapters = 12)
        val lists = Catalog.State(listOf(entry("mgeko", "Salt Tower"), entry("mgeko", "Salt Road")), emptyList(), emptySet())
        fun home(title: String, vararg other: String) = Found("home", title, other.toList(), listOf(Place("Home", SeriesCard(SeriesKey("home", "77"), title, other.toList(), chapterCount = 3))))
        fun said(vararg some: Found) = SearchState("salt", some.toList(), emptyList(), emptyList(), emptyList(), null, false)
        val free = AtHome(emptyList(), emptyList(), emptyList(), emptyList(), lists)
        val before = free.answers("salt", null).hits.map { it.id }
        for (one in listOf(home("Salt Tower"), home("The Salt Spire", "Salt Tower (Official)"))) {
            val hits = free.answers("salt", said(one)).hits
            assertThat(hits.map { it.id }).isEqualTo(before)
            assertThat((hits.single { it.id == "at mgeko/Salt Tower" } as Hit.Served).found.places.map { it.sourceName to it.card.key.source }).containsExactly("Home" to "home", "" to "mgeko")
        }
        // Two of one name at the same place are two.
        val twice = Found("x", "Salt Tower", emptyList(), listOf(Place("Mgeko", SeriesCard(SeriesKey("mgeko", "other"), "Salt Tower"))))
        assertThat(free.answers("salt", said(twice)).hits).hasSize(3)
        // In the library from that server, it is only that one.
        val row = SeriesRow(Series(1, "salt tower", "Salt Tower", addedAt = 0), 3, 0, 3, 0, 0, 0)
        val mine = AtHome(listOf(row), listOf(Origin(1, "home", "77", "Home")), emptyList(), emptyList(), lists)
        for (state in listOf(null, said(home("Salt Tower")))) mine.answers("salt", state).hits.run {
            assertThat(map { it is Hit.Own }).containsExactly(true, false).inOrder()
            assertThat((last() as Hit.Served).found.title).isEqualTo("Salt Road")
        }
    }

    @Test
    fun `the search counts what is for adults, and shows it to whoever has asked for that`() {
        fun entry(title: String, mature: Boolean, source: String = "mgeko") = Entry(SeriesKey(source, title), title, chapters = 5, mature = mature)
        val lists = Catalog.State(listOf(entry("Salt Tower", false), entry("Salt Night", true), entry("Salt Night", true, "asurascans"), entry("Pepper Night", true)), emptyList(), emptySet())
        fun said(title: String) = Found(title, title, emptyList(), listOf(Place("Mgeko", SeriesCard(SeriesKey("mgeko", title), title))))
        fun state(vararg titles: String) = SearchState("salt", titles.map(::said), emptyList(), emptyList(), emptyList(), null, true)
        fun Answers.titles() = hits.map { (it as Hit.Served).found.title }
        val home = AtHome(emptyList(), emptyList(), emptyList(), emptyList(), lists)
        for (state in listOf(null, state("Salt Night", "Salt Tower"))) home.answers("salt", state).run {
            assertThat(titles()).containsExactly("Salt Tower")
            // The same one at two partners, and also from the search of its site, is one.
            assertThat(hidden).isEqualTo(1)
        }
        // Also if nothing is called exactly like that.
        assertThat(home.answers("peper nigt", null).hidden).isEqualTo(1)
        assertThat(home.answers("tower", null).hidden).isEqualTo(0)
        AtHome(emptyList(), emptyList(), emptyList(), emptyList(), lists, showsMature = true).answers("salt", state("Salt Night")).run {
            assertThat(titles()).containsExactly("Salt Tower", "Salt Night")
            assertThat(hidden).isEqualTo(0)
        }
        // Whoever finds it, and before the list has come to it: by the word of its site, or because the genre was asked for already.
        fun live(title: String, vararg genres: String) = Found(title, title, emptyList(), listOf(Place("Mgeko", SeriesCard(SeriesKey("mgeko", title), title, genres = genres.toList()))))
        fun of(vararg some: Found) = SearchState("salt", some.toList(), emptyList(), emptyList(), emptyList(), null, true)
        home.answers("salt", of(live("Salt Bath", "Action", "Smut"), live("Salt Mine", "Action"))).run {
            assertThat(titles()).containsExactly("Salt Tower", "Salt Mine")
            assertThat(hidden).isEqualTo(2)
        }
        val some = Catalog.State(listOf(entry("Salt Tower", false)), emptyList(), emptySet(), setOf(SeriesKey("mgeko", "Salt Bath")))
        AtHome(emptyList(), emptyList(), emptyList(), emptyList(), some).answers("salt", of(live("Salt Bath"))).run {
            assertThat(titles()).containsExactly("Salt Tower")
            assertThat(hidden).isEqualTo(1)
        }
        // What a site says now counts more than what its list said some time ago, and what is on the screen already goes.
        val old = AtHome(emptyList(), emptyList(), emptyList(), emptyList(), Catalog.State(listOf(entry("Salt Tower", false), entry("Salt Bath", false), entry("Salt Bath", false, "asurascans")), emptyList(), emptySet()))
        old.answers("salt", of(live("Salt Tower", "Loli"), live("Salt Bath", "Smut"))).run {
            // The other partner has it too, and hasn't said that.
            assertThat(hits.map { (it as Hit.Served).found.places.single().card.key }).containsExactly(SeriesKey("asurascans", "Salt Bath"))
            assertThat(gone).containsExactly("at mgeko/Salt Tower", "at mgeko/Salt Bath")
        }
        assertThat(home.answers("salt", of(live("Salt Tower", "Adult"))).run { titles() to hidden }).isEqualTo(emptyList<String>() to 2)
        // One that is there from somebody else isn't missing.
        assertThat(home.answers("salt", of(Found("n", "Salt Night", emptyList(), listOf(Place("Home", SeriesCard(SeriesKey("home", "1"), "Salt Night")))))).hidden).isEqualTo(0)
        // Only as many as would come for whoever turns them on.
        val many = Catalog.State(List(50) { entry("Salt $it", true) } + entry("Salt Tower", false), emptyList(), emptySet())
        val hidden = AtHome(emptyList(), emptyList(), emptyList(), emptyList(), many).answers("salt", null).hidden
        assertThat(hidden).isEqualTo(AtHome(emptyList(), emptyList(), emptyList(), emptyList(), many, showsMature = true).answers("salt", null).titles().count { it != "Salt Tower" })
        // Without the lists, for the moment that they can take, there is only what somebody has said.
        assertThat(home.answers("salt", state("Salt Mine"), withLists = false).titles()).containsExactly("Salt Mine")
    }
}
