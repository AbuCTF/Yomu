package yomu.engine

import java.io.IOException
import java.util.stream.IntStream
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

/** One thing fails at every step in turn: the disk once or four times in a row, the database, the app, the power, and two of these together. New chapters and repairs, as pages and as one file. */
class FaultTest {
    enum class Story { FRESH, REPAIR, RENEW, FILE, FILE_WHOLE, FILE_REPAIR, FILE_WHOLE_REPAIR, FILE_RENEW }
    enum class Fault { NONE, DISK, DISK3, DB, KILL, KILL_POWER, POWER, DISK_POWER, DISK_KILL, DB_KILL }
    class Out(val hit: Boolean, val what: String, val fetched: Int, val time: Long, val problem: String?)

    private fun run(story: Story, fault: Fault, k: Int, seed: Int): Out {
        var out = Out(false, "", 0, 0, "did not end")
        runTest(timeout = 2.minutes) {
            val world = World(Random(seed)); var n = 0; var on = false; var hit = false; var what = ""
            fun op(name: String) { if (!on) return; n++; val many = if (fault == Fault.DISK3) 4 else 1; if (n in k until k + many) { hit = true; if (what.isEmpty()) what = name; throw IOException("EIO $name") } }
            val isDb = fault == Fault.DB || fault == Fault.DB_KILL; val isDisk = fault in listOf(Fault.DISK, Fault.DISK3, Fault.DISK_POWER, Fault.DISK_KILL); val isKill = fault in listOf(Fault.KILL, Fault.KILL_POWER, Fault.POWER)
            val d = Hooked(world.disk) { o, p -> if (isDisk) op("$o $p") }; val l = HookedLedger(world.ledger) { if (isDb) op("db ${it.keys}") }
            val r = Rig(this, world, Rules(piece = 1000), disk = d, ledger = l); val shelf = r.shelf("shelf"); val file = story.name.startsWith("FILE"); if ("WHOLE" in story.name) shelf.ranges = false
            val count = if (file) 22 else 8; val src: FakeSource = if (file) shelf else r.source; val c = src.chapter("1", count, size = 1500); var e = r.engine()
            fun host(): Job = backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { while (!world.dead) { try { e.work() } catch (x: IOException) { } catch (x: Killed) { }; delay(1000) } }
            var h = host(); var end = 0L
            suspend fun until(limit: Long, done: () -> Boolean): Boolean { val stop = r.now + limit; while (!done()) { if (r.now >= stop) return false; delay(100) }; return true }
            var asked = false; fun whole() = asked && e.chapters.value[c.key]?.let { it.state == State.READY && it.toFix == 0 } == true
            val fresh = story in listOf(Story.FRESH, Story.FILE, Story.FILE_WHOLE)
            suspend fun call(f: suspend () -> Unit) { try { f() } catch (x: IOException) { if (world.dead) return; val was = on; on = false; f(); on = was } catch (x: Killed) { } }
            if (!fresh) { asked = true; e.add(listOf(c)); if (!until(HOUR) { whole() }) error("start"); if ("RENEW" in story.name) src.chapters["1"] = MutableList(count) { FakePage("v2-$it", Pictures.png(500 + it, 1500)) }; for (i in listOf(1, 3, 6)) world.file(e.pages(c.key)[i].path!!)!!.let { it.data = ByteArray(9); it.safe = it.data } }
            val before = r.fetched.size; val from = r.now; asked = false; on = true; if (isKill) { world.steps = 0; world.killAt = k }
            val j = backgroundScope.launch { call { if (fresh) e.add(listOf(c)) else e.verify(listOf(c.key)) }; asked = true }
            suspend fun restart(loss: Loss) { world.dead = true; h.cancelAndJoin(); j.cancelAndJoin(); world.crash(loss); if (loss != Loss.KILL) r.boot++; e = r.engine(); h = host(); call { e.start() }; asked = true }
            if (isKill) { until(HOUR) { world.dead || whole() }; if (!world.dead) { out = Out(false, "", 0, 0, null); return@runTest }; what = "step $k"; hit = true; restart(if (fault == Fault.POWER) Loss.POWER else Loss.KILL); if (e.chapters.value[c.key] == null) e.add(listOf(c)); if (fault == Fault.POWER) if (!fresh) e.verify(listOf(c.key)) }
            else if (fault == Fault.DISK_KILL || fault == Fault.DB_KILL) { until(HOUR) { hit || whole() }; delay(1); if (hit) { on = false; restart(Loss.KILL); if (e.chapters.value[c.key] == null) e.add(listOf(c)); if (!fresh && whole()) e.verify(listOf(c.key)) } }
            if (!fresh && isKill && whole()) e.verify(listOf(c.key))
            var silent = false; if (!fresh) { until(3 * DAY) { whole() }; if (run { val was = on; on = false; r.wrong(e, c).also { on = was } }?.startsWith("page") == true && !isKill && fault != Fault.DISK_KILL && fault != Fault.DB_KILL) { silent = true; e.verify(listOf(c.key)) } }; val ok = until(3 * DAY) { whole() }; end = r.now; on = false; val got = r.fetched.size - before
            val problems = ArrayList<String>(); if (silent) problems += "verify said nothing"
            if (!ok) problems += "not whole after three days: ${e.chapters.value[c.key]}"
            r.wrong(e, c)?.let { problems += it }
            delay(MINUTE * 5)
            r.wrong(e, c)?.let { problems += "later: $it" }
            val names = world.disk.list("library/${c.key.id}") - "manifest.json" - e.pages(c.key).mapNotNull { it.path?.substringAfterLast('/') }.toSet()
            val left = world.disk.list("staging") + world.disk.list("trash") + names; if (left.isNotEmpty()) problems += "left: $left"
            if (fault == Fault.KILL_POWER || fault == Fault.DISK_POWER) { restart(Loss.POWER); r.net.value = Net(false); delay(HOUR); r.wrong(e, c)?.let { problems += "after power: $it" } }
            h.cancelAndJoin(); out = Out(hit, what, got, end - from, problems.joinToString("; ").ifEmpty { null })
        }
        return out
    }

    /** Every step on a normal build would take a minute: -Dyomu.rounds=20 */
    private val stride = if ((System.getProperty("yomu.rounds") ?: "2").toInt() >= 20) 1 else 5

    @Test fun `whatever fails at any step, the chapter arrives whole, nothing is left behind, and little is fetched twice`() {
        val bad = ArrayList<String>(); var runs = 0
        for (story in Story.entries) { val base = run(story, Fault.NONE, 0, 0); assertNull(base.problem, "$story")
            for (fault in Fault.entries.drop(1)) for (from in 1..Int.MAX_VALUE step 16 * stride) {
                val got = IntStream.range(0, 16).parallel().mapToObj { val k = from + it * stride; k to try { run(story, fault, k, k) } catch (x: Throwable) { Out(true, "?", 0, 0, "threw $x") } }.toList().filter { it.second.hit }
                runs += got.size; if (got.isEmpty()) break
                for ((k, o) in got) { val extra = o.fetched - base.fetched
                    if (o.problem != null) bad += "$story $fault $k, ${o.what}: ${o.problem}"
                    if (extra > (if (fault == Fault.DISK3) maxOf(5, base.fetched) else if ("WHOLE" in story.name) 1 else 5)) bad += "$story $fault $k, ${o.what}: $extra fetched again, of ${base.fetched}"
                    if (o.time > base.time + 3 * HOUR) bad += "$story $fault $k, ${o.what}: took ${o.time / 60_000} minutes" } } }
        assertEquals(emptyList(), bad.take(20), "${bad.size} of $runs runs"); assertTrue(runs > 1500, "$runs")
    }
}
