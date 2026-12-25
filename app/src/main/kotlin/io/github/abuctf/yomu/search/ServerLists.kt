package io.github.abuctf.yomu.search

import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import yomu.source.SeriesCard
import yomu.source.SeriesKey

/**
 * What a server had the last time it answered, so that there is something to see at once, also when it's off. A file never holds an
 * address, because the key can be a part of that: of a cover it only has the name of the file that is here already.
 */
class ServerLists(private val folder: File, private val now: () -> Long = System::currentTimeMillis) {
    class Old(val items: List<SeriesCard>, val at: Long)

    @Serializable
    private class Line(val series: String, val title: String, val otherTitles: List<String> = emptyList(), val chapters: Int? = null, val finished: Boolean? = null, val cover: String? = null)

    @Serializable
    private class Kept(val at: Long, val lines: List<Line>)

    fun of(id: String): Old? = try {
        val kept = Json.decodeFromString<Kept>(file(id).readText())
        Old(kept.lines.map { SeriesCard(SeriesKey(id, it.series), it.title, it.otherTitles, it.cover?.let(::keptPicture), it.chapters, it.finished) }, kept.at).takeIf { it.items.isNotEmpty() }
    } catch (_: IOException) {
        null
    } catch (_: SerializationException) {
        null
    }

    fun keep(id: String, items: List<SeriesCard>) {
        val lines = items.take(MOST).map { Line(it.key.series, it.title, it.otherTitles, it.chapterCount, it.finished, it.cover?.let(::pictureName)) }
        try {
            folder.mkdirs()
            val part = File(folder, "${file(id).name}.part")
            part.writeText(Json.encodeToString(Kept(now(), lines)))
            part.renameTo(file(id))
        } catch (_: IOException) {
            // Then it is asked for the next time, as if it was the first.
        }
    }

    fun forget(id: String) {
        file(id).delete()
    }

    private fun file(id: String) = File(folder, "$id.json")

    companion object {
        const val MOST = 60
    }
}

/** When that was: "14:20", "yesterday", "Tuesday", "Dec 12, 2026". */
internal fun dayWords(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault(), clock: (Long) -> String): String {
    val (day, today) = listOf(at, now).map { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
    return when (ChronoUnit.DAYS.between(day, today)) {
        0L -> clock(at)
        1L -> "yesterday"
        in 2L..6L -> day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        else -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(day)
    }
}
