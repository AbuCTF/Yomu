package yomu.engine

import java.io.IOException
import kotlin.math.ln
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

/** What goes wrong with chapters that come as one file. */
class ArchiveTroubleTest {
    private fun rig(body: suspend TestScope.(Rig, FakeShelf, Hooked) -> Unit) = runTest(timeout = 5.minutes) { val w = World(); val d = Hooked(w.disk); val r = Rig(this, w, Rules(piece = 1000), disk = d); body(r, r.shelf("shelf"), d) }
    private fun TestScope.host(e: Engine) = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }
    private suspend fun Rig.until(limit: Long = 7 * DAY, done: () -> Boolean) { val end = now + limit; while (!done()) { check(now < end) { "still not: ${last?.chapters?.value?.values}, ${last?.rest?.value}" }; delay(200) } }

    @Test fun `a disk that is full is not blamed on the line, and does not cost data`() {
        for (ranges in listOf(true, false)) rig { r, s, d ->
            s.ranges = ranges; val c = s.chapter("1", 6, size = 3000); val e = r.engine(); host(e); d.before = { op, _ -> if (op == "writeAt") throw IOException("no space left on device") }
            e.add(listOf(c)); delay(HOUR); assertEquals(Why.DISK_ERROR, e.chapters.value[c.key]!!.why, "$ranges"); assertTrue(r.fetched.size <= 4, "$ranges ${r.fetched.size}"); d.before = { _, _ -> }; r.until(DAY) { r.wrong(e, c) == null }
        }
    }

    @Test fun `files count towards the daily limit`() {
        for (ranges in listOf(true, false)) rig { r, s, _ ->
            s.ranges = ranges; val all = (1..6).map { s.chapter("$it", 5, size = 10_000) }; val e = r.engine(); host(e); r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, 120_000)
            e.nextUp(all); delay(2 * HOUR); assertTrue(all.count { e.chapters.value[it.key]!!.state == State.READY } in 2..3, "$ranges"); assertEquals(Why.DAILY_LIMIT, e.chapters.value[all[5].key]!!.why)
        }
    }

    @Test fun `a server that sends pieces of another version is found out at once`() {
        for (marked in listOf(true, false)) rig { r, s, _ -> // without a mark there is only the size
            val c = s.chapter("1", 6, size = 3000); val e = r.engine(); host(e); var changed = false
            r.line = { g -> val zip = s.zip("1"); val at = g.page * 1000; delay(200); if (at < zip.size) Reply.Piece(zip.copyOfRange(at, minOf(zip.size, at + 1000)), zip.size.toLong(), if (!marked) null else if (changed) "v2" else "v1") else Reply.Changed }
            e.add(listOf(c)); r.until { r.fetched.size > 6 }; s.chapters["1"] = MutableList(6) { FakePage("v2-$it", Pictures.png(900 + it, if (marked) 3000 else 3100)) }; changed = true
            r.until(HOUR / 2) { e.chapters.value[c.key]!!.state == State.READY }; assertNull(r.wrong(e, c))
        }
    }

    @Test fun `a sign-in page is not the first piece of a file`() = rig { r, s, _ ->
        val c = s.chapter("1", 6, size = 3000); val e = r.engine(); host(e); r.line = { if (r.now < MINUTE) Reply.Piece("<html>".toByteArray() + ByteArray(994), 1000, null) else null }; e.add(listOf(c)); r.until(MINUTE) { r.fetched.size >= 3 }
        assertEquals(0, r.world.disk.size("staging/${c.key.id}/chapter.zip")); r.until(DAY) { r.wrong(e, c) == null }
    }

    @Test fun `cuts with good pieces in between never make a file step aside`() = rig { r, s, _ ->
        val c = s.chapter("1", 10, size = 10_000); val e = r.engine(); host(e); var n = 0; r.line = { if (++n % 3 == 0) { delay(1000); Reply.Line("cut", 500) } else null }
        e.add(listOf(c)); r.until(HOUR) { assertTrue(e.chapters.value[c.key]!!.why != Why.LINE_TOO_BAD); e.chapters.value[c.key]!!.state == State.READY }; assertNull(r.wrong(e, c))
    }

    @Test fun `a file with more damaged than good pages is no chapter`() = rig { r, s, _ ->
        val open = { path: String -> object : Archive { val a = TestArchive(r.disk.read(path)!!); override val pages get() = a.pages; override fun read(index: Int) = a.read(index)?.takeIf { if (a.pages.size == 2) false else index > 3 }; override fun close() {} } }
        val c = s.chapter("1", 6, size = 300); val d = s.chapter("2", 2, size = 300)
        val e = Engine(r.disk, r.ledger, r.fetcher, { r.sources[it] }, r.net, r.settings, r.clock, 1, StandardTestDispatcher(testScheduler), openArchive = open, rules = r.rules); host(e); e.add(listOf(c, d)); delay(5 * DAY); assertEquals(listOf(State.WANTED, State.WANTED), listOf(c, d).map { e.chapters.value[it.key]!!.state })
    }

    @Test fun `every file that is opened is closed, and a page this phone cannot show is marked`() = rig { r, s, _ ->
        var opened = 0; var closed = 0; val open = { path: String -> opened++; object : Archive { val a = TestArchive(r.disk.read(path)!!); override val pages get() = a.pages; override fun read(index: Int) = a.read(index); override fun close() { closed++ } } }
        val all = (1..5).map { s.chapter("$it", 6, size = 300) }; val e = Engine(r.disk, r.ledger, r.fetcher, { r.sources[it] }, r.net, r.settings, r.clock, 1, StandardTestDispatcher(testScheduler), openArchive = open, rules = r.rules, canShow = { !it.contentEquals(s.chapters["1"]!![2].bytes) })
        e.add(all); e.work(MINUTE); assertTrue(all.all { e.chapters.value[it.key]!!.state == State.READY }); assertEquals(opened, closed); assertEquals(Flaw.CANNOT_SHOW, e.pages(all[0].key)[2].flaw)
    }

    @Test fun `other calls get their turn while a file is unpacked`() = rig { r, s, _ ->
        var read = 0; lateinit var e: Engine; val open = { path: String -> object : Archive { val a = TestArchive(r.disk.read(path)!!); override val pages get() = a.pages; override fun read(index: Int): ByteArray? { if (read++ == 0) launch { e.pause(true); assertTrue(read < 5, "$read") }; return a.read(index) }; override fun close() {} } }
        val c = s.chapter("1", 40, size = 100); e = Engine(r.disk, r.ledger, r.fetcher, { r.sources[it] }, r.net, r.settings, r.clock, 1, StandardTestDispatcher(testScheduler), openArchive = open, rules = r.rules); host(e); e.add(listOf(c)); delay(MINUTE); assertEquals(40, read); assertTrue(e.paused.value)
    }

    @Test fun `a file that is lost for a while is no chapter with holes`() = rig { r, s, _ ->
        for (page in listOf(0, 4)) { val c = s.chapter("$page", 6, size = 3000); val e = r.last ?: r.engine().also { host(it) }; var lost = true; r.line = { if (lost && it.chapter == "$page" && it.page >= page) Reply.No(404) else null }; e.add(listOf(c)); delay(3 * DAY); val x = e.chapters.value[c.key]!!; assertEquals(State.WANTED, x.state); assertEquals(Why.PAGES_GONE, x.why); lost = false; r.until(2 * DAY) { r.wrong(e, c) == null } }
    }

    @Test fun `after one failure of the disk a cut is a cut again`() = rig { r, s, d ->
        s.ranges = false; val c = s.chapter("1", 6, size = 3000); val next = r.source.chapter("2", 5); val e = r.engine(); host(e); var once = true; d.before = { op, _ -> if (op == "writeAt" && once) { once = false; throw IOException("EIO") } }; e.add(listOf(c)); r.until { r.wrong(e, c) == null }
        var n = 0; r.line = { if (++n % 2 == 0) { delay(1000); Reply.Line("cut", 100) } else null }; e.add(listOf(next)); r.until(MINUTE) { assertTrue(e.chapters.value[next.key]!!.why != Why.DISK_ERROR); r.wrong(e, next) == null }
    }

    @Test fun `a credits page in every file does not bring the files a second time`() = rig { r, s, _ ->
        val all = (1..5).map { s.chapter("$it", 3, size = 300) }; for (l in all) s.chapters.getValue(l.chapter)[2].bytes = Pictures.png(5050, 300); val e = r.engine(); host(e); e.add(all); r.until(HOUR) { all.all { r.wrong(e, it) == null } }; val n = r.fetched.size; delay(DAY); assertEquals(n, r.fetched.size); assertEquals(all.sumOf { (s.zip(it.chapter).size + 999) / 1000 }, n)
    }

    private val odd = Pictures.jpeg(Pictures.drawing(60, 80)).let { it.copyOf(it.size - 2) } // no end mark, but every viewer shows it

    @Test fun `pages that are odd but as the source has them are kept, and the file is fetched once`() = rig { r, s, _ ->
        val c = s.chapter("1", 200, size = 3000); for (i in listOf(3, 50, 100, 150)) s.chapters["1"]!![i].bytes = odd; val e = r.engine(); host(e); e.add(listOf(c)); delay(HOUR)
        assertNull(r.wrong(e, c)); assertEquals(4, e.chapters.value[c.key]!!.flawed); assertEquals(Flaw.DAMAGED, e.pages(c.key)[3].flaw); assertEquals((s.zip("1").size + 999) / 1000, r.fetched.size)
    }

    /** A disk with so much room, of which the files take their part. */
    private class Room(private val w: World, private val total: Long) : Disk by w.disk {
        private fun used(x: World.D): Long = x.kids.values.sumOf { if (it is World.D) used(it) else (it as World.F).data.size.toLong() }
        override fun free() = total - used(w.root)
    }
    private fun room(total: Long, body: suspend TestScope.(Rig, FakeShelf) -> Unit) { val w = World(); runTest(timeout = 1.minutes) { val r = Rig(this, w, Rules(piece = 1000, spareDisk = 20_000), disk = Room(w, total)); body(r, r.shelf("shelf")) } }

    @Test fun `enough room at the start is enough room in the middle`() = room(20_000 + 2 * 60_000L + 6000) { r, s -> val c = s.chapter("1", 10, size = 5700); val e = r.engine(); host(e); e.add(listOf(c)); delay(DAY); assertNull(r.wrong(e, c)) }

    @Test fun `a file that does not fit does not hold up the others`() { for (ranges in listOf(true, false)) room(100_000) { r, s ->
        s.ranges = ranges; val c = s.chapter("1", 10, size = 5700); val small = r.source.chapter("2", 3); val e = r.engine(); host(e); e.add(listOf(c, small)); delay(DAY); assertNull(r.wrong(e, small)); assertEquals(Why.DISK_FULL, e.chapters.value[c.key]!!.why); assertTrue(r.fetched.size <= 5, "${r.fetched.size}")
    } }

    @Test fun `the daily limit holds for a file that comes in one go`() = rig { r, s, _ ->
        s.ranges = false; val big = s.chapter("1", 50, size = 10_000); val small = s.chapter("2", 3, size = 3000); r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(nextUpOnMobile = true, mobileBytesPerDay = 20_000)
        val e = r.engine(); host(e); e.nextUp(listOf(big, small)); delay(HOUR); assertEquals(Why.NEEDS_WIFI, e.chapters.value[big.key]!!.why); assertNull(r.wrong(e, small)); assertTrue((r.ledger.all()["n/mobile"]?.substringAfter(":")?.toLong() ?: 0) <= 20_000)
        r.net.value = Net(true); r.until(HOUR) { r.wrong(e, big) == null }
    }

    /** The app's openArchive, with something odd about it. */
    private fun TestScope.engine(r: Rig, open: (String) -> Archive) = Engine(r.disk, r.ledger, r.fetcher, { r.sources[it] }, r.net, r.settings, r.clock, 1, StandardTestDispatcher(testScheduler), openArchive = open, rules = r.rules, random = Random(3)).also { r.last = it }

    @Test fun `a page too big for memory is marked, and the rest goes on`() = rig { r, s, _ ->
        val c = s.chapter("1", 6, size = 3000); val next = r.source.chapter("2", 3); val e = engine(r) { p -> val a = TestArchive(r.disk.read(p)!!); object : Archive by a { override fun read(index: Int) = if (index == 2) throw OutOfMemoryError("too big") else a.read(index) } }
        host(e); e.add(listOf(c, next)); delay(MINUTE); assertNull(r.wrong(e, next)); assertEquals(State.READY, e.chapters.value[c.key]!!.state); assertEquals(Flaw.CANNOT_SHOW, e.pages(c.key)[2].flaw); assertEquals(5, e.pages(c.key).count { it.path != null })
    }

    @Test fun `a file on a bad spot of the disk is fetched again`() {
        for (unpacking in listOf(false, true)) rig { r, s, d ->
            val c = s.chapter("1", 6, size = 3000); var first: World.F? = null; val open: (String) -> Archive = { p -> val f = r.world.file(p); if (first == null) first = f; val a = TestArchive(r.disk.read(p)!!); object : Archive by a { override fun read(index: Int) = if (unpacking && index == 2 && f === first) throw IOException("EIO") else a.read(index) } }
            var e = engine(r, open); val h = host(e); r.bytesPerSecond = 2000; e.add(listOf(c))
            if (!unpacking) { r.until { r.fetched.size > 8 }; h.cancel(); delay(1000); val bad = r.world.file("staging/${c.key.id}/chapter.zip")!!; d.before = { op, p -> if (op == "readAt" && r.world.file(p) === bad) throw IOException("EIO") }; e = engine(r, open); host(e) }
            r.until(DAY) { r.wrong(e, c) == null }
        }
    }

    @Test fun `a repair does not lose a page the saved chapter has`() = rig { r, s, _ ->
        val c = s.chapter("1", 6, size = 3000); val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.state == State.READY }
        val good = s.zip("1"); r.world.file(e.pages(c.key)[1].path!!)!!.data = ByteArray(3) // and in the meantime another page has gone bad at the source
        r.line = { g -> if (g.page == 16) Reply.Piece(good.copyOfRange(16_000, 17_000).also { it[500] = (it[500] + 1).toByte() }, good.size.toLong(), "v1") else null }
        e.verify(listOf(c.key)); r.until { e.chapters.value[c.key]!!.toFix == 0 }; delay(DAY); assertNull(r.wrong(e, c))
    }

    @Test fun `a file of no use costs one piece from the third time on`() = rig { r, s, _ ->
        val c = s.chapter("1", 6, size = 3000); val e = r.engine(); host(e); var good = false; r.line = { if (!good && it.page * 1000 < 18_000) Reply.Piece(ByteArray(1000) { 7 }, 18_000, "same") else null }
        e.add(listOf(c)); delay(30 * DAY); assertTrue(r.fetched.size in 36..46, "${r.fetched.size} pieces of 18 in a month"); assertEquals(Why.FILE_DAMAGED, e.chapters.value[c.key]!!.why)
        good = true; e.retry(listOf(c.key)); r.until(HOUR) { r.wrong(e, c) == null }
    }

    @Test fun `one odd answer does not throw away what is here`() = rig { r, s, _ ->
        val c = s.chapter("1", 100, size = 3000); val e = r.engine(); host(e); r.bytesPerSecond = 20_000; val n = (s.zip("1").size + 999) / 1000; var odd = 0; r.line = { if (r.fetched.size == n - 10 && odd == 0) { odd++; Reply.Changed } else null }
        e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.state == State.READY }; assertEquals(n + 1, r.fetched.size); assertNull(r.wrong(e, c))
    }

    @Test fun `a source that turns from files to pages does not lose a chapter`() = rig { r, s, _ ->
        val c = s.chapter("1", 5, 3000); r.bytesPerSecond = 1000; var e = r.engine(); val h = host(e); e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.done >= 3 }; h.cancelAndJoin(); s.asPages = true // a setting at the server has changed overnight
        e = r.engine(); host(e); r.until(HOUR) { r.wrong(e, c) == null }
    }

    @Test fun `a server that makes the file anew without saying so is asked for all of it`() = rig { r, s, _ ->
        s.anew = true; s.mark = { null }; val c = s.chapter("1", 12, size = 3000); val e = r.engine(); host(e); e.add(listOf(c)); r.until(3 * HOUR) { e.chapters.value[c.key]!!.state == State.READY }; assertEquals(0, e.chapters.value[c.key]!!.gaps); assertTrue(r.fetched.size < 50, "${r.fetched.size}")
    }

    @Test fun `a cut costs nothing of a piece, so a very bad line gets there too`() {
        for ((speed, every) in listOf(16_000L to 60, 8_000L to 30, 5_000L to 60)) runTest(timeout = 1.minutes) {
            val r = Rig(this); val s = r.shelf("shelf"); val rnd = Random(7); r.bytesPerSecond = speed; val c = s.chapter("1", 100, size = 200_000); var used = 0L
            r.line = { val cut = -ln(rnd.nextDouble()) * every; if (cut < 60) { delay((cut * 1000).toLong()); val n = (cut * speed).toLong(); used += n; Reply.Line("cut", n) } else null }
            val e = r.engine(); host(e); e.add(listOf(c)); val best = s.zip("1").size / speed * SECOND; r.until(best * 3) { r.wrong(e, c) == null }; assertTrue(used < 25_000_000, "$used bytes")
        }
    }

    @Test fun `a beginning is not finished with the end of another version`() = rig { r, s, _ ->
        for (marked in listOf(true, false)) { val c = s.chapter("$marked", 3, size = 3000); var v = 1; s.mark = { if (marked) "v$v" else null }; val e = r.engine(); val h = host(e); var cut = false
            r.line = { if (it.chapter == "$marked" && it.page == 0 && !cut) { cut = true; Reply.Line("cut", 500) } else { if (cut && v == 1) { v = 2; s.chapters["$marked"] = MutableList(3) { i -> FakePage("x", Pictures.png(700 + i, 3100)) } }; null } }
            e.add(listOf(c)); r.until(DAY) { r.wrong(e, c) == null }; h.cancelAndJoin() }
    }

    @Test fun `a file in one go that is always cut costs less and less, and shows how far it is`() = runTest(timeout = 1.minutes) {
        val r = Rig(this, rules = Rules(piece = 1000, cutWeighs = 16_000)); val s = r.shelf("shelf"); s.ranges = false; val c = s.chapter("1", 300, size = 860); val next = r.source.chapter("2", 3); r.bytesPerSecond = 100; var used = 0L; val zip = s.zip("1").size
        r.line = { g -> if (g.source == "s") null else { for (i in 1..10) { delay(MINUTE); g.arrived(i * 6000L) }; used += 60_000; Reply.Line("cut", 60_000) } } // a fifth of the file each time
        val e = r.engine(); host(e); e.add(listOf(c, next)); delay(5 * MINUTE + 10 * SECOND); val x = e.chapters.value[c.key]!!; assertTrue(x.inMegabytes && x.done in 24..30 && x.total == 0, "$x")
        delay(7 * DAY); assertNull(r.wrong(e, next)); assertTrue(used < zip * 6L, "$used bytes for a file of $zip"); r.line = { null }; e.retry(listOf(c.key)); r.until(DAY) { r.wrong(e, c) == null }
    }

    @Test fun `unpacking a thick volume does not write its whole list for every page`() = rig { r, s, _ ->
        val c = s.chapter("1", 400, size = 100); var written = 0L; val e = Engine(r.disk, object : Ledger by r.ledger { override fun write(changes: Map<String, String?>) { written += changes.values.sumOf { it?.length ?: 0 }; r.ledger.write(changes) } }, r.fetcher, { r.sources[it] }, r.net, r.settings, r.clock, 1, StandardTestDispatcher(testScheduler), openArchive = { TestArchive(r.disk.read(it)!!) }, rules = r.rules)
        r.last = e; host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }; assertTrue(written < 3_000_000, "$written")
    }

    @Test fun `a picture in place of the file is an odd answer, not a damaged file`() { for (ranges in listOf(true, false)) rig { r, s, _ ->
        s.ranges = ranges; val c = s.chapter("1", 6, size = 3000); val e = r.engine(); host(e); r.line = { Reply.Body(Pictures.png(1, 500)) }
        e.add(listOf(c)); delay(DAY); assertEquals(Why.PAGE_REFUSED, e.chapters.value[c.key]!!.why); r.line = { null }; r.until(65 * MINUTE) { r.wrong(e, c) == null }
    } }

    @Test fun `files are not kept waiting for hours after the server is back`() = rig { r, s, _ ->
        val all = (1..30).map { s.chapter("$it", 3, size = 3000) }; val e = r.engine(); host(e); r.line = { Reply.No(500) }; e.add(all); delay(10 * HOUR)
        assertTrue(r.fetched.size < 400, "${r.fetched.size} requests to a server that is down"); r.line = { null }; r.until(65 * MINUTE) { all.all { r.wrong(e, it) == null } }
    }

    @Test fun `an answer that comes after its chapter was saved does not spoil the next repair`() = rig { r, s, d ->
        val c = s.chapter("1", 6, size = 3000); r.bytesPerSecond = 10_000; val e = r.engine(); host(e); var once = true
        d.before = { op, _ -> if (once && op == "writeAt") { once = false; s.ranges = false; throw IOException("EIO") } } // the size is known, the first piece is not here, and from now on the server sends everything at once
        r.line = { if (it.page == 1) { delay(20 * SECOND); Reply.Changed } else null }
        e.add(listOf(c)); r.until { r.wrong(e, c) == null }; delay(MINUTE); r.line = { null }; assertTrue(r.fetched.any { it.page == 1 })
        r.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(3); e.verify(listOf(c.key)); r.until(HOUR) { e.chapters.value[c.key]!!.toFix == 0 }; assertNull(r.wrong(e, c))
    }

    @Test fun `a saved chapter with leftovers of its file in the database can be repaired`() = rig { r, s, _ -> // v0.1.16 could leave some
        val c = s.chapter("1", 6, size = 3000); var e = r.engine(); val h = host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }; h.cancelAndJoin()
        val row = r.ledger.all().getValue("c/${c.key.id}")!!; r.ledger.write(mapOf("c/${c.key.id}" to row.replace("\"state\"", "\"list\":[{}],\"packed\":{\"changes\":1},\"state\"")))
        r.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(3); e = r.engine(); host(e); e.verify(listOf(c.key)); r.until(HOUR) { e.chapters.value[c.key]!!.toFix == 0 }; assertNull(r.wrong(e, c))
    }

    @Test fun `a file without a single page is no chapter`() = runTest {
        val r = Rig(this, rules = Rules(piece = 1000)); val s = r.shelf("shelf"); val c = s.chapter("1", 3, 3000)
        val empty = object : Archive { override val pages = emptyList<String>(); override fun read(index: Int): ByteArray? = null; override fun close() {} }
        val e = Engine(r.disk, r.ledger, r.fetcher, { r.sources[it] }, r.net, r.settings, r.clock, 1, StandardTestDispatcher(testScheduler), openArchive = { empty }, rules = r.rules)
        e.add(listOf(c)); e.work(MINUTE); val x = e.chapters.value[c.key]!!; assertEquals(State.WANTED, x.state, "$x pages ${e.pages(c.key)}")
    }

    @Test fun `a file that is all here is opened although the daily limit is reached`() = runTest {
        val r = Rig(this, rules = Rules(piece = 1000)); val s = r.shelf("shelf"); val c = s.chapter("1", 5, 2000); r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, s.zip("1").size - 1L)
        val e = r.engine(); host(e); e.nextUp(listOf(c)); delay(HOUR); assertNull(r.wrong(e, c), "${e.chapters.value[c.key]}")
    }

    @Test fun `a power cut in the middle of a file costs no more than the last pieces`() {
        val again = ArrayList<Int>()
        for (seed in 0..15) runTest(timeout = 5.minutes) {
            val w = World(Random(seed)); val r = Rig(this, w, Rules(piece = 1000)); val c = r.shelf("shelf").chapter("1", 10, 5000); r.bytesPerSecond = 1000; var e = r.engine(); val h = host(e)
            e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.done >= 40 }; w.dead = true; h.cancelAndJoin(); w.crash(Loss.POWER); r.boot++; e = r.engine(); host(e); r.until { r.wrong(e, c) == null }; again += r.fetched.size - ((r.sources["shelf"] as FakeShelf).zip("1").size + 999) / 1000
        }
        assertTrue(again.max() <= 3, "pieces fetched twice, for 16 power cuts after 40 of 52 pieces: $again")
    }

    @Test fun `a repair that is cut off anywhere keeps the old pages`() {
        val bad = ArrayList<String>(); var runs = 0
        for (loss in Loss.entries) for (ranges in listOf(true, false)) { var k = 1; while (true) { var died = false; runTest {
            val w = World(Random(k), loss != Loss.POWER_LYING_DISK); val r = Rig(this, w, Rules(piece = 1000)); val s = r.shelf("shelf"); s.ranges = ranges; val c = s.chapter("1", 4, size = 1500)
            var e = r.engine(); e.add(listOf(c)); e.work(2 * MINUTE); check(r.wrong(e, c) == null)
            val hurt = k % 4; w.file(e.pages(c.key)[hurt].path!!)!!.let { it.data = ByteArray(3); it.safe = it.data }; w.steps = 0; w.killAt = k
            val run = launch { try { e.verify(listOf(c.key)); e.work(2 * MINUTE) } catch (x: Exception) { if (!w.dead) throw x } }; while (run.isActive && !w.dead) delay(50)
            if (w.dead) { died = true; run.cancel(); run.join(); w.crash(loss); if (loss != Loss.KILL) r.boot++ }; w.killAt = -1
            e = r.engine(); e.start(); val shown = e.pages(c.key).count { it.path != null && w.disk.size(it.path!!) > 3 }
            if (loss != Loss.POWER_LYING_DISK && shown < 3) bad += "$loss ranges $ranges step $k: only $shown pages to read after the restart"
            e.verify(listOf(c.key)); e.work(2 * MINUTE); if (loss == Loss.POWER_LYING_DISK) { e.add(listOf(c)); e.retry(listOf(c.key)); e.work(2 * MINUTE) }
            r.wrong(e, c)?.let { bad += "$loss ranges $ranges step $k: $it" }; if (w.disk.list("staging").isNotEmpty()) bad += "$loss ranges $ranges step $k: staging ${w.disk.list("staging")}"
            if (w.disk.list("library/${c.key.id}").size != 5) bad += "$loss ranges $ranges step $k: ${w.disk.list("library/${c.key.id}")}"
            if (r.errors.isNotEmpty()) bad += "$loss $ranges $k: ${r.errors}"
        }; runs++; if (!died) break; k++ } }
        assertEquals(emptyList(), bad.take(12)); assertTrue(runs > 200)
    }

    /** One to four operations on the disk in a row fail, at every place. */

    @Test fun `the disk may fail anywhere, once or four times in a row`() {
        val bad = ArrayList<String>(); var runs = 0
        for (many in listOf(1, 4)) for (ranges in listOf(true, false)) for (repair in listOf(false, true)) { var k = 1; while (true) { var hit = false; runTest {
            val w = World(Random(k)); var n = 0; var on = !repair; val h = Hooked(w.disk) { op, p -> if (on) { n++; if (n in k until k + many) { hit = true; throw IOException("$op $p") } } }
            val r = Rig(this, w, Rules(piece = 1000), disk = h); val s = r.shelf("shelf"); s.ranges = ranges; val c = s.chapter("1", 4, size = 1500); val e = r.engine()
            if (repair) { e.add(listOf(c)); e.work(2 * MINUTE); check(r.wrong(e, c) == null); w.file(e.pages(c.key)[1].path!!)!!.data = ByteArray(3); on = true }
            try { if (repair) e.verify(listOf(c.key)) else e.add(listOf(c)) } catch (_: IOException) { on = false; if (repair) e.verify(listOf(c.key)) else e.add(listOf(c)); on = true }
            val before = r.fetched.size; e.work(3 * HOUR); on = false
            r.wrong(e, c)?.let { if (!(repair && e.chapters.value[c.key]!!.toFix == 0 && it.startsWith("page 1 "))) bad += "many $many ranges $ranges repair $repair at $k: $it" else { e.verify(listOf(c.key)); e.work(HOUR); r.wrong(e, c)?.let { x -> bad += "again $k $x" } } }
            if (w.disk.list("staging").isNotEmpty()) bad += "many $many ranges $ranges repair $repair at $k: staging left ${w.disk.list("staging")}"
        }; runs++; if (!hit) break; k++ } }
        assertEquals(emptyList(), bad.take(12)); assertTrue(runs > 200)
    }
}
