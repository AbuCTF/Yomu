package yomu.engine

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Chapters that come as one CBZ file. */
class ArchiveTest {
    private fun rig(body: suspend TestScope.(Rig, FakeShelf) -> Unit) = runTest { val r = Rig(this, rules = Rules(piece = 1000)); body(r, r.shelf("shelf")); assertEquals(emptyList(), r.errors) }
    private fun TestScope.host(e: Engine) = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }
    private suspend fun Rig.until(limit: Long = 7 * DAY, done: () -> Boolean) { val end = now + limit; while (!done()) { check(now < end) { "still not: ${last?.chapters?.value?.values}, ${last?.rest?.value}" }; delay(200) } }

    @Test fun `a file arrives in pieces and becomes a chapter`() = rig { r, s ->
        val c = s.chapter("1", 6, size = 3000); val next = r.source.chapter("2", 3); val e = r.engine(); e.add(listOf(c, next)); e.work(DAY)
        assertNull(r.wrong(e, c)); assertNull(r.wrong(e, next)); val pieces = (s.zip("1").size + 999) / 1000
        assertEquals((0 until pieces).toList(), r.fetched.filter { it.source == "shelf" }.map { it.page })
        assertEquals(7, r.world.disk.list("library/${c.key.id}").size); assertEquals(emptyList(), r.world.disk.list("staging"))
    }

    @Test fun `on a bad line only the pieces that were cut are asked for again`() = rig { r, s ->
        val c = s.chapter("1", 10, size = 10_000); val rnd = Random(4); val e = r.engine(); host(e); var cuts = 0; r.bytesPerSecond = 2000
        r.line = { if (rnd.nextInt(3) == 0) { cuts++; delay(3000); Reply.Line("cut", 500) } else null }
        e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.done > 10 }; val now = e.chapters.value[c.key]!!; assertTrue(now.inMegabytes && now.total > 100); assertEquals(emptyList(), e.pages(c.key))
        r.until { e.chapters.value[c.key]!!.state == State.READY }; assertNull(r.wrong(e, c)); assertEquals((s.zip("1").size + 999) / 1000 + cuts, r.fetched.size)
    }

    @Test fun `a restart goes on where it was`() = rig { r, s ->
        val c = s.chapter("1", 10, size = 5000); r.bytesPerSecond = 2000; var e = r.engine(); val h = host(e); e.add(listOf(c)); r.until { r.fetched.size > 20 }; h.cancel(); delay(100)
        e = r.engine(); e.work(DAY); assertNull(r.wrong(e, c)); assertTrue(r.fetched.size <= (s.zip("1").size + 999) / 1000 + 2)
    }

    @Test fun `a server that cannot do pieces works too`() = rig { r, s -> s.ranges = false; val c = s.chapter("1", 6, size = 3000); val e = r.engine(); e.add(listOf(c)); e.work(DAY); assertNull(r.wrong(e, c)); assertEquals(1, r.fetched.size) }

    @Test fun `pieces of two versions are never mixed`() = rig { r, s ->
        val c = s.chapter("1", 6, size = 3000); var v = 1; s.mark = { "v$v" }; val e = r.engine(); host(e); r.bytesPerSecond = 5000; e.add(listOf(c)); r.until { r.fetched.size > 6 }
        s.chapters["1"] = MutableList(7) { FakePage("x", Pictures.png(900 + it, 2500)) }; v = 2; r.until { e.chapters.value[c.key]!!.state == State.READY }; assertNull(r.wrong(e, c))
    }

    @Test fun `a server that makes the file anew for every request is asked for all of it`() = rig { r, s ->
        var n = 0; s.mark = { "v${n++}" }; val c = s.chapter("1", 6, size = 3000); val e = r.engine(); e.add(listOf(c)); e.work(DAY); assertNull(r.wrong(e, c)); assertTrue(r.fetched.size < 8, "${r.fetched.size}")
    }

    @Test fun `a file that was damaged on the way is fetched again, a page that is damaged at the source becomes a gap`() = rig { r, s ->
        val c = s.chapter("1", 6, size = 3000); val e = r.engine(); host(e); var broken = 1; val zip = s.zip("1")
        r.line = { g -> if (broken > 0 && g.page == 4) { broken--; Reply.Piece(zip.copyOfRange(4000, 5000).also { it[500] = (it[500] + 1).toByte() }, zip.size.toLong(), "v1") } else null }
        e.add(listOf(c)); delay(MINUTE); assertEquals(Why.FILE_DAMAGED, e.chapters.value[c.key]!!.why); r.until(2 * HOUR) { e.chapters.value[c.key]!!.state == State.READY }; assertNull(r.wrong(e, c))
        val d = s.chapter("2", 6, size = 3000); broken = 9; val zip2 = s.zip("2"); r.line = { g -> if (g.page == 17) Reply.Piece(zip2.copyOfRange(17_000, 18_000).also { it[500] = (it[500] + 1).toByte() }, zip2.size.toLong(), "v1") else null }
        e.add(listOf(d)); r.until(2 * HOUR) { e.chapters.value[d.key]!!.state == State.READY }; assertEquals(1, e.chapters.value[d.key]!!.gaps); assertEquals(Flaw.GONE, e.pages(d.key)[5].flaw)
        r.line = { null }; e.verify(listOf(d.key)); r.until(HOUR) { r.wrong(e, d) == null }
    }

    @Test fun `something that is no comic is not fetched over and over`() = rig { r, s ->
        val c = s.chapter("1", 6, size = 3000); val e = r.engine(); host(e); r.line = { if (it.page * 1000 < 18_000) Reply.Piece(ByteArray(1000) { 7 }, 18_000, "v1") else null }
        e.add(listOf(c)); delay(3 * DAY); assertEquals(State.WANTED, e.chapters.value[c.key]!!.state); assertTrue(r.fetched.size <= 18 * 5, "${r.fetched.size}")
    }

    @Test fun `a bad page of a saved chapter brings the whole file, and the old one stays until then`() = rig { r, s ->
        val c = s.chapter("1", 6, size = 3000); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.state == State.READY }; r.bytesPerSecond = 2000
        r.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(3); e.verify(listOf(c.key)); delay(3000); assertEquals(6, e.pages(c.key).count { it.path != null }); r.until { r.wrong(e, c) == null }; assertEquals(7, r.world.disk.list("library/${c.key.id}").size)
    }

    @Test fun `it can be cancelled at every moment`() { for (at in 0..60) rig { r, s ->
        val c = s.chapter("1", 6, size = 3000); r.bytesPerSecond = 4000; if (at % 3 == 0) s.ranges = false; val e = r.engine(); host(e); e.add(listOf(c)); delay(at * 90L); e.delete(listOf(c.key)); assertNull(e.chapters.value[c.key])
        assertEquals(emptyList(), r.world.disk.list("staging") + r.world.disk.list("library")); delay(MINUTE); assertEquals(emptyList(), r.world.disk.list("staging") + r.world.disk.list("library")); e.add(listOf(c)); r.until { r.wrong(e, c) == null }
    } }

    @Test fun `killed or without power at any step, it arrives`() {
        val bad = ArrayList<String>(); var runs = 0; var last = 0
        for (loss in Loss.entries) for (ranges in listOf(true, false)) { var k = 1; while (true) { var died = false; runTest {
            val w = World(Random(k), loss != Loss.POWER_LYING_DISK); val r = Rig(this, w, Rules(piece = 1000)); val s = r.shelf("shelf"); s.ranges = ranges; val c = s.chapter("1", 4, size = 1500); w.killAt = k
            val run = launch { try { val e = r.engine(); e.add(listOf(c)); e.work(2 * MINUTE) } catch (x: Exception) { if (!w.dead) throw x } }; while (run.isActive && !w.dead) delay(50)
            if (w.dead) { died = true; run.cancel(); run.join(); w.crash(loss); if (loss != Loss.KILL) r.boot++ }; w.killAt = -1
            val e = r.engine(); e.add(listOf(c)); e.work(2 * MINUTE); if (loss == Loss.POWER_LYING_DISK) { e.retry(listOf(c.key)); e.work(2 * MINUTE) } // the file can look damaged there
            r.wrong(e, c)?.let { bad += "$loss, ranges $ranges, step $k: $it" }; assertEquals(emptyList(), w.disk.list("staging")); assertEquals(emptyList(), r.errors)
        }; runs++; last = k; if (!died) break; k++ } }
        println("ARCHIVE: $runs runs, ${bad.size} broken"); assertEquals(emptyList(), bad.take(20)); assertTrue(last > 40)
    }
}
