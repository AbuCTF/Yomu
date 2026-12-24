package yomu.comic

/** Orders names the way a person would: chapter 2 before chapter 10, big and small letters alike. */
object NaturalOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            if (a[i].isAsciiDigit() && b[j].isAsciiDigit()) {
                val endA = a.endOfDigits(i)
                val endB = b.endOfDigits(j)
                val startA = a.skipZeros(i, endA)
                val startB = b.skipZeros(j, endB)
                if (endA - startA != endB - startB) return (endA - startA) - (endB - startB)
                for (k in 0 until endA - startA) {
                    if (a[startA + k] != b[startB + k]) return a[startA + k] - b[startB + k]
                }
                i = endA
                j = endB
            } else {
                val x = a[i].lowercaseChar()
                val y = b[j].lowercaseChar()
                if (x != y) return x - y
                i++
                j++
            }
        }
        val rest = (a.length - i) - (b.length - j)
        return if (rest != 0) rest else a.compareTo(b)
    }

    private fun Char.isAsciiDigit() = this in '0'..'9'

    private fun String.endOfDigits(from: Int): Int {
        var at = from
        while (at < length && this[at].isAsciiDigit()) at++
        return at
    }

    private fun String.skipZeros(from: Int, end: Int): Int {
        var at = from
        while (at < end - 1 && this[at] == '0') at++
        return at
    }
}

/**
 * What the name of a file or a folder says about the chapter in it. Null means the name doesn't say.
 *
 * Numbers are text, because 10.1 and 10.10 are two chapters. The zeros in front are gone: 044 is 44.
 */
data class ChapterName(
    val series: String? = null,
    val volume: String? = null,
    val number: String? = null,
    val title: String? = null,
    /** Written as "Group_Chapter 12", as Mihon does it. What looks like the series may be who translated it. */
    val byGroup: Boolean = false,
)

private const val NUMBER = """(\d{1,5}(?:\.\d{1,3})?)"""
private val CHAPTER = Regex("""(?i)(?<![\p{L}\d])(?:(?:chapters?|chap|ch|episode|ep|issue)[\s._-]{0,3}|[ce](?=\d)|#\s?)$NUMBER(?!\d)""")
private val CHAPTER_CJK = Regex("""(?:第|제)?\s*$NUMBER\s*(?:話|话|章|화|회)""")
private val VOLUME = Regex("""(?i)(?<![\p{L}\d])(?:volume|vol|v|season|s)[\s._-]{0,3}$NUMBER(?!\d)""")
private val VOLUME_CJK = Regex("""第?\s*$NUMBER\s*[巻卷권]""")
private val NUMBER_FIRST = Regex("""^$NUMBER(?:\s*[-–—:.]\s*|\s+)(\D.*)$""")
private val NUMBER_LAST = Regex("""^(.*\D)[\s\-–—_]+$NUMBER$""")
private val NUMBER_ONLY = Regex("""^$NUMBER$""")
private val BRACKETS = Regex("""\[[^\[\]]*]|\([^()]*\)|\{[^{}]*\}""")
private val SPACES = Regex("""\s+""")
private val GROUP_FIRST = Regex("""(?i)^[^_]+_(?:chapters?|chap|ch|episode|ep|volume|vol|season)[. ]""")

fun readChapterName(name: String): ChapterName {
    val whole = name.withoutComicEnding().replace('_', ' ').replace(SPACES, " ").trim()

    val volumeAt = VOLUME.find(whole) ?: VOLUME_CJK.find(whole)
    val volume = volumeAt?.groupValues?.get(1)?.let(::numberLabel)
    val rest = if (volumeAt == null) whole else whole.replaceRange(volumeAt.range, " | ")

    val chapterAt = CHAPTER.find(rest) ?: CHAPTER_CJK.find(rest)
    if (chapterAt != null) {
        return ChapterName(
            series = rest.substring(0, chapterAt.range.first).asTitle(),
            volume = volume,
            number = numberLabel(chapterAt.groupValues[1]),
            title = rest.substring(chapterAt.range.last + 1).asTitle(),
            byGroup = GROUP_FIRST.containsMatchIn(name),
        )
    }

    val plain = rest.replace(BRACKETS, " ").replace(SPACES, " ").trim()
    if (volumeAt != null) {
        val (before, after) = plain.split("|", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        return ChapterName(series = before.asTitle(), volume = volume, title = after.asTitle())
    }
    NUMBER_ONLY.find(plain)?.let { return ChapterName(number = numberLabel(it.groupValues[1])) }
    NUMBER_FIRST.find(plain)?.let { return ChapterName(number = numberLabel(it.groupValues[1]), title = it.groupValues[2].asTitle()) }
    NUMBER_LAST.find(plain)?.let { return ChapterName(series = it.groupValues[1].asTitle(), number = numberLabel(it.groupValues[2])) }
    return ChapterName(title = plain.asTitle())
}

/** A readable series name from a folder name: without the brackets that groups and dates leave behind. */
fun readSeriesName(folder: String): String =
    folder.replace('_', ' ').replace(BRACKETS, " ").replace(SPACES, " ").trim().ifEmpty { folder.trim() }

/** The same series under small differences in writing: "The Lantern  Courier" and "the lantern courier". */
fun seriesKey(title: String): String =
    title.lowercase().map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("").replace(SPACES, " ").trim().ifEmpty { title }

/** "044" is "44", "0" stays "0", "10.10" stays as it is. */
fun numberLabel(number: String): String = number.trimStart('0').let { if (it.isEmpty() || it.startsWith('.')) "0$it" else it }

/** Orders chapter numbers: 9, 10, 10.1, 10.5, 11. What isn't a number comes last. */
object NumberOrder : Comparator<String?> {
    override fun compare(a: String?, b: String?): Int {
        val x = a?.toBigDecimalOrNull()
        val y = b?.toBigDecimalOrNull()
        if (x == null || y == null) return (if (x == null) 1 else 0) - (if (y == null) 1 else 0)
        return x.compareTo(y).takeIf { it != 0 } ?: NaturalOrder.compare(a, b)
    }
}

private fun String.asTitle(): String? {
    val clean = replace(BRACKETS, " ").replace("|", " ").replace(SPACES, " ")
        .trim { it.isWhitespace() || it in "-–—:.,_~|" }
        .trimEnd('(', '[', '{').trimStart(')', ']', '}').trim()
    return clean.ifEmpty { null }
}

private val COMIC_ENDINGS = setOf("cbz", "zip", "cbr", "rar", "cb7", "7z", "cbt", "tar")
private val IMAGE_ENDINGS = setOf("jpg", "jpeg", "jpe", "jfif", "png", "webp", "gif", "avif")

fun String.ending(): String = substringAfterLast('.', "").lowercase()
fun String.withoutComicEnding(): String = if (ending() in COMIC_ENDINGS) substringBeforeLast('.') else this

/** Yomu reads these. */
fun isComicFile(name: String): Boolean = name.ending() in setOf("cbz", "zip") && !name.isHidden()

/** Comic files that Yomu knows but can't read, so it can say so. */
fun isOtherComicFile(name: String): Boolean = name.ending() in setOf("cbr", "rar", "cb7", "7z", "cbt")

fun isImageFile(name: String): Boolean = name.ending() in IMAGE_ENDINGS && !name.isHidden()

/** Leftovers of macOS and Windows that sit between the pages. */
private fun String.isHidden() = startsWith("__MACOSX/") || contains("/__MACOSX/") || substringAfterLast('/').startsWith(".")
