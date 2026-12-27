package yomu.sources.open

import java.time.Duration
import java.time.Instant

/**
 * "19 hours, 51 minutes" or "3 weeks", counted back from [now]. A site rounds such words down, so the time is never earlier than what they say
 * by more than one of the last unit. Null for words that are no time.
 */
internal fun ago(words: String, now: Instant): Instant? {
    var length = Duration.ZERO
    var found = false
    for (match in PART.findAll(words.lowercase())) {
        val count = match.groupValues[1].toLongOrNull()?.takeIf { it <= 10_000 } ?: return null
        length += Duration.ofMinutes(count * (MINUTES[match.groupValues[2]] ?: return null))
        found = true
    }
    return if (found) now - length else now.takeIf { words.trim().lowercase() == "just now" }
}

private val PART = Regex("""(\d+)\s*(second|sec|minute|min|hour|day|week|month|year)s?\b""")
private val MINUTES = mapOf("second" to 0L, "sec" to 0L, "minute" to 1L, "min" to 1L, "hour" to 60L, "day" to 1440L, "week" to 10_080L, "month" to 43_800L, "year" to 525_600L)
