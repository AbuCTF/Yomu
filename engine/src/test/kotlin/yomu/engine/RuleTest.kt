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
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import yomu.source.Limits

/** More small rules, found by breaking the code on purpose in 124 places and looking which breaks no other test noticed. */
class RuleTest {
    class Setup(val r: Rig, val disk: Hooked, val ledger: HookedLedger, val world: World)
    private fun rig(world: World = World(), rules: Rules = Rules(), body: suspend TestScope.(Setup) -> Unit) = runTest(timeout = 5.minutes) { val d = Hooked(world.disk); val l = HookedLedger(world.ledger); body(Setup(Rig(this, world, rules, disk = d, ledger = l), d, l, world)) }
    private fun TestScope.host(e: Engine): Job = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }
    private suspend fun Rig.until(limit: Long = 7 * DAY, done: () -> Boolean) { val end = now + limit; while (!done()) { check(now < end) { "still not: ${last?.chapters?.value?.values}, ${last?.rest?.value}" }; delay(200) } }
    private val MB = 1L shl 20

    /** An engine whose requests for pieces of files go through [piece]. A null count asks for all of it. */
    private fun TestScope.engine(r: Rig, piece: suspend (at: Long, count: Int?, most: Long, arrived: (Long) -> Unit, write: (Long, ByteArray, Int) -> Unit) -> Reply?): Engine {
        val f = object : Fetcher by r.fetcher { override suspend fun piece(file: yomu.source.ArchiveRef, at: Long, count: Int?, tag: String?, arrived: (Long) -> Unit, most: Long, write: (Long, ByteArray, Int) -> Unit) = piece(at, count, most, arrived, write) ?: r.fetcher.piece(file, at, count, tag, arrived, most, write) }
        return Engine(r.disk, r.ledger, f, { r.sources[it] }, r.net, r.settings, r.clock, r.boot, StandardTestDispatcher(testScheduler), openArchive = { TestArchive(r.disk.read(it)!!) }, rules = r.rules, random = Random(3)).also { r.last = it }
    }

    @Test fun `Verify looks at the other chapters although the first one cannot be read`() = rig { s ->
        val r = s.r; val all = (1..3).map { r.source.chapter("$it", 5) }; val e = r.engine(); host(e); e.add(all); r.until { all.all { r.wrong(e, it) == null } }
        s.world.file(e.pages(all[2].key)[1].path!!)!!.data = ByteArray(9); s.disk.before = { op, p -> if (op == "read" && p == "library/${all[0].key.id}/manifest.json") throw IOException("EIO") }
        val x = runCatching { e.verify(all.map { it.key }) }.exceptionOrNull(); s.disk.before = { _, _ -> }; assertTrue(x is IOException, "verify threw $x"); delay(MINUTE); assertNull(r.wrong(e, all[2]))
    }

    @Test fun `a chapter that was deleted and asked for again is judged anew`() = rig { s ->
        val r = s.r; val bad = r.source.chapter("bad", 8); val good = r.source.chapter("good", 5); val more = (1..5).map { r.source.chapter("$it", 8) }; val e = r.engine(); host(e); var down = false
        r.line = { if (down || it.chapter == "bad") Reply.No(500) else null }; e.add(listOf(bad)); r.until(HOUR) { e.chapters.value[bad.key]!!.why == Why.PAGE_REFUSED }; e.add(listOf(good)); r.until(HOUR) { r.wrong(e, good) == null }
        e.delete(listOf(bad.key)); down = true; r.fetched.clear(); e.add(listOf(bad) + more); r.until(HOUR) { e.chapters.value[more[4].key]!!.why == Why.SERVER_BUSY } // the server is down now
        assertEquals(listOf("bad", "1"), r.fetched.map { it.chapter }.distinct(), "chapters asked for until the server was left alone")
    }

    @Test fun `the daily limit holds for pages although the worker is stopped and the app killed`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 10); r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(nextUpOnMobile = true, mobileBytesPerDay = 200_000); var e = r.engine(); e.nextUp(listOf(c)); var used = 0L
        r.line = { g -> for (i in 1..600) { delay(1000); used += 200; g.arrived(i * 200L) }; null } // ten minutes for a page, and the worker gets four
        repeat(12) { val h = host(e); delay(4 * MINUTE); h.cancelAndJoin(); s.world.dead = true; s.world.crash(Loss.KILL); e = r.engine(); delay(HOUR) }
        assertTrue(used <= 300_000, "$used bytes of mobile data in ${r.now / HOUR} hours, with a limit of 200000 a day; counted: ${r.ledger.all()["n/mobile"]}")
    }

    @Test fun `a chapter that could not be read back after a restart is read an hour later, and not every minute`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 4); var e = r.engine(); val h = host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }; s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.KILL); r.boot++
        s.world.file("library/${c.key.id}/0003.png")!!.let { it.data = ByteArray(it.data.size) }; val from = r.now; var reads = 0; s.disk.before = { op, p -> if (op == "read" && p.endsWith("manifest.json") && r.now < from + 50 * MINUTE) { reads++; throw IOException("EIO") } }
        e = r.engine(); host(e); delay(50 * MINUTE); assertTrue(reads <= 5, "read $reads times in 50 minutes"); r.until(2 * HOUR) { r.wrong(e, c) == null }
    }

    @Test fun `a file whose connection is closed whenever the phone freezes the app does not start again for ever`() { val out = ArrayList<Long>(); rig { s ->
        val r = s.r; val shelf = r.shelf("shelf"); shelf.ranges = false; val c = shelf.chapter("1", 3, size = 3000); var used = 0L
        r.line = { g -> for (i in 1..5) { delay(MINUTE); used += 9 * MB; g.arrived(i * 9 * MB) }; r.asleep += MINUTE; Reply.Line("socket closed", 45 * MB) } // frozen after five minutes, every time
        val e = r.engine(); host(e); e.add(listOf(c)); repeat(3) { val was = used; delay(DAY); out += (used - was) / MB }
    }; assertTrue(out.last() < 1000, "MB a day: $out") }

    @Test fun `another network is a new start, also if it is bad at first`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 5); var bad = true; r.line = { if (bad) { delay(1000); Reply.Line("cut", 500) } else null }; r.net.value = Net(true, metered = true, wifi = false); val e = r.engine(); host(e); e.add(listOf(c), onMobile = true)
        r.until(HOUR) { e.chapters.value[c.key]!!.why == Why.LINE_TOO_BAD }; r.net.value = Net(true); delay(5000); assertNull(e.chapters.value[c.key]!!.why); r.until(HOUR) { e.chapters.value[c.key]!!.why == Why.LINE_TOO_BAD }
        bad = false; val back = r.now; r.until(DAY) { r.wrong(e, c) == null }; assertTrue(r.now - back < 15 * MINUTE, "whole ${(r.now - back) / MINUTE} min after the wi-fi was good")
    }

    @Test fun `a chapter somebody has open goes before the others of its source although it has failed`() = rig { s ->
        val r = s.r; val w = r.add("web", Limits(1.0, 2)); val open = w.chapter("open", 20); val all = (1..300).map { w.chapter("$it", 20) }; val e = r.engine(); host(e); r.line = { if (r.now < 5 * MINUTE) Reply.No(502) else null }
        e.add(all); e.open(open); r.until { r.wrong(e, open) == null }; assertTrue(r.now < 30 * MINUTE, "whole after ${r.now / MINUTE} min, and before it ${all.count { e.chapters.value[it.key]!!.state == State.READY }} others")
    }

    @Test fun `a file that has waited for room and was cut then does not wait for the room it takes itself`() { val w = World(); var total = 20_000 + 60_000L; runTest(timeout = 5.minutes) {
        val r = Rig(this, w, Rules(piece = 1000, spareDisk = 20_000), disk = object : Disk by w.disk { fun used(x: World.D): Long = x.kids.values.sumOf { if (it is World.D) used(it) else (it as World.F).data.size.toLong() }; override fun free() = total - used(w.root) })
        val s = r.shelf("shelf"); s.ranges = false; val c = s.chapter("1", 10, size = 5700); val zip = s.zip("1"); val e = r.engine(); host(e); e.add(listOf(c)); delay(HOUR); assertEquals(Why.DISK_FULL, e.chapters.value[c.key]!!.why)
        var cut = true; r.line = { if (cut) { cut = false; delay(10_000); w.disk.writeAt("staging/${c.key.id}/chapter.zip", 0, zip.copyOf(50_000), 50_000); Reply.Line("cut", 50_000) } else null }
        total = 20_000 + 2L * zip.size + 6000; delay(DAY); assertTrue(!cut); assertNull(r.wrong(e, c), "a day after there was room, ${e.chapters.value[c.key]}")
    } }

    @Test fun `a page that arrives after its chapter has gone missing leaves nothing behind, and its bytes count`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 6); val e = r.engine(); val h = host(e); e.nextUp(listOf(c)); r.until { r.wrong(e, c) == null }; r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, 1_000_000)
        for (i in 1..2) s.world.file(e.pages(c.key)[i].path!!)!!.data = ByteArray(9); r.line = { delay(5000); null }; val n = r.fetched.size; e.verify(listOf(c.key)); r.until { r.fetched.size == n + 2 }
        s.world.dir("library")!!.kids.remove(c.key.id); e.verify(listOf(c.key)); assertEquals(State.MISSING, e.chapters.value[c.key]!!.state); delay(MINUTE) // somebody has removed the folder, and two pages are still on their way
        assertEquals(emptyList(), s.world.disk.list("staging")); assertEquals(State.MISSING, e.chapters.value[c.key]!!.state); assertEquals(n + 2, r.fetched.size)
        h.cancelAndJoin(); assertEquals(r.source.chapters.getValue("1").subList(1, 3).sumOf { it.bytes.size }.toString(), r.ledger.all()["n/mobile"]?.substringAfter(":"))
    }

    @Test fun `two odd answers of the same moment do not throw away what is here`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 100, size = 3000); r.bytesPerSecond = 5000; val n = (shelf.zip("1").size + 999) / 1000; var odd = 0
        r.line = { if (r.fetched.size in n - 10..n - 9) { delay(500); odd++; Reply.Changed } else null }; val e = r.engine(); host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }
        assertEquals(2, odd); assertEquals(n + 2, r.fetched.size, "requests for a file of $n pieces")
    }

    @Test fun `a server that does pieces in its own way is asked for all of it at the third request`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 6, size = 3000); var asked = 0; val e = engine(r) { _, count, _, _, _ -> asked++; if (count != null) Reply.Changed else null } // HttpFetcher says this if the pieces are not the ones it asked for
        host(e); e.add(listOf(c)); r.until(HOUR) { r.wrong(e, c) == null }; assertEquals(3, asked)
    }

    @Test fun `a slow server that has a new version of the file is found out`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 6, size = 3000); var v = 1; shelf.mark = { "v$v" }; r.line = { delay(if (it.page == 1) 9000 else 6000); null }; val e = r.engine(); host(e); e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.done >= 6 } // six seconds for every answer, and always two on their way, three seconds apart
        shelf.chapters["1"] = MutableList(6) { FakePage("v2-$it", Pictures.png(900 + it, 3000)) }; v = 2; r.until(2 * MINUTE) { r.wrong(e, c) == null }
    }

    @Test fun `a shorter file is not spoilt by what is left of a longer one`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); shelf.ranges = false; val c = shelf.chapter("1", 20, size = 3000); val long = shelf.zip("1"); var asked = 0
        val e = engine(r) { _, _, _, arrived, write -> if (++asked == 1) { write(0, long, 50_000); arrived(50_000); delay(5000); shelf.chapters["1"] = MutableList(6) { FakePage("v2-$it", Pictures.png(900 + it, 3000)) }; Reply.Line("cut", 50_000) } else null }
        host(e); e.add(listOf(c)); r.until(HOUR) { r.wrong(e, c) == null }; assertEquals(2, asked, "the first time it was cut")
    }

    @Test fun `a server that sends all of the file in place of its first piece does not spoil the others if it is cut`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 20, size = 3000); val zip = shelf.zip("1"); val n = (zip.size + 999) / 1000; r.bytesPerSecond = 5000; var e = r.engine(); val h = host(e); e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.done >= 30 }
        s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.KILL); val file = s.world.file("staging/${c.key.id}/chapter.zip")!!; file.data = ByteArray(1000) + file.data.copyOfRange(1000, file.data.size); var odd = 0 // the first piece was not safe yet
        e = engine(r) { at, _, _, arrived, write -> if (at == 0L && odd++ == 0) { write(0, zip, 2500); arrived(2500); Reply.Line("cut", 2500) } else null }
        host(e); r.until(10 * MINUTE) { r.wrong(e, c) == null }; assertEquals(2, odd); assertTrue(r.fetched.size <= n + 3, "${r.fetched.size} requests for a file of $n pieces")
    }

    @Test fun `two odd answers with good pieces between them do not throw away what is here`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 100, size = 3000); r.bytesPerSecond = 20_000; val n = (shelf.zip("1").size + 999) / 1000
        r.line = { if (r.fetched.size in listOf(100, 200)) Reply.Changed else null }; val e = r.engine(); host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }; assertEquals(n + 2, r.fetched.size, "requests for a file of $n pieces")
    }

    @Test fun `a picture in place of the file counts towards the daily limit`() { for (ranges in listOf(true, false)) rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); shelf.ranges = ranges; val c = shelf.chapter("1", 6, size = 3000); r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, 5000); var sent = 0
        r.line = { sent += 500; if (ranges) Reply.Piece(Pictures.png(1, 500), 500, null) else Reply.Body(Pictures.png(1, 500)) }; val e = r.engine(); host(e); e.nextUp(listOf(c)); delay(15 * HOUR); assertTrue(sent in 4000..6000, "$sent bytes on a day with a limit of 5000"); assertEquals(Why.DAILY_LIMIT, e.chapters.value[c.key]!!.why)
    } }

    @Test fun `a file with a comment at its end is whole although the server does not say how long it is`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 6, size = 3000); val note = "Scanned by somebody, 2019".toByteArray(); val zip = shelf.zip("1").let { it.copyOf(it.size - 2) + byteArrayOf(note.size.toByte(), 0) + note }
        val e = engine(r) { _, _, _, arrived, write -> delay(1000); write(0, zip, zip.size); arrived(zip.size.toLong()); Reply.Whole(zip.size.toLong(), sha256(zip), sure = false) }
        host(e); e.add(listOf(c)); r.until(MINUTE) { r.wrong(e, c) == null }
    }

    @Test fun `a file without a promised length that was cut counts once towards the daily limit`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 20, size = 3000); val zip = shelf.zip("1"); r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, zip.size + 45_000L); var asked = 0
        val e = engine(r) { _, _, most, arrived, write -> val n = minOf(most, if (++asked == 1) 40_000 else zip.size.toLong()).toInt(); delay(1000); write(0, zip, n); arrived(n.toLong()); Reply.Whole(n.toLong(), sha256(zip.copyOf(n)), sure = false) }
        host(e); e.nextUp(listOf(c)); delay(HOUR); assertNull(r.wrong(e, c), "there was enough left of the limit for it: ${r.ledger.all()["n/mobile"]}")
    }

    @Test fun `a piece that is still on its way when all of the file has come changes nothing`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 40, size = 100); val zip = shelf.zip("1"); r.bytesPerSecond = 10_000; val e = r.engine(); host(e); var once = true
        s.disk.before = { op, _ -> if (once && op == "writeAt") { once = false; shelf.ranges = false; throw IOException("EIO") } } // the size is known, the first piece is not here, and from now on the server sends everything at once
        r.line = { if (it.page == 1) { while (e.chapters.value[c.key]!!.inMegabytes) delay(1); Reply.Piece(zip.copyOfRange(1000, 2000), zip.size.toLong(), "v1") } else null }
        e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.total == 40 }; delay(5 * SECOND); assertTrue(r.fetched.any { it.page == 1 }); assertNull(r.wrong(e, c))
    }

    @Test fun `one failed write of the database does not cost a file in one go that had been refused before`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); shelf.ranges = false; val c = shelf.chapter("1", 20, size = 3000); val n = shelf.zip("1").size.toLong(); val e = r.engine(); host(e); var bad = true; var once = true; r.line = { if (bad) Reply.No(500) else null }
        e.add(listOf(c)); r.until(HOUR) { e.chapters.value[c.key]!!.why == Why.PAGE_REFUSED }; bad = false; r.fetched.clear(); s.ledger.before = { if (once && s.world.disk.size("staging/${c.key.id}/chapter.zip") == n) { once = false; throw IOException("database is locked") } }
        r.until(HOUR) { r.wrong(e, c) == null }; assertTrue(!once); assertEquals(1, r.fetched.size, "times the whole file was fetched")
    }

    @Test fun `a kill while a file in one go is opened for the first time does not cost the file`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); shelf.ranges = false; val c = shelf.chapter("1", 20, size = 3000)
        val h = host(Engine(r.disk, r.ledger, r.fetcher, { r.sources[it] }, r.net, r.settings, r.clock, 1, StandardTestDispatcher(testScheduler), openArchive = { s.world.dead = true; throw Killed() }, rules = r.rules).also { it.add(listOf(c)) }); r.until { s.world.dead }
        h.cancelAndJoin(); s.world.crash(Loss.KILL); val e = r.engine(); host(e); r.until(HOUR) { r.wrong(e, c) == null }; assertEquals(1, r.fetched.size, "times the whole file was fetched")
    }

    @Test fun `a file of no use is recognised although it seemed to be another one for a moment`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val c = r.shelf("shelf").chapter("1", 6, size = 3000); val e = r.engine(); host(e); r.line = { if (r.now > 30 * MINUTE && r.fetched.size in 24..26) Reply.Changed else Reply.Piece(ByteArray(1000) { 7 }, 18_000, "same") }
        e.add(listOf(c)); delay(30 * DAY); assertTrue(r.fetched.size in 40..55, "${r.fetched.size} pieces of 18 in a month")
    }

    @Test fun `a file of no use is recognised although its last copy disappeared halfway`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 10, size = 3000); val n = (shelf.zip("1").size + 999) / 1000; var opened = 0
        val e = Engine(r.disk, r.ledger, r.fetcher, { r.sources[it] }, r.net, r.settings, r.clock, 1, StandardTestDispatcher(testScheduler), rules = r.rules, openArchive = { p -> opened++; val a = TestArchive(r.disk.read(p)!!); object : Archive by a { override fun read(index: Int): ByteArray? { if (opened == 2 && index == 1) s.world.dir("staging/${c.key.id}")!!.kids.remove("chapter.zip"); return if (index > 3) null else a.read(index) } } }).also { r.last = it }
        host(e); e.add(listOf(c)); delay(30 * DAY); assertTrue(opened >= 3); assertTrue(r.fetched.size <= 3 * n + 10, "${r.fetched.size} pieces of $n in a month") // once more in case it happened on the way, and once because it disappeared
    }

    @Test fun `a file of no use costs one round and not two when the server gives it a new mark`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val c = r.shelf("shelf").chapter("1", 6, size = 3000); val e = r.engine(); host(e); var mark = "a"; r.line = { Reply.Piece(ByteArray(1000) { 7 }, 18_000, mark) }
        e.add(listOf(c)); delay(10 * DAY); mark = "b"; val n = r.fetched.size; delay(30 * DAY); assertTrue(r.fetched.size - n in 18..25, "${r.fetched.size - n} pieces of 18 in the month after that")
    }

    @Test fun `seventy minutes of 404 do not cost a day, also with one short chapter`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); host(e); r.line = { if (r.now < 70 * MINUTE) Reply.No(404) else null }; e.add(listOf(c)); r.until { r.wrong(e, c) == null }; assertTrue(r.now < 5 * HOUR, "whole after ${r.now / HOUR} h")
    }

    @Test fun `eight bad pages in front do not keep the other pages away`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 20); val e = r.engine(); host(e); r.line = { if (it.page < 8) Reply.No(500) else null }; e.add(listOf(c)); delay(2 * DAY)
        assertEquals(12, e.chapters.value[c.key]!!.done, "pages after two days, pages asked for: ${r.fetched.map { it.page }.distinct()}")
    }

    @Test fun `a file of a known length that was always cut comes in pieces without a detour when the server can do that`() { val w = World(); var total = 20_000 + 60_000L; runTest(timeout = 5.minutes) {
        val r = Rig(this, w, Rules(piece = 1000, spareDisk = 20_000), disk = object : Disk by w.disk { fun used(x: World.D): Long = x.kids.values.sumOf { if (it is World.D) used(it) else (it as World.F).data.size.toLong() }; override fun free() = total - used(w.root) })
        val s = r.shelf("shelf"); s.ranges = false; val c = s.chapter("1", 10, size = 5700); val n = (s.zip("1").size + 999) / 1000; val e = r.engine(); host(e); e.add(listOf(c)); delay(HOUR); assertEquals(Why.DISK_FULL, e.chapters.value[c.key]!!.why)
        r.line = { delay(1000); Reply.Line("cut", 40_000) }; total = 200_000; r.until(DAY) { e.chapters.value[c.key]!!.why == Why.LINE_TOO_BAD }; r.line = { null }; s.ranges = true; r.fetched.clear(); r.until(DAY) { r.wrong(e, c) == null }; assertEquals(n, r.fetched.size)
    } }

    @Test fun `a host that comes and goes is not held against a file in pieces`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val c = r.shelf("shelf").chapter("1", 4, size = 1000); r.bytesPerSecond = 100; val e = r.engine(); e.add(listOf(c)); repeat(25) { val h = host(e); delay(5000); h.cancelAndJoin(); delay(5000) } // ten seconds for a piece, and it never gets them
        host(e); r.until(3 * MINUTE) { r.wrong(e, c) == null }
    }

    @Test fun `a file in one go that is called back weighs as much as it has cost`() = rig { s ->
        val r = s.r; val shelf = r.shelf("shelf"); shelf.ranges = false; val c = shelf.chapter("1", 3, size = 3000); var used = 0L; r.line = { g -> for (i in 1..11) { delay(MINUTE); used += 9 * MB; g.arrived(i * 9 * MB) }; null } // 99 MB in eleven minutes
        val e = r.engine(); e.add(listOf(c)); repeat(3 * 144) { val h = host(e); delay(9 * MINUTE); h.cancelAndJoin(); delay(MINUTE) }; assertTrue(used < 1500 * MB, "${used / MB} MB in three days for nothing")
    }

    @Test fun `a chapter that works again is judged like the others`() = rig { s ->
        val r = s.r; val once = r.source.chapter("once", 30); val good = r.source.chapter("good", 5); val more = (1..5).map { r.source.chapter("$it", 8) }; val e = r.engine(); host(e); var bad = true; var down = false; r.bytesPerSecond = 1000
        r.line = { if (down || bad && it.chapter == "once") Reply.No(500) else null }; e.add(listOf(once)); r.until(HOUR) { e.chapters.value[once.key]!!.why == Why.PAGE_REFUSED }; e.add(listOf(good)); r.until(HOUR) { r.wrong(e, good) == null }
        bad = false; r.until(HOUR) { e.chapters.value[once.key]!!.done >= 5 }; down = true; r.fetched.clear(); e.add(more); r.until(HOUR) { e.chapters.value[more[4].key]!!.why == Why.SERVER_BUSY } // the server is down now
        assertEquals(listOf("once", "1"), r.fetched.map { it.chapter }.distinct(), "chapters asked for until the server was left alone")
    }

    @Test fun `a server that is down is left alone, also while another one works`() { val t = listOf(false, true).map { other -> var out = 0; rig { s ->
        val r = s.r; val w = r.add("web"); val all = (1..10).map { w.chapter("$it", 8) }; val e = r.engine(); host(e); r.line = { if (it.source == "web") Reply.No(500) else { delay(20 * SECOND); null } }
        e.add(all); if (other) e.add((1..200).map { r.source.chapter("$it", 20) }); delay(10 * HOUR); out = r.fetched.count { it.source == "web" } }; out }
        assertTrue(t[1] < t[0] * 3 / 2, "requests to a server that is down in ten hours, alone: ${t[0]}, while another one works: ${t[1]}")
    }

    @Test fun `a chapter is whole although a flush or the database fails at its end and then the line goes`() { for (what in listOf("flush", "database")) rig { s ->
        val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); host(e); var once = true; fun fail() { once = false; r.net.value = Net(false); throw IOException("EIO") }
        s.disk.before = { op, p -> if (what == "flush" && once && op == "syncDir" && p == "library") fail() }; s.ledger.before = { if (what == "database" && once && it.values.any { v -> v != null && "READY" in v }) fail() }
        e.add(listOf(c)); r.until(MINUTE) { !once }; delay(5 * MINUTE); assertNull(r.wrong(e, c), what) // nothing is missing, so it needs no line
    } }

    @Test fun `a pause that is over is not shown any more, also while nobody runs the engine`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 5); val e = r.engine(); val h = host(e); r.line = { Reply.No(500) }; e.add(listOf(c)); r.until(HOUR) { e.chapters.value[c.key]!!.why == Why.PAGE_REFUSED }; h.cancelAndJoin()
        assertEquals(Why.PAGE_REFUSED, e.chapters.value[c.key]!!.why); delay(DAY); e.add(listOf(r.source.chapter("2", 5))); val x = e.chapters.value[c.key]!!; assertEquals(null to null, x.why to x.until)
    }

    @Test fun `a chapter that came back without a database is read after the next restart of the phone too`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 4); var e = r.engine(); var h = host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }; s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.KILL)
        s.world.ledger.write(mapOf("c/${c.key.id}" to null)); e = r.engine(); h = host(e); delay(HOUR); assertNull(r.wrong(e, c)); s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.KILL); r.boot++
        s.world.file("library/${c.key.id}/0003.png")!!.let { it.data = ByteArray(it.data.size) }; e = r.engine(); host(e); delay(HOUR); assertNull(r.wrong(e, c)) // what it had read before the restart may have come from memory
    }

    @Test fun `trouble with the disk does not cost a chapter its pages the second time either`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 10); val e = r.engine(); host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }; val said = ArrayList<Boolean>()
        repeat(3) { s.disk.before = { op, p -> if (op == "read" && p.endsWith(".png")) throw IOException("Too many open files") }; said += runCatching { e.verify(listOf(c.key)) }.exceptionOrNull() is IOException; s.disk.before = { _, _ -> }; delay(HOUR); e.verify(listOf(c.key)); delay(HOUR) }
        assertEquals(listOf(true, true, true), said, "whether Verify said so"); assertEquals(10, r.fetched.size); assertNull(r.wrong(e, c))
    }

    @Test fun `a disk that fails for half a minute when a short chapter is saved does not cost its pages`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 3); val e = r.engine(); host(e); var from = -1L
        s.disk.before = { op, p -> if (from < 0 && op == "write" && p.endsWith("/manifest.json")) from = r.now; if (from >= 0 && r.now < from + 30 * SECOND) throw IOException("EIO") }
        e.add(listOf(c)); r.until(HOUR) { r.wrong(e, c) == null }; assertEquals(3, r.fetched.size)
    }

    @Test fun `a disk that cannot be read for ten seconds after a restart does not cost the pages of a chapter halfway`() { for (file in listOf(false, true)) rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val from = if (file) r.shelf("shelf") else r.source; val c = from.chapter("1", 40); r.bytesPerSecond = 1000; var e = r.engine(); val h = host(e); e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.done >= 20 }
        s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.KILL); val at = r.now; s.disk.before = { op, _ -> if (op.startsWith("read") && r.now < at + 10 * SECOND) throw IOException("Too many open files") }
        e = r.engine(); host(e); r.until(HOUR) { r.wrong(e, c) == null }; val n = if (file) ((from as FakeShelf).zip("1").size + 999) / 1000 else 40; assertTrue(r.fetched.size <= n + 2, "file $file: ${r.fetched.size} requests for $n")
    } }

    @Test fun `a page that cannot be read any more just before its chapter is saved is taken from the file again`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 20, size = 3000); val n = (shelf.zip("1").size + 999) / 1000; val e = r.engine(); host(e); var spot: World.F? = null
        s.disk.before = { op, p -> if (op == "read" && spot != null && s.world.file(p) === spot) throw IOException("EIO"); if (spot == null && op == "write" && p.endsWith("/manifest.json")) { spot = s.world.file("staging/${c.key.id}/0004.png"); throw IOException("EIO") } }
        e.add(listOf(c)); r.until(HOUR) { r.wrong(e, c) == null }; assertTrue(spot != null); assertEquals(n, r.fetched.size, "requests for a file of $n pieces")
    }

    @Test fun `a page this phone cannot show makes way for the one in the new version, even if that one is damaged`() = rig { s ->
        val r = s.r; val c = r.source.chapter("1", 10); val odd = r.source.chapters["1"]!![5].bytes; r.canShow = { !it.contentEquals(odd) }; val e = r.engine(); host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }; assertEquals(Flaw.CANNOT_SHOW, e.pages(c.key)[5].flaw)
        val new = Pictures.png(99, 3000).copyOf(2500); r.source.chapters["1"]!![5].bytes = new; r.source.chapters["1"]!!.add(FakePage("credits", Pictures.png(77))) // the source adds a page at the end, and puts another one right, or nearly so
        s.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(9); e.verify(listOf(c.key)); r.until { e.chapters.value[c.key]!!.toFix == 0 && e.pages(c.key).size == 11 }
        assertTrue(s.world.disk.read(e.pages(c.key)[5].path!!).contentEquals(new), "page 5 is ${e.pages(c.key)[5]}")
    }

    @Test fun `a damaged page is better than one that only says not available`() = rig { s ->
        val r = s.r; val standIn = Pictures.png(4040); val all = (1..3).map { r.source.chapter("$it", 5) }; val part = r.source.chapters["1"]!![1].bytes.copyOf(900); var limited = true; val e = r.engine(); host(e)
        r.line = { if (limited && it.page == 1 && r.fetched.count { g -> g.page == 1 } == 4) { limited = false; r.source.chapters["1"]!!.add(FakePage("credits", Pictures.png(77))) }; if (limited && it.page == 1) Reply.Body(standIn) else if (it.what == "1/1") Reply.Body(part) else null }
        e.add(all); r.until { all.drop(1).all { r.wrong(e, it) == null } && e.chapters.value[all[0].key]!!.let { it.total == 6 && it.toFix == 0 } } // found out with the third chapter, and by then the first one has a new page and a page that never comes whole
        delay(3 * DAY); assertTrue(s.world.disk.read(e.pages(all[0].key)[1].path!!).contentEquals(part), "page 1 is ${e.pages(all[0].key)[1]}")
    }

    @Test fun `a page from a file that was damaged here and lost at the source is asked for again by Verify`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); val c = shelf.chapter("1", 6, named = false); val e = r.engine(); host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }; shelf.asPages = true // from now on it hands out single pages
        s.world.file(e.pages(c.key)[2].path!!)!!.let { it.data = it.data.copyOf(500) }; r.line = { if (it.page == 2) Reply.No(404) else null }; e.verify(listOf(c.key)); r.until { e.chapters.value[c.key]!!.toFix == 0 }; assertEquals(Flaw.DAMAGED, e.pages(c.key)[2].flaw)
        r.line = { null }; e.verify(listOf(c.key)); r.until(HOUR) { e.chapters.value[c.key]!!.toFix == 0 }; assertNull(r.wrong(e, c))
    }

    @Test fun `one bad spot in each of five chapters is no trouble with the disk`() = rig { s ->
        val r = s.r; val all = (1..5).map { r.source.chapter("$it", 5) }; val e = r.engine(); host(e); e.add(all); r.until { all.all { r.wrong(e, it) == null } }; val spots = all.map { s.world.file(e.pages(it.key)[2].path!!) }
        s.disk.before = { op, p -> if (op == "read" && s.world.file(p) in spots) throw IOException("EIO") }; e.verify(all.map { it.key }); delay(MINUTE); for (c in all) assertNull(r.wrong(e, c)); assertEquals(30, r.fetched.size)
    }

    @Test fun `a file on its way can be cancelled although the database is full`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); shelf.ranges = false; val c = shelf.chapter("1", 20, size = 3000); r.bytesPerSecond = 1000; val e = r.engine(); host(e); e.add(listOf(c)); delay(20 * SECOND)
        s.ledger.before = { if (s.world.disk.list("staging").isNotEmpty()) throw IOException("database or disk is full") }; e.delete(listOf(c.key)); assertNull(e.chapters.value[c.key]); assertEquals(emptyList(), s.world.disk.list("staging"))
    }

    @Test fun `pieces of two versions are not mixed after a time in which the file came in one go`() = rig(rules = Rules(piece = 1000)) { s ->
        val r = s.r; val shelf = r.shelf("shelf"); shelf.mark = { null }; val c = shelf.chapter("1", 10, size = 5700); r.bytesPerSecond = 5000; r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, 50_000); var e = r.engine(); val h = host(e); e.nextUp(listOf(c)); r.until { e.chapters.value[c.key]!!.done >= 30 }
        s.world.dead = true; h.cancelAndJoin(); s.world.crash(Loss.KILL); val file = s.world.file("staging/${c.key.id}/chapter.zip")!!; file.data = ByteArray(1000) + file.data.copyOfRange(1000, file.data.size) // the first piece was not safe yet
        shelf.ranges = false; e = r.engine(); e.start(); host(e); r.until(HOUR) { e.chapters.value[c.key]!!.why == Why.NEEDS_WIFI } // now the server sends all of it at once, and that is more than the limit of the day
        r.line = { delay(1000); Reply.Line("cut", 5000) }; r.net.value = Net(true); r.until(DAY) { e.chapters.value[c.key]!!.why == Why.LINE_TOO_BAD }
        shelf.chapters["1"] = MutableList(10) { FakePage("v2-$it", Pictures.png(900 + it, 5700)) }; shelf.ranges = true; r.line = { null }; r.until(20 * MINUTE) { r.wrong(e, c) == null }
    }
}
