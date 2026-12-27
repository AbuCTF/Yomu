package yomu.engine

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** What has come of a page is not fetched twice. */
class CutTest {
    private fun rig(body: suspend TestScope.(Rig) -> Unit) = runTest(timeout = 5.minutes) { body(Rig(this)) }
    private fun TestScope.host(e: Engine): Job = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }
    private suspend fun Rig.until(done: () -> Boolean) { val end = now + DAY; while (!done()) { check(now < end) { "nothing after a day" }; delay(200) } }
    /** The line goes away each time that so many [bytes] have come. */
    private fun Rig.cutAfter(bytes: Int, times: Int = Int.MAX_VALUE) { var n = 0; line = { if (it.from + bytes < source.chapters.getValue("1")[it.page].bytes.size && n++ < times) { delay(SECOND); Reply.Line("cut", bytes.toLong()) } else null } }

    @Test fun `a page that was cut goes on where it stopped`() = rig { r ->
        val c = r.source.chapter("1", 1, size = 100_000); r.goesOn = true; r.cutAfter(40_000, times = 2)
        val e = r.engine(); host(e); e.add(listOf(c)); delay(MINUTE)
        assertNull(r.wrong(e, c)); assertEquals(listOf(0, 40_000, 80_000), r.fetched.map { it.from })
    }

    @Test fun `a page gets there on a line that is always cut`() = rig { r ->
        val c = r.source.chapter("1", 3, size = 1_000_000); r.goesOn = true; r.cutAfter(20_000)
        val e = r.engine(); host(e); e.add(listOf(c)); delay(2 * HOUR)
        assertEquals(3, e.chapters.value[c.key]!!.run { if (state == State.READY) 3 else done }, "${e.chapters.value[c.key]}")
    }

    @Test fun `what is here of a page stays while there is no line at all`() = rig { r ->
        val c = r.source.chapter("1", 1, size = 100_000); r.goesOn = true; var n = 0
        r.line = { n++; if (n == 1) { delay(SECOND); Reply.Line("cut", 60_000) } else if (n < 9) Reply.Line("no line", isAnswered = false) else null }
        val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.state == State.READY }
        assertNull(r.wrong(e, c)); assertEquals(60_000, r.fetched.last().from)
    }

    @Test fun `a page that was called back goes on too`() = rig { r ->
        val c = r.source.chapter("1", 1, size = 100_000); r.goesOn = true; r.bytesPerSecond = 10_000
        val e = r.engine(); val work = launch { e.work() }; e.add(listOf(c)); delay(5500); work.cancelAndJoin(); delay(HOUR)
        host(e); delay(MINUTE); assertNull(r.wrong(e, c)); assertEquals(2, r.fetched.size); assertTrue(r.fetched[1].from in 40_000..60_000, "${r.fetched[1].from}")
    }

    @Test fun `the network goes away and comes back, and nothing is fetched twice`() = rig { r ->
        val c = r.source.chapter("1", 1, size = 100_000); r.goesOn = true; r.bytesPerSecond = 10_000; r.settings.value = Settings(nextUpOnMobile = false)
        val e = r.engine(); host(e); e.add(listOf(c)); delay(5500); r.net.value = Net(true, metered = true, wifi = false); delay(HOUR); r.net.value = Net(true); delay(MINUTE)
        assertNull(r.wrong(e, c)); assertTrue(r.fetched.last().from in 40_000..60_000)
    }

    @Test fun `a page that is another one by now is fetched from its beginning`() = rig { r ->
        val c = r.source.chapter("1", 1, size = 100_000); r.goesOn = true; r.cutAfter(40_000, times = 1)
        val e = r.engine(); host(e); e.add(listOf(c)); r.until { r.fetched.size == 1 }; delay(1500); r.source.chapters["1"]!![0].bytes = Pictures.png(77, 100_000); delay(MINUTE)
        assertNull(r.wrong(e, c)); assertEquals(listOf(0, 0), r.fetched.map { it.from })
    }

    @Test fun `only the bytes that came count towards the day's mobile data`() = rig { r ->
        val c = r.source.chapter("1", 1, size = 100_000); r.goesOn = true; r.cutAfter(40_000, times = 2); r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(nextUpOnMobile = true)
        val e = r.engine(); host(e); e.nextUp(listOf(c)); delay(MINUTE); assertNull(r.wrong(e, c))
        assertEquals(r.source.chapters["1"]!![0].bytes.size, r.world.ledger.all().getValue("n/mobile").substringAfter(':').toInt())
    }

    @Test fun `a server that always stops at the same place isn't asked for the rest all day long`() = rig { r ->
        val c = r.source.chapter("1", 4, size = 100_000); r.goesOn = true; r.line = { if (it.page == 1) { delay(SECOND); Reply.Line("cut", 40_000L - it.from) } else null }
        val e = r.engine(); host(e); e.add(listOf(c)); delay(DAY); val s = e.chapters.value[c.key]!!
        assertEquals(3, s.done); assertTrue(r.fetched.count { it.page == 1 } < 60, "${r.fetched.count { it.page == 1 }} requests in a day")
    }

    // ---- Somebody waits

    @Test fun `the page that somebody has jumped to comes next, then those after it`() = rig { r ->
        val c = r.source.chapter("1", 12, size = 10_000); r.bytesPerSecond = 10_000; val e = r.engine(); host(e); e.open(c)
        r.until { r.fetched.size == 4 }; e.want(c.key, 8); r.until { e.chapters.value[c.key]!!.state == State.READY }
        assertEquals(listOf(0, 1, 2, 3, 8, 9, 10, 11, 4, 5, 6, 7), r.fetched.map { it.page })
    }

    @Test fun `a page that takes long makes way for the one that somebody waits for, and nothing of it is lost`() = rig { r ->
        val c = r.source.chapter("1", 6, size = 400_000); r.goesOn = true; r.bytesPerSecond = 20_000; val e = r.engine(); host(e); e.open(c)
        r.until { r.fetched.size == 2 }; delay(5 * SECOND); e.want(c.key, 4); delay(SECOND)
        assertEquals(listOf(0, 1, 4, 5), r.fetched.map { it.page }); r.until { e.chapters.value[c.key]!!.state == State.READY }
        assertEquals(listOf(4, 5), r.fetched.drop(2).take(2).map { it.page }); assertTrue(r.fetched.drop(4).filter { it.page < 2 }.all { it.from >= 50_000 }); assertNull(r.wrong(e, c))
    }

    @Test fun `whoever goes back to a page doesn't wait for those after it`() = rig { r ->
        val c = r.source.chapter("1", 6, size = 400_000); r.goesOn = true; r.bytesPerSecond = 20_000; val e = r.engine(); host(e); e.want(c.key, 4); e.open(c)
        r.until { r.fetched.size == 2 }; assertEquals(listOf(4, 5), r.fetched.map { it.page }); delay(5 * SECOND); e.want(c.key, 2); delay(SECOND)
        assertEquals(2, r.fetched[2].page); r.until { e.chapters.value[c.key]!!.state == State.READY }
        assertTrue(r.fetched.drop(3).filter { it.page >= 4 }.all { it.from >= 50_000 }); assertTrue(r.fetched.size <= 9, "${r.fetched.map { it.page }}"); assertNull(r.wrong(e, c))
    }

    @Test fun `the page that somebody waits for comes first again after a pause, also if it was refused before`() = rig { r ->
        val c = r.source.chapter("1", 20, size = 10_000); val end = r.now + 2 * MINUTE; r.line = { if (r.now < end) Reply.No(502) else null }
        val e = r.engine(); host(e); e.want(c.key, 8); e.open(c); r.until { e.chapters.value[c.key]?.why != null && r.now > end }
        val before = r.fetched.size; r.until { e.chapters.value[c.key]!!.done > 0 }
        assertEquals(8, r.fetched[before].page); r.until { e.chapters.value[c.key]!!.state == State.READY }; assertNull(r.wrong(e, c))
    }

    @Test fun `another chapter makes way for the one that somebody opens`() = rig { r ->
        val (a, b) = r.source.chapter("1", 3, size = 400_000) to r.source.chapter("2", 3, size = 400_000); r.goesOn = true; r.bytesPerSecond = 20_000
        val e = r.engine(); host(e); e.add(listOf(a)); r.until { r.fetched.size == 2 }; delay(5 * SECOND); e.open(b); val at = r.now; r.until { r.fetched.any { it.chapter == "2" } }
        assertTrue(r.now - at < 3 * SECOND, "${r.now - at} ms"); r.until { e.chapters.value.values.all { it.state == State.READY } }; assertNull(r.wrong(e, a)); assertNull(r.wrong(e, b))
    }

    @Test fun `a page stays where it is if its server can't send the rest of it`() = rig { r ->
        val (a, b) = r.source.chapter("1", 3, size = 400_000) to r.source.chapter("2", 3, size = 400_000); r.bytesPerSecond = 20_000
        val e = r.engine(); host(e); e.add(listOf(a)); r.until { r.fetched.size == 2 }; delay(5 * SECOND); e.open(b); r.until { e.chapters.value.values.all { it.state == State.READY } }
        assertEquals(6, r.fetched.size)
    }
}
