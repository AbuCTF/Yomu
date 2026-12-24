package yomu.engine

import java.io.IOException
import kotlin.random.Random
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

/** One thing that fails at a bad moment: a flush, a read, the database. */
class StorageTest {
    class Setup(val r: Rig, val disk: Hooked, val ledger: HookedLedger, val world: World)
    private fun rig(world: World = World(), rules: Rules = Rules(), body: suspend TestScope.(Setup) -> Unit) = runTest(timeout = 5.minutes) { val d = Hooked(world.disk); val l = HookedLedger(world.ledger); body(Setup(Rig(this, world, rules, disk = d, ledger = l), d, l, world)) }
    private fun TestScope.host(e: Engine): Job = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }
    private suspend fun Rig.until(limit: Long = 7 * DAY, done: () -> Boolean) { val end = now + limit; while (!done()) { check(now < end) { "still not: ${last?.chapters?.value?.values}, ${last?.rest?.value}" }; delay(200) } }
    /** Pages the reader gets that are there and whole. */
    private fun Setup.readable(e: Engine, l: Label) = e.pages(l.key).count { p -> p.path?.let { world.disk.read(it) }?.let { ImageCheck.check(it) is Check.Whole } == true }

    @Test fun `a failed flush after the move into the library costs nothing`() = rig { s ->
        val r = s.r; val all = (1..3).map { r.source.chapter("$it", 5) }; val e = r.engine(); host(e); var once = true
        s.disk.before = { op, p -> if (once && op == "syncDir" && p == "library" && s.world.disk.exists("library/${all[0].key.id}")) { once = false; throw IOException("EIO") } }
        e.add(all); delay(3 * DAY)
        assertEquals(listOf(null, null, null), all.map { r.wrong(e, it) }, "pages fetched: ${r.fetched.groupingBy { it.what }.eachCount()}, rest ${e.rest.value}")
    }
    @Test fun `a failed flush at the very first start does not cost the library`() { for (fails in 1..3) rig { s ->
        val r = s.r; val all = (1..3).map { r.source.chapter("$it", 5) }; var e = r.engine(); val h = host(e); var n = 0
        s.disk.before = { op, p -> if (op == "syncDir" && p == "" && n++ < fails) throw IOException("EIO") }
        e.add(all); delay(3 * DAY); assertEquals(listOf(null, null, null), all.map { r.wrong(e, it) })
        s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.POWER); r.boot++; e = r.engine(); e.start(); assertEquals(listOf(null, null, null), all.map { r.wrong(e, it) })
    } }
    @Test fun `a failed database write after the move into the library costs nothing`() = rig { s ->
        val r = s.r; val all = (1..3).map { r.source.chapter("$it", 5) }; val e = r.engine(); host(e); var once = true
        s.ledger.before = { if (once && it.values.any { v -> v != null && "READY" in v }) { once = false; throw IOException("database or disk is full") } }
        e.add(all); delay(3 * DAY)
        assertEquals(listOf(null, null, null), all.map { r.wrong(e, it) }, "pages fetched: ${r.fetched.groupingBy { it.what }.eachCount()}, rest ${e.rest.value}")
    }

    @Test fun `a kill while a renewed chapter is saved does not cost its pages`() {
        var worst = 0; var at = 0; var points = 0
        for (k in 1..400) { var fetched = 0; var died = false
            rig { s -> val r = s.r; val c = r.source.chapter("1", 20); var e = r.engine(); var h = host(e); e.add(listOf(c)); delay(MINUTE); assertNull(r.wrong(e, c))
                r.source.chapters["1"] = MutableList(20) { FakePage("v2-$it", Pictures.png(500 + it)) }; s.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(9)
                val n = r.fetched.size; var inRepair = false; s.disk.before = { op, p -> if (!inRepair && op == "rename" && p.startsWith("library/")) { inRepair = true; s.world.steps = 0; s.world.killAt = k } }
                e.verify(listOf(c.key)); delay(MINUTE)
                if (s.world.dead) { died = true; h.cancelAndJoin(); s.world.crash(Loss.KILL); e = r.engine(); h = host(e); e.start(); delay(HOUR) }
                assertNull(r.wrong(e, c)); fetched = r.fetched.size - n }
            if (!died) break; points++
            if (fetched > worst) { worst = fetched; at = k } }
        assertTrue(worst <= 23, "$worst pages fetched for a chapter of 20, killed at step $at of saveRepair")
    }
    @Test fun `a failed write while a renewed chapter is saved does not cost its pages`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 20); val e = r.engine(); host(e); e.add(listOf(c)); delay(MINUTE); assertNull(r.wrong(e, c))
        r.source.chapters["1"] = MutableList(20) { FakePage("v2-$it", Pictures.png(500 + it)) }; s.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(9)
        var once = true; s.disk.before = { op, p -> if (once && op == "write" && p.endsWith("manifest.json.new")) { once = false; throw IOException("no space left on device") } }
        val n = r.fetched.size; e.verify(listOf(c.key)); delay(HOUR); assertNull(r.wrong(e, c)); assertTrue(r.fetched.size - n <= 21, "${r.fetched.size - n} pages fetched for a chapter of 20")
    }

    @Test fun `a failed read of the manifest does not cost the chapter`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 30); val e = r.engine(); host(e); e.add(listOf(c)); delay(MINUTE); assertNull(r.wrong(e, c)); r.net.value = Net(false)
        var once = true; s.disk.before = { op, p -> if (once && op == "read" && p.endsWith("manifest.json")) { once = false; throw IOException("Too many open files") } }
        e.open(c); delay(MINUTE); assertEquals(30, e.pages(c.key).count { it.path != null }, "without a line, the reader has ${e.pages(c.key)} and status ${e.chapters.value[c.key]}")
    }

    @Test fun `with a full database the library is still there`() = rig { s ->
        val r = s.r; val a = r.source.chapter("1", 5); val b = r.source.chapter("2", 5); var e = r.engine(); var h = host(e); e.add(listOf(a)); e.open(b); delay(MINUTE); assertNull(r.wrong(e, a)); assertNull(r.wrong(e, b))
        h.cancelAndJoin(); s.world.dead = true; s.world.crash(Loss.KILL); s.ledger.before = { throw IOException("database or disk is full") }
        e = r.engine(); val first = runCatching { e.start() }.exceptionOrNull(); val second = runCatching { e.open(a) }.exceptionOrNull()
        assertEquals(2, e.chapters.value.size, "start: $first, open: $second, chapters")
    }
    @Test fun `a full phone can be emptied from inside the app`() = rig { s ->
        val r = s.r; val a = r.source.chapter("1", 5); val e = r.engine(); val h = host(e); e.add(listOf(a)); delay(MINUTE); assertNull(r.wrong(e, a)); h.cancelAndJoin()
        val full = { s.world.disk.list("library/${a.key.id}").isNotEmpty() }
        s.ledger.before = { if (full()) throw IOException("database or disk is full") }
        val x = runCatching { e.delete(listOf(a.key)) }.exceptionOrNull(); assertEquals(emptyList(), s.world.disk.list("library"), "delete: $x")
    }

    @Test fun `pages spoilt by a power cut are noticed even if the database fails once`() {
        val bad = ArrayList<String>()
        for (seed in 0..20) rig(World(Random(seed))) { s ->
            val r = s.r; val c = r.source.chapter("1", 8, size = 2000); r.bytesPerSecond = 2000; var e = r.engine(); val h = host(e); e.add(listOf(c)); while (e.chapters.value[c.key]!!.done < 4) delay(100); assertEquals(State.WANTED, e.chapters.value[c.key]!!.state)
            s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.POWER); r.boot++
            var once = false; e = r.engine(); e.start(); once = true
            s.ledger.before = { if (once) { once = false; throw IOException("database is locked") } }
            host(e); delay(DAY)
            if (e.chapters.value[c.key]!!.let { it.state == State.READY && it.toFix == 0 }) r.wrong(e, c)?.let { bad += "seed $seed: READY, but $it" } else bad += "seed $seed: ${r.wrong(e, c)}"
        }
        assertEquals(emptyList<String>(), bad)
    }

    @Test fun `a page with a bad spot that the source has lost does not stop the queue`() = rig { s ->
        val r = s.r; val all = (1..3).map { r.source.chapter("$it", 5) }; val e = r.engine(); host(e); e.add(all.take(1)); delay(MINUTE); assertNull(r.wrong(e, all[0]))
        val spot = e.pages(all[0].key)[2].path!!; s.disk.before = { op, p -> if (op == "read" && p == spot) throw IOException("EIO") }
        r.line = { if (it.what == "1/2") Reply.No(404) else null }
        e.verify(listOf(all[0].key)); e.add(all.drop(1)); delay(3 * DAY)
        assertEquals(listOf(null, null), all.drop(1).map { r.wrong(e, it) }, "first: ${e.chapters.value[all[0].key]}, rest ${e.rest.value}")
    }

    @Test fun `a good page is not replaced by a broken one`() = rig { s ->
        val r = s.r; val credits = Pictures.png(5050, 3000); val all = (1..3).map { r.source.chapter("$it", 5) }; for (l in all) r.source.chapters.getValue(l.chapter)[4].bytes = credits
        val e = r.engine(); host(e); e.add(all.take(2)); delay(MINUTE); for (l in all.take(2)) assertNull(r.wrong(e, l))
        r.line = { if (it.page == 4 && r.fetched.count { g -> g.what == "3/4" } > 1) Reply.Body(credits.copyOf(1500)) else null } // the server spoils the file later
        e.add(all.drop(2)); delay(4 * DAY); for (l in all) assertNull(r.wrong(e, l), "chapter ${l.chapter}: ${e.chapters.value[l.key]}")
    }
    @Test fun `a good page stays good when the source loses it`() = rig { s ->
        val r = s.r; val credits = Pictures.png(5050, 3000); val all = (1..3).map { r.source.chapter("$it", 5) }; for (l in all) r.source.chapters.getValue(l.chapter)[4].bytes = credits
        val e = r.engine(); host(e); e.add(all.take(2)); delay(MINUTE)
        r.line = { if (it.page == 4 && r.fetched.count { g -> g.what == "3/4" } > 1) Reply.No(404) else null }
        e.add(all.drop(2)); delay(4 * DAY); assertEquals(listOf(0, 0, 0), all.map { e.chapters.value[it.key]!!.flawed })
    }

    @Test fun `a kill and then a power cut do not lose a chapter that was asked for`() {
        val lost = ArrayList<String>()
        for (k in 1..60) for (seed in 0..3) rig(World(Random(seed))) { s ->
            val r = s.r; val c = r.source.chapter("1", 2); var e = r.engine(); s.world.killAt = k
            val h = launch { try { e.add(listOf(c)); e.work(HOUR) } catch (x: Exception) { if (!s.world.dead) throw x } }
            while (h.isActive && !s.world.dead) delay(50); if (!s.world.dead) { h.join(); return@rig }
            s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.KILL)
            e = r.engine(); e.start(); s.world.dead = true; s.world.crash(Loss.POWER); r.boot++
            e = r.engine(); e.start(); if (e.chapters.value[c.key]?.state == State.MISSING) lost += "step $k seed $seed"
        }
        assertEquals(emptyList<String>(), lost)
    }

    @Test fun `old files go although the app was swiped away with a repaired chapter open`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 5); var e = r.engine(); var h = host(e); e.add(listOf(c)); delay(MINUTE); r.source.chapters["1"] = MutableList(5) { FakePage("v2-$it", Pictures.png(500 + it)) }; s.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(9)
        e.open(c); delay(MINUTE); assertNull(r.wrong(e, c)); h.cancelAndJoin(); s.world.dead = true; s.world.crash(Loss.KILL)
        e = r.engine(); e.start(); h = host(e); delay(DAY); assertEquals(6, s.world.disk.list("library/${c.key.id}").size)
    }

    class SQLiteFullException(m: String) : RuntimeException(m) // what Room throws is no IOException
    @Test fun `a database that throws what Android throws does not keep the app from starting`() = rig { s ->
        val r = s.r; val a = r.source.chapter("1", 5); val b = r.source.chapter("2", 5); var e = r.engine(); val h = host(e); e.add(listOf(a, b)); delay(MINUTE); assertNull(r.wrong(e, b))
        s.world.dir("library")!!.kids.remove(a.key.id); h.cancelAndJoin(); s.world.dead = true; s.world.crash(Loss.KILL); s.ledger.before = { throw SQLiteFullException("database or disk is full") }
        e = r.engine(); val x = runCatching { e.start() }.exceptionOrNull(); assertTrue(b.key in e.chapters.value, "start: $x, chapters: ${e.chapters.value.size}")
    }
    @Test fun `a delete that was cut off and a full database do not keep the app from starting`() = rig { s ->
        val r = s.r; val a = r.source.chapter("1", 5); val b = r.source.chapter("2", 5); var e = r.engine(); val h = host(e); e.add(listOf(a, b)); delay(MINUTE); assertNull(r.wrong(e, b)); h.cancelAndJoin()
        s.disk.before = { op, p -> if (op == "delete") throw IOException("EIO") }; runCatching { e.delete(listOf(a.key)) }; s.disk.before = { _, _ -> }
        s.world.dead = true; s.world.crash(Loss.KILL); s.ledger.before = { throw IOException("database or disk is full") }
        e = r.engine(); val x = runCatching { e.start() }.exceptionOrNull(); assertTrue(b.key in e.chapters.value, "start: $x, chapters: ${e.chapters.value.size}")
    }
    @Test fun `the first start may be killed before its folders are flushed`() {
        val lost = ArrayList<String>()
        for (k in 1..5) for (seed in 0..20) rig(World(Random(seed))) { s ->
            val r = s.r; val c = r.source.chapter("1", 2); var e = r.engine(); s.world.killAt = k
            runCatching { e.start() }; if (!s.world.dead) return@rig; s.world.crash(Loss.KILL)
            e = r.engine(); e.add(listOf(c)); e.work(HOUR); assertNull(r.wrong(e, c)); s.world.dead = true; s.world.crash(Loss.POWER); r.boot++
            e = r.engine(); e.start(); if (e.chapters.value[c.key]?.state != State.READY) lost += "step $k seed $seed: ${e.chapters.value[c.key]?.state}"
        }
        assertEquals(emptyList<String>(), lost)
    }

    private fun Rig.newVersion() { source.chapters["1"] = MutableList(10) { FakePage("v2-$it", Pictures.png(500 + it)) } }
    @Test fun `a repair that was finished after a kill is safe from a power cut later on`() {
        val bad = ArrayList<String>()
        for (seed in 0..20) rig(World(Random(seed))) { s ->
            val r = s.r; val c = r.source.chapter("1", 10); var e = r.engine(); var h = host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }
            r.newVersion(); s.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(9); var once = true
            s.disk.before = { op, p -> if (once && op == "syncDir" && s.world.disk.list(p).let { "manifest.json" in it && "manifest.json.new" !in it && "0010-1.png" in it }) { once = false; s.world.dead = true } } // killed right after the new manifest is in place
            e.verify(listOf(c.key)); r.until { s.world.dead }
            h.cancelAndJoin(); s.world.crash(Loss.KILL); e = r.engine(); h = host(e); r.until { r.wrong(e, c) == null }; delay(DAY) // all is well for a day
            s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.POWER); r.boot++; e = r.engine(); host(e); delay(DAY)
            r.wrong(e, c)?.let { bad += "seed $seed: a day after the power cut, with a good line, ${s.readable(e, c)} of 10 pages can be read, and the status is ${e.chapters.value[c.key]!!.run { "$state, toFix $toFix" }}" }
        }
        assertEquals(emptyList<String>(), bad)
    }
    @Test fun `one failed flush at the end of a repair does not cost the chapter when the power goes later`() {
        val bad = ArrayList<String>()
        for (seed in 0..20) rig(World(Random(seed))) { s ->
            val r = s.r; val c = r.source.chapter("1", 10); var e = r.engine(); val h = host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }
            r.newVersion(); s.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(9); var swapped = false; var once = true
            s.disk.before = { op, p -> if (op == "rename" && p.endsWith("/manifest.json")) swapped = true; if (once && swapped && op == "syncDir" && p.startsWith("library/")) { once = false; throw IOException("EIO") } }
            e.verify(listOf(c.key)); r.until { r.wrong(e, c) == null }; assertTrue(!once); delay(DAY)
            s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.POWER); r.boot++; r.net.value = Net(false); e = r.engine(); host(e); delay(HOUR) // and the source cannot help
            if (s.readable(e, c) < 9) bad += "seed $seed: ${s.readable(e, c)} of 10 pages left, ${e.chapters.value[c.key]!!.run { "$state, toFix $toFix" }}"
        }
        assertEquals(emptyList<String>(), bad)
    }
    @Test fun `a power cut costs no more than the last pieces, also if the first flush had failed or the app was killed before it`() {
        for (kill in listOf(false, true)) { val again = ArrayList<Int>()
            for (seed in 0..15) rig(World(Random(seed)), Rules(piece = 1000)) { s ->
                val w = s.world; val r = s.r; val c = r.shelf("shelf").chapter("1", 10, 5000); r.bytesPerSecond = 1000; var e = r.engine(); var h = host(e); var once = true
                s.disk.before = { op, p -> if (once && op == "syncDir" && p == "staging") { once = false; if (kill) w.dead = true else throw IOException("EIO") } }
                e.add(listOf(c)); if (kill) { r.until { w.dead }; h.cancelAndJoin(); w.crash(Loss.KILL); e = r.engine(); h = host(e); e.start() }; r.until { e.chapters.value[c.key]!!.done >= 40 }
                w.dead = true; h.cancelAndJoin(); w.crash(Loss.POWER); r.boot++; e = r.engine(); host(e); r.until { r.wrong(e, c) == null }; again += r.fetched.size - ((r.sources["shelf"] as FakeShelf).zip("1").size + 999) / 1000
            }
            assertTrue(again.max() <= 5, "kill $kill, pieces fetched twice, for 16 power cuts after 40 of 52 pieces: $again")
        }
    }
    @Test fun `a deleted chapter does not come back after a kill and a power cut`() {
        val bad = ArrayList<String>()
        for (k in 1..12) for (seed in 0..5) rig(World(Random(seed))) { s ->
            val r = s.r; val c = r.source.chapter("1", 3); var e = r.engine(); var h = host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }; s.world.steps = 0; s.world.killAt = k
            val d = launch { try { e.delete(listOf(c.key)) } catch (x: Exception) { if (!s.world.dead) throw x } }; d.join(); if (!s.world.dead) return@rig
            h.cancelAndJoin(); s.world.crash(Loss.KILL); e = r.engine(); h = host(e); e.start(); if (e.chapters.value[c.key] != null) e.delete(listOf(c.key)); assertNull(e.chapters.value[c.key]); delay(DAY)
            s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.POWER); r.boot++; e = r.engine(); host(e); delay(HOUR)
            e.chapters.value[c.key]?.let { bad += "killed at step $k, seed $seed: ${it.state}, ${it.done} pages" }
        }
        assertEquals(emptyList<String>(), bad)
    }
    @Test fun `one failed write at the end of a repair does not cost the whole file again`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 20, size = 3000); val e = r.engine(); host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }; val n = r.fetched.size
        s.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(9); var once = true; s.disk.before = { op, p -> if (once && op == "write" && p.endsWith("manifest.json.new")) { once = false; throw IOException("EIO") } }
        e.verify(listOf(c.key)); r.until { !once }; delay(DAY); assertNull(r.wrong(e, c)); assertTrue(r.fetched.size - n <= n + 1, "${r.fetched.size - n} pieces fetched for a file of $n")
    }
    @Test fun `a kill at the end of a repair does not cost the whole file again`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 20, size = 3000); var e = r.engine(); val h = host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }; val n = r.fetched.size
        s.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(9); s.disk.before = { op, p -> if (op == "sync" && p.endsWith("manifest.json.new")) s.world.dead = true }
        e.verify(listOf(c.key)); r.until { s.world.dead }; h.cancelAndJoin(); s.disk.before = { _, _ -> }; s.world.crash(Loss.KILL); e = r.engine(); host(e); delay(DAY); assertNull(r.wrong(e, c)); assertTrue(r.fetched.size - n <= n + 1, "${r.fetched.size - n} pieces fetched for a file of $n")
    }
    @Test fun `one failed write at the end of a repair does not cost the new pages`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 40); val e = r.engine(); host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }; val n = r.fetched.size
        for (i in 0 until 30) s.world.file(e.pages(c.key)[i].path!!)!!.data = ByteArray(9); var once = true; s.disk.before = { op, p -> if (once && op == "write" && p.endsWith("manifest.json.new")) { once = false; throw IOException("EIO") } }
        e.verify(listOf(c.key)); r.until { !once }; delay(DAY); assertNull(r.wrong(e, c)); assertTrue(r.fetched.size - n <= 31, "${r.fetched.size - n} pages fetched for 30 damaged ones")
    }
    @Test fun `a page that is broken in the new version does not replace the good one`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 10); val e = r.engine(); host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }
        val good = r.source.chapters["1"]!![5].bytes; r.source.chapters["1"]!!.add(FakePage("credits", Pictures.png(77))) // the source adds a page at the end, and spoils another
        r.line = { if (it.page == 5) Reply.Body(good.copyOf(500)) else null }
        s.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(9); e.verify(listOf(c.key)); r.until { e.chapters.value[c.key]!!.toFix == 0 && e.pages(c.key).size == 11 }
        assertTrue(s.world.disk.read(e.pages(c.key)[5].path!!).contentEquals(good), "page 5 was good before the repair of page 2, and is now ${e.pages(c.key)[5]}")
    }
    @Test fun `one failed write of the database does not cost a file that came in one go`() {
        val bad = ArrayList<String>()
        for (fail in 1..9) rig(rules = Rules(piece = 1000)) { s ->
            val r = s.r; val shelf = r.shelf("shelf"); shelf.ranges = false; val c = shelf.chapter("1", 20, size = 3000); val e = r.engine(); host(e); var n = 0
            e.add(listOf(c)); s.ledger.before = { if (++n == fail) throw IOException("database is locked") }
            r.until { r.wrong(e, c) == null }; if (r.fetched.size > 1) bad += "write $fail of the database failed: the whole file was fetched ${r.fetched.size} times"
        }
        assertEquals(emptyList<String>(), bad)
    }
    @Test fun `a disk that cannot be read for ten seconds after a restart does not cost the library`() = rig { s ->
        val r = s.r; val all = (1..30).map { r.source.chapter("$it", 10) }; var e = r.engine(); val h = host(e); e.add(all); r.until { all.all { r.wrong(e, it) == null } }; val n = r.fetched.size
        s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.KILL); r.boot++; val from = r.now; s.disk.before = { op, p -> if (op == "read" && p.endsWith(".png") && r.now < from + 10 * SECOND) throw IOException("Too many open files") }
        e = r.engine(); host(e); delay(DAY); for (c in all) assertNull(r.wrong(e, c)); assertTrue(r.fetched.size == n, "${r.fetched.size - n} of $n pages fetched again, and every file was good")
    }
    @Test fun `a disk that fails for a minute when a file is unpacked does not cost the file`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 20, size = 3000); val e = r.engine(); host(e); var from = -1L
        s.disk.before = { op, p -> if (from < 0 && op == "write" && p.endsWith("/manifest.json")) from = r.now; if (from >= 0 && r.now < from + 61 * SECOND) throw IOException("EIO") }
        e.add(listOf(c)); r.until { r.wrong(e, c) == null }; val n = (shelf.zip("1").size + 999) / 1000; assertTrue(r.fetched.size <= n + 1, "${r.fetched.size} pieces fetched for a file of $n")
    }
    @Test fun `verify says so if the database cannot be written`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }; s.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(9)
        s.ledger.before = { throw IOException("database or disk is full") }; val x = runCatching { e.verify(listOf(c.key)) }.exceptionOrNull()
        assertTrue(x is IOException, "verify threw $x, and the chapter with a damaged page is ${e.chapters.value[c.key]!!.run { "$state, toFix $toFix" }}")
    }
    @Test fun `a damaged page is noticed after a restart although the database fails once`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 8); var e = r.engine(); val h = host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }; s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.KILL); r.boot++
        s.world.file("library/${c.key.id}/0003.png")!!.let { it.data = ByteArray(it.data.size) }; e = r.engine(); e.start(); var once = true; s.ledger.before = { if (once) { once = false; throw IOException("database is locked") } }
        host(e); delay(30 * DAY); assertNull(r.wrong(e, c), "after 30 days, ${e.chapters.value[c.key]!!.run { "$state, toFix $toFix" }}")
    }
    @Test fun `a chapter stays readable when a flush or the database fails at its end and then the line goes`() {
        val bad = ArrayList<String>()
        for (what in listOf("flush", "database")) rig { s ->
            val r = s.r; val c = r.source.chapter("1", 20); r.bytesPerSecond = 1000; val e = r.engine(); host(e); e.open(c); var once = true
            fun fail() { once = false; r.net.value = Net(false); throw IOException("EIO") }
            s.disk.before = { op, p -> if (what == "flush" && once && op == "syncDir" && p == "library") fail() }; s.ledger.before = { if (what == "database" && once && it.values.any { v -> v != null && "READY" in v }) fail() }
            r.until { s.readable(e, c) >= 17 }; r.until { !once }; delay(3 * HOUR) // the reader had most of the pages, and the last ones have come as well
            if (s.readable(e, c) < 20) bad += "$what: three hours later ${s.readable(e, c)} of 20 pages can be read, ${e.chapters.value[c.key]!!.run { "$state, $done of $total, $why" }}, page 1 is offered at ${e.pages(c.key)[0].path}, library/${c.key.id} has ${s.world.disk.list("library/${c.key.id}").size} files"
        }
        assertEquals(emptyList<String>(), bad)
    }
    @Test fun `the daily limit holds although the worker is stopped and the app killed`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); shelf.ranges = false; val c = shelf.chapter("1", 30, size = 3000) // one file of 96 KB, in one go
        r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(nextUpOnMobile = true, mobileBytesPerDay = 200_000); r.bytesPerSecond = 200; var e = r.engine(); e.nextUp(listOf(c)); var used = 0L
        repeat(12) { // the worker gets nine minutes, or here four, and later Android removes the app from memory
            val n = r.fetched.size; val h = host(e); delay(4 * MINUTE); if (r.fetched.size > n) used += 4 * 60 * 200; h.cancelAndJoin(); s.world.dead = true; s.world.crash(Loss.KILL); e = r.engine(); delay(HOUR)
        }
        assertTrue(used <= 250_000, "$used bytes of mobile data in ${r.now / HOUR} hours, with a limit of 200000 a day; counted: ${r.ledger.all()["n/mobile"]}")
    }
}
