package yomu.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import yomu.source.ArchiveRef
import yomu.source.ChapterKey
import yomu.source.Limits
import yomu.source.PageRef
import yomu.source.PageSource
import yomu.source.Problem
import yomu.source.SourceException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** What the app, the transfer job and the worker see: when work() comes back and what it says, and calls from many threads at once. */
class HostTest {
    private fun rig(world: World = World(), disk: Disk = world.disk, body: suspend TestScope.(Rig) -> Unit) = runTest(timeout = 2.minutes) { body(Rig(this, world, disk = disk)) }
    private fun TestScope.host(e: Engine): Job = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }
    private suspend fun Rig.until(limit: Long = 7 * DAY, done: () -> Boolean) { val end = now + limit; while (!done()) { check(now < end) { "still not: ${last?.chapters?.value?.values}, ${last?.rest?.value}" }; delay(200) } }

    @Test fun `a worker does not stay for a full disk`() = rig { r ->
        val c = r.source.chapter("1", 6); r.world.room = 1000; val e = r.engine(); e.add(listOf(c))
        val rest = assertNotNull(withTimeoutOrNull(5 * MINUTE) { e.work(MINUTE) }); assertEquals(setOf(Why.DISK_FULL), rest.whys); assertTrue(rest.until!! - r.clock.wall() >= 20 * MINUTE)
        r.world.room = Long.MAX_VALUE; e.work(MINUTE); assertNull(r.wrong(e, c))
    }

    @Test fun `a worker does not stay all day for a server that is switched off, but stays on a bad line`() = rig { r ->
        val home = r.add("home", Limits(1.0, 2, local = true)); val c = home.chapter("1", 6); val e = r.engine(); e.add(listOf(c)); home.before = { delay(3000); throw IOException("no route to host") }
        val rest = assertNotNull(withTimeoutOrNull(20 * MINUTE) { e.work(MINUTE) }); assertEquals(setOf(Why.SERVER_NOT_REACHABLE), rest.whys)
        home.before = { null }; var n = 0; r.line = { if (++n % 10 == 0) null else { delay(MINUTE); Reply.Line("dead") } } // one page in ten minutes
        assertNotNull(withTimeoutOrNull(3 * HOUR) { e.work(MINUTE) }); assertNull(r.wrong(e, c))
    }

    @Test fun `a worker with little time learns sooner that nobody answers`() = rig { r ->
        val home = r.add("home", Limits(1.0, 2, local = true)); val c = home.chapter("1", 6); val e = r.engine(); e.add(listOf(c)); home.before = { delay(3000); throw IOException("no route to host") }
        val rest = assertNotNull(withTimeoutOrNull(6 * MINUTE) { e.work(MINUTE, 5 * MINUTE) }); assertEquals(setOf(Why.SERVER_NOT_REACHABLE), rest.whys); assertTrue(rest.until!! - r.clock.wall() > 25 * MINUTE)
    }

    @Test fun `a page can be read in the moment in which its chapter becomes whole`() = rig { r ->
        val c = r.source.chapter("1", 6); var e: Engine? = null; var looked = 0
        e = r.withLedger(object : Ledger {
            override fun all() = r.world.ledger.all()
            override fun write(changes: Map<String, String?>) {
                e?.pages(c.key)?.mapNotNull { it.path }?.forEach { looked++; assertTrue(r.disk.exists(it), it) }
                r.world.ledger.write(changes)
            }
        })
        host(e); e.add(listOf(c)); r.until { e.chapters.value[c.key]?.state == State.READY }; assertTrue(looked >= 6, "$looked"); assertTrue(r.errors.isEmpty(), "${r.errors}")
    }

    @Test fun `rest names everything that would help`() = rig { r ->
        val other = r.add("t"); other.before = { throw SourceException(Problem.SIGN_IN, "x") }; val aside = r.source.chapter("a", 2)
        r.source.before = { if (it == "a") throw SourceException(Problem.NOT_ALLOWED, "x") else null }; r.net.value = Net(true, metered = true, wifi = false)
        val e = r.engine(); e.add(listOf(other.chapter("1", 3), aside), onMobile = true); e.add((1..5).map { r.source.chapter("$it", 3) })
        val rest = e.work(MINUTE); assertEquals(setOf(Why.SIGN_IN, Why.NEEDS_WIFI, Why.NOT_ALLOWED), rest.whys); assertEquals(24, (rest.until!! - r.clock.wall() + MINUTE) / HOUR)
    }

    @Test fun `after the day's mobile data, rest says when the next day begins`() = rig { r ->
        val next = (1..5).map { r.source.chapter("$it", 10, size = 10_000) }; val e = r.engine(); r.net.value = Net(true, metered = true, wifi = false); r.settings.value = Settings(true, 100_000)
        e.nextUp(next); val rest = e.work(MINUTE); assertEquals(setOf(Why.DAILY_LIMIT), rest.whys); assertEquals(0, rest.until!! % DAY); assertTrue(rest.until!! - r.clock.wall() in 1..DAY)
        delay(rest.until!! - r.clock.wall()); val n = r.fetched.size; e.work(MINUTE); assertTrue(r.fetched.size > n)
    }

    @Test fun `an error in a source does not close the app`() = rig { r ->
        val bad = r.add("bad"); bad.before = { throw StackOverflowError("nested too deep") }; val a = bad.chapter("1", 3); val b = r.source.chapter("2", 3); val e = r.engine(); host(e); e.add(listOf(a, b))
        delay(HOUR / 2); assertEquals(Why.PAGE_REFUSED, e.chapters.value[a.key]?.why); assertNull(r.wrong(e, b)); assertTrue(r.errors.isNotEmpty())
    }

    @Test fun `a page that disappears before its chapter is saved is fetched again`() = rig { r ->
        val c = r.source.chapter("1", 6); val d = r.source.chapter("2", 6); val e = r.engine(); r.bytesPerSecond = 1000; host(e); e.add(listOf(c, d)); r.until { e.chapters.value[c.key]!!.done >= 3 }
        r.world.dir("staging/${c.key.id}")!!.kids.remove("0001.png"); r.until(HOUR) { r.wrong(e, c) == null && r.wrong(e, d) == null }
    }

    @Test fun `android's own errors count as trouble with the disk`() {
        class ErrnoException(m: String) : Exception(m)
        val disk = FileDisk(Files.createTempDirectory("yomu").resolve("not there yet")) { throw ErrnoException("fsync failed: EIO") }; disk.mkdir("staging")
        assertTrue(runCatching { disk.sync("staging") }.exceptionOrNull() is IOException)
    }

    private fun Rig.withLedger(ledger: Ledger): Engine { val get = this; return Engine(disk, ledger, object : PagesOnly() {
        override suspend fun get(page: PageRef, begun: Half, arrived: (Long) -> Unit): Reply { val (s, c, i) = page.url.split("|"); get.fetched += Rig.Got(now, s, c, i.toInt(), 0); delay(1000); return Reply.Body(source.chapters[c]!![i.toInt()].bytes) }
    }, { sources[it] }, net, settings, clock, boot, kotlinx.coroutines.test.StandardTestDispatcher(test.testScheduler)) }

    @Test fun `a database that cannot be written does not cost the user's mobile data`() = rig { r ->
        var broken = false; val e = r.withLedger(object : Ledger { override fun all() = r.world.ledger.all(); override fun write(changes: Map<String, String?>) { if (broken) throw IllegalStateException("disk I/O error"); r.world.ledger.write(changes) } })
        val c = r.source.chapter("1", 10); host(e); e.add(listOf(c)); delay(2500); broken = true; val n = r.fetched.size; delay(DAY); assertTrue(r.fetched.size - n < 120, "${r.fetched.size - n} pages fetched for nothing")
        broken = false; delay(HOUR); assertNull(r.wrong(e, c))
    }

    @Test fun `hundreds of chapters are cancelled or found missing in a few transactions`() = rig { r ->
        var writes = 0; val ledger = object : Ledger { override fun all() = r.world.ledger.all(); override fun write(changes: Map<String, String?>) { writes++; r.world.ledger.write(changes) } }
        val all = (1..200).map { r.source.chapter("$it", 1) }; var e = r.withLedger(ledger); e.add(all); writes = 0; e.delete(all.map { it.key }); assertTrue(writes <= 3, "$writes"); assertEquals(0, e.chapters.value.size)
        e.add(all); e.work(DAY); r.world.dir("library")!!.kids.clear(); e = r.withLedger(ledger); writes = 0; e.start(); assertTrue(writes <= 3, "$writes"); assertTrue(e.chapters.value.values.all { it.state == State.MISSING })
    }

    @Test fun `a chapter that is asked for again while it is being deleted is kept`() = rig { r ->
        val all = (1..20).map { r.source.chapter("$it", 2) }; val e = r.engine(); host(e); e.add(all); r.until { all.all { r.wrong(e, it) == null } }
        val d = launch { e.delete(all.map { it.key }) }; launch { e.add(listOf(all[15], all[2])) }; d.join(); r.until { r.wrong(e, all[15]) == null && r.wrong(e, all[2]) == null }; delay(MINUTE); assertEquals(2, e.chapters.value.size); assertEquals(2, r.world.disk.list("library").size)
    }

    // ---- With real threads --------------------------------------------------------------------------------------

    private fun real(body: suspend CoroutineScope.() -> Unit) = runBlocking(Dispatchers.Default) { withTimeout(100_000) { body() } }

    private class RealRig(var pageMs: Long = 2, var flushMs: Long = 0) {
        val root: Path = Files.createTempDirectory("yomu-hosts"); var writeMs = 0L
        private val rows = ConcurrentHashMap<String, String>(); private val writers = AtomicInteger()
        val problems: MutableList<Throwable> = Collections.synchronizedList(ArrayList())
        private val ledger = object : Ledger {
            override fun all() = HashMap(rows)
            override fun write(changes: Map<String, String?>) {
                if (writers.incrementAndGet() != 1) problems += IllegalStateException("two writers"); if (writeMs > 0) Thread.sleep(writeMs)
                for ((k, v) in changes) if (v == null) rows.remove(k) else rows[k] = v
                writers.decrementAndGet()
            }
        }
        val disk = FileDisk(root) { if (flushMs > 0) Thread.sleep(flushMs) }
        val pagesOf = ConcurrentHashMap<String, Int>(); val fetched = AtomicInteger(); private val flying = AtomicInteger(); val most = AtomicInteger()
        private val source = object : PageSource {
            override val id = "s"; override val limits = Limits(100000.0, 2)
            override suspend fun pages(chapter: ChapterKey): List<PageRef> { delay(1); return (0 until pagesOf.getValue(chapter.chapter)).map { PageRef("${chapter.chapter}|$it", "p$it") } }
        }
        private val fetcher = object : PagesOnly() {
            override suspend fun get(page: PageRef, begun: Half, arrived: (Long) -> Unit): Reply { most.accumulateAndGet(flying.incrementAndGet(), ::maxOf); try { fetched.incrementAndGet(); delay(pageMs); return Reply.Body(Pictures.png(page.url.hashCode(), 2000)) } finally { flying.decrementAndGet() } }
        }
        private val clock = object : Clock { override fun running() = System.nanoTime() / 1_000_000; override fun wall() = System.currentTimeMillis() }
        val engine = Engine(disk, ledger, fetcher, { if (it == "s") source else null }, MutableStateFlow(Net(true)), MutableStateFlow(Settings()), clock, 1, onError = { problems += it })
        fun label(n: String, pages: Int = 5): Label { pagesOf[n] = pages; return Label(ChapterKey("s", "series", n), "Series", "Chapter $n") }
        fun state(l: Label) = engine.chapters.value[l.key]?.state
        fun wrong(l: Label): String? {
            if (state(l) != State.READY) return "${engine.chapters.value[l.key]}"
            val p = engine.pages(l.key); if (p.size != pagesOf[l.chapter]) return "${p.size} pages"
            return p.indices.firstOrNull { !Files.readAllBytes(root.resolve(p[it].path!!)).contentEquals(Pictures.png("${l.chapter}|$it".hashCode(), 2000)) }?.let { "page $it" }
        }
    }
    private fun Engine.peek(name: String): Any? = Engine::class.java.getDeclaredField(name).also { it.isAccessible = true }.get(this)

    @Test fun `hosts come and go from many threads`() = real {
        repeat(10) { round ->
            val r = RealRig(); val e = r.engine; val all = (1..6).map { r.label("$round-$it") }
            coroutineScope {
                launch { e.add(all) }
                repeat(8) { n -> launch(Dispatchers.IO) { val rnd = Random(round * 100 + n)
                    repeat(60) {
                        val j = launch { e.work(if (rnd.nextBoolean()) Long.MAX_VALUE else rnd.nextLong(3)) }
                        when (rnd.nextInt(4)) { 0 -> {}; 1 -> yield(); 2 -> Thread.sleep(0, rnd.nextInt(400_000)); 3 -> delay(rnd.nextLong(4)) }
                        j.cancelAndJoin()
                    } } }
            }
            assertEquals(0, e.peek("hosts"), "round $round"); assertNull(e.peek("engine")); assertEquals(0, (e.peek("flights") as Collection<*>).size)
            val n = r.fetched.get(); delay(20); assertEquals(n, r.fetched.get())
            assertNotNull(withTimeoutOrNull(20_000) { e.work(200) }, "stuck: ${e.chapters.value.values} rest ${e.rest.value}")
            for (l in all) assertNull(r.wrong(l)); assertTrue(r.most.get() <= 2); assertEquals(emptyList(), r.problems.toList()); assertEquals(emptyList(), r.disk.list("staging"))
        }
    }

    @Test fun `every call at once from many threads`() = real {
        repeat(4) { round ->
            val r = RealRig(pageMs = 1); val e = r.engine; val all = (1..12).map { r.label("$round-$it", 3 + it % 5) }; val oops = Collections.synchronizedList(ArrayList<Throwable>())
            val hosts = (1..3).map { launch { while (true) { val w = launch { e.work(if (it == 1) Long.MAX_VALUE else 5) }; delay(Random.nextLong(30)); w.cancelAndJoin() } } }
            (1..8).map { n -> launch(Dispatchers.IO) { val rnd = Random(round * 1000 + n)
                repeat(150) {
                    val l = all.random(rnd); val few = List(3) { all.random(rnd) }.distinct()
                    val j = launch { try { when (rnd.nextInt(11)) {
                        0, 1 -> e.add(few); 2 -> e.nextUp(few); 3 -> { e.open(l); e.pages(l.key); e.close(l.key) }; 4 -> e.delete(listOf(l.key)); 5 -> e.verify(few.map { it.key }); 6 -> e.retry(few.map { it.key })
                        7 -> { e.pause(true); e.pause(false) }; 8 -> e.first(few.map { it.key }); 9 -> e.signedIn("s"); else -> {
                            val before = e.chapters.value[l.key]; val p = e.pages(l.key)
                            if (before?.state == State.READY && e.chapters.value[l.key] == before && p.any { it.path == null }) oops += IllegalStateException("hole $p $before")
                        } } } catch (x: CancellationException) { throw x } catch (x: Throwable) { oops += x } }
                    if (rnd.nextInt(6) == 0) j.cancel(); j.join()
                } } }.joinAll()
            hosts.forEach { it.cancelAndJoin() }; assertEquals(0, e.peek("hosts")); e.pause(false); e.add(all)
            assertNotNull(withTimeoutOrNull(20_000) { e.work(300) }, "stuck ${e.rest.value} ${e.chapters.value.values}")
            for (l in all) assertNull(r.wrong(l)); assertEquals(emptyList(), oops.toList()); assertEquals(emptyList(), r.problems.toList())
            for (l in all) assertEquals(r.pagesOf[l.chapter]!! + 1, r.disk.list("library/${l.key.id}").size)
            assertEquals(emptyList(), r.disk.list("staging") + r.disk.list("trash"))
        }
    }

    @Test fun `what a screen asked for is done although the screen is closed at once`() = real {
        val r = RealRig(); val e = r.engine; val b = r.label("b", 5); val c = r.label("c", 3); r.writeMs = 300
        val screen = CoroutineScope(SupervisorJob() + Dispatchers.Default); screen.launch { e.add(listOf(b)) }; delay(50); screen.launch { e.add(listOf(c)) }; delay(50); screen.cancel()
        delay(1500); assertEquals(State.WANTED, r.state(c))
    }

    @Test fun `work does not end while chapters are being added`() = real {
        val r = RealRig(); val e = r.engine; e.add(listOf(r.label("a", 1))); var stale = 0
        repeat(5) { n ->
            r.writeMs = 0; val w = launch { e.work(400); if (e.chapters.value.values.any { it.state == State.WANTED }) stale++ }
            delay(300); r.writeMs = 200; e.add(listOf(r.label("n$n", 1))); r.writeMs = 0; w.join(); e.work(50)
        }
        assertEquals(0, stale)
    }

    @Test fun `opening a finished chapter does not wait for another one to be saved`() = real {
        val r = RealRig(flushMs = 20); val e = r.engine; val a = r.label("a", 3); val b = r.label("b", 60); val h = launch { e.work() }
        e.add(listOf(a)); while (r.state(a) != State.READY) delay(5)
        e.add(listOf(b)); while (e.chapters.value[b.key]!!.done < 60) delay(1); val t = System.nanoTime(); e.open(a); val ms = (System.nanoTime() - t) / 1_000_000; h.cancelAndJoin()
        assertTrue(ms < 600, "$ms ms, and saving used to take 60 flushes of 20 ms in one go")
    }
}

abstract class PagesOnly : Fetcher { override suspend fun piece(file: ArchiveRef, at: Long, count: Int?, tag: String?, arrived: (Long) -> Unit, most: Long, write: (at: Long, bytes: ByteArray, count: Int) -> Unit): Reply = error("no archives here") }
