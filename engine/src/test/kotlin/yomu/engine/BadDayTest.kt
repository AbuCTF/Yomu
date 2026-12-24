package yomu.engine

import java.io.IOException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import yomu.source.Limits
import yomu.source.Problem
import yomu.source.SourceException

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

    @Test fun `a server that works five minutes and refuses for twenty`() { val t = (0..24 step 4).map { phase -> var out = 0L; rig { r ->
        val c = r.add("web", Limits(1.0, 2)).chapter("1", 40); val e = r.engine(); host(e); r.line = { if ((r.now + phase * MINUTE) % (25 * MINUTE) < 5 * MINUTE) null else Reply.No(502) }
        e.add(listOf(c)); r.until(20 * DAY) { e.state(c) == State.READY }; out = r.now / MINUTE }; out }
        assertTrue(t.all { it < 100 }, "a chapter that needs 1 minute took $t minutes") }

    @Test fun `a server that refuses for 90 seconds does not cost an hour`() = rig { r ->
        val c = r.add("web", Limits()).chapter("1", 30); val e = r.engine(); host(e); e.open(c); r.until { e.chapters.value[c.key]!!.done >= 5 }
        val from = r.now; r.line = { if (r.now - from < 90 * SECOND) Reply.No(502) else null }; r.until(DAY) { e.state(c) == State.READY }
        assertTrue(r.now - from < 15 * MINUTE, "the open chapter was whole after ${(r.now - from) / MINUTE} min") }

    @Test fun `a server that refuses two of three requests`() { val t = (1..9).map { seed -> var out = 0L; rig { r ->
        val c = r.add("web", Limits(1.0, 2)).chapter("1", 50); val rnd = Random(seed); val e = r.engine(); host(e); r.line = { if (rnd.nextInt(3) > 0) Reply.No(500) else null }
        e.add(listOf(c)); r.until(9 * DAY) { e.state(c) == State.READY }; out = r.now / MINUTE }; out }
        assertTrue(t.sorted()[4] < 30, "50 pages, 3 minutes of requests, took $t minutes") }

    @Test fun `a source whose pages are always cut leaves the others their turn`() = rig { r ->
        val a = r.add("a", Limits(1.0, 2)); val cut = (1..10).map { a.chapter("$it", 20) }; val good = (1..3).map { r.source.chapter("$it", 5) }; val e = r.engine(); host(e); var bytes = 0L
        r.line = { if (it.source == "a") { delay(MINUTE); bytes += 120_000; Reply.Line("closed", 120_000) } else null } // 2 KB/s, and that server closes after a minute
        e.add(cut + good); delay(5 * DAY); assertEquals(15, good.sumOf { e.chapters.value[it.key]!!.done }, "pages of the other source in five days, ${bytes / 1_000_000} MB used for nothing") }

    @Test fun `chapters without pages do not close their source`() = rig { r ->
        val empty = (1..8).map { r.source.chapter("e$it", 0) }; val good = r.source.chapter("good", 5); val e = r.engine(); host(e)
        e.add(empty + good); delay(20 * DAY); assertEquals(State.READY, e.state(good), "after 20 days, ${e.why(good)}, ${r.source.asked.count { it.second == "good" }} requests for it, ${r.source.asked.size} for the others") }

    @Test fun `chapters that are always refused do not close their source for ever`() = rig { r ->
        val bad = (1..8).map { r.source.chapter("b$it", 8) }; val good = r.source.chapter("good", 5); val e = r.engine(); host(e); r.line = { if (it.chapter != "good") Reply.No(500) else null }
        e.add(bad + good); delay(20 * DAY); assertEquals(State.READY, e.state(good), "after 20 days, ${e.why(good)}, ${r.source.asked.count { it.second == "good" }} requests for it, ${r.source.asked.size + r.fetched.size} for the others") }

    @Test fun `two chapters with one bad page each do not close the source`() { val t = ArrayList<Long>(); val rnd = Random(4); rig { r ->
        val bad = (1..2).map { r.source.chapter("$it", 5) }; val e = r.engine(); host(e); r.line = { if (!it.chapter.startsWith("new") && it.page == 2) Reply.No(500) else null }; e.add(bad)
        repeat(20) { i -> delay(6 * HOUR + rnd.nextLong(2 * HOUR)); val n = r.source.chapter("new$i", 5); val at = r.now; e.open(n); r.until(DAY) { e.state(n) == State.READY }; t += (r.now - at) / MINUTE; e.close(n.key) } }
        assertTrue(t.all { it < 3 }, "minutes from opening a good chapter to having it: ${t.sorted()}") }

    @Test fun `the open chapter goes on when its server is back, with another one of that server far behind`() = rig { r ->
        val a = r.add("a", Limits(1.0, 2)); val b = r.add("b", Limits(1.0, 2)); r.bytesPerSecond = 50
        val open = a.chapter("open", 10); val later = a.chapter("later", 5); val bulk = (1..30).map { b.chapter("$it", 20) }; var down = true
        a.before = { if (down) throw IOException("refused") else null }; val e = r.engine(); host(e); e.add(bulk + later); e.open(open); delay(HOUR / 2); down = false; val back = r.now
        r.until(3 * DAY) { e.state(open) == State.READY }; assertTrue(r.now - back < 15 * MINUTE, "${(r.now - back) / MINUTE} min after its server was back") }

    @Test fun `signing in once is enough`() = rig { r ->
        val c = r.source.chapter("1", 10); val e = r.engine(); host(e); var session = 1; var valid = 1; val given = HashMap<Long, Int>(); var signIns = 0
        r.source.before = { given[r.now + 50] = session; null } // the key is in the headers of the page list
        r.line = { g -> if (given[g.listedAt] != valid) Reply.No(401) else null }; r.bytesPerSecond = 100; e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.done >= 3 }; valid = 2
        while (signIns < 20) { r.until(HOUR) { e.why(c) == Why.SIGN_IN || e.state(c) == State.READY }; if (e.state(c) == State.READY) break; delay(15 * SECOND); session = 2; signIns++; e.signedIn("s"); delay(300) }
        assertEquals(1, signIns) }

    private fun full(space: Long, size: Int) = rig {
        val world = World(); fun used(d: World.D): Long = d.kids.values.sumOf { if (it is World.D) used(it) else (it as World.F).data.size.toLong() }
        val r = Rig(this, world, Rules(piece = 1000, spareDisk = 10_000), disk = object : Disk by world.disk { override fun free() = space - used(world.root) }); val s = r.shelf("shelf"); val c = s.chapter("1", 10, size = size); val next = r.source.chapter("2", 3); val e = r.engine(); host(e)
        e.add(listOf(c, next)); delay(DAY); val x = e.chapters.value[c.key]!!
        assertEquals("READY READY", "${if (size > 5000) "READY" else e.state(c)} ${e.state(next)}", "file: ${x.done} of ${x.total} ${x.why}, ${space - used(world.root)} bytes free; next chapter: ${e.state(next)}") }

    @Test fun `work comes back although several servers do not answer`() { val t = listOf(1, 3, 6).map { n -> var out = 0L; rig { r ->
        val rnd = Random(1); val all = (1..n).map { r.add("x$it", Limits(1.0, 2)).also { s -> s.before = { delay(60_000 + rnd.nextLong(2000)); throw IOException("no answer") } }.chapter("1", 5) }
        val e = r.engine(); e.add(all); val h = launch { e.work(MINUTE) }; while (h.isActive && r.now < 2 * DAY) delay(1000); out = r.now / MINUTE; h.cancel() }; out }
        assertTrue(t.all { it < 30 }, "work(patience one minute) with 1, 3 and 6 dead servers came back after $t minutes") }

    @Test fun `the open chapter is not the last one when the picture server was silent`() = rig { r ->
        val w = r.add("web", Limits(1.0, 2)); val all = (1..8).map { w.chapter("$it", 30) }; val open = w.chapter("open", 60); val e = r.engine(); host(e); e.add(all); e.open(open); r.until { e.chapters.value[open.key]!!.done >= 5 }
        var dead = false; r.line = { if (dead) { delay(30_000); Reply.Line("no answer") } else null }
        for (i in 1..2) { dead = true; delay(20 * MINUTE); dead = false; if (i < 2) delay(5000) }; val back = r.now
        r.until(DAY) { e.state(open) == State.READY }; assertTrue(r.now - back < 5 * MINUTE, "whole ${(r.now - back) / MINUTE} min after the server was back, after ${all.count { e.state(it) == State.READY }} of 8 others") }

    @Test fun `a page that comes broken for ten minutes is looked at again in an hour`() { val t = listOf(false, true).map { first -> var out = 0L; rig { r ->
        val c = r.source.chapter("1", 10); val e = r.engine(); host(e); var from = -1L; var n = 0
        r.line = { g -> if (first && g.page == 9 && n++ < 20) Reply.Line("cut", 500) else if (g.page == 9) { if (from < 0) from = r.now; if (r.now - from < 10 * MINUTE) Reply.Body(r.source.chapters["1"]!![9].bytes.copyOf(500)) else null } else null }
        e.add(listOf(c)); r.until(3 * DAY) { e.state(c) == State.READY }; out = (r.now - from) / MINUTE }; out }
        assertTrue(t[1] <= t[0] + 10, "whole after ${t[0]} min; with 20 cuts before it: ${t[1]} min") }

    @Test fun `retry goes on at once when the disk has room again`() = rig { r -> r.bytesPerSecond = 1000
        val c = r.source.chapter("1", 6); val e = r.engine(); host(e); e.add(listOf(c)); r.until { r.fetched.size >= 2 }; r.world.full = true; delay(3 * HOUR + 21 * MINUTE); r.world.full = false; val at = r.now
        while (e.state(c) != State.READY) { e.retry(listOf(c.key)); e.open(c); delay(MINUTE) }; assertTrue(r.now - at < 2 * MINUTE, "whole ${(r.now - at) / MINUTE} min after there was room, with a retry every minute") }

    @Test fun `a page added while downloading is not missed when the last look fails for a while`() { val t = listOf(false, true).map { cuts -> var out: String? = ""; rig { r ->
        val c = r.source.chapter("1", 5); val e = r.engine(); host(e); var n = 0; var from = -1L
        r.line = { g -> if (cuts && g.page == 4 && n++ < 20) { delay(1000); Reply.Line("cut", 500) } else { if (g.page == 4 && from < 0) { from = r.now; r.source.chapters["1"]!! += FakePage("late", Pictures.png(99)) }; null } }
        r.source.before = { if (from >= 0 && r.now - from < 90 * SECOND) throw SourceException(Problem.BROKEN, "502") else null }
        e.add(listOf(c)); delay(2 * DAY); out = r.wrong(e, c) }; out }
        assertEquals(listOf<String?>(null, null), t, "without and with a bad line earlier") }

    @Test fun `silent chapters in front of a good one cost minutes each, not twice as long with every one`() { val t = listOf(2, 4, 6, 8).map { n -> var out = 0L; rig { r ->
        val w = r.add("web", Limits(1.0, 2)); val dead = (1..n).map { w.chapter("$it", 5) }; val good = w.chapter("good", 5); val e = r.engine(); host(e)
        r.line = { if (it.chapter != "good") { delay(MINUTE); Reply.Line("timeout") } else null } // their pictures are on a server that accepts the connection and says nothing, HttpFetcher gives up after 60 s
        e.add(dead + good); while (e.state(good) != State.READY && r.now < 5 * DAY) delay(MINUTE); out = r.now / MINUTE }; out }
        assertTrue(t[3] < 8 * 60, "a good chapter behind 2, 4, 6 and 8 silent ones was whole after $t minutes") }

    @Test fun `a line that is gone for half a minute does not send the host away`() = rig { r ->
        val w = r.add("web", Limits(1.0, 2)); val bad = w.chapter("bad", 5); val all = (1..60).map { w.chapter("$it", 20) }; val e = r.engine(); e.add(listOf(bad) + all); fun gone() = r.now in 9 * MINUTE until 9 * MINUTE + 30 * SECOND
        w.before = { if (gone()) { delay(5000); throw IOException("no route") } else null }; r.line = { if (gone()) { delay(5000); Reply.Line("no route") } else if (it.chapter == "bad" && it.page == 3) Reply.No(500) else null }
        val rest = e.work(MINUTE); assertEquals(60, all.count { e.state(it) == State.READY }, "work(patience one minute) came back ${r.now / 1000 - 540} s after the line went, and wants to be called again in ${rest.until?.let { (it - r.clock.wall()) / MINUTE }} min; chapters done") }
    @Test fun `a server that hangs is looked at again without anything from outside`() = rig { r ->
        val home = r.add("home", Limits(1.0, 2, local = true)); val c = home.chapter("1", 6); val e = r.engine(); e.add(listOf(c)); home.before = { delay(61_000); throw IOException("timeout") }
        val rest = e.work(MINUTE); assertNotNull(rest.until, "after ${r.now / 1000} s: $rest"); assertTrue(r.now >= 10 * MINUTE, "work came back after ${r.now / 1000} s") }

    @Test fun `the first two of the queue do not wait for 300 chapters of another server after five bad minutes`() = rig { r ->
        val a = r.add("a", Limits(1.0, 2)); val b = r.add("b", Limits(1.0, 2)); val mine = (1..2).map { a.chapter("$it", 20) }; val bulk = (1..300).map { b.chapter("$it", 20) }; r.bytesPerSecond = 250; val e = r.engine(); host(e)
        r.line = { if (it.source == "a" && r.now < 5 * MINUTE) Reply.No(502) else null }; e.add(mine + bulk); r.until { mine.all { e.state(it) == State.READY } }
        assertTrue(r.now < 30 * MINUTE, "whole ${r.now / MINUTE - 5} min after server a was back, after ${bulk.count { e.state(it) == State.READY }} chapters of server b") }
    @Test fun `first and retry bring a chapter to the front although it has failed before`() { val t = listOf<suspend (Engine, Label) -> Unit>({ e, c -> e.first(listOf(c.key)) }, { e, c -> e.retry(listOf(c.key)) }).map { call -> var out = 0L; rig { r ->
        val w = r.add("web", Limits(1.0, 2)); val all = (1..200).map { w.chapter("$it", 20) }; val e = r.engine(); host(e); r.line = { if (r.now < 5 * MINUTE) Reply.No(502) else null }
        e.add(all); delay(20 * MINUTE); val from = r.now; call(e, all[0]); r.until { e.state(all[0]) == State.READY }; out = (r.now - from) / MINUTE }; out }
        assertTrue(t.all { it < 3 }, "a chapter of 20 seconds was whole $t min after first() and after retry()") }

    @Test fun `three bad pages in front do not keep the other pages away`() = rig { r ->
        val c = r.source.chapter("1", 20); val e = r.engine(); host(e); r.line = { if (r.now < 5 * MINUTE || it.page < 3) Reply.No(500) else null }
        e.add(listOf(c)); delay(2 * DAY); assertEquals(17, e.chapters.value[c.key]!!.done, "pages after two days, pages asked for: ${r.fetched.filter { it.at > 5 * MINUTE }.map { it.page }.distinct()}") }

    @Test fun `two files in one go that are always cut cost less and less, like one`() { val t = listOf(1, 2).map { n -> var out = ""; rig(rules = Rules(piece = 1000, cutWeighs = 16_000)) { r ->
        val s = r.shelf("shelf"); s.ranges = false; val all = (1..n).map { s.chapter("$it", 300, size = 860) }; val used = LongArray(8); val zip = s.zip("1").size
        r.line = { g -> for (i in 1..10) { delay(MINUTE); g.arrived(i * 6000L) }; used[(r.now / DAY).toInt()] += 60_000L; Reply.Line("cut", 60_000) } // a fifth of the file each time
        val e = r.engine(); host(e); e.add(all); delay(7 * DAY); out = used.take(7).map { it / n / zip }.joinToString("+") }; out }
        assertTrue(t[1].split("+").sumOf { it.toInt() } <= 3 * t[0].split("+").sumOf { it.toInt() }, "used for nothing on seven days, in times the length of the file, for each: one file ${t[0]}, two files ${t[1]}") }
    @Test fun `a chapter with all its pages is saved although its source is gone and others wait for it too`() { for (others in listOf(0, 1, 5)) rig { r ->
        val c = r.source.chapter("1", 5); val more = (1..others).map { r.source.chapter("m$it", 8) }; val e = r.engine(); host(e); r.source.before = { if (r.fetched.size >= 5) throw SourceException(Problem.BROKEN, "502") else null }
        e.add(listOf(c) + more); delay(10 * DAY); assertEquals(State.READY, e.state(c), "after ten days, ${e.chapters.value[c.key]!!.done} of 5 pages here, $others others of that source waiting") } }

    @Test fun `seventy minutes of 404 do not cost a day`() = rig { r ->
        val w = r.add("web", Limits(1.0, 2)); val all = (1..12).map { w.chapter("$it", 20) }; val e = r.engine(); host(e); r.line = { if (r.now in 30 * SECOND until 70 * MINUTE) Reply.No(404) else null }
        e.add(all); r.until { all.all { e.state(it) == State.READY } }; assertTrue(r.now < 5 * HOUR, "the last of 12 chapters was whole ${r.now / HOUR} h after the start") }
    @Test fun `one minute without page lists does not cost a day`() = rig { r ->
        val w = r.add("web", Limits(1.0, 2)); val all = (1..100).map { w.chapter("$it", 10) }; val e = r.engine(); host(e); w.before = { if (r.now in 10 * MINUTE until 11 * MINUTE) throw SourceException(Problem.GONE, "404") else null }
        e.add(all); delay(12 * MINUTE); val hit = all.count { e.why(it) == Why.PAGES_GONE }; r.until { all.all { e.state(it) == State.READY } }; assertTrue(r.now < 5 * HOUR, "$hit chapters were set aside in that minute, the last one was whole ${r.now / HOUR} h after the start") }

    @Test fun `two chapters with a few pages that are always cut do not close their source, and cost no more than each alone`() { val n = ArrayList<Int>(); val t = listOf(1, 2).map { many -> val out = ArrayList<Long>(); rig { r ->
        val bad = (1..many).map { r.source.chapter("$it", 20) }; val e = r.engine(); host(e); val rnd = Random(4); r.line = { if (!it.chapter.startsWith("new") && it.page < 2) { delay(30_000); Reply.Line("closed", 500_000) } else null }; e.add(bad)
        repeat(20) { i -> delay(6 * HOUR + rnd.nextLong(2 * HOUR)); val x = r.source.chapter("new$i", 5); val at = r.now; e.nextUp(listOf(x)); r.until(DAY) { e.state(x) == State.READY }; out += (r.now - at) / MINUTE }; n += r.fetched.count { !it.chapter.startsWith("new") } / many }; out.sorted() }
        assertTrue(t[1].all { it < 3 } && n[1] < n[0] * 3 / 2, "minutes until a good chapter was whole, with one bad one ${t[0]}, with two ${t[1]}; requests for each bad one in six days: $n") }

    @Test fun `a host does not stay for hours for a server that hands out lists and no pages`() { val t = listOf(5, 100).map { n -> var out = 0L; rig { r ->
        val w = r.add("web", Limits(1.0, 2)); val all = (1..n).map { w.chapter("$it", 10) }; val e = r.engine(); r.line = { delay(30_000); Reply.Line("no answer") }; e.add(all); e.work(MINUTE); out = r.now / MINUTE }; out }
        assertTrue(t.all { it < 60 }, "work(patience one minute) came back after $t minutes with 5 and with 100 chapters, not one page had come") }

    // more
    @Test fun `the clock is set back while the source is left alone`() = rig { r ->
        val all = (1..2).map { r.source.chapter("$it", 10) }; val e = r.engine(); host(e); var bad = true; r.line = { if (bad) Reply.No(502) else null }; e.add(all); r.until(HOUR) { all.all { e.why(it) != null } }
        r.clockError -= DAY; bad = false; val back = r.now; r.until { all.all { e.state(it) == State.READY } }; assertTrue(r.now - back < 2 * HOUR, "${(r.now - back) / HOUR} h for a pause of five minutes") }
    @Test fun `a chapter that waits for its turn does not name a time that is over`() = rig { r ->
        val w = r.add("web", Limits(1.0, 2)); val all = (1..400).map { w.chapter("$it", 20) }; val e = r.engine(); host(e); r.line = { if (r.now < 5 * MINUTE) Reply.No(502) else null }; e.add(all); delay(100 * MINUTE)
        assertEquals(emptyList(), e.chapters.value.values.filter { it.until != null && it.until!! < r.clock.wall() }.map { "${it.label.chapter}: ${it.why} until ${(r.clock.wall() - it.until!!) / MINUTE} min ago" }) }
    @Test fun `a worker that comes when it is told to finds something to do`() = rig { r ->
        val w = r.add("web", Limits(1.0, 2)); val all = (1..30).map { w.chapter("$it", 10) }; val e = r.engine(); r.line = { Reply.No(502) }; e.add(all); var runs = 0; var idle = 0
        while (r.now < 5 * DAY) { val n = r.fetched.size + w.asked.size; val x = e.work(MINUTE); runs++; if (r.fetched.size + w.asked.size == n) idle++; delay((x.until!! - r.clock.wall()).coerceAtLeast(0)) }; assertTrue(idle < runs / 10, "$idle of $runs runs without a request") }
}
