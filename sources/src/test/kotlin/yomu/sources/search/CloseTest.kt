package yomu.sources.search

import kotlin.test.Test
import kotlin.test.assertEquals

class CloseTest {
    private fun check(close: Close, title: String, vararg typed: String) {
        for (words in typed) assertEquals(close, Names("Something else", null, title).closeTo(Words(words)), words)
    }

    @Test
    fun `a letter that is missing, wrong, too many or in the wrong place is forgiven`() {
        check(Close.NEARLY, "Salt Tower", "towr", "towwer", "towar", "toewr", "salt towr")
        check(Close.NEARLY, "Pepper&Carrot", "peper", "pepper and carot")
        check(Close.NEARLY, "Omniscient Reader", "omnicient reder")
    }

    @Test
    fun `what the search finds anyway is no mistake`() {
        check(Close.EXACT, "Salt Tower", "salt tower", "salttower")
        check(Close.STARTS_WITH, "Salt Tower", "s", "Salt")
        check(Close.ALL_WORDS, "Salt Tower", "tower", "tow", "tower salt")
    }

    @Test
    fun `short words, numbers and other words are not guessed`() {
        check(Close.NO, "Salt Tower", "tpw", "zzebra moon", "power", "salt lake", "", "?")
        check(Close.NO, "Part 2", "part 3")
        check(Close.NO, "3rd Voice", "3nd voice")
    }
}
