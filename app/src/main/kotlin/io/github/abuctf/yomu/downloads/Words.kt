package io.github.abuctf.yomu.downloads

import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.library.sizeWords
import java.text.DateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Date
import java.util.Locale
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

/** "Read", "5 of 12 pages read", or nothing before the first page was turned. Only pages that were read to their end count, so it says the same as the line under it. Who has only jumped to the end has read none of them. */
fun ChapterRow.readWords(): String? = when {
    isRead -> "Read"
    !isStarted -> null
    (part ?: 0.0) >= 0.999 -> "At its last page"
    (part ?: 0.0) * chapter.pages + 1e-6 >= 1 -> "${((part ?: 0.0) * chapter.pages + 1e-6).toInt().coerceAtMost(chapter.pages)} of ${countWords(chapter.pages, "page")} read"
    else -> "${Math.round((part ?: 0.0) * 100).coerceAtLeast(1)}% read"
}

/** "31 of 48 pages", or nothing as long as nobody knows how many there are. A file whose size its source doesn't say has "12 MB so far". */
fun Status.pageWords(): String? = when {
    total == 0 -> if (inMegabytes && done > 0) "$done MB so far" else null
    inMegabytes -> "$done of $total MB"
    else -> "$done of $total pages"
}

/** The time of day, as this phone writes it. */
fun clockWords(at: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))

internal fun againWords(until: Long?): String = until?.takeIf { it > System.currentTimeMillis() + 60_000 }?.let { ", next try ${whenWords(it)}" }.orEmpty()

/** "at 3:20 PM", "tomorrow at 3:20 PM", or "on Friday". Some things are only tried again after a week. */
internal fun whenWords(at: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
    val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val days = ChronoUnit.DAYS.between(Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), day)
    return when {
        days < 1 -> "at ${clockWords(at)}"
        days == 1L -> "tomorrow at ${clockWords(at)}"
        days < 7 -> "on ${day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}"
        else -> "on ${day.dayOfMonth} ${day.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}"
    }
}

/** Whoever has a comic from the internet. Only a server of somebody's own is called by its name. */
const val THE_SITE = "The site"

/** Where a chapter comes from, and what stands between there and this phone. [isHome] is a server in somebody's own network, [hasTunnel] if mobile data may lead there too, and [wrongDate] what the phone takes for today if that can't be. */
class Route(val name: String, val isHome: Boolean = false, val reach: Reach = Reach.NONE, val wrongDate: Long? = null, val hasTunnel: Boolean = false)

/** How much waits for the same thing. [pages] are the ones of the first chapter that are safe, and [missing] the bytes that have to be freed for all of it. */
class Load(val count: Int = 1, val bytes: Long = 0, val pages: String? = null, val missing: Long = 0)

/** What somebody can do about it, with one button. */
enum class Help(val words: String) {
    MOBILE("Use mobile data once"), RETRY("Try again"), WIFI("Open Wi-Fi settings"), DATE("Open date settings"), SIGN_IN("Sign in"), CONNECT("Connect it"), SPACE("Open Storage"),
}

/** What holds a chapter up. The [title] stands large above its [words], and [line] is all of it in a row, a note or a widget. */
class Trouble(val title: String, val words: String?, val help: Help? = null, val line: String = title)

/**
 * The one place that says why something waits. The downloader only knows that nothing comes, so whose fault that is has to be found out
 * here. Waiting is no failure, and most of it ends by itself. There is no "else", so that a new reason doesn't build without its words.
 */
fun trouble(why: Why, route: Route, until: Long? = null, load: Load = Load()): Trouble {
    val name = route.name
    val low = if (name == THE_SITE) "the site" else name
    val time = againWords(until)
    val at = until?.takeIf { time.isNotEmpty() }?.let { whenWords(it) }
    val date = route.wrongDate?.let { Trouble("Your phone’s date is wrong", "It says ${DateFormat.getDateInstance(DateFormat.LONG).format(Date(it))}. Safe connections don’t work until it’s right.", Help.DATE) }
    return when (why) {
        Why.NO_CONNECTION -> when (route.reach) {
            Reach.NONE -> Trouble("No internet right now", "It carries on by itself when you’re back.", line = "Waiting for internet")
            Reach.SIGN_IN -> Trouble("This Wi-Fi wants you to sign in", "Tap the phone’s own notification, or pick another network.", Help.WIFI)
            Reach.SILENT -> date ?: Trouble("This Wi-Fi has no internet", "The phone is connected, but nothing comes through. Yomu carries on by itself.", Help.WIFI)
            Reach.PROVEN -> date ?: Trouble("$name doesn’t answer", "Your internet works. Yomu keeps trying by itself.", Help.RETRY, "$name doesn’t answer$time")
        }
        Why.NEEDS_WIFI ->
            if (route.isHome) Trouble("Waiting for your home Wi-Fi", "${countWords(load.count, "chapter")} from $low.", Help.MOBILE.takeIf { route.hasTunnel })
            else Trouble("Waiting for Wi-Fi", "${countWords(load.count, "chapter")}${if (load.bytes > 0) ", about ${sizeWords(load.bytes)}" else ""}. ${if (load.count == 1) "It starts by itself" else "They start by themselves"}.", Help.MOBILE)
        Why.DISK_FULL -> Trouble("Not enough space", if (load.missing <= 0) "It carries on by itself when there is room." else "Free ${sizeWords(load.missing)} and the ${if (load.count == 1) "waiting chapter fits" else "${load.count} waiting chapters fit"}.", Help.SPACE)
        Why.DISK_ERROR -> Trouble("Yomu couldn’t save a page", "Nothing is lost. It tries again by itself.", Help.RETRY)
        Why.SERVER_BUSY -> Trouble("$name needs a break", if (at != null) "It carries on $at." else "It carries on by itself.", line = "$name needs a break$time")
        Why.SERVER_NOT_REACHABLE -> Trouble("$name doesn’t answer", "It may be off, or this phone isn’t on its Wi-Fi.", Help.RETRY, "$name doesn’t answer$time")
        Why.LINE_TOO_BAD -> date ?: Trouble(
            "The connection keeps breaking off", listOfNotNull(load.pages?.let { "$it are safe." }, if (at != null) "Next try $at." else "Yomu keeps trying by itself.").joinToString(" "), Help.RETRY,
            "The connection keeps breaking off$time",
        )
        Why.SIGN_IN -> Trouble("$name wants you to sign in again", null, Help.SIGN_IN)
        Why.SOURCE_MISSING -> Trouble("$name isn’t connected anymore", null, Help.CONNECT)
        Why.NOT_ALLOWED -> Trouble("$name doesn’t allow downloads", "Whoever runs it can allow them for your account.".takeIf { name != THE_SITE }, line = if (name == THE_SITE) "The site doesn’t allow downloads" else "Your account on $name may not download")
        Why.PAGE_REFUSED -> Trouble("Some pages didn’t come", null, Help.RETRY, "Some pages didn’t come$time")
        Why.PAGES_GONE -> Trouble("$name doesn’t have some pages anymore", null, Help.RETRY, "$name doesn’t have some pages anymore$time")
        Why.FILE_DAMAGED -> Trouble("The file is broken at $low", null, Help.RETRY, "The file is broken at $low$time")
        Why.NOT_A_CBZ -> Trouble("Yomu can’t open this file", "The file at $low isn’t a CBZ, or it’s locked. Convert it there, then try again.", Help.RETRY, "The file at $low isn’t a CBZ, or it’s locked. Convert it there, then try again")
        Why.PAUSED -> Trouble("Paused", null)
        Why.DAILY_LIMIT -> Trouble("Enough mobile data for today", "It carries on tomorrow, or on Wi-Fi.", line = "Goes on tomorrow, or on Wi-Fi")
    }
}

/** Something couldn't be written down. Only a phone that is measured to be full gets the blame, with so many bytes [free]. */
fun unsavedWords(free: Long): String = if (free < 50_000_000) "Your phone is full. Your place may not be saved." else "Yomu couldn’t save that. Try again."

/** The same in one line, for whoever knows nothing else than the name. */
fun Why.words(sourceName: String, until: Long? = null): String = trouble(this, Route(sourceName), until).line

/** In the middle of a sentence. Only a name keeps its large letter. */
internal fun String.low(name: String?): String = if (!name.isNullOrEmpty() && name != THE_SITE && startsWith(name)) this else replaceFirstChar { it.lowercase() }

/** Only these need somebody to do something. A full phone stops all of them alike, so it isn't the one chapter that is stuck. */
val Why.needsYou: Boolean get() = this == Why.SIGN_IN || this == Why.NOT_ALLOWED || this == Why.SOURCE_MISSING || this == Why.PAGES_GONE || this == Why.FILE_DAMAGED || this == Why.NOT_A_CBZ || this == Why.PAGE_REFUSED
