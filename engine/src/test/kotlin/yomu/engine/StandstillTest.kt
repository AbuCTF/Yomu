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

/** One page, one chapter or one site is in trouble. What the others get in the meantime, and what is left of it afterwards. */
class StandstillTest {
    private fun rig(world: World = World(), rules: Rules = Rules(), body: suspend TestScope.(Rig) -> Unit) = runTest(timeout = 5.minutes) { val r = Rig(this, world, rules); body(r) }
    private fun TestScope.host(e: Engine): Job = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }
    private suspend fun Rig.until(limit: Long = 7 * DAY, done: () -> Boolean) { val end = now + limit; while (!done()) { check(now < end) { "still not after ${limit / 1000} s: ${last?.chapters?.value?.values?.map { "${it.label.source}/${it.label.chapter} ${it.state} ${it.done}/${it.total} ${it.why}" }}" }; delay(200) } }
    private fun Engine.state(l: Label) = chapters.value[l.key]?.state
    private fun Engine.why(l: Label) = chapters.value[l.key]?.why

    /** Seven sites with two chapters each, behind [front]. Returns when the last of the seven had both, and the longest time without a request to any of them, in seconds. */
    private suspend fun TestScope.behind(r: Rig, front: List<Label>): Pair<Long, Long> {
        val rest = (1..7).map { r.add("site$it", Limits(1.0, 2)) }.let { all -> (1..2).flatMap { n -> all.map { it.chapter("$n", 5) } } }
        val e = r.engine(); host(e); e.add(front + rest); r.until(HOUR) { rest.all { e.state(it) == State.READY } }
        return r.now / 1000 to (listOf(0L) + r.fetched.filter { it.source.startsWith("site") }.map { it.at } ).zipWithNext { a, b -> b - a }.max() / 1000
    }
    @Test fun `a page that never answers does not hold up other sites`() = rig { r -> // seen on 2026-12-24: nothing came from seven other sites for two minutes
        val c = r.add("comic", Limits(2.0, 2)).chapter("1", 25); var n = 0; r.line = { if (it.what == "1/1" && n++ < 2) { delay(MINUTE); Reply.Line("timeout") } else null }
        val (all, gap) = behind(r, listOf(c)); assertTrue(gap < 30, "$gap s without a request to any other site, all whole after $all s"); r.until(5 * MINUTE) { r.last!!.state(c) == State.READY }
    }
    @Test fun `sites without any answer do not hold up the others`() { val t = (1..7).map { n -> var out = 0L to 0L; rig { r ->
        val dead = (1..n).flatMap { i -> r.add("dead$i", Limits(1.0, 2)).let { s -> s.before = { delay(MINUTE); throw IOException("timeout") }; (1..3).map { s.chapter("$it", 5) } } }; out = behind(r, dead) }; out }
        assertTrue(t.withIndex().all { (i, x) -> x.second < 20 * (i + 1) }, "1 to 7 silent sites in front: (whole after, longest gap) $t") }
    @Test fun `pictures without any answer do not hold up other sites`() = rig { r ->
        val dead = r.add("dead", Limits(1.0, 2)).let { s -> (1..3).map { s.chapter("$it", 5) } }; r.line = { if (it.source == "dead") { delay(MINUTE); Reply.Line("timeout") } else null }
        val (all, gap) = behind(r, dead); assertTrue(gap < 30, "$gap s without a request to any other site, all whole after $all s")
    }
    @Test fun `a site in trouble does not hold up the others`() {
        fun gap(story: (Rig, FakeSource) -> Unit): Long { var out = 0L; rig { r -> val s = r.add("bad", Limits(2.0, 2)); story(r, s); out = behind(r, (1..3).map { s.chapter("$it", 10) }).second }; return out }
        fun page(only: Int?, answer: suspend () -> Reply) = gap { r, _ -> r.line = { if (it.source == "bad" && (only == null || it.page == only)) answer() else null } }
        fun list(x: Exception) = gap { _, s -> s.before = { throw x } }
        val t = mapOf(
            "nothing" to gap { _, _ -> }, "one page refused" to page(4) { Reply.No(500) }, "one page damaged" to page(4) { Reply.Body(ByteArray(300)) }, "one page always cut" to page(4) { delay(1000); Reply.Line("cut", 500) },
            "every page refused" to page(null) { Reply.No(500) }, "every page cut" to page(null) { delay(5000); Reply.Line("cut", 500) }, "every list refused" to list(SourceException(Problem.BROKEN, "502")), "no connection" to list(IOException("refused")),
        )
        assertTrue(t.values.all { it < 25 }, "longest time without a request to seven other sites, in seconds: $t")
    }
    @Test fun `a page that hangs is asked for again once the later ones are here`() = rig { r ->
        val c = r.source.chapter("1", 25); var n = 0; r.line = { if (it.what == "1/1" && n++ == 0) { delay(MINUTE); Reply.Line("timeout") } else { delay(500); null } }
        val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; assertTrue(r.now < 25 * SECOND, "whole after ${r.now / 1000} s")
    }
    @Test fun `a page the server needs 50 seconds for arrives`() = rig { r ->
        val c = r.source.chapter("1", 100); r.line = { delay(if (it.what == "1/1") 50_000 else 500); null }
        val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; assertEquals(2, r.fetched.count { it.what == "1/1" }); assertTrue(r.now < 80 * SECOND, "whole after ${r.now / 1000} s")
    }
    @Test fun `a large page is not called back because small ones are quicker`() = rig { r ->
        val c = r.source.chapter("1", 40); r.line = { g -> if (g.page == 1) repeat(30) { delay(1000); g.arrived(it * 20_000L) } else delay(500); null }
        val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; assertEquals(40, r.fetched.size)
    }
    @Test fun `other sites wait as long as a chapter goes on beside a page that hangs`() = rig { r ->
        val c = r.add("comic", Limits(1.0, 2)).chapter("1", 40); val other = r.add("other").chapter("1", 5); r.line = { if (it.what == "1/1") { delay(MINUTE); Reply.Line("timeout") } else null }
        val e = r.engine(); host(e); e.add(listOf(c, other)); r.until { r.fetched.any { it.source == "other" } }; assertEquals(39, e.chapters.value[c.key]!!.done)
    }
    @Test fun `an open chapter gets its last page before others go on`() = rig { r ->
        val c = r.source.chapter("open", 3); val other = r.add("other").chapter("1", 9); var n = 0; r.bytesPerSecond = 50; r.line = { if (it.what == "open/2" && n++ == 0) Reply.No(500) else null } // 20 s a page
        val e = r.engine(); host(e); e.add(listOf(other)); e.open(c); r.until { e.state(c) == State.READY }; assertTrue(r.now < 65 * SECOND, "whole after ${r.now / 1000} s")
    }
    @Test fun `a site that was slow once does not hold up others for longer when it hangs`() = rig { r ->
        val c = r.add("comic", Limits(2.0, 2)).also { it.before = { delay(20_000); null } }.chapter("1", 6)
        r.line = { g -> if (g.source != "comic") null else if (g.page == 5) { delay(MINUTE); Reply.Line("timeout") } else { repeat(20) { delay(1000); g.arrived(it + 1L) }; null } }
        val rest = r.add("other").chapter("1", 5); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.done == 5 }; val at = r.now; e.add(listOf(rest))
        r.until { e.state(rest) == State.READY }; assertTrue(r.now - at < 20 * SECOND, "the other site waited ${(r.now - at) / 1000} s")
    }
    /** A slow line that all requests share, on which the first byte takes [first]. Returns seconds, the most requests with bytes on their way at once, and the bytes that were sent. */
    private fun late(first: Long, bytesPerSecond: Double): Triple<Long, Int, Long> { var out = Triple(0L, 0, 0L); rig { r ->
        val all = (1..4).map { r.add("site$it", Limits(1.0, 2)).also { s -> s.before = { delay(first); null } }.chapter("1", 6) }; var active = 0; var most = 0; var sent = 0.0
        r.line = line@{ g -> delay(first); active++; most = maxOf(most, active); try { var got = 0.0; var part = 0.0; var s = 0; while (got < 200_000) { delay(1000); got += bytesPerSecond / active; part += bytesPerSecond / active; sent += bytesPerSecond / active; g.arrived(got.toLong())
            if (++s % 60 == 0) { if (part / 60 < 1024) return@line Reply.Line("slower than 1024", got.toLong()); part = 0.0 } }; null } finally { active-- } }
        val e = r.engine(); host(e); e.add(all); r.until(DAY) { all.all { e.state(it) == State.READY } }; out = Triple(r.now / 1000, most, sent.toLong()) }; return out }
    @Test fun `a slow line on which every first byte is late`() {
        for (speed in listOf(3000.0, 10_000.0)) { val quick = late(1000, speed); val t = listOf(late(15_000, speed), late(25_000, speed)); val pure = 24 * 200_000L
            assertTrue(t.all { it.second <= 3 && it.third < pure * 11 / 10 && it.first < quick.first + 28 * 30 }, "at $speed bytes a second (seconds, at once, bytes of $pure): first byte after 1 s $quick, after 15 and 25 s $t") }
    }
    @Test fun `a slow line that says nothing for a minute does not get a request from every site`() = rig { r ->
        val all = (1..8).map { r.add("site$it", Limits(1.0, 2)).chapter("1", 5) }; r.bytesPerSecond = 40; var active = 0; var most = 0; var silent = false // 25 s a page
        r.line = { active++; try { while (silent) delay(500); null } finally { active-- } }; for (s in r.sources.values) s.before = { active++; try { while (silent) delay(500); null } finally { active-- } }
        val e = r.engine(); host(e); e.add(all); r.until { r.fetched.size == 4 }; silent = true; repeat(110) { delay(500); most = maxOf(most, active) }; silent = false; assertTrue(most <= 2, "$most requests at once")
        r.until { all.all { e.state(it) == State.READY } }
    }
    @Test fun `an opened chapter does not wait for another one of its site that gets no answer`() = rig { r ->
        val stuck = r.source.chapter("1", 5); val c = r.source.chapter("2", 5); r.source.before = { if (it == "1") { delay(MINUTE); throw IOException("timeout") } else null }
        val e = r.engine(); host(e); e.add(listOf(stuck)); delay(20 * SECOND); val at = r.now; e.open(c); r.until { e.state(c) == State.READY }; assertTrue(r.now - at < 5 * SECOND, "whole after ${(r.now - at) / 1000} s")
    }
    @Test fun `a page that hangs holds up its own site for seconds, too`() = rig { r ->
        val c = r.source.chapter("1", 5); val next = r.source.chapter("2", 25); r.line = { if (it.what == "1/4") { delay(MINUTE); Reply.Line("timeout") } else null }
        val e = r.engine(); host(e); e.add(listOf(c, next)); r.until { e.state(next) == State.READY }; assertTrue(r.now < 25 * SECOND, "the next chapter was whole after ${r.now / 1000} s")
    }
    @Test fun `an opened chapter does not wait for silent sites`() = rig { r ->
        val dead = (1..5).map { i -> r.add("dead$i", Limits(1.0, 2)).also { s -> s.before = { delay(MINUTE); throw IOException("timeout") } }.chapter("1", 5) }; val c = r.source.chapter("open", 5)
        val e = r.engine(); host(e); e.add(dead); delay(50 * SECOND); val at = r.now; e.open(c); r.until { e.state(c) == State.READY }; assertTrue(r.now - at < 5 * SECOND, "whole after ${(r.now - at) / 1000} s")
    }

    /** Silent chapters in front of a good one of the same site, and a worker that is stopped every nine minutes. Returns minutes. */
    private fun silent(n: Int, gone: Boolean): Long { var out = 0L; rig { r ->
        val w = r.add("web", Limits(1.0, 2)); val dead = (1..n).map { w.chapter("$it", 5) }; val good = w.chapter("good", 5); var e = r.engine()
        r.line = { if (it.chapter != "good") { delay(MINUTE); Reply.Line("timeout") } else null }; e.add(dead + good)
        while (r.now < 5 * DAY && e.state(good) != State.READY) { val h = launch { e.work(MINUTE) }; val end = r.now + 9 * MINUTE; while (h.isActive && r.now < end && e.state(good) != State.READY) delay(1000); h.cancel(); h.join(); if (e.state(good) == State.READY) break; delay(10_000); if (gone) { e = r.engine(); e.start() } }
        out = r.now / MINUTE }; return out }
    @Test fun `silent chapters in front of a good one of the same site`() {
        val t = listOf(false, true).map { gone -> (1..6).map { silent(it, gone) } }; assertTrue(t[0].withIndex().all { (i, x) -> x < 5 * (i + 1) } && t[1].all { it < 60 }, "minutes until it was whole, behind 1 to 6 silent ones: ${t[0]}, with a process that is gone after every run: ${t[1]}")
    }

    /** Two chapters the server always refuses, three good ones behind them, and an outage in which every one of the five has failed once. */
    private fun after(hours: Int, dead: Int): String { var out = ""; rig { r ->
        val bad = (1..2).map { r.source.chapter("b$it", 8) }; val good = (1..3).map { r.source.chapter("g$it", 8) }; val e = r.engine(); host(e); var down = true
        r.line = { if (it.chapter.startsWith("b")) Reply.No(dead) else if (down) Reply.No(502) else null }
        e.add(bad + good); delay(hours * HOUR); down = false; val n = r.fetched.size; val back = r.now
        while (r.now - back < 20 * DAY && good.any { e.state(it) != State.READY }) delay(MINUTE)
        out = "$hours h, HTTP $dead: ${good.count { e.state(it) == State.READY }} of 3 good ones whole ${(r.now - back) / HOUR} h later, requests ${r.fetched.drop(n).groupingBy { it.chapter }.eachCount()}" }; return out }

    @Test fun `two dead chapters do not close their source for ever after an outage`() {
        val t = listOf(after(1, 500), after(10, 500), after(10, 404)); assertTrue(t.all { "3 of 3" in it }, t.joinToString("; ")) }

    @Test fun `two dead chapters in front, and a worker whose process is gone when it is called again`() = rig { r ->
        val bad = (1..2).map { r.source.chapter("b$it", 8) }; val good = r.source.chapter("good", 5); r.line = { if (it.chapter != "good") Reply.No(500) else null }
        var e = r.engine(); e.add(bad + good); var runs = 0
        while (r.now < 20 * DAY && e.state(good) != State.READY) { val x = e.work(MINUTE); runs++; if (e.state(good) == State.READY) break; delay((x.until!! - r.clock.wall()).coerceAtLeast(0)); e = r.engine(); e.start() }
        assertTrue(e.state(good) == State.READY, "after ${r.now / DAY} days and $runs runs: requests for the good one ${r.source.asked.count { it.second == "good" }}, for the two in front ${r.fetched.size}") }

    @Test fun `opening a good chapter while two dead ones wait, the app was started again before`() = rig { r ->
        val bad = (1..2).map { r.source.chapter("$it", 8) }; var e = r.engine(); var h = host(e); r.line = { if (!it.chapter.startsWith("new")) Reply.No(500) else null }; e.add(bad); val t = ArrayList<Long>(); val rnd = Random(4)
        repeat(10) { i -> delay(6 * HOUR + rnd.nextLong(2 * HOUR)); h.cancel(); delay(SECOND); e = r.engine(); h = host(e); delay(SECOND); val n = r.source.chapter("new$i", 5); val at = r.now; e.open(n); r.until(DAY) { e.state(n) == State.READY }; t += (r.now - at) / MINUTE; e.close(n.key) }
        assertTrue(t.drop(1).all { it < 3 }, "minutes from opening a good chapter to having it: $t") } // the first one has to wait: nothing good has ever come from this source

    /** Twelve bad hours, a moment in which a few pages come, and twelve bad hours again. */
    private fun nights(chapters: Int, bad: suspend (Rig) -> Reply): String { var out = ""; rig { r ->
        val all = (1..chapters).map { r.source.chapter("$it", 30) }; val e = r.engine(); host(e); var down = true; r.bytesPerSecond = 100
        r.line = { if (down) bad(r) else null }; e.add(all, onMobile = true); delay(12 * HOUR); val first = r.fetched.size
        down = false; r.until(3 * HOUR) { r.fetched.size > first + 3 }; down = true; val n = r.fetched.size; delay(12 * HOUR); out = "$first ${r.fetched.size - n}" }; return out }

    @Test fun `the second bad night does not cost more than the first`() {
        val cut = nights(20) { delay(20_000); Reply.Line("cut", 100_000) }; val refused = nights(20) { Reply.No(502) }
        assertTrue(listOf(cut, refused).all { x -> val (a, b) = x.split(" ").map { it.toInt() }; b < a * 3 / 2 }, "pages asked for in the first and in the second night: cut after 100 kB $cut, answered with 502 $refused") }

    @Test fun `a few bad pages in front do not keep the others away for hours`() { val t = listOf(0, 4, 5, 8).map { n -> var out = 0L; rig { r ->
        val c = r.add("web", Limits(1.0, 2)).chapter("1", 60); val e = r.engine(); host(e); r.line = { if (it.page < n) Reply.No(500) else null }
        e.add(listOf(c)); r.until(20 * DAY) { e.chapters.value[c.key]!!.done == 60 - n }; out = r.now / MINUTE }; out }
        assertTrue(t.all { it < 60 }, "minutes until all the good pages of 60 were there, with 0, 4, 5 and 8 bad ones in front: $t") }

    @Test fun `the chapter that was nearly whole when the server went away comes back with it`() { val t = listOf(10, 17, 19).map { have -> var out = 0L; rig { r ->
        val w = r.add("web", Limits(1.0, 2)); val all = (1..5).map { w.chapter("$it", 20) }; val e = r.engine(); host(e); var down = false; r.line = { if (down) Reply.No(502) else null }
        e.add(all); r.until { e.chapters.value[all[0].key]!!.done >= have }; down = true; delay(9 * HOUR); down = false; val back = r.now
        r.until { e.state(all[0]) == State.READY }; out = (r.now - back) / MINUTE }; out }
        assertTrue(t.all { it < 90 }, "minutes after the server was back until the chapter was whole that had 10, 17 and 19 of its 20 pages before: $t") }

    @Test fun `five bad minutes, and a neighbour far behind that may not be downloaded`() = rig { r ->
        val a = r.add("a", Limits(1.0, 2)); val b = r.add("b", Limits(1.0, 2)); val x = a.chapter("x", 20); val y = a.chapter("y", 20); val bulk = (1..300).map { b.chapter("$it", 20) }; r.bytesPerSecond = 250; val e = r.engine(); host(e)
        a.before = { if (it == "y") throw SourceException(Problem.NOT_ALLOWED, "only to read online") else null }
        r.line = { if (it.source == "a" && r.now < 5 * MINUTE) Reply.No(502) else null }; e.add(listOf(x) + bulk + y); r.until { e.state(x) == State.READY }
        assertTrue(r.now < 30 * MINUTE, "the first of the queue was whole ${r.now / MINUTE - 5} min after its server was back, after ${bulk.count { e.state(it) == State.READY }} chapters of the other server") }

    @Test fun `the clock is set back and the worker is told when to come again`() = rig { r ->
        val all = (1..2).map { r.source.chapter("$it", 10) }; val e = r.engine(); r.line = { Reply.No(502) }; e.add(all); e.work(MINUTE)
        r.clockError -= DAY; val x = e.work(MINUTE); assertTrue(x.until!! - r.clock.wall() < 2 * HOUR, "come back in ${(x.until!! - r.clock.wall()) / MINUTE} min, for a pause of five minutes") }

    @Test fun `the time a chapter names is not over long before it goes on, while another source works`() = rig { r ->
        val a = r.add("a", Limits(1.0, 2)); val bad = (1..2).map { a.chapter("$it", 8) }; val e = r.engine(); host(e); r.line = { if (it.source == "a") Reply.No(500) else null }
        e.add(bad); delay(12 * HOUR); val n = r.fetched.size; r.until { r.fetched.size >= n + 6 }; delay(SECOND); r.bytesPerSecond = 1; e.open(r.source.chapter("long", 300)); delay(MINUTE); val told = e.chapters.value[bad[0].key]!!.until!! - r.clock.wall(); e.close(r.source.label("long").key); e.delete(listOf(r.source.label("long").key))
        val from = r.now; val m = r.fetched.size; r.until { r.fetched.drop(m).any { it.source == "a" } }; assertTrue(r.now - from < told + 2 * MINUTE, "said ${told / MINUTE} min, took ${(r.now - from) / MINUTE}") }

    /** 0: the engine runs while the wi-fi comes. 1: nobody runs it at that moment. 2: and the app was started again. */
    private fun waited(file: Boolean, how: Int): Long { var out = 0L; rig(rules = if (file) Rules(piece = 1000, cutWeighs = 16_000) else Rules()) { r ->
        val s = r.shelf("shelf"); s.ranges = false; val c = if (file) s.chapter("1", 300, size = 860) else r.source.chapter("1", 10); var e = r.engine(); val h = host(e); r.net.value = Net(true, metered = true, wifi = false)
        r.line = { g -> if (r.net.value.wifi) null else if (file) { for (i in 1..10) { delay(MINUTE); g.arrived(i * 6000L) }; Reply.Line("cut", 60_000) } else if (g.page == 4) { delay(20_000); Reply.Line("cut", 5000) } else null }
        e.add(listOf(c), onMobile = true); delay(3 * DAY); while (true) { val n = r.fetched.size; delay(20 * MINUTE); if (r.fetched.size == n) break } // it has just stepped aside again
        if (how > 0) { h.cancel(); delay(SECOND) }; r.net.value = Net(true); delay(SECOND); if (how == 2) e = r.engine(); if (how > 0) host(e); val back = r.now
        r.until { e.state(c) == State.READY }; out = (r.now - back) / MINUTE }; return out }

    @Test fun `good wi-fi that came while nothing was running`() {
        val t = listOf(false, true).map { file -> (0..2).map { waited(file, it) } }
        assertTrue(t.flatten().all { it < 10 }, "minutes on good wi-fi until the chapter was whole, with the engine running when it came, not running, and after a restart: pages ${t[0]}, a file in one go ${t[1]}") }
}
