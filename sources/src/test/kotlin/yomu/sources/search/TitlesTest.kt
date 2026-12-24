package yomu.sources.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class TitlesTest {
    private fun same(a: String, b: String) = assertEquals(titleKey(a), titleKey(b), "$a / $b")
    private fun different(a: String, b: String) = assertNotEquals(titleKey(a), titleKey(b), "$a / $b")

    @Test
    fun `case, punctuation, spacing and width do not matter`() {
        same("Solo Leveling", "  SOLO   leveling ")
        same("Re:ZERO -Starting Life-", "Re Zero: Starting Life")
        same("Omniscient Reader's Viewpoint", "Omniscient Reader\u2019s Viewpoint")
        same("ＳＯＬＯ Leveling", "Solo Leveling")
        same("Pepper&Carrot", "Pepper and Carrot")
        same("Hunter × Hunter", "Hunter x Hunter")
        same("Shōnen Pokémon", "Shonen Poke\u0301mon")
        same("Solo\u200B Leveling\uFE0F", "Solo Leveling")
        same("Ranma ½", "Ranma 1/2")
    }

    @Test
    fun `numbers that stand apart stay apart`() {
        different("Part 1.5", "Part 15")
        different("Area 51 2", "Area 512")
        same("Part 1.5", "part 1-5")
        same("Part 2", "Part2")
        same("Ranma ½", "Ranma 1/2")
        same("The 10,000 Year Dungeon", "The 10000 Year Dungeon")
        different("Part 1,5", "Part 15")
        assertFalse(mayBeSame(Title("Part 1.5 (Official)"), Title("Part 15")))
        assertTrue(mayBeSame(Title("Part 1.5 (Official)"), Title("Part 1.5")))
    }

    @Test
    fun `letters of other scripts stay`() {
        assertEquals("나혼자만레벨업", titleKey("나 혼자만 레벨업"))
        same("나 혼자만 레벨업", "나혼자만 레벨업")
        // The same word written as separate jamo, as macOS file names are.
        same("나 혼자만", java.text.Normalizer.normalize("나 혼자만", java.text.Normalizer.Form.NFD))
        assertEquals("俺だけレベルアップな件", titleKey("俺だけレベルアップな件"))
        same("ﾚﾍﾞﾙｱｯﾌﾟ", "レベルアップ")
        different("ハ", "バ")
        different("ビ", "ピ")
        different("나 혼자만 레벨업", "나 혼자만 레벨다운")
        different("ที่", "ที")
        same("Магическая Битва", "магическая битва")
    }

    @Test
    fun `sequels and spin-offs are other titles`() {
        different("Solo Leveling", "Solo Leveling: Ragnarok")
        different("Tokyo Ghoul", "Tokyo Ghoul:re")
        different("Overlord II", "Overlord III")
    }

    @Test
    fun `a title of signs only equals itself and nothing else`() {
        same("+ +", "++")
        different("+ +", "- -")
        assertEquals("", titleKey("   "))
    }

    @Test
    fun `possibly the same is for spelling and brackets, not for numbers or longer titles`() {
        fun alike(a: String, b: String) = mayBeSame(Title(a), Title(b)) && mayBeSame(Title(b), Title(a))
        assertTrue(alike("Solo Leveling", "Solo Levelling"))
        assertTrue(alike("Solo Leveling", "Solo Leveling (Official)"))
        assertTrue(alike("Solo Leveling [Color]", "Solo Leveling (B&W)"))
        assertTrue(alike("나 혼자만 레벨업", "나 혼자만 레벨업 (완결)"))
        assertFalse(alike("Solo Leveling", "Solo Leveling: Ragnarok"))
        assertFalse(alike("The Boxer Part 2", "The Boxer Part 3"))
        assertFalse(alike("Solo Leveling", "Solo Leveling 2"))
        assertFalse(alike("Solo Leveling", "Solo Leveling (Season 2)"))
        assertFalse(alike("Overlord Saga II", "Overlord Saga III"))
        assertFalse(alike("Bleach", "Breach"))
        assertFalse(alike("(One)", "(Two)"))
    }

    @Test
    fun `fit goes from the exact title to loose hits`() {
        fun fit(typed: String, name: String) = fit(Title(typed), Title(name))
        assertEquals(Fit.EXACT, fit("solo leveling", "Solo Leveling"))
        assertEquals(Fit.STARTS_WITH, fit("solo lev", "Solo Leveling"))
        assertEquals(Fit.ALL_WORDS, fit("leveling solo", "Solo Leveling"))
        assertEquals(Fit.ALL_WORDS, fit("레벨업", "나 혼자만레벨업"))
        assertEquals(Fit.REST, fit("solo", "Absolute Solitude"))
    }
}
