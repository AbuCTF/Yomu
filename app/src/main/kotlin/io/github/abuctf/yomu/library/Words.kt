package io.github.abuctf.yomu.library

import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.needsYou
import io.github.abuctf.yomu.downloads.pageWords
import io.github.abuctf.yomu.downloads.readWords
import io.github.abuctf.yomu.downloads.words
import yomu.comic.NumberOrder
import yomu.engine.Status

/** "39 chapters, finished. 13 to 20 are on this phone." */
internal fun factWords(rows: List<ChapterRow>, finished: Boolean?, from: String?): String {
    val count = listOfNotNull(countWords(rows.size, "chapter"), "finished".takeIf { finished == true }, from?.let { "from $it" }).joinToString(", ")
    val here = rows.filter { it.chapter.state != State.AWAY && it.chapter.state != State.GONE }.map { it.chapter }
    // Nothing else can be meant with somebody's own files.
    val isOwn = rows.all { it.chapter.kind != Kind.DOWNLOAD }
    return when {
        here.isEmpty() || isOwn -> "$count."
        here.size == rows.size -> "$count. ${if (rows.size == 1) "It is" else "All are"} on this phone."
        here.size == 1 -> "$count. ${here.single().label()} is on this phone."
        else -> "$count. ${rangeWords(here, rows) ?: here.size} are on this phone."
    }
}

/** "13 to 20", if nothing is left out between them. */
internal fun rangeWords(some: List<Chapter>, all: List<ChapterRow>): String? {
    val first = all.indexOfFirst { it.chapter.id == some.first().id }
    val isRun = some.indices.all { all.getOrNull(first + it)?.chapter?.id == some[it].id }
    val goesUp = some.zipWithNext().all { (a, b) -> a.number != null && b.number != null && NumberOrder.compare(a.number, b.number) < 0 }
    return if (isRun && goesUp) "${some.first().number} to ${some.last().number}" else null
}

/** What stands below the name of a chapter: which one it is, and what is with it. True if it needs somebody. */
internal fun lineWords(row: ChapterRow, waits: Status? = null, sourceName: String = ""): Pair<String, Boolean> {
    val chapter = row.chapter
    val (words, needsYou) = stateWords(row, waits, sourceName)
    // Without a title its number is the name already.
    val which = if (chapter.title != null && (chapter.number != null || chapter.volume != null)) chapter.label() else return words to needsYou
    return "$which, ${words.goOn(sourceName)}" to needsYou
}

/** Small letters in the middle of a sentence, but not for a name. */
private fun String.goOn(name: String) = if (name.isNotEmpty() && startsWith(name)) this else replaceFirstChar { it.lowercase() }

private fun stateWords(row: ChapterRow, waits: Status?, sourceName: String): Pair<String, Boolean> {
    if (waits != null) return waitWords(waits, sourceName)
    val chapter = row.chapter
    val place = row.readWords()
    return when (chapter.state) {
        State.READY -> (place ?: "On this phone") to false
        State.NEW -> (place ?: "Checking its pages") to false
        State.FLAWED -> listOfNotNull(place, chapter.troubles().firstOrNull()).joinToString(", ") to true
        State.BROKEN -> (if (chapter.pages == 0) "Can’t be opened" else "None of its pages can be shown") to true
        State.GONE -> "The file isn’t there any more" to true
        State.AWAY -> {
            val size = if (chapter.bytes > 0) "${sizeWords(chapter.bytes)} to download" else if (chapter.pages > 0) countWords(chapter.pages, "page") else null
            listOfNotNull(place, size).ifEmpty { listOf("Not on this phone") }.joinToString(", ") to false
        }
    }
}

/** How far it is and what it waits for. */
private fun waitWords(status: Status, sourceName: String): Pair<String, Boolean> {
    val pages = status.pageWords()
    val why = status.why
    return when {
        status.active -> (pages ?: "Starting") to false
        why != null -> listOfNotNull(pages.takeIf { status.done > 0 }, why.words(sourceName, status.until).let { if (status.done > 0) it.goOn(sourceName) else it }).joinToString(", ") to why.needsYou
        status.done > 0 -> "$pages, in the queue" to false
        else -> "In the queue" to false
    }
}

/** "CC BY-NC-SA 3.0 US", as the address of its text says it. */
internal fun licenseName(url: String): String {
    val parts = url.substringAfter("creativecommons.org/", "").trim('/').split('/')
    return when (parts[0]) {
        "licenses" -> "CC ${parts.drop(1).joinToString(" ") { it.uppercase() }}"
        "publicdomain" -> if (parts.getOrNull(1) == "zero") "CC0" else "Public domain"
        else -> "License"
    }
}
