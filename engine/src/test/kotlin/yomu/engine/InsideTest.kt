package yomu.engine

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import yomu.source.ChapterKey
import yomu.source.Limits
import yomu.source.Problem
import yomu.source.SourceException

/** Chapters that came inside the app. They need no line, and neither their site nor they hear of each other. */
class InsideTest {
    private fun rig(world: World = World(), rules: Rules = Rules(), body: suspend TestScope.(Rig) -> Unit) = runTest(timeout = 5.minutes) { body(Rig(this, world, rules)) }
    private fun TestScope.host(e: Engine): Job = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }
    private suspend fun Rig.until(limit: Long = 7 * DAY, step: Long = 200, done: () -> Boolean) { val end = now + limit; while (!done()) { check(now < end) { "still not after ${limit / 1000} s: ${last?.chapters?.value?.values}, ${last?.rest?.value}" }; delay(step) } }
    private fun Engine.why(l: Label) = chapters.value[l.key]?.why
    private fun Rig.inside(name: String, pages: Int = 5, from: FakeSource = source, anew: Boolean = false) = from.chapter(name, pages).also { from.ship(name, anew) }
    private fun Rig.mobile() = ledger.all()["n/mobile"]?.substringAfter(":")
    /** The app is closed, changed, and opened again. */
    private suspend fun TestScope.update(r: Rig, host: Job, change: () -> Unit): Pair<Engine, Job> { host.cancelAndJoin(); change(); val e = r.engine(); return e to host(e) }

    @Test fun `a chapter from the app arrives without a connection`() = rig { r ->
        r.net.value = Net(false); r.line = { Reply.Line("no line") }; val c = r.inside("1", 30); val far = r.source.chapter("2", 5); val e = r.engine(); val whys = HashSet<Why?>()
        backgroundScope.launch { e.chapters.collect { all -> all[c.key]?.let { whys += it.why } } }; host(e); e.add(listOf(far, c)); r.until(5 * SECOND) { r.wrong(e, c) == null }
        assertEquals(Why.NO_CONNECTION, e.why(far)); assertEquals(emptyList(), r.fetched); assertEquals(setOf<Why?>(null), whys, "what the screen said it was waiting for"); assertEquals(30, r.taken.size)
    }
    @Test fun `a chapter from the app arrives on mobile data, and none of it counts`() { for (next in listOf(false, true)) rig { r ->
        r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(next, 100); val c = r.inside("1", 30); val far = r.source.chapter("2", 5); val e = r.engine(); host(e)
        if (next) e.nextUp(listOf(c)) else e.add(listOf(far, c)); r.until(5 * SECOND) { r.wrong(e, c) == null }; if (!next) assertEquals(Why.NEEDS_WIFI, e.why(far)); assertNull(r.mobile())
    } }
    @Test fun `a chapter from the app arrives after the day's mobile data is used up`() = rig { r ->
        r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, 2500); val c = r.inside("1"); val far = (2..4).map { r.source.chapter("$it", 5) }; val e = r.engine(); host(e)
        e.nextUp(far); r.until(MINUTE) { e.why(far[2]) == Why.DAILY_LIMIT }; val used = r.mobile(); e.nextUp(far + c); r.until(5 * SECOND) { r.wrong(e, c) == null }; assertEquals(used, r.mobile()); assertEquals(Why.DAILY_LIMIT, e.why(far[2]))
    }
    @Test fun `trouble with its site does not hold up a chapter from the app, and the site hears nothing of it`() {
        val troubles = mapOf<String, Pair<suspend (Rig.Got) -> Reply?, suspend () -> Unit>>(
            "busy" to Pair({ Reply.No(429, HOUR) }, {}), "a password" to Pair({ null }, { throw SourceException(Problem.SIGN_IN, "401") }), "silent" to Pair({ delay(MINUTE); Reply.Line("timeout") }, {}),
            "no line" to Pair({ Reply.Line("refused") }, {}), "refuses all" to Pair({ Reply.No(500) }, {}), "always cut" to Pair({ delay(1000); Reply.Line("cut", 500) }, {}), "lists broken" to Pair({ null }, { throw SourceException(Problem.BROKEN, "502") }),
        )
        for ((name, t) in troubles) {
            fun asked(with: Boolean): List<Long> { var out = emptyList<Long>(); rig { r ->
                r.line = t.first; r.source.before = { t.second(); null }; val far = (1..4).map { r.source.chapter("$it", 12) }; val c = r.inside("in", 12); val more = (1..9).map { r.inside("in$it", 8) }
                val e = r.engine(); host(e); e.add(far); delay(10 * MINUTE); if (with) { val at = r.now; e.add(listOf(c)); r.until(10 * SECOND) { r.wrong(e, c) == null }; assertTrue(r.now - at < 2 * SECOND, "$name: whole after ${r.now - at} ms") }
                for (m in more) { delay(15 * MINUTE - r.now % (15 * MINUTE)); if (with) { e.add(listOf(m)); r.until(MINUTE) { r.wrong(e, m) == null } } }
                delay(3 * HOUR - r.now); out = (r.fetched.map { it.at } + r.source.asked.map { it.first }).sorted() }; return out }
            val without = asked(false); val with = asked(true)
            assertTrue(with.size in without.size * 9 / 10 - 1..without.size * 11 / 10 + 1, "$name: the site was asked ${without.size} times in three hours, and ${with.size} times with ten chapters from the app beside it")
        }
    }
    @Test fun `a sign-in that a site is waiting for stays when a chapter from the app arrives, is opened or tried again`() = rig { r ->
        r.source.before = { throw SourceException(Problem.SIGN_IN, "401") }; val far = r.source.chapter("1", 5); val c = r.inside("2"); val e = r.engine(); host(e); e.add(listOf(far)); r.until(MINUTE) { e.why(far) == Why.SIGN_IN }; val n = r.source.asked.size
        e.open(c); r.until(5 * SECOND) { r.wrong(e, c) == null }; e.close(c.key); e.retry(listOf(c.key)); e.verify(listOf(c.key)); delay(HOUR); assertEquals(Why.SIGN_IN, e.why(far)); assertEquals(n, r.source.asked.size)
    }
    @Test fun `opening a chapter from the app does not wake its site from a bad line`() = rig { r ->
        r.line = { delay(1000); Reply.Line("cut", 500) }; val far = (1..3).map { r.source.chapter("$it", 30) }; val c = r.inside("in"); val e = r.engine(); host(e); e.add(far); r.until(HOUR) { far.all { e.why(it) == Why.LINE_TOO_BAD } && r.ledger.all()["s/s"]?.contains("LINE_TOO_BAD") == true }
        val before = r.ledger.all()["s/s"]; e.open(c); r.until(5 * SECOND) { r.wrong(e, c) == null }; assertEquals(before, r.ledger.all()["s/s"])
    }
    @Test fun `a chapter from the app needs no pauses, and its site gets no more and no fewer requests`() = rig { r ->
        val slow = r.add("slow", Limits(0.1, 1)); val c = r.inside("in", 40, slow); val far = slow.chapter("1", 10); val e = r.engine(); host(e); e.add(listOf(far)); r.until(HOUR) { r.fetched.size >= 3 }; val at = r.now
        e.add(listOf(c)); r.until(10 * SECOND) { r.wrong(e, c) == null }; assertTrue(r.now - at < 2 * SECOND, "whole after ${r.now - at} ms"); r.until(HOUR) { r.wrong(e, far) == null }
        val gaps = r.fetched.map { it.at }.zipWithNext { a, b -> b - a }; assertTrue(gaps.all { it in 9_900..10_500 }, "time between two requests: $gaps")
    }
    @Test fun `a slow page in front does not hold up a chapter from the app`() { for (open in listOf(false, true)) rig { r ->
        r.bytesPerSecond = 20; val far = r.source.chapter("1", 9); val c = r.inside("in", 30); val e = r.engine(); host(e); if (open) e.open(far) else e.add(listOf(far)); r.until(HOUR) { r.fetched.size >= 5 }; val at = r.now
        e.add(listOf(c)); r.until(10 * SECOND) { r.wrong(e, c) == null }; assertTrue(r.now - at < 2 * SECOND, "whole after ${r.now - at} ms")
    } }
    @Test fun `a page of the app that hangs holds up neither the sites nor for ever the other chapters from the app`() = rig { r ->
        val c = r.inside("in", 5); val d = r.inside("in2", 5); val far = r.source.chapter("1", 20); r.app = { if (it.what == "in/2") { delay(5 * MINUTE); null } else null }; val e = r.engine(); host(e); e.add(listOf(c, d, far))
        r.until(10 * SECOND) { r.wrong(e, far) == null }; r.until(20 * SECOND) { r.wrong(e, d) == null }; r.until(6 * MINUTE) { r.wrong(e, c) == null }
    }
    @Test fun `pages from the app do not change how fast the line is thought to be`() = rig { r ->
        r.bytesPerSecond = 100; val far = r.source.chapter("1", 30); val more = (1..5).map { r.inside("in$it", 30) }; val e = r.engine(); host(e); e.add(listOf(far)); r.until(HOUR) { r.fetched.size >= 12 }; val at = r.now; val before = e.pace.value.bytesPerSecond
        for (m in more) { e.add(listOf(m)); r.until(5 * SECOND) { r.wrong(e, m) == null } }; assertTrue(before in 150..220, "$before"); assertTrue(e.pace.value.bytesPerSecond in before * 9 / 10..before * 11 / 10, "$before and then ${e.pace.value.bytesPerSecond} bytes a second")
        r.until(HOUR) { r.wrong(e, far) == null }; assertTrue(e.pace.value.bytesPerSecond in 150..220, "in the end ${e.pace.value.bytesPerSecond}")
    }
    @Test fun `pages from the app do not make a slow line look like a quick one`() = rig { r ->
        r.bytesPerSecond = 50; val far = r.source.chapter("1", 30); val e = r.engine(); host(e); e.add(listOf(far)); var most = 0; var now = 0; r.line = { now++; most = maxOf(most, now); delay(20 * SECOND); now--; null }
        r.until(HOUR) { r.fetched.size >= 6 }; most = 0; for (n in 1..5) { e.add(listOf(r.inside("in$n", 10))); delay(MINUTE) }; assertEquals(1, most, "requests at once on a line that needs 40 seconds for a page")
    }
    @Test fun `time in which only the app was asked is not time of the line`() = rig { r ->
        r.bytesPerSecond = 1000; val c = r.inside("in", 3); r.app = { delay(8 * SECOND); null }; val far = r.source.chapter("1", 5); val e = r.engine(); host(e); e.add(listOf(c)); delay(10 * SECOND); e.add(listOf(far)); r.until(MINUTE) { r.wrong(e, far) == null }
        assertTrue(e.pace.value.bytesPerSecond > 800, "${e.pace.value.bytesPerSecond} bytes a second")
    }

    @Test fun `a pause holds a chapter from the app too, except an open one`() = rig { r ->
        val c = r.inside("1"); val d = r.inside("2"); val e = r.engine(); host(e); e.pause(true); e.add(listOf(c, d)); delay(MINUTE); assertEquals(Why.PAUSED, e.why(c)); assertEquals(0, r.taken.size)
        e.open(d); r.until(5 * SECOND) { r.wrong(e, d) == null }; assertEquals(Why.PAUSED, e.why(c)); e.pause(false); r.until(5 * SECOND) { r.wrong(e, c) == null }
    }
    @Test fun `a full phone holds a chapter from the app too`() = rig { r ->
        val c = r.inside("1"); r.world.room = 1000; val e = r.engine(); host(e); e.add(listOf(c)); delay(MINUTE); assertEquals(Why.DISK_FULL, e.why(c)); assertEquals(0, r.taken.size); r.world.room = Long.MAX_VALUE / 4; r.until(3 * MINUTE) { r.wrong(e, c) == null }
    }
    @Test fun `a damaged page in the app is not taken for a good one`() = rig { r ->
        val c = r.inside("1"); val good = r.source.inside.getValue("1")[2].bytes; r.app = { if (it.page == 2) Reply.Body(good.copyOf(good.size / 2)) else null }; val e = r.engine(); host(e); e.add(listOf(c)); delay(HOUR); assertEquals(State.WANTED, e.chapters.value[c.key]?.state)
        assertEquals(Why.PAGE_REFUSED, e.why(c)); r.until(3 * DAY) { e.chapters.value[c.key]?.state == State.READY }; assertEquals(1, e.chapters.value[c.key]?.flawed)
    }
    @Test fun `a page that the app cannot read is no trouble with the line`() = rig { r ->
        r.app = { if (it.what == "1/2") Reply.Line("a file in the app cannot be read") else null }; val c = r.inside("1"); val d = r.inside("2"); val far = r.source.chapter("3", 20); val e = r.engine(); val whys = HashSet<Why?>()
        backgroundScope.launch { e.chapters.collect { all -> all[c.key]?.let { whys += it.why } } }; host(e); e.add(listOf(c, d, far)); r.until(10 * SECOND) { r.wrong(e, d) == null && r.wrong(e, far) == null }; delay(2 * HOUR); assertEquals(setOf(null, Why.PAGE_REFUSED), whys)
        assertTrue(r.taken.count { it.what == "1/2" } < 30, "${r.taken.count { it.what == "1/2" }} tries in two hours"); r.app = { null }; e.retry(listOf(c.key)); r.until(5 * SECOND) { r.wrong(e, c) == null }
    }
    @Test fun `a chapter from the app is never busy and never wants a password`() { for (p in listOf(Problem.SIGN_IN, Problem.BUSY)) for (list in listOf(true, false)) rig { r ->
        val c = r.source.chapter("1", 5); val real = r.source; var odd = true
        val s = object : FakeSource("s", r) { override suspend fun pages(chapter: ChapterKey) = if (odd && list) throw SourceException(p, "x", DAY) else super.pages(chapter) }; s.chapters += real.chapters; s.ship("1"); r.sources["s"] = s
        r.app = { if (odd && !list) Reply.No(if (p == Problem.BUSY) 429 else 401, DAY) else null }; val e = r.engine(); host(e); e.add(listOf(c)); delay(MINUTE); odd = false; r.until(20 * MINUTE) { r.wrong(e, c) == null }; assertTrue(r.ledger.all().keys.none { it.startsWith("s/") })
    } }

    @Test fun `a saved chapter from the app is repaired without a connection`() = rig { r ->
        r.net.value = Net(false); val c = r.inside("1"); val e = r.engine(); host(e); e.add(listOf(c)); r.until(5 * SECOND) { r.wrong(e, c) == null }; r.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(9)
        e.verify(listOf(c.key)); r.until(5 * SECOND) { r.wrong(e, c) == null }; assertEquals(6, r.taken.size)
    }
    @Test fun `a chapter that is no longer in the app goes on as a normal one`() { for (anew in listOf(false, true)) rig { r ->
        r.app = { delay(SECOND); null }; val c = r.inside("1", 20, anew = anew); r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, 1_000_000); val first = r.engine(); val h = host(first); first.nextUp(listOf(c)); r.until(MINUTE) { r.taken.size >= 9 }
        val (e, _) = update(r, h) { r.source.inside.clear() }; r.until(MINUTE) { r.wrong(e, c) == null }; assertTrue(r.taken.size <= 11)
        val far = r.fetched.map { it.page }; assertEquals((0..19).toList(), far.sorted()); assertEquals(far.sumOf { r.source.chapters.getValue("1")[it].bytes.size }.toString(), r.mobile())
    } }
    @Test fun `pages from the app and from the site are not mixed, even if they have no names`() { for (saved in listOf(false, true)) for (away in listOf(false, true)) rig { r ->
        val c = r.source.chapter("1", 12, named = false); fun ship() { r.source.inside["1"] = List(12) { FakePage(null, Pictures.png(500 + it, 400)) } }; if (away) ship(); r.app = { delay(SECOND); null }; r.line = { delay(SECOND); null }
        val first = r.engine(); val h = host(first); first.add(listOf(c)); if (saved) { r.until(MINUTE) { r.wrong(first, c) == null }; r.world.file(first.pages(c.key)[2].path!!)!!.data = ByteArray(9) } else r.until(MINUTE) { r.taken.size + r.fetched.size >= 6 }
        val (e, _) = update(r, h) { if (away) r.source.inside.clear() else ship() }; if (saved) e.verify(listOf(c.key)); r.until(MINUTE) { r.wrong(e, c) == null }; assertEquals(emptyList(), r.world.disk.list("staging"))
    } }
    @Test fun `a file that has arrived is unpacked, although the chapter is in the app now`() = rig(rules = Rules(piece = 1000)) { r ->
        val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 90, size = 100); val first = r.engine(); val h = host(first); first.add(listOf(c)); r.until(MINUTE, step = 1) { (first.chapters.value[c.key]?.let { !it.inMegabytes && it.done > 3 }) == true }
        val (e, _) = update(r, h) { shelf.ship("1", anew = true) }; r.until(5 * SECOND) { e.chapters.value[c.key]?.state == State.READY }; assertEquals(0, r.taken.size); shelf.inside.clear(); assertNull(r.wrong(e, c))
    }
    @Test fun `a chapter that is no longer in the app waits for a connection`() = rig { r ->
        r.app = { delay(SECOND); null }; val c = r.inside("1", 20); r.net.value = Net(false); val first = r.engine(); val h = host(first); first.add(listOf(c)); r.until(MINUTE) { r.taken.size >= 9 }
        val (e, _) = update(r, h) { r.source.inside.clear() }; delay(HOUR); assertEquals(Why.NO_CONNECTION, e.why(c)); assertEquals(0, r.fetched.size); r.net.value = Net(true); r.until(MINUTE) { r.wrong(e, c) == null }
    }
    @Test fun `a chapter that a new version brings along no longer waits for its site`() {
        val troubles = mapOf<String, suspend (Rig.Got) -> Reply?>("gone" to { Reply.No(404) }, "refused" to { Reply.No(500) }, "cut" to { delay(1000); Reply.Line("cut", 500) }, "busy" to { Reply.No(429, DAY) }, "half" to { if (it.page > 4) Reply.No(500) else null })
        for ((name, t) in troubles) for (anew in listOf(false, true)) rig { r ->
            r.line = t; val c = r.source.chapter("1", 12); val first = r.engine(); val h = host(first); first.add(listOf(c)); delay(3 * HOUR); assertTrue(first.why(c) != null, name); r.net.value = Net(false)
            val (e, _) = update(r, h) { r.source.ship("1", anew) }; r.until(5 * SECOND) { r.wrong(e, c) == null }
        }
    }
    @Test fun `a file that is halfway here makes room for the chapter from the app`() = rig(rules = Rules(piece = 1000)) { r ->
        val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 10, size = 3000); r.bytesPerSecond = 1000; val first = r.engine(); val h = host(first); first.add(listOf(c)); r.until(MINUTE) { r.fetched.size >= 12 }; r.net.value = Net(false)
        val (e, _) = update(r, h) { shelf.ship("1") }; r.until(5 * SECOND) { r.wrong(e, c) == null }; assertEquals(emptyList(), r.world.disk.list("staging"))
    }
    @Test fun `a page that is missing in the app is no gap once the chapter comes from its site`() = rig { r ->
        r.app = { if (it.page == 3) Reply.No(404) else null }; val c = r.inside("1", 8); val first = r.engine(); val h = host(first); first.add(listOf(c)); delay(30 * MINUTE); assertEquals(Why.PAGES_GONE, first.why(c)); r.asleep += 45 * MINUTE
        var n = 0; r.line = { if (it.page == 3 && n++ < 2) Reply.No(404) else null }; val (e, _) = update(r, h) { r.source.inside.clear() }; r.until(3 * HOUR) { e.chapters.value[c.key]?.state == State.READY }; assertNull(r.wrong(e, c)); assertEquals(0, e.chapters.value[c.key]?.gaps)
    }
    @Test fun `a source that is gone, or cannot say what is in the app, stops nobody else`() = rig { r ->
        val c = r.inside("1"); val far = r.add("far").chapter("1", 5); val odd = object : FakeSource("odd", r) { override fun isInside(chapter: ChapterKey): Boolean = throw IOException("a broken list") }; r.sources["odd"] = odd; val d = odd.chapter("1", 5)
        val lost = r.add("lost").chapter("1", 5); r.sources -= "lost"; val e = r.engine(); host(e); e.add(listOf(lost, d, c, far)); r.until(10 * SECOND) { listOf(c, d, far).all { r.wrong(e, it) == null } }; assertEquals(Why.SOURCE_MISSING, e.why(lost)); assertEquals(emptyList(), r.errors)
    }

    @Test fun `a phone that is full to the last byte says so, also when a new version brings a chapter along`() = runTest(timeout = 5.minutes) {
        val w = World(); var full = false; val l = HookedLedger(w.ledger) { if (full) throw IOException("database or disk is full") }; val r = Rig(this, w, ledger = l); r.line = { if (it.page > 5) Reply.No(500) else null }; val c = r.source.chapter("1", 20); val first = r.engine(); val h = host(first); first.add(listOf(c)); r.until(MINUTE) { first.chapters.value[c.key]?.done == 6 }
        val (e, _) = update(r, h) { r.source.ship("1", anew = true); full = true; w.room = 0 }; delay(5 * MINUTE); assertEquals(Why.DISK_FULL, e.why(c)); assertEquals(setOf(Why.DISK_FULL), e.rest.value?.whys); full = false; w.room = 1L shl 40; r.until(5 * MINUTE) { r.wrong(e, c) == null }
    }
    @Test fun `a file that was unpacked after the chapter came into the app is not repaired with a page from the app`() = rig(rules = Rules(piece = 1000)) { r ->
        val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 90, size = 100); val first = r.engine(); val h = host(first); first.add(listOf(c)); r.until(MINUTE, step = 1) { (first.chapters.value[c.key]?.let { !it.inMegabytes && it.done > 3 }) == true }
        val (e, _) = update(r, h) { shelf.inside["1"] = List(90) { FakePage(null, Pictures.png(500 + it, 400)) } }; r.until(5 * SECOND) { e.chapters.value[c.key]?.state == State.READY }; r.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(9); e.verify(listOf(c.key)); delay(MINUTE)
        val fromApp = e.pages(c.key).withIndex().count { (i, p) -> r.world.disk.read(p.path!!).contentEquals(shelf.inside.getValue("1")[i].bytes) }; assertTrue(fromApp == 0 || fromApp == 90, "$fromApp of 90 pages are the ones from the app")
    }
    @Test fun `a whole saved chapter is not fetched again only because one of its pictures is also in others`() { for (away in listOf(false, true)) runTest(timeout = 5.minutes) {
        val w = World(); val d = Hooked(w.disk); val r = Rig(this, w, disk = d); val all = (1..3).map { r.source.chapter("$it", 10) }; for (n in 1..3) { r.source.chapters.getValue("$n")[9].bytes = Pictures.png(77); if (away) r.source.ship("$n") }; val c = all[2]
        d.before = { op, p -> if (op == "rename" && p == "library/${c.key.id}") w.room = 1000 }; val first = r.engine(); val h = host(first); first.add(all); r.until(MINUTE) { first.why(c) == Why.DISK_FULL }; assertEquals(State.READY, first.chapters.value[c.key]?.state); val was = first.pages(c.key).map { w.disk.read(it.path!!)!! }; val before = r.fetched.size
        val (e, _) = update(r, h) { w.room = 1L shl 40; if (away) r.source.inside.clear() else r.source.ship("3", anew = true) }; delay(MINUTE); assertEquals(0, e.chapters.value[c.key]?.toFix)
        assertTrue(r.fetched.size <= before + 1, "${r.fetched.size - before} pages were fetched again"); assertTrue(e.pages(c.key).map { w.disk.read(it.path!!)!! }.zip(was).all { (a, b) -> a.contentEquals(b) }, "it has other pictures now")
    } }
    @Test fun `a folder that the disk cannot clear does not stop the others when its chapter comes into the app or leaves it`() { for (away in listOf(false, true)) {
        val world = World(); var bad = "-"; val disk = Hooked(world.disk) { op, path -> if (op in listOf("list", "delete") && bad in path) throw IOException("I/O error") }
        runTest(timeout = 5.minutes) {
            val r = Rig(this, world, disk = disk); val c = r.source.chapter("1", 12); val far = r.source.chapter("2", 5); if (away) r.source.ship("1"); r.app = { delay(SECOND); null }; r.line = { delay(SECOND); null }
            val first = r.engine(); val h = host(first); first.add(listOf(c)); r.until(MINUTE) { r.taken.size + r.fetched.size >= 6 }
            val (e, _) = update(r, h) { if (away) r.source.inside.clear() else r.source.ship("1"); bad = c.key.id }; e.add(listOf(far)); r.until(HOUR) { r.wrong(e, far) == null }; bad = "-"; r.until(DAY) { r.wrong(e, c) == null }
        }
    } }
    @Test fun `right after the start a chapter that is in the app now says nothing of its site any more`() = rig { r ->
        r.line = { if (it.page > 4) Reply.No(500) else null }; val c = r.source.chapter("1", 12); val first = r.engine(); val h = host(first); first.add(listOf(c)); r.until(HOUR) { first.why(c) == Why.PAGE_REFUSED }
        h.cancelAndJoin(); r.source.ship("1"); val e = r.engine(); e.start(); assertNull(e.why(c)); assertEquals(0, e.chapters.value[c.key]?.total); assertEquals(emptyList(), e.pages(c.key)); assertEquals(emptyList(), r.world.disk.list("staging"))
    }
    @Test fun `a full database does not keep an app from starting that brings a chapter along`() {
        val world = World(); var full = false
        runTest(timeout = 5.minutes) {
            val r = Rig(this, world, ledger = HookedLedger(world.ledger) { if (full) throw IOException("no room") }); val saved = r.source.chapter("1", 5); val c = r.source.chapter("2", 5); r.line = { if (it.what == "2/3") Reply.No(500) else null }
            val first = r.engine(); val h = host(first); first.add(listOf(saved, c)); r.until(HOUR) { first.why(c) == Why.PAGE_REFUSED }; h.cancelAndJoin(); r.source.ship("2"); full = true; val e = r.engine(); e.start()
            assertNull(r.wrong(e, saved)); full = false; host(e); r.until(2 * MINUTE) { r.wrong(e, c) == null }
        }
    }
    @Test fun `a chapter from the app keeps its pages while its source is gone or cannot say what is in the app`() { for (gone in listOf(true, false)) rig { r ->
        var odd = false; val s = object : FakeSource("odd", r) { override fun isInside(chapter: ChapterKey) = if (odd) throw IOException("a broken list") else super.isInside(chapter) }; r.sources["odd"] = s; r.app = { delay(SECOND); null }; r.net.value = Net(false)
        val c = r.inside("1", 20, s); val first = r.engine(); val h = host(first); first.add(listOf(c)); r.until(MINUTE) { r.taken.size >= 9 }; val (e, _) = update(r, h) { if (gone) r.sources -= "odd" else odd = true }
        if (gone) { delay(HOUR); assertEquals(Why.SOURCE_MISSING, e.why(c)); r.sources["odd"] = s }; r.until(2 * MINUTE) { r.wrong(e, c) == null }; assertTrue(r.taken.size <= 22, "${r.taken.size} pages taken out of the app for 20"); assertEquals(emptyList(), r.errors)
    } }
    @Test fun `a saved chapter stays as it is when it comes into the app or leaves it`() { for (away in listOf(false, true)) rig { r ->
        val c = r.source.chapter("1", 8); if (away) r.source.ship("1", anew = true); val first = r.engine(); val h = host(first); first.add(listOf(c)); r.until(MINUTE) { r.wrong(first, c) == null }; val was = first.pages(c.key); val n = r.taken.size + r.fetched.size
        val (e, _) = update(r, h) { if (away) r.source.inside.clear() else r.source.ship("1", anew = true) }; e.open(c); delay(HOUR); assertEquals(was, e.pages(c.key)); assertEquals(n, r.taken.size + r.fetched.size)
    } }
    @Test fun `a source may find out late what is in the app, in the middle of a chapter`() {
        val cases = mapOf<String, Pair<suspend (Rig.Got) -> Reply?, (Rig) -> Boolean>>(
            "on its way" to Pair({ delay(5 * SECOND); null }, { r -> r.fetched.size > 6 }), "a page refused" to Pair({ if (it.page == 3) Reply.No(500) else null }, { r -> r.fetched.count { it.page == 3 } == 5 }),
            "all refused" to Pair({ Reply.No(500) }, { r -> r.fetched.size > 5 && r.last!!.chapters.value.values.single().why == Why.PAGE_REFUSED }), "silent" to Pair({ Reply.Line("refused") }, { r -> r.fetched.size > 6 }),
        )
        for ((name, t) in cases) rig { r ->
            var known = false; val s = object : FakeSource("late", r) { override fun isInside(chapter: ChapterKey) = if (known) super.isInside(chapter) else throw IOException("not read yet") }; r.sources["late"] = s; r.line = t.first; r.app = { delay(SECOND); null }
            val c = s.chapter("1", 12, named = false); val e = r.engine(); host(e); e.add(listOf(c)); r.until(HOUR) { t.second(r) }; delay(2 * SECOND)
            s.inside["1"] = List(12) { FakePage(null, Pictures.png(500 + it, 400)) }; known = true; e.start(); r.until(8 * SECOND) { r.wrong(e, c) == null }; assertEquals((0..11).toList(), r.taken.map { it.page }, name)
        }
    }
    @Test fun `what was wrong with a chapter in the app is not held against it at its site`() {
        for (twice in listOf(false, true)) rig { r -> // it is not passed over
            r.app = { Reply.Line("cannot be read") }; val c = r.inside("1", 6); val d = r.source.chapter("2", 5); r.net.value = Net(false); val first = r.engine(); var h = host(first); first.add(listOf(c, d)); delay(3 * HOUR); assertEquals(Why.PAGE_REFUSED, first.why(c))
            if (twice) h = update(r, h) { r.source.inside.clear() }.second.also { delay(MINUTE) }; val (e, _) = update(r, h) { r.source.inside.clear(); r.net.value = Net(true) }; r.until(MINUTE) { r.wrong(e, c) == null && r.wrong(e, d) == null }; assertEquals("1", r.fetched.first().chapter)
        }
        rig { r -> // its site gets its pause as soon as with others
            r.app = { Reply.Line("cannot be read") }; val all = (1..2).map { r.inside("$it", 6) }; val first = r.engine(); val h = host(first); first.add(all); delay(3 * HOUR); r.line = { Reply.No(500) }
            update(r, h) { r.source.inside.clear() }; r.until(10 * MINUTE) { r.ledger.all()["s/s"]?.contains("SERVER_BUSY") == true }
        }
        rig { r -> // and it does not wait longer than others
            r.app = { Reply.No(404) }; val c = r.inside("1", 8); val first = r.engine(); val h = host(first); first.add(listOf(c)); delay(3 * DAY); val at = r.now + 5 * MINUTE; r.line = { if (r.now < at) Reply.No(500) else null }
            val (e, _) = update(r, h) { r.source.inside.clear() }; r.until(30 * MINUTE) { r.wrong(e, c) == null }
        }
    }
    @Test fun `a credits page is not taken for a stand-in because its chapter came into the app while it was looked at again`() = rig { r ->
        val credits = Pictures.png(5050); val all = (1..3).map { r.source.chapter("$it", 5) }; for (l in all) r.source.chapters.getValue(l.chapter)[4].bytes = credits
        r.line = { if (it.chapter == "3" && r.fetched.count { g -> g.what == it.what } > 1) { delay(HOUR); Reply.Line("cut") } else null }; val first = r.engine(); val h = host(first); first.add(all); r.until(MINUTE) { r.fetched.size == 16 }
        r.world.file(first.pages(all[2].key)[1].path!!)!!.data = ByteArray(9); first.verify(listOf(all[2].key)); r.until(MINUTE) { r.fetched.size == 17 }; assertEquals(2, first.chapters.value[all[2].key]?.toFix)
        val (e, _) = update(r, h) { r.source.ship("3", anew = true) }; r.until(5 * SECOND) { r.wrong(e, all[2]) == null }; delay(HOUR); assertEquals(17, r.fetched.size); for (l in all) assertNull(r.wrong(e, l))
    }
    @Test fun `opening a chapter from the app does not make its site be asked sooner`() = rig { r ->
        r.line = { Reply.Line("refused") }; val far = r.source.chapter("1", 5); val c = r.inside("in"); val e = r.engine(); host(e); e.add(listOf(far, c)); delay(10 * MINUTE); val n = r.fetched.size
        repeat(60) { e.open(c); e.close(c.key); delay(SECOND) }; assertTrue(r.fetched.size - n <= 3, "asked ${r.fetched.size - n} times in a minute")
    }
    @Test fun `a chapter in the app that hangs does not make its site be asked more rarely`() {
        fun asked(with: Boolean): Int { var out = 0; rig { r -> r.line = { Reply.Line("refused") }; r.app = { delay(HOUR); null }; val far = (1..2).map { r.source.chapter("$it", 5) }; val c = r.inside("in"); val e = r.engine(); host(e); e.add(if (with) far + c else far); delay(HOUR); out = r.fetched.size }; return out }
        val without = asked(false); val with = asked(true); assertTrue(with in without * 9 / 10..without * 11 / 10, "asked $without times in an hour, and $with times with it")
    }
    @Test fun `damaged pages of an open chapter from the app do not hold up the others from the app`() { for (bad in listOf(1, 6)) rig { r ->
        val slow = r.add("slow", Limits(0.05, 1)); val c = r.inside("1", 8, slow); val d = r.inside("2", 8, slow); r.app = { if (it.chapter == "1" && it.page < bad) Reply.Line("cannot be read") else null }
        val e = r.engine(); host(e); e.open(c); e.add(listOf(d)); r.until(SECOND) { r.wrong(e, d) == null }
    } }
    @Test fun `a chapter from the app that waits does not say that it waits for its site`() = rig { r ->
        r.line = { Reply.No(429, DAY) }; r.app = { if (it.what == "bad/2") Reply.Line("cannot be read") else if (it.chapter == "hangs") { delay(MINUTE); null } else null }; val far = r.source.chapter("1", 5); val bad = r.inside("bad"); val hangs = r.inside("hangs"); val behind = r.inside("behind")
        val e = r.engine(); host(e); e.add(listOf(far, bad)); r.until(HOUR) { e.why(far) == Why.SERVER_BUSY && e.why(bad) == Why.PAGE_REFUSED }; fun left() = e.chapters.value.getValue(bad.key).until!! - r.clock.wall()
        assertTrue(left() in 1..HOUR, "goes on in ${left()} ms")
        e.open(hangs); e.add(listOf(behind)); delay(5 * SECOND); assertTrue(left() in 1..HOUR, "goes on in ${left()} ms"); assertNull(e.why(behind))
    }
    @Test fun `two pages at once come from the app, also on a slow line and with a site that allows one`() = rig { r ->
        r.bytesPerSecond = 50; val far = r.source.chapter("1", 9); val e = r.engine(); host(e); e.add(listOf(far)); r.until(HOUR) { r.fetched.size >= 5 }; var most = 0; var now = 0; r.app = { now++; most = maxOf(most, now); delay(SECOND); now--; null }
        val c = r.inside("in", 12, r.add("one", Limits(1.0, 1))); e.add(listOf(c)); r.until(8 * SECOND) { r.wrong(e, c) == null }; assertEquals(2, most)
    }
    @Test fun `pages of the app that hang hold up nobody on a slow line`() = rig { r ->
        r.bytesPerSecond = 50; val far = r.source.chapter("1", 30); val hangs = r.inside("hangs"); val c = r.inside("in"); r.app = { if (it.chapter == "hangs") { delay(10 * MINUTE); null } else null }; val e = r.engine(); host(e); e.add(listOf(far)); r.until(HOUR) { r.fetched.size >= 5 }; val n = r.fetched.size
        e.add(listOf(hangs, c)); r.until(MINUTE) { r.wrong(e, c) == null }; delay(4 * MINUTE); assertTrue(r.fetched.size - n >= 9, "${r.fetched.size - n} pages in five minutes")
    }
    @Test fun `a chapter from the app that comes between two requests does not put off the next one to its site`() = rig { r ->
        val slow = r.add("slow", Limits(0.1, 1)); val far = slow.chapter("1", 8); val c = r.inside("in", 40, slow); val e = r.engine(); host(e); e.add(listOf(far)); r.until(HOUR) { r.fetched.size >= 3 }; delay(5 * SECOND); e.add(listOf(c)); r.until(HOUR) { r.wrong(e, far) == null }
        val gaps = r.fetched.map { it.at }.zipWithNext { a, b -> b - a }; assertTrue(gaps.all { it in 9_900..10_500 }, "time between two requests: $gaps")
    }
    @Test fun `an answer out of the app that names a time to wait is not believed`() { for (status in listOf(401, 429, 503)) rig { r ->
        var odd = true; r.app = { if (odd) Reply.No(status, DAY) else null }; val c = r.inside("1"); val e = r.engine(); host(e); e.add(listOf(c)); delay(MINUTE); odd = false; r.until(20 * MINUTE) { r.wrong(e, c) == null }; assertTrue(r.ledger.all().keys.none { it.startsWith("s/") })
    } }
    @Test fun `small pages from the app do not change how much is thought to be left of the others`() = rig { r ->
        r.bytesPerSecond = 100; val far = r.source.chapter("1", 30); val e = r.engine(); host(e); e.add(listOf(far)); r.until(HOUR) { r.fetched.size >= 9 }; fun each() = e.pace.value.run { bytesLeft / pagesLeft }
        val before = each()
        for (n in 1..3) { val c = r.inside("in$n", 10, anew = true); e.add(listOf(c)); r.until(5 * SECOND) { r.wrong(e, c) == null } }; assertTrue(each() in before * 9 / 10..before * 11 / 10, "$before and then ${each()} bytes for each page that is left")
    }
    @Test fun `chapters that are broken in the app say nothing about their site`() = rig { r ->
        r.app = { Reply.Line("cannot be read") }; val e = r.engine(); host(e); e.add((1..4).map { r.inside("in$it") }); delay(HOUR); assertTrue(r.ledger.all().keys.none { it.startsWith("s/") }, "${r.ledger.all().filterKeys { it.startsWith("s/") }}")
        val far = r.source.chapter("1", 5); e.add(listOf(far)); r.until(5 * SECOND) { r.wrong(e, far) == null }
    }
    @Test fun `chapters from the app with the same name in two series or sources hear nothing of each other`() = rig { r ->
        val two = object : FakeSource("two", r) { override fun isInside(chapter: ChapterKey) = true; override suspend fun pages(chapter: ChapterKey) = super.pages(chapter.copy(chapter = chapter.series + chapter.chapter)) }; r.sources["two"] = two
        for (name in listOf("x1", "y1")) { two.chapter(name, 5); two.ship(name) }; r.app = { if (it.source == "two" && it.what == "x1/2") Reply.Line("cannot be read") else null }
        val bad = Label(ChapterKey("two", "x", "1")); val c = Label(ChapterKey("two", "y", "1")); r.inside("1"); val d = Label(ChapterKey("s", "x", "1"))
        val e = r.engine(); host(e); e.add(listOf(bad, c, d)); r.until(SECOND) { listOf(c, d).all { e.chapters.value[it.key]?.state == State.READY } }
    }
    @Test fun `a phone that froze while only the app was asked does not make the site slower`() {
        fun took(with: Boolean): Long { var out = 0L; rig { r ->
            r.net.value = Net(true, metered = true, wifi = false); r.line = { delay(7 * SECOND); null }; r.app = { delay(100); null }; val far = r.source.chapter("1", 30); val c = r.inside("in", 30); val e = r.engine(); host(e); e.add(if (with) listOf(far, c) else listOf(far))
            delay(SECOND); r.asleep += HOUR; delay(MINUTE); r.net.value = Net(true); val at = r.now; r.until(HOUR) { r.wrong(e, far) == null }; out = (r.now - at) / 1000 }; return out }
        assertEquals(took(false), took(true), "seconds for 30 pages, with a chapter from the app on its way when the phone froze")
    }
    @Test fun `a file that turns out to be damaged does not hold up a chapter that is in the app now`() { for (before in 0..1) rig(rules = Rules(piece = 1000)) { r ->
        val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 90, size = 100); val bad = shelf.zip("1").run { copyOf().also { it[size / 2] = (it[size / 2] + 1).toByte() } }; r.line = { Reply.Piece(bad.copyOfRange(it.page * 1000, minOf(bad.size, it.page * 1000 + 1000)), bad.size.toLong(), "v1") }
        val first = r.engine(); val h = host(first); first.add(listOf(c)); fun unpacking() = first.chapters.value[c.key]?.let { !it.inMegabytes && it.done > 3 } == true
        r.until(MINUTE, step = 1) { unpacking() }; if (before == 1) { r.until(HOUR) { first.why(c) == Why.FILE_DAMAGED }; r.until(3 * HOUR, step = 1) { unpacking() } } // the first or the second time
        r.net.value = Net(false); val (e, _) = update(r, h) { shelf.ship("1", anew = true) }; delay(MINUTE); assertNull(r.wrong(e, c))
    } }
}
