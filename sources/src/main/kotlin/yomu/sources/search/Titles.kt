package yomu.sources.search

import java.text.Normalizer

/** One title, prepared for comparing. Two titles are the same when their [key] is the same. */
internal class Title(val text: String) {
    private val spaced = fold(text)

    /** Without case, punctuation and spaces: "Re:ZERO" is "Re Zero", and Korean is often spaced differently from site to site. */
    val key: String = joined(spaced)
    val words: List<String> = spaced.split(' ').filter { it.isNotEmpty() }

    /** Every number in it, so that "Part 2" and "Part 3" are never taken for a spelling mistake. */
    val numbers: List<String> = Regex("\\p{Nd}+").findAll(spaced).map { it.value }.toList() + words.filter { it in ROMAN }

    /** "Solo Leveling (Official)" without its last bracket, or null when there is nothing left or nothing to cut. */
    val withoutBracket: String? =
        text.trim().replace(BRACKET, "").takeIf { it != text.trim() }?.let { joined(fold(it)) }?.ifEmpty { null }

    private companion object {
        val BRACKET = Regex("""\s*[(\[（【][^()\[\]（）【】]*[)\]）】]$""")

        // Without i, v and x, which are far more often words or letters.
        val ROMAN = setOf("ii", "iii", "iv", "vi", "vii", "viii", "ix")
    }
}

internal fun titleKey(text: String): String = Title(text).key

/** Two numbers stay apart: "Part 1.5" is not "Part 15". */
private fun joined(words: String) = words.replace(GAPS, "")
private val GAPS = Regex("(?<!\\p{Nd}) | (?!\\p{Nd})")

/** Small letters, whole words with one space between them, no punctuation. Letters of every script stay. */
private fun fold(text: String): String {
    val plain = Normalizer.normalize(text.filterNot { it in APOSTROPHES }.replace(THOUSANDS, ""), Normalizer.Form.NFKC).lowercase()
    val out = StringBuilder(plain.length)
    var latin = false
    var at = 0
    while (at < plain.length) {
        val letter = plain.codePointAt(at)
        at += Character.charCount(letter)
        when (Character.getType(letter).toByte()) {
            // Invisible joiners. They do not end a word.
            Character.FORMAT -> continue
            Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK -> {
                // An accent on a Latin letter goes: "Shōnen" and "Shonen" are both in use. In Thai or Hindi a mark is a vowel.
                if (!latin && letter !in VARIATION_SELECTORS && out.isNotEmpty()) out.appendCodePoint(letter)
                continue
            }
        }
        latin = letter < 0x80 || Character.UnicodeScript.of(letter) == Character.UnicodeScript.LATIN
        when {
            letter == '&'.code -> out.append(" and ")
            letter == '×'.code -> out.append('x')
            !Character.isLetterOrDigit(letter) -> out.append(' ')
            latin && letter >= 0x80 -> {
                val bare = Normalizer.normalize(String(Character.toChars(letter)), Normalizer.Form.NFD)
                out.append(bare.filter { it.isLetterOrDigit() })
            }
            else -> out.appendCodePoint(letter)
        }
    }
    val folded = out.toString().trim().replace(SPACES, " ")
    // A title made of signs only ("+ +") still has to equal itself and nothing else.
    return folded.ifEmpty { plain.trim() }
}

private const val APOSTROPHES = "'\u2019\u2018\u02BC\u00B4`"
private val SPACES = Regex(" +")

/** The comma in "10,000", which is also written "10000". */
private val THOUSANDS = Regex("(?<=\\p{Nd}),(?=\\p{Nd}{3}(?!\\p{Nd}))")
private val VARIATION_SELECTORS = 0xFE00..0xFE0F

/** How well a title answers what was typed. Best first. */
internal enum class Fit { EXACT, STARTS_WITH, ALL_WORDS, REST }

internal fun fit(typed: Title, name: Title): Fit = when {
    name.key == typed.key -> Fit.EXACT
    name.key.startsWith(typed.key) -> Fit.STARTS_WITH
    // Korean, Japanese and Chinese words run on, so there a word may sit anywhere in the title.
    typed.words.all { word -> name.words.any { it.startsWith(word) } || (word.any { it.code > 0x2E7F } && word in name.key) } -> Fit.ALL_WORDS
    else -> Fit.REST
}

/** Close enough to say "possibly the same", never enough to join two series. A longer title is a sequel or a spin-off, not a match. */
internal fun mayBeSame(a: Title, b: Title): Boolean {
    if (a.numbers != b.numbers) return false
    if (a.withoutBracket == b.key || b.withoutBracket == a.key || (a.withoutBracket != null && a.withoutBracket == b.withoutBracket)) return true
    val shorter = minOf(a.key.length, b.key.length)
    val allowed = if (shorter < 8) 0 else if (shorter < 16) 1 else 2
    return allowed > 0 && kotlin.math.abs(a.key.length - b.key.length) <= allowed && distance(a.key, b.key, allowed) <= allowed
}

/** Letters to change to get from one to the other. Stops counting past [limit]. */
private fun distance(a: String, b: String, limit: Int): Int {
    var above = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
        val row = IntArray(b.length + 1)
        row[0] = i
        for (j in 1..b.length) {
            row[j] = minOf(row[j - 1] + 1, above[j] + 1, above[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        }
        if (row.min() > limit) return limit + 1
        above = row
    }
    return above[b.length]
}
