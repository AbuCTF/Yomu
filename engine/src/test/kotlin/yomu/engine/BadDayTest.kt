package yomu.engine

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import yomu.source.Limits
import yomu.source.Problem
import yomu.source.SourceException
import java.io.IOException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** Days on which something goes wrong for a while. Each of these once cost hours, a page or a lot of mobile data. */
class BadDayTest {
    private fun rig(world: World = World(), rules: Rules = Rules(), body: suspend TestScope.(Rig) -> Unit) = runTest(timeout = 5.minutes) { val r = Rig(this, world, rules); body(r) }
    private fun TestScope.host(e: Engine): Job = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }
    private suspend fun Rig.until(limit: Long = 7 * DAY, done: () -> Boolean) { val end = now + limit; while (!done()) { check(now < end) { "still not after ${limit / 1000} s: ${last?.chapters?.value?.values?.map { "${it.label.source}/${it.label.chapter} ${it.state} ${it.done}/${it.total} ${it.why}" }}" }; delay(200) } }
    private fun Engine.state(l: Label) = chapters.value[l.key]?.state
    private fun Engine.why(l: Label) = chapters.value[l.key]?.why

    @Test fun `the open chapter goes on when its server is back`() = rig { r ->
        val a = r.add("a", Limits(1.0, 2)); val b = r.add("b", Limits(1.0, 2)); r.bytesPerSecond = 50 // 20 s a page
        val open = a.chapter("open", 10); val bulk = (1..30).map { b.chapter("$it", 20) }; var down = true
        a.before = { if (down) throw IOException("refused") else null }
        val e = r.engine(); host(e); e.add(bulk); e.open(open); delay(3 * MINUTE); down = false; val n = a.asked.size
        repeat(20) { e.retry(listOf(open.key)); e.open(open); delay(MINUTE) }
        assertTrue(a.asked.size > n, "20 minutes, 20 retries, not one request; ${e.why(open)}")
    }
    @Test fun `a line of 2000 bytes a second`() = rig { r ->
        val c = r.source.chapter("1", 10); var active = 0
        r.line = line@{ // 200 kB a page, the line is shared, and the rule of HttpFetcher: 60 s below 1024 B/s is a dead line
            active++; try { var got = 0.0; var part = 0.0; var s = 0; while (got < 200_000) { delay(1000); got += 2000.0 / active; part += 2000.0 / active; if (++s % 60 == 0) { if (part / 60 < 1024) return@line Reply.Line("slower than 1024", got.toLong()); part = 0.0 } }; null } finally { active-- } }
        val e = r.engine(); host(e); e.add(listOf(c)); delay(6 * HOUR); assertTrue(e.chapters.value[c.key]!!.done > 0, "no page in 6 hours, ${r.fetched.size} requests, ${e.why(c)}") // one at a time: 10 pages in 17 min
    }
    @Test fun `connections that are closed after two minutes`() = rig { r ->
        val c = r.source.chapter("1", 10); var active = 0; var sent = 0.0
        r.line = { active++; try { var got = 0.0; var s = 0; while (got < 400_000 && s < 120) { delay(1000); s++; got += 5000.0 / active; sent += 5000.0 / active }; if (got < 400_000) Reply.Line("closed", got.toLong()) else null } finally { active-- } }
        val e = r.engine(); host(e); e.add(listOf(c)); delay(DAY); assertTrue(e.chapters.value[c.key]!!.done > 0, "no page in a day, ${sent.toLong() / 1_000_000} MB used up for a chapter of 4 MB") // alone a page takes 80 s
    }
    @Test fun `two outages of the line blame no chapter`() = rig { r ->
        val all = (1..12).map { r.source.chapter("$it", 20) }; r.bytesPerSecond = 100; var dead = false
        r.line = { if (dead) { delay(10_000); Reply.Line("timeout") } else null }; r.source.before = { if (dead) { delay(10_000); throw IOException("timeout") } else null }
        val e = r.engine(); host(e); e.add(all)
        repeat(2) { delay(2 * MINUTE); dead = true; delay(20 * MINUTE); dead = false; delay(2 * MINUTE) }
        assertEquals(emptyList(), all.filter { e.why(it) == Why.LINE_TOO_BAD }.map { it.chapter })
    }
    @Test fun `a page that hangs, and a network that blinks`() = rig { r ->
        val all = (1..4).map { r.source.chapter("$it", 5) }; val e = r.engine(); host(e)
        r.line = { if (it.what == "1/2") { delay(MINUTE); Reply.Line("timeout") } else null }
        backgroundScope.launch { while (true) { delay(5 * MINUTE); r.net.value = Net(false); delay(3000); r.net.value = Net(true) } }
        e.add(all); delay(DAY); assertEquals(listOf(5, 5, 5), all.drop(1).map { e.chapters.value[it.key]!!.done })
    }
    private fun expiry(status: Int) = rig { r -> // an address is good for 3 minutes; page 5 is cut by the line for 8 minutes
        val c = r.source.chapter("1", 6); val d = r.source.chapter("2", 3); val e = r.engine(); host(e); var bad = true
        r.line = { g -> if (r.now - g.listedAt > 3 * MINUTE) Reply.No(status) else if (bad && g.what == "1/5") { delay(20_000); Reply.Line("cut", 100) } else null }
        e.add(listOf(c, d)); delay(8 * MINUTE); bad = false; delay(20 * MINUTE); val s = e.chapters.value[c.key]!!
        assertNull(r.wrong(e, c), "gaps ${s.gaps}, ${s.why}, second chapter ${e.state(d)} ${e.why(d)}")
    }
    @Test fun `addresses that run out on a bad line, 410`() = expiry(410)
    @Test fun `addresses that run out on a bad line, 401`() = expiry(401)
    @Test fun `addresses that run out on a bad line, 403`() = expiry(403)

    private fun blip(rps: Double, s: Int, days: Long = 2 * DAY) = rig { r ->
        val w = r.add("web", Limits(rps, 2)); val c = w.chapter("1", 30); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.done >= 8 }
        val from = r.now; r.line = { if (r.now - from < s * SECOND) Reply.No(404) else null }; delay(2 * MINUTE)
        val x = e.chapters.value[c.key]!!; delay(days); val y = e.chapters.value[c.key]!!
        assertEquals("READY 30 0", "${y.state} ${y.done} ${y.gaps}", "$rps/s, 404 for $s s. After 2 min ${x.state} gaps ${x.gaps} ${x.why} until +${x.until?.let { (it - r.clock.wall() + days) / MINUTE }} min, after ${days / HOUR} h ${y.state} gaps ${y.gaps}")
    }
    @Test fun `a few seconds of 404`() = blip(1.0, 5)
    @Test fun `a few seconds of 404, quicker source`() = blip(5.0, 2)
    @Test fun `ten seconds of 404`() = blip(2.0, 10, 12 * HOUR)

    @Test fun `a few seconds of 502 while somebody reads`() = rig { r ->
        val w = r.add("web", Limits()); val c = w.chapter("1", 30); val e = r.engine(); host(e); e.open(c); r.until { e.chapters.value[c.key]!!.done >= 5 }
        val from = r.now; r.line = { if (r.now - from < 10 * SECOND) Reply.No(502) else null }; r.until(DAY) { e.state(c) == State.READY }
        assertTrue(r.now - from < 5 * MINUTE, "whole after ${(r.now - from) / 1000} s")
    }
    @Test fun `when the source was at fault its chapters come back with it`() = rig { r ->
        val all = (1..6).map { r.source.chapter("$it", 10) }; var bad = true; r.line = { if (bad) Reply.No(502) else null }
        val e = r.engine(); host(e); e.add(all); delay(9 * HOUR); bad = false; val back = r.now; r.until(3 * DAY) { all.all { e.state(it) == State.READY } }
        assertTrue(r.now - back < 2 * HOUR, "the last one was whole ${(r.now - back) / MINUTE} min after the server was back")
    }
    private fun second(after: Reply.No) = rig { r -> // two pages on their way, two answers
        val c = r.source.chapter("1", 10); val e = r.engine(); host(e); var n = 0
        r.line = { g -> if (g.page < 4) null else when (++n) { 1 -> { delay(100); Reply.No(429, 6 * HOUR) }; 2 -> { delay(200); after }; else -> null } }
        e.add(listOf(c)); r.until { n >= 2 }; val at = r.now; r.until(DAY) { n > 2 }; assertTrue(r.now - at >= 6 * HOUR - 1000, "asked to wait 6 h, waited ${(r.now - at) / 1000} s")
    }
    @Test fun `Retry-After, then a shorter one`() = second(Reply.No(503, 5000))
    @Test fun `Retry-After, then none`() = second(Reply.No(429))
    @Test fun `Retry-After 0 for ever`() = rig { r ->
        val c = r.source.chapter("1", 10); val e = r.engine(); host(e); r.line = { Reply.No(429, 0) }; e.add(listOf(c)); delay(10 * HOUR); assertTrue(r.fetched.size < 500, "${r.fetched.size} requests in 10 h")
    }
    private fun away(chapters: Int, timeout: Long, blink: Long?): Long { var out = 0L; rig { r ->
        val home = r.add("home", Limits(5.0, 2, local = true)); home.before = { delay(timeout); throw IOException("no route") }; r.bytesPerSecond = 200 // 5 s a page
        val a = (1..chapters).map { home.chapter("$it", 20) }; val b = (1..10).map { r.source.chapter("$it", 20) }
        if (blink != null) backgroundScope.launch { while (true) { delay(blink); r.net.value = Net(false); delay(1000); r.net.value = Net(true) } }
        val e = r.engine(); host(e); e.add(a + b); r.until(30 * DAY) { b.all { e.state(it) == State.READY } }; out = r.now / MINUTE }; return out }
    @Test fun `a home server out of reach does not slow down the others`() {
        val alone = away(0, 0, null); val t = listOf(away(30, 30_000, null), away(30, 110_000, null), away(1, 30_000, 2 * MINUTE), away(1, 110_000, 5 * MINUTE)); assertTrue(t.all { it < 2 * alone }, "alone $alone min, with a dead one in front $t min")
    }
    @Test fun `good wi-fi after a bad line`() = rig { r ->
        val c = r.source.chapter("1", 10); val e = r.engine(); host(e); var bad = true; r.net.value = Net(true, metered = true, wifi = false)
        r.line = { if (bad && it.page == 4) { delay(20_000); Reply.Line("cut", 5000) } else null }; e.add(listOf(c), onMobile = true)
        r.until(3 * DAY) { e.why(c) == Why.LINE_TOO_BAD }
        bad = false; r.net.value = Net(true); val back = r.now; r.until(3 * DAY) { e.state(c) == State.READY }; assertTrue(r.now - back < 10 * MINUTE, "one page, ${(r.now - back) / MINUTE} min after good wi-fi was there")
    }
    @Test fun `reasons while another chapter is being fetched`() = rig { r ->
        val t = r.add("t"); val y = t.chapter("y", 3); val x = r.source.chapter("x", 50); r.bytesPerSecond = 50; t.before = { throw SourceException(Problem.SIGN_IN, "x") }
        val e = r.engine(); host(e); e.add(listOf(y)); delay(MINUTE); assertEquals(Why.SIGN_IN, e.why(y)); e.open(x); delay(MINUTE); val a = e.why(y); e.pause(true); delay(MINUTE); assertEquals(listOf(Why.SIGN_IN, Why.PAUSED), listOf(a, e.why(y)))
    }
    @Test fun `a chapter that goes on is not shown as refused`() = rig { r ->
        val c = r.source.chapter("1", 20); r.bytesPerSecond = 20; val e = r.engine(); host(e); var bad = true; r.line = { if (bad) Reply.No(500) else null }; e.add(listOf(c)); r.until { e.why(c) == Why.PAGE_REFUSED }; bad = false
        r.until { e.chapters.value[c.key]!!.done >= 3 }; val s = e.chapters.value[c.key]!!; assertTrue(s.active); assertNull(s.why); assertNull(s.until)
    }
    @Test fun `the worker is told when the daily limit ends`() = rig { r ->
        val next = (1..5).map { r.source.chapter("$it", 10, size = 10_000) }; val e = r.engine(); r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, 250_000); e.nextUp(next); assertNotNull(e.work(MINUTE).until)
    }
    @Test fun `every page is here and the source hands out an empty list`() = rig { r ->
        val c = r.source.chapter("1", 5); val e = r.engine(); host(e); r.source.before = { if (r.fetched.size >= 5) emptyList() else null }; e.add(listOf(c)); delay(10 * DAY)
        assertEquals(State.READY, e.state(c), "${e.chapters.value[c.key]!!.let { "${it.done} of ${it.total} ${it.why}" }}")
    }
    @Test fun `pages called back count towards the daily limit`() = rig { r ->
        val c = (1..3).map { r.source.chapter("$it", 10) }; var sent = 0L; r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, 10_000_000)
        r.line = { g -> repeat(90) { delay(1000); sent += 15_000; g.arrived((it + 1) * 15_000L) }; null } // 1.35 MB in 90 s, two at once
        val e = r.engine(); host(e); e.nextUp(c); backgroundScope.launch { while (true) { delay(MINUTE); r.asleep += 30_000 } }; delay(10 * HOUR); assertTrue(sent < 20_000_000, "${sent / 1_000_000} MB, limit 10 MB")
    }

    @Test fun `a home server that is back gets the open chapter, although others are busy`() = rig { r ->
        val a = r.add("a", Limits(1.0, 2)); val b = r.add("b", Limits(1.0, 2)); r.bytesPerSecond = 50; val open = a.chapter("open", 10); val bulk = (1..30).map { b.chapter("$it", 20) }; var down = true
        a.before = { if (down) throw IOException("refused") else null }; val e = r.engine(); host(e); e.add(bulk); e.open(open); delay(HOUR / 2); down = false; val back = r.now
        r.until(HOUR) { e.state(open) == State.READY }; assertTrue(r.now - back < 10 * MINUTE, "${(r.now - back) / 1000} s after its server was back")
    }

    @Test fun `an address that has run out is renewed whatever the server calls it`() {
        for (answer in listOf(Reply.No(400), Reply.Body("<html>expired</html>".toByteArray()), Reply.No(500), Reply.No(403), Reply.No(410))) rig { r ->
            val c = r.source.chapter("1", 60, size = 500); r.bytesPerSecond = 4 /* 125 s a page */; val e = r.engine(); host(e); r.line = { if (r.now - it.listedAt > 15 * MINUTE) answer else null }
            e.add(listOf(c)); r.until(6 * HOUR) { e.state(c) == State.READY }; assertNull(r.wrong(e, c))
        }
    }

    @Test fun `a page that is missing for ten seconds is not given up`() = rig { r ->
        val c = r.source.chapter("1", 10); val e = r.engine(); host(e); var since = 0L
        r.line = { if (it.page == 3) { if (since == 0L) since = r.now; if (r.now - since < 10_000) Reply.No(404) else null } else null }
        e.add(listOf(c)); r.until(HOUR) { e.state(c) == State.READY }; assertNull(r.wrong(e, c))
    }

    @Test fun `30 pages that all lack their last bytes`() = rig { r ->
        val c = r.source.chapter("1", 30); r.source.chapters["1"]!!.forEach { it.bytes = it.bytes.copyOf(it.bytes.size - 4) }
        val e = r.engine(); host(e); e.add(listOf(c)); r.until(2 * DAY) { e.state(c) == State.READY }; assertTrue(r.fetched.size <= 30 * 5, "${r.fetched.size} fetches"); assertEquals(30, e.chapters.value[c.key]!!.flawed)
    }

    @Test fun `a broken page is not fetched over and over`() = rig { r ->
        val c = r.source.chapter("1", 10); r.source.chapters["1"]!![4].let { it.bytes = it.bytes.copyOf(500) }
        val e = r.engine(); host(e); e.add(listOf(c)); r.until(2 * DAY) { e.state(c) == State.READY }; assertTrue(r.fetched.count { it.page == 4 } <= 5, "${r.fetched.count { it.page == 4 }}")
    }

    @Test fun `a picture of an unknown kind does not hold its chapter back for ever, and a web page never gets in`() = rig { r ->
        val c = r.source.chapter("1", 4); val d = r.source.chapter("2", 4); val bmp = "BM".toByteArray() + ByteArray(500) { (it % 7).toByte() }; r.source.chapters["1"]!![1].bytes = bmp; r.source.chapters["2"]!![1].bytes = "<html>no</html>".toByteArray(); r.canShow = { !it.contentEquals(bmp) }
        val e = r.engine(); host(e); e.add(listOf(c, d)); r.until(3 * DAY) { e.state(c) == State.READY }; assertEquals(Flaw.CANNOT_SHOW, e.pages(c.key)[1].flaw); delay(10 * DAY); assertEquals(State.WANTED, e.state(d)); assertNull(e.pages(d.key)[1].path)
    }

    @Test fun `a decoder that throws`() = rig { r ->
        val c = r.source.chapter("1", 4); val d = r.source.chapter("2", 4); r.canShow = { if (it.contentEquals(r.source.chapters["1"]!![2].bytes)) throw OutOfMemoryError("no room") else if (it.contentEquals(r.source.chapters["1"]!![1].bytes)) error("cannot decode") else true }
        val e = r.engine(); host(e); e.add(listOf(c, d)); delay(HOUR); assertEquals(State.READY, e.state(d)); assertEquals(2, e.chapters.value[c.key]!!.flawed)
    }

    @Test fun `cuts that look like the end of a page are cuts`() = rig { r ->
        val all = (1..10).map { r.source.chapter("$it", 20, size = 5000) }; val rnd = Random(4); val e = r.engine(); host(e)
        r.line = { g -> delay(1000); if (rnd.nextInt(100) < 60) Reply.Body(r.source.chapters.getValue(g.chapter)[g.page].bytes.let { it.copyOf(100 + rnd.nextInt(it.size - 100)) }, sure = false) else null }
        e.add(all); r.until(3 * HOUR) { all.all { e.state(it) == State.READY } }; for (l in all) assertNull(r.wrong(e, l))
    }

    @Test fun `a good line is used soon after a bad night`() = rig { r ->
        val all = (1..3).map { r.source.chapter("$it", 10) }; val e = r.engine(); host(e); r.line = { if (r.now < 32 * HOUR) { delay(30_000); Reply.Line("cut", 100_000) } else null }
        e.add(all); delay(32 * HOUR); val n = r.fetched.size; assertTrue(n < 3 * 2 * 32 * 12, "$n"); r.until(90 * MINUTE) { all.all { e.state(it) == State.READY } }
    }

    @Test fun `a folder the disk cannot handle does not stop the others`() {
        val world = World(); var bad = "-"; fun fail(p: String) { if (bad in p) throw IOException("I/O error") }
        val disk = object : Disk by world.disk { override fun list(path: String): List<String> { fail(path); return world.disk.list(path) }; override fun rename(from: String, to: String) { fail(from); world.disk.rename(from, to) }; override fun delete(path: String) { fail(path); world.disk.delete(path) }; override fun sync(path: String) { fail(path); world.disk.sync(path) } }
        runTest(timeout = 5.minutes) {
            val r = Rig(this, world, disk = disk); val a = r.source.chapter("1", 3); val b = r.source.chapter("2", 3); val c = r.source.chapter("3", 3)
            var e = r.engine(); bad = a.key.id; val h = host(e); e.add(listOf(a, b)); r.until(2 * HOUR) { e.state(b) == State.READY }; assertEquals(Why.DISK_ERROR, e.why(a)); bad = "-"; r.until(DAY) { e.state(a) == State.READY }; h.cancel() // not to be saved
            bad = a.key.id; world.file("library/$bad/manifest.json")!!.data = ByteArray(9); r.boot++; e = r.engine(); host(e); e.add(listOf(c)); r.until(HOUR) { e.state(c) == State.READY } // not to be read back
        }
    }

    @Test fun `a list that is one page short now and then costs one page`() = rig { r ->
        val c = r.source.chapter("1", 20); val e = r.engine(); host(e); var n = 0
        r.source.before = { if (++n == 2) r.source.chapters["1"]!!.dropLast(1).mapIndexed { i, p -> yomu.source.PageRef("s|1|$i|${r.now}", p.name) } else null }
        r.line = { if (it.page == 9 && n == 1) Reply.No(403) else null }
        e.add(listOf(c)); r.until(HOUR) { e.state(c) == State.READY }; assertNull(r.wrong(e, c)); assertTrue(r.fetched.size <= 22, "${r.fetched.size}")
    }

    @Test fun `the speed is that of the line, not of one page`() = rig { r ->
        val all = (1..4).map { r.source.chapter("$it", 20, size = 100) }; var flying = 0; val e = r.engine(); host(e)
        r.line = { flying++; var got = 0.0; while (got < 100_000) { delay(100); got += 5000.0 / flying }; flying--; null } // 50,000 bytes a second for all together
        r.source.chapters.values.flatten().forEach { it.bytes = Pictures.png(it.hashCode(), 100_000) }; e.add(all); delay(MINUTE); assertTrue(e.pace.value.bytesPerSecond in 40_000..52_000, "${e.pace.value}")
    }

    @Test fun `signing in again does not cut short what the server asked for`() = rig { r ->
        val c = r.source.chapter("1", 5); val e = r.engine(); host(e); var n = 0; r.line = { when (++n) { 1 -> { delay(100); Reply.No(429, 2 * HOUR) }; 2 -> { delay(200); Reply.No(401) }; 3 -> Reply.No(401); else -> null } }
        e.add(listOf(c)); delay(MINUTE); e.signedIn("s"); delay(HOUR); assertTrue(n <= 3); assertEquals(Why.SERVER_BUSY, e.why(c)); r.until(3 * HOUR) { e.why(c) == Why.SIGN_IN || e.state(c) == State.READY }; e.signedIn("s"); r.until(3 * HOUR) { e.state(c) == State.READY }
    }
}
