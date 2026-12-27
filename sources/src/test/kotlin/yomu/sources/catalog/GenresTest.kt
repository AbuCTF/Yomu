package yomu.sources.catalog

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GenresTest {
    private fun read(vararg words: String) = Genres.read(words.toList())

    @Test
    fun `each genre has one name, however a site writes it`() {
        assertEquals(setOf("Sci-fi"), read("SF", "Si-fi", "Sci-fi", "science  fiction").genres)
        assertEquals(setOf("Slice of life"), read("Slice Of Life", "slice_of_life").genres)
        assertEquals(setOf("Demons", "School life", "Martial arts"), read("demon", "School Life", "Martial Arts").genres)
        assertEquals(setOf("Romance", "Comedy"), read("Romantic Comedy").genres)
        assertEquals("Boys’ love", Genres.nameOf("Shounen Ai"))
        assertEquals("Fantasy", Genres.nameOf("Fantasy"))
        assertEquals("Never heard of", Genres.nameOf("Never Heard Of"))
    }

    @Test
    fun `where it was drawn is no genre, and neither is how it is sold`() {
        val read = read("Manhwa", "Full Color", "Long Strip", "Action", "Webtoons")
        assertEquals(setOf("Action"), read.genres)
        assertEquals(Kind.MANHWA, read.kind)
        assertNull(read("Action").kind)
        assertNull(Genres.nameOf("Manga"))
        assertEquals(Kind.MANHUA, Genres.kindOf("Manhua"))
    }

    @Test
    fun `what isn't for children says so, and some of it is in no list at all`() {
        assertTrue(read("Action", "Mature").mature)
        assertEquals(setOf("Action"), read("Action", "Mature").genres)
        assertTrue(read("Gore").mature)
        assertFalse(read("Action", "Romance").mature)
        assertTrue(read("Action", "Lolicon").barred)
        assertNull(Genres.nameOf("Lolicon"))
        assertFalse(read("Action", "Ecchi").barred)
    }
}
