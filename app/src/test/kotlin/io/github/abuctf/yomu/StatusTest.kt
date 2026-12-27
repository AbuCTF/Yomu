package io.github.abuctf.yomu

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.Waiting
import io.github.abuctf.yomu.downloads.Choice
import io.github.abuctf.yomu.downloads.Going
import io.github.abuctf.yomu.downloads.Offer
import io.github.abuctf.yomu.downloads.Removal
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.library.removeWay
import io.github.abuctf.yomu.reader.Reader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import yomu.comic.Place
import yomu.engine.Net
import yomu.engine.State as Stage

/** What somebody means to do with a comic, and what the downloader makes of it. */
@RunWith(AndroidJUnit4::class)
class StatusTest {
    @get:Rule val temporary = TemporaryFolder()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val source = TestSource()
    private val strip = samplePages("The last letter")
    private lateinit var scope: CoroutineScope
    private lateinit var db: Db
    private lateinit var phone: TestHardware
    private lateinit var graph: Graph
    private val downloads get() = graph.downloads
    private val library get() = graph.library

    private fun start() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        db = Db.open(context, "status.db")
        phone = TestHardware(temporary.root.resolve("chapters").apply { mkdirs() })
        graph = testGraph(context, db, scope, phone, source)
        scope.launch { downloads.work() }
    }

    private fun shutDown() {
        scope.stop()
        db.close()
    }

    @After
    fun close() {
        if (::db.isInitialized) shutDown()
        source.close()
    }

    private suspend fun offer(title: String): Offer = downloads.look(source.search(title).items.single())
    private suspend fun rows(id: Long): List<ChapterRow> = library.chapters(id).first()
    private suspend fun until(id: Long, what: (List<ChapterRow>) -> Boolean): List<ChapterRow> = withTimeout(60_000) { library.chapters(id).first(what) }
    private suspend fun ready(id: Long, vararg numbers: Int) = until(id) { rows -> rows.filter { it.chapter.state == State.READY }.map { it.chapter.number } == numbers.map { "$it" } }
    private suspend fun shelf(id: Long) = library.shelf.first().single { it.series.id == id }
    private fun chapters(count: Int, pages: Int = 1) = List(count) { "${it + 1}. Day ${it + 1}" to strip.take(pages).map { page -> page.named("day ${it + 1}") } }.toTypedArray()

    /** Its source has so many chapters now, and somebody looks. */
    private suspend fun grow(title: String, count: Int): Int {
        source.put(title, *chapters(count))
        return downloads.lookForNew(rightNow = true)
    }

    /** Nothing comes: neither now nor in a moment. */
    private suspend fun rests(id: Long, vararg numbers: Int) {
        delay(300)
        assertThat(rows(id).filter { it.chapter.state == State.READY }.map { it.chapter.number }).isEqualTo(numbers.map { "$it" })
        assertThat(downloads.status.value.values.filter { it.state == Stage.WANTED }).isEmpty()
    }

    @Test
    fun `new chapters of a paused comic are known, and come once somebody goes on`() = test {
        start()
        source.put("Salt Tower", *chapters(2))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        ready(id, 1, 2)
        downloads.aim(id, Aim.PAUSED)
        assertWithMessage("nothing on this phone goes").that(rows(id).map { it.chapter.state }).containsExactly(State.READY, State.READY)
        assertThat(grow("Salt Tower", 4)).isEqualTo(2)
        rests(id, 1, 2)
        assertThat(shelf(id).let { Triple(it.total, it.fresh, it.aim) }).isEqualTo(Triple(4, 0, Aim.PAUSED))
        val aimed = downloads.aim(id, Aim.READING)!!
        assertThat(aimed.added.map { it.number }).containsExactly("3", "4").inOrder()
        ready(id, 1, 2, 3, 4)
        // And as before from here on.
        grow("Salt Tower", 5)
        ready(id, 1, 2, 3, 4, 5)
        assertThat(downloads.aim(id, Aim.READING)).isNull()
    }

    @Test
    fun `whoever pauses a comic in the middle of its downloads gets the chapter that has begun and no other, until they go on`() = test {
        start()
        source.put("Salt Tower", *chapters(4, pages = 3))
        source.letThrough("Salt Tower", 1, pages = 2)
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        withTimeout(60_000) { downloads.status.first { all -> all.values.any { it.done > 0 } } }
        val aimed = downloads.aim(id, Aim.PAUSED)!!
        assertThat(aimed.gone.map { it.number }).containsExactly("2", "3", "4").inOrder()
        source.most = Int.MAX_VALUE
        ready(id, 1)
        rests(id, 1)
        assertThat(source.asked.map { it.substringBefore('/') }.toSet()).containsExactly("salt-tower-1.-day-1")
        assertThat(downloads.aim(id, Aim.READING)!!.added.map { it.number }).containsExactly("2", "3", "4").inOrder()
        ready(id, 1, 2, 3, 4)
    }

    @Test
    fun `who didn't mean to pause a comic has everything as it was`() = test {
        start()
        source.put("Salt Tower", *chapters(4))
        source.most = 0
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        withTimeout(60_000) { downloads.status.first { it.size == 4 } }
        val aimed = downloads.aim(id, Aim.PAUSED)!!
        assertThat(aimed.gone).hasSize(4)
        assertThat(downloads.status.value).isEmpty()
        downloads.takeBack(aimed)
        assertThat(library.aim(id).first()).isEqualTo(Aim.READING)
        assertThat(rows(id).none { it.chapter.aside != 0 }).isTrue()
        withTimeout(60_000) { downloads.status.first { it.size == 4 } }
        source.most = Int.MAX_VALUE
        ready(id, 1, 2, 3, 4)
    }

    @Test
    fun `who didn't mean to go on gets nothing, and the chapters still wait`() = test {
        start()
        source.put("Salt Tower", *chapters(1))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        ready(id, 1)
        downloads.aim(id, Aim.PAUSED)
        grow("Salt Tower", 3)
        source.letThrough("Salt Tower", 1, pages = 1)
        val aimed = downloads.aim(id, Aim.READING)!!
        assertThat(aimed.added).hasSize(2)
        downloads.takeBack(aimed)
        assertThat(library.aim(id).first()).isEqualTo(Aim.PAUSED)
        source.most = Int.MAX_VALUE
        rests(id, 1)
        assertThat(downloads.aim(id, Aim.READING)!!.added.map { it.number }).containsExactly("2", "3").inOrder()
        ready(id, 1, 2, 3)
    }

    @Test
    fun `a paused comic still downloads what somebody asks for, and stays paused`() = test {
        start()
        source.put("Salt Tower", *chapters(1))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        ready(id, 1)
        downloads.aim(id, Aim.PAUSED)
        grow("Salt Tower", 4)
        downloads.get(id, listOf(rows(id)[2].chapter))
        ready(id, 1, 3)
        assertThat(library.aim(id).first()).isEqualTo(Aim.PAUSED)
        rests(id, 1, 3)
        assertThat(downloads.aim(id, Aim.READING)!!.added.map { it.number }).containsExactly("2", "4").inOrder()
        ready(id, 1, 2, 3, 4)
    }

    @Test
    fun `a paused comic that stays some chapters ahead gets those when it goes on, and not all that came out`() = test {
        start()
        source.put("Moss Kingdom", *chapters(3))
        val id = downloads.take(offer("moss"), Keep.NEXT, newToo = true, ahead = 2)
        ready(id, 1, 2)
        downloads.aim(id, Aim.PAUSED)
        library.setRead(library.seriesNow(id)!!, rows(id).take(2).map { it.chapter }, true)
        grow("Moss Kingdom", 9)
        rests(id, 1, 2)
        assertThat(downloads.aim(id, Aim.READING)!!.added.map { it.number }).containsExactly("3", "4").inOrder()
        ready(id, 1, 2, 3, 4)
        rests(id, 1, 2, 3, 4)
    }

    @Test
    fun `choosing what comes by itself wakes a paused comic, and turning new chapters off leaves it as it is`() = test {
        start()
        source.put("Salt Tower", *chapters(3))
        val id = downloads.take(offer("salt"), Keep.NEXT, newToo = false, ahead = 1)
        ready(id, 1)
        downloads.aim(id, Aim.PAUSED)
        downloads.followNew(id, false)
        assertThat(library.aim(id).first()).isEqualTo(Aim.PAUSED)
        downloads.followNew(id, true)
        assertThat(library.aim(id).first()).isEqualTo(Aim.READING)
        downloads.aim(id, Aim.DROPPED)
        downloads.choose(id, Keep.ALL, newToo = true)
        assertThat(library.aim(id).first()).isEqualTo(Aim.READING)
        ready(id, 1, 2, 3)
    }

    @Test
    fun `nobody asks the source of a dropped comic, except whoever wants to know`() = test {
        start()
        source.put("Salt Tower", *chapters(1))
        source.put("Moss Kingdom", *chapters(1))
        val (salt, moss) = listOf("salt", "moss").map { downloads.take(offer(it), Keep.ALL, newToo = true).also { id -> ready(id, 1) } }
        downloads.aim(salt, Aim.DROPPED)
        source.put("Salt Tower", *chapters(2))
        assertThat(grow("Moss Kingdom", 2)).isEqualTo(1)
        ready(moss, 1, 2)
        assertThat(rows(salt)).hasSize(1)
        assertThat(downloads.lookForNew(only = salt, rightNow = true)).isEqualTo(1)
        rests(salt, 1)
        assertThat(shelf(salt).fresh).isEqualTo(0)
    }

    @Test
    fun `a comic for later has nothing on the way before somebody begins, and then it goes on by itself`() = test {
        start()
        source.put("Salt Tower", *chapters(4))
        val begun = downloads.begin(offer("salt"), emptySet(), null, aim = Aim.LATER)
        val id = begun.series
        assertThat(begun.isNew).isTrue()
        rests(id)
        assertThat(source.asked).isEmpty()
        assertThat(shelf(id).let { it.total to it.aim }).isEqualTo(4 to Aim.LATER)
        // Whoever fetches a chapter of it hasn't begun yet.
        downloads.get(id, listOf(rows(id)[0].chapter))
        ready(id, 1)
        rests(id, 1)
        assertThat(library.aim(id).first()).isEqualTo(Aim.LATER)
        // Neither has somebody who only looks what it is like, although nothing else was ever opened.
        glance(id, 0)
        rests(id, 1)
        assertThat(library.aim(id).first()).isEqualTo(Aim.LATER)
        read(id, 0)
        assertThat(library.aim(id).first()).isEqualTo(Aim.READING)
        ready(id, 1, 2, 3)
    }

    /** Reads one chapter to its end. It is an hour later whenever the reader asks, so nobody only looks into it. */
    private suspend fun read(id: Long, chapter: Int) {
        var hour = 0L
        opens(id, chapter, clock = { ++hour * 3_600_000 }) { reader ->
            for (part in listOf(0.2, 0.9)) reader.isAt(reader.current!!, Place(0, part), part, hasSeenEnd = part > 0.5, way = part * 9)
            reader.save()
            until(id) { it[chapter].isRead }
            withTimeout(60_000) { library.aim(id).first { it == Aim.READING } }
        }
    }

    /** Opens one chapter, moves it a little, and is gone two seconds later. */
    private suspend fun glance(id: Long, chapter: Int) {
        var now = 1_000_000L
        opens(id, chapter, clock = { now }) { reader ->
            now += 2_000
            reader.isAt(reader.current!!, Place(0, 0.1), 0.1, hasSeenEnd = false, way = 0.9)
            reader.save(withScene = true)
        }
    }

    /** A reader without a screen. What it writes down goes on after it is closed, as in the app. */
    private suspend fun opens(id: Long, chapter: Int, clock: () -> Long, block: suspend (Reader) -> Unit) {
        val (job, writing) = SupervisorJob() to SupervisorJob()
        val here = currentCoroutineContext()
        try {
            val reader = Reader(library, { downloads }, id, CoroutineScope(here + job), CoroutineScope(here + writing), clock)
            val row = rows(id)[chapter].chapter
            reader.read(row.id)
            withTimeout(60_000) { while (reader.current?.chapter?.id != row.id) delay(10) }
            block(reader)
            withTimeout(60_000) { writing.children.forEach { it.join() } }
        } finally {
            job.cancelAndJoin()
            writing.cancelAndJoin()
        }
    }

    @Test
    fun `who didn't mean to keep a comic for later doesn't have it in the library`() = test {
        start()
        source.put("Salt Tower", *chapters(4))
        val begun = downloads.begin(offer("salt"), emptySet(), null, aim = Aim.LATER)
        assertThat(library.shelf.first()).hasSize(1)
        downloads.takeBack(begun)
        assertThat(library.shelf.first()).isEmpty()
        assertWithMessage("nor is it for later when it comes again").that(db.library().purposes()).isEmpty()
        // And who takes it out and in again reads it.
        val again = downloads.begin(offer("salt"), emptySet(), null, aim = Aim.LATER).series
        library.remove(again)
        assertThat(library.aim(downloads.take(offer("salt"), Keep.ALL, newToo = true)).first()).isEqualTo(Aim.READING)
    }

    @Test
    fun `ten new chapters come at once over Wi-Fi, and nine or mobile data bring none`() = test {
        start()
        source.put("Moss Kingdom", *chapters(1))
        val id = downloads.take(offer("moss"), Keep.ALL, newToo = false)
        ready(id, 1)
        downloads.aim(id, Aim.GATHERS)
        assertWithMessage("who waits for new ones wants them").that(downloads.origin(id).first()!!.newToo).isTrue()
        grow("Moss Kingdom", 6)
        assertThat(grow("Moss Kingdom", 10)).isEqualTo(4)
        rests(id, 1)
        assertThat(shelf(id).let { it.gathered to it.fresh }).isEqualTo(9 to 0)
        phone.net.value = Net(online = true, metered = true, wifi = false)
        grow("Moss Kingdom", 11)
        rests(id, 1)
        assertThat(shelf(id).gathered).isEqualTo(10)
        // Nobody has to look again for that.
        phone.net.value = Net(online = true)
        ready(id, *IntArray(11) { it + 1 })
        assertThat(shelf(id).gathered).isEqualTo(0)
        grow("Moss Kingdom", 12)
        rests(id, *IntArray(11) { it + 1 })
        assertThat(shelf(id).gathered).isEqualTo(1)
        // Whoever doesn't want to wait any longer gets it.
        downloads.aim(id, Aim.READING)
        ready(id, *IntArray(12) { it + 1 })
    }

    @Test
    fun `reading doesn't fetch the chapters that wait for each other`() = test {
        start()
        source.put("Moss Kingdom", *chapters(1))
        val id = downloads.take(offer("moss"), Keep.ALL, newToo = true)
        ready(id, 1)
        downloads.aim(id, Aim.GATHERS)
        grow("Moss Kingdom", 4)
        downloads.reading(id, rows(id)[0].chapter.id)
        rests(id, 1)
        downloads.get(id, listOf(rows(id)[1].chapter))
        ready(id, 1, 2)
        assertThat(shelf(id).gathered).isEqualTo(2)
    }

    @Test
    fun `who stops everything of a comic that waits for ten has it as before with Undo`() = test {
        start()
        source.put("Moss Kingdom", *chapters(1))
        val id = downloads.take(offer("moss"), Keep.ALL, newToo = true)
        ready(id, 1)
        downloads.aim(id, Aim.GATHERS)
        grow("Moss Kingdom", 3)
        val (before, meant) = downloads.origin(id).first()!! to downloads.meant(id)
        val waiting = downloads.stop(id, forGood = true)
        assertThat(library.aim(id).first()).isEqualTo(Aim.READING)
        assertThat(shelf(id).gathered).isEqualTo(0)
        downloads.goOn(before, waiting, was = meant)
        assertThat(library.aim(id).first()).isEqualTo(Aim.GATHERS)
        assertThat(shelf(id).gathered).isEqualTo(2)
        assertThat(downloads.origin(id).first()!!.let { it.keep to it.newToo }).isEqualTo(before.keep to before.newToo)
        rests(id, 1)
    }

    @Test
    fun `reading in a paused comic brings nothing that nobody asked for`() = test {
        start()
        source.put("Salt Tower", *chapters(4, pages = 3))
        source.letThrough("Salt Tower", 1, pages = 2)
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        withTimeout(60_000) { downloads.status.first { all -> all.values.any { it.done > 0 } } }
        for (aim in listOf(Aim.PAUSED, Aim.DROPPED)) {
            downloads.aim(id, aim)
            source.most = Int.MAX_VALUE
            ready(id, 1)
            downloads.reading(id, rows(id)[0].chapter.id)
            rests(id, 1)
        }
        downloads.aim(id, Aim.READING)
        ready(id, 1, 2, 3, 4)
    }

    @Test
    fun `who takes a download back has its chapters waiting again as before`() = test {
        start()
        source.put("Salt Tower", *chapters(1))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        ready(id, 1)
        downloads.aim(id, Aim.PAUSED)
        grow("Salt Tower", 4)
        suspend fun keys(vararg numbers: Int) = rows(id).filter { it.chapter.number!!.toInt() in numbers }.mapTo(HashSet()) { it.chapter.download!! }
        source.most = 0
        downloads.takeBack(downloads.begin(id, keys(2), null))
        // The second one lets the whole comic go on.
        val begun = downloads.begin(id, keys(2, 3), Choice(Keep.NEXT, newToo = true, count = 2))
        assertThat(library.aim(id).first()).isEqualTo(Aim.READING)
        downloads.takeBack(begun)
        source.most = Int.MAX_VALUE
        assertThat(library.aim(id).first()).isEqualTo(Aim.PAUSED)
        rests(id, 1)
        assertThat(downloads.aim(id, Aim.READING)!!.added.map { it.number }).containsExactly("2", "3", "4").inOrder()
        ready(id, 1, 2, 3, 4)
    }

    @Test
    fun `new chapters that were found before somebody took a pause back come like all others`() = test {
        start()
        source.put("Salt Tower", *chapters(1))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        ready(id, 1)
        for ((count, aim) in listOf(2 to Aim.PAUSED, 3 to Aim.GATHERS)) {
            val aimed = downloads.aim(id, aim)!!
            grow("Salt Tower", count)
            rests(id, *IntArray(count - 1) { it + 1 })
            downloads.takeBack(aimed)
            ready(id, *IntArray(count) { it + 1 })
        }
        // Whoever gets new ones only because of the status doesn't want them without it.
        downloads.followNew(id, false)
        val aimed = downloads.aim(id, Aim.GATHERS)!!
        grow("Salt Tower", 4)
        downloads.takeBack(aimed)
        assertThat(downloads.origin(id).first()!!.newToo).isFalse()
        rests(id, 1, 2, 3)
    }

    @Test
    fun `turning new chapters on lets a paused comic go on with all that waited, and both can be taken back`() = test {
        start()
        source.put("Salt Tower", *chapters(4, pages = 3))
        source.letThrough("Salt Tower", 1, pages = 2)
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = false)
        withTimeout(60_000) { downloads.status.first { all -> all.values.any { it.done > 0 } } }
        downloads.aim(id, Aim.PAUSED)
        source.most = Int.MAX_VALUE
        ready(id, 1)
        source.most = 0
        val aimed = downloads.followNew(id, true)!!
        assertThat(aimed.added.map { it.number }).containsExactly("2", "3", "4").inOrder()
        downloads.takeBack(aimed)
        source.most = Int.MAX_VALUE
        assertThat(library.aim(id).first() to downloads.origin(id).first()!!.newToo).isEqualTo(Aim.PAUSED to false)
        rests(id, 1)
        downloads.followNew(id, true)
        assertThat(library.aim(id).first() to downloads.origin(id).first()!!.newToo).isEqualTo(Aim.READING to true)
        ready(id, 1, 2, 3, 4)
        // Without new chapters there is nothing to wait for.
        downloads.aim(id, Aim.GATHERS)
        grow("Salt Tower", 7)
        val off = downloads.followNew(id, false)!!
        assertThat(library.aim(id).first() to downloads.origin(id).first()!!.newToo).isEqualTo(Aim.READING to false)
        rests(id, 1, 2, 3, 4)
        downloads.takeBack(off)
        assertThat(shelf(id).let { it.aim to it.gathered }).isEqualTo(Aim.GATHERS to 3)
        assertThat(downloads.origin(id).first()!!.newToo).isTrue()
        assertWithMessage("nothing to tell if the status stays").that(downloads.followNew(id, true)).isNull()
    }

    @Test
    fun `a new chapter that waits for others can be read, and comes with them all the same`() = test {
        start()
        source.put("Salt Tower", *chapters(1))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        ready(id, 1)
        downloads.aim(id, Aim.GATHERS)
        grow("Salt Tower", 4)
        downloads.passingStays = 200
        val second = rows(id)[1].chapter
        suspend fun open() {
            downloads.letPass(second.id)
            downloads.open(second, loaded = 1)
            ready(id, 1, 2)
        }
        open()
        downloads.close(second, loaded = 1)
        ready(id, 1)
        withTimeout(60_000) { library.shelf.first { it.single().gathered == 3 } }

        // It is open while there are enough of the others, and then it stays.
        open()
        grow("Salt Tower", 12)
        ready(id, *IntArray(12) { it + 1 })
        assertThat(downloads.passing.value.left).isEmpty()
        downloads.close(second, loaded = 1)
        delay(500)
        rests(id, *IntArray(12) { it + 1 })
    }

    @Test
    fun `a chapter of a paused comic can be read, and comes with the others once it goes on`() = test {
        start()
        source.put("Salt Tower", *chapters(1))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        ready(id, 1)
        downloads.aim(id, Aim.PAUSED)
        grow("Salt Tower", 3)
        downloads.passingStays = 200
        val second = rows(id)[1].chapter
        downloads.letPass(second.id)
        downloads.open(second, loaded = 1)
        ready(id, 1, 2)
        downloads.close(second, loaded = 1)
        ready(id, 1)
        rests(id, 1)
        downloads.aim(id, Aim.READING)
        ready(id, 1, 2, 3)
    }

    @Test
    fun `a chapter of a paused comic that was never in the line isn't taken for a removed one after it was read`() = test {
        start()
        source.put("Salt Tower", *chapters(3))
        val id = downloads.take(offer("salt"), Keep.PICKED, newToo = false)
        downloads.aim(id, Aim.PAUSED)
        withContext(Dispatchers.IO) { db.downloads().choose(id, Keep.ALL, false) }
        downloads.passingStays = 200
        val first = rows(id).first().chapter
        downloads.letPass(first.id)
        downloads.open(first, loaded = 1)
        ready(id, 1)
        downloads.close(first, loaded = 1)
        ready(id)
        assertThat(rows(id).none { it.chapter.dropped }).isTrue()
    }

    @Test
    fun `a chapter that stood in the line stays with the others if its comic goes on while somebody reads it`() = test {
        start()
        source.put("Salt Tower", *chapters(3))
        source.most = 0
        val id = downloads.take(offer("salt"), Keep.PICKED, newToo = false)
        downloads.get(id, rows(id).map { it.chapter })
        downloads.aim(id, Aim.PAUSED)
        source.most = Int.MAX_VALUE
        val first = rows(id).first().chapter
        downloads.letPass(first.id)
        downloads.open(first, loaded = 1)
        ready(id, 1)
        assertThat(downloads.passing.value.left.keys).containsExactly(first.id)
        downloads.aim(id, Aim.READING)
        ready(id, 1, 2, 3)
        assertThat(downloads.passing.value.left).isEmpty()
        downloads.passingStays = 200
        downloads.close(first, loaded = 1)
        delay(500)
        rests(id, 1, 2, 3)
    }

    @Test
    fun `a chapter that was read to its end goes again, although the others of its paused comic come`() = test {
        start()
        source.put("Salt Tower", *chapters(3))
        source.most = 0
        val id = downloads.take(offer("salt"), Keep.PICKED, newToo = false)
        downloads.get(id, rows(id).map { it.chapter })
        downloads.aim(id, Aim.PAUSED)
        source.most = Int.MAX_VALUE
        val first = rows(id).first().chapter
        downloads.letPass(first.id)
        downloads.open(first, loaded = 1)
        ready(id, 1)
        library.keepPlace(library.seriesNow(id)!!, first, 0, 1.0, 1.0, finished = true)
        downloads.aim(id, Aim.READING)
        ready(id, 1, 2, 3)
        assertThat(downloads.passing.value.left.keys).containsExactly(first.id)
        downloads.passingStays = 200
        downloads.close(first, loaded = 1)
        ready(id, 2, 3)
    }

    @Test
    fun `neither mobile data nor a stop that was taken back takes a chapter away from those that it waits with`() = test {
        start()
        source.put("Salt Tower", *chapters(1))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        ready(id, 1)
        downloads.aim(id, Aim.GATHERS)
        grow("Salt Tower", 4)
        source.most = 0
        val second = rows(id)[1].chapter
        downloads.letPass(second.id)
        downloads.open(second, loaded = 1)
        downloads.useMobile(id, listOf(second))
        assertThat(rows(id).map { it.chapter.aside }).containsExactly(0, Chapter.NEW, Chapter.NEW, Chapter.NEW).inOrder()
        downloads.getBack(id, downloads.stop(id))
        assertThat(rows(id).map { it.chapter.aside }).containsExactly(0, Chapter.NEW, Chapter.NEW, Chapter.NEW).inOrder()
        assertThat(rows(id).none { it.chapter.dropped }).isTrue()
        source.most = Int.MAX_VALUE
        ready(id, 1, 2)
        downloads.passingStays = 200
        downloads.close(second, loaded = 1)
        ready(id, 1)
        grow("Salt Tower", 12)
        ready(id, *IntArray(12) { it + 1 })
    }

    @Test
    fun `who downloads some chapters without new ones doesn't wait for ten any more`() = test {
        start()
        source.put("Moss Kingdom", *chapters(1))
        val id = downloads.take(offer("moss"), Keep.ALL, newToo = true)
        ready(id, 1)
        downloads.aim(id, Aim.GATHERS)
        grow("Moss Kingdom", 4)
        val begun = downloads.begin(id, setOf(rows(id)[1].chapter.download!!), Choice(Keep.PICKED, newToo = false, count = 1))
        ready(id, 1, 2)
        assertThat(library.aim(id).first()).isEqualTo(Aim.READING)
        downloads.takeBack(begun)
        ready(id, 1)
        withTimeout(60_000) { library.shelf.first { all -> all.single().let { it.aim == Aim.GATHERS && it.gathered == 3 } } }
        rests(id, 1)
    }

    @Test
    fun `ten new chapters come at once also for whoever stays some chapters ahead, and a pause in between brings none early`() = test {
        start()
        source.put("Moss Kingdom", *chapters(1))
        val id = downloads.take(offer("moss"), Keep.NEXT, newToo = true, ahead = 2)
        ready(id, 1)
        library.setRead(library.seriesNow(id)!!, rows(id).map { it.chapter }, true)
        downloads.aim(id, Aim.GATHERS)
        grow("Moss Kingdom", 5)
        rests(id, 1)
        downloads.aim(id, Aim.PAUSED)
        grow("Moss Kingdom", 6)
        assertThat(downloads.aim(id, Aim.GATHERS)!!.added).isEmpty()
        rests(id, 1)
        assertThat(shelf(id).gathered).isEqualTo(5)
        grow("Moss Kingdom", 11)
        ready(id, *IntArray(11) { it + 1 })
    }

    @Test
    fun `a comic of one's own files means the same as before when its source goes again`() = test {
        start()
        source.put("Salt Tower", *chapters(2))
        val id = db.library().insert(Series(key = "salt tower", title = "Salt Tower", addedAt = 5))
        library.aim(id, Aim.PAUSED)
        val begun = downloads.begin(offer("salt"), emptySet(), null, aim = Aim.LATER)
        assertThat(begun.series to library.aim(id).first()).isEqualTo(id to Aim.LATER)
        downloads.takeBack(begun)
        assertThat(library.aim(id).first()).isEqualTo(Aim.PAUSED)
        assertThat(downloads.origin(id).first()).isNull()
    }

    @Test
    fun `on a new phone the next chapters of a paused comic come when it goes on`() = test {
        start()
        source.put("Salt Tower", *chapters(3))
        source.most = 0
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        withTimeout(60_000) { downloads.status.first { it.size == 3 } }
        downloads.aim(id, Aim.PAUSED)
        withContext(Dispatchers.IO) { db.downloads().wait(setOf(id), Waiting.MOVED) }
        source.most = Int.MAX_VALUE
        downloads.getNext()
        rests(id)
        downloads.aim(id, Aim.READING)
        ready(id, 1, 2, 3)
    }

    @Test
    fun `a comic that is back from a file still waits for somebody after Undo`() = test {
        start()
        source.put("Salt Tower", *chapters(4))
        val id = downloads.begin(offer("salt"), emptySet(), Choice(Keep.NEXT, newToo = false, count = 2)).series
        withContext(Dispatchers.IO) { db.downloads().wait(setOf(id), Waiting.FROM_FILE) }
        source.most = 0
        for (aim in Aim.entries.filter { it != Aim.READING }) {
            val aimed = downloads.aim(id, aim)!!
            assertWithMessage("$aim").that(aimed.added.isEmpty()).isEqualTo(aim.isStill)
            downloads.takeBack(aimed)
            assertWithMessage("$aim").that(library.aim(id).first()).isEqualTo(Aim.READING)
            assertWithMessage("$aim").that(db.downloads().waiting()).containsExactly(id)
            assertThat(downloads.origin(id).first()!!.newToo).isFalse()
        }
        source.most = Int.MAX_VALUE
        rests(id)
    }

    @Test
    fun `what stood in the line of a comic that waits is there again after Undo, and nothing else comes with it`() = test {
        start()
        source.put("Salt Tower", *chapters(4))
        source.most = 0
        val id = downloads.begin(offer("salt"), setOf(offer("salt").list.chapters[2].key), Choice(Keep.NEXT, newToo = false, count = 2)).series
        withContext(Dispatchers.IO) { db.downloads().wait(setOf(id), Waiting.MOVED) }
        val aimed = downloads.aim(id, Aim.PAUSED)!!
        assertThat(aimed.gone.map { it.number }).containsExactly("3")
        source.most = Int.MAX_VALUE
        downloads.takeBack(aimed)
        ready(id, 3)
        rests(id, 3)
        assertThat(db.downloads().waiting()).containsExactly(id)
    }

    @Test
    fun `chapters that somebody wants to read again come after a pause, but not those that were read in it`() = test {
        start()
        source.put("Salt Tower", *chapters(4))
        val id = downloads.take(offer("salt"), Keep.PICKED, newToo = false, picked = offer("salt").list.chapters.mapTo(HashSet()) { it.key })
        ready(id, 1, 2, 3, 4)
        suspend fun read(vararg numbers: Int) = library.setRead(shelf(id).series, rows(id).map { it.chapter }.filter { it.number!!.toInt() in numbers }, read = true)
        read(1, 2)
        downloads.remove(rows(id).map { it.chapter })
        until(id) { rows -> rows.all { it.chapter.state == State.AWAY } }
        source.most = 0
        downloads.begin(id, rows(id).mapTo(HashSet()) { it.chapter.download!! }, null)
        assertThat(downloads.aim(id, Aim.PAUSED)!!.gone).hasSize(4)
        assertThat(rows(id).count { it.isAside }).isEqualTo(4)
        read(3)
        source.most = Int.MAX_VALUE
        assertThat(downloads.aim(id, Aim.READING)!!.added.map { it.number }).containsExactly("1", "2", "4").inOrder()
        ready(id, 1, 2, 4)
        rests(id, 1, 2, 4)
    }

    @Test
    fun `what is turned off while a comic is paused doesn't come when it goes on, unless somebody takes that back`() = test {
        start()
        source.put("Salt Tower", *chapters(4))
        source.most = 0
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        withTimeout(60_000) { downloads.status.first { it.size == 4 } }
        assertThat(downloads.aim(id, Aim.PAUSED)!!.gone).hasSize(4)
        val (before, meant) = downloads.origin(id).first()!! to downloads.meant(id)
        suspend fun aside() = rows(id).filter { it.isAside }.map { it.chapter.number }
        // Only what somebody chooses.
        val chosen = downloads.choose(id, Keep.PICKED, newToo = true)
        assertThat(chosen.waited).hasSize(4)
        assertThat(aside()).isEmpty()
        downloads.goOn(before, chosen.gone, was = meant)
        assertThat(aside()).hasSize(4)
        assertThat(library.aim(id).first()).isEqualTo(Aim.PAUSED)
        // Not further ahead than so many.
        val further = downloads.stayAtMost(id, 2)
        assertThat(aside()).containsExactly("1", "2").inOrder()
        downloads.goOn(before, further, downloads.origin(id).first(), was = meant)
        assertThat(aside()).hasSize(4)
        // No new ones any more, and that alone takes nothing away for good.
        grow("Salt Tower", 6)
        assertThat(aside()).hasSize(6)
        downloads.followNew(id, false)
        assertThat(library.aim(id).first()).isEqualTo(Aim.PAUSED)
        assertThat(downloads.aim(id, Aim.READING)!!.added.map { it.number }).containsExactly("1", "2", "3", "4").inOrder()
    }

    @Test
    fun `whoever makes room in a paused comic hears what doesn't come any more, without what they have read meanwhile`() = test {
        start()
        source.put("Moss Kingdom", *chapters(16))
        val offer = offer("moss")
        val id = downloads.take(offer, Keep.PICKED, newToo = false, picked = offer.list.chapters.take(12).mapTo(HashSet()) { it.key })
        until(id) { rows -> rows.count { it.chapter.state == State.READY } == 12 }
        source.most = 0
        downloads.begin(id, offer.list.chapters.drop(12).mapTo(HashSet()) { it.key }, null)
        assertThat(downloads.aim(id, Aim.PAUSED)!!.gone).hasSize(4)
        library.setRead(shelf(id).series, rows(id).map { it.chapter }.takeLast(1), read = true)
        assertThat(downloads.aside(id).map { it.number }).containsExactly("13", "14", "15").inOrder()
        val ways = Removal.of(rows(id))
        assertThat(ways.map { it.going to it.aside.size }).containsExactly(Going.LATER to 3, Going.EVERYTHING to 3).inOrder()
        for (way in ways) {
            val said = ArrayList<Notice>()
            removeWay(graph, id, downloads.origin(id).first(), way) { said += it }
            assertThat(said.single().text).isEqualTo("${way.rows.size} chapters removed, and 3 won’t come")
            assertThat(downloads.aside(id)).isEmpty()
            said.single().removed!!.undo()
            withTimeout(60_000) { while (downloads.aside(id).size != 3) delay(20) }
            assertThat(library.aim(id).first()).isEqualTo(Aim.PAUSED)
        }
        // The same without anything that goes. Who had read the last one before wants to read it again.
        downloads.choose(id, Keep.ALL, newToo = false)
        downloads.aim(id, Aim.PAUSED)
        library.setRead(shelf(id).series, rows(id).map { it.chapter }.takeLast(2), read = true)
        assertThat(downloads.choose(id, Keep.PICKED, newToo = false).waited.map { it.number }).containsExactly("13", "14", "16").inOrder()
    }

    @Test
    fun `whoever sees nothing but the question about mobile data doesn't end a pause with their answer`() = test {
        start()
        source.put("Salt Tower", *chapters(4))
        source.most = 0
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        withTimeout(60_000) { downloads.status.first { it.size == 4 } }
        downloads.aim(id, Aim.PAUSED)
        source.most = Int.MAX_VALUE
        val two = rows(id).take(2).mapTo(HashSet()) { it.chapter.download!! }
        downloads.begin(id, two, Choice(Keep.NEXT, newToo = true, count = 2, isSeen = false))
        assertThat(library.aim(id).first()).isEqualTo(Aim.PAUSED)
        ready(id, 1, 2)
        rests(id, 1, 2)
        assertThat(rows(id).count { it.isAside }).isEqualTo(2)
        // The same with the switches in sight says that it goes on.
        downloads.begin(id, setOf(rows(id)[2].chapter.download!!), Choice(Keep.NEXT, newToo = true, count = 1))
        assertThat(library.aim(id).first()).isEqualTo(Aim.READING)
    }

    @Test
    fun `a status is still there after the next start, and none of it ever takes a chapter off this phone`() = test {
        start()
        source.put("Salt Tower", *chapters(3))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        ready(id, 1, 2, 3)
        val files = phone.folder.walk().filter { it.isFile }.map { it.name }.toList()
        for (aim in Aim.entries.reversed()) {
            downloads.aim(id, aim)
            assertThat(library.aim(id).first()).isEqualTo(aim)
            downloads.lookForNew(rightNow = true)
            assertThat(rows(id).map { it.chapter.state }).containsExactly(State.READY, State.READY, State.READY)
            assertThat(phone.folder.walk().filter { it.isFile }.map { it.name }.toList()).containsAtLeastElementsIn(files.filter { it.endsWith(".jpg") })
        }
        downloads.aim(id, Aim.DROPPED)
        shutDown()
        start()
        assertThat(shelf(id).aim).isEqualTo(Aim.DROPPED)
        ready(id, 1, 2, 3)
    }
}
