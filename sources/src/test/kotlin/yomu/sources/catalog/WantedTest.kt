package yomu.sources.catalog

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import yomu.source.SeriesKey

class WantedTest {
    private val now = Instant.parse("2026-12-27T12:00:00Z")

    private fun comic(title: String, source: String = "mgeko", chapters: Int? = 50, days: Long? = 1, stand: Stand? = Stand.GOES_ON, kind: Kind? = Kind.MANHWA, genres: Set<String> = emptySet(), mature: Boolean = false, rating: Float? = 7f, rank: Long = 0) =
        Entry(SeriesKey(source, title.lowercase().replace(' ', '-')), title, null, chapters, newest = days?.let { now - Duration.ofDays(it) }, stand = stand, kind = kind, genres = genres, mature = mature, rating = rating, rank = rank)

    private val list = listOf(
        comic("Tower Cook", genres = setOf("Action", "Cooking"), days = 3, chapters = 20, rating = 9f),
        comic("Moon Office", genres = setOf("Romance", "Comedy"), days = 1, stand = Stand.FINISHED, chapters = 120),
        comic("Solo Swordmaster", source = "asurascans", genres = setOf("Action", "Fantasy"), days = 2, kind = Kind.MANHUA, rating = null),
        comic("Grim Streets", genres = setOf("Action", "Gore"), mature = true, days = 0),
        comic("Old Legend", source = "thunderscans", genres = setOf("Action", "Romance"), days = null, stand = Stand.ENDED_EARLY, chapters = null, rank = 5),
        comic("Older Legend", source = "thunderscans", days = null, stand = null, rank = 4),
    )

    private fun find(wanted: Wanted, own: Own = Own()) = list.fitting(wanted, own).map { it.entry.title }

    @Test
    fun `everything is there to begin with, but not what isn't for children`() {
        assertEquals(listOf("Moon Office", "Solo Swordmaster", "Tower Cook", "Old Legend", "Older Legend"), find(Wanted()))
        assertEquals("Grim Streets", find(Wanted(showsMature = true)).first())
    }

    @Test
    fun `each way of choosing leaves only what fits`() {
        assertEquals(listOf("Old Legend", "Older Legend"), find(Wanted(partners = setOf("thunderscans"))))
        assertEquals(5, find(Wanted(partners = setOf("thunderscans", "asurascans", "mgeko"))).size)
        assertEquals(listOf("Solo Swordmaster", "Tower Cook", "Old Legend"), find(Wanted(with = setOf("Action"))))
        assertEquals(listOf("Old Legend"), find(Wanted(with = setOf("Action", "Romance"))))
        assertEquals(listOf("Solo Swordmaster", "Tower Cook"), find(Wanted(with = setOf("Action"), without = setOf("Romance"))))
        assertEquals(listOf("Solo Swordmaster"), find(Wanted(kinds = setOf(Kind.MANHUA))))
        assertEquals(listOf("Moon Office"), find(Wanted(finished = true)))
        // Where the site says nothing, nobody can promise more of it.
        assertEquals(listOf("Solo Swordmaster", "Tower Cook", "Old Legend"), find(Wanted(finished = false)))
        assertEquals(listOf("Tower Cook"), find(Wanted(length = Length.SHORT)))
        assertEquals(listOf("Moon Office"), find(Wanted(length = Length.LONG)))
    }

    @Test
    fun `what is in the library can be left out, also when it came from elsewhere`() {
        val own = Own(setOf(SeriesKey("mgeko", "moon-office")), listOf("SOLO Swordmaster!"))
        assertEquals(5, find(Wanted(), own).size)
        assertEquals(listOf("Tower Cook", "Old Legend", "Older Legend"), find(Wanted(hidesOwn = true), own))
    }

    @Test
    fun `it can be put in order in four ways, and what a site doesn't say comes last`() {
        assertEquals(listOf("Tower Cook", "Moon Office", "Older Legend", "Old Legend", "Solo Swordmaster"), find(Wanted(order = Order.BEST)))
        assertEquals("Moon Office", find(Wanted(order = Order.LONGEST)).first())
        assertEquals("Old Legend", find(Wanted(order = Order.LONGEST)).last())
        assertEquals(find(Wanted()).sorted(), find(Wanted(order = Order.NAME)))
    }

    @Test
    fun `words forgive a spelling mistake, but not when something fits as it is`() {
        assertEquals(listOf("Solo Swordmaster"), find(Wanted(words = "sowrdmaster")))
        assertEquals(listOf("Old Legend", "Older Legend"), find(Wanted(words = "old legend")))
        assertEquals(listOf("Tower Cook"), find(Wanted(words = "cook")))
        assertEquals(emptyList(), find(Wanted(words = "nothing like it")))
        // The one that is called just that is first, whatever the order says.
        assertEquals("Older Legend", find(Wanted(words = "older legend", order = Order.NAME)).first())
    }

    @Test
    fun `a comic that two partners have is there once, with the one that has more of it`() {
        val two = listOf(comic("Same Hero", "asurascans", chapters = 71), comic("Same hero!", "mgeko", chapters = 90), comic("Same Hero", "thunderscans", chapters = 13), comic("Other", days = 0))
        val found = two.fitting(Wanted())
        assertEquals(listOf("Other", "Same hero!"), found.map { it.entry.title })
        assertEquals(listOf("mgeko", "asurascans", "thunderscans"), found.last().all.map { it.key.source })
        assertEquals(listOf("asurascans"), two.fitting(Wanted(partners = setOf("asurascans"))).flatMap { one -> one.all.map { it.key.source } })
    }

    @Test
    fun `two comics of one partner stay two, also if they are called the same`() {
        val same = listOf(comic("Return", chapters = 50).copy(key = SeriesKey("mgeko", "return-1")), comic("The Other"), comic("Return", chapters = 20).copy(key = SeriesKey("mgeko", "return-2")), comic("Return", source = "asurascans", chapters = 30))
        val found = same.fitting(Wanted(order = Order.LONGEST))
        assertEquals(listOf("return-1", "the-other", "return-2"), found.map { it.entry.key.series })
        assertEquals(listOf("asurascans"), found.first().others.map { it.key.source })
        assertEquals(2, same.fitting(Wanted(words = "return")).size)
    }

    @Test
    fun `a comic that several partners have stands where its newest chapter and its rating belong`() {
        val some = listOf(comic("Hero", chapters = 120, days = 40, rating = null), comic("Hero", source = "asurascans", chapters = 100, days = 0, rating = 9.8f), comic("Other", days = 1, rating = 9f))
        for (order in listOf(Order.NEWEST, Order.BEST)) {
            val (first, second) = some.fitting(Wanted(order = order))
            assertEquals(listOf("Hero", "Other"), listOf(first.entry.title, second.entry.title))
            assertEquals(Triple(120, now, 9.8f), first.entry.run { Triple(chapters, newest, rating) })
            assertEquals(SeriesKey("mgeko", "hero"), first.entry.key)
        }
    }

    @Test
    fun `one tap wants a genre, the next one doesn't, and the third doesn't care`() {
        val once = Wanted().turned("Action")
        assertEquals(setOf("Action"), once.with)
        val twice = once.turned("Action")
        assertTrue(twice.with.isEmpty())
        assertEquals(setOf("Action"), twice.without)
        assertEquals(Wanted(), twice.turned("Action"))
        assertEquals(3, Wanted(with = setOf("Action"), finished = true, hidesOwn = true, words = "x", order = Order.NAME, partners = setOf("mgeko")).count)
    }

    @Test
    fun `the genres to choose from are those that many comics have`() {
        assertEquals(listOf("Action" to 4, "Romance" to 2), list.genres(least = 2))
        assertEquals("Action", list.genres(least = 1).first().first)
        assertFalse(list.genres(least = 1).any { it.first == "Lolicon" })
    }

    @Test
    fun `a genre leads somewhere only if there is a comic of it for whoever taps it`() {
        val state = Catalog.State(list, emptyList(), setOf(SeriesKey("mgeko", "gone")))
        assertTrue(state.has("Cooking"))
        assertFalse(state.has("Sports"))
        assertFalse(state.has("Gore"))
        assertTrue(state.has("Gore", mature = true))
        assertEquals("Tower Cook", state[SeriesKey("mgeko", "tower-cook")]?.title)
        assertTrue(state.isBarred(SeriesKey("mgeko", "gone")))
        assertFalse(state.isBarred(SeriesKey("mgeko", "tower-cook")))
    }

    @Test
    fun `similar comics share what is rare, and none of them is the comic itself or in the library`() {
        val many = List(40) { comic("Filler $it", genres = setOf("Action", "Fantasy")) } + listOf(
            comic("Tower Chef", genres = setOf("Action", "Cooking", "Fantasy")),
            comic("Kitchen Queen", genres = setOf("Cooking", "Romance")),
            comic("Tower Cook", "asurascans", genres = setOf("Action", "Cooking", "Fantasy")),
            comic("Dungeon Kitchen", genres = setOf("Action", "Cooking", "Fantasy")),
            comic("Grim Kitchen", genres = setOf("Action", "Cooking", "Fantasy"), mature = true),
        )
        val own = Own(titles = listOf("Dungeon Kitchen"))
        val found = many.similarTo("Tower Cook", setOf("Action", "Cooking", "Fantasy"), own = own, most = 5).map { it.title }
        assertEquals("Tower Chef", found.first())
        assertEquals(5, found.size)
        assertFalse(found.any { it in setOf("Tower Cook", "Dungeon Kitchen", "Grim Kitchen", "Kitchen Queen") })
        assertEquals(emptyList(), many.similarTo("Tower Cook", emptySet()))
        assertEquals(emptyList(), many.similarTo("Tower Cook", setOf("Never heard of")))
    }
}
