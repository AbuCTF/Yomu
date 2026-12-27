package yomu.sources.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import yomu.source.SeriesCard
import yomu.source.SeriesKey

class SameTitleTest {
    private fun card(title: String, vararg others: String) = SeriesCard(SeriesKey("shelf", title), title, others.toList())

    @Test
    fun `a title is the same under small differences in writing`() {
        for ((one, other) in listOf("Salt Tower" to "salt  tower!", "The Lantern Courier's Road" to "The Lantern Courier’s Road", "Salt Tower" to "Salt Tower (Official)", "Salt Tower [Manhwa]" to "Salt Tower")) {
            assertTrue(SameTitle(one).isNamed(other), "$one, $other")
            assertTrue(SameTitle(other).isNamed(one), "$other, $one")
        }
    }

    @Test
    fun `a sequel, a novel and a title that is only close are other comics`() {
        for ((one, other) in listOf("Salt Tower" to "Salt Tower 2", "Salt Tower" to "Salt Tower (Novel)", "Salt Tower" to "Salt Towers", "Salt Tower" to "Salt Tower: Side Story", "Salt Tower (2)" to "Salt Tower", "" to "", "()" to "")) {
            assertFalse(SameTitle(one).isNamed(other), "$one, $other")
            assertFalse(SameTitle(other).isNamed(one), "$other, $one")
        }
    }

    @Test
    fun `the main title counts before the other names`() {
        val cards = listOf(card("The Tower"), card("Another One", "Salt Tower"), card("Salt Tower"))
        assertEquals("Salt Tower", SameTitle("Salt Tower").among(cards)?.title)
        assertEquals("Another One", SameTitle("Salt Tower").among(cards.dropLast(1))?.title)
        assertEquals(null, SameTitle("Salt Tower").among(listOf(card("The Tower"))))
    }

    @Test
    fun `a title with signs in it has a second question without them`() {
        assertEquals(listOf("Salt Tower"), SameTitle("Salt Tower (Official)").questions)
        assertEquals(listOf("I'm the Max-Level Lamplighter", "Level Lamplighter"), SameTitle("I'm the Max-Level Lamplighter").questions)
        assertEquals(listOf("Lantern: The Long Road Home", "The Long Road Home"), SameTitle("Lantern: The Long Road Home").questions)
        assertEquals(listOf("Re: No"), SameTitle("Re: No").questions)
    }
}
