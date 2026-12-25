package io.github.abuctf.yomu.downloads

import io.github.abuctf.yomu.data.ReadHere
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What Yomu does about a phone that is nearly full, if somebody has switched that on. It begins below [NEARLY_FULL] and stops at [ROOM_AGAIN]. */
internal const val NEARLY_FULL = 500_000_000L
internal const val ROOM_AGAIN = 1_000_000_000L

/** So many of each comic stay, because somebody may want to look back. */
private const val STAY = 3
private const val DAY = 24 * 3_600_000L

/** For so long nothing goes that somebody has read or downloaded. */
internal const val RECENT = 3 * DAY

/**
 * What goes so that [needed] bytes are free again, the one that was read longest ago first. Of all these chapters, that were read to their end:
 *
 * - never the last three of a comic, nor one that was read in the last three days,
 * - and never one that may not come back: the last list of its source didn't have it, or the source hasn't answered for a week.
 *
 * A time that hasn't come yet is from a wrong clock, and says nothing.
 */
internal fun List<ReadHere>.toMakeRoom(needed: Long, now: Long): List<ReadHere> {
    val old = groupBy { it.seriesId }.values.flatMap { of -> of.sortedWith(compareByDescending<ReadHere> { it.readAt }.thenByDescending { it.position }).drop(STAY) }
        .filter { it.bytes > 0 && it.isListed == true && now - it.readAt >= RECENT && now - it.lookedAt in 0..7 * DAY }
        .sortedWith(compareBy({ it.readAt }, { it.position }))
    var found = 0L
    return old.takeWhile { one -> (found < needed).also { found += one.bytes } }
}

/** What Yomu has removed by itself on the last day that it did. */
class MadeRoom(val at: Long, val count: Int, val bytes: Long) {
    override fun toString() = "$at $count $bytes"

    /** One more time on the same day belongs to it. */
    fun and(later: MadeRoom): MadeRoom = if (day(at) == day(later.at)) MadeRoom(later.at, count + later.count, bytes + later.bytes) else later

    companion object {
        fun of(text: String?): MadeRoom? = text?.split(' ')?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size == 3 }?.let { (at, count, bytes) -> MadeRoom(at, count.toInt(), bytes) }

        internal fun day(at: Long) = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
    }
}

/** "3 December", and with its year if that is another one. */
internal fun dayWords(at: Long, now: Long = System.currentTimeMillis()): String =
    MadeRoom.day(at).let { DateTimeFormatter.ofPattern(if (it.year == MadeRoom.day(now).year) "d MMMM" else "d MMMM yyyy", Locale.ENGLISH).format(it) }
