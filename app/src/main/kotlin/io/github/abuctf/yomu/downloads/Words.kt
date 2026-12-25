package io.github.abuctf.yomu.downloads

import io.github.abuctf.yomu.data.ChapterRow
import java.text.DateFormat
import java.util.Date
import kotlin.math.ceil
import yomu.engine.Status
import yomu.engine.Why

/** "5 h 45 min". Always a guess, so say "about" before it. */
fun timeWords(ms: Long): String {
    val minutes = (ms + 30_000) / 60_000
    return when {
        minutes < 1 -> "less than a minute"
        minutes < 60 -> "$minutes min"
        // Nobody can know the minutes of a day.
        minutes >= 10 * 60 -> "${Math.round(minutes / 60.0)} h"
        minutes % 60 == 0L -> "${minutes / 60} h"
        else -> "${minutes / 60} h ${minutes % 60} min"
    }
}

fun countWords(count: Int, one: String, many: String = "${one}s"): String = if (count == 1) "1 $one" else "$count $many"

/** "Read", "5 of 12 pages read", or nothing before the first page was turned. */
fun ChapterRow.readWords(): String? = when {
    isRead -> "Read"
    !isStarted -> null
    chapter.pages > 0 -> "${ceil((part ?: 0.0) * chapter.pages).toInt().coerceIn(1, chapter.pages)} of ${countWords(chapter.pages, "page")} read"
    else -> "${Math.round((part ?: 0.0) * 100)}% read"
}

/** "31 of 48 pages", or nothing as long as nobody knows how many there are. A file whose size its source doesn't say has "12 MB so far". */
fun Status.pageWords(): String? = when {
    total == 0 -> if (inMegabytes && done > 0) "$done MB so far" else null
    inMegabytes -> "$done of $total MB"
    else -> "$done of $total pages"
}

/** The time of day, as this phone writes it. */
fun clockWords(at: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))

internal fun againWords(until: Long?): String = until?.takeIf { it > System.currentTimeMillis() + 60_000 }?.let { ", again at ${clockWords(it)}" }.orEmpty()

/** Why it waits. Waiting is not a failure, and most of it ends by itself. */
fun Why.words(sourceName: String, until: Long? = null): String {
    val time = againWords(until)
    return when (this) {
        Why.NO_CONNECTION -> "Waiting for internet"
        Why.NEEDS_WIFI -> "Waiting for Wi-Fi"
        Why.DISK_FULL -> "Waiting for space"
        Why.DISK_ERROR -> "Your phone couldn’t save a page. Trying again"
        Why.SERVER_BUSY -> "$sourceName asked for a break$time"
        Why.SERVER_NOT_REACHABLE -> "$sourceName doesn’t answer$time"
        Why.PAGE_REFUSED -> "$sourceName doesn’t hand out some pages$time"
        Why.PAGES_GONE -> "$sourceName has lost some pages$time"
        Why.FILE_DAMAGED -> "The file is damaged at $sourceName$time"
        Why.LINE_TOO_BAD -> "The connection is too bad$time"
        Why.SIGN_IN -> "Sign in to $sourceName again"
        Why.NOT_ALLOWED -> "$sourceName doesn’t allow this download"
        Why.SOURCE_MISSING -> "$sourceName isn’t connected any more"
        Why.PAUSED -> "Paused"
        Why.DAILY_LIMIT -> "Goes on tomorrow, or on Wi-Fi"
    }
}

/** Only these need somebody to do something. A full phone stops all of them alike, so it isn't the one chapter that is stuck. */
val Why.needsYou: Boolean get() = this == Why.SIGN_IN || this == Why.NOT_ALLOWED || this == Why.SOURCE_MISSING || this == Why.PAGES_GONE || this == Why.FILE_DAMAGED || this == Why.PAGE_REFUSED
