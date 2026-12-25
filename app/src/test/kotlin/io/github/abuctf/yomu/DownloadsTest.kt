package io.github.abuctf.yomu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Note
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.Waiting
import io.github.abuctf.yomu.data.lightOf
import io.github.abuctf.yomu.downloads.Choice
import io.github.abuctf.yomu.downloads.Offer
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.downloads.downloadAt
import io.github.abuctf.yomu.downloads.listing
import io.github.abuctf.yomu.downloads.place
import io.github.abuctf.yomu.downloads.weave
import io.github.abuctf.yomu.look.ComicLight
import java.io.IOException
import java.io.InputStream
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import yomu.comic.Shape
import yomu.engine.Net
import yomu.engine.State as Stage
import yomu.engine.Why
import yomu.source.Chapter as Offered
import yomu.source.ChapterKey

@RunWith(AndroidJUnit4::class)
class DownloadsTest {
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

    private fun start(name: String = "test.db", folder: String = "chapters", more: List<TestSource> = emptyList(), free: (String) -> InputStream? = { null }) {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        db = Db.open(context, name)
        phone = TestHardware(temporary.root.resolve(folder).apply { mkdirs() })
        graph = testGraph(context, db, scope, phone, source, *more.toTypedArray(), free = free)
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
    private suspend fun allReady(id: Long) = until(id) { rows -> rows.isNotEmpty() && rows.all { it.chapter.state == State.READY } }
    private fun chapters(count: Int, from: Int = 1) = List(count) { day -> "${from + day}. Day ${from + day}" to strip.take(2).map { it.named("day ${from + day}") } }.toTypedArray()

    @Test
    fun `a cover that may not be changed is all there`() = test {
        start()
        // A page of a strip is much higher than a cover.
        val page = strip.maxBy { BitmapFactory.decodeByteArray(it, 0, it.size).run { height * 100 / width } }
        val drawn = BitmapFactory.decodeByteArray(page, 0, page.size)
        assertThat(drawn.height * 2).isGreaterThan(drawn.width * 3)
        suspend fun cover(title: String, license: String): Bitmap {
            source.put(title, *chapters(1))
            source.swapped["cover/$title"] = page
            source.licenseUrl = "https://creativecommons.org/licenses/$license/4.0/"
            val id = downloads.take(offer(title), Keep.ALL, newToo = false)
            withTimeout(60_000) { library.series(id).first { it!!.coverOf == 0L } }
            // What a chapter has as its first page doesn't take its place either.
            allReady(id)
            return BitmapFactory.decodeFile(library.covers.cover(id).path)
        }
        val whole = cover("Winter Line", "by-nc-nd")
        val side = (480 - 720 * drawn.width / drawn.height) / 2
        assertThat(whole.width to whole.height).isEqualTo(480 to 720)
        assertThat(listOf(2, side - 4, side + 4, 240, 475 - side, 477).map { Color.alpha(whole.getPixel(it, 360)) > 128 }).isEqualTo(listOf(false, false, true, true, true, false))
        val cut = cover("Moss Kingdom", "by-sa")
        assertThat(Color.alpha(cut.getPixel(2, 360))).isEqualTo(255)
    }

    @Test
    fun `a whole series arrives in order, and every page is looked at before it counts as ready`() = test {
        start()
        source.put("The Lantern Courier", "1. The last letter" to strip, "2. The bridge is out" to samplePages("The bridge is out"), "3. The wrong address" to samplePages("The wrong address"))
        val offer = offer("lantern")
        assertThat(offer.here).isEmpty()
        val id = downloads.take(offer, Keep.ALL, newToo = true)
        val rows = allReady(id)
        assertThat(rows.map { it.chapter.number }).containsExactly("1", "2", "3").inOrder()
        assertThat(rows.map { it.chapter.title }).containsExactly("The last letter", "The bridge is out", "The wrong address").inOrder()
        assertThat(rows.map { it.chapter.pages }).containsExactly(6, 6, 6)
        assertThat(source.asked.map { it.substringBefore('/') }.distinct()).containsExactlyElementsIn(source.series.values.single().map { it.id }).inOrder()

        val series = library.seriesNow(id)!!
        assertThat(series.shape).isEqualTo(Shape.STRIP)
        withTimeout(60_000) { library.series(id).first { it!!.coverOf == 0L } }
        assertThat(downloads.origin(id).first()!!.credit).contains("Hana Seo")
        library.openWhole(rows[1].chapter).use { opened ->
            val (_, page) = opened.slots[3] as yomu.comic.Slot.File
            assertThat(page.read()).isEqualTo(samplePages("The bridge is out")[3])
        }
        // Now all of it is here, and the source has nothing more to offer.
        assertThat(offer("lantern").here).hasSize(3)
    }

    @Test
    fun `a chapter that had arrived when the app ended is looked at after the next start`() = test {
        start()
        source.put("Salt Tower", *chapters(2))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        val last = allReady(id).last().chapter
        db.library().checkAgain(last.id)
        shutDown()
        start()
        allReady(id)
    }

    /** Android hands out no row above 2 MB. The downloader can't write one any more, but a phone may still have one. */
    @Test
    fun `a note that is too long to be read back does not keep the downloads from starting, nor what is here from opening`() = test {
        start()
        source.put("Salt Tower", *chapters(1))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        allReady(id)
        withContext(Dispatchers.IO) { db.downloads().write(listOf(Note("c/000000000000000000000000", "x".repeat(3_000_000)))) }
        shutDown()
        start()
        library.openWhole(rows(id).single().chapter).use { assertThat(it.slots).hasSize(2) }
        source.put("Winter Line", *chapters(1))
        allReady(downloads.take(offer("winter"), Keep.ALL, newToo = true))
    }

    @Test
    fun `cut and refused pages are asked for again, and nothing is ready before they are here`() = test {
        start()
        source.put("Salt Tower", *chapters(2))
        source.cut += "salt-tower-1.-day-1/2"
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        withTimeout(60_000) { while (source.asked.count { it == "salt-tower-1.-day-1/2" } < 3) delay(20) }
        assertThat(rows(id)[0].chapter.state).isEqualTo(State.AWAY)
        val status = downloads.status.value.getValue(rows(id)[0].chapter.download!!)
        assertThat(status.state).isEqualTo(Stage.WANTED)
        source.cut.clear()
        allReady(id)
    }

    @Test
    fun `without internet it waits, and it goes on by itself`() = test {
        start()
        source.put("Salt Tower", *chapters(3))
        phone.net.value = Net(online = false, wifi = false)
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        withTimeout(60_000) { downloads.status.first { all -> all.size == 3 && all.values.all { it.why == Why.NO_CONNECTION } } }
        phone.net.value = Net(online = true, metered = true, wifi = false)
        withTimeout(60_000) { downloads.status.first { all -> all.values.all { it.why == Why.NEEDS_WIFI } } }
        assertThat(source.asked).isEmpty()
        downloads.mobileOnce.value = true
        allReady(id)
    }

    @Test
    fun `only what was picked is downloaded, and the rest can be fetched later`() = test {
        start()
        source.put("Salt Tower", *chapters(4))
        val offer = offer("salt")
        val id = downloads.take(offer, Keep.PICKED, newToo = true, picked = offer.list.chapters.slice(1..2).mapTo(HashSet()) { it.key })
        val rows = until(id) { rows -> rows.count { it.chapter.state == State.READY } == 2 }
        assertThat(rows.map { it.chapter.state }).containsExactly(State.AWAY, State.READY, State.READY, State.AWAY).inOrder()
        assertThat(rows[0].chapter.bytes).isEqualTo(strip.take(2).sumOf { it.named("day 1").size })
        assertThat(offer("salt").here).hasSize(2)
        // Reading brings the next two in every comic, and nothing else.
        downloads.reading(id, rows[2].chapter.id)
        until(id) { it[3].chapter.state == State.READY }
        assertThat(rows(id)[0].chapter.state).isEqualTo(State.AWAY)
    }

    @Test
    fun `the next twenty stay ready while someone reads`() = test {
        start()
        source.put("Moss Kingdom", *chapters(30).map { (name, pages) -> name to pages.take(1) }.toTypedArray())
        val id = downloads.take(offer("moss"), Keep.NEXT, newToo = true)
        val rows = until(id) { rows -> rows.count { it.chapter.state == State.READY } == 20 }
        assertThat(rows.map { it.chapter.state == State.READY }).isEqualTo(List(30) { it < 20 })
        library.setRead(library.seriesNow(id)!!, rows.take(3).map { it.chapter }, true)
        downloads.reading(id, rows[3].chapter.id)
        until(id) { now -> now.count { it.chapter.state == State.READY } == 23 }
        delay(300)
        assertThat(rows(id).count { it.chapter.state == State.READY }).isEqualTo(23)
    }

    @Test
    fun `as many stay ready as somebody has chosen`() = test {
        start()
        source.put("Moss Kingdom", *chapters(30).map { (name, pages) -> name to pages.take(1) }.toTypedArray())
        val id = downloads.take(offer("moss"), Keep.NEXT, newToo = true, ahead = 5)
        val rows = until(id) { rows -> rows.count { it.chapter.state == State.READY } == 5 }
        library.setRead(library.seriesNow(id)!!, rows.take(2).map { it.chapter }, true)
        downloads.reading(id, rows[2].chapter.id)
        until(id) { now -> now.count { it.chapter.state == State.READY } == 7 }
        assertThat(downloads.choose(id, Keep.NEXT, newToo = true, ahead = 10).gone).isEmpty()
        until(id) { now -> now.count { it.chapter.state == State.READY } == 12 }
        delay(300)
        assertThat(rows(id).map { it.chapter.state == State.READY }).isEqualTo(List(30) { it < 12 })
    }

    @Test
    fun `who wants fewer chapters than before gets no more than that`() = test {
        start()
        source.put("Moss Kingdom", *chapters(30).map { (name, pages) -> name to pages.take(1) }.toTypedArray())
        source.most = 0
        val id = downloads.take(offer("moss"), Keep.ALL, newToo = true)
        suspend fun queue(size: Int) = withTimeout(60_000) { downloads.status.first { it.size == size } }
        queue(30)
        val before = downloads.origin(id).first()!!
        val over = downloads.choose(id, Keep.NEXT, newToo = true, ahead = 5).gone
        assertThat(over.map { it.number }).isEqualTo((6..30).map { "$it" })
        queue(5)
        // And back, with one tap.
        downloads.goOn(before, over)
        queue(30)
        assertThat(downloads.origin(id).first()).isEqualTo(before)

        // What somebody has picked by hand stays, whatever is chosen for the series.
        downloads.choose(id, Keep.NEXT, newToo = true, ahead = 5)
        downloads.get(id, listOf(rows(id)[19].chapter))
        assertThat(downloads.choose(id, Keep.PICKED, newToo = true).gone).hasSize(5)
        assertThat(queue(1).values.single().label.key).isEqualTo(rows(id)[19].chapter.download)
        // The others come again when it is their turn.
        downloads.choose(id, Keep.NEXT, newToo = true, ahead = 10)
        source.most = Int.MAX_VALUE
        until(id) { now -> now.count { it.chapter.state == State.READY } == 11 }
    }

    @Test
    fun `chapters that are here as files are not downloaded a second time`() = test {
        start()
        val card = temporary.newFolder("Comics")
        card.putCbz("Salt Tower/Salt Tower 002.cbz", *numbered(strip))
        card.putCbz("Salt Tower/Salt Tower 004.cbz", *numbered(strip))
        library.addFolder(TestStorage.show(card))
        val files = library.shelf.first().single().series.id
        source.put("Salt Tower", *chapters(3))
        val offer = offer("salt")
        assertThat(offer.here.map { it.chapter }).containsExactly("salt-tower-2.-day-2")
        assertThat(downloads.take(offer, Keep.ALL, newToo = true)).isEqualTo(files)
        val rows = allReady(files)
        assertThat(rows.map { it.chapter.number to it.chapter.kind }).containsExactly("1" to Kind.DOWNLOAD, "2" to Kind.ZIP, "3" to Kind.DOWNLOAD, "4" to Kind.ZIP).inOrder()
        assertThat(source.asked.map { it.substringBefore('/') }.toSet()).containsExactly("salt-tower-1.-day-1", "salt-tower-3.-day-3")

        // Yomu looks at its folders again and again. The downloads aren't in any of them, and stay all the same.
        library.lookAgain()
        assertThat(allReady(files)).hasSize(4)
    }

    @Test
    fun `a file takes the place of a chapter that is still in the queue`() = test {
        start()
        source.put("Salt Tower", *chapters(3))
        source.most = 0
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        library.keepPlace(library.seriesNow(id)!!, rows(id)[1].chapter, 1, 0.5, 0.7, finished = false)
        val card = temporary.newFolder("Comics")
        card.putCbz("Salt Tower/Salt Tower 002.cbz", *numbered(strip))
        library.addFolder(TestStorage.show(card))
        val rows = until(id) { it[1].chapter.state == State.READY }
        assertThat(rows.map { it.chapter.kind }).containsExactly(Kind.DOWNLOAD, Kind.ZIP, Kind.DOWNLOAD).inOrder()
        assertThat(rows[1].part).isEqualTo(0.7)
        withTimeout(60_000) { downloads.status.first { it.size == 2 } }
    }

    @Test
    fun `what was taken off the phone stays away until someone asks for it, and what was read of it stays`() = test {
        start()
        source.put("Salt Tower", *chapters(3))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        val rows = allReady(id)
        library.setRead(library.seriesNow(id)!!, listOf(rows[0].chapter), true)
        downloads.remove(listOf(rows[0].chapter, rows[1].chapter))
        val after = until(id) { now -> now.count { it.chapter.state == State.AWAY } == 2 }
        assertThat(after[0].isRead).isTrue()
        assertThat(phone.folder.walk().count { it.extension == "jpg" }).isEqualTo(2)
        source.put("Salt Tower", *chapters(4))
        assertThat(downloads.lookForNew(rightNow = true)).isEqualTo(1)
        until(id) { it.size == 4 && it[3].chapter.state == State.READY }
        assertThat(rows(id).map { it.chapter.state }).containsExactly(State.AWAY, State.AWAY, State.READY, State.READY).inOrder()
        downloads.get(id, listOf(rows(id)[1].chapter))
        until(id) { it[1].chapter.state == State.READY }
    }

    @Test
    fun `an empty list or a server that is off takes nothing away`() = test {
        start()
        source.put("Salt Tower", *chapters(2))
        val id = downloads.take(offer("salt"), Keep.PICKED, newToo = true)
        source.series["Salt Tower"] = emptyList()
        downloads.lookForNew(rightNow = true)
        assertThat(rows(id)).hasSize(2)
        source.trouble = IOException("off")
        assertThat(downloads.lookForNew(rightNow = true)).isEqualTo(0)
        assertThat(rows(id)).hasSize(2)
        // It has them again, and the list is the same as before the trouble.
        source.trouble = null
        source.put("Salt Tower", *chapters(2))
        assertThat(downloads.lookForNew(rightNow = true)).isEqualTo(0)
    }

    @Test
    fun `it goes on where it was after the app was closed`() = test {
        start()
        source.put("Salt Tower", *chapters(4))
        source.most = 3
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        until(id) { it[0].chapter.state == State.READY }
        // Asked for isn't here yet: the third page has to be on the disk before the app goes.
        withTimeout(60_000) { downloads.status.first { all -> all.values.filter { it.state == yomu.engine.State.WANTED }.sumOf { it.done } == 1 } }
        shutDown()
        val before = source.asked.size
        source.most = Int.MAX_VALUE
        start()
        allReady(id)
        // The page of the second chapter that had arrived isn't fetched again.
        assertThat(source.asked.drop(before)).doesNotContain("salt-tower-1.-day-1/1")
        assertThat(source.asked.drop(before)).hasSize(5)
    }

    @Test
    fun `a chapter that is ready can be opened in the first moment of the app`() = test {
        start()
        source.put("Salt Tower", *chapters(1))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        allReady(id)
        repeat(5) {
            shutDown()
            start()
            library.openWhole(rows(id).single().chapter).use { opened -> assertThat(opened.slots).hasSize(2) }
        }
    }

    @Test
    fun `files that disappeared are noticed at the start`() = test {
        start()
        source.put("Salt Tower", *chapters(2))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        allReady(id)
        shutDown()
        phone.folder.resolve("library").listFiles()!!.first().deleteRecursively()
        start()
        val rows = until(id) { now -> now.count { it.chapter.state == State.AWAY } == 1 }
        // Nobody asked for it again, so it isn't fetched.
        delay(300)
        assertThat(rows(id).map { it.chapter.state }).isEqualTo(rows.map { it.chapter.state })
        assertThat(db.downloads().waiting()).isEmpty()
        downloads.get(id, rows.map { it.chapter }.filter { it.state == State.AWAY })
        allReady(id)
    }

    @Test
    fun `on a new phone the comics are there, and chapters come only once somebody asks for them`() = test {
        start()
        source.put("Salt Tower", *chapters(4))
        val id = downloads.take(offer("salt"), Keep.NEXT, newToo = true, ahead = 2)
        until(id) { rows -> rows.count { it.chapter.state == State.READY } == 2 }
        shutDown()
        // Android takes the library along, but not the pages.
        start(folder = "new phone")
        assertThat(withTimeout(60_000) { library.waiting.first { it != null } }!!.let { it.ids to it.why }).isEqualTo(setOf(id) to Waiting.MOVED)
        until(id) { rows -> rows.all { it.chapter.state == State.AWAY } }
        val asked = source.asked.size
        source.put("Salt Tower", *chapters(5))
        assertThat(downloads.lookForNew(rightNow = true)).isEqualTo(1)
        delay(300)
        assertThat(source.asked).hasSize(asked)
        shutDown()
        start(folder = "new phone")
        assertWithMessage("it isn't forgotten").that(withTimeout(60_000) { library.waiting.first { it != null } }!!.ids).containsExactly(id)
        downloads.getNext()
        until(id) { rows -> rows.map { it.chapter.state == State.READY } == listOf(true, true, false, false, false) }
        withTimeout(60_000) { library.waiting.first { it == null } }
    }

    @Test
    fun `a comic that waits on a new phone goes on once somebody has chosen what comes, also if nothing is missing`() = test {
        start()
        val (moss, kite) = listOf("Moss Kingdom", "Kite Season").map { title ->
            source.put(title, *chapters(1))
            downloads.take(offer(title), Keep.ALL, newToo = false).also { allReady(it) }
        }
        withContext(Dispatchers.IO) { db.downloads().wait(setOf(moss, kite), Waiting.MOVED) }
        downloads.followNew(moss, false)
        assertThat(db.downloads().waiting()).containsExactly(moss, kite)
        downloads.followNew(moss, true)
        assertThat(db.downloads().waiting()).containsExactly(kite)
        downloads.choose(kite, Keep.ALL, newToo = true)
        assertThat(db.downloads().waiting()).isEmpty()
    }

    @Test
    fun `a comic that waits and was taken out of the library stays away, and one that somebody reads goes on`() = test {
        start()
        val (moss, kite) = listOf("Moss Kingdom", "Kite Season").map { title ->
            source.put(title, *chapters(2))
            downloads.begin(offer(title), emptySet(), Choice(Keep.ALL, newToo = true, count = 0)).series
        }
        withContext(Dispatchers.IO) { db.downloads().wait(setOf(moss, kite), Waiting.MOVED) }
        library.remove(moss)
        downloads.open(rows(kite).first().chapter, this)
        assertWithMessage("whoever reads a chapter of it has asked for it").that(db.downloads().waiting()).containsExactly(moss)
        downloads.getNext()
        assertWithMessage("nobody wants this one").that(downloads.status.value.keys.map { it.series }.toSet()).containsExactly("Kite Season")
        assertThat(db.downloads().waiting()).containsExactly(moss)
    }

    @Test
    fun `it says how much room is missing for all that waits`() {
        start()
        assertThat(downloads.missing(bytes = 100_000_000, largest = 0, free = 61_000_000)).isEqualTo(40_000_000)
        assertWithMessage("a file is there twice while it is unpacked").that(downloads.missing(bytes = 100_000_000, largest = 50_000_000, free = 61_000_000)).isEqualTo(90_000_000)
        assertThat(downloads.missing(bytes = 100_000_000, largest = 0, free = 38_000_000_000)).isEqualTo(0)
    }

    @Test
    fun `a page that the server only has damaged is named, and the others can be read`() = test {
        start()
        source.put("Salt Tower", *chapters(1))
        source.swapped["salt-tower-1.-day-1/2"] = "<html>Not found</html>".toByteArray()
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        withTimeout(60_000) { downloads.status.first { all -> all.values.single().let { it.done == 1 && it.why != null } } }
        assertThat(rows(id).single().chapter.state).isEqualTo(State.AWAY)
        val opened = library.files.open(rows(id).single().chapter)
        assertThat(opened.slots.map { it is yomu.comic.Slot.File }).containsExactly(true, false).inOrder()
        source.swapped.clear()
        downloads.engine.retry(listOf(rows(id).single().chapter.download!!))
        allReady(id)
    }

    @Test
    fun `what is asked for again while it can still be taken back stays`() = test {
        start()
        source.put("Salt Tower", *chapters(5))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        val rows = allReady(id).map { it.chapter }
        source.asked.clear()
        val going = downloads.removeSoon(rows)
        // Whoever looks at the source in the meantime can have them all again.
        assertThat(offer("salt").here).isEmpty()
        downloads.get(id, listOf(rows[0]))
        downloads.open(rows[1], loaded = 1)
        downloads.reading(id, rows[2].id)
        assertThat(downloads.leaving.value).containsExactly(rows[3].id, rows[4].id)
        going.finish()
        val after = until(id) { now -> now.count { it.chapter.state == State.AWAY } == 2 }
        assertThat(after.map { it.chapter.state == State.READY }).containsExactly(true, true, true, false, false).inOrder()
        withTimeout(60_000) { downloads.leaving.first { it.isEmpty() } }
        assertThat(phone.folder.walk().count { it.extension == "jpg" }).isEqualTo(6)
        // Asked for in the very moment in which they go.
        downloads.removeSoon(rows.take(3)).finish()
        downloads.take(offer("salt"), Keep.ALL, newToo = true)
        assertThat(allReady(id)).hasSize(5)
    }

    /** What somebody sees of the line, such as "Moss Kingdom 1". */
    private fun line() = downloads.status.value.values.filter { it.state == Stage.WANTED }.sortedWith(compareBy({ it.lane }, { it.place })).map { "${it.label.seriesTitle} ${it.label.number}" }
    private fun stagedPages() = phone.folder.walk().count { it.extension == "jpg" }

    @Test
    fun `what was stopped comes back with its pages and in its old place`() = test {
        start()
        source.put("Moss Kingdom", *chapters(3))
        source.put("Salt Tower", *chapters(3, from = 11))
        source.letThrough("Moss Kingdom", 1, pages = 1)
        val moss = downloads.take(offer("moss"), Keep.ALL, newToo = false)
        val salt = downloads.take(offer("salt"), Keep.ALL, newToo = false)
        val before = (1..3).map { "Moss Kingdom $it" } + (11..13).map { "Salt Tower $it" }
        withTimeout(60_000) { downloads.status.first { now -> now.values.sumOf { it.done } == 1 } }
        assertThat(line()).isEqualTo(before)

        val waiting = downloads.stop(moss)
        assertThat(waiting).hasSize(3)
        assertThat(line()).isEqualTo(before.drop(3))
        // The others have their turn now. Nothing more comes of what was stopped.
        val first = downloads.engine.chapters.value.entries.sortedBy { it.value.place }.take(3).map { it.key.series }
        assertThat(first.distinct()).containsExactly("Salt Tower")
        val more = downloads.stop(salt)
        assertThat(line()).isEmpty()
        // What was already on its way to the server still gets there.
        delay(300)
        source.most = Int.MAX_VALUE
        source.asked.clear()
        delay(600)
        assertThat(source.asked).isEmpty()

        source.letThrough("Moss Kingdom", 1, pages = 1)
        downloads.getBack(moss, waiting)
        assertThat(line()).isEqualTo(before.take(3))
        assertThat(downloads.status.value.values.sumOf { it.done }).isEqualTo(1)
        downloads.getBack(salt, more)
        assertThat(line()).isEqualTo(before)
        source.asked.clear()
        source.most = Int.MAX_VALUE
        allReady(moss)
        allReady(salt)
        // The page that was here before didn't come a second time.
        assertThat(source.asked).doesNotContain("moss-kingdom-1.-day-1/1")
    }

    @Test
    fun `chapters that were stopped are off the phone once nobody can undo it`() = test {
        start()
        source.put("Moss Kingdom", *chapters(3))
        source.letThrough("Moss Kingdom", 1, pages = 1)
        val id = downloads.take(offer("moss"), Keep.ALL, newToo = false)
        withTimeout(60_000) { downloads.status.first { now -> now.values.sumOf { it.done } == 1 } }
        val waiting = downloads.stop(id)
        assertThat(stagedPages()).isEqualTo(1)
        // One of them is asked for again, with the button in its own row.
        downloads.get(id, waiting.drop(2))
        downloads.undoIsOver()
        withTimeout(60_000) { downloads.engine.chapters.first { it.size == 1 } }
        withTimeout(60_000) { while (stagedPages() > 0) delay(20) }
        assertThat(line()).containsExactly("Moss Kingdom 3")
        // Who comes too late still gets them, from the first page on.
        source.most = Int.MAX_VALUE
        downloads.getBack(id, waiting)
        allReady(id)
    }

    @Test
    fun `a removal goes on after the next start if the app was closed before it was over`() = test {
        start()
        source.put("Moss Kingdom", *chapters(6))
        source.put("Salt Tower", *chapters(3, from = 11))
        val id = downloads.take(offer("moss"), Keep.NEXT, newToo = false, ahead = 4)
        val rows = until(id) { rows -> rows.count { it.chapter.state == State.READY } == 4 }.map { it.chapter }
        source.most = 0
        val salt = downloads.take(offer("salt"), Keep.ALL, newToo = false)
        downloads.stop(salt)
        downloads.removeSoon(rows.slice(1..2), comeBack = setOf(rows[2].id))
        // Taken back, so it stays.
        downloads.removeSoon(rows.slice(3..3)).undo()
        withTimeout(60_000) { while (db.downloads().partings().size != 5) delay(20) }
        assertThat(rows(id).count { it.chapter.state == State.READY }).isEqualTo(4)
        shutDown()

        start()
        val after = until(id) { now -> now.count { it.chapter.state == State.AWAY } == 4 }
        assertThat(after.map { it.chapter.state == State.READY }).containsExactly(true, false, false, true, false, false).inOrder()
        assertThat(after.map { it.chapter.dropped }).containsExactly(false, true, false, false, false, false).inOrder()
        assertThat(downloads.status.value.keys.map { it.series }.distinct()).containsExactly("Moss Kingdom")
        withTimeout(60_000) { while (db.downloads().partings().isNotEmpty()) delay(20) }
        assertThat(stagedPages()).isEqualTo(4)
    }

    @Test
    fun `a choice says what comes because of it, and can be taken back`() = test {
        start()
        source.put("Moss Kingdom", *chapters(12))
        source.most = 0
        val offer = offer("moss")
        val id = downloads.take(offer, Keep.PICKED, newToo = false, picked = offer.list.chapters.take(2).mapTo(HashSet()) { it.key })
        downloads.remove(rows(id).slice(3..3).map { it.chapter })
        val before = downloads.origin(id).first()!!
        val chosen = downloads.choose(id, Keep.NEXT, newToo = true, ahead = 6)
        assertThat(chosen.gone).isEmpty()
        assertThat(chosen.added.map { it.number }).containsExactly("3", "4", "5", "6").inOrder()
        assertThat(line()).hasSize(6)
        downloads.goOn(before, chosen.gone, downloads.origin(id).first(), chosen.added)
        assertThat(line()).containsExactly("Moss Kingdom 1", "Moss Kingdom 2").inOrder()
        assertThat(downloads.origin(id).first()).isEqualTo(before)
        assertThat(rows(id).filter { it.chapter.dropped }.map { it.chapter.number }).containsExactly("4")
        assertThat(downloads.choose(id, Keep.ALL, newToo = true).added).hasSize(10)
        // Who has chosen something else since keeps it, with everything that came of it.
        val all = downloads.origin(id).first()!!
        val fewer = downloads.choose(id, Keep.NEXT, newToo = true, ahead = 3)
        assertThat(fewer.gone).hasSize(9)
        downloads.goOn(before, emptyList(), all, rows(id).map { it.chapter })
        assertThat(line()).hasSize(3)
    }

    @Test
    fun `off is a choice too, and undo takes it back`() = test {
        start()
        source.put("Moss Kingdom", *chapters(6))
        val offer = offer("moss")
        val id = downloads.begin(offer, setOf(offer.list.chapters[0].key), null).series
        val before = downloads.origin(id).first()!!
        assertThat(before.wished).isNull()
        suspend fun wished() = downloads.origin(id).first()!!.wished
        downloads.choose(id, Keep.PICKED, newToo = false)
        assertThat(wished()).isEqualTo(10)
        downloads.goOn(before, emptyList())
        assertThat(downloads.origin(id).first()).isEqualTo(before)
        downloads.stop(id, forGood = true)
        assertThat(wished()).isEqualTo(10)
        downloads.goOn(before, emptyList())
        downloads.followNew(id, false)
        assertThat(wished()).isEqualTo(10)
        downloads.goOn(before, emptyList())
        // The number is the one that it had, where there was one.
        downloads.choose(id, Keep.NEXT, newToo = false, ahead = 5)
        assertThat(wished()).isEqualTo(5)
        db.downloads().wish(id, null)
        downloads.stop(id, forGood = true)
        assertThat(wished()).isEqualTo(5)
        // Nothing changes a number that somebody has chosen.
        downloads.choose(id, Keep.NEXT, newToo = false, ahead = 20)
        assertThat(wished()).isEqualTo(5)
    }

    @Test
    fun `a new start still knows how fast it was, and how much room the line takes up`() = test {
        start()
        source.put("Moss Kingdom", *chapters(1))
        source.put("Salt Tower", *chapters(4, from = 11))
        assertThat(downloads.speed.value).isEqualTo(0)
        allReady(downloads.take(offer("moss"), Keep.ALL, newToo = false))
        withTimeout(60_000) { while (db.downloads().note("speed") == null) delay(20) }
        source.most = 0
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = false)
        assertThat(line()).hasSize(4)
        shutDown()

        start()
        withTimeout(60_000) { downloads.speed.first { it > 0 } }
        withTimeout(60_000) { downloads.status.first { it.size == 5 } }
        assertThat(downloads.engine.pace.value.run { bytesPerSecond to bytesLeft }).isEqualTo(0L to 0L)
        val pages = source.series.getValue("Salt Tower").flatMap { it.pages }
        assertThat(downloads.promised.first()).isEqualTo(pages.sumOf { it.size.toLong() })
        // What has come takes up its room already.
        source.letThrough("Salt Tower", 1, pages = 1)
        withTimeout(60_000) { downloads.promised.first { it == pages.drop(1).sumOf { page -> page.size.toLong() } } }
        // And what was stopped won't take any.
        downloads.stop(id)
        withTimeout(60_000) { downloads.promised.first { it == 0L } }
    }

    @Test
    fun `whoever comes back into a line stands behind the one that was before`() {
        assertThat(weave(listOf("a", "b"), listOf("x", "a", "y", "z", "b", "w"))).containsExactly("x", "a", "y", "z", "b", "w").inOrder()
        // The line has changed meanwhile.
        assertThat(weave(listOf("b", "new", "a"), listOf("a", "x", "b", "y"))).containsExactly("b", "y", "new", "a", "x").inOrder()
        assertThat(weave(emptyList<String>(), listOf("a", "b"))).containsExactly("a", "b").inOrder()
        assertThat(weave(listOf("a"), emptyList())).containsExactly("a")
    }

    /** The list with colors for each of its comics, as the real one has them. */
    private fun lit(shelf: TestShelf): (String) -> InputStream? = { path ->
        if (path != "list.json") shelf(path) else shelf(path)!!.reader().readText().replace("\"finished\":", "\"light\":{\"rule\":${ComicLight.RULE},\"page\":120,\"pageStrength\":0.05,\"lamp\":40,\"lampStrength\":0.12},\"finished\":").byteInputStream()
    }
    private val listed = ComicLight(120f, .05f, 40f, .12f)
    private fun moss(license: String = "CC BY 4.0") = lit(TestShelf(source, TestShelf.Comic("Moss Kingdom", listOf("Fantasy"), 2, license, hasScene = true)))
    private suspend fun withListScene(id: Long) = withTimeout(60_000) { library.series(id).first { it!!.sceneOf != null } }!!

    @Test
    fun `a comic from the list has the colors and the large picture of the list, whatever else comes`() = test {
        start(free = moss())
        source.put("Moss Kingdom", *chapters(2))
        val offer = offer("moss")
        val id = downloads.begin(offer, offer.list.chapters.mapTo(HashSet()) { it.key }, null).series
        assertThat(library.seriesNow(id)!!.light).isEqualTo(listed)
        val scene = withListScene(id).scene
        val picture = library.covers.scene(id).readBytes()
        allReady(id)
        until(id) { rows -> rows.all { it.chapter.picture != 0 } }
        withTimeout(60_000) { library.series(id).first { it!!.coverOf == 0L } }
        library.saveCover(id, strip[3], of = 0)
        val after = library.seriesNow(id)!!
        assertThat(after.light to after.scene).isEqualTo(listed to scene)
        assertThat(library.covers.scene(id).readBytes()).isEqualTo(picture)
    }

    @Test
    fun `a comic that was here before gets the colors and the large picture of the list after a start`() = test {
        start()
        source.put("Moss Kingdom", *chapters(2))
        source.put("Salt Tower", *chapters(1, from = 11))
        val id = downloads.take(offer("moss"), Keep.ALL, newToo = false)
        val other = downloads.take(offer("salt"), Keep.ALL, newToo = false)
        for (series in listOf(id, other)) {
            allReady(series)
            until(series) { rows -> rows.all { it.chapter.picture != 0 } }
        }
        val before = library.seriesNow(id)!!
        val own = library.seriesNow(other)!!
        val picture = library.covers.scene(id).readBytes()
        assertThat(before.light).isNotEqualTo(listed)
        assertThat(before.sceneOf).isNull()
        shutDown()

        start(free = moss())
        assertThat(withListScene(id).light).isEqualTo(listed)
        assertThat(library.covers.scene(id).readBytes()).isNotEqualTo(picture)
        assertThat(library.seriesNow(other)!!).isEqualTo(own)
        shutDown()
        // Only the colors have changed in the list since. That doesn't need the downloader.
        start(free = moss())
        db.library().tones(id, 1f, 0f, 2f, 0f, ComicLight.RULE)
        library.check()
        withTimeout(60_000) { library.series(id).first { it!!.light == listed } }
    }

    @Test
    fun `a comic that may not be changed comes in while the pictures of others are made`() = test {
        start()
        source.put("Kite", *chapters(1))
        val other = downloads.take(offer("kite"), Keep.ALL, newToo = false)
        allReady(other)
        source.licenseUrl = "https://creativecommons.org/licenses/by-nd/4.0/"
        for (i in 1..8) source.put("Moss $i", *chapters(1))
        val offers = (1..8).map { offer("moss $it") }
        // It holds the same lock and then writes. Each of the two once waited for the other, and nothing could be saved any more.
        val making = scope.launch { while (isActive) library.saveCover(other, strip[0], 0) }
        for (offer in offers) withTimeout(60_000) { downloads.begin(offer, emptySet(), null) }
        making.cancel()
        assertThat(library.shelf.first { it.size == 9 }).hasSize(9)
    }

    @Test
    fun `a yes to mobile data ends when the phone leaves a Wi-Fi that costs something`() = test {
        start()
        phone.net.value = Net(online = true, metered = true, wifi = true)
        delay(100)
        downloads.mobileOnce.value = true
        delay(100)
        assertThat(downloads.mobileOnce.value).isTrue()
        phone.net.value = Net(online = true, metered = true, wifi = false)
        withTimeout(60_000) { downloads.mobileOnce.first { !it } }
        // On mobile data it holds for as long as that lasts.
        downloads.mobileOnce.value = true
        delay(100)
        assertThat(downloads.mobileOnce.value).isTrue()
    }

    @Test
    fun `nothing is cut out of the large picture of a comic that may not be changed`() = test {
        source.licenseUrl = "https://creativecommons.org/licenses/by-nd/4.0/"
        start(free = moss("CC BY-ND 4.0"))
        source.put("Moss Kingdom", *chapters(1))
        val id = downloads.take(offer("moss"), Keep.ALL, newToo = false)
        allReady(id)
        withTimeout(60_000) { library.series(id).first { it!!.coverOf == 0L } }
        delay(300)
        val series = library.seriesNow(id)!!
        assertThat(series.light to series.sceneOf).isEqualTo(listed to null)
        assertThat(library.covers.scene(id).exists()).isFalse()
    }

    @Test
    fun `files that were joined with the list have their own colors and picture again after undo`() = test {
        start(free = moss())
        val card = temporary.newFolder("Comics")
        card.putCbz("Moss Kingdom/Moss Kingdom 001.cbz", *numbered(strip))
        source.put("Moss Kingdom", *chapters(2))
        val tree = TestStorage.show(card)
        library.files.near += tree.authority!!
        library.addFolder(tree)
        val before = withTimeout(60_000) { library.shelf.first { shelf -> shelf.singleOrNull()?.series?.let { it.scene > 0 && it.tones != null } == true } }.single().series
        val picture = library.covers.scene(before.id).readBytes()
        val offer = offer("moss")
        val begun = downloads.begin(offer, setOf(offer.list.chapters[1].key), null)
        assertThat(begun.series).isEqualTo(before.id)
        assertThat(withListScene(before.id).light).isEqualTo(listed)
        downloads.takeBack(begun)
        withTimeout(60_000) { library.series(before.id).first { it!!.scene > 0 && it.sceneOf == null && it.light == before.light } }
        assertThat(library.covers.scene(before.id).readBytes()).isEqualTo(picture)
    }

    @Test
    fun `a comic that comes into the library has the colors that its cover had outside of it`() = test {
        start()
        source.put("Moss Kingdom", *chapters(2))
        val offer = offer("moss")
        val cover = offer.series.card.cover!!
        graph.pictures.get(cover)
        val light = lightOf(java.io.File("src/test/covers/Moss Kingdom.jpg").readBytes())!!
        assertThat(library.lights.of(cover)).isEqualTo(light)
        shutDown()

        // Now its server doesn't answer, and no chapter is here.
        start()
        source.refused["cover/Moss Kingdom"] = 500
        source.most = 0
        val id = downloads.take(offer("moss"), Keep.ALL, newToo = false)
        assertThat(library.seriesNow(id)!!.light).isEqualTo(light)
        assertThat(library.seriesNow(id)!!.cover).isEqualTo(0)
    }

    @Test
    fun `a comic that came with the app is in the library as soon as somebody gets it, and not before`() = test {
        start(free = moss())
        source.put("Moss Kingdom", *chapters(2))
        val item = graph.shelf.items.value.single()
        graph.shelfPictures.get(item.cover!!.page)
        val offer = downloads.look(item.series.card)
        library.check()
        library.lookAgain()
        assertThat(library.isEmpty()).isTrue()
        val begun = downloads.begin(offer, setOf(offer.list.chapters[0].key), null)
        assertThat(library.isEmpty()).isFalse()
        downloads.takeBack(begun)
        assertThat(library.isEmpty()).isTrue()
    }

    @Test
    fun `undo brings them back at once`() = test {
        start()
        source.put("Salt Tower", *chapters(2))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        val rows = allReady(id).map { it.chapter }
        val going = downloads.removeSoon(rows)
        going.undo()
        assertThat(downloads.leaving.value).isEmpty()
        going.finish()
        delay(300)
        assertThat(rows(id).map { it.chapter.state }).containsExactly(State.READY, State.READY)
    }

    @Test
    fun `what was read and removed only comes back through a button that counts it`() = test {
        start()
        source.put("Salt Tower", *chapters(4))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        val rows = allReady(id).map { it.chapter }
        library.setRead(library.seriesNow(id)!!, rows.take(2), true)
        downloads.remove(rows.take(3))
        until(id) { now -> now.count { it.chapter.state == State.AWAY } == 3 }
        source.asked.clear()
        downloads.followNew(id, false)
        downloads.followNew(id, true)
        assertThat(downloads.origin(id).first()!!.newToo).isTrue()
        delay(300)
        assertThat(source.asked).isEmpty()
        // "Next 20" in the sheet: the one that isn't read.
        downloads.choose(id, Keep.NEXT, newToo = true)
        until(id) { it[2].chapter.state == State.READY }
        downloads.choose(id, Keep.ALL, newToo = true)
        delay(300)
        assertThat(rows(id).map { it.chapter.state == State.READY }).containsExactly(false, false, true, true).inOrder()
        downloads.choose(id, Keep.ALL, newToo = true, again = true)
        allReady(id)
    }

    @Test
    fun `downloads that were stopped don't start again by themselves`() = test {
        start()
        source.put("Moss Kingdom", *chapters(24).map { (name, pages) -> name to pages.take(1) }.toTypedArray())
        source.most = 0
        val id = downloads.take(offer("moss"), Keep.NEXT, newToo = true)
        withTimeout(60_000) { downloads.status.first { it.size == 20 } }
        assertThat(downloads.stop(id)).hasSize(20)
        downloads.lookForNew(rightNow = true)
        assertThat(downloads.status.value).isEmpty()

        // For good means that reading doesn't bring the ones after them either.
        val before = downloads.origin(id).first()!!
        downloads.choose(id, Keep.NEXT, newToo = true)
        withTimeout(60_000) { downloads.status.first { it.size == 20 } }
        val waiting = downloads.stop(id, forGood = true)
        library.setRead(library.seriesNow(id)!!, rows(id).take(3).map { it.chapter }, true)
        downloads.reading(id, rows(id)[3].chapter.id)
        downloads.lookForNew(rightNow = true)
        assertThat(downloads.status.value).isEmpty()
        assertThat(downloads.origin(id).first()!!.keep).isEqualTo(Keep.PICKED)
        source.most = Int.MAX_VALUE
        downloads.goOn(before, waiting)
        assertThat(downloads.origin(id).first()!!.keep).isEqualTo(Keep.NEXT)
        until(id) { now -> now.count { it.chapter.state == State.READY } == 20 }
    }

    @Test
    fun `chapters that get other names at their source are the same chapters`() = test {
        start()
        source.put("Salt Tower", *chapters(4))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        val rows = allReady(id).map { it.chapter }
        library.setRead(library.seriesNow(id)!!, rows.take(2), true)
        downloads.remove(rows.take(2))
        until(id) { now -> now.count { it.chapter.state == State.AWAY } == 2 }
        source.asked.clear()
        source.put("Salt Tower", *Array(4) { "${it + 1}. Uploaded again ${it + 1}" to strip.take(2).map { page -> page.named("again $it") } })
        assertThat(downloads.lookForNew(rightNow = true)).isEqualTo(0)
        // For a while the list is without the two that were read, and then it has them again.
        val all = source.series.getValue("Salt Tower")
        source.series["Salt Tower"] = all.drop(2)
        assertThat(downloads.lookForNew(rightNow = true)).isEqualTo(0)
        source.series["Salt Tower"] = all
        assertThat(downloads.lookForNew(rightNow = true)).isEqualTo(0)
        delay(300)
        assertThat(source.asked).isEmpty()
        assertThat(rows(id).map { it.isRead }).containsExactly(true, true, false, false).inOrder()
    }

    @Test
    fun `a chapter that waits in the queue comes under its new name`() = test {
        start()
        source.put("Salt Tower", *chapters(3))
        source.most = 0
        val offer = offer("salt")
        val id = downloads.take(offer, Keep.PICKED, newToo = true, picked = setOf(offer.list.chapters[1].key))
        withTimeout(60_000) { downloads.status.first { it.size == 1 } }
        source.put("Salt Tower", *Array(3) { "${it + 1}. Uploaded again" to strip.take(2).map { page -> page.named("again $it") } })
        downloads.lookForNew(rightNow = true)
        assertThat(downloads.status.value.keys.map { it.chapter }).containsExactly("salt-tower-2.-uploaded-again")
        source.most = Int.MAX_VALUE
        until(id) { it[1].chapter.state == State.READY }
        assertThat(rows(id).map { it.chapter.state == State.READY }).containsExactly(false, true, false).inOrder()
    }

    @Test
    fun `a series of the same name at another source is offered whole`() = test {
        start()
        val home = TestSource("home", "My server")
        try {
            shutDown()
            start(more = listOf(home))
            source.put("Salt Tower", *chapters(2))
            home.put("Salt Tower", *chapters(3))
            val first = downloads.take(offer("salt"), Keep.ALL, newToo = true)
            allReady(first)
            val other = downloads.look(home.search("salt").items.single())
            assertThat(other.here).isEmpty()
            assertThat(downloads.take(other, Keep.PICKED, newToo = false)).isNotEqualTo(first)
        } finally {
            home.close()
        }
    }

    @Test
    fun `picking a few more doesn't end what was chosen for the series`() = test {
        start()
        source.put("Salt Tower", *chapters(3))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        val rows = allReady(id).map { it.chapter }
        downloads.remove(rows.take(2))
        until(id) { now -> now.count { it.chapter.state == State.AWAY } == 2 }
        val offer = offer("salt")
        downloads.begin(offer, setOf(offer.list.chapters[0].key), choice = null)
        until(id) { it[0].chapter.state == State.READY }
        assertThat(downloads.origin(id).first()!!.let { it.keep to it.newToo }).isEqualTo(Keep.ALL to true)
        // A series that was taken out of the library starts anew.
        library.remove(id)
        downloads.take(offer, Keep.PICKED, newToo = false, picked = setOf(offer.list.chapters[1].key))
        assertThat(downloads.origin(id).first()!!.let { it.keep to it.newToo }).isEqualTo(Keep.PICKED to false)
    }

    @Test
    fun `a chapter whose file is gone can come from its source again`() = test {
        start()
        source.put("Salt Tower", *chapters(2))
        source.most = 0
        val id = downloads.take(offer("salt"), Keep.PICKED, newToo = true)
        val card = temporary.newFolder("Comics")
        val file = card.putCbz("Salt Tower/Salt Tower 002.cbz", *numbered(strip))
        library.addFolder(TestStorage.show(card))
        until(id) { it[1].chapter.kind == Kind.ZIP && it[1].chapter.state == State.READY }
        library.rest()
        assertThat(file.delete()).isTrue()
        library.lookAgain()
        until(id) { it[1].chapter.state == State.GONE }
        // Its list is the same as the last time.
        downloads.lookForNew(rightNow = true)
        assertThat(rows(id)[1].chapter.let { it.kind to it.state }).isEqualTo(Kind.DOWNLOAD to State.AWAY)
    }

    @Test
    fun `whoever asks for new chapters of one series hears why there is no answer`() = test {
        start()
        source.put("Salt Tower", *chapters(1))
        val id = downloads.take(offer("salt"), Keep.PICKED, newToo = true)
        source.trouble = yomu.source.SourceException(yomu.source.Problem.SIGN_IN, "Sign in to this server again")
        assertThat(runCatching { downloads.lookForNew(only = id, rightNow = true) }.exceptionOrNull()).hasMessageThat().isEqualTo("Sign in to this server again")
        assertThat(downloads.lookForNew(rightNow = true)).isEqualTo(0)
    }

    /** Everything that can go wrong, in an order that nobody thought of. The number in a message is what brings it back. */
    @Test
    fun `after a bad evening every page is the one that the source has`() = test {
        for (seed in 1..6) {
            val random = Random(seed)
            source.put("Salt Tower", *List(8) { day -> "${day + 1}. Day ${day + 1}" to List(3) { page -> strip[page].named("$seed $day $page") } }.toTypedArray())
            start("bad $seed.db", "bad $seed")
            val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
            val items = source.series.getValue("Salt Tower")
            fun anyPage() = "${items.random(random).id}/${random.nextInt(3) + 1}"
            val done = ArrayList<String>()
            repeat(50) {
                when (val what = random.nextInt(10)) {
                    0, 1 -> source.cut += anyPage()
                    2 -> source.refused[anyPage()] = listOf(500, 503, 403, 404, 429).random(random)
                    3 -> source.swapped[anyPage()] = if (random.nextBoolean()) "<html>Come back later</html>".toByteArray() else strip[0].copyOf(strip[0].size / 3)
                    4 -> phone.net.value = Net(online = random.nextBoolean())
                    5 -> {
                        shutDown()
                        start("bad $seed.db", "bad $seed")
                    }
                    6 -> rows(id).random(random).chapter.let { chapter ->
                        downloads.open(chapter, loaded = 1)
                        library.keepPlace(library.seriesNow(id)!!, chapter, 1, 0.5, 0.5, finished = false)
                        if (random.nextBoolean()) downloads.close(chapter, loaded = 1)
                    }
                    7 -> downloads.pause(random.nextBoolean())
                    8 -> source.speed = listOf(0L, 0L, 400_000L).random(random)
                    9 -> {
                        source.cut.clear()
                        source.refused.clear()
                        source.swapped.clear()
                    }
                    else -> error("$what")
                }.also { _ -> done += "." }
                // Whatever is called ready is ready, in the middle of all this as well.
                for (row in rows(id)) if (row.chapter.state == State.READY) library.openWhole(row.chapter).use { opened ->
                    val pages = opened.slots.map { (it as yomu.comic.Slot.File).file.read() }
                    assertWithMessage("$seed after ${done.size}, chapter ${row.chapter.number}").that(pages.map { it.contentHashCode() }).isEqualTo(items[row.chapter.position].pages.map { it.contentHashCode() })
                }
                delay(random.nextLong(10, 120))
            }
            source.cut.clear()
            source.refused.clear()
            source.swapped.clear()
            source.speed = 0
            phone.net.value = Net(online = true)
            downloads.pause(false)
            downloads.retry(downloads.status.value.keys)
            val rows = try {
                allReady(id)
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                throw AssertionError("$seed: ${rows(id).map { it.chapter.state }} ${downloads.status.value.values.map { "${it.state} ${it.done} of ${it.total} ${it.why}" }}", e)
            }
            for (row in rows) library.openWhole(row.chapter).use { opened ->
                assertWithMessage("$seed, chapter ${row.chapter.number}").that(opened.slots.map { (it as yomu.comic.Slot.File).file.read().contentHashCode() }).isEqualTo(items[row.chapter.position].pages.map { it.contentHashCode() })
            }
            assertWithMessage("$seed: nothing is left lying around").that(phone.folder.resolve("staging").listFiles().orEmpty().toList()).isEmpty()
            shutDown()
        }
        start("after.db", "after")
    }

    @Test
    fun `two sources with the same title don't mix`() = test {
        val other = TestSource("attic", "Attic")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        db = Db.open(context, "two.db")
        phone = TestHardware(temporary.root.resolve("chapters").apply { mkdirs() })
        graph = testGraph(context, db, scope, phone, source, other)
        scope.launch { downloads.work() }
        source.put("Salt Tower", *chapters(1))
        other.put("Salt Tower", *chapters(2))
        val first = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        val second = downloads.take(downloads.look(other.search("salt").items.single()), Keep.ALL, newToo = true)
        assertThat(allReady(first)).hasSize(1)
        assertThat(allReady(second)).hasSize(2)
        assertThat(library.seriesNow(second)!!.title).isEqualTo("Salt Tower (Attic)")
        other.close()
    }

    @Test
    fun `the names of a chapter come back out of its place`() {
        val key = ChapterKey("a/b", "나 혼자만 레벨업?x=1", "10%/ä b+c")
        assertThat(downloadAt(key.place)).isEqualTo(key)
        assertThat(downloadAt("content://com.android/yomu:a/b/c")).isNull()
    }

    private var ids = 0L
    private fun offered(id: String, number: String?, title: String = "Chapter $number") = Offered(ChapterKey("s", "x", id), title, number)
    private fun List<Chapter>.saved() = map { it.copy(id = ++ids) }

    @Test
    fun `a chapter that is named after what is in it keeps its whole name`() {
        val rows = listing(1, emptyList(), listOf(offered("a", "1", "1 to 10"), offered("b", "2", "11 to 20"), offered("c", "3", "3. Rain"), offered("d", "4", "4-6")), 0).insert
        assertThat(rows.map { it.number to it.title }).containsExactly("1" to "1 to 10", "2" to "11 to 20", "3" to "Rain", "4" to "4-6").inOrder()
    }

    @Test
    fun `a list that changes keeps what was read under the same chapters`() {
        val first = listing(1, emptyList(), listOf(offered("a", "1", "Chapter 1 - Rain"), offered("b", "02"), offered("c", "2", "Other version"), offered("d", null, "Epilogue")), 0).insert.saved()
        assertThat(first.map { it.key }).containsExactly("1", "2", "2 other version", "epilogue").inOrder()
        assertThat(first.map { it.title }).containsExactly("Rain", null, "Other version", "Epilogue").inOrder()

        // Uploaded again under new names, with another title and a chapter in between. The second one is still the second one.
        val again = listing(1, first, listOf(offered("a", "1", "Chapter 1 - The rain"), offered("z", "1.5"), offered("b2", "2"), offered("d", null, "Epilogue")), 0)
        assertThat(again.delete.map { it.key }).containsExactly("2 other version")
        assertThat(again.insert.map { it.key to it.position }).containsExactly("1.5" to 1)
        assertThat(again.update.map { it.key to it.title }).containsExactly("1" to "The rain", "2" to null)
        assertThat(again.update.last().let { it.id to it.download!!.chapter }).isEqualTo(first[1].id to "b2")

        // The old one is still on the phone. One of it is enough.
        val ready = first.map { if (it.key == "2") it.copy(state = State.READY) else it }
        val kept = listing(1, ready, listOf(offered("a", "1", "Chapter 1 - Rain"), offered("b2", "2"), offered("d", null, "Epilogue")), 0)
        assertThat(kept.insert).isEmpty()
        assertThat(kept.delete.map { it.key }).containsExactly("2 other version")
    }
}
