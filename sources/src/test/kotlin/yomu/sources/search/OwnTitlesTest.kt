package yomu.sources.search

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking

class OwnTitlesTest {
    private val tapas = OfficialPlace("Tapas", "https://tapas.io/series/one", "en")
    private val webtoon = OfficialPlace("WEBTOON", "https://www.webtoons.com/en/one", "en")
    private val solo = KnownTitle("yomu:sololeveling", "Solo Leveling", otherTitles = listOf("나 혼자만 레벨업"), places = listOf(tapas))
    private val tower = KnownTitle("yomu:towerofgod", "Tower of God", kind = TitleKind.MANHWA, places = listOf(webtoon))

    private class Service(private val answer: () -> List<KnownTitle>) : TitleLookup {
        override val name = "Service"
        override val credit = "From the service"
        override suspend fun find(words: String) = answer()
    }

    private fun find(words: String, service: TitleLookup? = null) = runBlocking { OwnTitles(service) { listOf(solo, tower) }.find(words) }

    @Test
    fun `a title is found under each of its names, without asking anybody`() {
        assertEquals(listOf(solo), find("solo lev"))
        assertEquals(listOf(solo), find("레벨업"))
        assertEquals(listOf(tower), find("god tower"))
        assertTrue(find("nothing like it").isEmpty())
        assertTrue(find(" ").isEmpty())
    }

    @Test
    fun `what the service knows about the same title is added to it, and the rest comes after`() {
        val same = KnownTitle("7", "Solo Leveling", original = "나 혼자만 레벨업", romanized = "Na Honjaman Level Up", places = listOf(tapas, webtoon), webUrl = "https://service.example/7")
        val other = KnownTitle("8", "Solo Leveling: Ragnarok")
        val found = find("solo leveling", Service { listOf(other, same) })
        assertEquals(listOf("yomu:sololeveling", "8"), found.map { it.id })
        assertEquals(listOf(tapas, webtoon), found[0].places)
        assertEquals("나 혼자만 레벨업", found[0].original)
        assertEquals("Na Honjaman Level Up", found[0].romanized, "a server may have it under this name")
        assertFalse(OwnTitles.isOwn(found[0]), "the service has to be credited")
        assertTrue(OwnTitles.isOwn(find("solo leveling").single()))
    }

    @Test
    fun `two series with the same name stay two`() {
        val manga = KnownTitle("7", "Tower of God", kind = TitleKind.MANGA)
        val first = KnownTitle("8", "Tower of God", kind = TitleKind.MANHWA, romanized = "Sinui Tap")
        val second = KnownTitle("9", "Tower of God", kind = TitleKind.MANHWA)
        val found = find("tower of god", Service { listOf(manga, first, second) })
        assertEquals(listOf("yomu:towerofgod", "7", "9"), found.map { it.id })
        assertEquals("Sinui Tap", found[0].romanized)
    }

    @Test
    fun `a service that never answers doesn't keep the list's own answer`() {
        val silent = object : TitleLookup {
            override val name = "Service"
            override val credit = ""
            override suspend fun find(words: String): List<KnownTitle> = awaitCancellation()
        }
        assertEquals(listOf(tower), runBlocking { OwnTitles(silent, patience = 50) { listOf(solo, tower) }.find("tower of god") })
    }

    @Test
    fun `a service that is down only counts when the list has no answer`() {
        val down = Service { throw IOException("off") }
        assertEquals(listOf(tower), find("tower of god", down))
        assertFailsWith<IOException> { find("something else", down) }
    }
}
