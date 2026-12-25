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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import yomu.source.ArchiveRef

/** What chapters that come as one file may cost, in data, in room and in time, when the server, the line or the phone is bad. */
class ArchiveCostTest {
    private val MB = 1L shl 20
    private fun rig(rules: Rules = Rules(piece = 1000), body: suspend TestScope.(Rig, FakeShelf, Hooked) -> Unit) = runTest(timeout = 5.minutes) { val w = World(); val d = Hooked(w.disk); val r = Rig(this, w, rules, disk = d); body(r, r.shelf("shelf"), d) }
    private fun TestScope.host(e: Engine) = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }
    private suspend fun Rig.until(limit: Long = 7 * DAY, done: () -> Boolean) { val end = now + limit; while (!done()) { check(now < end) { "still not: ${last?.chapters?.value?.values}, ${last?.rest?.value}" }; delay(200) } }

    /** A disk with so much room, of which the files take their part. */
    private class Room(private val w: World, private val total: Long) : Disk by w.disk {
        private fun used(x: World.D): Long = x.kids.values.sumOf { if (it is World.D) used(it) else (it as World.F).data.size.toLong() }
        override fun free() = total - used(w.root)
    }

    @Test fun `what is left of a file that was cut does not take the room from its next try`() { for (stop in listOf("cut", "host")) { val w = World(); runTest(timeout = 5.minutes) {
        val r = Rig(this, w, Rules(piece = 1000, spareDisk = 20_000), disk = Room(w, 20_000 + 2 * 60_000L + 6000)); val s = r.shelf("shelf"); s.ranges = false; val c = s.chapter("1", 10, size = 5700); r.bytesPerSecond = 5000
        val e = r.engine(); var h = host(e); var cut = stop == "cut"
        // The line breaks once, when most of the file is here.
        r.line = { g -> if (cut) { cut = false; val zip = s.zip("1"); val n = 50_000; delay(10_000); w.disk.writeAt("staging/${c.key.id}/chapter.zip", 0, zip.copyOf(n), n); Reply.Line("cut", n.toLong()) } else null }
        e.add(listOf(c)); if (stop == "host") { delay(9000); h.cancelAndJoin(); h = host(e) }
        delay(7 * DAY); assertNull(r.wrong(e, c), "$stop: a week later, ${e.chapters.value[c.key]}, in staging ${w.disk.size("staging/${c.key.id}/chapter.zip")}")
    } } }

    @Test fun `a server that does not say how long the file is, and a phone that is nearly full`() { val w = World(); runTest(timeout = 5.minutes) {
        var total = 20_000 + 60_000L; val r = Rig(this, w, Rules(piece = 1000, spareDisk = 20_000), disk = object : Disk by w.disk { fun used(x: World.D): Long = x.kids.values.sumOf { if (it is World.D) used(it) else (it as World.F).data.size.toLong() }; override fun free() = total - used(w.root) })
        val s = r.shelf("shelf"); val c = s.chapter("1", 20, size = 5700); val zip = s.zip("1"); var used = 0L; var asked = 0
        val f = object : Fetcher by r.fetcher { override suspend fun piece(file: yomu.source.ArchiveRef, at: Long, count: Int?, tag: String?, arrived: (Long) -> Unit, most: Long, write: (Long, ByteArray, Int) -> Unit): Reply {
            asked++; val n = minOf(most, zip.size.toLong()).toInt(); delay(n / 10L); write(0, zip.copyOf(n), n); arrived(n.toLong()); used += n; return if (zip.size > most) Reply.TooBig(most + 1) else Reply.Whole(zip.size.toLong(), sha256(zip)) } }
        val e = Engine(r.disk, r.ledger, f, { r.sources[it] }, r.net, r.settings, r.clock, 1, StandardTestDispatcher(testScheduler), openArchive = { TestArchive(r.disk.read(it)!!) }, rules = r.rules, random = Random(3)).also { r.last = it }
        host(e); e.add(listOf(c)); while (total < 20_000 + 3 * zip.size) { delay(10 * MINUTE); total += 500 }; delay(DAY); assertNull(r.wrong(e, c)); assertTrue(used < 8 * zip.size, "$asked times, $used bytes for a file of ${zip.size}")
    } }

    private fun lost(files: Int): List<Long> { val out = ArrayList<Long>(); rig(Rules()) { r, s, _ ->
        s.ranges = false; val all = (1..files).map { s.chapter("$it", 3, size = 3000) }; var used = 0L
        r.line = { g -> for (i in 1..5) { delay(MINUTE); g.arrived(i * 10 * MB) }; used += 50 * MB; Reply.Line("cut", 50 * MB) } // files of 100 MB, always cut in the middle
        val e = r.engine(); host(e); e.add(all); repeat(7) { val was = used; delay(DAY); out += (used - was) / MB }
    }; return out }

    @Test fun `two files in one go that are always cut cost less and less too`() { val one = lost(1); val two = lost(2); assertTrue(two.last() <= 2 * one.last() + 200, "MB a day, one file: $one, two files: $two") }

    @Test fun `coming home does not make a hopeless file cost everything again`() { val out = ArrayList<Long>(); rig(Rules()) { r, s, _ ->
        s.ranges = false; val c = s.chapter("1", 3, size = 3000); var used = 0L
        r.line = { g -> for (i in 1..5) { delay(MINUTE); g.arrived(i * 10 * MB) }; used += 50 * MB; Reply.Line("cut", 50 * MB) }
        val e = r.engine(); host(e); e.add(listOf(c)); repeat(7) { val was = used; repeat(6) { delay(3 * HOUR); r.net.value = Net(true, metered = true, wifi = false); delay(HOUR); r.net.value = Net(true) }; out += (used - was) / MB }
    }; assertTrue(out.last() < 1000, "MB a day, with six times out of the house: $out") }

    @Test fun `a file that takes longer than one run of the worker does not start again for ever`() { val out = ArrayList<Long>(); rig(Rules()) { r, s, _ ->
        s.ranges = false; val c = s.chapter("1", 3, size = 3000); var used = 0L
        r.line = { g -> for (i in 1..11) { delay(MINUTE); used += 9 * MB; g.arrived(i * 9 * MB) }; null } // 99 MB in eleven minutes
        val e = r.engine(); e.add(listOf(c)); repeat(3) { val was = used; repeat(144) { val h = host(e); delay(9 * MINUTE); h.cancelAndJoin(); delay(MINUTE) }; out += (used - was) / MB }
        assertTrue(out.last() < 1000, "MB a day: $out, ${e.chapters.value[c.key]}")
    } }

    @Test fun `a phone that freezes the app now and then does not start it again for ever`() { val out = ArrayList<Long>(); rig(Rules()) { r, s, _ ->
        s.ranges = false; val c = s.chapter("1", 3, size = 3000); var used = 0L
        r.line = { g -> for (i in 1..11) { delay(MINUTE); used += 9 * MB; g.arrived(i * 9 * MB) }; null }
        val e = r.engine(); host(e); e.add(listOf(c)); repeat(3) { val was = used; repeat(144) { delay(9 * MINUTE); r.asleep += MINUTE }; out += (used - was) / MB }
        assertTrue(out.last() < 1000, "MB a day: $out, ${e.chapters.value[c.key]}")
    } }

    /** From now on the line breaks every five seconds or so. A piece takes one second, the whole file a minute. */
    private fun breaks(r: Rig, c: Label) { val rnd = Random(7); r.line = { val cut = (-ln(rnd.nextDouble()) * 5000).toLong(); val inOneGo = r.ledger.all()["c/${c.key.id}"]!!.contains("\"changes\":2"); if (cut < if (inOneGo) 60_000 else 1000) { delay(cut); Reply.Line("cut", cut.coerceAtLeast(1)) } else null } }

    @Test fun `a file that changed twice at the source still comes in pieces on a bad line`() = rig { r, s, _ ->
        val c = s.chapter("1", 20, size = 3000); var v = 1; s.mark = { "v$v" }; r.bytesPerSecond = 1000; val e = r.engine(); host(e); e.add(listOf(c))
        repeat(2) { val n = r.fetched.size; r.until { r.fetched.size > n + 12 }; s.chapters["1"]!![0].bytes = Pictures.png(900 + it, 3000); v++ } // the owner puts two things right
        breaks(r, c); delay(30 * DAY); assertNull(r.wrong(e, c), "after a month and ${r.fetched.size} requests")
    }

    @Test fun `the same line brings a file that has not changed within ten minutes`() = rig { r, s, _ -> val c = s.chapter("1", 20, size = 3000); r.bytesPerSecond = 1000; val e = r.engine(); host(e); e.add(listOf(c)); breaks(r, c); r.until(10 * MINUTE) { r.wrong(e, c) == null } }

    @Test fun `a file without a mark that was damaged once on the way`() = rig { r, s, _ ->
        s.mark = { null }; val c = s.chapter("1", 20, size = 3000); r.bytesPerSecond = 1000; val e = r.engine(); host(e); e.add(listOf(c)); val zip = s.zip("1")
        r.line = { g -> if (g.page == 3) Reply.Piece(zip.copyOfRange(3000, 4000).also { it[500] = (it[500] + 1).toByte() }, zip.size.toLong(), null) else null }; r.until(10 * MINUTE) { e.chapters.value[c.key]!!.why == Why.FILE_DAMAGED }
        breaks(r, c); delay(30 * DAY); assertNull(r.wrong(e, c), "after a month and ${r.fetched.size} requests")
    }

    @Test fun `a file that was damaged twice on the way is fetched again`() = rig { r, s, _ ->
        val c = s.chapter("1", 20, size = 3000); val e = r.engine(); host(e); val zip = s.zip("1"); var bad = 0
        r.line = { g -> val at = g.page * 1000; if (bad < 2 && g.page == 3) { bad++; Reply.Piece(zip.copyOfRange(at, at + 1000).also { b -> for (i in 0 until 1000) b[i] = (b[i] + bad).toByte() }, zip.size.toLong(), "v1") } else null }
        e.add(listOf(c)); delay(60 * DAY); assertNull(r.wrong(e, c), "after two months, ${r.fetched.size} requests")
    }

    @Test fun `a picture in place of the file is an odd answer also in pieces`() = rig { r, s, _ ->
        val c = s.chapter("1", 6, size = 3000); val e = r.engine(); host(e); val pic = Pictures.png(1, 500); r.line = { Reply.Piece(pic, pic.size.toLong(), "soon") }
        e.add(listOf(c)); delay(4 * DAY + 2 * HOUR); val was = e.chapters.value[c.key]!!; r.line = { null }; val at = r.now; r.until(30 * DAY) { r.wrong(e, c) == null }; assertTrue(r.now - at < 65 * MINUTE, "${(r.now - at) / HOUR} hours after the file was there, $was")
    }

    @Test fun `a page that did not fit into memory once can be had again`() = rig { r, s, _ ->
        var tight = true; val c = s.chapter("1", 6, size = 3000)
        val e = Engine(r.disk, r.ledger, r.fetcher, { r.sources[it] }, r.net, r.settings, r.clock, 1, StandardTestDispatcher(testScheduler), openArchive = { p -> val a = TestArchive(r.disk.read(p)!!); object : Archive by a { override fun read(index: Int) = if (index == 2 && tight) throw OutOfMemoryError("too big") else a.read(index) } }, rules = r.rules, random = Random(3)).also { r.last = it }
        host(e); e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.state == State.READY }; tight = false
        e.verify(listOf(c.key)); delay(3 * DAY); assertNull(r.wrong(e, c), "after Verify: ${e.chapters.value[c.key]} ${e.pages(c.key)[2]}")
    }

    @Test fun `one odd moment does not throw away what is here`() = rig { r, s, _ ->
        val c = s.chapter("1", 100, size = 3000); val e = r.engine(); host(e); r.bytesPerSecond = 5000; val n = (s.zip("1").size + 999) / 1000; var from = 0L; var odd = 0
        r.line = { if (from == 0L && r.fetched.size >= n - 10) from = r.now; if (from > 0 && r.now < from + 1000) { odd++; Reply.Changed } else null } // for one second
        e.add(listOf(c)); r.until { e.chapters.value[c.key]!!.state == State.READY }; val again = r.fetched.count { it.page == 0 }; assertEquals(1, again, "$odd odd answers, and the first piece was asked for $again times, ${r.fetched.size} requests for $n pieces"); assertNull(r.wrong(e, c))
    }

    @Test fun `a folder that cannot be made is not blamed on the line`() { for (what in listOf("mkdir", "write")) rig { r, s, d ->
        val c = s.chapter("1", 6, size = 3000); val next = r.source.chapter("2", 3); val e = r.engine(); e.start(); host(e); d.before = { op, p -> if (op == what && c.key.id in p) throw IOException("no space left on device") }
        e.add(listOf(c, next)); delay(10 * MINUTE); val x = e.chapters.value[c.key]!!; d.before = { _, _ -> }; assertTrue(x.why == Why.DISK_ERROR || x.why == Why.DISK_FULL, "$what: ${x.why}")
    } }

    @Test fun `Verify does not fetch a file again for a page that is as the source has it`() = rig { r, s, _ ->
        val odd = Pictures.jpeg(Pictures.drawing(60, 80)).let { it.copyOf(it.size - 2) }
        val c = s.chapter("1", 50, size = 3000); s.chapters["1"]!![3].bytes = odd; val e = r.engine(); host(e); e.add(listOf(c)); r.until { r.wrong(e, c) == null }; val n = r.fetched.size
        repeat(3) { e.verify(listOf(c.key)); delay(HOUR) }; assertTrue(r.fetched.size - n < 10, "${r.fetched.size - n} pieces for three times Verify, the file has $n")
    }

    @Test fun `the long waits outlast a restart of the app`() = rig(Rules()) { r, s, _ ->
        s.ranges = false; val c = s.chapter("1", 3, size = 3000); var used = 0L; val out = ArrayList<Long>()
        r.line = { g -> for (i in 1..2) { delay(MINUTE); g.arrived(i * 10 * MB) }; used += 20 * MB; Reply.Line("cut", 20 * MB) }
        var e = r.engine(); var h = host(e); e.add(listOf(c)); repeat(7) { val was = used; repeat(24 * 12) { delay(5 * MINUTE); if (r.fetched.isNotEmpty() && r.now - r.fetched.last().at in 0..5 * MINUTE) { h.cancelAndJoin(); e = r.engine(); h = host(e) } }; out += (used - was) / MB }
        assertTrue(out.last() <= 200, "MB a day: $out")
    }

    /** The server cannot do pieces and does not say how long its answer is, and its file lacks the end (a RAR file named .cbz does the same). One "MB" is 1000 bytes. */
    @Test fun `what a file without an end costs in a month`() = runTest(timeout = 5.minutes) {
        val r = Rig(this, rules = Rules(piece = 1000, cutWeighs = 16_000)); val s = r.shelf("shelf"); val c = s.chapter("1", 20, size = 2500); val part = s.zip("1").let { it.copyOf(it.size * 9 / 10) }; var asked = 0
        val f = object : Fetcher by r.fetcher { override suspend fun piece(file: ArchiveRef, at: Long, count: Int?, tag: String?, arrived: (Long) -> Unit, most: Long, write: (Long, ByteArray, Int) -> Unit): Reply {
            asked++; delay(MINUTE); write(0, part, part.size); arrived(part.size.toLong()); return Reply.Whole(part.size.toLong(), sha256(part), sure = false) } }
        val e = Engine(r.disk, r.ledger, f, { r.sources[it] }, r.net, r.settings, r.clock, 1, StandardTestDispatcher(testScheduler), rules = r.rules, random = Random(3),
            openArchive = { p -> val b = r.disk.read(p)!!; check(b.takeLast(22).take(2) == "PK".toByteArray().toList()) { "its end is missing" }; TestArchive(b) }) // openComic refuses it too
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }; e.add(listOf(c)); val days = ArrayList<Int>(); repeat(30) { delay(DAY); days += asked }
        val x = e.chapters.value[c.key]!!; assertTrue(asked <= 10 && x.why == Why.FILE_DAMAGED, "a file of ${part.size / 1000} MB was downloaded $asked times in a month (after each day: $days), and the reason on the screen is ${x.why}")
    }

    /** The server can do pieces. For some hours each connection breaks after less than 16 KB (here 2 of 1000 bytes), so the first piece does not get through. */
    @Test fun `hours with a bad line do not make a file wait longer than pages`() {
        val waited = ArrayList<String>(); var most = 0L
        for (hours in listOf(8, 20, 40)) for (file in listOf(true, false)) runTest(timeout = 5.minutes) {
            val r = Rig(this, rules = Rules(piece = 1000)); val s = r.shelf("shelf"); val c = (if (file) s else r.source).chapter("1", 10, size = 3000); var bad = true; r.line = { if (bad) { delay(3000); Reply.Line("cut", 2) } else null }
            val e = r.engine(); backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }; e.add(listOf(c)); delay(hours * HOUR); bad = false; val at = r.now
            while (r.now < at + 7 * DAY && r.wrong(e, c) != null) delay(SECOND); val took = (r.now - at) / MINUTE; most = maxOf(most, took); waited += "after $hours bad hours ${if (file) "the file" else "the pages"} took $took minutes"
        }
        assertTrue(most <= 61, "$waited")
    }

    /** The server builds the file anew for each request, so pieces of it do not fit together, and for some days the line is too bad to get it in one go. */
    @Test fun `a file that is built anew each time comes soon after the line is good again`() { val out = ArrayList<Pair<Int, Long>>(); for (days in listOf(3, 6, 10)) runTest(timeout = 5.minutes) {
        val r = Rig(this, rules = Rules(piece = 1000)); val s = r.shelf("shelf"); s.anew = true; s.mark = { null }; val c = s.chapter("1", 12, size = 3000); var bad = true
        r.line = { g -> val inOneGo = g.page == 0 && r.ledger.all()["c/${c.key.id}"]!!.contains("\"changes\":2"); if (bad && inOneGo) { delay(20_000); g.arrived(5000); Reply.Line("cut", 5000) } else null }
        val e = r.engine(); backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }; e.add(listOf(c)); delay(days * DAY); bad = false; val at = r.now
        while (r.now < at + 30 * DAY && e.chapters.value[c.key]!!.state != State.READY) delay(MINUTE); out += days to (r.now - at) / HOUR
    }; assertTrue(out.all { it.second <= 25 }, "days with a bad line, and hours until the chapter is here after that: $out") }

    /** Half of the day on a bad Wi-Fi, the other half on mobile data. The server cannot do pieces and does not say how long the file is, and it is longer than the limit of the day. */
    @Test fun `a file that is too long for mobile data is not tried there every day`() { val all = HashMap<Boolean, List<Long>>(); for (length in listOf(true, false)) runTest(timeout = 5.minutes) {
        val r = Rig(this, rules = Rules(piece = 1000, cutWeighs = 16_000)); val s = r.shelf("shelf"); s.ranges = false; val c = s.chapter("1", 20, size = 3000); val zip = s.zip("1"); var mobile = 0L; val out = ArrayList<Long>()
        r.settings.value = Settings(nextUpOnMobile = true, mobileBytesPerDay = 40_000)
        val f = object : Fetcher by r.fetcher { override suspend fun piece(file: ArchiveRef, at: Long, count: Int?, tag: String?, arrived: (Long) -> Unit, most: Long, write: (Long, ByteArray, Int) -> Unit): Reply {
            if (length && zip.size > most) return Reply.TooBig(zip.size.toLong())
            val onMobile = r.net.value.metered; val end = minOf(zip.size.toLong(), most, if (onMobile) Long.MAX_VALUE else 20_000L).toInt()
            for (i in 0 until end step 1000) { delay(1000); val n = minOf(1000, end - i); write(i.toLong(), zip.copyOfRange(i, i + n), n); arrived(i + n.toLong()); if (onMobile) mobile += n }
            return if (end == zip.size) Reply.Whole(end.toLong(), sha256(zip)) else if (end.toLong() == most) Reply.TooBig(most + 1) else Reply.Line("cut", end.toLong())
        } }
        val e = Engine(r.disk, r.ledger, f, { r.sources[it] }, r.net, r.settings, r.clock, 1, StandardTestDispatcher(testScheduler), openArchive = { TestArchive(r.disk.read(it)!!) }, rules = r.rules, random = Random(3))
        delay(16 * HOUR); backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }; e.nextUp(listOf(c))
        repeat(14) { val was = mobile; delay(12 * HOUR); r.net.value = Net(true, metered = true, wifi = false); delay(12 * HOUR); r.net.value = Net(true); out += (mobile - was) / 1000 }; all[length] = out
    }; assertTrue(all.values.all { it.sum() <= 80 }, "'MB' of mobile data a day for a file of 62 with a limit of 40, by whether the server says how long it is: $all") }

    /** Ten times a day somebody reads for five minutes. Then the phone kills the app, as some do seconds after it has left the screen. The next chapter is a file of 150 MB in one go, which takes six minutes. */
    @Test fun `a phone that kills the app does not lift the limit of the day`() = runTest(timeout = 5.minutes) {
        val w = World(); val r = Rig(this, w); val s = r.shelf("shelf"); s.ranges = false; val c = s.chapter("1", 3, size = 3000); var used = 0L; val out = ArrayList<Long>()
        r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(nextUpOnMobile = true)
        val f = object : Fetcher by r.fetcher { override suspend fun piece(file: ArchiveRef, at: Long, count: Int?, tag: String?, arrived: (Long) -> Unit, most: Long, write: (Long, ByteArray, Int) -> Unit): Reply {
            if (150 * MB > most) return Reply.TooBig(150 * MB)
            for (i in 1..36) { delay(10 * SECOND); used += 150 * MB / 36; arrived(i * (150 * MB / 36)) }
            return r.fetcher.piece(file, at, count, tag, {}, most, write)
        } }
        delay(16 * HOUR) // until midnight
        repeat(5) { val was = used; repeat(10) {
            val e = Engine(r.disk, r.ledger, f, { r.sources[it] }, r.net, r.settings, r.clock, 1, StandardTestDispatcher(testScheduler), openArchive = { TestArchive(r.disk.read(it)!!) }, rules = r.rules, random = Random(3))
            val h = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }; e.nextUp(listOf(c)); delay(5 * MINUTE)
            w.dead = true; h.cancelAndJoin(); w.crash(Loss.KILL); delay(DAY / 10 - 5 * MINUTE)
        }; out += (used - was) / MB }
        assertTrue(out.max() <= 220, "MB of mobile data a day: $out, with a limit of ${r.settings.value.mobileBytesPerDay / MB}. Counted: ${r.ledger.all()["n/mobile"]}")
    }

    /** Two files in one go, each of them shorter than the limit. While the first one is on its way, the reader moves on and the app names the second. */
    @Test fun `the limit of the day holds when the reader moves on in the middle of a file`() = runTest {
        val r = Rig(this, rules = Rules(piece = 1000)); val s = r.shelf("shelf"); s.ranges = false; val all = (1..2).map { s.chapter("$it", 5, size = 3000) }; val zip = s.zip("1").size; r.bytesPerSecond = 1000
        r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(nextUpOnMobile = true, mobileBytesPerDay = zip * 5L / 4)
        val e = r.engine(); val h = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }; e.nextUp(all.take(1)); delay(3000); e.nextUp(all.drop(1)); delay(HOUR); h.cancelAndJoin()
        val used = r.ledger.all()["n/mobile"]?.substringAfter(":")?.toLong() ?: 0; assertTrue(used <= r.settings.value.mobileBytesPerDay + 2000, "$used bytes of mobile data, the limit is ${r.settings.value.mobileBytesPerDay}")
    }

    /** There is room for each of the two files. The first server cuts every download after a minute, as some proxies do. The second one works. */
    @Test fun `the useless remains of one file do not take the room from the next`() { val w = World(); runTest(timeout = 5.minutes) {
        val r = Rig(this, w, Rules(piece = 1000, spareDisk = 20_000), disk = Room(w, 20_000 + 2 * 60_000L + 6000)); val bad = r.shelf("bad"); val good = r.shelf("good"); bad.ranges = false; good.ranges = false
        val c = bad.chapter("1", 10, size = 5700); val next = good.chapter("2", 10, size = 5700)
        r.line = { g -> if (g.source == "bad") { val n = 50_000; delay(MINUTE); w.disk.writeAt("staging/${c.key.id}/chapter.zip", 0, bad.zip("1").copyOf(n), n); g.arrived(n.toLong()); Reply.Line("cut", n.toLong()) } else null }
        val e = r.engine(); backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }; e.add(listOf(c, next)); delay(30 * DAY)
        assertNull(r.wrong(e, next), "after a month. Of the other file ${w.disk.size("staging/${c.key.id}/chapter.zip")} bytes lie there. Requests: ${r.fetched.groupingBy { it.source }.eachCount()}")
    } }

    /** The network thread has just read some bytes and is about to write them when the user cancels the chapter. OkHttp's thread does not stop in the middle of that. */
    @Test fun `cancelling a chapter does not turn the next cut into trouble with the disk`() = runTest {
        val r = Rig(this, rules = Rules(piece = 1000)); val s = r.shelf("shelf"); s.ranges = false; val c = s.chapter("1", 6, size = 3000); val next = r.source.chapter("2", 5)
        val f = object : Fetcher by r.fetcher { override suspend fun piece(file: ArchiveRef, at: Long, count: Int?, tag: String?, arrived: (Long) -> Unit, most: Long, write: (Long, ByteArray, Int) -> Unit): Reply = withContext(NonCancellable) {
            write(0, ByteArray(500), 500); delay(5000); try { write(500, ByteArray(500), 500); Reply.Line("cut", 1000) } catch (e: IOException) { Reply.Line("$e", 1000) } } }
        val e = Engine(r.disk, r.ledger, f, { r.sources[it] }, r.net, r.settings, r.clock, 1, StandardTestDispatcher(testScheduler), openArchive = { TestArchive(r.disk.read(it)!!) }, rules = r.rules, random = Random(3))
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }; e.add(listOf(c)); delay(4000); e.delete(listOf(c.key)); delay(5000)
        var cut = true; r.line = { if (cut) { cut = false; delay(500); Reply.Line("cut", 300) } else null }; e.add(listOf(next)); val at = r.now; val whys = HashSet<Why?>()
        while (r.now < at + HOUR && r.wrong(e, next) != null) { whys += e.chapters.value[next.key]!!.why; delay(100) }
        assertTrue(r.now - at < 30 * SECOND && Why.DISK_ERROR !in whys, "one cut, and the chapter took ${(r.now - at) / 1000} s, with these reasons on the screen: $whys")
    }
}
