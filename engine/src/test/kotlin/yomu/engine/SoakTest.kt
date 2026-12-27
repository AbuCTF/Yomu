package yomu.engine

import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import yomu.source.Limits
import yomu.source.Problem
import yomu.source.SourceException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.stream.IntStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes

/**
 * Two days of everything going wrong at random: the line, the servers, the phone, the user. Then the trouble stops,
 * and every chapter that is still wanted has to become whole, on its own, with nothing left behind.
 */
class SoakTest {
    /** More of them than on a normal build: -Dyomu.soaks=5000 */
    private val soaks = (System.getProperty("yomu.soaks") ?: "100").toInt()
    /** The first seed, to look at one run again: -Dyomu.first=41 -Dyomu.soaks=1 */
    private val first = (System.getProperty("yomu.first") ?: "0").toInt()

    private fun soak(seed: Int): String? {
        var problem: String? = null
        fun bad(what: String) { if (problem == null) problem = what }
        runTest(timeout = 1.minutes) {
            val rnd = Random(seed); val world = World(Random(seed + 1)); var trouble = true
            // In a third of the runs the disk and the database fail now and then as well.
            val failing = seed % 3 == 2; val dice = Random(seed + 2); val rate = listOf(30, 100, 400).random(dice); fun maybe(what: String) { if (failing && trouble && !world.dead && dice.nextInt(rate) == 0) throw IOException("failed: $what") }
            val r = Rig(this, world, Rules(piece = 1500), disk = Hooked(world.disk) { op, path -> maybe("$op $path") }, ledger = HookedLedger(world.ledger) { maybe("the database") }); r.bytesPerSecond = rnd.nextLong(200, 20_000); r.goesOn = seed % 5 < 3
            val home = r.add("home", Limits(5.0, rnd.nextInt(1, 4), local = true)); r.add("one", Limits(2.0, 1)); r.shelf("shelf", Limits(3.0, 2)).run { ranges = rnd.nextInt(3) > 0; if (rnd.nextInt(5) == 0) { var n = 0; mark = { "v${n++ / 7}" } } }
            val all = r.sources.values.flatMap { s -> (1..4).map { s.chapter("$it", rnd.nextInt(1, 9), rnd.nextInt(100, 3000), named = rnd.nextInt(4) > 0) } }
            val versions = HashMap<String, HashSet<List<String>>>() // what each chapter has looked like at the source, now and before
            fun remember() { for (l in all) r.sources.getValue(l.source).run { for (v in listOfNotNull(chapters.getValue(l.chapter), inside[l.chapter])) versions.getOrPut(l.key.id) { HashSet() } += v.map { sha256(it.bytes) } } }
            // In half of the runs some chapters come inside the app, and with each new version of it they can be others.
            val app = Random(seed + 3); val ships = seed % 4 > 1; val oddApp = app.nextInt(3) == 0
            val smaller = all.filter { app.nextBoolean() }.toSet()
            fun update() { if (ships) for (l in all) if (app.nextInt(5) == 0) r.sources.getValue(l.source).run { if (inside.remove(l.chapter) == null) ship(l.chapter, anew = l in smaller) }; remember() }
            fun inside(l: Label) = l.chapter in r.sources.getValue(l.source).inside
            update()
            val spoilt = HashSet<String>() // files damaged on purpose, as they are now
            val standIn = Pictures.png(-1); val flying = HashMap<String, Int>()
            val sick = HashMap<String, Int>() // what is wrong with a source at the moment

            r.line = { g ->
                val now = flying.merge(g.source, 1, Int::plus)!!; if (now > r.sources.getValue(g.source).limits.atOnce) bad("$now requests at once to ${g.source}")
                try {
                    if (!trouble) null else when (sick[g.source] ?: 0) {
                        1 -> { delay(rnd.nextLong(60_000)); Reply.Line("no answer") }
                        2 -> Reply.No(listOf(500, 403, 429, 404, 503).random(rnd), listOf(null, 5 * MINUTE).random(rnd))
                        3 -> Reply.Body("<html>".toByteArray())
                        4 -> Reply.Body(standIn)
                        else -> when (rnd.nextInt(12)) {
                            0 -> { delay(rnd.nextLong(70_000)); Reply.Line("cut", rnd.nextLong(5000)) }
                            1 -> { delay(100); r.sources.getValue(g.source).chapters[g.chapter]?.getOrNull(g.page)?.let { Reply.Body(it.bytes.copyOf(rnd.nextInt(it.bytes.size).let { n -> if (g.source == "shelf") n.coerceAtMost(1500) else n })) } } // in place of a file, something small
                            2 -> Reply.No(listOf(500, 403, 404).random(rnd))
                            3 -> error("a bug in the fetcher")
                            else -> null
                        }
                    }
                } finally { flying.merge(g.source, -1, Int::plus) }
            }
            r.app = { when { !trouble || !oddApp -> null; app.nextInt(12) > 0 -> null; else -> listOf(Reply.No(404), Reply.Line("cannot be read"), Reply.Body(ByteArray(app.nextInt(50))), Reply.No(listOf(429, 401, 503).random(app), HOUR)).random(app) } }
            for (s in r.sources.values) s.before = {
                if (trouble) when (if (sick[s.id] == 1) 0 else rnd.nextInt(15)) {
                    0 -> { delay(rnd.nextLong(200_000)); throw IOException("no answer") }
                    1 -> throw SourceException(Problem.entries.random(rnd), "x", listOf(null, 5 * MINUTE).random(rnd))
                    2 -> error("a bug in the source")
                    3 -> emptyList()
                    else -> null
                } else null
            }

            var e = r.engine(); val hosts = ArrayList<Job>(); val wanted = HashSet<Label>()
            fun host() { hosts += launch { while (true) { try { e.work(if (rnd.nextBoolean()) Long.MAX_VALUE else 10 * MINUTE) } catch (x: IOException) { if (!failing) throw x }; delay(MINUTE) } } }
            val opened = HashSet<Label>(); val late = HashMap<Label, Long>()
            /** Nothing but a pause can hold up what came inside the app, whatever the line and the sites do. */
            fun lookInside() {
                for (l in all) if (failing || oddApp || !trouble || hosts.none { it.isActive } || !inside(l) || e.chapters.value[l.key]?.let { (it.state == State.WANTED || it.toFix > 0) && (it.lane == Lane.OPENED || !e.paused.value) } != true) late -= l
                else if (r.now - r.asleep - late.getOrPut(l) { r.now - r.asleep } > 10 * MINUTE) bad("is inside the app, and not here after ten minutes: ${e.chapters.value[l.key]}")
            }
            fun look() {
                // Once a minute is right for a server that does not answer.
                r.fetched.takeLast(300).let { l -> if (l.size == 300 && l.distinctBy { it.source + it.what }.size == 1 && l.last().at - l.first().at < 3 * HOUR) bad("asks for the same page for ever: ${l.last().source} ${l.last().what}") }
                // whatever is offered to the reader must be a page of that chapter, whole
                for (l in all) if (l in opened || e.chapters.value[l.key]?.state == State.READY) for ((i, p) in e.pages(l.key).withIndex()) {
                    val bytes = p.path?.let { world.disk.read(it) } ?: continue
                    if (p.flaw == null && sha256(bytes).let { versions.getValue(l.key.id).none { v -> it in v } && it !in spoilt } && !bytes.contentEquals(standIn)) bad("page $i of $l is something else")
                }
            }
            suspend fun user(call: suspend () -> Unit) { try { call() } catch (x: IOException) { if (!failing) throw x } }
            suspend fun die(power: Boolean) {
                world.dead = true; for (h in hosts) h.cancelAndJoin(); hosts.clear(); flying.clear(); opened.clear()
                world.crash(if (power) Loss.POWER else Loss.KILL); if (power) r.boot++; late.clear(); if (app.nextInt(3) == 0) update()
                e = r.engine(); user { e.start() }; host()
            }
            host(); user { e.start() }
            while (r.now < 2 * DAY && problem == null) {
                delay(rnd.nextLong(1, 40 * MINUTE).let { if (rnd.nextBoolean()) it / 100 else it }); val l = all.random(rnd); lookInside()
                val op = rnd.nextInt(17)
                user { when (op) {
                    0, 1 -> { val some = List(rnd.nextInt(1, 5)) { all.random(rnd) }.distinct(); e.add(some, rnd.nextBoolean()); wanted += some }
                    2 -> { val some = List(rnd.nextInt(1, 4)) { all.random(rnd) }.distinct(); e.nextUp(some); wanted += some }
                    3 -> { e.open(l); opened += l; wanted += l }
                    4 -> e.close(l.key)
                    5 -> { wanted -= l; e.delete(listOf(l.key)) }
                    6 -> e.verify(listOf(l.key))
                    7 -> r.net.value = Net(rnd.nextInt(3) > 0, rnd.nextBoolean(), rnd.nextBoolean())
                    8 -> r.settings.value = Settings(rnd.nextBoolean(), 20_000)
                    9 -> r.asleep += rnd.nextLong(3 * HOUR)
                    10 -> die(power = rnd.nextBoolean())
                    11, 12 -> sick[r.sources.keys.random(rnd)] = rnd.nextInt(5)
                    13 -> { val c = r.sources.getValue(l.source).chapters.getValue(l.chapter); val p = FakePage(if (c[0].name == null) null else "n${r.now}", Pictures.png(r.now.toInt())); if (rnd.nextBoolean()) c += p else c.add(0, p); remember() }
                    14 -> e.pages(l.key).filter { it.path != null }.randomOrNull(rnd)?.let { world.file(it.path!!)?.run { data = ByteArray(8) { rnd.nextInt().toByte() }; safe = data; spoilt += sha256(data) }; e.verify(listOf(l.key)) }
                    15 -> e.pause(rnd.nextInt(3) == 0)
                    16 -> { r.clockError = rnd.nextLong(-2, 3) * DAY }
                } }
                if (hosts.size < 3 && rnd.nextInt(5) == 0) host()
                look(); lookInside()
            }
            // The trouble is over.
            trouble = false; r.clockError = 0; r.net.value = Net(true); e.pause(false); for (s in r.sources.keys) e.signedIn(s); for (l in all) e.close(l.key); if (failing) e.delete((all - wanted).map { it.key }) // the ones that failed
            for (l in wanted) if (e.chapters.value[l.key].let { it == null || it.state == State.MISSING }) bad("was asked for, and now ${e.chapters.value[l.key]}")
            val end = r.now + 6 * DAY
            // The engine does not follow changes of a chapter that is saved already, so any version will do, as long as it is one.
            // It cannot always tell a stand-in picture either. EngineTest has the cases it can.
            fun whole(l: Label): Boolean { val s = e.chapters.value[l.key] ?: return false; return s.state == State.READY && s.toFix == 0 && s.flawed == 0 && s.gaps == 0 &&
                e.pages(l.key).map { p -> p.path?.let { world.disk.read(it) }?.let(::sha256) }.let { shas -> versions.getValue(l.key.id).any { v -> v.size == shas.size && v.indices.all { v[it] == shas[it] || shas[it] == sha256(standIn) } } } }
            fun left() = wanted.filter { !whole(it) }
            while (r.now < end && e.chapters.value.values.any { it.state == State.WANTED || it.toFix > 0 }) { delay(10 * MINUTE); look() }
            if (r.now >= end) for ((_, s) in e.chapters.value) if (s.state == State.WANTED || s.toFix > 0) bad("not done after six quiet days: $s, rest ${e.rest.value}")
            e.verify(all.map { it.key }); delay(3 * HOUR); if (left().isNotEmpty()) { e.verify(all.map { it.key }); delay(HOUR) }
            if (failing) { for (h in hosts) h.cancelAndJoin(); hosts.clear(); e = r.engine(); e.start(); e.work(HOUR) } // what could not be tidied up goes at the next start
            for (l in left()) bad("${r.wrong(e, l)}, has ${e.pages(l.key).map { p -> p.path?.let { sha256(world.disk.read(it)!!).take(4) } }}, versions ${versions.getValue(l.key.id).map { v -> v.map { it.take(4) } }}: ${e.chapters.value[l.key]}, rest ${e.rest.value}")
            for (l in all - wanted) if (e.chapters.value[l.key] != null) bad("not wanted, but there: $l")
            val names = wanted.map { it.key.id }.toSet()
            val stray = world.disk.list("staging") + world.disk.list("trash") + (world.disk.list("library") - names) + wanted.flatMap { l -> world.disk.list("library/${l.key.id}") - "manifest.json" - e.pages(l.key).mapNotNull { it.path?.substringAfterLast('/') }.toSet() }
            if (stray.isNotEmpty()) bad("files left behind: $stray")
            r.errors.firstOrNull { !failing || it !is IOException }?.let { bad("error: ${it.stackTraceToString()}") }
            for (h in hosts) h.cancel()
        }
        return problem
    }

    @Test fun `after two days of trouble everything still arrives`() {
        val bad = ConcurrentHashMap<Int, String>()
        IntStream.range(first, first + soaks).parallel().forEach { s -> try { soak(s)?.let { bad[s] = it } } catch (x: Throwable) { bad[s] = "$x" } }
        println("SOAK: $soaks runs of two days, ${bad.size} with a problem")
        assertEquals(0, bad.size, bad.entries.sortedBy { it.key }.take(25).joinToString("") { (s, b) -> "\n  $s: ${b.take(700)}" } + "\n")
    }
}
