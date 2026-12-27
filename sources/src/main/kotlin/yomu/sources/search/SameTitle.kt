package yomu.sources.search

import yomu.source.SeriesCard

/**
 * Finds one comic again, of which nothing but its [title] is known. Nobody looks at the answer before it counts, so a title that is only
 * nearly the same isn't enough: "Salt Tower 2" is another comic, and so is "Salt Tower (Novel)".
 */
class SameTitle(val title: String) {
    /** The same for all titles that mean this comic. */
    val key: String = titleKey(plain(title))

    /**
     * What to ask a source for, one after the other until it has something. Many sites look for exactly these letters, and write another kind of
     * apostrophe or dash than somebody else does. So the second question is the longest piece without any of them.
     */
    val questions: List<String> = plain(title).let { whole ->
        val piece = whole.split(SIGNS).map { it.trim() }.maxByOrNull { it.length }?.takeIf { it != whole && it.length >= 5 }
        listOfNotNull(whole, piece)
    }

    /** The first one that is called like this comic. Its main title counts before the other names it has. */
    fun among(cards: List<SeriesCard>): SeriesCard? = if (key.isEmpty()) null else cards.firstOrNull { isNamed(it.title) } ?: cards.firstOrNull { card -> card.otherTitles.any(::isNamed) }

    fun isNamed(name: String): Boolean = key.isNotEmpty() && titleKey(plain(name)) == key

    private companion object {
        val BRACKET = Regex("""\s*[(\[（【]([^()\[\]（）【】]*)[)\]）】]\s*$""")

        /** They say which edition it is, and not which comic. */
        val EDITIONS = setOf("official", "manhwa", "manga", "manhua", "webtoon", "comic", "color", "colored", "colour", "coloured", "full", "english", "en", "eng", "hd", "uncensored", "digital", "version", "ver")

        /** A word with an apostrophe in it goes as a whole, or half of it would be left. */
        val SIGNS = Regex("""\S*['’‘`´]\S*|[^\p{L}\p{M}\p{N}\s]+""")

        /** Without a last bracket that is only about the edition. */
        fun plain(name: String): String {
            val bracket = BRACKET.find(name) ?: return name.trim()
            val words = Title(bracket.groupValues[1]).words
            return if (bracket.range.first > 0 && words.all { it in EDITIONS }) name.removeRange(bracket.range).trim() else name.trim()
        }
    }
}
