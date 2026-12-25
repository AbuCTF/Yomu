package yomu.engine

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import yomu.source.ArchiveRef
import yomu.source.OtherFile
import yomu.source.PageRef

/** What a server can say or send that is not true, on purpose or because it is broken. It may cost its own chapter, and nothing else. */
class LyingServerTest {
    private val MB = 1 shl 20
    private fun rig(world: World = World(), rules: Rules = Rules(piece = 1000), disk: Disk = world.disk, ledger: Ledger = world.ledger, body: suspend TestScope.(Rig, FakeShelf) -> Unit) = runTest(timeout = 5.minutes) { val r = Rig(this, world, rules, disk = disk, ledger = ledger); body(r, r.shelf("shelf")) }
    private fun TestScope.host(e: Engine) = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }
    private suspend fun Rig.until(limit: Long = 7 * DAY, done: () -> Boolean) { val end = now + limit; while (!done()) { check(now < end) { "still not: ${last?.chapters?.value?.values}, ${last?.rest?.value}" }; delay(200) } }
    private fun Engine.of(l: Label) = chapters.value.getValue(l.key)
    private fun TestScope.engine(r: Rig, open: (String) -> Archive) = Engine(r.disk, r.ledger, r.fetcher, { r.sources[it] }, r.net, r.settings, r.clock, r.boot, StandardTestDispatcher(testScheduler), openArchive = open, rules = r.rules, random = Random(3), onError = { r.errors += it }).also { r.last = it }

    /** Android hands out no row above 2 MB. Yomu leaves those out, or nothing at all could be read. */
    private class Phone(private val l: Ledger) : Ledger {
        var largest = 0; var written = 0L
        override fun all() = l.all().filterValues { it.length < 2_000_000 }
        override fun write(changes: Map<String, String?>) { for (v in changes.values) { largest = maxOf(largest, v?.length ?: 0); written += v?.length ?: 0 }; l.write(changes) }
    }

    /** A disk with so much room, of which the files take their part. */
    private class Room(private val w: World, var total: Long) : Disk by w.disk {
        var least = Long.MAX_VALUE
        private fun used(x: World.D): Long = x.kids.values.sumOf { if (it is World.D) used(it) else (it as World.F).data.size.toLong() }
        override fun free() = total - used(w.root)
        override fun write(path: String, bytes: ByteArray) { if (free() < bytes.size) throw IOException("no space left on device"); w.disk.write(path, bytes); least = minOf(least, free()) }
    }

    // ---- The size of a file

    @Test fun `a server that lies about the size of a file loses that chapter, and nothing else`() { for (size in listOf(1_000_000_000_000, 1_000_000_000_000_000, Long.MAX_VALUE)) { val w = World(); val phone = Phone(w.ledger); rig(w, Rules(), ledger = phone) { r, s ->
        val c = s.chapter("1", 3); val next = r.source.chapter("2", 3); val first = "PK".toByteArray() + ByteArray(MB - 2)
        r.line = { g -> if (g.source == "shelf") Reply.Piece(first, size, "v1") else null }
        val e = r.engine(); val h = host(e); e.add(listOf(c, next)); r.until(HOUR) { r.wrong(e, next) == null }; delay(MINUTE); assertEquals(Why.FILE_DAMAGED, e.of(c).why, "$size")
        assertTrue(phone.largest < 100_000, "$size: a row of ${phone.largest} letters"); assertEquals(emptyList(), r.errors, "$size"); assertEquals(emptyList(), w.disk.list("staging"), "$size")
        delay(30 * DAY); assertTrue(r.fetched.count { it.source == "shelf" } <= 6, "$size: ${r.fetched.size} requests in a month")
        h.cancelAndJoin(); r.line = { null }; val again = r.engine(); host(again); again.retry(listOf(c.key)); r.until(HOUR) { r.wrong(again, c) == null }
    } } }

    @Test fun `a file of three gigabytes still comes in pieces`() = rig(rules = Rules()) { r, s ->
        val c = s.chapter("1", 3); val zeros = ByteArray(MB); val first = "PK".toByteArray() + ByteArray(MB - 2); r.line = { g -> delay(1000); Reply.Piece(if (g.page == 0) first else zeros, 3L shl 30, "v1") }
        val e = r.engine(); host(e); e.add(listOf(c)); r.until(HOUR) { e.of(c).done >= 5 }; assertEquals(3072, e.of(c).total); assertNull(e.of(c).why)
    }

    // ---- What comes out of a file

    /** A small file from which [pages] pages of [size] bytes come. As in a ZIP whose entries all point at the same few bytes. */
    private class Bomb(count: Int, size: Int) : Archive {
        private val page = byteArrayOf(-1, 0xD8.toByte(), -1) + ByteArray(size - 3)
        override val pages = List(count) { "$it.jpg" }
        override fun read(index: Int) = page
        override fun close() {}
    }

    @Test fun `a small file that unpacks to far more than a comic is stopped, and all of it goes`() { val w = World(); val room = Room(w, 400L * MB); rig(w, disk = room) { r, s ->
        val c = s.chapter("1", 3); val next = r.source.chapter("2", 3); val e = engine(r) { Bomb(10_000, MB) }; host(e); e.add(listOf(c, next)); delay(3 * HOUR)
        assertTrue(room.least > 350L * MB, "only ${room.least / MB} MB of 400 were left"); assertEquals(Why.FILE_DAMAGED, e.of(c).why); assertNull(r.wrong(e, next)); assertEquals(emptyList(), w.disk.list("staging"))
        delay(30 * DAY); assertTrue(r.fetched.size < 30, "${r.fetched.size} requests in a month"); assertEquals(emptyList(), r.errors)
    } }

    @Test fun `pages that are larger than the file they came in are no trouble`() { val w = World(); rig(w) { r, s ->
        val c = s.chapter("1", 3); val e = engine(r) { Bomb(30, MB) }; host(e); e.add(listOf(c)); r.until(HOUR) { e.of(c).state == State.READY }; assertEquals(30, e.of(c).done)
    } }

    @Test fun `a file whose pages need more room than there is does not fill the phone, and does not hold up the others`() { val w = World(); val room = Room(w, 230L * MB); rig(w, disk = room, rules = Rules(piece = MB)) { r, s ->
        // 6 MB, and 300 MB come out of it. That is not too much for a comic, but it is for this phone.
        val c = s.chapter("1", 3, size = 2 * MB); val next = r.source.chapter("2", 3); val e = engine(r) { Bomb(300, MB) }; host(e); e.add(listOf(c, next)); delay(10 * MINUTE)
        assertTrue(room.least >= 40L * MB, "only ${room.least / MB} MB were left"); assertNull(r.wrong(e, next)); assertEquals(Why.DISK_FULL, e.of(c).why); assertTrue(room.free() >= 200L * MB, "${room.free() / MB} MB")
        val n = r.fetched.size; room.total = 2000L * MB; r.until(2 * DAY) { e.of(c).state == State.READY }; assertEquals(n, r.fetched.size, "nothing of the file is fetched a second time")
    } }

    // ---- Files that are something else

    private val others = mapOf("RAR" to "Rar!\u001A\u0007".toByteArray(), "7-Zip" to byteArrayOf('7'.code.toByte(), 'z'.code.toByte(), 0xBC.toByte(), 0xAF.toByte()), "PDF" to "%PDF-1.7".toByteArray())

    @Test fun `a RAR, 7-Zip or PDF file with another name is known by its first piece`() { for ((what, start) in others) for (size in listOf(700, 300_000)) for (ranges in listOf(true, false)) rig { r, s ->
        val at = "$what of $size bytes, ranges $ranges"; val c = s.chapter("1", 6, size = 3000); val next = s.chapter("2", 3); s.ranges = ranges; s.file = start + ByteArray(size - start.size) { 7 }; s.only = "1"
        val e = r.engine(); host(e); e.add(listOf(c, next)); delay(HOUR)
        assertEquals(Why.NOT_A_CBZ, e.of(c).why, at); assertNull(r.wrong(e, next), at); assertEquals(listOf<String>(), r.world.disk.list("staging"), at)
        delay(30 * DAY); val asked = r.fetched.count { it.chapter == "1" }; assertTrue(asked <= 6, "$at: $asked requests in a month"); assertEquals(Why.NOT_A_CBZ, e.of(c).why, at)
        s.file = null; e.retry(listOf(c.key)); r.until(HOUR) { r.wrong(e, c) == null }
    } }

    @Test fun `a file with a password is fetched once, and says what it is`() { for (mark in listOf("v1", null)) rig { r, s ->
        s.mark = { mark }; val c = s.chapter("1", 6, size = 3000); var locked = true; val e = engine(r) { if (locked) throw OtherFile("locked") else TestArchive(r.disk.read(it)!!) }; host(e); e.add(listOf(c)); val pieces = (s.zip("1").size + 999) / 1000
        delay(30 * DAY); assertEquals(Why.NOT_A_CBZ, e.of(c).why, "$mark"); assertTrue(r.fetched.size <= pieces + 5, "$mark: ${r.fetched.size} requests in a month for $pieces pieces"); assertEquals(listOf<String>(), r.world.disk.list("staging"))
        locked = false; e.retry(listOf(c.key)); r.until(HOUR) { r.wrong(e, c) == null }
    } }

    /** Nothing but the file itself can tell then, and all of it comes each time. That it is locked stands in its first bytes. */
    @Test fun `a file with a password from a server without pieces comes once as well`() = rig { r, s ->
        val c = s.chapter("1", 6, size = 3000); s.ranges = false; val zip = s.zip("1").clone().also { it[6] = 1 }; s.file = zip
        val e = engine(r) { p -> val b = r.disk.read(p)!!; if (b[6].toInt() == 1) throw OtherFile("locked") else TestArchive(b) }; host(e); e.add(listOf(c)); delay(30 * DAY)
        assertEquals(Why.NOT_A_CBZ, e.of(c).why); assertTrue(s.sent <= zip.size + 5 * 700, "${s.sent} bytes in a month for a file of ${zip.size}")
        s.file = null; r.until(8 * DAY) { r.wrong(e, c) == null } // it was put right there, and nobody had to say so
    }

    @Test fun `a saved chapter stays as it is when its server has another kind of file in its place`() { for (locked in listOf(true, false)) rig { r, s ->
        val c = s.chapter("1", 6, size = 3000); var other = false; val e = engine(r) { if (other && locked) throw OtherFile("locked") else TestArchive(r.disk.read(it)!!) }; host(e); e.add(listOf(c)); r.until(HOUR) { r.wrong(e, c) == null }
        r.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(3); other = true; if (!locked) s.file = others.getValue("RAR") + ByteArray(20_000)
        e.verify(listOf(c.key)); delay(30 * DAY); assertEquals(State.READY, e.of(c).state); assertEquals(6, e.pages(c.key).count { it.path != null && r.world.disk.exists(it.path!!) }); assertEquals(Why.NOT_A_CBZ, e.of(c).why)
    } }

    // ---- Lists of pages

    /** One page of a hundred thousand is as good as another. */
    @Test fun `a list of far too many pages is not written down, and does not hold up the others`() { val w = World(); val phone = Phone(w.ledger); rig(w, Rules(), ledger = phone) { r, _ ->
        val c = r.source.chapter("1", 3); val next = r.source.chapter("2", 3); r.source.before = { if (it == "1") List(100_000) { i -> PageRef("s|1|0|${r.now}", "page $i") } else null }
        val e = r.engine(); host(e); e.add(listOf(c, next)); r.until(HOUR) { r.wrong(e, next) == null }; delay(MINUTE); assertTrue(phone.largest < 100_000, "a row of ${phone.largest} letters"); assertEquals(Why.PAGE_REFUSED, e.of(c).why)
        val n = r.source.asked.size; delay(30 * DAY); assertTrue(r.source.asked.size - n < 10, "asked for the list ${r.source.asked.size - n} times in a month"); assertEquals(emptyList(), r.errors)
    } }

    /** A whole series in one file, which is honest and rare. The app ends while its pages are taken out. */
    @Test fun `a file of eight thousand pages goes on after a restart`() { val w = World(); val phone = Phone(w.ledger); rig(w, ledger = phone) { r, s ->
        val c = s.chapter("1", 8000, size = 40); s.chapters["1"] = MutableList(8000) { FakePage("The name of a series (2019) (Digital)/The name of a series ${it.toString().padStart(5, '0')}.png", Pictures.png(it % 256, 40)) }
        val open = { p: String -> val a = TestArchive(r.disk.read(p)!!); object : Archive by a { override val pages = s.chapters["1"]!!.map { it.name!! } } }
        val e = engine(r, open); val h = host(e); e.add(listOf(c)); r.until(DAY) { w.disk.list("staging/${c.key.id}").size > 7900 }; h.cancelAndJoin(); val n = r.fetched.size
        val again = engine(r, open); host(again); again.start(); assertEquals(State.WANTED, again.chapters.value[c.key]?.state, "the longest row had ${phone.largest} letters"); r.until(DAY) { r.wrong(again, c) == null }; assertEquals(n, r.fetched.size)
    } }

    // ---- Chapters that are here and whole

    /** The server gives its pages other names each time it is asked, as one with a time or a key in them would. The same credits page is in every chapter. */
    @Test fun `new names for the pages each time do not bring a saved chapter again and again`() = rig(rules = Rules()) { r, _ ->
        val s = r.source; val all = (1..6).map { s.chapter("$it", 5) }; for (l in all) s.chapters.getValue(l.chapter)[4].bytes = Pictures.png(5050, 300); val e = r.engine(); host(e)
        s.before = { ch -> s.chapters.getValue(ch).mapIndexed { i, _ -> PageRef("s|$ch|$i|${r.now}", "$i?t=${r.now}") } }
        e.add(all); r.until(DAY) { all.all { e.of(it).state == State.READY } }; val n = r.fetched.size; delay(3 * DAY); assertTrue(r.fetched.size - n < 40, "${r.fetched.size - n} pages in three days after all 30 were here"); assertTrue(all.all { r.wrong(e, it) == null })
    }

    @Test fun `a whole chapter is not given away for a much shorter one`() { for (file in listOf(false, true)) rig { r, shelf ->
        val s = if (file) shelf else r.source; val c = s.chapter("1", 12, size = 2000); val e = r.engine(); host(e); e.add(listOf(c)); r.until(HOUR) { r.wrong(e, c) == null }; val saved = s.chapters.getValue("1").toList()
        // One page goes bad on the phone, and at the server the chapter is now a single picture that says it has been taken down.
        r.world.file(e.pages(c.key)[2].path!!)!!.data = ByteArray(3); s.chapters["1"] = mutableListOf(FakePage("gone", Pictures.png(77, 2000))); e.verify(listOf(c.key)); delay(30 * DAY)
        val now = e.pages(c.key); assertEquals(12, now.size, "$file"); assertEquals(11, now.indices.count { i -> now[i].path?.let { p -> r.disk.read(p) }.contentEquals(saved[i].bytes) }, "$file"); assertEquals(Why.PAGES_GONE, e.of(c).why, "$file"); assertTrue(r.fetched.size < 60, "$file: ${r.fetched.size} requests")
        // When it is back as it was, only what is bad is fetched.
        s.chapters["1"] = saved.toMutableList(); e.retry(listOf(c.key)); r.until(HOUR) { r.wrong(e, c) == null }
    } }

    // ---- What it costs

    /** The page has no end and no length, so the fetcher only gives up after 32 MB. */
    @Test fun `what a useless answer has used counts for the mobile data of the day`() = rig(rules = Rules()) { r, _ ->
        val c = r.source.chapter("1", 5); r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(nextUpOnMobile = true, mobileBytesPerDay = 50L * MB); var used = 0L
        r.line = { g -> delay(1000); g.arrived(32L * MB); used += 32; Reply.No(200, why = "too big") }
        val e = r.engine(); host(e); e.nextUp(listOf(c)); delay(12 * HOUR); assertTrue(used <= 3 * 32, "$used MB, and 50 are allowed"); assertEquals(Why.DAILY_LIMIT, e.of(c).why)
    }

    /** The server says that this page has 900 KB, and closes after 600. The line is fine, and the other pages are here. */
    @Test fun `a page that its server always cuts costs less and less`() = rig(rules = Rules()) { r, _ ->
        val c = r.source.chapter("1", 6); var used = 0L; r.line = { g -> if (g.page == 3) { delay(2000); g.arrived(600_000); used += 600_000; Reply.Line("cut at 600000 of 900000 bytes", 600_000) } else null }
        val e = r.engine(); host(e); e.add(listOf(c)); val days = ArrayList<Long>(); repeat(30) { val was = used; delay(DAY); days += (used - was) / 1000 }
        assertTrue(days.drop(3).max() <= 6000, "KB a day for one page: $days"); r.line = { null }; r.until(DAY + HOUR) { r.wrong(e, c) == null }
    }
}
