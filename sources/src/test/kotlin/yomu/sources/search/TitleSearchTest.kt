package yomu.sources.search

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import yomu.source.ChapterKey
import yomu.source.ChapterList
import yomu.source.ChapterSource
import yomu.source.Limits
import yomu.source.PageRef
import yomu.source.Paged
import yomu.source.Problem
import yomu.source.Series
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.source.SourceException

@OptIn(ExperimentalCoroutinesApi::class)
class TitleSearchTest {
    private class FakeSource(
        override val id: String,
        local: Boolean = false,
        val answer: suspend (String) -> List<SeriesCard>,
    ) : ChapterSource {
        override val name = "Source $id"
        override val limits = Limits(local = local)
        val asked = mutableListOf<String>()

        override suspend fun search(query: String, cursor: String?): Paged<SeriesCard> {
            asked += query
            return Paged(answer(query))
        }

        override suspend fun browse(cursor: String?): Paged<SeriesCard> = error("not for searching")
        override suspend fun series(key: SeriesKey): Series = error("not for searching")
        override suspend fun chapters(key: SeriesKey, marker: String?): ChapterList? = error("not for searching")
        override suspend fun pages(chapter: ChapterKey): List<PageRef> = error("not for searching")
    }

    private class FakeLookup(val wait: Long = 0, val answer: suspend () -> List<KnownTitle>) : TitleLookup {
        override val name = "Lookup"
        override val credit = "Titles from Lookup"
        val asked = mutableListOf<String>()

        override suspend fun find(words: String): List<KnownTitle> {
            asked += words
            delay(wait)
            return answer()
        }
    }

    /** A card of source [id]. The first name is the title, and the series id too. */
    private fun card(id: String, vararg names: String) = SeriesCard(SeriesKey(id, names[0]), names[0], names.drop(1))

    private fun source(id: String, vararg titles: String, wait: Long = 0, local: Boolean = false) =
        FakeSource(id, local) { delay(wait); titles.map { title -> card(id, title) } }

    private val soloLeveling = KnownTitle(
        id = "3397",
        title = "Solo Leveling",
        original = "나 혼자만 레벨업",
        romanized = "Na Honjaman Level Up",
        otherTitles = listOf("Only I Level Up"),
        places = listOf(OfficialPlace("Tapas", "https://tapas.io/series/solo-leveling-comic/info", "en")),
    )
    private val ragnarok = KnownTitle(id = "85", title = "Solo Leveling: Ragnarok")

    private suspend fun search(words: String, vararg sources: ChapterSource, lookup: TitleLookup? = null) =
        TitleSearch(sources.toList(), lookup).search(words).last()

    private val SearchState.titles get() = found.map { it.title }
    private fun Found.from() = places.map { it.card.key.source }

    @Test
    fun `results show as they arrive and the slow one is named`() = runTest {
        val states = TitleSearch(listOf(source("fast", "Solo Leveling", wait = 100), source("slow", "Solo Max", wait = 3_000)))
            .search("solo").toList()
        assertEquals(listOf("fast", "slow"), states.first().asking.map { it.source })
        val between = states.first { it.found.isNotEmpty() }
        assertEquals(listOf("Solo Leveling"), between.titles)
        assertEquals(listOf(Asked("slow", "Source slow")), between.asking)
        assertFalse(between.done)
        assertEquals(listOf("Solo Leveling", "Solo Max"), states.last().titles)
        assertTrue(states.last().done)
        assertEquals(1, states.count { it.done })
        assertEquals(3_000, currentTime)
    }

    @Test
    fun `a home server gets 5 seconds and others 8`() = runTest {
        val never = source("home", "A", wait = 60_000, local = true)
        val far = source("far", "B", wait = 60_000)
        val states = TitleSearch(listOf(never, far, source("ok", "Solo Leveling"))).search("solo").toList()
        assertEquals(8_000, currentTime)
        assertTrue(states.any { state -> state.failed.map { it.source } == listOf("home") && state.asking.map { it.source } == listOf("far") })
        assertEquals(
            listOf(Failed("home", "Source home", null, "No answer in time"), Failed("far", "Source far", null, "No answer in time")),
            states.last().failed,
        )
        assertEquals(listOf("Solo Leveling"), states.last().titles)
    }

    @Test
    fun `four at a time and 12 seconds in all`() = runTest {
        var now = 0
        var most = 0
        val sources = (1..10).map { n ->
            FakeSource("s$n") {
                most = maxOf(most, ++now)
                try {
                    if (n == 1) listOf(card("s1", "Solo Leveling")) else awaitCancellation()
                } finally {
                    now--
                }
            }
        }
        val end = TitleSearch(sources).search("solo").last()
        assertEquals(12_000, currentTime)
        assertEquals(4, most)
        assertEquals(0, now)
        assertTrue(end.done)
        assertTrue(end.asking.isEmpty())
        // Some were cut off and the rest never got their turn. All of them are reported.
        assertEquals((2..10).map { "s$it" }, end.failed.map { it.source })
        assertEquals(listOf("Solo Leveling"), end.titles)
    }

    @Test
    fun `failures stay with the one who failed, and give nothing away`() = runTest {
        val end = search(
            "solo",
            FakeSource("key") { throw SourceException(Problem.SIGN_IN, "The server did not accept the sign-in") },
            FakeSource("line") { throw IOException("failed to connect to https://home.example/?apiKey=secret") },
            FakeSource("bug") { error("index 3") },
            FakeSource("timer") { withTimeout<List<SeriesCard>>(10) { awaitCancellation() } },
            source("ok", "Solo Leveling"),
        )
        assertEquals(listOf("Solo Leveling"), end.titles)
        assertEquals(mapOf<String?, Problem?>("key" to Problem.SIGN_IN, "line" to null, "bug" to Problem.BROKEN, "timer" to Problem.BROKEN), end.failed.associate { it.source to it.problem })
        assertEquals("The server did not accept the sign-in", end.failed.first().message)
        assertFalse("secret" in end.toString())
    }

    @Test
    fun `stopping the search stops the requests`() = runTest {
        var stopped = 0
        val slow = List(2) { n -> FakeSource("s$n") { try { awaitCancellation() } finally { stopped++ } } }
        val lookup = FakeLookup { try { awaitCancellation() } finally { stopped++ } }
        val job = launch { TitleSearch(slow, lookup).search("solo").collect {} }
        runCurrent()
        assertEquals(listOf(1, 1), slow.map { it.asked.size })
        job.cancel()
        runCurrent()
        assertEquals(3, stopped)
        assertTrue(job.isCompleted)
        assertEquals(0, currentTime)
    }

    @Test
    fun `blank and one letter ask nobody`() = runTest {
        for (words in listOf("", "   ", "s", " S ", "귀", "\uD840\uDC0B")) {
            val source = source("a", "Solo Leveling")
            val lookup = FakeLookup { listOf(soloLeveling) }
            val states = TitleSearch(listOf(source), lookup).search(words).toList()
            assertEquals(listOf(SearchState(words.trim(), done = true)), states)
            assertTrue((source.asked + lookup.asked).isEmpty())
        }
    }

    @Test
    fun `two letters are enough and the words go out as typed`() = runTest {
        val source = source("a", "신의 탑")
        assertEquals(listOf("신의 탑"), search("  신의 ", source).titles)
        assertEquals(listOf("신의"), source.asked)
    }

    @Test
    fun `the same title in two sources is one result with two places`() = runTest {
        val end = search(
            "solo leveling",
            FakeSource("a") { listOf(card("a", "Solo Leveling", "나 혼자만 레벨업"), card("a", "Solo Leveling: Ragnarok")) },
            FakeSource("b") { delay(10); listOf(card("b", "SOLO LEVELING: Ragnarok"), card("b", "solo-leveling")) },
            FakeSource("c") { delay(20); listOf(card("c", "나혼자만 레벨업")) },
        )
        assertEquals(listOf("Solo Leveling", "Solo Leveling: Ragnarok"), end.titles)
        assertEquals(listOf("a", "b", "c"), end.found[0].from())
        assertEquals(listOf("a", "b"), end.found[1].from())
        assertEquals("a/Solo Leveling", end.found[0].id)
        assertTrue(end.found[0].maybeSame.isEmpty())
    }

    @Test
    fun `two series of one source stay two results`() = runTest {
        val end = search(
            "solo leveling",
            FakeSource("a") { listOf(SeriesCard(SeriesKey("a", "1"), "Solo Leveling"), SeriesCard(SeriesKey("a", "2"), "Solo Leveling")) },
            source("b", "Solo Leveling", wait = 10),
        )
        assertEquals(listOf(listOf("a", "b"), listOf("a")), end.found.map { it.from() })
        assertEquals(listOf("a/1", "a/2"), end.found.map { it.id })
        assertEquals(listOf("a/2"), end.found[0].maybeSame)
    }

    @Test
    fun `two series of one source stay two, whatever the lookup says`() = runTest {
        val search = TitleSearch(
            listOf(source("a", "Solo Leveling"), source("b", "나 혼자만 레벨업", "Only I Level Up", wait = 10)),
            FakeLookup(20) { listOf(soloLeveling) },
        )
        val found = search.search("solo leveling").last().found
        assertEquals(listOf(listOf("a", "b"), listOf("b")), found.map { it.from() })
    }

    @Test
    fun `an Error of one source leaves the others alone`() = runTest {
        val end = TitleSearch(listOf(source("a", "Solo Leveling"), FakeSource("b") { throw NoSuchMethodError() })).search("solo").last()
        assertEquals(listOf("Solo Leveling"), end.found.map { it.title })
        assertEquals(listOf("b"), end.failed.map { it.source })
    }

    @Test
    fun `a late card can show that two results were one`() = runTest {
        val states = TitleSearch(
            listOf(
                source("a", "Solo Leveling"),
                source("b", "Only I Level Up", wait = 10),
                FakeSource("c") { delay(20); listOf(card("c", "Na Honjaman Level Up", "Only I Level Up", "Solo Leveling")) },
            ),
        ).search("solo").toList()
        assertTrue(states.any { it.titles == listOf("Solo Leveling", "Only I Level Up") })
        val only = states.last().found.single()
        assertEquals("a/Solo Leveling", only.id)
        assertEquals("Solo Leveling", only.title)
        assertEquals(listOf("a", "b", "c"), only.from())
    }

    @Test
    fun `nearly the same title is only pointed out`() = runTest {
        val end = search("solo", source("a", "Solo Leveling"), source("b", "Solo Levelling", wait = 10), source("c", "Solo Leveling (Color)", wait = 20))
        assertEquals(listOf("Solo Leveling", "Solo Levelling", "Solo Leveling (Color)"), end.titles)
        assertEquals(listOf("b/Solo Levelling", "c/Solo Leveling (Color)"), end.found[0].maybeSame)
        assertTrue(end.found.all { it.places.size == 1 })
    }

    @Test
    fun `best match first, and what is on screen keeps its order`() = runTest {
        val states = TitleSearch(
            listOf(
                source("a", "Absolute", "Leveling Solo", "Solo Leveling 2"),
                source("b", "Solo Leveling", "Solo Leveling 3", "Zero", wait = 10),
            ),
        ).search("solo leveling").toList()
        assertEquals(listOf("Solo Leveling 2", "Leveling Solo", "Absolute"), states.first { it.found.isNotEmpty() }.titles)
        assertEquals(listOf("Solo Leveling", "Solo Leveling 2", "Solo Leveling 3", "Leveling Solo", "Absolute", "Zero"), states.last().titles)
    }

    @Test
    fun `a title nobody has is not here, with the official places`() = runTest {
        val states = TitleSearch(listOf(source("a", wait = 500)), FakeLookup(100) { listOf(soloLeveling, ragnarok) }).search("solo leveling").toList()
        // The last source may still have it, so nothing is said too early.
        assertTrue(states.dropLast(1).all { it.notHere.isEmpty() })
        val end = states.last()
        assertTrue(end.found.isEmpty())
        assertEquals(listOf(NotHere(soloLeveling), NotHere(ragnarok)), end.notHere)
        assertEquals("Tapas", end.notHere[0].title.places.single().name)
        assertEquals("Titles from Lookup", end.credit)
        assertEquals("Not available to download here", NotHere.MESSAGE)
    }

    @Test
    fun `a catalog that answers with chapters is not said to lack the series`() = runTest {
        val end = search("solo leveling", source("a", "Results for \"solo leveling\""), lookup = FakeLookup { listOf(soloLeveling) })
        assertEquals(1, end.found.size)
        assertTrue(end.notHere.isEmpty())
    }

    @Test
    fun `what a source has is never listed as not here`() = runTest {
        for (wait in listOf(0L, 100L)) {
            val end = search(
                "only i level up",
                source("a", "나 혼자만 레벨업", wait = 50),
                lookup = FakeLookup(wait) { listOf(soloLeveling, ragnarok, soloLeveling.copy(id = "2", places = emptyList())) },
            )
            assertEquals(listOf("나 혼자만 레벨업"), end.titles)
            assertEquals(soloLeveling, end.found[0].known)
            assertEquals(listOf(NotHere(ragnarok)), end.notHere)
        }
    }

    @Test
    fun `the lookup's names find a series kept under another one`() = runTest {
        val home = FakeSource("home") { if (it == "Na Honjaman Level Up") listOf(card("home", it)) else emptyList() }
        val down = FakeSource("down") { throw IOException() }
        val states = TitleSearch(listOf(home, down), FakeLookup(200) { listOf(soloLeveling) }).search("solo leveling").toList()
        assertEquals(listOf("solo leveling", "Na Honjaman Level Up"), home.asked)
        // Whoever did not answer is not asked again.
        assertEquals(1, down.asked.size)
        val end = states.last()
        assertEquals(listOf("Na Honjaman Level Up"), end.titles)
        assertEquals(soloLeveling, end.found[0].known)
        assertTrue(end.notHere.isEmpty())
        assertEquals(1, states.count { it.done })
    }

    @Test
    fun `one more round at most, with two names at most`() = runTest {
        val home = source("home")
        val end = search("only i level up", home, lookup = FakeLookup { listOf(soloLeveling, ragnarok) })
        assertEquals(listOf("only i level up", "Solo Leveling", "Na Honjaman Level Up"), home.asked)
        assertEquals("Solo Leveling", end.notHere.first().title.title)
    }

    @Test
    fun `no second round when the first found something`() = runTest {
        val home = source("home", "Solo Max")
        search("solo", home, lookup = FakeLookup { listOf(soloLeveling) })
        assertEquals(listOf("solo"), home.asked)
    }

    @Test
    fun `the second round ends at 12 seconds too`() = runTest {
        val home = FakeSource("home") { if (it == "solo leveling") emptyList() else awaitCancellation() }
        val end = search("solo leveling", home, lookup = FakeLookup(7_900) { listOf(soloLeveling) })
        assertEquals(12_000, currentTime)
        assertEquals(listOf("home"), end.failed.map { it.source })
        assertEquals(listOf(NotHere(soloLeveling)), end.notHere)
    }

    @Test
    fun `a spelling mistake still finds the title, and loose hits go when something fits`() = runTest {
        assertEquals(listOf("Solo Leveling"), search("solo levling", source("a"), lookup = FakeLookup { listOf(soloLeveling) }).notHere.map { it.title.title })
        val other = KnownTitle(id = "7", title = "Leveling Alone")
        assertEquals(listOf("Solo Leveling"), search("solo leveling", source("a"), lookup = FakeLookup { listOf(other, soloLeveling) }).notHere.map { it.title.title })
    }

    @Test
    fun `without a lookup nothing outside is asked, and a broken one costs nothing`() = runTest {
        val without = search("solo", source("a", "Solo Leveling"))
        assertNull(without.credit)
        assertTrue(without.notHere.isEmpty())
        val broken = search("solo", source("a", "Solo Leveling"), lookup = FakeLookup { throw SourceException(Problem.BUSY, "Lookup is busy") })
        assertEquals(listOf("Solo Leveling"), broken.titles)
        assertEquals(listOf(Failed(null, "Lookup", Problem.BUSY, "Lookup is busy")), broken.failed)
        assertNull(broken.credit)
        val slow = search("solo", source("a", "Solo Leveling"), lookup = FakeLookup(60_000) { emptyList() })
        assertEquals("No answer in time", slow.failed.single().message)
    }

    @Test
    fun `a slow screen gets the newest state and always the last`() = runTest {
        val sources = (1..4).map { source("s$it", "Solo $it", wait = it * 10L) }
        val seen = mutableListOf<SearchState>()
        TitleSearch(sources).search("solo").collect {
            seen += it
            delay(1_000)
        }
        assertTrue(seen.size < 5)
        assertEquals(4, seen.last().found.size)
        assertTrue(seen.last().done)
    }

    @Test
    fun `no sources at all is a finished search`() = runTest {
        assertEquals(SearchState("solo", done = true), search("solo"))
        assertNotNull(TitleSearch(emptyList()).search("solo").first())
    }

    @Test
    fun `answers arriving on many threads at once are all kept`() = runBlocking(Dispatchers.Default) {
        repeat(30) {
            val sources = (1..8).map { n -> FakeSource("s$n") { List(40) { i -> card("s$n", "Solo $i") } } }
            val end = TitleSearch(sources, FakeLookup { listOf(soloLeveling) }).search("solo").last()
            assertEquals(40, end.found.size)
            assertTrue(end.found.all { it.places.size == 8 })
            assertEquals(1, end.notHere.size)
        }
    }
}
