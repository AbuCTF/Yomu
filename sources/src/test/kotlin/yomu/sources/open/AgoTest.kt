package yomu.sources.open

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AgoTest {
    private val now = Instant.parse("2026-12-27T12:00:00Z")

    @Test
    fun `reads how long ago something was`() {
        assertEquals(now - Duration.ofMinutes(19 * 60 + 51), ago("19 hours, 51 minutes", now))
        assertEquals(now - Duration.ofDays(6), ago("6 days", now))
        assertEquals(now - Duration.ofDays(21), ago("3 weeks ago", now))
        assertEquals(now - Duration.ofMinutes(1), ago("1 min", now))
        assertEquals(now, ago("Just now", now))
        assertEquals("2026-05-28", ago("7 months", now)!!.toString().take(10))
    }

    @Test
    fun `other words are no time`() {
        assertNull(ago("", now))
        assertNull(ago("Chapter 12", now))
        assertNull(ago("soon", now))
        assertNull(ago("99999999999999999999 days", now))
    }
}
