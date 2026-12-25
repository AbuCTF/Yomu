package io.github.abuctf.yomu.downloads

import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.keyOf
import java.net.URLDecoder
import java.net.URLEncoder
import yomu.comic.ChapterName
import yomu.comic.NumberOrder
import yomu.comic.numberLabel
import yomu.comic.readChapterName
import yomu.source.Chapter as Offered
import yomu.source.ChapterKey

private const val SCHEME = "yomu:"

/** The names that a source has for a chapter, as one line that can stand where files have their address. */
val ChapterKey.place: String get() = SCHEME + listOf(source, series, chapter).joinToString("/") { URLEncoder.encode(it, "UTF-8") }

/** Null for a chapter that isn't a download. */
val Chapter.download: ChapterKey? get() = if (kind == Kind.DOWNLOAD) downloadAt(place) else null

fun downloadAt(place: String): ChapterKey? =
    place.takeIf { it.startsWith(SCHEME) }?.removePrefix(SCHEME)?.split('/')?.takeIf { it.size == 3 }
        ?.map { URLDecoder.decode(it, "UTF-8") }?.let { (source, series, chapter) -> ChapterKey(source, series, chapter) }

/** What has to change in the library, so that a series has the chapters that its source lists. */
internal class Listing(
    val delete: List<Chapter>, val update: List<Chapter>, val insert: List<Chapter>,
    /** The row of each chapter that was offered, in that order. One that is listed twice has it only once. */
    val offered: List<Chapter?>,
)

/**
 * Brings together the chapters that are known and the ones that a source has.
 *
 * What is here as a file stays, and isn't offered a second time. What was read hangs on the key of a chapter, so a
 * chapter that is known keeps its key, whatever the source calls it now.
 */
internal fun listing(seriesId: Long, known: List<Chapter>, offered: List<Offered>, now: Long): Listing {
    val byPlace = known.filter { it.kind == Kind.DOWNLOAD }.associateBy { it.place }
    val places = offered.mapTo(HashSet()) { it.key.place }
    // The source calls them something else now, or doesn't have them any more. Nothing of them is on the phone.
    val lost = known.filter { it.kind == Kind.DOWNLOAD && it.state == State.AWAY && it.place !in places }.associateByTo(HashMap()) { it.key }
    val gone = lost.values.mapTo(HashSet()) { it.id }
    val byKey = HashMap<String, Chapter>()
    known.filter { it.id !in gone }.associateByTo(byKey) { it.key }

    val order = arrayOfNulls<Chapter>(offered.size)
    val taken = HashSet<String>()
    fun put(at: Int, row: Chapter) {
        byKey[row.key] = row
        order[at] = row
        taken += row.key
    }

    val named = offered.map { it to nameOf(it) }
    // The ones that are known first, so that a new one can't take a key from them.
    for ((i, what) in named.withIndex()) {
        val (item, name) = what
        val row = byPlace[item.key.place]?.takeIf { it.key !in taken } ?: continue
        val same = row.copy(volume = name.volume, number = name.number, title = name.title, fileName = item.title)
        put(i, if (row.state == State.AWAY) same.copy(bytes = item.bytes ?: row.bytes, pages = item.pageCount ?: row.pages) else same)
    }
    for ((i, what) in named.withIndex()) {
        val (item, name) = what
        val place = item.key.place
        if (order[i] != null || place in byPlace) continue
        val key = keyOf(name, item.title)
        val there = byKey[key]?.takeIf { key !in taken }
        if (there != null && there.kind != Kind.DOWNLOAD) {
            // It is here already, as a file. If that file is of no use any more, this one can be downloaded instead.
            put(
                i,
                if (there.state != State.GONE && there.state != State.BROKEN) there else there.copy(
                    kind = Kind.DOWNLOAD, place = place, state = State.AWAY, volume = name.volume, number = name.number, title = name.title,
                    fileName = item.title, bytes = item.bytes ?: 0, pages = item.pageCount ?: 0, notes = "", tries = 0,
                ),
            )
            continue
        }
        // It was uploaded again under another name, and the old one is still here.
        if (there != null && there.place !in places) {
            put(i, there)
            continue
        }
        // The same with nothing here. It stays the same chapter, also for someone who has read it and taken it off the phone.
        val same = if (there == null && key !in byKey) lost.remove(key) else null
        if (same != null) {
            put(i, same.copy(place = place, volume = name.volume, number = name.number, title = name.title, fileName = item.title, bytes = item.bytes ?: 0, pages = item.pageCount ?: 0))
            continue
        }
        val ownKey = "$key ${item.title.lowercase()}"
        val free = (sequenceOf(key, ownKey) + generateSequence(2) { it + 1 }.map { "$ownKey $it" }).first { it !in byKey }
        put(
            i,
            Chapter(
                seriesId = seriesId, key = free, position = 0, volume = name.volume, number = name.number, title = name.title, fileName = item.title,
                kind = Kind.DOWNLOAD, place = place, bytes = item.bytes ?: 0, state = State.AWAY, pages = item.pageCount ?: 0, addedAt = now,
            ),
        )
    }

    val before = known.associateBy { it.id }
    val placed = merge(order.filterNotNull(), known.filter { it.id !in gone && it.key !in taken }).mapIndexed { i, row ->
        val isListed = if (row.kind == Kind.DOWNLOAD) row.place in places else null
        if (row.position == i && row.isListed == isListed) row else row.copy(position = i, isListed = isListed)
    }
    return Listing(lost.values.toList(), placed.filter { it.id != 0L && it != before[it.id] }, placed.filter { it.id == 0L }, order.asList())
}

/** Puts [others] between chapters whose order is known: each before the first one with a higher number. */
internal fun merge(order: List<Chapter>, others: List<Chapter>): List<Chapter> {
    val all = order.toMutableList()
    for (row in others) {
        val at = if (row.number == null) -1 else all.indexOfFirst { it.number != null && (row.volume == null || it.volume == null || it.volume == row.volume) && NumberOrder.compare(it.number, row.number) > 0 }
        all.add(if (at < 0) all.size else at, row)
    }
    return all
}

/** Sources often write the number into the title as well: "Chapter 12 - Rain". */
internal fun nameOf(item: Offered): ChapterName {
    val read = readChapterName(item.title)
    val number = item.number?.trim()?.ifEmpty { null }?.let(::numberLabel)
    val volume = item.volume?.trim()?.ifEmpty { null }?.let(::numberLabel)
    // Some of them have no other place for the number than the title.
    if (number == null && volume == null) return read.copy(series = null, title = read.title ?: if (read.number == null && read.volume == null) item.title.trim().ifEmpty { null } else null)
    // "1 to 10" says what is in the first chapter. It isn't "to 10" with a number before it.
    val isNamed = (read.number != null || read.volume != null) && !SPAN.matches(item.title.trim())
    val fits = (read.number == null || read.number == number) && (read.volume == null || read.volume == volume || read.volume == number)
    return ChapterName(volume = volume, number = number, title = if (isNamed && fits) read.title else item.title.trim().ifEmpty { null })
}

private val SPAN = Regex("""\d+(\.\d+)?\s*(to|and|&|[-\u2013\u2014])\s*\d+(\.\d+)?""", RegexOption.IGNORE_CASE)

/** The chapters of a series as the library would list them, for somebody who only looks. None of these rows is stored. */
internal fun Offer.rows(): List<ChapterRow> = listing(0, emptyList(), list.chapters, 0).offered.mapIndexedNotNull { i, chapter ->
    // Nothing of it is stored, but each needs to be told from the others.
    chapter?.copy(id = -1L - i, position = i, state = if (list.chapters[i].key in here) State.READY else State.AWAY)?.let { ChapterRow(it, null, null, null, finished = list.chapters[i].key in read, null) }
}
