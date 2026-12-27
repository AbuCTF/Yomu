package yomu.sources.catalog

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import yomu.source.Chapter
import yomu.source.ChapterList
import yomu.source.PageRef
import yomu.source.Paged
import yomu.source.Permission
import yomu.source.Problem
import yomu.source.Rights
import yomu.source.Series
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.source.SourceException

class CatalogTest {
    private val folder: File = Files.createTempDirectory("catalog").toFile()
    private val clock = Hands(Instant.parse("2026-12-27T12:00:00Z"))

    @AfterTest
    fun clean() {
        folder.deleteRecursively()
    }

    private class Hands(var now: Instant) : Clock() {
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
        override fun instant(): Instant = now
    }

    /** A site with [size] comics on a page. What is first in [all] had a new chapter last. */
    private class Site(override val id: String = "one", private val size: Int = 2) : Listed {
        override val name = "Site $id"
        var all = listOf<Entry>()
        var genres = mapOf<String, List<String>>()
        var dates = mapOf<String, Instant>()
        var barred = setOf<String>()
        var trouble: Exception? = null

        /** What it says to somebody who asks for a page after the last one. */
        var beyond: Exception? = null

        /** Until this is done, it hasn't answered yet. */
        @Volatile var answer: CompletableDeferred<Unit>? = null
        val asked = ArrayList<String>()

        /** What it makes of a comic at the moment that somebody asks for its page. */
        var said: (Entry) -> Entry = { it }

        override suspend fun listed(cursor: String?): ListPage {
            val page = cursor?.toInt() ?: 1
            asked += "list $page"
            answer?.await()
            trouble?.let { throw it }
            val pages = (all.size + size - 1) / size
            if (page > pages) beyond?.let { throw it }
            return ListPage(all.drop((page - 1) * size).take(size).map(said), if (page < pages) "${page + 1}" else null, pages, barred)
        }

        override fun cover(address: String) = PageRef(address, headers = mapOf("User-Agent" to "Yomu"))
        override var genresApart = listOf<GenreApart>()

        override suspend fun ofGenre(genre: String, cursor: String?): Paged<String> {
            val page = cursor?.toInt() ?: 1
            asked += "$genre $page"
            trouble?.let { throw it }
            val some = genres[genre].orEmpty()
            return Paged(some.drop((page - 1) * size).take(size), if (page * size < some.size) "${page + 1}" else null)
        }

        override suspend fun lately(): Map<String, Instant> {
            if (dates.isNotEmpty()) asked += "dates"
            return dates
        }
    }

    private fun comic(id: String, chapters: Int = 10, source: String = "one", newest: Instant? = null, genres: Set<String> = emptySet()) =
        Entry(SeriesKey(source, id), "Comic $id", "https://cdn.example/$id.webp", chapters, newest = newest, stand = Stand.GOES_ON, genres = genres)

    private suspend fun Catalog.all(id: String = "one", sparing: Boolean = false): Int {
        var steps = 0
        while (isDue(id, sparing)) {
            step(id, sparing)
            assertTrue(++steps < 100, "it never ends")
        }
        return steps
    }

    private suspend fun Catalog.learn(id: String, vararg genres: String, chapters: ChapterList? = null) =
        SeriesKey("one", id).let { learn(it, Series(SeriesCard(it, "Comic $id"), Rights(Permission.CREATOR_SAYS_YES), genres = genres.toList()), chapters) }

    /** The newest chapter first, as the site has it. */
    private fun Catalog.inOrder() = state.value!!.entries.fitting(Wanted(partners = setOf("one"))).map { it.entry.key.series }
    private fun Catalog.titles() = state.value!!.entries.map { it.key.series }.sorted()
    private fun Catalog.entry(id: String) = state.value!!.entries.single { it.key.series == id }
    private fun catalog(vararg sites: Listed) = Catalog(folder, sites.toList(), clock)

    @Test
    fun `a list comes one page at a time, and says how much of it is there`() = runBlocking {
        val site = Site().apply { all = ('a'..'e').map { comic("$it") } }
        val catalog = catalog(site)
        assertNull(catalog.state.value)
        assertTrue(catalog.step("one"))
        assertEquals(listOf("list 1"), site.asked)
        assertEquals(listOf("a", "b"), catalog.titles())
        assertEquals(1 / 3f, catalog.state.value!!.sites.single().part)
        assertFalse(catalog.state.value!!.sites.single().isWhole)
        assertTrue(catalog.step("one"))
        assertFalse(catalog.step("one"))
        assertEquals(listOf("a", "b", "c", "d", "e"), catalog.titles())
        assertTrue(catalog.state.value!!.sites.single().isWhole)
        assertFalse(catalog.isDue("one"))
        assertEquals(3, site.asked.size)
    }

    @Test
    fun `the list is there without internet, and goes on where it stopped`() = runBlocking {
        val site = Site().apply { all = ('a'..'f').map { comic("$it", newest = clock.now, genres = setOf("Action", "Drama")).copy(rating = 8.5f, maker = "Some\tOne", kind = Kind.MANHUA, last = "10.5") } }
        catalog(site).apply { step("one"); step("one") }
        val later = Site().apply { trouble = IOException("no internet") }
        val offline = catalog(later).apply { open() }
        assertEquals(listOf("a", "b", "c", "d"), offline.titles())
        val one = offline.entry("a")
        assertEquals(site.all.first().copy(maker = "Some One", rank = one.rank), one)
        assertFailsWith<IOException> { offline.step("one") }
        later.trouble = null
        later.all = site.all
        later.asked.clear()
        assertFalse(offline.step("one"))
        assertEquals(listOf("list 3"), later.asked)
        assertEquals(6, offline.titles().size)
    }

    @Test
    fun `half a line at the end of the file spoils nothing`() = runBlocking {
        val site = Site().apply { all = ('a'..'f').map { comic("$it") } }
        catalog(site).step("one")
        File(folder, "one.txt").appendText("c\tc\tComic c\thttps")
        val again = catalog(site).apply { open() }
        assertEquals(listOf("a", "b"), again.titles())
        again.all()
        assertEquals(6, catalog(site).apply { open() }.titles().size)
    }

    @Test
    fun `a file that is something else is asked for anew`() = runBlocking {
        File(folder, "one.txt").writeText("yomu-catalog 99\nc\tx\n")
        val site = Site().apply { all = listOf(comic("a")) }
        val catalog = catalog(site).apply { open() }
        assertEquals(emptyList(), catalog.titles())
        catalog.all()
        assertEquals(listOf("a"), catalog(site).apply { open() }.titles())
        // Also if it is one of this Yomu without its beginning.
        File(folder, "one.txt").run { writeText(readText().substringAfter('\n')) }
        val again = catalog(site)
        site.all = listOf(comic("b"), comic("c"), comic("a"))
        again.step("one")
        assertEquals(listOf("b", "c"), catalog(site).apply { open() }.titles())
    }

    @Test
    fun `after half a day only the top of the list is asked for, down to where nothing is new`() = runBlocking {
        val site = Site().apply { all = ('a'..'j').map { comic("$it") } }
        val catalog = catalog(site)
        catalog.all()
        clock.now += Duration.ofHours(11)
        assertFalse(catalog.isDue("one"))
        clock.now += Duration.ofHours(2)
        site.asked.clear()
        // One has a new chapter and one is new. Everything else moves down.
        site.all = listOf(comic("z", 1), comic("h", 11)) + site.all.filter { it.key.series != "h" }
        catalog.all()
        assertEquals(listOf("list 1", "list 2"), site.asked)
        assertEquals(11, catalog.titles().size)
        assertEquals(11, catalog.entry("h").chapters)
        assertEquals(listOf("z", "h", "a"), catalog.state.value!!.entries.fitting(Wanted(partners = setOf("one"))).take(3).map { it.entry.key.series })
        assertFalse(catalog.isDue("one"))
    }

    @Test
    fun `what is new counts only when all of it is there, so that no gap stays`() = runBlocking {
        val site = Site().apply { all = ('a'..'j').map { comic("$it") } }
        val catalog = catalog(site)
        catalog.all()
        clock.now += Duration.ofDays(1)
        site.all = site.all.map { it.copy(chapters = 11) }
        catalog.step("one")
        assertEquals(10, catalog.entry("a").chapters)
        // The phone goes out here. The next time begins at the top again.
        site.asked.clear()
        val again = catalog(site)
        again.all()
        assertEquals("list 1", site.asked.first())
        assertTrue(again.state.value!!.entries.all { it.chapters == 11 })
    }

    @Test
    fun `a new chapter gets the date that the site says, or the day on which it was first seen`() = runBlocking {
        val site = Site().apply { all = listOf(comic("a"), comic("b"), comic("c"), comic("d")) }
        val catalog = catalog(site)
        catalog.all()
        assertNull(catalog.entry("a").newest)
        clock.now += Duration.ofHours(13)
        val said = clock.now - Duration.ofHours(5)
        site.dates = mapOf("c" to said, "d" to said - Duration.ofDays(3))
        site.all = listOf(comic("c", 11), comic("b", 11), comic("a"), comic("d"))
        catalog.all()
        assertEquals(said, catalog.entry("c").newest)
        assertEquals(clock.now, catalog.entry("b").newest)
        assertNull(catalog.entry("a").newest)
        // Further down than the list was read.
        assertEquals(said - Duration.ofDays(3), catalog.entry("d").newest)
        // Nobody knows on which of thirty days the next one came.
        clock.now += Duration.ofDays(20)
        site.dates = emptyMap()
        site.all = listOf(comic("b", 12), comic("c", 11), comic("a"), comic("d"))
        catalog.all()
        assertNull(catalog.entry("b").newest)
        assertEquals(said, catalog.entry("c").newest)
    }

    @Test
    fun `after a month all of it is asked for again, and what has gone from the site goes here too`() = runBlocking {
        val site = Site().apply { all = ('a'..'j').map { comic("$it") } }
        val catalog = catalog(site)
        catalog.all()
        clock.now += Duration.ofDays(31)
        site.all = site.all.filter { it.key.series != "e" }
        // What is new first, and then the whole list.
        assertEquals(1 + 5, catalog.all())
        // It may only have been missed.
        assertTrue("e" in catalog.titles())
        clock.now += Duration.ofDays(31)
        catalog.all()
        assertEquals(9, catalog.titles().size)
        assertFalse("e" in catalog.titles())
    }

    @Test
    fun `a comic that gets a chapter while the whole list is asked for again isn't lost`() = runBlocking {
        val site = Site().apply { all = ('a'..'j').map { comic("$it") } }
        val catalog = catalog(site)
        catalog.all()
        clock.now += Duration.ofDays(31)
        repeat(3) { catalog.step("one") }
        // From the end of the list to its top, where that was already read.
        site.all = listOf(comic("j", 11)) + site.all.filter { it.key.series != "j" }
        catalog.all()
        assertEquals(10, catalog.titles().size)
        clock.now += Duration.ofHours(13)
        catalog.all()
        assertEquals(11, catalog.entry("j").chapters)
    }

    @Test
    fun `a list that has become shorter comes to its end all the same`() = runBlocking {
        val site = Site().apply { all = ('a'..'e').map { comic("$it") } }
        val catalog = catalog(site)
        repeat(2) { catalog.step("one") }
        site.all = site.all.take(4)
        site.beyond = SourceException(Problem.GONE, "no such page")
        catalog.all()
        assertTrue(catalog.state.value!!.sites.single().isWhole)
        assertEquals(listOf("a", "b", "c", "d"), catalog.titles())
    }

    @Test
    fun `a slow site holds up nobody else`() = runBlocking {
        val slow = Site("slow").apply { all = listOf(comic("s", source = "slow")) }
        val quick = Site("quick").apply { all = ('a'..'f').map { comic("$it", source = "quick") } }
        val catalog = catalog(slow, quick)
        slow.answer = CompletableDeferred()
        val waits = launch(Dispatchers.Default) { catalog.step("slow") }
        withTimeout(10_000) { catalog.all("quick") }
        assertEquals(6, catalog.titles().size)
        slow.answer!!.complete(Unit)
        waits.join()
        assertEquals(7, catalog.titles().size)
    }

    @Test
    fun `a site that suddenly has hardly anything takes nothing away`() = runBlocking {
        val site = Site().apply { all = ('a'..'j').map { comic("$it") } }
        val catalog = catalog(site)
        catalog.all()
        clock.now += Duration.ofDays(31)
        site.all = site.all.take(3)
        catalog.all()
        assertEquals(10, catalog.titles().size)
    }

    @Test
    fun `the genres that decide whether a comic is shown come before the list`() = runBlocking {
        val site = Site().apply {
            all = ('a'..'f').map { comic("$it") }
            genresApart = listOf(GenreApart("1", "Action"), GenreApart("7", "Lolicon"), GenreApart("8", "Mature"))
            genres = mapOf("1" to listOf("a", "b", "c"), "7" to listOf("d"), "8" to listOf("e"))
        }
        val catalog = catalog(site)
        catalog.all()
        assertEquals(listOf("7 1", "8 1", "list 1", "list 2", "list 3", "1 1", "1 2"), site.asked)
        assertEquals(listOf("a", "b", "c", "e", "f"), catalog.titles())
        assertTrue(catalog.state.value!!.isBarred(SeriesKey("one", "d")))
        assertTrue(catalog.entry("e").mature)
        assertEquals(setOf("Action"), catalog.entry("a").genres)
        assertEquals(1f, catalog.state.value!!.sites.single().genres)
        val again = catalog(Site()).apply { open() }
        assertEquals(listOf("a", "b", "c", "e", "f"), again.titles())
        assertTrue(again.entry("e").mature)
        assertEquals(setOf("Action"), again.entry("c").genres)
    }

    @Test
    fun `a new comic is kept back until the site was asked whether it may be shown`() = runBlocking {
        val site = Site().apply {
            all = ('a'..'d').map { comic("$it") }
            genresApart = listOf(GenreApart("7", "Lolicon"), GenreApart("8", "Mature"), GenreApart("1", "Action"))
            genres = mapOf("7" to emptyList(), "8" to listOf("d", "c", "b"), "1" to listOf("a"))
        }
        val catalog = catalog(site)
        catalog.all()
        clock.now += Duration.ofHours(13)
        site.asked.clear()
        site.all = listOf(comic("never"), comic("grown"), comic("new")) + site.all
        site.genres += mapOf("7" to listOf("never"), "8" to listOf("grown", "d", "c", "b"))
        // Also on mobile data.
        repeat(3) { catalog.step("one", sparing = true) }
        assertEquals(listOf("list 1", "list 2", "list 3"), site.asked)
        assertEquals(listOf("a", "b", "c", "d"), catalog.titles())
        assertTrue(catalog.state.value!!.isBarred(SeriesKey("one", "never")))
        // A phone that was switched off right then has forgotten nothing of it.
        val anew = catalog(site)
        anew.open()
        assertEquals(listOf("a", "b", "c", "d"), anew.titles())
        anew.all(sparing = true)
        // Not all of a genre, only as far as something in it is new.
        assertEquals(listOf("7 1", "8 1", "8 2"), site.asked.drop(3))
        assertEquals(listOf("a", "b", "c", "d", "grown", "new"), anew.titles())
        assertTrue(anew.entry("grown").mature)
        assertFalse(anew.entry("new").mature)
        assertTrue(anew.state.value!!.isBarred(SeriesKey("one", "never")))
        assertEquals(6 to 4, anew.state.value!!.sites.single().run { count to mature })
        assertFalse(anew.isDue("one"))
    }

    @Test
    fun `whatever comes to a site after its genres were asked for is kept back, however long the list takes`() = runBlocking {
        val site = Site().apply {
            all = ('a'..'f').map { comic("$it") }
            genresApart = listOf(GenreApart("7", "Lolicon"), GenreApart("8", "Mature"))
            genres = mapOf("7" to emptyList(), "8" to listOf("b"))
        }
        val catalog = catalog(site)
        repeat(3) { catalog.step("one") }
        assertEquals(listOf("a", "b"), catalog.titles())
        // The phone goes out in the middle of the first round, and an hour later there is a comic further down that the genres didn't know.
        clock.now += Duration.ofHours(1)
        site.asked.clear()
        site.all = site.all.take(2) + comic("never") + site.all.drop(2)
        site.genres += "7" to listOf("never")
        catalog.step("one")
        assertEquals(listOf("a", "b"), catalog.titles())
        catalog.all()
        assertEquals(listOf("list 2", "7 1", "8 1", "list 3", "list 4"), site.asked)
        assertEquals(('a'..'f').map { "$it" }, catalog.titles())
        // The same a month later, when all of it is asked for again.
        clock.now += Duration.ofDays(31)
        catalog.step("one")
        site.all = site.all.take(5) + comic("grown") + site.all.drop(5)
        site.genres += "8" to listOf("grown", "b")
        while (catalog.isDue("one")) {
            catalog.step("one")
            assertTrue(catalog.state.value!!.entries.none { it.key.series == "grown" && !it.mature })
        }
        assertTrue(catalog.entry("grown").mature)
    }

    @Test
    fun `a comic that comes to the site while its genres are asked for is looked at once more`() = runBlocking {
        val site = Site().apply {
            all = ('a'..'d').map { comic("$it") }
            genresApart = listOf(GenreApart("7", "Lolicon"), GenreApart("8", "Mature"))
        }
        val catalog = catalog(site)
        catalog.step("one")
        // Nothing more for a while. The first of the two has said by then what it knew before.
        clock.now += Duration.ofHours(2)
        site.all = listOf(comic("never")) + site.all
        site.genres = mapOf("7" to listOf("never"))
        catalog.all()
        assertEquals(('a'..'d').map { "$it" }, catalog.titles())
        assertTrue(catalog.state.value!!.isBarred(SeriesKey("one", "never")))
    }

    @Test
    fun `questions that were left half asked are asked anew for the next new comic`() = runBlocking {
        fun site() = Site().apply {
            all = ('a'..'d').map { comic("$it") }
            genresApart = listOf(GenreApart("7", "Lolicon"), GenreApart("8", "Mature"))
        }
        suspend fun Catalog.isKeptBack(site: Site) {
            clock.now += Duration.ofHours(13)
            site.asked.clear()
            site.all = listOf(comic("never")) + site.all
            site.genres = mapOf("7" to listOf("never"))
            all()
            assertEquals(listOf("list 1", "7 1", "8 1"), site.asked.filter { it != "list 2" })
            assertFalse("never" in titles())
            assertTrue(state.value!!.isBarred(SeriesKey("one", "never")))
        }
        // Somebody opens the page of the new one meanwhile, and that says all of its genres.
        val site = site()
        val catalog = catalog(site)
        catalog.all()
        clock.now += Duration.ofHours(13)
        site.all = listOf(comic("x")) + site.all
        site.asked.clear()
        while (site.asked.lastOrNull() != "7 1") catalog.step("one")
        catalog.learn("x", "Action")
        assertTrue("x" in catalog.titles())
        catalog.isKeptBack(site)
        // The clock of the phone goes back for a moment, and Yomu takes what it knows for too old.
        folder.listFiles()!!.forEach { it.delete() }
        val other = site()
        val second = catalog(other)
        second.all()
        clock.now -= Duration.ofHours(2)
        second.step("one")
        clock.now += Duration.ofHours(2)
        second.isKeptBack(other)
    }

    @Test
    fun `somebody who looks for a comic by name hears that it is for adults before the list has come to it`() = runBlocking {
        val site = Site().apply {
            all = ('a'..'f').map { comic("$it") }
            genresApart = listOf(GenreApart("8", "Mature"))
            genres = mapOf("8" to listOf("f", "a"))
        }
        val catalog = catalog(site)
        repeat(2) { catalog.step("one") }
        for (state in listOf(catalog, catalog(site).apply { open() }).map { it.state.value!! }) {
            assertEquals(listOf(true, false, false, true), listOf("a", "b", "e", "f").map { state.isMature(SeriesKey("one", it)) })
        }
    }

    @Test
    fun `two genres at the same time don't take each other's place`() = runBlocking {
        val site = Site().apply {
            all = ('a'..'f').map { comic("$it") }
            genresApart = listOf(GenreApart("7", "Lolicon"), GenreApart("1", "Action"))
            genres = mapOf("7" to emptyList(), "1" to ('a'..'f').map { "$it" })
        }
        val catalog = catalog(site)
        while (site.asked.lastOrNull() != "1 1") catalog.step("one")
        clock.now += Duration.ofHours(13)
        site.asked.clear()
        site.all = listOf(comic("new")) + site.all
        catalog.all()
        assertEquals(listOf("list 1", "list 2", "7 1", "1 2", "1 3"), site.asked)
    }

    @Test
    fun `a genre with no place here bars a comic also before the list has come to it`() = runBlocking {
        val site = Site().apply {
            all = ('a'..'f').map { comic("$it") }
            genresApart = listOf(GenreApart("7", "Lolicon"))
            genres = mapOf("7" to listOf("f"))
        }
        val catalog = catalog(site)
        catalog.step("one")
        assertTrue(catalog.state.value!!.isBarred(SeriesKey("one", "f")))
        assertTrue(catalog(site).apply { open() }.state.value!!.isBarred(SeriesKey("one", "f")))
    }

    @Test
    fun `nothing is shown as long as the genres that decide can't be read`() = runBlocking {
        val site = Site().apply {
            all = listOf(comic("a"))
            genresApart = listOf(GenreApart("7", "Lolicon"))
            trouble = SourceException(Problem.BROKEN, "another page")
        }
        val catalog = catalog(site)
        repeat(3) { assertFailsWith<SourceException> { catalog.step("one") } }
        assertEquals(listOf("7 1", "7 1", "7 1"), site.asked)
        assertEquals(emptyList(), catalog.titles())
    }

    @Test
    fun `what is further down than the phone has read isn't new to the site`() = runBlocking {
        val site = Site().apply { all = ('a'..'j').map { comic("$it") } }
        val catalog = catalog(site)
        catalog.step("one")
        clock.now += Duration.ofHours(13)
        site.asked.clear()
        site.all = listOf(comic("new")) + site.all
        catalog.step("one")
        // From there on it goes on where it stopped.
        assertEquals(listOf("list 1"), site.asked)
        catalog.all()
        assertEquals(11, catalog.titles().size)
        assertTrue(catalog.state.value!!.entries.all { it.newest == null })
    }

    @Test
    fun `one known comic at the top doesn't hide what came after it`() = runBlocking {
        val site = Site(size = 4).apply { all = ('a'..'p').map { comic("$it") } }
        val catalog = catalog(site)
        catalog.step("one")
        clock.now += Duration.ofHours(13)
        site.asked.clear()
        // Seven have got a chapter meanwhile, and one that was known is between them.
        site.all = listOf(comic("a")) + ('j'..'p').map { comic("$it", 11) } + ('b'..'i').map { comic("$it") }
        catalog.step("one")
        catalog.step("one")
        catalog.step("one")
        assertEquals(listOf("list 1", "list 2", "list 3"), site.asked)
        assertEquals(12, catalog.titles().size)
    }

    @Test
    fun `when more has changed than anybody wants to ask for at once, the rest comes like the first time`() = runBlocking {
        val site = Site(size = 1).apply { all = (1..90).map { comic("$it") } }
        val catalog = catalog(site)
        catalog.all()
        clock.now += Duration.ofDays(20)
        site.asked.clear()
        site.all = site.all.map { it.copy(chapters = 11) }
        // On mobile data the first 20 pages are enough.
        assertEquals(20, catalog.all(sparing = true))
        assertEquals(20, catalog.state.value!!.entries.count { it.chapters == 11 })
        catalog.all()
        assertEquals((1..90).map { "list $it" }, site.asked)
        assertTrue(catalog.state.value!!.entries.all { it.chapters == 11 })
        assertFalse(catalog.isDue("one"))
        // And without counting pennies the first 40.
        clock.now += Duration.ofDays(1)
        site.all = site.all.map { it.copy(chapters = 12) }
        site.asked.clear()
        repeat(40) { catalog.step("one") }
        assertEquals(40, catalog.state.value!!.entries.count { it.chapters == 12 })
        assertEquals(50, catalog.all())
        assertEquals(90, catalog.titles().size)
    }

    @Test
    fun `a long list that was nearly read goes on where it was, however much is new at its top`() = runBlocking {
        val site = Site(size = 1).apply { all = (1..90).map { comic("$it") } }
        val catalog = catalog(site)
        repeat(80) { catalog.step("one") }
        clock.now += Duration.ofDays(2)
        site.asked.clear()
        // 25 have got a chapter, some that are here already and some that aren't.
        fun news(some: IntRange) = some.map { comic("$it", 11) }.let { new -> site.all = new + site.all.filter { old -> new.none { it.key == old.key } } }
        news(66..90)
        catalog.all(sparing = true)
        assertEquals((1..20).map { "list $it" }, site.asked)
        assertEquals(80 / 90f, catalog.state.value!!.sites.single().part)
        // Five more, one that says that from there on all of it is known, and the rest of the list.
        val again = catalog(site)
        again.open()
        assertEquals(16, again.all())
        assertEquals((21..26).map { "list $it" } + (81..90).map { "list $it" }, site.asked.drop(20))
        assertEquals((66..90).toSet(), again.state.value!!.entries.filter { it.chapters == 11 }.mapTo(HashSet()) { it.key.series.toInt() })
        assertEquals(90, again.titles().size)
        assertEquals(site.all.map { it.key.series }, again.inOrder())
    }

    @Test
    fun `a second look that is as long before the first one is done leaves nothing out`() = runBlocking {
        val site = Site(size = 1).apply { all = (1..90).map { comic("$it") } }
        val catalog = catalog(site)
        repeat(80) { catalog.step("one") }
        fun news(some: IntRange, chapters: Int) = some.map { comic("$it", chapters) }.let { new -> site.all = new + site.all.filter { old -> new.none { it.key == old.key } } }
        clock.now += Duration.ofDays(2)
        news(61..90, 11)
        catalog.all(sparing = true)
        // On the way to what is known, but not there yet.
        repeat(5) { catalog.step("one") }
        clock.now += Duration.ofDays(2)
        news(1..25, 12)
        catalog.all(sparing = true)
        catalog.all()
        assertEquals(site.all.toSet(), catalog.state.value!!.entries.mapTo(HashSet()) { it.copy(rank = 0) })
        assertEquals(site.all.map { it.key.series }, catalog.inOrder())
    }

    @Test
    fun `a site that counts from now has its comics in its own order all the same`() = runBlocking {
        val site = Site().apply {
            all = ('a'..'f').map { comic("$it") }
            said = { it.copy(newest = clock.now - if (it.key.series == "f") Duration.ofDays(28) else Duration.ofDays(21)) }
        }
        val other = Site("two").apply { all = listOf(comic("other", source = "two", newest = clock.now - Duration.ofDays(1))) }
        val catalog = catalog(site, other)
        catalog.all("two")
        // The three pages come with some time between them, and the last one after a day.
        repeat(2) {
            catalog.step("one")
            clock.now += Duration.ofSeconds(3)
        }
        clock.now += Duration.ofDays(1)
        catalog.all()
        fun Catalog.together() = state.value!!.entries.fitting(Wanted()).map { it.entry.key.series }
        assertEquals(listOf("other", "a", "b", "c", "d", "e", "f"), catalog.together())
        // The same with what is new.
        clock.now += Duration.ofDays(1)
        site.said = { if (it.chapters == 10) it.copy(newest = clock.now - Duration.ofDays(22)) else it.copy(newest = clock.now - Duration.ofHours(1)) }
        site.all = listOf("d", "e", "b").map { comic(it, 11) } + listOf("a", "c", "f").map { comic(it) }
        while (catalog.isDue("one")) {
            catalog.step("one")
            clock.now += Duration.ofSeconds(3)
        }
        assertEquals(listOf("d", "e", "b", "other", "a", "c", "f"), catalog.together())
    }

    @Test
    fun `a site that answers with its dates and not with its list isn't asked in vain for ever`() = runBlocking {
        val site = Site().apply { all = ('a'..'d').map { comic("$it") } }
        val catalog = catalog(site)
        catalog.all()
        clock.now += Duration.ofHours(13)
        site.dates = mapOf("a" to clock.now)
        site.asked.clear()
        assertTrue(catalog.step("one"))
        site.trouble = SourceException(Problem.BUSY, "busy")
        // Whoever counts the failures to wait longer each time hears of each of them.
        repeat(3) {
            assertFailsWith<SourceException> { catalog.step("one") }
            clock.now += Duration.ofHours(2)
        }
        assertEquals(listOf("dates", "list 1", "dates", "list 1", "dates", "list 1"), site.asked)
    }

    @Test
    fun `a clock that was wrong for a while doesn't stop the list for years`() = runBlocking {
        val site = Site().apply { all = ('a'..'d').map { comic("$it") } }
        val now = clock.now
        clock.now += Duration.ofDays(3000)
        catalog(site).all()
        clock.now = now
        site.all = listOf(comic("new")) + site.all
        val catalog = catalog(site)
        catalog.open()
        assertTrue(catalog.isDue("one"))
        catalog.all()
        assertEquals(5, catalog.titles().size)
        assertFalse(catalog.isDue("one"))
        // Also if only the last look was with the wrong clock.
        clock.now += Duration.ofDays(3000)
        catalog.all()
        clock.now = now + Duration.ofHours(1)
        site.all = listOf(comic("newer")) + site.all
        catalog.all()
        assertEquals(6, catalog.titles().size)
        assertEquals(site.all.map { it.key.series }, catalog.inOrder())
        // What comes later is above what came while the clock was ahead.
        clock.now += Duration.ofDays(1)
        site.all = listOf(comic("newest"), comic("d", 11)) + site.all.filter { it.key.series != "d" }
        catalog.all()
        assertEquals(site.all.map { it.key.series }, catalog.inOrder())
    }

    @Test
    fun `a clock that was ahead while the list came is no reason for old comics to stay on top`() = runBlocking {
        val site = Site().apply { all = ('a'..'f').map { comic("$it") } }
        clock.now += Duration.ofDays(3)
        site.dates = mapOf("a" to clock.now)
        val catalog = catalog(site)
        catalog.all()
        clock.now += Duration.ofHours(13)
        catalog.all()
        assertNotNull(catalog.entry("a").newest)
        clock.now -= Duration.ofDays(3)
        site.dates = emptyMap()
        catalog.all()
        clock.now += Duration.ofDays(1)
        site.all = listOf(comic("new"), comic("f", 11)) + ('a'..'e').map { comic("$it") }
        catalog.all()
        assertEquals(listOf("new", "f", "a", "b", "c", "d", "e"), catalog.inOrder())
        assertTrue(catalog.state.value!!.entries.none { it.newest?.isAfter(clock.now + Duration.ofDays(1)) == true })
        // The whole list came with the right clock, and only the last look was with the wrong one. It is over several pages.
        clock.now += Duration.ofDays(3)
        site.all = listOf("e", "d", "c", "b").map { comic(it, 12) } + listOf(comic("new"), comic("f", 11), comic("a"))
        catalog.all()
        clock.now -= Duration.ofDays(3) - Duration.ofHours(13)
        site.all = listOf(comic("newer")) + site.all
        catalog.all()
        assertEquals(site.all.map { it.key.series }, catalog.inOrder())
    }

    @Test
    fun `after a week each genre is asked for what is new in it`() = runBlocking {
        val site = Site().apply {
            all = ('a'..'f').map { comic("$it") }
            genresApart = listOf(GenreApart("1", "Action"), GenreApart("2", "Drama"))
            genres = mapOf("1" to listOf("a", "b", "c", "d", "e"), "2" to listOf("f"))
        }
        val catalog = catalog(site)
        catalog.all()
        clock.now += Duration.ofDays(8)
        site.asked.clear()
        site.genres = mapOf("1" to listOf("f", "a", "b", "c", "d", "e"), "2" to listOf("f"))
        catalog.all()
        assertEquals(listOf("list 1", "1 1", "1 2", "2 1"), site.asked)
        assertEquals(setOf("Action", "Drama"), catalog.entry("f").genres)
        assertFalse(catalog.isDue("one"))
    }

    @Test
    fun `what a list itself bars is never shown`() = runBlocking {
        val site = Site().apply {
            all = listOf(comic("a"))
            barred = setOf("x")
        }
        val catalog = catalog(site)
        catalog.all()
        assertTrue(catalog.state.value!!.isBarred(SeriesKey("one", "x")))
        assertFalse(catalog.state.value!!.isBarred(SeriesKey("one", "a")))
        assertTrue(catalog(site).apply { open() }.state.value!!.isBarred(SeriesKey("one", "x")))
    }

    @Test
    fun `on a connection that costs something only the top of a long list comes`() = runBlocking {
        val site = Site().apply {
            all = (1..60).map { comic("%02d".format(it)) }
            genresApart = listOf(GenreApart("1", "Action"), GenreApart("8", "Mature"))
        }
        val catalog = catalog(site)
        assertEquals(1 + 20, catalog.all(sparing = true))
        assertFalse(catalog.isDue("one", sparing = true))
        assertTrue(catalog.isDue("one"))
        assertEquals(10 + 1, catalog.all())
    }

    @Test
    fun `trouble at the site changes nothing, and the next try asks for the same page`() = runBlocking {
        val site = Site().apply { all = ('a'..'d').map { comic("$it") } }
        val catalog = catalog(site)
        catalog.step("one")
        site.trouble = SourceException(Problem.BUSY, "busy")
        assertFailsWith<SourceException> { catalog.step("one") }
        assertEquals(listOf("a", "b"), catalog.titles())
        site.trouble = null
        assertFalse(catalog.step("one"))
        assertEquals(listOf("list 1", "list 2", "list 2"), site.asked)
    }

    @Test
    fun `the page of a comic teaches the list what it doesn't say itself`() = runBlocking {
        val site = Site().apply { all = listOf(comic("a"), comic("b"), comic("c")) }
        val catalog = catalog(site)
        catalog.all()
        val key = SeriesKey("one", "a")
        val series = Series(SeriesCard(key, "Comic a"), Rights(Permission.CREATOR_SAYS_YES), authors = listOf("Hana Seo"), genres = listOf("Action", "SF"))
        suspend fun Catalog.learn(series: Series, chapters: ChapterList?) = learn(series.card.key, series, chapters)
        catalog.learn(series, ChapterList(listOf(Chapter(key.chapter("1"), "Chapter 1", published = clock.now))))
        for (one in listOf(catalog, catalog(site).apply { open() })) {
            assertEquals(setOf("Action", "Sci-fi"), one.entry("a").genres)
            assertEquals("Hana Seo", one.entry("a").maker)
            assertEquals(clock.now, one.entry("a").newest)
        }
        catalog.learn(Series(SeriesCard(SeriesKey("one", "b"), "Comic b"), Rights(Permission.CREATOR_SAYS_YES), genres = listOf("Lolicon")), null)
        assertEquals(listOf("a", "c"), catalog.titles())
        // The list hasn't come to it yet.
        catalog.learn(Series(SeriesCard(SeriesKey("one", "z"), "Comic z"), Rights(Permission.CREATOR_SAYS_YES), genres = listOf("Shota")), null)
        for (one in listOf(catalog, catalog(site).apply { open() })) assertTrue(one.state.value!!.isBarred(SeriesKey("one", "z")))
        // Nobody knows it, or it is from elsewhere.
        catalog.learn(Series(SeriesCard(SeriesKey("one", "new"), "New"), Rights(Permission.CREATOR_SAYS_YES)), null)
        catalog.learn(Series(SeriesCard(SeriesKey("other", "a"), "Other"), Rights(Permission.CREATOR_SAYS_YES)), null)
        assertEquals(listOf("a", "c"), catalog.titles())
        // Only the chapters were asked for, as for a comic in the library.
        clock.now += Duration.ofDays(3)
        val day = clock.now - Duration.ofDays(1)
        catalog.learn(key, null, ChapterList(listOf(Chapter(key.chapter("2"), "Chapter 2", published = day))))
        assertEquals(day, catalog.entry("a").newest)
        assertEquals("Hana Seo", catalog.entry("a").maker)
        // The list says only then that there is a new one, and not when it came.
        site.all = listOf(comic("a", 11), comic("b"), comic("c"))
        catalog.all()
        assertEquals(11 to day, catalog.entry("a").run { chapters to newest })
    }

    @Test
    fun `the page of a comic says that it is for adults, also before the list has come to it`() = runBlocking {
        val site = Site().apply { all = listOf(comic("a")) }
        val catalog = catalog(site)
        catalog.all()
        catalog.learn("x", "Drama", "Mature")
        catalog.learn("y", "Drama")
        for (one in listOf(catalog, catalog(site).apply { open() })) assertEquals(listOf(true, false), listOf("x", "y").map { one.state.value!!.isMature(SeriesKey("one", it)) })
        clock.now += Duration.ofHours(13)
        site.all = listOf(comic("x"), comic("y")) + site.all
        catalog.all()
        assertTrue(catalog.entry("x").mature)
        assertEquals(setOf("Drama"), catalog.entry("y").genres)
    }

    @Test
    fun `the file doesn't grow for ever`() = runBlocking {
        val site = Site(size = 50).apply { all = (1..500).map { comic("$it") } }
        val catalog = catalog(site)
        catalog.all()
        val before = File(folder, "one.txt").length()
        repeat(60) {
            clock.now += Duration.ofHours(13)
            site.all = site.all.map { it.copy(chapters = it.chapters!! + 1) }
            catalog.all()
        }
        assertTrue(File(folder, "one.txt").length() < before * 8)
        assertEquals(500, catalog(site).apply { open() }.titles().size)
    }

    @Test
    fun `two sites are apart, and a cover is asked for as its own site wants it`() = runBlocking {
        val (one, two) = Site("one").apply { all = listOf(comic("a")) } to Site("two").apply { all = listOf(comic("a", source = "two"), comic("b", source = "two")) }
        val catalog = catalog(one, two)
        catalog.all("one")
        assertEquals(listOf(1, 0), catalog.state.value!!.sites.map { it.count })
        catalog.all("two")
        assertEquals(listOf(1, 2), catalog.state.value!!.sites.map { it.count })
        val entry = assertNotNull(catalog.state.value!![SeriesKey("two", "b")])
        assertEquals("Yomu", catalog.coverOf(entry)?.headers?.get("User-Agent"))
        assertFalse(catalog.step("three"))
    }

    @Test
    fun `without a folder it lives as long as the app`() = runBlocking {
        val site = Site().apply { all = listOf(comic("a")) }
        val catalog = Catalog(null, listOf(site), clock)
        catalog.all()
        assertEquals(listOf("a"), catalog.titles())
    }
}
