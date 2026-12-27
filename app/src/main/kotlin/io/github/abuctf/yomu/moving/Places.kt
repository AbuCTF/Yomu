package io.github.abuctf.yomu.moving

import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Progress
import io.github.abuctf.yomu.data.Sitting
import io.github.abuctf.yomu.data.dayOf
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.listName
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.data.with
import java.math.BigDecimal
import yomu.comic.AimElsewhere
import yomu.comic.ChapterElsewhere
import yomu.comic.ComicElsewhere
import yomu.comic.NumberOrder
import yomu.comic.readChapterName
import yomu.comic.seriesKey
import yomu.sources.search.SameTitle

/** One comic of the other app. It is there more than once if somebody had it from several sites, and the one that was read last comes first. */
class Elsewhere(comics: List<ComicElsewhere>) {
    val comics = comics.sortedByDescending { it.readAt }
    val title: String get() = comics.first().title

    /** When somebody has read in it, or 0 if the file doesn't say. */
    val readAt: Long get() = comics.first().readAt

    /** Somebody's own lists that it is on there, by the names that they can have here. */
    val lists: List<String> = comics.flatMap { it.lists }.names()

    /**
     * What somebody has set it aside as, and null if they go on with it. The file only has what the services say that count what is read.
     * If one of them has it as paused and another one as being read, nobody knows which of the two is still true. And what somebody has begun isn't for later any more.
     */
    val aim: Aim? = when (comics.flatMapTo(HashSet()) { it.aims }.singleOrNull()) {
        AimElsewhere.PAUSED -> Aim.PAUSED
        AimElsewhere.DROPPED -> Aim.DROPPED
        AimElsewhere.LATER -> Aim.LATER.takeIf { comics.none { comic -> comic.chapters.any { it.isBegun } } }
        AimElsewhere.READING, null -> null
    }

    fun isFrom(site: String): Boolean = comics.any { it.isFrom(site) }
}

/** The names that these lists can have here, each of them once. */
internal fun List<String>.names(): List<String> = mapNotNull { it.listName() }.distinctBy { it.lowercase() }

private val ComicElsewhere.readAt: Long get() = chapters.maxOfOrNull { it.at } ?: 0

/** The two apps don't have to write the name of a site in the same way: "Asura Scans" and "Asura Scans (EN)". */
private fun ComicElsewhere.isFrom(site: String): Boolean {
    val (short, long) = listOf(source ?: return false, site).sortedBy { letters(it).length }
    return letters(short).length >= 4 && long.beginsWith(letters(short))
}

private fun letters(name: String) = name.lowercase().filter { it.isLetterOrDigit() }

/** Whether these [letters] are the first ones, and a word ends after them. "Manga" isn't the beginning of "MangaDex". */
private fun String.beginsWith(letters: String): Boolean {
    var at = 0
    for (sign in lowercase()) when {
        !sign.isLetterOrDigit() -> if (at == letters.length) return true
        at == letters.length || sign != letters[at++] -> return false
    }
    return at == letters.length
}

/** Every comic once, and what was read last comes first. */
internal fun together(comics: List<ComicElsewhere>): List<Elsewhere> =
    comics.groupBy { SameTitle(it.title).key }.values.map(::Elsewhere).sortedWith(compareByDescending<Elsewhere> { it.readAt }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title })

/**
 * Where somebody is in these [rows] of a comic, whose places are kept under the name [series]. A chapter is found by its number, or by its name if it has none.
 * How far somebody was inside of a chapter only means something if it is [from] the same site and the number of its pages is known.
 * Otherwise that chapter begins at its beginning.
 */
internal fun Elsewhere.placesIn(rows: List<Chapter>, series: String, from: String?, now: Long): List<Progress> {
    val places = LinkedHashMap<String, Progress>()
    fun put(place: Progress) {
        val before = places[place.chapterKey]
        if (before == null || place.finished && !before.finished || place.finished == before.finished && place.at > before.at) places[place.chapterKey] = place
    }
    forEachIn(rows) { comic, chapter, same ->
        if (!chapter.isBegun) return@forEachIn
        // The clock of the other phone may have been ahead. And without any time, whatever is read here counts more.
        val at = (chapter.at.takeIf { it > 0 } ?: readAt).coerceIn(1, now)
        if (chapter.finished) same.forEach { put(Progress(series, it.key, part = 1.0, finished = true, at = at)) }
        else same.first().takeIf { from != null && it.pages > 1 && comic.isFrom(from) }?.let { row ->
            val page = chapter.page.coerceIn(1, row.pages - 1)
            put(Progress(series, row.key, page, part = page.toDouble() / row.pages, at = at))
        }
    }
    return places.values.toList()
}

/** Each chapter of the file that is among these [rows], with the ones that it is. */
private fun Elsewhere.forEachIn(rows: List<Chapter>, use: (ComicElsewhere, ChapterElsewhere, List<Chapter>) -> Unit) {
    val named = rows.groupBy { nameOf(it.volume, it.number, it.title ?: it.fileName) }
    for (comic in comics) for (chapter in comic.chapters) {
        fun called(name: String) = named[nameOf(chapter.volume, chapter.number, name)]
        // What stands in brackets, such as "(Digital)", isn't in the title of a row any more.
        val same = (called(chapter.name) ?: readChapterName(chapter.name).title?.let(::called)).orEmpty().only(chapter)
        if (same.isNotEmpty()) use(comic, chapter, same)
    }
}

/**
 * When somebody has read in these [rows] of a comic, whose history is kept under the name [series] and with this [title]. The other app only keeps the last time
 * for each chapter, and how long they have read in it altogether. So all of that counts for this one day. What they have only marked as read has no time, and isn't in it.
 * Neither is a day that hasn't come yet, because then the clock of the other phone was wrong and nobody knows which day it was.
 */
internal fun Elsewhere.daysIn(rows: List<Chapter>, series: String, title: String, now: Long): List<Sitting> {
    val days = LinkedHashMap<Pair<Long, String>, Sitting>()
    forEachIn(rows) { _, chapter, same ->
        if (chapter.at > 0 && dayOf(chapter.at) <= dayOf(now)) {
            val at = chapter.at.coerceAtMost(now)
            // The same chapter can be there twice, and was still read only once.
            val row = same.first()
            val time = chapter.time.coerceIn(0, DAY)
            val key = dayOf(at) to row.key
            if (time > (days[key]?.time ?: -1)) days[key] = Sitting(key.first, series, row.key, title, row.label(), time, at)
        }
    }
    return days.values.toList()
}

private const val DAY = 86_400_000L

/**
 * Those that say something new after what is [known] already. The same day of a chapter only counts once, and so does the same moment, whatever day that was where
 * somebody is now. Their time is all that was ever read in the chapter, so what the other days have is taken off: a newer file has the time of an older one in it once more.
 */
internal fun List<Sitting>.longer(known: List<Sitting>): List<Sitting> {
    val there = known.groupBy { it.chapterKey }
    return mapNotNull { one ->
        val (same, others) = there[one.chapterKey].orEmpty().partition { it.day == one.day || it.at == one.at }
        one.copy(time = (one.time - others.sumOf { it.time }).coerceAtLeast(0)).takeIf { rest -> same.none { it.time >= rest.time } }
    }
}

/** Those that say something new after what is [known] already. What was read later on this phone stays, and so does what was read to its end. */
internal fun List<Progress>.newer(known: List<Progress>): List<Progress> {
    val there = known.associateBy { it.chapterKey }
    return filter { place -> there[place.chapterKey].let { it == null || !it.finished && it.at < place.at } }
}

private fun nameOf(volume: String?, number: String?, name: String): String = when {
    // "10.10" comes after "10.9", but the other app may only know it as "10.1". Which of the two it is comes later.
    number != null -> "number ${number.toBigDecimalOrNull()?.let(BigDecimal::stripTrailingZeros)?.toPlainString() ?: number}"
    volume != null -> "volume $volume"
    else -> "name ${seriesKey(name)}"
}

/** Several rows are the same chapter if it was uploaded twice. But if every volume begins with a chapter 1, only the volume says which one it is. */
private fun List<Chapter>.only(chapter: ChapterElsewhere): List<Chapter> {
    // Somebody who has read chapter 3 hasn't read all of volume 3.
    val some = filter { it.volume != null || !isVolume(it.fileName, it.number) || isVolume(chapter.name, chapter.number) }
    val exact = some.filter { it.number == chapter.number }.ifEmpty { some }
    val fitting = exact.filter { it.volume == null || chapter.volume == null || it.volume == chapter.volume }
    return if (fitting.distinctBy { it.volume }.size > 1) emptyList() else fitting
}

/** Some servers give each book a number, also if it is a whole volume. Then only its name says so. */
private fun isVolume(name: String, number: String?) = number != null && readChapterName(name).let { it.number == null && it.volume == number }

/** What comes next in a comic, whose [rows] know nothing yet of the [places] from the other app. */
internal fun Elsewhere.nextWords(rows: List<ChapterRow>, places: List<Progress>, site: String): String {
    val found = places.associateBy { it.chapterKey }
    val after = rows.map { row -> found[row.chapter.key]?.takeIf { !row.isRead && it.at > (row.readAt ?: 0) }?.let { row.chapter.with(it) } ?: row }
    val next = after.next()
    val far = comics.flatMap { it.chapters }.filter { it.isBegun }.mapNotNull { it.number }.maxWithOrNull(NumberOrder)
    val last = rows.mapNotNull { it.chapter.number }.maxWithOrNull(NumberOrder)
    return when {
        far != null && last != null && NumberOrder.compare(far, last) > 0 -> "You’ve read to chapter $far, and it ends at $last here"
        next == null -> "Read to the end"
        next.isStarted -> "Goes on in ${next.chapter.lowLabel()}"
        after.any { it.isRead } -> "${next.chapter.lowLabel().replaceFirstChar { it.uppercase() }} is next"
        comics.any { comic -> comic.chapters.any { it.isBegun } } -> "Your place in it wasn’t found"
        else -> "Not begun yet"
    }
}
