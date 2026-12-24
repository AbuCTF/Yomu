package yomu.engine

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import java.util.concurrent.ConcurrentHashMap
import java.util.stream.IntStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/** Kills the app, or the power, at every single step on the disk, starts again, and looks at what is left. */
class CrashTest {
    /** More rounds than on a normal build: -Dyomu.rounds=20 */
    private val rounds = (System.getProperty("yomu.rounds") ?: "2").toInt()

    private class Result(val died: Boolean, val problem: String?)

    /**
     * Fetch three chapters, delete one, repair a page of the second, then find the third with a new page list.
     * Dies at step [k], and again a few steps into the recovery if [again] is set.
     */
    private fun trial(k: Int, loss: Loss, seed: Int, again: Int, off: Store.Off, lazyLedger: Boolean): Result {
        var died = false; var problem: String? = null
        runTest(timeout = 2.minutes) {
            val world = World(Random(seed), loss != Loss.POWER_LYING_DISK, lazyLedger); val r = Rig(this, world, off = off)
            val a = r.source.chapter("a", 3); val b = r.source.chapter("b", 3); val c = r.source.chapter("c", 2)
            var asked = false; var deleted = false; var marked = false; var lost = 0
            fun damage(e: Engine, l: Label, i: Int) = e.pages(l.key).getOrNull(i)?.path?.let(world::file)?.let { it.data = ByteArray(3); it.safe = it.data }

            suspend fun story(e: Engine) {
                if (!asked) e.add(listOf(a)); e.add(listOf(b, c)); e.work(2 * MINUTE)
                asked = true; e.delete(listOf(a.key)); deleted = true
                if (!marked) { damage(e, b, 1); r.source.chapters["c"]!!.add(0, FakePage("new", Pictures.png(9))); damage(e, c, 0); marked = true }
                e.verify(listOf(b.key, c.key)); e.work(2 * MINUTE)
            }
            suspend fun live(kill: Int) {
                world.killAt = kill
                val run = launch { try { story(r.engine()) } catch (x: Exception) { if (!world.dead) throw x } }
                while (run.isActive && !world.dead) delay(50)
                if (!world.dead) { run.join(); return }
                world.dead = true; run.cancelAndJoin(); died = true; world.crash(loss); if (loss != Loss.KILL) r.boot++
            }
            live(k)
            if (died && again > 0) live(again)
            world.killAt = -1; world.steps = 0
            val e = r.engine()
            try {
                e.start()
                for (l in listOf(b, c)) if (e.chapters.value[l.key]?.state == State.MISSING) lost++
                if (deleted && died && e.chapters.value[a.key] != null && loss != Loss.POWER_LYING_DISK) problem = "a deleted chapter came back"
                if (!marked) { // whole before anybody asks for a check
                    e.add(listOf(b, c)); e.work(2 * MINUTE)
                    for (l in listOf(b, c)) r.wrong(e, l)?.let { problem = "after going on: $it (${l.chapter})" }
                }
                story(e)
            } catch (x: Exception) { problem = "stuck: $x"; return@runTest }
            if (lost > 0 && loss != Loss.POWER_LYING_DISK) problem = "a saved chapter was lost"
            for (l in listOf(b, c)) r.wrong(e, l)?.let { problem = "$it (${l.chapter})" }
            val left = world.disk.list("staging") + world.disk.list("trash") + (world.disk.list("library") - setOf(b.key.id, c.key.id)) +
                listOf(b, c).flatMap { l -> world.disk.list("library/${l.key.id}") - "manifest.json" - e.pages(l.key).mapNotNull { it.path?.substringAfterLast('/') }.toSet() }
            if (problem == null && left.isNotEmpty()) problem = "files left behind: $left"
            if (r.errors.isNotEmpty()) problem = "error: ${r.errors.first()}"
        }
        return Result(died, problem)
    }

    private fun sweep(loss: Loss, off: Store.Off = Store.Off(), lazyLedger: Boolean = false, rounds: Int = this.rounds): Triple<Int, Int, Map<String, Int>> {
        val bad = ConcurrentHashMap<String, Int>(); var from = 1; var points = 0; var runs = 0
        while (true) {
            val results = IntStream.range(from, from + 32).parallel().mapToObj { k ->
                (0 until if (loss == Loss.KILL) 1 else rounds).flatMap { s -> listOf(0, 1 + (k * 7 + s) % 40).map { again -> trial(k, loss, s * 7919 + k, again, off, lazyLedger) } }
            }.toList()
            for (x in results) { if (x[0].died) points++; runs += x.size; for (y in x) y.problem?.let { bad.merge(it, 1, Int::plus) } }
            if (!results.last()[0].died) return Triple(points, runs, bad)
            from += 32
        }
    }

    @Test fun `nothing is lost, damaged or left behind, wherever it dies`() {
        for (loss in Loss.entries) {
            val (points, runs, bad) = sweep(loss)
            println("CRASH $loss: $points steps, $runs runs, ${bad.values.sum()} broken")
            assertTrue(points > 150, "$points"); assertEquals(emptyMap(), bad)
        }
    }

    /** A test that cannot fail proves nothing. With any one safeguard off, the runs above must break. */
    @Test fun `each safeguard is needed`() {
        val cases = listOf("flushing" to Store.Off(flush = true), "checking kept pages" to Store.Off(stagedCheck = true), "reading back after a restart" to Store.Off(readBack = true), "recovery" to Store.Off(recovery = true))
        for ((name, off) in cases) {
            var broken = 0; for (loss in Loss.entries) { val (_, runs, bad) = sweep(loss, off, rounds = 4); broken += bad.values.sum(); println("WITHOUT $name, $loss: ${bad.values.sum()} of $runs broken") }
            assertTrue(broken > 0, "nobody noticed that $name was off")
        }
        val (_, runs, bad) = sweep(Loss.POWER, lazyLedger = true, rounds = 4); println("WITHOUT a flushed database: ${bad.values.sum()} of $runs broken")
    }
}
