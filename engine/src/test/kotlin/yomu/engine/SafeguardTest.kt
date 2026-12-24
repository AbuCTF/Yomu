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
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import yomu.source.Limits
import yomu.source.Problem
import yomu.source.SourceException

/** Behaviour that no other test held in place: each of these fails with a small mistake that all the others let through. */
class SafeguardTest {
    class Setup(val r: Rig, val disk: Hooked, val ledger: HookedLedger, val world: World)
    private fun rig(world: World = World(), rules: Rules = Rules(), body: suspend TestScope.(Setup) -> Unit) = runTest(timeout = 1.minutes) { val d = Hooked(world.disk); val l = HookedLedger(world.ledger); body(Setup(Rig(this, world, rules, disk = d, ledger = l), d, l, world)) }
    private fun TestScope.host(e: Engine): Job = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }
    private suspend fun Rig.until(limit: Long = 7 * DAY, done: () -> Boolean) { val end = now + limit; while (!done()) { check(now < end) { "still not: ${last?.chapters?.value?.values}, ${last?.rest?.value}" }; delay(200) } }
    private fun Engine.state(l: Label) = chapters.value[l.key]?.state
    private fun Engine.why(l: Label) = chapters.value[l.key]?.why
    private suspend fun Setup.die(h: Job) { world.dead = true; h.cancelAndJoin(); world.crash(Loss.KILL) }

    // ---- What the user asks for

    @Test fun `the next chapters of this book come before those of the last one, and in the order asked for`() = rig { s ->
        val r = s.r; val c = (1..6).map { r.source.chapter("$it", 1) }; val e = r.engine()
        e.nextUp(c.take(3)); e.nextUp(c.drop(3)); e.nextUp(listOf(c[5], c[4], c[3])); e.work(DAY); assertEquals("654123", r.fetched.joinToString("") { it.chapter })
    }

    @Test fun `asking again never sends a chapter to the back`() = rig { s ->
        val r = s.r; val c = (1..6).map { r.source.chapter("$it", 1) }; val e = r.engine(); e.add(listOf(c[1], c[2])); e.add(listOf(c[0])); e.nextUp(listOf(c[3], c[4])); e.open(c[5]); e.add(listOf(c[0], c[4], c[3], c[5])); e.work(DAY); assertEquals("645231", r.fetched.joinToString("") { it.chapter })
    }

    @Test fun `an agreement to use mobile data holds`() = rig { s ->
        val r = s.r; val (a, b, c) = (1..3).map { r.source.chapter("$it", 2) }; val e = r.engine(); r.net.value = Net(true, metered = true, wifi = false)
        e.add(listOf(a), onMobile = true); e.add(listOf(a)); e.add(listOf(b, c)); e.add(listOf(b), onMobile = true); e.open(c); e.work(MINUTE); assertEquals(listOf(State.READY, State.READY, State.READY), listOf(a, b, c).map { e.state(it) })
    }

    @Test fun `a page spoilt by a power cut is not shown when its chapter is opened`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 6); r.bytesPerSecond = 1000; var e = r.engine(); val h = host(e); e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.done >= 3 }
        val page = e.pages(c.key)[1].path!!; s.die(h); r.boot++; s.world.file(page)!!.let { it.data = ByteArray(it.data.size) }
        e = r.engine(); e.open(c); assertNull(e.pages(c.key)[1].path); assertNotNull(e.pages(c.key)[0].path)
    }

    @Test fun `what the user does ends a pause at once`() {
        val ways = mapOf<String, suspend (Engine, Label) -> Unit>("open" to { e, l -> e.open(l) }, "first" to { e, l -> e.first(listOf(l.key)) }, "retry" to { e, l -> e.retry(listOf(l.key)) })
        for ((way, call) in ways) rig { s ->
            val r = s.r; val c = r.source.chapter("1", 3); val e = r.engine(); host(e); var bad = true; r.line = { if (bad && it.page == 1) Reply.No(500) else null }
            e.add(listOf(c)); r.until { e.why(c) == Why.PAGE_REFUSED }; bad = false; delay(MINUTE); call(e, c); delay(5000); assertEquals(State.READY, e.state(c), way)
        }
        rig { s -> // the same for a saved chapter
            val r = s.r; val c = r.source.chapter("1", 3); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; s.world.file(e.pages(c.key)[1].path!!)!!.data = ByteArray(3); r.line = { Reply.No(500) }
            e.verify(listOf(c.key)); r.until { e.why(c) == Why.PAGE_REFUSED }; r.line = { null }; delay(MINUTE); e.verify(listOf(c.key)); delay(5000); assertNull(r.wrong(e, c))
        }
        rig { s -> // and for a source that has been left alone
            val r = s.r; val c = r.source.chapter("1", 3); val e = r.engine(); host(e); var bad = true; r.line = { if (bad) Reply.No(429, 5 * HOUR) else null }
            e.add(listOf(c)); r.until { e.why(c) == Why.SERVER_BUSY }; bad = false; delay(MINUTE); e.retry(listOf(c.key)); delay(5000); assertNull(r.wrong(e, c))
        }
    }

    @Test fun `a chapter that was closed again is paused like the others`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 20); r.bytesPerSecond = 1000; val e = r.engine(); host(e); e.pause(true); e.open(c); r.until { r.fetched.size >= 4 }; e.close(c.key); delay(5000); val n = r.fetched.size; delay(MINUTE); assertEquals(n, r.fetched.size); assertEquals(Why.PAUSED, e.why(c))
    }

    @Test fun `a request that is called back stops using data`() {
        val ways = mapOf<String, suspend (Rig, Engine, Label, Job) -> Unit>("no wi-fi" to { r, _, _, _ -> r.net.value = Net(true, metered = true, wifi = false) }, "pause" to { _, e, _, _ -> e.pause(true) }, "delete" to { _, e, l, _ -> e.delete(listOf(l.key)) }, "no host" to { _, _, _, h -> h.cancel() })
        for ((way, call) in ways) rig { s ->
            val r = s.r; val c = r.source.chapter("1", 3); val e = r.engine(); val h = host(e); var flying = 0; r.line = { flying++; try { delay(HOUR); null } finally { flying-- } }
            e.add(listOf(c)); delay(MINUTE); assertEquals(2, flying); call(r, e, c, h); delay(1000); assertEquals(0, flying, way)
        }
    }

    @Test fun `a chapter deleted while it is unpacked leaves nothing for the next version of it`() {
        for (at in 0..40) runTest(timeout = 1.minutes) {
            val r = Rig(this, rules = Rules(piece = 1000)); val s = r.shelf("shelf"); val c = s.chapter("1", 30, size = 100); r.bytesPerSecond = 1_000_000
            val e = r.engine(); host(e); e.add(listOf(c)); while (e.chapters.value[c.key]!!.let { it.inMegabytes || it.total == 0 }) delay(1); delay(at.toLong())
            e.delete(listOf(c.key)); s.chapters["1"] = MutableList(4) { FakePage("v2-$it", Pictures.png(900 + it)) }; e.add(listOf(c)); r.until { e.state(c) == State.READY }; assertNull(r.wrong(e, c))
        }
    }

    // ---- The phone

    @Test fun `a chapter that was open when the app was killed is not open any more`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 20); r.bytesPerSecond = 1000; var e = r.engine(); val h = host(e); e.pause(true); e.open(c); r.until { r.fetched.size >= 4 }; s.die(h); e = r.engine(); host(e); e.start(); delay(1000); val n = r.fetched.size; delay(HOUR); assertEquals(n, r.fetched.size); assertEquals(Why.PAUSED, e.why(c))
    }

    @Test fun `an app that is frozen during every page blames nobody, keeps what has arrived and counts the rest`() {
        for (whole in listOf(true, false)) rig { s ->
            val r = s.r; val c = r.source.chapter("1", 20); val e = r.engine(); host(e); var n = 0; r.line = { delay(1000); r.asleep += MINUTE; if (whole || ++n > 50) null else Reply.Line("socket closed", 500) }
            e.add(listOf(c)); r.until { assertTrue(e.why(c) != Why.LINE_TOO_BAD); e.state(c) == State.READY }; assertNull(r.wrong(e, c)); if (whole) assertTrue(r.fetched.size <= 22, "${r.fetched.size}")
        }
        rig { s ->
            val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); host(e); r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, 100_000); r.line = { delay(1000); it.arrived(20_000); r.asleep += MINUTE; Reply.Line("socket closed", 20_000) }
            e.nextUp(listOf(c)); delay(HOUR / 2); assertTrue(r.fetched.size <= 6, "${r.fetched.size}"); assertEquals(Why.DAILY_LIMIT, e.why(c))
        }
    }

    @Test fun `a worker stays for its patience, because wi-fi may come any moment`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 3); val e = r.engine(); r.net.value = Net(true, metered = true, wifi = false); e.add(listOf(c)); val from = r.now; launch { delay(8 * MINUTE); r.net.value = Net(true) }; e.work(10 * MINUTE); assertTrue(r.now - from >= 8 * MINUTE); assertNull(r.wrong(e, c))
    }

    @Test fun `another network, or the user, ends the wait for a server that does not answer`() {
        val ways = mapOf<String, suspend (Rig, Engine, Label) -> Unit>("network" to { r, _, _ -> r.net.value = Net(false); delay(100); r.net.value = Net(true) }, "open" to { _, e, l -> e.open(l) }, "retry" to { _, e, l -> e.retry(listOf(l.key)) })
        for ((way, call) in ways) rig { s ->
            val r = s.r; val home = r.add("home"); val c = home.chapter("1", 3); val other = (1..40).map { r.source.chapter("$it", 20) }; r.bytesPerSecond = 100; val e = r.engine(); host(e); home.before = { throw IOException("no route") }; e.add(listOf(c) + other); delay(MINUTE)
            repeat(12) { delay(41_000L * (it % 4)); val n = home.asked.size; call(r, e, c); delay(12_000); assertTrue(home.asked.size > n, "$way, time ${it + 1}") }
        }
    }

    // ---- The disk

    @Test fun `a chapter that could not be deleted does not come back`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 3); var e = r.engine(); val h = host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }
        s.disk.before = { op, p -> if (op == "rename" && p.startsWith("trash")) throw IOException("EIO") }; e.delete(listOf(c.key)); assertNull(e.chapters.value[c.key]); s.disk.before = { _, _ -> }
        s.die(h); e = r.engine(); e.start(); assertNull(e.chapters.value[c.key]); assertEquals(emptyList(), s.world.disk.list("library"))
    }

    @Test fun `one folder that cannot be read does not keep the app from starting`() {
        for (where in listOf("library/", "staging/")) for (known in listOf(true, false)) rig { s ->
            val r = s.r; val a = r.source.chapter("1", 3); val b = r.source.chapter("2", 3); var e = r.engine(); val h = host(e); e.add(listOf(a, b)); r.until { e.state(a) == State.READY && e.state(b) == State.READY }
            s.world.file(e.pages(a.key)[1].path!!)!!.data = ByteArray(3); r.bytesPerSecond = 1; e.verify(listOf(a.key)); delay(1000); assertEquals(1, e.chapters.value[a.key]!!.toFix) // a repair is under way
            s.die(h); if (!known) s.world.ledger.write(mapOf("c/${a.key.id}" to null)); if (where == "staging/") { s.world.disk.mkdir("staging/stray"); s.world.disk.mkdir("trash/stray") }
            s.disk.before = { _, p -> if (p.startsWith(where + a.key.id) || "stray" in p) throw IOException("EIO") }; e = r.engine(); e.start(); assertEquals(State.READY, e.state(b), "$where $known")
        }
    }

    @Test fun `a chapter that cannot be read back after a restart does not keep the phone busy`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 3); val d = r.source.chapter("2", 3); var e = r.engine(); val h = host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; s.die(h); r.boot++; var reads = 0
        s.disk.before = { op, p -> if (op == "read" && p == "library/${c.key.id}/manifest.json") { if (++reads < 1000) throw IOException("EIO") } }; e = r.engine(); host(e); e.add(listOf(d)); delay(HOUR); assertTrue(reads < 100, "$reads reads"); assertNull(r.wrong(e, d))
    }

    @Test fun `a disk that fails now and then costs a minute each time, and no chapter steps aside for it`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 12); val e = r.engine(); host(e); var n = 0; s.disk.before = { op, p -> if (op == "write" && p.endsWith(".part") && ++n % 3 == 0) throw IOException("EIO") }; e.add(listOf(c)); r.until(15 * MINUTE) { e.state(c) == State.READY }; assertNull(r.wrong(e, c))
    }

    @Test fun `a worker does not stay for a disk that is broken`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 3); val e = r.engine(); e.add(listOf(c)); s.disk.before = { op, p -> if (op == "write" && p.startsWith("staging")) throw IOException("EIO") }
        assertEquals(setOf(Why.DISK_ERROR), assertNotNull(withTimeoutOrNull(10 * MINUTE) { e.work(MINUTE) }).whys)
    }

    // ---- The server

    @Test fun `nobody is asked again at once after a refusal`() {
        for (what in listOf("page", "broken page", "list", "cut")) rig { s ->
            val r = s.r; val w = r.add("web", Limits(1000.0, 2)); val c = w.chapter("1", 1); val e = r.engine(); host(e); val at = ArrayList<Long>(); var n = 0
            r.line = { at += r.now; when (what) { "page" -> Reply.No(500); "broken page" -> Reply.Body(w.chapters["1"]!![0].bytes.copyOf(500 + n++)); "cut" -> Reply.Line("cut", 5); else -> null } }
            w.before = { if (what == "list") { at += r.now; throw SourceException(Problem.BROKEN, "x") } else null }
            e.add(listOf(c)); delay(5 * MINUTE); assertTrue(at.size >= 6 && at.take(6).zipWithNext().all { (a, b) -> b - a in 1500..37_000 } && at[5] - at[0] > (if (what == "cut") 8 else 40) * SECOND, "$what: ${at.map { it - at[0] }}")
        }
    }

    @Test fun `a page the source has lost is shown as lost while the rest is still on its way`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); host(e); r.line = { if (it.page == 1) Reply.No(404) else if (it.page == 3) { delay(10_000); Reply.Line("cut", 100) } else null }; e.add(listOf(c)); r.until(DAY) { e.pages(c.key).getOrNull(1)?.flaw == Flaw.GONE }; assertEquals(State.WANTED, e.state(c))
    }

    // ---- Repairs

    @Test fun `a damaged page that the source has lost is kept and marked, and not asked for at every look`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 4); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; val f = s.world.file(e.pages(c.key)[2].path!!)!!; f.data = f.data.copyOf(500)
        r.line = { if (it.page == 2) Reply.No(404) else null }; e.verify(listOf(c.key)); r.until { e.chapters.value[c.key]!!.toFix == 0 }
        val x = e.chapters.value[c.key]!!; assertEquals(1, x.flawed); assertEquals(0, x.gaps); assertEquals(Flaw.DAMAGED, e.pages(c.key)[2].flaw); val n = r.fetched.size; e.open(c); delay(MINUTE); assertEquals(n, r.fetched.size); assertEquals(0, e.chapters.value[c.key]!!.toFix)
    }

    @Test fun `a page on a bad spot of the disk is fetched again, or given up if the source has lost it`() {
        for (lost in listOf(false, true)) rig { s ->
            val r = s.r; val c = r.source.chapter("1", 4); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; val spot = e.pages(c.key)[2].path!!; s.disk.before = { op, p -> if (op == "read" && p == spot) throw IOException("EIO") }
            if (lost) r.line = { Reply.No(404) }; e.verify(listOf(c.key)); assertEquals(1, e.chapters.value[c.key]!!.toFix); r.until(DAY) { e.chapters.value[c.key]!!.toFix == 0 }
            if (lost) assertEquals(1, e.chapters.value[c.key]!!.gaps) else assertNull(r.wrong(e, c))
        }
    }

    @Test fun `a folder that disappears while the app runs is missing, and comes back when it is opened`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 4); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; val n = r.fetched.size
        s.world.dir("library")!!.kids.remove(c.key.id); e.verify(listOf(c.key)); delay(HOUR); assertEquals(State.MISSING, e.state(c)); assertEquals(n, r.fetched.size); e.open(c); delay(MINUTE); assertNull(r.wrong(e, c))
        s.world.file("library/${c.key.id}/manifest.json")!!.data = ByteArray(9); e.open(c); delay(MINUTE); assertNull(r.wrong(e, c)) // the same if only the manifest is spoilt
    }

    @Test fun `an empty folder in the place of a missing chapter does not bring it back`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 4); var e = r.engine(); var h = host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; val n = r.fetched.size; s.world.dir("library")!!.kids.remove(c.key.id); s.die(h); e = r.engine(); h = host(e); delay(MINUTE); assertEquals(State.MISSING, e.state(c))
        s.world.dir("library")!!.kids[c.key.id] = World.D(); s.die(h); e = r.engine(); host(e); delay(HOUR); assertEquals(State.MISSING, e.state(c)); assertEquals(n, r.fetched.size)
    }

    @Test fun `a check before the phone restarts does not replace the one after it`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 4); var e = r.engine(); val h = host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; e.verify(listOf(c.key)); delay(MINUTE); s.die(h); r.boot++; s.world.file(e.pages(c.key)[2].path!!)!!.let { it.data = ByteArray(it.data.size) }
        e = r.engine(); host(e); delay(MINUTE); assertNull(r.wrong(e, c))
    }

    @Test fun `a check during a repair that waits for the disk does not cost its pages`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 20); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; r.source.chapters["1"] = MutableList(20) { FakePage("v2-$it", Pictures.png(500 + it)) }; s.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(9)
        var failed = false; s.disk.before = { op, p -> if (!failed && op == "write" && p.endsWith("manifest.json.new")) { failed = true; throw IOException("no space left on device") } }
        val n = r.fetched.size; e.verify(listOf(c.key)); while (!failed) delay(100); delay(1000); e.verify(listOf(c.key)); r.until(HOUR) { r.wrong(e, c) == null }; assertTrue(r.fetched.size - n <= 21, "${r.fetched.size - n} pages fetched for a chapter of 20")
    }

    @Test fun `a folder that disappears during a repair does not stop the queue`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 4); val d = r.source.chapter("2", 4); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; s.world.file(e.pages(c.key)[1].path!!)!!.data = ByteArray(3)
        r.bytesPerSecond = 100; e.verify(listOf(c.key)); delay(3000); s.world.dir("library")!!.kids.remove(c.key.id); e.add(listOf(d)); r.until(HOUR) { e.state(d) == State.READY }; assertEquals(State.MISSING, e.state(c))
    }

    // ---- Page lists

    @Test fun `a chapter without pages is never ready`() {
        val answers = mapOf<String, () -> List<yomu.source.PageRef>>("empty" to { emptyList() }, "gone" to { throw SourceException(Problem.GONE, "x") })
        for ((what, answer) in answers) {
            rig { s -> val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); host(e); r.source.before = { answer() }; e.add(listOf(c)); delay(5 * DAY); assertEquals(State.WANTED, e.state(c), what); assertTrue(r.source.asked.size <= 12, "$what: ${r.source.asked.size}") }
            rig { s -> val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); host(e); r.source.before = { if (r.fetched.size >= 5) answer() else null }; e.add(listOf(c)); r.until(5 * DAY) { e.state(c) == State.READY }; assertNull(r.wrong(e, c), what) } // it had come this far
        }
        rig { s -> val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); host(e); r.source.before = { if (r.fetched.size >= 5) throw SourceException(Problem.BROKEN, "x") else null }; e.add(listOf(c)); r.until(5 * DAY) { e.state(c) == State.READY }; assertNull(r.wrong(e, c)) }
    }

    @Test fun `a page from the old list is not taken for one of the new list`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 6); val e = r.engine(); host(e); var first = true
        r.line = { g -> if (g.page == 0 && first) { first = false; delay(1000); r.source.chapters["1"]!!.add(0, FakePage("cover", Pictures.png(99))); Reply.No(403) } else if (g.page == 1 && g.listedAt < 500) { val old = r.source.chapters["1"]!!.first { it.name == "1-p1" }.bytes; delay(5000); Reply.Body(old) } else null }
        e.add(listOf(c)); r.until(HOUR) { e.state(c) == State.READY }; assertNull(r.wrong(e, c))
    }

    @Test fun `pages without names are not thrown away with every new list, and not mixed up`() {
        rig { s -> // addresses are good for a minute, and a page takes 20 seconds
            val r = s.r; val c = r.source.chapter("1", 20, named = false); r.bytesPerSecond = 54; val e = r.engine(); host(e); r.line = { if (r.now - it.listedAt > MINUTE) Reply.No(403) else null }; e.add(listOf(c)); r.until(HOUR) { e.state(c) == State.READY }; assertNull(r.wrong(e, c)); assertTrue(r.fetched.size <= 45, "${r.fetched.size}")
        }
        rig { s ->
            val r = s.r; val c = r.source.chapter("1", 5, named = false); val e = r.engine(); host(e); var once = true; r.line = { if (it.page == 3 && once) { once = false; r.source.chapters["1"]!!.add(0, FakePage(null, Pictures.png(99))) }; null }; e.add(listOf(c)); r.until(HOUR) { e.state(c) == State.READY }; assertNull(r.wrong(e, c))
        }
    }

    @Test fun `a page of another size than the source says is not kept`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 3); val truth = Pictures.png(77, 900); r.source.chapters["1"]!![1] = FakePage("x", truth) { copy(bytes = truth.size.toLong()) }; var old = true; val e = r.engine(); host(e); r.line = { if (it.page == 1 && old) { old = false; Reply.Body(Pictures.png(78, 400)) } else null }
        e.add(listOf(c)); r.until(DAY) { e.state(c) == State.READY }; assertNull(r.wrong(e, c))
    }

    @Test fun `a picture that is known as a stand-in is not taken for a page again`() = rig { s ->
        val r = s.r; val standIn = Pictures.png(4040); val all = (1..4).map { r.source.chapter("$it", 5) }; val e = r.engine(); host(e); var limited = true; r.line = { if (it.page == 1 && r.fetched.count { g -> g.page == 1 } == 4) limited = false; if (limited && it.page == 1) Reply.Body(standIn) else null }
        e.add(all.take(3)); r.until { all.take(3).all { r.wrong(e, it) == null } }
        limited = true; e.add(all.drop(3)); delay(2 * HOUR); assertEquals(State.WANTED, e.state(all[3])); limited = false; r.until(DAY) { e.state(all[3]) == State.READY }; assertNull(r.wrong(e, all[3]))
    }

    @Test fun `a page that is broken at a source without lengths is kept after a day too`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 4); val broken = r.source.chapters["1"]!![2].bytes.copyOf(500); val e = r.engine(); host(e); r.line = { if (it.page == 2) Reply.Body(broken, sure = false) else null }; e.add(listOf(c)); r.until(3 * DAY) { e.state(c) == State.READY }; assertEquals(1, e.chapters.value[c.key]!!.flawed)
    }

    @Test fun `a source that names its pages anew every time does not cost more than a few rounds`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); host(e); r.source.before = { r.source.chapters["1"]!!.indices.map { yomu.source.PageRef("s|1|$it|${r.now}", "p$it-${r.now}") } }; e.add(listOf(c)); r.until(DAY) { e.state(c) == State.READY }; assertNull(r.wrong(e, c)); assertTrue(r.fetched.size <= 25, "${r.fetched.size}")
    }

    @Test fun `a folder that disappears during a repair is fetched again when it is opened`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 4); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; s.world.file(e.pages(c.key)[1].path!!)!!.data = ByteArray(3)
        r.bytesPerSecond = 100; e.verify(listOf(c.key)); delay(3000); s.world.dir("library")!!.kids.remove(c.key.id); e.open(c); r.until(HOUR) { e.state(c) == State.READY }; assertNull(r.wrong(e, c))
    }

    // ---- Waiting

    @Test fun `a source that asks for time gets it, and the worker is told when it ends`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 3); val e = r.engine(); r.source.before = { throw SourceException(Problem.BUSY, "x", 3 * HOUR) }; e.add(listOf(c)); val rest = e.work(MINUTE); assertEquals(setOf(Why.SERVER_BUSY), rest.whys); assertTrue(rest.until!! - r.clock.wall() in 170 * MINUTE..180 * MINUTE)
        host(e); delay(2 * HOUR); assertEquals(1, r.source.asked.size)
    }

    @Test fun `after an outage two pages come at once again`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 41); val e = r.engine(); host(e); var down = true; r.source.before = { if (down) throw IOException("no route") else null }; r.line = { delay(if (it.page < 2) 20_000 else 4000); null }
        e.add(listOf(c)); delay(10 * MINUTE); down = false; r.until { r.fetched.size > 0 }; val from = r.now; r.until { e.state(c) == State.READY }; assertTrue(r.now - from < 140 * SECOND, "${(r.now - from) / 1000} s")
    }

    @Test fun `a broken page is looked at again after an hour, not only the next day`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 4); val e = r.engine(); host(e); r.line = { if (it.page == 2 && r.now < HOUR / 2) Reply.Body(r.source.chapters["1"]!![2].bytes.copyOf(500)) else null }; e.add(listOf(c)); r.until(2 * HOUR) { e.state(c) == State.READY }; assertNull(r.wrong(e, c))
    }

    @Test fun `pages that are always cut blame neither the source nor use much data`() = rig { s ->
        val r = s.r; val all = (1..4).map { r.source.chapter("$it", 3) }; val e = r.engine(); host(e); r.line = { if (it.page == 1) { delay(5000); Reply.Line("cut", 100_000) } else null }; e.add(all)
        var n = 0; while (r.now < 5 * HOUR) { delay(1000); if (all.any { e.why(it) == Why.SERVER_BUSY }) n++ }; assertEquals(0, n); assertTrue(all.all { e.chapters.value[it.key]!!.done == 2 }); assertTrue(r.fetched.count { it.page == 1 } <= 4 * (20 + 5 * 6), "${r.fetched.count { it.page == 1 }}")
    }

    @Test fun `a file whose folder the disk cannot handle does not stop the others`() = runTest(timeout = 1.minutes) {
        val w = World(); val d = Hooked(w.disk); val r = Rig(this, w, Rules(piece = 1000), disk = d); val s = r.shelf("shelf"); val c = s.chapter("1", 6, 3000); val other = r.source.chapter("2", 3); d.before = { op, p -> if (op == "write" && c.key.id in p && ".part" in p) throw IOException("EIO") }
        val e = r.engine(); host(e); e.add(listOf(c, other)); r.until(2 * HOUR) { e.state(other) == State.READY }; d.before = { _, _ -> }; r.until(DAY) { e.state(c) == State.READY }; assertNull(r.wrong(e, c))
    }

    @Test fun `a file needs room for itself and for its pages`() = runTest(timeout = 1.minutes) {
        val r = Rig(this, rules = Rules(piece = 1000)); val s = r.shelf("shelf"); val c = s.chapter("1", 6, 3000); r.world.room = r.rules.spareDisk + 20_000; val e = r.engine(); host(e); e.add(listOf(c)); delay(HOUR); assertEquals(Why.DISK_FULL, e.why(c)); r.world.room = r.rules.spareDisk + 40_000; delay(HOUR); assertNull(r.wrong(e, c))
    }

    // ---- Lost pages and signing in

    @Test fun `a page that is missing for less than an hour is no gap, however often the user asks`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); host(e); r.line = { if (it.page == 2 && r.now < 40 * MINUTE) Reply.No(404) else null }; e.add(listOf(c)); repeat(5) { delay(9 * MINUTE); e.retry(listOf(c.key)) }; r.until(HOUR) { e.state(c) == State.READY }; assertNull(r.wrong(e, c))
    }

    @Test fun `a short chapter that is lost altogether is not ready`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 2); val e = r.engine(); host(e); r.line = { Reply.No(404) }; e.add(listOf(c)); delay(5 * DAY); assertEquals(State.WANTED, e.state(c)); assertEquals(Why.PAGES_GONE, e.why(c))
    }

    @Test fun `a new version with many holes does not replace the old one`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 8); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; r.source.chapters["1"] = MutableList(8) { FakePage("v2-$it", Pictures.png(500 + it)) }; s.world.file(e.pages(c.key)[1].path!!)!!.data = ByteArray(3)
        r.line = { if (it.page > 2) Reply.No(404) else null }; e.verify(listOf(c.key)); delay(5 * DAY); assertEquals(0, e.chapters.value[c.key]!!.gaps); assertTrue(e.pages(c.key).all { it.path != null })
    }

    @Test fun `a page that needs signing in stops the source`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); host(e); var out = true; r.line = { if (out) Reply.No(401) else null }; e.add(listOf(c)); delay(DAY); assertEquals(Why.SIGN_IN, e.why(c)); assertTrue(r.fetched.size <= 6, "${r.fetched.size}"); out = false; e.signedIn("s"); delay(MINUTE); assertNull(r.wrong(e, c))
    }

    @Test fun `one refusal an hour after many does not send the chapter away again`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 10); val e = r.engine(); host(e); var once = true; r.line = { if (r.now < 5 * MINUTE) Reply.No(500) else if (it.page == 0 && once) { once = false; Reply.No(500) } else null }; e.add(listOf(c)); r.until(DAY) { !once }; val at = r.now; r.until(DAY) { e.state(c) == State.READY }; assertTrue(r.now - at < 5 * MINUTE, "${(r.now - at) / MINUTE} min")
    }

    // ---- Cuts and outages

    @Test fun `pages that are cut count towards the daily limit`() = rig { s ->
        val r = s.r; val all = (1..5).map { r.source.chapter("$it", 5) }; val e = r.engine(); host(e); r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, 200_000); r.line = { delay(1000); Reply.Line("cut", 20_000) }
        e.nextUp(all); delay(5 * HOUR); assertTrue(r.fetched.size <= 11, "${r.fetched.size}"); assertEquals(Why.DAILY_LIMIT, e.why(all[0]))
    }

    @Test fun `an outage of an hour is not a thousand requests`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); host(e); r.source.before = { throw IOException("refused") }; e.add(listOf(c)); delay(HOUR); assertTrue(r.source.asked.size in 60..200, "${r.source.asked.size}")
    }

    @Test fun `only the chapter that is agreed on uses its own mobile data`() = rig { s ->
        val r = s.r; val a = r.source.chapter("1", 5, 50_000); val b = r.source.chapter("2", 5); val e = r.engine(); host(e); r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, 100_000); e.add(listOf(a), onMobile = true); e.nextUp(listOf(a, b)); delay(HOUR); assertEquals(State.READY, e.state(b))
    }

    // ---- How long it waits

    @Test fun `a wait that was over long ago does not make the next one longer`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 60); val e = r.engine(); host(e); r.line = { if (it.page % 10 == 5 && r.fetched.count { g -> g.what == it.what } == 1) Reply.No(429) else null }; e.add(listOf(c)); r.until(12 * MINUTE) { e.state(c) == State.READY }; assertNull(r.wrong(e, c))
    }

    @Test fun `a server that asks for two days gets at least one`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); host(e); r.line = { Reply.No(429, 2 * DAY) }; e.add(listOf(c)); delay(5 * DAY); assertTrue(r.fetched.size <= 12, "${r.fetched.size}")
    }

    @Test fun `a chapter that never works is asked for less and less`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 1); val e = r.engine(); host(e); r.line = { Reply.No(500) }; e.add(listOf(c))
        delay(5 * DAY); assertTrue(r.fetched.size <= 400, "${r.fetched.size}"); assertTrue(r.fetched.count { it.at > r.now - DAY } <= 3 * 25) // three times an hour in the end, so that it is not kept waiting for long
    }

    @Test fun `after ten minutes a line that was too bad gets another chance, and one more cut does not end it`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); host(e); var once = true; var bad = true; r.line = { if (bad) { delay(1000); Reply.Line("cut", 100) } else if (once) { once = false; delay(1000); Reply.Line("cut", 100) } else null }
        e.add(listOf(c)); r.until(HOUR) { e.why(c) == Why.LINE_TOO_BAD }; bad = false; r.until(12 * MINUTE) { e.state(c) == State.READY }
    }

    @Test fun `a chapter costs two looks at its page list and one request for each page`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); e.add(listOf(c)); e.work(DAY); assertEquals(2, r.source.asked.size); assertEquals(5, r.fetched.size)
    }

    // ---- The power

    @Test fun `the power may fail right after a chapter was saved or repaired, and nothing has to be fetched again`() {
        val bad = ArrayList<String>()
        for (seed in 0..15) for (repair in listOf(false, true)) for (file in listOf(false, true)) rig(World(Random(seed)), Rules(piece = 1000)) { s ->
            val r = s.r; val from = if (file) r.shelf("shelf") else r.source; val c = from.chapter("1", 4); var e = r.engine(); var h = host(e); e.add(listOf(c)); while (e.state(c) != State.READY) delay(1)
            if (repair) { s.world.file(e.pages(c.key)[1].path!!)!!.let { it.data = ByteArray(3); it.safe = it.data }; e.verify(listOf(c.key)); while (e.chapters.value[c.key]!!.toFix > 0) delay(1) }
            s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.POWER); r.boot++; val n = r.fetched.size; e = r.engine(); host(e); delay(HOUR); (r.wrong(e, c) ?: if (r.fetched.size > n) "${r.fetched.size - n} fetched again" else null)?.let { bad += "seed $seed, repair $repair, file $file: $it" }
        }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun `a file that is all here is not fetched again after a power cut`() {
        val again = ArrayList<String>()
        for (k in 1..200) rig(World(Random(k)), Rules(piece = 1000)) { s ->
            val r = s.r; val c = r.shelf("shelf").chapter("1", 5, 2000); var e = r.engine(); e.start(); e.add(listOf(c)); r.until { true }; s.world.killAt = s.world.steps + k; val h = host(e); while (!s.world.dead && e.state(c) != State.READY) delay(1)
            if (!s.world.dead) return@rig; val n = r.fetched.size; h.cancelAndJoin(); s.world.crash(Loss.POWER); if (r.ledger.all().values.none { "\"here\":true" in it }) return@rig
            r.boot++; e = r.engine(); host(e); r.until(HOUR) { r.wrong(e, c) == null }; if (r.fetched.size > n) again += "step $k: ${r.fetched.size - n}"
        }
        assertEquals(emptyList<String>(), again)
    }

    // ---- The database, and what is left to do

    @Test fun `one row that cannot be read does not keep the app from starting`() = rig { s ->
        val r = s.r; val (a, b) = (1..2).map { r.source.chapter("$it", 2) }; var e = r.engine(); val h = host(e); e.add(listOf(a)); r.until { e.state(a) == State.READY }; h.cancelAndJoin()
        s.world.ledger.write(mapOf("c/" + a.key.id to "{\"state\":\"FROM_ANOTHER_VERSION\"}")); e = r.engine(); host(e); e.add(listOf(b)); r.until(HOUR) { e.state(b) == State.READY && e.state(a) == State.READY }
    }

    @Test fun `mobile data used before a restart is remembered`() = rig { s ->
        val r = s.r; val all = (1..3).map { r.source.chapter("$it", 5, 20_000) }; r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, 100_000)
        for (i in 0..2) { val e = r.engine(); val h = host(e); e.nextUp(all); delay(HOUR); s.die(h) }; assertTrue(r.fetched.size <= 6, "${r.fetched.size} pages of 20 KB for 100 KB a day")
    }

    @Test fun `what is left is told rightly for pages, for files and for chapters not yet looked at`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; r.bytesPerSecond = 1000; val all = (1..3).map { r.source.chapter("$it", 10) }; val e = r.engine(); host(e); e.add(all); r.until { e.chapters.value[all[0].key]!!.done >= 5 }
        assertEquals(30 - e.chapters.value[all[0].key]!!.done, e.pace.value.pagesLeft); r.until { all.all { e.state(it) == State.READY } }
        val f = r.shelf("shelf").chapter("f", 5, 2000); e.add(listOf(f)); r.until { e.chapters.value[f.key]!!.done >= 5 }; assertTrue(e.pace.value.bytesLeft in 4000..7000, "${e.pace.value.bytesLeft} bytes left, ${e.chapters.value[f.key]}")
    }

    @Test fun `a deleted chapter does not come back after a power cut`() {
        for (seed in 0..15) rig(World(Random(seed))) { s ->
            val r = s.r; val c = r.source.chapter("1", 3); var e = r.engine(); val h = host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; e.delete(listOf(c.key))
            s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.POWER); r.boot++; e = r.engine(); e.start(); assertNull(e.chapters.value[c.key], "seed $seed")
        }
    }

    @Test fun `a chapter whose first deletion was cut short can be deleted the next time`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 3); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; var bad = true
        s.disk.before = { op, p -> if (bad && op == "delete" && p.startsWith("trash")) throw IOException("EIO") }; e.delete(listOf(c.key)); e.add(listOf(c)); delay(MINUTE); bad = false; r.until(DAY) { e.state(c) == State.READY }
        e.delete(listOf(c.key)); assertNull(e.chapters.value[c.key]); for (d in listOf("library", "staging", "trash")) assertEquals(emptyList(), s.world.disk.list(d), d)
    }

    @Test fun `a chapter whose move into the library was lost is fetched again by itself`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 3); var e = r.engine(); val h = host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; s.die(h); r.boot++
        s.world.disk.rename("library/${c.key.id}", "staging/${c.key.id}"); e = r.engine(); host(e); r.until(HOUR) { e.state(c) == State.READY }; assertNull(r.wrong(e, c))
    }

    @Test fun `a repaired chapter shows no old trouble, and is read back after the next restart too`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 3); var e = r.engine(); var h = host(e); e.add(listOf(c)); r.until { e.state(c) == State.READY }; h.cancelAndJoin(); r.boot++; e = r.engine(); h = host(e); delay(HOUR)
        s.world.file(e.pages(c.key)[1].path!!)!!.data = ByteArray(3); var bad = true; r.line = { if (bad) Reply.No(500) else null }; e.verify(listOf(c.key)); r.until(HOUR) { e.why(c) == Why.PAGE_REFUSED }; bad = false
        r.until(DAY) { e.chapters.value[c.key]!!.toFix == 0 }; val now = e.chapters.value[c.key]!!; assertEquals(null to null, now.why to now.until)
        s.die(h); r.boot++; e = r.engine(); val page = e.run { start(); pages(c.key)[1].path!! }; s.world.file(page)!!.let { it.data = ByteArray(it.data.size) }; host(e); delay(HOUR); assertNull(r.wrong(e, c))
    }

    @Test fun `finding out about a credits page does not cost the pages of a repair that is under way`() = rig { s ->
        val r = s.r; val credits = Pictures.png(5050); val all = (1..3).map { r.source.chapter("$it", 6) }; for (l in all) r.source.chapters.getValue(l.chapter)[3].bytes = credits
        r.bytesPerSecond = 100; val e = r.engine(); host(e); e.add(all); r.line = { if (r.fetched.count { g -> g.page == 3 } == 4 && it.page == 3) delay(20_000); null }
        r.until(DAY) { e.chapters.value.values.any { it.state == State.READY && it.toFix > 0 } }
        val c = all.first { e.chapters.value[it.key]!!.toFix > 0 }; for (i in 0..5) if (i != 3) s.world.file(e.pages(c.key)[i].path!!)!!.data = ByteArray(3); e.verify(listOf(c.key)); r.until(DAY) { all.all { r.wrong(e, it) == null } }
        assertTrue(r.fetched.size <= 18 + 5 + 1 + 1, "${r.fetched.size}")
    }

    // ---- Found by taking lines out

    @Test fun `a repaired page is read back after a power cut in the middle of the repair`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 4); var e = r.engine(); val h = host(e); e.add(listOf(c)); delay(MINUTE); assertNull(r.wrong(e, c))
        s.world.file(e.pages(c.key)[1].path!!)!!.data = ByteArray(9); var swapped = false
        s.disk.before = { op, p -> if (swapped) s.world.dead = true; if (op == "rename" && p.endsWith("${c.key.id}/manifest.json")) swapped = true } // dies right after the step that counts
        e.verify(listOf(c.key)); while (!s.world.dead) delay(100); h.cancelAndJoin(); s.disk.before = { _, _ -> }
        s.world.crash(Loss.KILL); r.boot++; s.world.file("library/${c.key.id}/0002-1.png")!!.let { it.data = ByteArray(it.data.size) } // what a disk leaves that did not flush
        e = r.engine(); host(e); delay(DAY); assertNull(r.wrong(e, c), "${e.chapters.value[c.key]}")
    }

    @Test fun `closing the reader does not cost the pages of a repair that waits for the disk`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 20); val e = r.engine(); host(e); e.add(listOf(c)); delay(MINUTE); assertNull(r.wrong(e, c))
        r.source.chapters["1"] = MutableList(20) { FakePage("v2-$it", Pictures.png(500 + it)) }; s.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(9)
        var failed = false; s.disk.before = { op, p -> if (!failed && op == "write" && p.endsWith("manifest.json.new")) { failed = true; throw IOException("no space left on device") } }
        val n = r.fetched.size; e.open(c); while (!failed) delay(100); delay(1000); e.close(c.key); delay(HOUR); assertNull(r.wrong(e, c)); assertTrue(r.fetched.size - n <= 21, "${r.fetched.size - n} pages fetched for a chapter of 20")
    }

    @Test fun `a damaged page is better than a gap`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 4); val e = r.engine(); host(e); r.line = { if (it.page == 2) Reply.No(404) else null }; e.add(listOf(c)); delay(3 * HOUR); assertEquals(1, e.chapters.value[c.key]!!.gaps)
        r.line = { if (it.page == 2) Reply.Body(r.source.chapters["1"]!![2].bytes.copyOf(900)) else null }; e.verify(listOf(c.key)); delay(3 * DAY); val x = e.chapters.value[c.key]!!; assertEquals(0, x.gaps, "$x ${r.fetched.count { it.page == 2 }}")
    }

    @Test fun `chosen chapters that are next anyway stay in the order asked for`() = rig { s ->
        val r = s.r; val bulk = (1..5).map { r.source.chapter("b$it", 1) }; val next = (1..3).map { r.source.chapter("n$it", 1) }; val e = r.engine(); e.add(bulk); e.work(DAY); e.add((6..9).map { r.source.chapter("b$it", 1) }); e.nextUp(next); e.first(listOf(next[1].key)); r.fetched.clear(); e.work(DAY)
        assertEquals("n2", r.fetched.first().chapter, "${r.fetched.map { it.chapter }}")
    }

    @Test fun `a connection that ends before the first byte is the line's fault`() = rig { s ->
        val r = s.r; val all = (1..4).map { r.source.chapter("$it", 10) }; val rnd = Random(4); val e = r.engine(); host(e); r.line = { if (rnd.nextInt(100) < 70) Reply.Body(ByteArray(0), sure = false) else null }
        e.add(all); r.until(HOUR) { e.chapters.value.values.all { it.state == State.READY } }
    }

    @Test fun `a power cut in the middle of a chapter costs no more than the last pages`() {
        val again = ArrayList<Int>()
        for (seed in 0..15) runTest(timeout = 5.minutes) {
            val w = World(Random(seed)); val r = Rig(this, w); val c = r.source.chapter("1", 50); r.bytesPerSecond = 1000; var e = r.engine(); val h = host(e)
            e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.done >= 40 }; w.dead = true; h.cancelAndJoin(); w.crash(Loss.POWER); r.boot++; e = r.engine(); host(e); r.until { r.wrong(e, c) == null }; again += r.fetched.size - 50
        }
        assertTrue(again.max() <= 3, "pages fetched twice, for 16 power cuts after 40 of 50 pages: $again")
    }
}
