package yomu.sources.search

/** How well somebody's words fit a title, the best first. */
enum class Close {
    EXACT,
    STARTS_WITH,

    /** Each of the words begins one of the title. */
    ALL_WORDS,

    /** With a letter or two forgiven in one or more of them. */
    NEARLY,
    NO,
}

/** All the names of one comic, made ready so that they can be compared at every letter that somebody types. */
class Names(vararg names: String?) {
    private val titles = names.filterNotNull().distinct().map(::Title).filter { it.words.isNotEmpty() }

    /**
     * Whether [words] mean this comic. A short word has to be right, and so does every number, because "Part 2" is no spelling
     * mistake of "Part 3".
     */
    fun closeTo(words: Words): Close {
        val typed = words.title
        if (typed.words.isEmpty() || titles.isEmpty()) return Close.NO
        return when (titles.minOf { fit(typed, it) }) {
            Fit.EXACT -> Close.EXACT
            Fit.STARTS_WITH -> Close.STARTS_WITH
            Fit.ALL_WORDS -> Close.ALL_WORDS
            Fit.REST -> if (titles.any { title -> typed.words.all { word -> title.words.any { nearly(word, it) } } }) Close.NEARLY else Close.NO
        }
    }
}

/** What somebody has typed. */
class Words(typed: String) {
    internal val title = Title(typed)
}

/** [typed] is the beginning of [word], or would be with a letter more, less, changed, or two of them the other way round. */
private fun nearly(typed: String, word: String): Boolean {
    if (word.startsWith(typed)) return true
    val allowed = if (typed.any(Char::isDigit) || typed.length < 4) 0 else if (typed.length < 8) 1 else 2
    // Nearly everybody has the first letter right. Without it "moon" would find "noon", and half of the list with it.
    if (allowed == 0 || typed[0] != word[0] || word.length < typed.length - allowed) return false
    return (typed.length - allowed..minOf(typed.length + allowed, word.length)).any { mistakes(typed, word.take(it)) <= allowed }
}

private fun mistakes(a: String, b: String): Int {
    val rows = Array(a.length + 1) { i -> IntArray(b.length + 1) { j -> if (i == 0) j else if (j == 0) i else 0 } }
    for (i in 1..a.length) for (j in 1..b.length) {
        val same = if (a[i - 1] == b[j - 1]) 0 else 1
        rows[i][j] = minOf(rows[i - 1][j] + 1, rows[i][j - 1] + 1, rows[i - 1][j - 1] + same)
        if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) rows[i][j] = minOf(rows[i][j], rows[i - 2][j - 2] + 1)
    }
    return rows[a.length][b.length]
}
