package io.github.abuctf.yomu.library

import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.PageNotes
import io.github.abuctf.yomu.data.PageTrouble
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.low
import io.github.abuctf.yomu.downloads.pageWords
import io.github.abuctf.yomu.downloads.readWords
import io.github.abuctf.yomu.downloads.words
import yomu.comic.NumberOrder
import yomu.engine.Status

/** "39 chapters, finished. 13 to 20 are ready to read." What somebody has read doesn't count for that, and neither does a chapter that is still looked at or that misses a page. */
internal fun factWords(rows: List<ChapterRow>, finished: Boolean?, from: String?): String {
    val count = listOfNotNull(countWords(rows.size, "chapter"), "finished".takeIf { finished == true }, from?.let { "from $it" }).joinToString(", ")
    val ready = rows.filter { !it.isRead && it.chapter.state == State.READY }.map { it.chapter }
    // Nothing else can be meant with somebody's own files.
    val isOwn = rows.all { it.chapter.kind != Kind.DOWNLOAD }
    return when {
        isOwn -> "$count."
        ready.size < 2 -> if (finished == true || from != null) "$count." else "$count. New ones now and then."
        ready.size == rows.size -> "$count. All are ready to read."
        else -> "$count. ${rangeWords(ready, rows)?.let { if (ready.size == 2) it.replace(" to ", " and ") else it } ?: "${ready.size} of them"} are ready to read."
    }
}

/** "13 to 20", if nothing is left out between them. */
internal fun rangeWords(some: List<Chapter>, all: List<ChapterRow>): String? {
    val first = all.indexOfFirst { it.chapter.id == some.first().id }
    val isRun = some.indices.all { all.getOrNull(first + it)?.chapter?.id == some[it].id }
    val goesUp = some.zipWithNext().all { (a, b) -> a.number != null && b.number != null && NumberOrder.compare(a.number, b.number) < 0 }
    return if (isRun && goesUp) "${some.first().number} to ${some.last().number}" else null
}

/** What the chapters of a comic that are known take up: a whole one, and one page of it. 0 as long as nobody knows. */
class Usual(val chapter: Long, val page: Long) {
    fun of(chapter: Chapter) = if (chapter.pages > 0 && page > 0) chapter.pages * page else this.chapter

    companion object {
        val NONE = Usual(0, 0)

        fun of(rows: List<ChapterRow>): Usual {
            val known = rows.map { it.chapter }.filter { it.bytes > 0 }.ifEmpty { return NONE }
            val counted = known.filter { it.pages > 0 }
            return Usual(known.sumOf { it.bytes } / known.size, if (counted.isEmpty()) 0 else counted.sumOf { it.bytes } / counted.sumOf { it.pages })
        }
    }
}

/**
 * What stands below the name of a chapter: which one it is, and what is with it. In a list that is [isPlain] its number stands beside it already. [waitsFor] is better than what only the name of a source can say about it.
 * One that [isLost] is in a folder that Yomu can't look into. That is said once for all of them, and nothing is wrong with its file. One that [passes] is only here to be read, and goes again.
 */
internal fun lineWords(row: ChapterRow, waits: Status? = null, sourceName: String = "", isNextUp: Boolean = false, usual: Usual = Usual.NONE, isPlain: Boolean = false, waitsFor: String? = null, isLost: Boolean = false, passes: Boolean = false): String {
    val chapter = row.chapter
    val words = if (waits != null) waitWords(waits, sourceName, isNextUp, sizeWords(chapter, usual), waitsFor) else stateWords(row, sizeWords(chapter, usual), isPlain, isLost, passes)
    // Without a title its number is the name already.
    if (isPlain && chapter.number ?: chapter.volume != null || chapter.title == null || chapter.number == null && chapter.volume == null) return words
    return "${chapter.label()}, ${words.low(sourceName)}"
}

private fun sizeWords(chapter: Chapter, usual: Usual): String? = sizeWords(listOf(chapter), usual)

/** How much all of them are, or how many pages if that is all that is known. Nothing if one of them is of unknown size, because then it would be too little. */
internal fun sizeWords(some: List<Chapter>, usual: Usual): String? {
    val sizes = some.map { if (it.bytes > 0) it.bytes else usual.of(it) }
    return when {
        some.all { it.bytes > 0 } -> sizeWords(sizes.sum())
        // A guess has nothing after the point. That also leaves it on one line.
        sizes.all { it > 0 } -> "about ${sizeWords(sizes.sum().let { if (it < 1_000_000) it else (it + 500_000) / 1_000_000 * 1_000_000 })}"
        some.all { it.pages > 0 } -> countWords(some.sumOf { it.pages }, "page")
        else -> null
    }
}

private fun stateWords(row: ChapterRow, size: String?, isPlain: Boolean, isLost: Boolean, passes: Boolean): String {
    val chapter = row.chapter
    val place = row.readWords()
    return when (chapter.state) {
        State.READY -> place ?: if (passes) "On this phone for now" else "On this phone"
        State.NEW -> place ?: "Checking its pages"
        State.FLAWED -> listOfNotNull(place, chapter.troubles().firstOrNull()).joinToString(", ")
        State.BROKEN -> if (chapter.pages == 0) "Can’t be opened" else "None of its pages can be shown"
        State.GONE -> if (!isLost) "The file isn’t there anymore" else place ?: if (chapter.pages > 0) countWords(chapter.pages, "page") else size ?: "Can’t be read right now"
        State.AWAY -> {
            // With nothing in front of it, a size alone could be anything.
            val more = if (isPlain && place == null && size != null && !size.endsWith("pages") && !size.endsWith("page")) "$size to download" else size
            listOfNotNull(place, more).ifEmpty { listOf("Not on this phone") }.joinToString(", ").replaceFirstChar { it.uppercase() }
        }
    }
}

/** How far it is and what it waits for. */
private fun waitWords(status: Status, sourceName: String, isNextUp: Boolean, size: String?, waitsFor: String?): String {
    val pages = status.pageWords()
    val why = waitsFor ?: status.why?.words(sourceName, status.until)
    return when {
        status.active -> pages ?: "Starting"
        why != null -> listOfNotNull(pages.takeIf { status.done > 0 }, if (status.done > 0) why.low(sourceName) else why).joinToString(", ")
        isNextUp -> "Next"
        status.done > 0 -> "$pages, in line"
        else -> (size ?: "in line").replaceFirstChar { it.uppercase() }
    }
}

/** What the main button of a comic does: open the chapter, put it in the line until there is internet, or show the line. */
internal enum class Does { READ, GET, WAIT }

/** The one function for the words of that button, wherever it stands. [short] is for large text. It always names the chapter that somebody would go on with. */
internal class NextStep(val does: Does, val words: String, val short: String)

internal fun nextStep(chapter: Chapter, isStarted: Boolean, waits: Status? = null, isOffline: Boolean = false): NextStep {
    val pages = waits?.takeIf { !it.inMegabytes }?.done ?: 0
    val verb = if (isStarted) "Continue" else "Read"
    return when {
        chapter.state != State.AWAY || !isOffline && pages == 0 -> NextStep(Does.READ, "$verb ${chapter.lowLabel()}", verb)
        // The first pages can be read before the others are here.
        pages > 0 -> NextStep(Does.READ, "Read the ${countWords(pages, "page").removePrefix("1 ")} now", "Read")
        waits != null -> NextStep(Does.WAIT, "Waiting for internet", "Waiting")
        else -> NextStep(Does.GET, "Get it when I’m online", "Get it later")
    }
}

/** "James Boyle, Jennifer Jenkins, Keith Aoki" with an "and" before the last one. */
internal fun peopleWords(authors: String): String = authors.split(", ").let { all -> if (all.size < 2) authors else "${all.dropLast(1).joinToString(", ")} and ${all.last()}" }

/** The same words, but they stay on one line. */
internal fun String.asOneName(): String = if (length <= 20) inOnePiece() else this

internal fun String.inOnePiece(): String = replace(' ', '\u00A0').replace("-", "-\u2060")

/** "Pepper&Carrot by David Revoy, CC BY 4.0", which never ends in a line with nothing but "4.0". */
internal fun String.withLicenseInOnePiece(): String = replace(Regex("CC BY[A-Z-]*( [0-9.]+( [A-Z]{2})?)?|CC0( [0-9.]+)?")) { it.value.inOnePiece() }

/** "CC BY-NC-SA 3.0 US", as the address of its text says it. */
internal fun licenseName(url: String): String {
    val parts = url.substringAfter("creativecommons.org/", "").trim('/').split('/')
    return when (parts[0]) {
        "licenses" -> "CC ${parts.drop(1).joinToString(" ") { it.uppercase() }}"
        "publicdomain" -> if (parts.getOrNull(1) == "zero") "CC0" else "Public domain"
        else -> "License"
    }
}

/** What is wrong with a chapter, at most a few lines. */
internal fun Chapter.troubles(): List<String> {
    val notes = PageNotes.read(notes) ?: return listOf()
    val broken = notes.withIndex().filter { it.value.trouble != null && it.value.trouble != PageTrouble.FILE_ENDS }.map { (it.index + 1) to it.value.trouble!! }
    val ends = notes.lastOrNull()?.trouble == PageTrouble.FILE_ENDS
    return buildList {
        if (ends) add("The file is cut off after page ${notes.size - 1}")
        for ((what, pages) in broken.groupBy({ it.second.inShort() }, { it.first })) {
            val list = if (pages.size <= 3) pages.joinToString(", ") else "${pages.take(2).joinToString(", ")} and ${pages.size - 2} more"
            add(if (pages.size == 1) "Page $list ${what.first}" else "Pages $list ${what.second}")
        }
    }
}

/** For one page, and for more. */
private fun PageTrouble.inShort(): Pair<String, String> = when (this) {
    PageTrouble.MISSING -> "is missing" to "are missing"
    PageTrouble.TOO_LARGE -> "is too large for this phone" to "are too large for this phone"
    PageTrouble.NOT_SHOWN_HERE -> "can’t be shown on this phone" to "can’t be shown on this phone"
    else -> "is damaged" to "are damaged"
}

/** "340 KB", "8.4 MB", "340 MB", "5.9 GB", "38 GB". Small ones have no point, or a few of them wouldn’t add up to their sum. */
fun sizeWords(bytes: Long): String {
    val mb = bytes / 1_000_000.0
    return when {
        mb >= 9_950 -> "${Math.round(mb / 1000)} GB"
        mb >= 1000 -> "%.1f GB".format(java.util.Locale.ROOT, mb / 1000).replace(".0 ", " ")
        mb >= 10 -> "${Math.round(mb)} MB"
        mb >= 0.9995 -> "%.1f MB".format(java.util.Locale.ROOT, mb).replace(".0 ", " ")
        else -> "${((bytes + 500) / 1000).coerceAtLeast(1)} KB"
    }
}
