package yomu.engine

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import yomu.source.Limits
import yomu.source.PageRef
import yomu.source.Problem
import yomu.source.SourceException
import java.io.IOException
import java.util.stream.IntStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** Saved chapters that get more pages at their source, because it fills them up bit by bit. */
class GrowTest {
    private fun rig(world: World = World(), body: suspend TestScope.(Rig) -> Unit) = runTest(timeout = 5.minutes) { val r = Rig(this, world); body(r); assertEquals(emptyList(), r.errors) }
    private fun TestScope.host(e: Engine): Job = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }
    private suspend fun Rig.until(limit: Long = 7 * DAY, every: Long = 200, done: () -> Boolean) { val end = now + limit; while (!done()) { check(now < end) { "still not after ${limit / 1000} s: ${last?.chapters?.value?.values}" }; delay(every) } }
    private fun Rig.fill(chapter: String, more: Int) { val all = source.chapters.getValue(chapter); repeat(more) { val i = all.size; all += FakePage("$chapter-p$i", Pictures.png("more/$chapter/$i".hashCode())) } }
    private fun Engine.now(l: Label) = chapters.value.getValue(l.key)
    private suspend fun Rig.saved(e: Engine, name: String, pages: Int, named: Boolean = true) = source.chapter(name, pages, named = named).also { e.add(listOf(it)); e.work(MINUTE); assertNull(wrong(e, it)) }
    private fun Rig.isReadable(e: Engine, l: Label, pages: Int, gap: Int = -1) = e.pages(l.key).let { all -> all.size == pages && all.withIndex().all { (i, p) -> i == gap && p.path == null || world.disk.read(p.path!!).contentEquals(source.chapters.getValue(l.chapter)[i].bytes) } }

    /** The source gives all pages of a chapter other names. */
    private fun Rig.rename(chapter: String, to: String) { val all = source.chapters.getValue(chapter); for (i in all.indices) all[i] = FakePage("$to-p$i", all[i].bytes) }
    /** What the app hears about a chapter, apart from its place in the line. */
    private fun Engine.told(l: Label) = now(l).copy(lane = Lane.BULK, place = 0, onMobile = false)
    private fun Engine.missing(l: Label) = pages(l.key).withIndex().filter { it.value.path == null }.map { it.index }
    /** Three chapters have the same picture. The newest one has it twice, and is about to ask for the first of the two again, to see whether it is a "not available". */
    private suspend fun Rig.suspected(e: Engine, picture: ByteArray): Label {
        for (name in listOf("2", "3")) { val c = source.chapter(name, 3); source.chapters.getValue(name)[1].bytes = picture; e.add(listOf(c)) }
        e.work(MINUTE); val c = source.chapter("1", 6); for (i in listOf(2, 4)) source.chapters.getValue("1")[i].bytes = picture
        source.before = { if (e.chapters.value[c.key]?.state == State.READY) throw IOException("no route") else null }
        e.add(listOf(c)); e.work(MINUTE); source.before = { null }; assertEquals(State.READY to 1, e.now(c).run { state to toFix }); return c
    }

    @Test fun `a chapter that is filled up stays whole until the longer one is here, and only its new pages are fetched`() = rig { r ->
        val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 3); r.bytesPerSecond = 200; host(e)
        e.grow(c, 8, "v2"); r.until { r.fetched.size == 7 }
        assertEquals(State.READY, e.now(c).state); assertTrue(e.now(c).toFix > 0); assertTrue(r.isReadable(e, c, 5))
        r.until { r.wrong(e, c) == null }
        assertEquals(listOf("1/5", "1/6", "1/7"), r.fetched.drop(5).map { it.what }); assertEquals(8, e.now(c).total)
        assertEquals(9, r.world.disk.list("library/${c.key.id}").size); assertEquals(emptyList(), r.world.disk.list("staging"))
    }

    @Test fun `pages without a name, or of another size, or damaged here, are fetched again`() = rig { r ->
        val e = r.engine(); val plain = r.saved(e, "1", 3, named = false); val c = r.saved(e, "2", 4); r.fetched.clear()
        val f = r.world.file(e.pages(c.key)[1].path!!)!!; f.data = f.data.copyOf().also { it[60] = (it[60] + 1).toByte() }
        val other = Pictures.png(77, 1500); r.source.chapters.getValue("2")[2] = FakePage("2-p2", other) { copy(bytes = other.size.toLong()) }
        r.source.chapters.getValue("1") += FakePage(null, Pictures.png(78)); r.fill("2", 1)
        e.grow(plain, 4, "v2"); e.grow(c, 5, "v2"); e.work(DAY)
        assertNull(r.wrong(e, plain)); assertNull(r.wrong(e, c))
        assertEquals(listOf("1/3", "1/0", "1/1", "1/2", "2/4", "2/1", "2/2"), r.fetched.map { it.what })
    }

    @Test fun `a source that promises more than it has is asked once for each version of its list`() = rig { r ->
        var e = r.engine(); val c = r.saved(e, "1", 5); val before = e.pages(c.key); r.source.asked.clear(); r.fetched.clear()
        suspend fun grow(mark: String?) { e.grow(c, 8, mark); e.work(DAY) }
        grow("v2"); assertEquals(1, r.source.asked.size)
        grow("v2"); e = r.engine(); grow("v2"); assertEquals(1, r.source.asked.size)
        grow("v3"); assertEquals(2, r.source.asked.size); assertEquals(emptyList(), r.fetched)
        assertNull(r.wrong(e, c)); assertEquals(before, e.pages(c.key))
    }

    @Test fun `new pages that cannot be had are given up, and what is saved stays`() = rig { r ->
        val e = r.engine(); val c = r.saved(e, "1", 5); val before = e.pages(c.key); r.fill("1", 3); host(e)
        for (answer in listOf(404, 500)) {
            r.line = { if (it.page >= 5) Reply.No(answer) else null }
            e.grow(c, 8, "$answer"); r.until { e.now(c).toFix == 0 }
            assertEquals(before, e.pages(c.key)); assertTrue(r.isReadable(e, c, 5)); val n = r.fetched.size + r.source.asked.size
            e.grow(c, 8, "$answer"); delay(10 * DAY); assertEquals(n, r.fetched.size + r.source.asked.size)
        }
    }

    @Test fun `one lost page does not keep the others away`() = rig { r ->
        val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 3); host(e); r.line = { if (it.page == 6) Reply.No(404) else null }
        e.grow(c, 8, "v2"); r.until { e.now(c).toFix == 0 }
        assertEquals(listOf(6), e.pages(c.key).withIndex().filter { it.value.path == null }.map { it.index }); assertEquals(8 to 1, e.now(c).run { total to gaps })
        // It is known that this one is missing, so the same number of pages is nothing new.
        val n = r.source.asked.size; e.grow(c, 8, "v3"); delay(DAY); assertEquals(n, r.source.asked.size)
    }

    @Test fun `a longer version in which a saved page is gone, refused or broken does not take its place`() = rig { r ->
        val e = r.engine(); host(e)
        for ((name, answer) in listOf<Pair<String, (ByteArray) -> Reply>>("1" to { _ -> Reply.No(404) }, "2" to { _ -> Reply.No(500) }, "3" to { b -> Reply.Body(b.copyOf(500)) })) {
            r.line = { null }; val c = r.saved(e, name, 6); val told = e.told(c); val before = e.pages(c.key); r.rename(name, "new"); r.fill(name, 3)
            r.line = { if (it.chapter == name && it.page == 2) answer(r.source.chapters.getValue(name)[2].bytes) else null }
            e.grow(c, 9, "v2"); r.until(every = MINUTE) { e.now(c).toFix == 0 }
            assertEquals(before, e.pages(c.key), name); assertTrue(r.isReadable(e, c, 6), name); assertEquals(told, e.told(c))
            r.line = { null }; e.grow(c, 9, "v3"); r.until(HOUR) { r.wrong(e, c) == null } // new names alone are no reason
        }
    }

    @Test fun `a longer list without the saved pages, or with one picture in all places, changes nothing`() = rig { r ->
        val e = r.engine(); val all = r.source.chapters; val none = Pictures.png(404)
        val dropped = r.saved(e, "1", 6); val plain = r.saved(e, "2", 5, named = false); val moved = r.saved(e, "3", 5); val front = r.saved(e, "4", 5); val three = listOf(dropped, plain, moved); val before = three.map { e.pages(it.key) }
        all.getValue("1").let { l -> repeat(2) { l.removeAt(0) }; repeat(5) { l += FakePage("new-$it", Pictures.png(500 + it)) } }
        all["2"] = MutableList(8) { FakePage(null, none) }; all["3"] = MutableList(8) { FakePage(if (it in 1..5) "3-p${it - 1}" else "new-$it", none) }
        all.getValue("4").add(0, FakePage("cover", Pictures.png(600))); r.line = { if (it.what == "4/3") Reply.No(404) else null }
        for (c in three + front) e.grow(c, all.getValue(c.chapter).size, "v2"); e.work(DAY)
        assertEquals(before, three.map { e.pages(it.key) }); assertTrue(before.flatten().all { r.world.disk.exists(it.path!!) }); assertTrue(three.all { e.now(it).toFix == 0 })
        assertNull(r.wrong(e, front)) // one in front is fine, because all others are still there, also the one that only this phone has now
    }

    @Test fun `a saved page that cannot be read for a moment is not fetched again`() = runTest(timeout = 5.minutes) {
        val world = World(); val disk = Hooked(world.disk); val r = Rig(this, world, disk = disk); val e = r.engine(); val c = r.saved(e, "1", 5); val path = e.pages(c.key)[3].path!!
        var fails = 1; disk.before = { op, p -> if (op == "read" && p == path && fails-- > 0) throw IOException("a bad spot") }
        r.fill("1", 2); r.line = { if (it.page < 5) Reply.Body(Pictures.png(404)) else null }; e.grow(c, 7, "v2"); e.work(DAY); assertNull(r.wrong(e, c)); assertTrue(fails < 0)
    }

    @Test fun `a broken page may be a whole one in the longer version`() = rig { r ->
        val e = r.engine(); val c = r.source.chapter("1", 5); val page = r.source.chapters.getValue("1")[3]; val whole = page.bytes; page.bytes = whole.copyOf(500)
        e.add(listOf(c)); e.work(3 * DAY); assertEquals(State.READY to 1, e.now(c).run { state to flawed })
        // But not if nothing has come for it, and only another page stands where it was.
        val before = e.pages(c.key); r.rename("1", "new"); r.source.chapters.getValue("1").add(0, FakePage("cover", Pictures.png(600))); r.fill("1", 2); r.line = { if (it.page == 4) Reply.No(404) else null }
        e.grow(c, 8, "v2"); e.work(DAY); assertEquals(0, e.now(c).toFix); assertEquals(before, e.pages(c.key))
        r.source.chapters.getValue("1").let { it.removeAt(0); it[3].bytes = whole }; r.line = { null }; e.grow(c, 7, "v3"); e.work(DAY); assertNull(r.wrong(e, c)); assertEquals(0, e.now(c).flawed)
    }

    @Test fun `a picture under suspicion is not copied, but fetched again in all of its places`() {
        for (isRenamed in listOf(false, true)) rig { r ->
            val e = r.engine(); val none = Pictures.png(404); val c = r.suspected(e, none)
            for (i in listOf(2, 4)) r.source.chapters.getValue("1")[i].bytes = Pictures.png(700 + i); if (isRenamed) r.rename("1", "new")
            r.fill("1", 3); r.fetched.clear(); e.grow(c, 9, "v2"); e.work(DAY)
            assertNull(r.wrong(e, c)); assertEquals(1, r.fetched.count { it.what == "1/4" }); assertNotEquals("real", r.world.ledger.all()["n/repeat/${sha256(none)}"])
        }
    }

    @Test fun `a chapter with nothing but a suspicion is left alone when its longer version is given up`() = rig { r ->
        val e = r.engine(); val c = r.suspected(e, Pictures.png(404)); val before = e.pages(c.key)
        r.source.chapters.getValue("1").let { l -> repeat(2) { l.removeAt(0) }; repeat(5) { l += FakePage("new-$it", Pictures.png(500 + it)) } }
        e.grow(c, 9, "v2"); e.work(DAY); assertEquals(0, e.now(c).toFix); assertEquals(before, e.pages(c.key))
    }

    @Test fun `a source that refuses everything is not asked for ever`() {
        for ((count, isList, restarts) in listOf(Triple(1, true, 0), Triple(1, false, 3), Triple(2, true, 3), Triple(2, false, 0))) rig { r -> // two of them fail in turn
            var e = r.engine(); val all = (1..count).map { r.saved(e, "$it", 5) }; val before = all.map { e.pages(it.key) }; val what = "$count, $isList, $restarts"
            if (isList) r.source.before = { throw SourceException(Problem.BROKEN, "no list") } else { for (c in all) r.fill(c.chapter, 60); r.line = { if (it.page >= 5) Reply.No(500) else null } }
            for (c in all) e.grow(c, 65, "v2"); var h = host(e)
            repeat(restarts) { delay(5 * HOUR); h.cancelAndJoin(); e = r.engine(); e.start(); h = host(e) }
            assertTrue(all.all { e.now(it).toFix == 1 }, what); r.until(every = MINUTE) { all.all { e.now(it).toFix == 0 } }
            assertEquals(before, all.map { e.pages(it.key) }, what); val n = r.fetched.size + r.source.asked.size
            for (c in all) e.grow(c, 65, "v2"); delay(3 * DAY); assertEquals(n, r.fetched.size + r.source.asked.size, what)
        }
    }

    @Test fun `one refused page does not keep the others away for ever`() = rig { r ->
        val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 3); host(e); var isRefused = true; r.line = { if (isRefused && it.page == 6) Reply.No(500) else null }
        e.grow(c, 8, "v2"); delay(DAY); assertEquals(5, e.pages(c.key).size); r.until(every = MINUTE) { e.now(c).toFix == 0 }
        assertEquals(listOf(6), e.missing(c)); assertEquals(8 to 1, e.now(c).run { total to gaps })
        // It is missing here already, so the next ones don't wait for it. But it is asked for again.
        r.fill("1", 1); e.grow(c, 9, "v3"); r.until(HOUR) { e.now(c).toFix == 0 }; assertEquals(listOf(6), e.missing(c)); assertEquals(9, e.now(c).total)
        isRefused = false; r.fill("1", 1); e.grow(c, 10, "v4"); r.until(HOUR) { r.wrong(e, c) == null }
    }

    @Test fun `one refused page does not keep the others away if the source adds more every day, also with new names each time`() {
        for (isRenamed in listOf(false, true)) rig { r ->
            val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 2); host(e); r.line = { if (it.page == 6) Reply.No(500) else null }
            suspend fun add(mark: Int) { r.fill("1", 1); if (isRenamed) r.rename("1", "v$mark"); e.grow(c, 7 + mark, "$mark") }
            for (day in 1..5) { add(day); delay(DAY) }
            assertTrue(e.pages(c.key).size >= 10, "${e.now(c)}"); assertEquals(listOf(6), e.missing(c))
            // Now it is known, so the next one does not wait for it at all.
            add(6); r.until(HOUR) { e.now(c).toFix == 0 }; assertEquals(13 to listOf(6), e.now(c).total to e.missing(c))
        }
    }

    @Test fun `a new page that was refused before gets its second look when it is said to be gone`() {
        for (refused in listOf(MINUTE, 2 * HOUR)) rig { r ->
            val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 3); host(e); var status = 500; r.line = { if (it.page == 6 && status > 0) Reply.No(status) else null }
            e.grow(c, 8, "v2"); delay(refused); r.until(MINUTE) { e.now(c).why == Why.PAGE_REFUSED }; status = 404
            r.until(DAY) { e.now(c).why == Why.PAGES_GONE }; status = 0; r.until(DAY) { r.wrong(e, c) == null }
        }
    }

    @Test fun `a page that is damaged here does not become a gap because it is refused`() = rig { r ->
        val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 2); r.world.file(e.pages(c.key)[1].path!!)!!.let { it.data = it.data.copyOf(100) }
        r.line = { if (it.page == 1) Reply.No(500) else null }; e.verify(listOf(c.key)); e.grow(c, 7, "v2"); host(e)
        delay(6 * DAY); assertEquals(emptyList(), e.missing(c)); assertTrue(e.now(c).toFix > 0); r.line = { null }; r.until { r.wrong(e, c) == null }
    }

    @Test fun `a bad line does not end it, but a page that the server itself cuts does not hold it up`() = rig { r ->
        val e = r.engine(); val c = r.saved(e, "1", 5); val d = r.saved(e, "2", 5); r.fill("1", 3); r.fill("2", 1); host(e); var n = 0L; var isAllowed = false; var wasRefused = false
        r.source.before = { if (isAllowed) null else { isAllowed = true; throw SourceException(Problem.NOT_ALLOWED, "not now") } } // it has waited a whole day before the line went bad
        r.line = { if (it.chapter == "2" && !wasRefused) { wasRefused = true; Reply.No(500) } else Reply.Line("cut", 100 + n++ % 700) } // refused once and cut ever since is not refused
        e.grow(c, 8, "v2"); e.grow(d, 6, "v2"); delay(5 * DAY); assertEquals(1 to 1, e.now(c).toFix to e.now(d).toFix)
        n = 0; r.line = { if (it.page == 6) Reply.Line("cut", 300) else if (it.what == "1/5" && n++ < 6) Reply.No(500) else null }; r.until(every = MINUTE) { e.now(c).toFix == 0 }; assertEquals(8 to listOf(6), e.now(c).total to e.missing(c)); assertNull(r.wrong(e, d))
    }

    @Test fun `a saved page that could not be read for a moment is not given away for a hole`() {
        for (isListed in listOf(true, false)) runTest(timeout = 5.minutes) { // the source refuses it, or does not have it any more
            val world = World(); val disk = Hooked(world.disk); val r = Rig(this, world, disk = disk); var e = r.engine(); val c = r.saved(e, "1", 6); val before = e.pages(c.key)
            var fails = 1; disk.before = { op, p -> if (op == "read" && p == before[2].path && fails-- > 0) throw IOException("a bad spot") }
            r.net.value = Net(false); r.boot++; e = r.engine(); e.start(); host(e); r.until(HOUR) { e.now(c).toFix == 1 } // it is read back after a restart of the phone
            r.rename("1", "new"); r.fill("1", 3); if (isListed) r.line = { if (it.page == 2) Reply.No(404) else null } else r.source.chapters.getValue("1").removeAt(2)
            e.grow(c, r.source.chapters.getValue("1").size, "v2"); r.net.value = Net(true); delay(5 * DAY)
            assertEquals(before, e.pages(c.key)); assertTrue(before.all { world.disk.exists(it.path!!) }); assertEquals(0, e.now(c).toFix); assertEquals(emptyList(), r.errors)
        }
        // If its name is the same, it is not missing at all.
        runTest(timeout = 5.minutes) {
            val world = World(); val disk = Hooked(world.disk); val r = Rig(this, world, disk = disk); var e = r.engine(); val c = r.saved(e, "1", 6); val path = e.pages(c.key)[2].path
            var fails = 1; disk.before = { op, p -> if (op == "read" && p == path && fails-- > 0) throw IOException("a bad spot") }
            r.boot++; r.line = { if (it.page == 2) Reply.No(500) else null }; e = r.engine(); e.start(); r.fill("1", 3); e.grow(c, 9, "v2"); host(e); r.until(DAY) { r.wrong(e, c) == null }; assertTrue(fails < 0)
        }
    }

    @Test fun `a gap that is known says nothing about another page that stands there now`() = rig { r ->
        val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 3); host(e); r.line = { if (it.page == 6) Reply.No(500) else null }
        e.grow(c, 8, "v2"); r.until(every = MINUTE) { e.now(c).toFix == 0 }; assertEquals(listOf(6), e.missing(c))
        r.source.chapters.getValue("1").add(0, FakePage("cover", Pictures.png(600))); r.rename("1", "new"); var n = 0; r.line = { if (it.page == 6 && n++ < 6) Reply.No(500) else null }
        e.grow(c, 9, "v3"); r.until { r.wrong(e, c) == null }
    }

    @Test fun `a page that is refused for a moment does not become a gap, however long others have been`() = rig { r ->
        val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 2); host(e); var n = 0; r.line = { if (it.page == 6 || it.page == 7 && n++ < 3) Reply.No(500) else null }
        e.grow(c, 7, "v2"); delay(40 * HOUR); r.fill("1", 1); e.grow(c, 8, "v3"); r.until(every = MINUTE) { e.now(c).toFix == 0 }
        assertEquals(8 to listOf(6), e.now(c).total to e.missing(c))
        // The same if the list has cost a day already.
        val d = r.saved(e, "2", 5); r.fill("2", 1); var isAllowed = false; r.source.before = { if (isAllowed) null else { isAllowed = true; throw SourceException(Problem.NOT_ALLOWED, "not now") } }
        n = 0; r.line = { if (n++ < 3) Reply.No(500) else null }; e.grow(d, 6, "v2"); r.until { r.wrong(e, d) == null }
        // One that only the line has kept away doesn't become one either if there is no list for days after that.
        val f = r.saved(e, "3", 5); r.fill("3", 2); n = 0; r.line = { if (it.what == "3/6") Reply.Line("cut", 100L + n++ % 700) else null }; r.source.before = { if (n > 0) throw SourceException(Problem.GONE, "no such chapter") else null }
        e.grow(f, 7, "v2"); r.until(every = MINUTE) { e.now(f).toFix == 0 }; assertTrue(n > 0); assertTrue(r.isReadable(e, f, 5))
    }

    @Test fun `a page that has been refused for days is not waited for again if the list changes at the last look`() = rig { r ->
        val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 2); host(e); r.line = { if (it.page == 6) Reply.No(500) else null }
        e.grow(c, 7, "v2"); delay(40 * HOUR); r.fill("1", 1); e.grow(c, 8, "v3")
        r.source.before = { if (r.fetched.any { it.page == 7 } && r.source.chapters.getValue("1").size == 8) { r.fill("1", 1); r.rename("1", "new") }; null }
        r.until(30 * HOUR, MINUTE) { e.now(c).toFix == 0 }; assertEquals(9 to listOf(6), e.now(c).total to e.missing(c))
    }

    @Test fun `a list that was refused at the last look says nothing about the next longer version`() = rig { r ->
        val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 2); host(e); var n = 0; r.source.before = { if (n++ > 0) throw SourceException(Problem.BROKEN, "no list") else null }
        e.grow(c, 7, "v2"); delay(50 * MINUTE); assertEquals(5, e.pages(c.key).size); r.until(DAY) { r.wrong(e, c) == null }; assertTrue(n > 6); delay(3 * DAY)
        n = 0; r.source.before = { if (n++ < 6) throw SourceException(Problem.BROKEN, "no list") else null }; r.fill("1", 1); e.grow(c, 8, "v3"); r.until(DAY) { r.wrong(e, c) == null }
    }

    @Test fun `a page that the line keeps away does not become a gap because it was refused long ago`() {
        rig { r -> // cut, while another one is refused
            val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 2); host(e); var n = 0L; r.line = { if (it.page == 6 || it.page == 5 && n++ == 0L) Reply.No(500) else if (it.page == 5) Reply.Line("cut", 100 + n % 700) else null }
            e.grow(c, 7, "v2"); delay(5 * DAY); assertEquals(5 to 1, e.pages(c.key).size to e.now(c).toFix)
            r.line = { if (it.page == 6) Reply.No(500) else null }; r.until(every = MINUTE) { e.now(c).toFix == 0 }; assertEquals(7 to listOf(6), e.now(c).total to e.missing(c))
        }
        rig { r -> // no answer at all, while other chapters get theirs
            val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 2); host(e); var n = 0; r.line = { if (it.page != 5) null else if (n++ == 0) Reply.No(500) else Reply.Line("nothing") }
            r.source.before = { if (it == "1" && n > 0) throw IOException("no route") else null } // not even its list, so it may still be the line
            e.grow(c, 7, "v2"); repeat(60) { delay(2 * HOUR); e.add(listOf(r.source.chapter("n$it", 3))) }
            assertEquals(5 to 1, e.pages(c.key).size to e.now(c).toFix); r.line = { null }; r.source.before = { null }; r.until { r.wrong(e, c) == null }
        }
    }

    @Test fun `a page that never gets any answer is not asked for for ever, and holds nobody up`() {
        for (isAlone in listOf(true, false)) rig { r ->
            val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 3); r.line = { if (it.page == 6 && it.chapter == "1") Reply.Line("nothing") else null }
            if (!isAlone) backgroundScope.launch { var n = 0; while (true) { delay(5 * HOUR); e.add(listOf(r.source.chapter("n${n++}", 3))) } }
            r.fetched.clear(); e.grow(c, 8, "v2"); host(e); r.until(every = MINUTE) { e.now(c).toFix == 0 }; assertEquals(8 to listOf(6), e.now(c).total to e.missing(c))
            fun asked() = r.fetched.count { it.chapter == "1" }
            val n = asked(); assertTrue(n < 250, "$n"); delay(3 * DAY); assertEquals(n, asked())
        }
    }

    @Test fun `pages that the server always cuts are not asked for for ever, and hold nobody up`() {
        for ((cut, count, isMoving) in listOf(Triple(5..6, 8, false), Triple(6..6, 8, true), Triple(5..6, 8, true), Triple(5..11, 13, false))) rig { r ->
            val s = r.add("one", Limits(100.0, 1)); val c = s.chapter("1", 5); val e = r.engine(); e.add(listOf(c)); e.work(MINUTE); val what = "$cut, $isMoving"
            val all = s.chapters.getValue("1"); while (all.size < count) all += FakePage("1-p${all.size}", Pictures.png(900 + all.size)); r.line = { if (it.page in cut) Reply.Line("cut", 300) else null }
            if (isMoving) backgroundScope.launch { while (true) { delay(DAY - HOUR); r.net.value = Net(true, wifi = false); delay(HOUR); r.net.value = Net(true) } } // somebody leaves home each day
            r.fetched.clear(); e.grow(c, count, "v2"); host(e); r.until(every = MINUTE) { e.now(c).toFix == 0 }
            if (cut.count() > 3) assertEquals(5, e.pages(c.key).size, what) else assertEquals(count to cut.toList(), e.now(c).total to e.missing(c), what)
            val n = r.fetched.size + s.asked.size; assertTrue(n < 250, "$what: $n"); delay(3 * DAY); assertEquals(n, r.fetched.size + s.asked.size, what)
        }
    }

    @Test fun `a broken page that is the same each time is taken as it is, also with new names every day`() {
        for (isRenamed in listOf(false, true)) rig { r ->
            val e = r.engine(); val c = r.source.chapter("1", 5); val page = r.source.chapters.getValue("1")[3]; page.bytes = page.bytes.copyOf(500)
            e.add(listOf(c)); e.work(3 * DAY); assertEquals(State.READY to 1, e.now(c).run { state to flawed }); host(e)
            for ((day, wait) in listOf(1 to 20, 2 to 24, 3 to 6)) { r.fill("1", 1); if (isRenamed) r.rename("1", "v$day"); e.grow(c, 5 + day, "$day"); delay(wait * HOUR) }
            r.until(3 * DAY) { e.now(c).toFix == 0 }; assertEquals(Triple(8, 1, emptyList<Int>()), e.now(c).run { Triple(total, flawed, e.missing(c)) })
        }
    }

    @Test fun `a picture under suspicion is not called real if another of its places has a new one`() = rig { r ->
        val e = r.engine(); val none = Pictures.png(404); val c = r.suspected(e, none); r.source.chapters.getValue("1")[2].bytes = Pictures.png(702)
        r.fill("1", 3); e.grow(c, 9, "v2"); e.work(DAY); assertEquals(9, e.now(c).total); assertNotEquals("real", r.world.ledger.all()["n/repeat/${sha256(none)}"])
        r.source.chapters.getValue("1")[4].bytes = Pictures.png(704); r.fill("1", 1); e.grow(c, 10, "v3"); e.work(DAY); assertNull(r.wrong(e, c))
    }

    @Test fun `a picture under suspicion is not called real if its page could not be fetched again`() = rig { r ->
        val e = r.engine(); val none = Pictures.png(404); val c = r.suspected(e, none); r.source.chapters.getValue("1")[2].bytes = Pictures.png(702)
        r.line = { if (it.what == "1/4") Reply.No(500) else null }; r.fill("1", 3); e.grow(c, 9, "v2"); e.work(3 * DAY)
        assertEquals(9 to 0, e.now(c).run { total to toFix }); assertEquals(emptyList(), e.missing(c)); assertNotEquals("real", r.world.ledger.all()["n/repeat/${sha256(none)}"])
        r.source.chapters.getValue("1")[4].bytes = Pictures.png(704); r.line = { null }; r.fill("1", 1); e.grow(c, 10, "v3"); e.work(DAY); assertNull(r.wrong(e, c))
    }

    @Test fun `a page that is damaged here does not become a gap either if the disk fails when that is decided`() {
        for (k in 1..10) runTest(timeout = 5.minutes) {
            val world = World(); val disk = Hooked(world.disk); val r = Rig(this, world, disk = disk); val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 2); world.file(e.pages(c.key)[1].path!!)!!.let { it.data = it.data.copyOf(100) }
            r.line = { if (it.page == 1) Reply.No(500) else null }; e.verify(listOf(c.key)); e.grow(c, 7, "v2")
            var left = k; disk.before = { op, p -> if (op == "read" && p.endsWith(Store.MANIFEST) && r.now > 2 * DAY && --left == 0) throw IOException("a bad spot") }
            host(e); delay(6 * DAY); disk.before = { _, _ -> }; assertEquals(emptyList(), e.missing(c), "$k"); r.line = { null }; r.until { r.wrong(e, c) == null }; assertEquals(emptyList(), r.errors)
        }
    }

    @Test fun `what a save that failed halfway has left behind goes when the longer version is not wanted`() {
        for (seed in 0..19) for (isSwapped in listOf(false, true)) runTest(timeout = 5.minutes) {
            val world = World(Random(seed)); val disk = Hooked(world.disk); val r = Rig(this, world, disk = disk); var e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 3); val lib = "library/${c.key.id}"
            var isNew = false; var hasFailed = false
            disk.before = { op, p -> if (op == "rename" && p == "$lib/${Store.MANIFEST}") isNew = true; if (if (isSwapped) isNew && !hasFailed && op == "syncDir" && p == lib else !hasFailed && op == "sync" && p.startsWith(lib)) { hasFailed = true; throw IOException("a bad moment") } }
            val h = host(e); e.grow(c, 8, "v2"); r.until(HOUR) { hasFailed }; e.stay(listOf(c.key)); delay(HOUR); val pages = if (isSwapped) 8 else 5
            assertEquals(pages to 0, e.now(c).run { total to toFix }); assertTrue(r.isReadable(e, c, pages)); assertEquals(pages + 1, world.disk.list(lib).size); assertEquals(emptyList(), world.disk.list("staging"))
            h.cancelAndJoin(); world.crash(Loss.POWER); r.boot++; e = r.engine(); e.start(); assertTrue(r.isReadable(e, c, pages), "$seed"); assertEquals(emptyList(), r.errors)
        }
    }

    @Test fun `whatever a source does instead of giving more, it is over some day`() {
        val odd = listOf<Pair<String, (Rig) -> Unit>>(
            "not allowed" to { r -> r.source.before = { throw SourceException(Problem.NOT_ALLOWED, "no") } }, "gone" to { r -> r.source.before = { throw SourceException(Problem.GONE, "no such chapter") } },
            "nothing" to { r -> r.source.before = { emptyList() } }, "far too much" to { r -> r.source.before = { List(10_001) { PageRef("s|1|$it|0", null) } } }, "no page" to { r -> r.line = { if (it.page >= 5) Reply.No(404) else null } },
            "broken each time in another way" to { r -> var n = 0; r.line = { if (it.page >= 5) Reply.Body(Pictures.png(n++, 40).also { b -> b[60] = (b[60] + 1).toByte() }) else null } },
        )
        for ((what, begin) in odd) rig { r ->
            val e = r.engine(); val c = r.saved(e, "1", 5); val before = e.pages(c.key); r.fill("1", 5); begin(r); host(e); e.grow(c, 10, "v2"); r.until(20 * DAY, MINUTE) { e.now(c).toFix == 0 }
            assertEquals(before, e.pages(c.key), what); val n = r.fetched.size + r.source.asked.size; delay(3 * DAY); assertEquals(n, r.fetched.size + r.source.asked.size, what)
        }
        // But a chapter that is said to be gone for the first time gets its second look, also if it has been refused for hours.
        rig { r ->
            val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 2); host(e); var problem: Problem? = Problem.BROKEN; r.source.before = { problem?.let { throw SourceException(it, "no list") } }
            e.grow(c, 7, "v2"); delay(5 * HOUR); problem = Problem.GONE; r.until(DAY) { e.now(c).why == Why.PAGES_GONE }; problem = null; r.until(DAY) { r.wrong(e, c) == null }
        }
    }

    @Test fun `a yes to mobile data was for the pages that a chapter had then`() = rig { r ->
        val e = r.engine(); val c = r.source.chapter("1", 5); e.add(listOf(c), onMobile = true); e.work(MINUTE); assertNull(r.wrong(e, c)); r.fetched.clear()
        r.world.file(e.pages(c.key)[1].path!!)!!.let { it.data = it.data.copyOf(100) }; e.verify(listOf(c.key)); r.net.value = Net(true, metered = true, wifi = false)
        r.fill("1", 40); e.grow(c, 45, "v2"); host(e); delay(HOUR); assertEquals(emptyList(), r.fetched); assertEquals(Why.NEEDS_WIFI, e.now(c).why)
        e.open(c); delay(HOUR); assertEquals(emptyList(), r.fetched); r.net.value = Net(true); r.until { r.wrong(e, c) == null }
    }

    @Test fun `the numbers are those of the longer version while it comes, and those of what is here before and after`() = rig { r ->
        val e = r.engine(); val c = r.saved(e, "1", 6); val told = e.told(c); assertEquals(6 to 6, told.done to told.total); r.fill("1", 4)
        e.grow(c, 10, "v2"); assertEquals(told, e.told(c).copy(toFix = 0)); r.line = { if (it.page == 7) awaitCancellation() else null }; host(e); r.until(MINUTE) { e.now(c).done == 9 }
        assertEquals(10 to r.source.chapters.getValue("1").withIndex().sumOf { (i, p) -> if (i == 7) 0L else p.bytes.size.toLong() }, e.now(c).run { total to bytes }); assertEquals(6, e.pages(c.key).size)
        e.stay(listOf(c.key)); assertEquals(told, e.told(c)); r.line = { null }; e.grow(c, 10, "v3"); r.until(HOUR) { r.wrong(e, c) == null }; assertEquals(10 to 10, e.now(c).run { done to total })
        // The list of a repair that waits is the old one.
        val d = r.saved(e, "2", 6); r.world.file(e.pages(d.key)[1].path!!)!!.let { it.data = it.data.copyOf(100) }; r.line = { if (it.chapter == "2") Reply.No(500) else null }
        e.verify(listOf(d.key)); r.until(HOUR) { e.now(d).why == Why.PAGE_REFUSED }; r.fill("2", 2); e.grow(d, 8, "v2"); assertEquals(6 to 6, e.now(d).run { done to total })
    }

    @Test fun `it goes on after a restart, and with what has come in the meantime`() = rig { r ->
        var e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 4); r.bytesPerSecond = 200; r.fetched.clear()
        e.grow(c, 9, "v2"); val h = host(e); r.until { r.fetched.size >= 3 }; h.cancelAndJoin()
        r.fill("1", 1); e = r.engine(); e.start(); assertEquals(1, e.now(c).toFix); assertTrue(r.isReadable(e, c, 5))
        e.grow(c, 10, "v3"); e.work(DAY); assertNull(r.wrong(e, c)); assertEquals(10, e.now(c).total)
        assertTrue(r.fetched.groupingBy { it.what }.eachCount().filter { it.value > 1 }.size <= 2, "${r.fetched.map { it.what }}"); assertTrue(r.fetched.all { it.page >= 5 })
    }

    @Test fun `new pages wait for wi-fi and for their turn, also while somebody has the chapter open`() = rig { r ->
        val e = r.engine(); val c = r.saved(e, "1", 5); r.fill("1", 2); r.fetched.clear(); r.net.value = Net(true, metered = true, wifi = false); host(e)
        val next = r.source.chapter("2", 3); e.add(listOf(next)); e.grow(c, 7, "v2"); e.open(c); delay(HOUR)
        assertEquals(emptyList(), r.fetched); assertEquals(Why.NEEDS_WIFI, e.now(c).why); val shown = e.pages(c.key).map { it.path!! }
        r.net.value = Net(true); r.until { r.wrong(e, c) == null }; assertEquals(listOf("2", "1"), r.fetched.map { it.chapter }.distinct())
        assertTrue(shown.all(r.world.disk::exists), "whoever has it open can still see all of it"); assertNotEquals(shown, e.pages(c.key).take(5).map { it.path!! })
        e.close(c.key); assertTrue(shown.none(r.world.disk::exists)); assertTrue(r.isReadable(e, c, 7))
    }

    @Test fun `a chapter that came as one file stays as it is`() = rig { r ->
        val s = r.shelf("home"); val c = s.chapter("1", 5); val e = r.engine(); e.add(listOf(c)); e.work(DAY); assertNull(r.wrong(e, c)); val sent = s.sent; val before = e.pages(c.key)
        e.grow(c, 8, "v2"); e.work(DAY); assertEquals(sent, s.sent); assertEquals(before, e.pages(c.key)); assertEquals(0, e.now(c).toFix)
    }

    @Test fun `on a bad line, with restarts and a source that goes on growing, what is saved can be read at every moment`() {
        IntStream.range(0, 40).parallel().forEach { seed -> rig { r ->
            val rnd = Random(seed); var e = r.engine(); val all = (1..3).map { r.saved(e, "$it", 3 + it, named = it > 1) }; var h = host(e); var bad = true; var mark = 0
            r.line = { if (!bad) null else when (rnd.nextInt(10)) { 0, 1 -> Reply.No(listOf(403, 500, 503).random(rnd)); 2, 3 -> { delay(rnd.nextLong(20_000)); Reply.Line("cut", rnd.nextLong(2) * 500) }; else -> null } }
            r.source.before = { if (bad && rnd.nextInt(5) == 0) throw IOException("no route") else null }
            suspend fun look() { mark++; for (c in all) e.grow(c, r.source.chapters.getValue(c.chapter).size, "$mark") }
            repeat(40) {
                val c = all.random(rnd)
                when (rnd.nextInt(6)) {
                    0, 1 -> { r.source.chapters.getValue(c.chapter).let { it += FakePage(if (c == all[0]) null else "${c.chapter}-p${it.size}", Pictures.png(rnd.nextInt())) }; if (rnd.nextBoolean()) look() }
                    2 -> { h.cancelAndJoin(); e = r.engine(); e.start(); h = host(e) }
                    3 -> e.open(c)
                    4 -> e.close(c.key)
                    else -> { look(); delay(rnd.nextLong(DAY)) }
                }
                delay(rnd.nextLong(MINUTE))
                for (l in all) e.pages(l.key).size.let { assertTrue(it >= 4 && r.isReadable(e, l, it), "$seed: ${e.now(l)}") }
            }
            bad = false; look(); r.until { all.all { r.wrong(e, it) == null } }
        } }
    }

    /** Null if it lived to the end, or else what is wrong after it died at step [k]: an empty text if nothing is. */
    private fun trial(k: Int, loss: Loss, seed: Int, gap: Int = -1): String? {
        var died = false; var problem = ""
        runTest(timeout = 2.minutes) {
            val world = World(Random(seed), loss != Loss.POWER_LYING_DISK); val r = Rig(this, world); val first = r.engine(); val c = r.saved(first, "1", 4)
            r.fill("1", 2); val patience = if (gap < 0) 2 * MINUTE else 25 * HOUR
            if (gap >= 0) { r.line = { if (it.page == gap) Reply.No(500) else null }; val h = host(first); first.grow(c, 6, "v2"); delay(54 * HOUR); h.cancelAndJoin() } // about to give up that page
            world.steps = 0; world.killAt = k
            val run = launch { try { val e = r.engine(); e.grow(c, 6, "v2"); e.work(patience) } catch (x: Exception) { if (!world.dead) throw x } }
            while (run.isActive && !world.dead) delay(if (gap < 0) 50 else MINUTE)
            if (world.dead) { died = true; run.cancelAndJoin(); world.crash(loss); if (loss != Loss.KILL) r.boot++ } else run.join()
            world.killAt = -1; val e = r.engine(); e.start()
            if (loss != Loss.POWER_LYING_DISK && !r.isReadable(e, c, 4) && !r.isReadable(e, c, 6, gap)) problem = "not whole after the start: ${e.chapters.value.values}"
            e.add(listOf(c)); e.grow(c, 6, "v2"); e.work(patience)
            if (gap < 0) r.wrong(e, c)?.let { problem = it } else if (!r.isReadable(e, c, 6, gap) || e.now(c).toFix > 0) problem = "not what can be had: ${e.now(c)}"
            val left = world.disk.list("staging") + world.disk.list("trash") + (world.disk.list("library/${c.key.id}") - "manifest.json" - e.pages(c.key).mapNotNull { it.path?.substringAfterLast('/') }.toSet())
            if (problem.isEmpty() && left.isNotEmpty()) problem = "files left behind: $left"
            if (r.errors.isNotEmpty()) problem = "error: ${r.errors.first()}"
        }
        return problem.takeIf { died || it.isNotEmpty() }
    }

    @Test fun `the saved pages are never lost while it grows, wherever it dies`() {
        for ((loss, gap) in Loss.entries.map { it to -1 } + listOf(Loss.KILL to 4, Loss.POWER to 4)) { // the last two with a page that is refused
            var from = 1; val bad = ArrayList<String>(); var points = 0
            while (true) {
                val results = IntStream.range(from, from + 32).parallel().mapToObj { k -> k to List(if (loss == Loss.KILL) 1 else 3) { trial(k, loss, it * 7919 + k, gap) } }.toList()
                for ((k, all) in results) { if (all[0] != null) points++; bad += all.filterNot { it.isNullOrEmpty() }.map { "$k: $it" } }
                if (results.last().second[0] == null) break
                from += 32
            }
            println("GROW $loss $gap: $points steps, ${bad.size} broken"); assertTrue(points > 30, "$points"); assertEquals(emptyList(), bad)
        }
    }
}
