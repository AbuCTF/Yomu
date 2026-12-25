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

class EngineTest {
    private fun rig(world: World = World(), rules: Rules = Rules(), body: suspend TestScope.(Rig) -> Unit) = runTest(timeout = 5.minutes) { val r = Rig(this, world, rules); body(r); assertEquals(emptyList(), r.errors) }
    private fun TestScope.host(e: Engine): Job = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }
    private suspend fun Rig.until(limit: Long = 7 * DAY, done: () -> Boolean) { val end = now + limit; while (!done()) { check(now < end) { "still not after ${limit / 1000} s: ${last?.chapters?.value?.values}, waiting ${last?.rest?.value}" }; delay(200) } }
    private fun Engine.state(l: Label) = chapters.value[l.key]?.state
    private fun Engine.why(l: Label) = chapters.value[l.key]?.why

    // ---- The normal way

    @Test fun `chapters arrive whole and in order`() = rig { r ->
        val all = (1..5).map { r.source.chapter("$it", 8) }; val e = r.engine()
        e.add(all)
        assertEquals(Rest(null), e.work(DAY))
        for (l in all) assertNull(r.wrong(e, l))
        assertEquals(all.flatMap { l -> (0 until 8).map { "${l.chapter}/$it" } }, r.fetched.map { it.what })
        assertEquals(emptyList(), r.world.disk.list("staging"))
    }

    @Test fun `a page can be read before its chapter is whole`() = rig { r ->
        val c = r.source.chapter("1", 10); r.bytesPerSecond = 500; val e = r.engine(); host(e)
        e.open(c); r.until { e.chapters.value[c.key]!!.done >= 3 }
        val pages = e.pages(c.key); assertEquals(10, pages.size)
        assertTrue(r.world.disk.read(pages[0].path!!).contentEquals(r.source.chapters["1"]!![0].bytes)); assertNull(pages[9].path)
    }

    @Test fun `an open chapter goes first, then the next ones, then the rest`() = rig { r ->
        val bulk = (1..3).map { r.source.chapter("bulk$it", 4) }; val next = (1..2).map { r.source.chapter("next$it", 4) }; val open = r.source.chapter("open", 4)
        r.bytesPerSecond = 1000; val e = r.engine(); host(e)
        e.add(bulk); r.until { r.fetched.size >= 2 }
        e.nextUp(next); e.open(open)
        r.until { e.chapters.value.values.all { it.state == State.READY } }
        assertEquals(listOf("bulk1", "open", "next1", "next2", "bulk1", "bulk2", "bulk3"), r.fetched.map { it.chapter }.fold(listOf()) { a, c -> if (a.lastOrNull() == c) a else a + c })
        assertEquals(6 * 4, r.fetched.map { it.what }.distinct().size); assertEquals(6 * 4, r.fetched.size)
    }

    @Test fun `no more requests than the source allows`() = rig { r ->
        val s = r.add("slow", Limits(requestsPerSecond = 0.5, atOnce = 1)); val c = s.chapter("1", 10); val e = r.engine(); e.add(listOf(c)); e.work(DAY)
        val times = (s.asked.map { it.first } + r.fetched.map { it.at }).sorted()
        assertTrue(times.zipWithNext().all { (a, b) -> b - a >= 2000 }, "$times"); assertNull(r.wrong(e, c))
    }

    @Test fun `the same chapter twice is fetched once, and several hosts do not get in each other's way`() = rig { r ->
        val c = r.source.chapter("1", 6); val e = r.engine(); val a = host(e); host(e)
        e.add(listOf(c)); e.add(listOf(c)); e.nextUp(listOf(c)); delay(30); a.cancel(); host(e)
        r.until { e.state(c) == State.READY }
        assertEquals(6, r.fetched.size); assertNull(r.wrong(e, c)); e.add(listOf(c)); delay(MINUTE); assertEquals(6, r.fetched.size)
    }

    @Test fun `without a host nothing runs, and stopping the last one loses only the pages on their way`() = rig { r ->
        val c = r.source.chapter("1", 10); r.bytesPerSecond = 1000; val e = r.engine(); e.add(listOf(c)); delay(HOUR); assertEquals(0, r.fetched.size)
        val h = host(e); r.until { e.chapters.value[c.key]!!.done >= 4 }; h.cancel(); delay(MINUTE); val n = r.fetched.size; delay(HOUR); assertEquals(n, r.fetched.size)
        e.work(DAY); assertNull(r.wrong(e, c)); assertTrue(r.fetched.size <= 12, "${r.fetched.size}")
    }

    // ---- A bad line

    @Test fun `drops, cuts and stalls never use up a try`() = rig { r ->
        val all = (1..3).map { r.source.chapter("$it", 10, size = 20_000) }; val rnd = Random(5); val e = r.engine(); e.add(all)
        r.line = { if (rnd.nextInt(100) < 70) { delay(rnd.nextLong(20_000)); Reply.Line("cut", rnd.nextLong(0, 2) * 5000) } else null }
        r.source.before = { if (rnd.nextInt(100) < 70) throw IOException("no route") else null }
        e.work(2 * DAY)
        for (l in all) assertNull(r.wrong(e, l))
        val took = e.pace.value.lastProgress - 1_800_000_000_000; assertTrue(took < 5 * HOUR, "took ${took / MINUTE} minutes")
    }

    @Test fun `hours without a connection cost nothing but the hours`() = rig { r ->
        val all = (1..4).map { r.source.chapter("$it", 5) }; val e = r.engine(); host(e); var dead = true
        r.line = { if (dead) { delay(30_000); Reply.Line("timeout") } else null }; r.source.before = { if (dead) { delay(30_000); throw IOException("timeout") } else null }
        e.add(all); delay(10 * HOUR); assertEquals(0, e.chapters.value.values.sumOf { it.done }); assertEquals(Why.NO_CONNECTION, e.why(all[0]) ?: Why.NO_CONNECTION)
        dead = false; val back = r.now; r.until { e.chapters.value.values.all { it.state == State.READY } }
        assertTrue(r.now - back < 2 * MINUTE, "took ${(r.now - back) / 1000} s after the line came back")
    }

    @Test fun `it goes on at once when the network is back`() = rig { r ->
        val c = r.source.chapter("1", 5); val e = r.engine(); r.net.value = Net(false); e.add(listOf(c)); host(e); delay(HOUR)
        assertEquals(Why.NO_CONNECTION, e.why(c)); assertEquals(0, r.source.asked.size)
        r.net.value = Net(true); delay(2000); assertNull(r.wrong(e, c))
    }

    @Test fun `one chapter that never answers does not hold up the others`() = rig { r ->
        val all = (1..4).map { r.source.chapter("$it", 5) }; val e = r.engine(); host(e)
        r.source.before = { if (it == "1") { delay(HOUR); null } else null }
        e.add(all); r.until(4 * HOUR) { all.drop(1).all { e.state(it) == State.READY } }
        assertEquals(State.WANTED, e.state(all[0])); r.source.before = { null }; r.until(2 * DAY) { e.state(all[0]) == State.READY }
    }

    @Test fun `one page that never answers does not hold up the others`() = rig { r ->
        val all = (1..4).map { r.source.chapter("$it", 5) }; val e = r.engine(); host(e)
        r.line = { if (it.what == "1/2") { delay(MINUTE); Reply.Line("timeout") } else null }
        e.add(all); r.until(4 * HOUR) { all.drop(1).all { e.state(it) == State.READY } }
        assertEquals(4, e.chapters.value[all[0].key]!!.done); r.line = { null }; r.until(2 * DAY) { e.state(all[0]) == State.READY }
    }

    @Test fun `a server that is switched off does not hold up other sources`() = rig { r ->
        val home = r.add("home", Limits(100.0, 2, local = true)); val a = home.chapter("a", 5); val b = r.source.chapter("b", 5); val e = r.engine(); host(e)
        home.before = { throw IOException("refused") }
        e.add(listOf(a, b)); r.until(10 * MINUTE) { e.state(b) == State.READY }; delay(MINUTE); assertEquals(Why.SERVER_NOT_REACHABLE, e.why(a) ?: Why.SERVER_NOT_REACHABLE)
        home.before = { null }; r.until(2 * MINUTE) { e.state(a) == State.READY }
    }

    @Test fun `a frozen app starts its pages again and blames nobody`() = rig { r ->
        val c = r.source.chapter("1", 6); r.bytesPerSecond = 300; val e = r.engine(); host(e); e.add(listOf(c)); var thaw = false
        r.until { e.chapters.value[c.key]!!.done >= 2 }
        r.line = { if (!thaw) { delay(20_000); Reply.Line("socket closed", 500) } else null }
        delay(4000); r.asleep += 2 * HOUR; thaw = true
        val from = r.now; r.until { e.state(c) == State.READY }; assertTrue(r.now - from < MINUTE, "${r.now - from}"); assertNull(r.wrong(e, c))
    }

    // ---- A bad server

    @Test fun `one page that is always refused lets the rest go on, and is tried again later`() = rig { r ->
        val all = (1..3).map { r.source.chapter("$it", 5) }; val e = r.engine(); host(e); var bad = true
        r.line = { if (bad && it.what == "1/2") Reply.No(500) else null }
        e.add(all); r.until(10 * MINUTE) { all.drop(1).all { e.state(it) == State.READY } }
        assertEquals(Why.PAGE_REFUSED, e.why(all[0])); assertEquals(4, e.chapters.value[all[0].key]!!.done); assertNotNull(e.chapters.value[all[0].key]!!.until)
        delay(MINUTE); assertEquals(6, r.fetched.count { it.what == "1/2" })
        bad = false; r.until(2 * HOUR) { e.state(all[0]) == State.READY }; assertNull(r.wrong(e, all[0]))
        assertEquals(1, r.fetched.count { it.what == "1/1" })
    }

    @Test fun `a source that refuses everything is left alone for longer and longer`() = rig { r ->
        val all = (1..30).map { r.source.chapter("$it", 20) }; val e = r.engine(); host(e); var bad = true
        r.line = { if (bad) Reply.Body("<html>Just a moment</html>".toByteArray()) else null }
        e.add(all); delay(6 * HOUR); assertTrue(r.fetched.size < 200, "${r.fetched.size} requests in six hours"); assertEquals(0, e.chapters.value.values.sumOf { it.done })
        bad = false; r.until(2 * DAY) { e.chapters.value.values.all { it.state == State.READY } }; for (l in all) assertNull(r.wrong(e, l))
    }

    @Test fun `too many requests means waiting as long as asked, also after a restart`() = rig { r ->
        val c = r.source.chapter("1", 5); var e = r.engine(); var h = host(e); var first = true
        r.line = { if (first && it.page == 2) { first = false; Reply.No(429, 40 * MINUTE) } else null }
        e.add(listOf(c)); r.until { !first }; val since = r.now; delay(5 * MINUTE); assertEquals(Why.SERVER_BUSY, e.why(c)); val n = r.fetched.size
        h.cancel(); e = r.engine(); h = host(e); e.start(); r.until { r.fetched.size > n }; assertTrue(r.now - since >= 40 * MINUTE - 1000); r.until { e.state(c) == State.READY }; assertNull(r.wrong(e, c))
    }

    @Test fun `an expired sign-in stops that source until the user is back`() = rig { r ->
        val c = r.source.chapter("1", 5); val other = r.add("t").chapter("1", 3); val e = r.engine(); host(e); var out = true
        r.source.before = { if (out) throw SourceException(Problem.SIGN_IN, "session is over") else null }
        e.add(listOf(c, other)); delay(DAY); assertEquals(1, r.source.asked.size); assertEquals(Why.SIGN_IN, e.why(c)); assertEquals(State.READY, e.state(other))
        out = false; e.signedIn("s"); delay(MINUTE); assertNull(r.wrong(e, c))
    }

    @Test fun `addresses that run out are asked for again`() = rig { r ->
        val c = r.source.chapter("1", 30); r.bytesPerSecond = 100; val e = r.engine(); e.add(listOf(c))
        r.line = { if (r.now - it.listedAt > MINUTE) Reply.No(403) else null }
        e.work(DAY); assertNull(r.wrong(e, c)); assertTrue(r.source.asked.size in 3..14, "${r.source.asked.size}")
    }

    @Test fun `a page the source has lost becomes a gap, and many lost pages stop the chapter`() = rig { r ->
        val a = r.source.chapter("a", 6); val b = r.source.chapter("b", 10); val e = r.engine()
        r.line = { if (it.what == "a/3" || it.chapter == "b" && it.page > 4) Reply.No(404) else null }
        e.add(listOf(a, b)); host(e); delay(10 * MINUTE); assertEquals(State.WANTED, e.state(a)); assertEquals(Why.PAGES_GONE, e.why(a)); assertEquals(5, e.chapters.value[a.key]!!.done); delay(3 * HOUR)
        val s = e.chapters.value[a.key]!!; assertEquals(State.READY, s.state); assertEquals(1, s.gaps); assertEquals(5, s.done); assertEquals(Flaw.GONE, e.pages(a.key)[3].flaw); assertNull(e.pages(a.key)[3].path)
        assertEquals(State.WANTED, e.state(b)); assertEquals(Why.PAGES_GONE, e.why(b))
        r.line = { null }; e.verify(listOf(a.key)); e.retry(listOf(b.key)); delay(HOUR); assertNull(r.wrong(e, a)); assertNull(r.wrong(e, b))
    }

    @Test fun `a page that is broken at the source is kept after a day, and marked`() = rig { r ->
        val c = r.source.chapter("1", 4, size = 5000); val broken = r.source.chapters["1"]!![2].bytes.copyOf(3000); val e = r.engine(); host(e)
        r.line = { if (it.page == 2) Reply.Body(broken) else null }
        e.add(listOf(c)); delay(20 * HOUR); assertEquals(State.WANTED, e.state(c)); assertEquals(3, e.chapters.value[c.key]!!.done)
        r.until(3 * DAY) { e.state(c) == State.READY }; assertEquals(1, e.chapters.value[c.key]!!.flawed); assertEquals(Flaw.DAMAGED, e.pages(c.key)[2].flaw)
        val n = r.fetched.size; e.verify(listOf(c.key)); delay(MINUTE); assertEquals(n + 1, r.fetched.size); assertEquals(0, e.chapters.value[c.key]!!.toFix); assertEquals(Flaw.DAMAGED, e.pages(c.key)[2].flaw)
        r.line = { null }; e.verify(listOf(c.key)); delay(MINUTE); assertNull(r.wrong(e, c)); assertEquals(0, e.chapters.value[c.key]!!.flawed)
    }

    @Test fun `half a picture is never kept as a page`() = rig { r ->
        val c = r.source.chapter("1", 12, size = 5000); val rnd = Random(2); val e = r.engine()
        r.line = { g -> if (rnd.nextInt(3) == 0) Reply.Body(r.source.chapters["1"]!![g.page].bytes.let { it.copyOf(rnd.nextInt(it.size)) }) else null }
        e.add(listOf(c)); e.work(2 * DAY); assertNull(r.wrong(e, c))
    }

    @Test fun `size and checksum from the source are believed`() = rig { r ->
        val c = r.source.chapter("1", 3); val truth = Pictures.png(77); val old = Pictures.png(78)
        r.source.chapters["1"]!![1] = FakePage("x", truth) { copy(sha256 = sha256(truth).uppercase()) }; var stale = true; val e = r.engine()
        r.line = { if (it.page == 1 && stale) { stale = false; Reply.Body(old) } else null }
        e.add(listOf(c)); e.work(DAY); assertNull(r.wrong(e, c))
    }

    @Test fun `a source with a bug, or a removed one, only stops itself`() = rig { r ->
        val gone = Label(yomu.source.ChapterKey("removed", "x", "1")); val a = r.add("buggy"); val bad = a.chapter("1", 3); val good = r.source.chapter("1", 3); val e = r.engine(); host(e)
        a.before = { error("unexpected letter at 0") }; e.add(listOf(gone, bad, good)); r.until(10 * MINUTE) { e.state(good) == State.READY }; assertEquals(Why.SOURCE_MISSING, e.why(gone)); r.until(HOUR) { e.why(bad) == Why.PAGE_REFUSED }
    }

    // ---- Changes at the source

    @Test fun `pages added while downloading are not missed`() = rig { r ->
        val c = r.source.chapter("1", 5); val e = r.engine(); e.add(listOf(c)); var once = true
        r.line = { if (it.page == 3 && once) { once = false; r.source.chapters["1"]!! += FakePage("late", Pictures.png(99)) }; null }
        e.work(DAY); assertNull(r.wrong(e, c)); assertEquals(6, e.pages(c.key).size); assertEquals(6, r.fetched.size)
    }

    @Test fun `a page put in front moves the others, so the chapter is fetched anew`() = rig { r ->
        val c = r.source.chapter("1", 5); val e = r.engine(); e.add(listOf(c)); var once = true
        r.line = { if (it.page == 3 && once) { once = false; r.source.chapters["1"]!!.add(0, FakePage("cover", Pictures.png(99))) }; null }
        e.work(DAY); assertNull(r.wrong(e, c))
    }

    @Test fun `repairing a chapter whose page list has changed replaces all of it in one step`() = rig { r ->
        val c = r.source.chapter("1", 5); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; val before = e.pages(c.key)
        r.source.chapters["1"] = MutableList(7) { FakePage("v2-$it", Pictures.png(500 + it)) }; r.bytesPerSecond = 200
        r.world.file(before[2].path!!)!!.data = ByteArray(9); e.verify(listOf(c.key)); r.until { r.fetched.size > 8 }
        assertEquals(5, e.pages(c.key).size); assertEquals(State.READY, e.state(c)); r.until { r.wrong(e, c) == null }; assertEquals(8, r.world.disk.list("library/${c.key.id}").size)
    }

    @Test fun `a stand-in picture is found out, a credits page is left alone`() = rig { r ->
        val standIn = Pictures.png(4040); val credits = Pictures.png(5050); val all = (1..4).map { r.source.chapter("$it", 5) }
        for (l in all) r.source.chapters.getValue(l.chapter)[4].bytes = credits
        val e = r.engine(); host(e); var limited = true
        r.line = { if (limited && it.page == 1) Reply.Body(standIn) else null }
        e.add(all.take(2)); r.until { all.take(2).all { e.state(it) == State.READY } }; assertNotNull(r.wrong(e, all[0]))
        r.line = { if (limited && it.page == 1) { if (it.chapter == "3" && r.fetched.count { g -> g.what == "3/1" } > 1) limited = false; if (limited) Reply.Body(standIn) else null } else null }
        e.add(all.drop(2)); r.until { all.all { r.wrong(e, it) == null } }; delay(HOUR)
        assertEquals(1, r.fetched.groupingBy { it.what }.eachCount().filter { it.key.endsWith("/4") }.values.sum() - 4)
    }

    // ---- What the user does

    @Test fun `cancelling wins at every moment, and asking again works`() {
        for (at in 0..60) rig { r ->
            val c = r.source.chapter("1", 6); val d = r.source.chapter("2", 3); r.bytesPerSecond = 2000; val e = r.engine(); host(e); e.add(listOf(c, d)); delay(at * 80L)
            e.delete(listOf(c.key)); assertNull(e.chapters.value[c.key]); assertEquals(emptyList(), e.pages(c.key))
            assertTrue(c.key.id !in r.world.disk.list("library") + r.world.disk.list("staging") + r.world.disk.list("trash"))
            if (at % 2 == 0) { delay(HOUR); assertNull(e.chapters.value[c.key]) }
            e.add(listOf(c)); r.until { e.state(c) == State.READY && e.state(d) == State.READY }; assertNull(r.wrong(e, c)); assertNull(r.wrong(e, d))
        }
    }

    @Test fun `pausing stops everything but the open chapter, also after a restart`() = rig { r ->
        val a = r.source.chapter("1", 5); val b = r.source.chapter("2", 5); r.bytesPerSecond = 1000; var e = r.engine(); val h = host(e); e.add(listOf(a, b)); r.until { r.fetched.size >= 2 }
        e.pause(true); delay(100); val n = r.fetched.size; delay(HOUR); assertEquals(n, r.fetched.size); assertEquals(Why.PAUSED, e.why(a))
        h.cancel(); e = r.engine(); e.start(); assertTrue(e.paused.value); host(e); delay(HOUR); assertEquals(n, r.fetched.size)
        e.open(b); r.until { e.state(b) == State.READY }; assertEquals(State.WANTED, e.state(a)); e.pause(false); r.until { e.state(a) == State.READY }
    }

    @Test fun `verify finds a bad page and fetches only that one`() = rig { r ->
        val c = r.source.chapter("1", 8); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; val n = r.fetched.size
        val f = r.world.file(e.pages(c.key)[5].path!!)!!; f.data = f.data.copyOf().also { it[60] = (it[60] + 1).toByte() }
        e.verify(listOf(c.key)); r.until { r.wrong(e, c) == null }; assertEquals(listOf("1/5"), r.fetched.drop(n).map { it.what }); assertEquals(9, r.world.disk.list("library/${c.key.id}").size)
    }

    @Test fun `a page on screen is not pulled away by a repair`() = rig { r ->
        val c = r.source.chapter("1", 4); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }
        e.open(c); val shown = e.pages(c.key)[1].path!!; r.world.file(shown)!!.data = ByteArray(5); e.verify(listOf(c.key)); r.until { r.wrong(e, c) == null }
        assertTrue(r.world.disk.exists(shown)); assertTrue(e.pages(c.key)[1].path != shown); e.close(c.key); assertTrue(!r.world.disk.exists(shown))
    }

    @Test fun `opening a chapter with a missing file fetches that file`() = rig { r ->
        val c = r.source.chapter("1", 4); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; val n = r.fetched.size
        r.world.dir("library/${c.key.id}")!!.kids.remove("0002.png"); e.open(c); r.until { r.wrong(e, c) == null }; assertEquals(n + 1, r.fetched.size)
    }

    @Test fun `chosen chapters can be moved to the front`() = rig { r ->
        val all = (1..5).map { r.source.chapter("$it", 2) }; val e = r.engine(); e.add(all); e.first(listOf(all[3].key, all[2].key)); e.work(DAY)
        assertEquals(listOf("4", "3", "1", "2", "5"), r.fetched.map { it.chapter }.distinct())
    }

    // ---- Mobile data

    @Test fun `mobile data is used only as agreed`() = rig { r ->
        val bulk = r.source.chapter("bulk", 5); val agreed = r.source.chapter("agreed", 5); val next = r.source.chapter("next", 5); val open = r.source.chapter("open", 5); val e = r.engine(); host(e); r.net.value = Net(true, metered = true, wifi = false)
        e.add(listOf(bulk)); e.nextUp(listOf(next)); delay(HOUR); assertEquals(0, r.fetched.size); assertEquals(Why.NEEDS_WIFI, e.why(bulk)); assertEquals(Why.NEEDS_WIFI, e.why(next))
        e.open(open); delay(MINUTE); assertEquals(State.READY, e.state(open)); e.add(listOf(agreed), onMobile = true); delay(MINUTE); assertEquals(State.READY, e.state(agreed)); assertEquals(10, r.fetched.size)
        r.settings.value = Settings(nextUpOnMobile = true); delay(MINUTE); assertEquals(State.READY, e.state(next)); assertEquals(State.WANTED, e.state(bulk))
        r.net.value = Net(true); delay(MINUTE); assertEquals(State.READY, e.state(bulk))
    }

    @Test fun `reading ahead stops at the daily limit and goes on the next day`() = rig { r ->
        val next = (1..5).map { r.source.chapter("$it", 10, size = 10_000) }; val e = r.engine(); host(e); r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, 250_000)
        e.nextUp(next); delay(2 * HOUR); assertTrue(r.fetched.size in 24..27, "${r.fetched.size}"); delay(DAY); assertTrue(r.fetched.size in 49..53, "${r.fetched.size}")
    }

    @Test fun `leaving wi-fi calls back what may not use mobile data`() = rig { r ->
        val c = r.source.chapter("1", 5); r.bytesPerSecond = 100; val e = r.engine(); host(e); e.add(listOf(c)); r.until { r.fetched.size >= 3 }; r.net.value = Net(true, metered = true, wifi = false); delay(100); assertTrue(!e.chapters.value[c.key]!!.active)
        val n = r.fetched.size; delay(HOUR); assertEquals(n, r.fetched.size); r.net.value = Net(true); r.until { e.state(c) == State.READY }
    }

    @Test fun `a server at home needs wi-fi, but not the internet`() = rig { r ->
        val home = r.add("home", Limits(100.0, 2, local = true)); val c = home.chapter("1", 3); val e = r.engine(); host(e); r.net.value = Net(online = false, wifi = false); e.add(listOf(c)); delay(HOUR); assertEquals(Why.NEEDS_WIFI, e.why(c))
        r.net.value = Net(online = false, wifi = true); delay(MINUTE); assertNull(r.wrong(e, c))
    }

    @Test fun `a tunnel leads to a server at home from anywhere, but over mobile data only after a yes`() = rig { r ->
        val home = r.add("home", Limits(100.0, 2, local = true)); val (c, d) = listOf("1", "2").map { home.chapter(it, 3) }; val e = r.engine(); host(e); r.net.value = Net(online = true, metered = true, wifi = false, tunnel = true)
        e.add(listOf(c)); delay(HOUR); assertEquals(Why.NEEDS_WIFI, e.why(c)); assertEquals(0, home.asked.size)
        e.add(listOf(c), onMobile = true); delay(MINUTE); assertNull(r.wrong(e, c))
        r.net.value = Net(online = true, wifi = false, tunnel = true); e.add(listOf(d)); delay(MINUTE); assertNull(r.wrong(e, d))
    }

    // ---- The disk and the database

    @Test fun `a full disk waits for room`() = rig { r -> r.bytesPerSecond = 1000
        val c = r.source.chapter("1", 6); val e = r.engine(); host(e); e.add(listOf(c)); r.until { r.fetched.size >= 2 }; r.world.full = true; delay(10 * MINUTE); r.until { e.why(c) == Why.DISK_ERROR }; val m = r.fetched.size; delay(5 * HOUR); assertTrue(r.fetched.size - m < 30, "${r.fetched.size - m} pages fetched for nothing"); r.world.full = false; r.until { e.state(c) == State.READY }; assertNull(r.wrong(e, c))
        val d = r.source.chapter("2", 6); r.world.room = 1000; e.add(listOf(d)); val n = r.fetched.size; delay(HOUR); assertEquals(n, r.fetched.size); assertEquals(Why.DISK_FULL, e.why(d)); r.world.room = 1L shl 40; r.until { r.wrong(e, d) == null }
    }

    @Test fun `a lost database is rebuilt from the files, without downloading`() = rig { r ->
        val all = (1..3).map { r.source.chapter("$it", 4) }; var e = r.engine(); e.add(all); e.work(DAY); val n = r.fetched.size
        r.world.forgetLedger(); e = r.engine(); e.start(); for (l in all) { assertNull(r.wrong(e, l)); assertEquals("Chapter ${l.chapter}", e.chapters.value[l.key]!!.label.chapterTitle) }; e.work(DAY); assertEquals(n, r.fetched.size)
    }

    @Test fun `files removed by somebody are reported and never fetched again without being asked`() = rig { r ->
        val c = r.source.chapter("1", 4); var e = r.engine(); e.add(listOf(c)); e.work(DAY); val n = r.fetched.size; val folder = r.world.dir("library")!!.kids.remove(c.key.id)!!
        e = r.engine(); e.start(); assertEquals(State.MISSING, e.state(c)); e.nextUp(listOf(c)); e.work(DAY); assertEquals(n, r.fetched.size)
        r.world.dir("library")!!.kids[c.key.id] = folder; e = r.engine(); e.start(); assertNull(r.wrong(e, c))
        r.world.dir("library")!!.kids.remove(c.key.id); e = r.engine(); e.add(listOf(c)); e.work(DAY); assertNull(r.wrong(e, c))
    }

    @Test fun `after the phone restarts every new chapter is read back once`() = rig { r ->
        val all = (1..3).map { r.source.chapter("$it", 4) }; var e = r.engine(); e.add(all); e.work(DAY); r.world.file(e.pages(all[1].key)[2].path!!)!!.let { it.data = ByteArray(it.data.size) }
        e = r.engine(); e.work(DAY); assertNotNull(r.wrong(e, all[1])) // the same size, so only a full read can tell
        r.boot++; val n = r.fetched.size; e = r.engine(); e.work(DAY); for (l in all) assertNull(r.wrong(e, l)); assertEquals(n + 1, r.fetched.size)
    }

    @Test fun `a page this phone cannot show is marked`() = rig { r -> val c = r.source.chapter("1", 3); r.canShow = { !it.contentEquals(r.source.chapters["1"]!![1].bytes) }; val e = r.engine(); e.add(listOf(c)); e.work(DAY); assertEquals(1, e.chapters.value[c.key]!!.flawed); assertEquals(Flaw.CANNOT_SHOW, e.pages(c.key)[1].flaw) }

    @Test fun `a wrong clock does not stop a chapter for ever`() = rig { r ->
        val c = r.source.chapter("1", 3); val e = r.engine(); host(e); var bad = true; r.line = { if (bad) Reply.No(500) else null }
        r.clockError = 3650 * DAY; e.add(listOf(c)); r.until(HOUR) { e.why(c) == Why.PAGE_REFUSED }; r.clockError = 0; bad = false; r.until(3 * DAY) { e.state(c) == State.READY }
    }

    @Test fun `a wait does not get longer when the clock is set back`() = rig { r ->
        val c = r.source.chapter("1", 3); val e = r.engine(); host(e); var busy = true; r.line = { if (busy) Reply.No(429, 5 * MINUTE) else null }
        r.clockError = 20 * HOUR; e.add(listOf(c)); r.until(HOUR) { e.why(c) == Why.SERVER_BUSY }; r.clockError = 0; busy = false; r.until(7 * MINUTE) { e.state(c) == State.READY }
        val d = r.source.chapter("2", 3); r.line = { Reply.No(500) }
        r.clockError = 20 * HOUR; e.add(listOf(d)); r.until(HOUR) { e.why(d) == Why.PAGE_REFUSED }; r.clockError = 0; r.line = { null }; r.until(65 * MINUTE) { e.state(d) == State.READY }
    }
}
