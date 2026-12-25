package yomu.engine

import java.io.IOException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import yomu.source.Limits

/** Files from two servers while the line, the servers, the disk, the power and the user misbehave at random. */
class ArchiveSoakTest {
    private class Handles { var open = 0; var most = 0; var closedTwice = 0 }

    private fun soak(seed: Int): String? { var out: String? = null; runTest(timeout = 3.minutes) {
        val rnd = Random(seed); val w = World(Random(seed)); val hd = Hooked(w.disk); val r = Rig(this, w, Rules(piece = 1000), disk = hd); val shelves = listOf(r.shelf("a", Limits(20.0, 2)), r.shelf("b", Limits(5.0, rnd.nextInt(1, 3))))
        r.bytesPerSecond = rnd.nextLong(500, 20_000); val hs = Handles(); var e: Engine; var job: Job? = null; var calm = true; val old = HashMap<String, ArrayList<List<ByteArray>>>()
        fun make(): Engine = Engine(hd, r.ledger, r.fetcher, { r.sources[it] }, r.net, r.settings, r.clock, r.boot, StandardTestDispatcher(testScheduler), openArchive = { p ->
            val a = TestArchive(hd.read(p)!!); hs.open++; hs.most = maxOf(hs.most, hs.open); object : Archive by a { var shut = false; override fun close() { if (shut) hs.closedTwice++ else hs.open--; shut = true } } }, rules = r.rules, random = Random(seed), onError = { if (it !is Killed && it.cause !is Killed && it !is IOException) r.errors += it }).also { r.last = it }
        shelves[1].ranges = rnd.nextInt(3) > 0; val marks = IntArray(1); if (rnd.nextInt(4) == 0) shelves[0].mark = { "v${marks[0]}" }
        val all = shelves.flatMap { s -> (1..3).map { s.chapter("$it", rnd.nextInt(1, 9), size = rnd.nextInt(100, 4000)) } } + r.source.chapter("p", 5)
        r.line = { g -> if (g.source != "s" && g.page > 0 && g.page * 1000 >= shelves.first { it.id == g.source }.zip(g.chapter).size) Reply.Changed else if (calm) null else when (rnd.nextInt(40)) { 0, 1, 2 -> { delay(rnd.nextLong(4000)); Reply.Line("cut", rnd.nextLong(1000)) }; 3 -> { delay(1000); Reply.Line("dead") }; 4 -> Reply.No(503, 3000); 5 -> Reply.No(403); 6 -> if (g.page > 0 && g.source != "s") Reply.Changed else null; 7 -> Reply.No(404); 8 -> Reply.No(500); else -> null } }
        hd.before = { op, p -> if (!calm && op != "list" && rnd.nextInt(150) == 0) throw IOException("$op $p") }
        e = make(); e.start(); calm = false; job = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }; val want = HashSet<Label>()
        repeat(60) {
            delay(rnd.nextLong(20_000)); val c = all[rnd.nextInt(all.size)]
            try { when (rnd.nextInt(16)) {
                0, 1, 2, 3 -> { e.add(listOf(c)); want += c }
                4, 5 -> { e.open(c); want += c; if (rnd.nextBoolean()) { delay(rnd.nextLong(5000)); e.close(c.key) } }
                6 -> { want -= c; e.delete(listOf(c.key)) }
                7 -> e.verify(listOf(c.key))
                8 -> e.retry(listOf(c.key))
                9 -> { e.pause(true); delay(rnd.nextLong(30_000)); e.pause(false) }
                10 -> { job!!.cancel(); delay(rnd.nextLong(60_000)); job = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() } }
                11 -> { w.dir("library/${c.key.id}")?.kids?.values?.filterIsInstance<World.F>()?.randomOrNull(rnd)?.let { f -> f.data = ByteArray(2); f.safe = f.data }; e.verify(listOf(c.key)) }
                12 -> if (c.source != "s") { val s = r.sources.getValue(c.source); if (e.chapters.value[c.key]?.state != State.READY) { old.getOrPut(c.key.id) { ArrayList() } += s.chapters.getValue(c.chapter).map { it.bytes }; s.chapters[c.chapter] = MutableList(rnd.nextInt(1, 9)) { FakePage(null, Pictures.png(rnd.nextInt(), rnd.nextInt(100, 4000))) }; marks[0]++ } }
                13, 14 -> { val loss = if (rnd.nextBoolean()) Loss.KILL else Loss.POWER; w.killAt = w.steps + rnd.nextInt(1, 40); val end = r.now + MINUTE; while (!w.dead && r.now < end) delay(100); w.dead = true; job!!.cancel(); job!!.join(); delay(100); hs.open = 0; w.crash(loss); if (loss == Loss.POWER) r.boot++; w.killAt = -1; e = make(); try { e.start() } catch (_: IOException) {}; job = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { try { e.work() } catch (_: IOException) {} } }
                15 -> { r.net.value = Net(false); delay(rnd.nextLong(100_000)); r.net.value = Net(true) }
            } } catch (_: IOException) { }
        }
        calm = true; r.net.value = Net(true); while (true) { try { e.pause(false); for (c in all) e.close(c.key); e.add(want.toList()); val k = all.filter { it !in want }.map { it.key }; e.delete(k); break } catch (_: IOException) {} }
        r.bytesPerSecond = 1_000_000; val h2 = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { e.work() }; delay(3 * DAY)
        for (c in want) e.chapters.value[c.key]?.let { if (it.state == State.READY) e.verify(listOf(c.key)) }; delay(3 * DAY)
        for (c in want) { val x = r.wrong(e, c); val now = e.pages(c.key).map { it.path?.let(w.disk::read) }; if (x != null && old[c.key.id].orEmpty().none { v -> v.size == now.size && v.indices.all { i -> v[i].contentEquals(now[i]) || now[i] == null && v.size > 4 * r.sources.getValue(c.source).chapters.getValue(c.chapter).size } }) out = (out ?: "") + "; ${c.source}/${c.chapter}: $x ${r.ledger.all()["c/${c.key.id}"]?.take(500)}" }
        val left = w.disk.list("staging"); if (left.isNotEmpty()) out = (out ?: "") + "; staging ${left.map { id -> "$id ${w.disk.list("staging/$id")} ${r.ledger.all()["c/$id"]?.takeLast(300)}" }}"
        if (hs.open > 1 || hs.closedTwice > 0) out = (out ?: "") + "; handles open ${hs.open}, twice ${hs.closedTwice}"; if (r.errors.isNotEmpty()) out = (out ?: "") + "; errors ${r.errors.take(3).map { it.stackTraceToString().take(600) }}"
    }; return out }

    @Test fun `whatever happens, chapters that come as one file arrive or can be read`() {
        val bad = (1..(System.getProperty("yomu.soaks") ?: "60").toInt()).map { it + (System.getProperty("yomu.first") ?: "0").toInt() }.parallelStream().map { it to try { soak(it) } catch (x: Throwable) { x.toString().take(400) } }.filter { it.second != null }.toList()
        assertEquals(emptyList(), bad.take(6))
    }
}
