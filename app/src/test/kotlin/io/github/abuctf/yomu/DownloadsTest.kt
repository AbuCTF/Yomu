package io.github.abuctf.yomu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.Details
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Note
import io.github.abuctf.yomu.data.PageNote
import io.github.abuctf.yomu.data.PageNotes
import io.github.abuctf.yomu.data.Progress
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.Waiting
import io.github.abuctf.yomu.data.lightOf
import io.github.abuctf.yomu.downloads.Choice
import io.github.abuctf.yomu.downloads.Offer
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.downloads.downloadAt
import io.github.abuctf.yomu.downloads.listing
import io.github.abuctf.yomu.downloads.netOf
import io.github.abuctf.yomu.downloads.place
import io.github.abuctf.yomu.downloads.weave
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.reader.LoadedChapter
import io.github.abuctf.yomu.reader.Reader
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import yomu.comic.ImageSize
import yomu.comic.Place
import yomu.comic.Shape
import yomu.comic.Slot
import yomu.engine.Net
import yomu.engine.State as Stage
import yomu.engine.Why
import yomu.source.Chapter as Offered
import yomu.source.ChapterKey
import yomu.source.ChapterList
import yomu.source.ChapterSource
import yomu.source.SeriesKey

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

    private fun start(name: String = "test.db", folder: String = "chapters", more: List<ChapterSource> = emptyList(), free: (String) -> InputStream? = { null }) {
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
    fun `what a source says about a comic stays on the phone, also when it says less later`() = test {
        start()
        source.put("Salt Tower", *chapters(2))
        source.about["Salt Tower"] = { copy(card = card.copy(otherTitles = listOf("소금 탑", "Tour de sel")), artist = "Jun Park", publisher = "Open Press", status = "Ongoing", genres = listOf("Drama", "Far away"), description = "A tower.\nOf salt.") }
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        allReady(id)
        val said = Details("Jun Park", "Open Press", "Ongoing", "A tower.\nOf salt.", "Drama\nFar away", "소금 탑\nTour de sel")
        assertThat(library.origin(id).first()!!.details).isEqualTo(said)
        assertThat(said.allGenres() to said.allTitles()).isEqualTo(listOf("Drama", "Far away") to listOf("소금 탑", "Tour de sel"))
        downloads.choose(id, Keep.NEXT, newToo = false)
        source.put("Salt Tower", *chapters(3))
        downloads.lookForNew(rightNow = true)
        assertThat(library.origin(id).first()!!.details).isEqualTo(said)
        // Its page is another one now, without most of it.
        source.about["Salt Tower"] = { copy(status = "Completed", genres = listOf("Drama")) }
        downloads.learn(id)
        val now = library.origin(id).first()!!
        assertThat(now.details).isEqualTo(said.copy(status = "Completed", genres = "Drama"))
        assertWithMessage("what was chosen").that(now.keep to now.newToo).isEqualTo(Keep.NEXT to false)
        for (trouble in listOf(IOException("off"), IllegalStateException("another page"))) {
            source.trouble = trouble
            downloads.learn(id)
            assertThat(library.origin(id).first()).isEqualTo(now)
        }
    }

    @Test
    fun `a comic from an older Yomu gets what its source says with the next look, and only once`() = test {
        start()
        source.put("Salt Tower", *chapters(2))
        val id = downloads.take(offer("salt"), Keep.ALL, newToo = true)
        allReady(id)
        suspend fun forget() = db.downloads().save(library.origin(id).first()!!.copy(details = null))
        forget()
        source.described.clear()
        // Something is wrong with that page, and the look at the chapters is as good as ever.
        source.about["Salt Tower"] = { error("another page") }
        source.put("Salt Tower", *chapters(3))
        assertThat(downloads.lookForNew(rightNow = true)).isEqualTo(1)
        assertThat(library.origin(id).first()!!.details).isNull()
        source.about["Salt Tower"] = { copy(artist = "Jun Park") }
        repeat(3) { assertThat(downloads.lookForNew(rightNow = true)).isEqualTo(0) }
        assertThat(library.origin(id).first()!!.details!!.artist).isEqualTo("Jun Park")
        assertThat(source.described).hasSize(2)
        // One that says nothing isn't asked again either.
        source.about.clear()
        forget()
        repeat(3) { downloads.lookForNew(rightNow = true) }
        assertThat(library.origin(id).first()!!.details).isEqualTo(Details(null, null, null, null, "", ""))
        assertThat(source.described).hasSize(3)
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

    private suspend fun here(id: Long) = rows(id).filter { it.chapter.state == State.READY }.map { it.chapter.number }

    /** A comic of which nothing is here and nothing comes by itself. */
    private suspend fun pick(count: Int): Long {
        source.put("Salt Tower", *chapters(count))
        return downloads.take(offer("salt"), Keep.PICKED, newToo = false)
    }

    @Test
    fun `a chapter that was only opened to be read goes again by itself`() = test {
        start()
        val id = pick(3)
        val first = rows(id).first().chapter
        downloads.letPass(first.id)
        downloads.open(first, loaded = 1)
        until(id) { it.first().chapter.state == State.READY }
        downloads.passingStays = 300
        delay(900)
        assertWithMessage("somebody has it open").that(here(id)).containsExactly("1")
        downloads.close(first, loaded = 1)
        until(id) { it.first().chapter.state == State.AWAY }
        withTimeout(60_000) { downloads.passing.first { first.id !in it } }
        assertThat(stagedPages()).isEqualTo(0)
        assertThat(source.asked.toSet()).hasSize(2)
        assertWithMessage("nobody has removed it").that(db.library().chapter(first.id)!!.dropped).isFalse()

        // One that was read to its end doesn't have to come again.
        downloads.letPass(first.id)
        downloads.open(first, loaded = 2)
        until(id) { it.first().chapter.state == State.READY }
        library.setRead(library.seriesNow(id)!!, listOf(first), true)
        downloads.close(first, loaded = 2)
        until(id) { it.first().chapter.state == State.AWAY }
        assertThat(db.library().chapter(first.id)!!.dropped).isTrue()
    }

    @Test
    fun `a chapter that was only opened stays when somebody wants all of the comic`() = test {
        start()
        val id = pick(3)
        val (first, second) = rows(id).map { it.chapter }
        suspend fun open(chapter: Chapter) {
            downloads.letPass(chapter.id)
            downloads.open(chapter, loaded = 1)
            until(id) { rows -> rows.first { it.chapter.id == chapter.id }.chapter.state == State.READY }
        }
        open(first)
        downloads.choose(id, Keep.ALL, newToo = false)
        assertThat(downloads.passing.value.left).isEmpty()
        downloads.choose(id, Keep.PICKED, newToo = false)
        downloads.remove(listOf(second))
        until(id) { it[1].chapter.state == State.AWAY }
        open(second)
        downloads.begin(id, rows(id).mapNotNullTo(HashSet()) { it.chapter.download }, Choice(Keep.ALL, newToo = false, count = 1))
        assertThat(downloads.passing.value.left).isEmpty()
        downloads.passingStays = 100
        for (chapter in listOf(first, second)) downloads.close(chapter, loaded = 1)
        allReady(id)
        delay(500)
        assertThat(here(id)).containsExactly("1", "2", "3")
    }

    @Test
    fun `whoever keeps nothing they open gets only the next one, also after a chapter that they have downloaded`() = test {
        start()
        graph.settings.change { it.copy(keepsOpened = false) }
        val id = pick(4)
        val (first, second) = rows(id).map { it.chapter }
        downloads.get(id, listOf(first))
        until(id) { it.first().chapter.state == State.READY }
        downloads.open(first, loaded = 1)
        downloads.reading(id, first.id)
        until(id) { it[1].chapter.state == State.READY }
        assertThat(downloads.passing.value.left.keys).containsExactly(second.id)
        assertThat(downloads.onlyOpened).containsExactly(second.id)
        downloads.get(id, listOf(second))
        assertWithMessage("asked for by hand").that(downloads.onlyOpened).isEmpty()
        assertThat(source.asked.none { "day-3" in it }).isTrue()
    }

    @Test
    fun `a chapter that was only opened stays if somebody keeps it or downloads it`() = test {
        start()
        val id = pick(3)
        val (first, second) = rows(id).map { it.chapter }
        for (chapter in listOf(first, second)) {
            downloads.letPass(chapter.id)
            downloads.open(chapter, loaded = 1)
        }
        until(id) { rows -> rows.take(2).all { it.chapter.state == State.READY } }
        downloads.keep(listOf(first.id))
        downloads.get(id, listOf(second))
        assertThat(downloads.passing.value.left).isEmpty()
        downloads.passingStays = 100
        for (chapter in listOf(first, second)) downloads.close(chapter, loaded = 1)
        delay(700)
        assertThat(here(id)).containsExactly("1", "2")
    }

    @Test
    fun `mobile data for a chapter that is only read doesn't keep it, and neither does a stop that was taken back`() = test {
        start()
        val id = pick(2)
        val first = rows(id).first().chapter
        source.most = 0
        downloads.letPass(first.id)
        downloads.open(first, loaded = 1)
        downloads.useMobile(id, listOf(first))
        assertThat(downloads.passing.value.left.keys).containsExactly(first.id)
        downloads.getBack(id, downloads.stop(id))
        assertThat(downloads.passing.value.left.keys).containsExactly(first.id)
        source.most = Int.MAX_VALUE
        until(id) { it.first().chapter.state == State.READY }
        downloads.passingStays = 200
        downloads.close(first, loaded = 1)
        until(id) { it.first().chapter.state == State.AWAY }
    }

    @Test
    fun `a chapter far ahead that was only read goes, still comes when it is its turn, and stays if that is now`() = test {
        start()
        source.put("Salt Tower", *chapters(8))
        val id = downloads.take(offer("salt"), Keep.NEXT, newToo = false, ahead = 2)
        until(id) { rows -> rows.count { it.chapter.state == State.READY } == 2 }
        downloads.passingStays = 200
        val all = rows(id).map { it.chapter }
        suspend fun open(chapter: Chapter) {
            downloads.letPass(chapter.id)
            downloads.open(chapter, loaded = 1)
            until(id) { rows -> rows.first { it.chapter.id == chapter.id }.chapter.state == State.READY }
        }
        suspend fun read(count: Int) {
            library.setRead(library.seriesNow(id)!!, all.take(count), true)
            downloads.readOn(id)
        }
        open(all[4])
        downloads.close(all[4], loaded = 1)
        until(id) { it[4].chapter.state == State.AWAY }
        assertWithMessage("nobody has removed it").that(db.library().chapter(all[4].id)!!.dropped).isFalse()
        read(4)
        until(id) { rows -> rows.slice(4..5).all { it.chapter.state == State.READY } }

        open(all[7])
        read(6)
        until(id) { it[6].chapter.state == State.READY }
        downloads.close(all[7], loaded = 1)
        withTimeout(60_000) { downloads.passing.first { it.left.isEmpty() } }
        delay(300)
        assertWithMessage("it would come by now").that(here(id)).containsAtLeast("7", "8")
    }

    @Test
    fun `a chapter that was removed can be read once more, and then it is removed as before`() = test {
        start()
        source.put("Salt Tower", *chapters(4))
        val id = downloads.take(offer("salt"), Keep.NEXT, newToo = false, ahead = 3)
        until(id) { rows -> rows.count { it.chapter.state == State.READY } == 3 }
        val second = rows(id)[1].chapter
        suspend fun open() {
            downloads.letPass(second.id)
            downloads.open(second, loaded = 1)
            until(id) { it[1].chapter.state == State.READY }
        }
        downloads.remove(listOf(second))
        until(id) { it[1].chapter.state == State.AWAY }
        open()
        downloads.passingStays = 200
        downloads.close(second, loaded = 1)
        until(id) { it[1].chapter.state == State.AWAY }
        assertThat(rows(id)[1].chapter.dropped).isTrue()

        // Whoever keeps it after all has asked for it.
        downloads.passingStays = 600_000
        open()
        downloads.keep(listOf(second.id))
        assertThat(rows(id)[1].chapter.dropped).isFalse()
        assertThat(downloads.passing.value.left).isEmpty()
    }

    @Test
    fun `a chapter that was left before it was whole doesn't go on before those that wait for Wi-Fi`() = test {
        start()
        source.put("Salt Tower", *chapters(3))
        source.letThrough("Salt Tower", 1, pages = 1)
        phone.net.value = Net(online = true, metered = true, wifi = false)
        val id = downloads.take(offer("salt"), Keep.PICKED, newToo = false)
        val (first, second, third) = rows(id).map { it.chapter }
        downloads.get(id, listOf(second, third))
        downloads.letPass(first.id)
        downloads.open(first, loaded = 1)
        downloads.useMobile(id, listOf(first))
        withTimeout(60_000) { downloads.status.first { it[first.download]?.done == 1 } }
        downloads.close(first, loaded = 1)
        withTimeout(60_000) { downloads.passing.first { first.id !in it } }
        assertWithMessage("the downloader knows nothing of it any more").that(downloads.engine.chapters.value.keys).containsExactly(second.download, third.download)
        source.most = Int.MAX_VALUE
        delay(100)
        val asked = source.asked.size
        delay(500)
        assertThat(source.asked).hasSize(asked)
        phone.net.value = Net(online = true)
        until(id) { rows -> rows.drop(1).all { it.chapter.state == State.READY } }
        assertThat(here(id)).containsExactly("2", "3")
    }

    @Test
    fun `only a chapter that nobody has asked for is here for a while`() = test {
        start()
        val id = pick(3)
        val (first, second) = rows(id).map { it.chapter }
        downloads.get(id, listOf(first))
        until(id) { it.first().chapter.state == State.READY }
        source.most = 0
        downloads.get(id, listOf(second))
        for (chapter in rows(id).take(2)) downloads.letPass(chapter.chapter.id)
        assertThat(downloads.passing.value.left).isEmpty()
        // The one that somebody begins a comic with is asked for by the reader itself.
        downloads.letPass(second.id, isTheirs = true)
        assertThat(downloads.passing.value.left.keys).containsExactly(second.id)
    }

    @Test
    fun `a chapter that was left before it was whole isn't loaded any further`() = test {
        start()
        source.put("Salt Tower", *chapters(2))
        source.letThrough("Salt Tower", 1, pages = 1)
        val id = downloads.take(offer("salt"), Keep.PICKED, newToo = false)
        val first = rows(id).first().chapter
        downloads.letPass(first.id)
        downloads.open(first, loaded = 1)
        withTimeout(60_000) { downloads.status.first { it[first.download]?.done == 1 } }
        downloads.close(first, loaded = 1)
        withTimeout(60_000) { downloads.passing.first { first.id !in it } }
        withTimeout(60_000) { downloads.status.first { it.isEmpty() } }
        source.most = Int.MAX_VALUE
        delay(100)
        val asked = source.asked.size
        delay(500)
        assertThat(source.asked).hasSize(asked)
        assertThat(here(id)).isEmpty()
    }

    @Test
    fun `what was only opened also goes if the app ended in between`() = test {
        start()
        val id = pick(2)
        val first = rows(id).first().chapter
        downloads.letPass(first.id)
        downloads.open(first, loaded = 1)
        until(id) { it.first().chapter.state == State.READY }
        shutDown()
        start()
        downloads.passingStays = 200
        downloads.start()
        assertThat(downloads.passing.value.left.keys).containsExactly(first.id)
        until(id) { it.first().chapter.state == State.AWAY }
        withTimeout(60_000) { downloads.passing.first { it.left.isEmpty() } }
    }

    @Test
    fun `while a chapter is only read the next one comes too, and stays until that was read`() = test {
        start()
        val id = pick(4)
        val (first, second) = rows(id).map { it.chapter }
        var needs = listOf(first.id)
        downloads.keepFor(this) { needs }
        downloads.letPass(first.id)
        downloads.open(first, loaded = 1)
        until(id) { it.first().chapter.state == State.READY }
        downloads.reading(id, first.id)
        until(id) { it[1].chapter.state == State.READY }
        assertThat(downloads.passing.value.left.keys).containsExactly(first.id, second.id)
        downloads.passingStays = 200
        // Somebody goes on, and what they have read is over.
        downloads.open(second, loaded = 2)
        needs = listOf(second.id)
        downloads.close(first, loaded = 1)
        until(id) { it.first().chapter.state == State.AWAY }
        assertThat(here(id)).containsExactly("2")
        downloads.close(second, loaded = 2)
        downloads.keepNoMoreFor(this)
        until(id) { rows -> rows.all { it.chapter.state == State.AWAY } }
        assertWithMessage("nobody has asked for more").that(source.asked.none { "day-3" in it || "day-4" in it }).isTrue()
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
    fun `a yes to mobile data outlasts a tunnel, but not a flight`() = test {
        start()
        val (mobile, nothing) = Net(online = true, metered = true, wifi = false) to Net(online = false, wifi = false)
        suspend fun away(minutes: Int) {
            for (net in listOf(nothing, mobile)) {
                phone.net.value = net
                delay(100)
                if (net == nothing) phone.later += minutes * 60_000L
            }
        }
        phone.net.value = mobile
        delay(100)
        downloads.mobileOnce.value = true
        repeat(3) { away(minutes = 4) }
        assertThat(downloads.mobileOnce.value).isTrue()
        away(minutes = 11)
        assertThat(downloads.mobileOnce.value).isFalse()
    }

    @Test
    fun `a VPN is a tunnel, and over Wi-Fi it is Wi-Fi as well`() {
        fun net(vararg ways: Int) = netOf(ShadowNetworkCapabilities.newInstance().also { now -> ways.forEach { shadowOf(now).addTransportType(it) } })
        assertThat(net(NetworkCapabilities.TRANSPORT_CELLULAR).run { tunnel to leadsHome }).isEqualTo(false to false)
        assertThat(net(NetworkCapabilities.TRANSPORT_CELLULAR, NetworkCapabilities.TRANSPORT_VPN).run { tunnel to leadsHome }).isEqualTo(true to true)
        assertThat(net(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_VPN).run { tunnel to leadsHome }).isEqualTo(true to false)
    }

    @Test
    fun `new chapters of a server at home are found through a tunnel too`() = test {
        val home = TestSource("home", "My server", local = true)
        try {
            start(more = listOf(home))
            home.put("Salt Tower", *chapters(1))
            val id = downloads.take(downloads.look(home.search("salt").items.single()), Keep.ALL, newToo = false)
            allReady(id)
            home.put("Salt Tower", *chapters(2))
            phone.net.value = Net(online = true, metered = true, wifi = false)
            withTimeout(60_000) { downloads.connection.first { !it.wifi } }
            runCatching { downloads.lookForNew(rightNow = true) }
            assertThat(rows(id)).hasSize(1)
            phone.net.value = Net(online = true, metered = true, wifi = false, tunnel = true)
            withTimeout(60_000) { downloads.connection.first { it.tunnel } }
            downloads.lookForNew(rightNow = true)
            assertThat(rows(id)).hasSize(2)
        } finally {
            home.close()
        }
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

    /** The newest part of a comic of short strips. It has the same name at its source each time, and more pages. */
    private fun fill(pages: Int) {
        source.series["Tiny Strips"] = listOf(TestSource.Item("strips-1", "1", "1 to $pages", List(pages) { strip[it % strip.size].named("strip $it") }))
    }

    /** A comic whose only chapter is here with three pages, and was in the library for a while. */
    private suspend fun strips(newToo: Boolean): Pair<Long, ChapterRow> {
        fill(3)
        val id = downloads.take(offer("tiny"), Keep.ALL, newToo)
        val row = allReady(id).single()
        db.openHelper.writableDatabase.execSQL("UPDATE Series SET addedAt = 1")
        library.opened(id)
        return id to row
    }

    private suspend fun ChapterRow.pagesHere(): List<ByteArray> = library.openWhole(chapter).use { opened -> opened.slots.map { (it as Slot.File).file.read() } }
    private suspend fun longer(id: Long, pages: Int) = until(id) { it.single().chapter.run { this.pages == pages && state == State.READY } }.single()

    @Test
    fun `a chapter that gets more pages comes again, and whoever had read all of it goes on with the first new one`() = test {
        start()
        val (id, before) = strips(newToo = true)
        library.keepPlace(library.seriesNow(id)!!, before.chapter, 2, 0.6, 1.0, finished = true)
        // They looked into it again, to see if there is more.
        library.keepPlace(library.seriesNow(id)!!, before.chapter, 0, 0.1, 0.03, finished = false)
        assertThat(library.shelf.first().single().let { it.read to it.fresh }).isEqualTo(1 to 0)
        fill(5)
        source.hold("Tiny Strips", 1, 1)
        downloads.lookForNew(rightNow = true)
        assertThat(downloads.status.value.values.single().toFix).isEqualTo(1)
        // All of it stays as it was until the longer one is whole.
        rows(id).single().let {
            assertThat(listOf(it.isRead, it.chapter.state, it.chapter.pages)).isEqualTo(listOf(true, State.READY, 3))
            assertThat(it.pagesHere()).hasSize(3)
        }
        source.letGo()
        val after = longer(id, 5)
        assertThat(after.isRead).isFalse()
        assertThat(listOf(after.page, after.inPage, after.part)).isEqualTo(listOf(3, 0.0, 0.6))
        assertThat(after.pagesHere().map { it.toList() }).isEqualTo(source.series.getValue("Tiny Strips").single().pages.map { it.toList() })
        assertThat(library.shelf.first().single().let { it.read to it.fresh }).isEqualTo(0 to 1)
    }

    @Test
    fun `who is in the middle of a chapter that gets more pages stays where they are`() = test {
        start()
        val (id, before) = strips(newToo = true)
        library.keepPlace(library.seriesNow(id)!!, before.chapter, 1, 0.5, 0.5, finished = false)
        fill(6)
        downloads.lookForNew(rightNow = true)
        val after = longer(id, 6)
        assertThat(listOf(after.page, after.inPage, after.part, after.isRead)).isEqualTo(listOf(1, 0.5, 0.25, false))
    }

    @Test
    fun `a longer chapter comes only by itself if new ones do`() = test {
        start()
        val (id, before) = strips(newToo = false)
        library.setRead(library.seriesNow(id)!!, listOf(before.chapter), true)
        source.lookedUp.clear()
        fill(5)
        downloads.lookForNew(rightNow = true)
        assertThat(source.lookedUp).isEmpty()
        assertThat(downloads.status.value.values.single().toFix).isEqualTo(0)
        val now = rows(id).single()
        assertThat(listOf(now.isRead, now.chapter.state, now.chapter.pages)).isEqualTo(listOf(true, State.READY, 3))
        assertThat(now.pagesHere()).hasSize(3)
    }

    @Test
    fun `a source that says it has more pages than it has is asked once, and nothing changes`() = test {
        start()
        val (id, before) = strips(newToo = true)
        library.setRead(library.seriesNow(id)!!, listOf(before.chapter), true)
        source.lookedUp.clear()
        source.asked.clear()
        source.promised["strips-1"] = 5
        downloads.lookForNew(rightNow = true)
        withTimeout(60_000) { downloads.status.first { source.lookedUp.isNotEmpty() && it.values.single().toFix == 0 } }
        // The next time its list is the same, and once more when all of it is asked for because a chapter was removed.
        repeat(2) {
            downloads.lookForNew(rightNow = true)
            assertThat(downloads.status.value.values.single().toFix).isEqualTo(0)
            db.downloads().forgetMarker(id)
        }
        assertThat(source.lookedUp).hasSize(1)
        assertThat(source.asked).isEmpty()
        library.rest()
        val now = until(id) { it.single().chapter.state == State.READY }.single()
        assertThat(now.isRead to now.chapter.pages).isEqualTo(true to 3)
    }

    @Test
    fun `whoever has a chapter open while it gets more pages keeps what they see, and has the new ones still to read`() = test {
        start()
        val (id, before) = strips(newToo = true)
        val series = library.seriesNow(id)!!
        library.openWhole(before.chapter).use { opened ->
            downloads.open(before.chapter, this)
            fill(5)
            downloads.lookForNew(rightNow = true)
            longer(id, 5)
            assertThat(opened.slots.map { (it as Slot.File).file.read().size }).isEqualTo(source.series.getValue("Tiny Strips").single().pages.take(3).map { it.size })
            library.keepPlace(series, before.chapter, 1, 0.5, 0.5, finished = false)
            assertThat(rows(id).single().run { listOf(page, inPage, part, isRead) }).isEqualTo(listOf(1, 0.5, 0.3, false))
            library.keepPlace(series, before.chapter, 2, 1.0, 1.0, finished = true)
            assertThat(rows(id).single().run { listOf(page, inPage, part, isRead) }).isEqualTo(listOf(3, 0.0, 0.6, false))
        }
        downloads.close(before.chapter, this)
        // Opened again, it has all of them.
        library.keepPlace(series, rows(id).single().chapter, 4, 1.0, 1.0, finished = true)
        assertThat(rows(id).single().isRead).isTrue()
    }

    @Test
    fun `a longer chapter that came while the app was closed in that moment is noticed at the next look`() = test {
        start()
        val (id, before) = strips(newToo = true)
        val series = library.seriesNow(id)!!
        fill(4)
        downloads.lookForNew(rightNow = true)
        longer(id, 4)
        library.rest()
        // The downloader has it, and the library hasn't heard of it.
        db.library().update(listOf(before.chapter))
        library.setRead(series, listOf(before.chapter), true)
        downloads.lookForNew(rightNow = true)
        val after = longer(id, 4)
        assertThat(after.page to after.isRead).isEqualTo(3 to false)
    }

    @Test
    fun `a longer chapter that came while the app was closed in that moment is noticed at the next start, also without internet`() = test {
        start()
        val (id, before) = strips(newToo = true)
        fill(4)
        downloads.lookForNew(rightNow = true)
        longer(id, 4)
        library.rest()
        db.library().update(listOf(before.chapter))
        library.setRead(library.seriesNow(id)!!, listOf(before.chapter), true)
        shutDown()
        source.trouble = IOException("offline")
        start()
        downloads.start()
        val after = longer(id, 4)
        assertThat(after.page to after.isRead).isEqualTo(3 to false)
    }

    /** A reader without a screen. All that it does happens on this thread, one after the other. It is an hour later whenever it asks, so nobody only looks into a chapter. */
    private suspend fun withReader(id: Long, block: suspend (Reader) -> Unit) {
        val job = SupervisorJob()
        val scope = CoroutineScope(currentCoroutineContext() + job)
        var hour = 0L
        try {
            block(Reader(library, { downloads }, id, scope, scope, clock = { ++hour * 3_600_000 }))
        } finally {
            job.cancelAndJoin()
        }
    }

    private suspend fun Reader.opens(chapter: Chapter): LoadedChapter {
        read(chapter.id)
        withTimeout(60_000) { while (current?.chapter?.id != chapter.id) delay(10) }
        return current!!
    }

    /** Reads up to here, and waits until that is written down. */
    private suspend fun Reader.reads(chapter: LoadedChapter, page: Int, inPage: Double, part: Double, toEnd: Boolean = false) {
        isAt(chapter, Place(page, inPage), part, toEnd, way = page * 9.0)
        save()
        until(home(chapter)) { all -> all.any { it.chapter.id == chapter.chapter.id && it.page == page && it.inPage == inPage } }
    }

    private suspend fun home(chapter: LoadedChapter): Long = library.chapterNow(chapter.chapter.id)!!.seriesId

    @Test
    fun `whoever reads a longer chapter before Yomu has looked at it keeps the place in it`() = test {
        start()
        val (id, before) = strips(newToo = true)
        val series = library.seriesNow(id)!!
        fill(5)
        downloads.lookForNew(rightNow = true)
        longer(id, 5)
        /** All five are here, and what the library knows is from when there were three. All of those were read. */
        suspend fun read(page: Int, inPage: Double, part: Double, toEnd: Boolean = false): List<Any?> {
            library.rest()
            library.setRead(series, listOf(before.chapter), false)
            db.library().update(listOf(before.chapter))
            library.keepPlace(series, before.chapter, 2, 0.6, 1.0, finished = true)
            withReader(id) { reader ->
                val chapter = reader.opens(rows(id).single().chapter)
                assertThat(chapter.pages).hasSize(5)
                reader.reads(chapter, page, inPage, part, toEnd)
            }
            // Now it looks at them.
            downloads.lookForNew(rightNow = true)
            return longer(id, 5).run { listOf(this.page, this.inPage, this.part, isRead) }
        }
        assertWithMessage("to its end").that(read(4, 0.5, 1.0, toEnd = true)).isEqualTo(listOf(4, 0.5, 1.0, true))
        assertWithMessage("some of the new pages").that(read(3, 0.5, 0.7)).isEqualTo(listOf(3, 0.5, 0.7, false))
        assertWithMessage("only the old ones once more").that(read(1, 0.5, 0.3)).isEqualTo(listOf(3, 0.0, 0.6, false))
    }

    @Test
    fun `whoever was in the middle of a chapter and goes on in the longer one before Yomu has looked at it keeps the place`() = test {
        start()
        val (id, before) = strips(newToo = true)
        fill(6)
        downloads.lookForNew(rightNow = true)
        longer(id, 6)
        library.rest()
        db.library().update(listOf(before.chapter))
        library.keepPlace(library.seriesNow(id)!!, before.chapter, 1, 0.0, 0.33, finished = false)
        withReader(id) { it.reads(it.opens(rows(id).single().chapter), 2, 0.5, 0.4) }
        downloads.lookForNew(rightNow = true)
        assertThat(longer(id, 6).run { listOf(page, inPage, part, isRead) }).isEqualTo(listOf(2, 0.5, 0.4, false))
    }

    @Test
    fun `whoever had read all of a longer chapter on another phone has nothing new to read when it comes here`() = test {
        start()
        val (id, before) = strips(newToo = true)
        db.library().save(Progress(library.seriesNow(id)!!.key, before.chapter.key, 8, 0.7, 1.0, finished = true, at = System.currentTimeMillis()))
        fill(9)
        downloads.lookForNew(rightNow = true)
        val after = longer(id, 9)
        assertThat(listOf(after.page, after.part, after.isRead)).isEqualTo(listOf(8, 1.0, true))
    }

    @Test
    fun `a second look at a chapter that was read on another phone doesn't make its pages new again when they come here`() = test {
        start()
        val (id, before) = strips(newToo = true)
        val series = library.seriesNow(id)!!
        db.library().save(Progress(series.key, before.chapter.key, 8, 0.7, 1.0, finished = true, at = 1))
        library.keepPlace(series, before.chapter, 1, 0.5, 0.5, finished = false)
        library.keepPlace(series, before.chapter, 2, 0.6, 1.0, finished = true)
        assertThat(rows(id).single().run { listOf(page, inPage, part, isRead) }).isEqualTo(listOf(8, 0.7, 1.0, true))
        assertWithMessage("it was read just now").that(rows(id).single().readAt).isGreaterThan(1)
        fill(9)
        downloads.lookForNew(rightNow = true)
        val after = longer(id, 9)
        assertThat(listOf(after.page, after.part, after.isRead)).isEqualTo(listOf(8, 1.0, true))
        // Now all nine are here, and it is a chapter like any other.
        library.keepPlace(series, after.chapter, 1, 0.5, 0.2, finished = false)
        assertThat(rows(id).single().run { listOf(page, inPage, part, isRead) }).isEqualTo(listOf(1, 0.5, 0.2, true))
    }

    @Test
    fun `whoever had read a bit more of a chapter on another phone goes on behind that, whatever they look at here before`() = test {
        start()
        val (id, before) = strips(newToo = true)
        val series = library.seriesNow(id)!!
        fill(9)
        downloads.lookForNew(rightNow = true)
        val nine = longer(id, 9).chapter
        fun ChapterRow.place() = listOf(page, inPage, part, isRead)
        /** What the library knows is from when there were three, and five were read on another phone. */
        suspend fun again() {
            library.rest()
            db.library().update(listOf(before.chapter))
            db.library().save(Progress(series.key, before.chapter.key, 4, 0.7, 1.0, finished = true, at = 1))
        }
        again()
        library.keepPlace(series, before.chapter, 1, 0.5, 0.2, finished = false, seen = PageNotes.read(nine.notes)!!)
        downloads.lookForNew(rightNow = true)
        assertWithMessage("at all nine").that(longer(id, 9).place()).isEqualTo(listOf(5, 0.0, 5 / 9.0, false))
        // The reader is closed only now.
        library.keepPlace(series, before.chapter, 1, 0.5, 0.2, finished = false, seen = PageNotes.read(nine.notes)!!)
        assertWithMessage("at all nine once more").that(rows(id).single().place()).isEqualTo(listOf(5, 0.0, 5 / 9.0, false))
        again()
        downloads.lookForNew(rightNow = true)
        longer(id, 9)
        // It was open the whole time.
        library.keepPlace(series, before.chapter, 1, 0.5, 0.5, finished = false)
        assertWithMessage("at the first three").that(rows(id).single().place()).isEqualTo(listOf(5, 0.0, 5 / 9.0, false))
        library.keepPlace(series, before.chapter, 2, 0.6, 1.0, finished = true)
        assertWithMessage("at all of those three").that(rows(id).single().place()).isEqualTo(listOf(5, 0.0, 5 / 9.0, false))
    }

    @Test
    fun `a chapter that was read further on another phone than it goes here opens at its beginning`() = test {
        start()
        val (id, before) = strips(newToo = true)
        // They had looked into it once more over there.
        db.library().save(Progress(library.seriesNow(id)!!.key, before.chapter.key, 5, 0.5, 0.6, finished = true, at = 1))
        withReader(id) { reader ->
            reader.opens(before.chapter)
            assertThat(reader.order.place).isEqualTo(Place.Start)
        }
    }

    @Test
    fun `whoever had read a bit more of a chapter on another phone goes on behind that when it gets far longer here`() = test {
        start()
        val (id, before) = strips(newToo = true)
        db.library().save(Progress(library.seriesNow(id)!!.key, before.chapter.key, 3, 0.7, 1.0, finished = true, at = System.currentTimeMillis()))
        fill(9)
        downloads.lookForNew(rightNow = true)
        val after = longer(id, 9)
        assertThat(listOf(after.page, after.inPage, after.part, after.isRead)).isEqualTo(listOf(4, 0.0, 4 / 9.0, false))
    }

    @Test
    fun `whoever looks into a chapter they have read while it gets more pages goes on with the first new one`() = test {
        start()
        val (id, before) = strips(newToo = true)
        val series = library.seriesNow(id)!!
        library.keepPlace(series, before.chapter, 2, 0.6, 1.0, finished = true)
        fill(5)
        downloads.lookForNew(rightNow = true)
        val five = PageNotes.read(longer(id, 5).chapter.notes)!!
        fun ChapterRow.place() = listOf(page, inPage, part, isRead)
        assertThat(rows(id).single().place()).isEqualTo(listOf(3, 0.0, 0.6, false))
        // It is still open with the three that it had, and somebody is at its beginning.
        library.keepPlace(series, before.chapter, 0, 0.4, 0.1, finished = false)
        assertWithMessage("with the old pages").that(rows(id).single().place()).isEqualTo(listOf(3, 0.0, 0.6, false))
        // Or it was opened when the new ones were here already, but before Yomu had looked at them.
        library.keepPlace(series, before.chapter, 1, 0.4, 0.3, finished = false, seen = five)
        assertWithMessage("with all of them").that(rows(id).single().place()).isEqualTo(listOf(3, 0.0, 0.6, false))
        library.keepPlace(series, before.chapter, 3, 0.5, 0.7, finished = false, seen = five)
        assertThat(rows(id).single().place()).isEqualTo(listOf(3, 0.5, 0.7, false))
        // Opened again, any place is one that somebody wants.
        library.keepPlace(series, rows(id).single().chapter, 1, 0.4, 0.3, finished = false)
        assertThat(rows(id).single().place()).isEqualTo(listOf(1, 0.4, 0.3, false))
    }

    @Test
    fun `whoever has a chapter open while it gets more pages twice goes on with the first of all the new ones`() = test {
        start()
        val (id, before) = strips(newToo = true)
        val series = library.seriesNow(id)!!
        fun ChapterRow.place() = listOf(page, inPage, part, isRead)
        library.keepPlace(series, before.chapter, 2, 0.6, 1.0, finished = true)
        fill(5)
        downloads.lookForNew(rightNow = true)
        val five = longer(id, 5).chapter
        library.rest()
        // The next ones are here, and Yomu hasn't looked at them yet.
        db.library().update(listOf(five.copy(state = State.NEW)))
        library.keepPlace(series, before.chapter, 1, 0.4, 0.4, finished = false)
        assertWithMessage("another look at the first three").that(rows(id).single().place()).isEqualTo(listOf(3, 0.0, 0.6, false))
        library.keepPlace(series, before.chapter, 2, 1.0, 1.0, finished = true)
        assertWithMessage("to the end of those").that(rows(id).single().place()).isEqualTo(listOf(3, 0.0, 0.6, false))
        fill(9)
        downloads.lookForNew(rightNow = true)
        longer(id, 9)
        suspend fun isAtThird(what: String) = rows(id).single().let {
            assertWithMessage(what).that(it.page to it.isRead).isEqualTo(3 to false)
            assertWithMessage(what).that(it.part!!).isWithin(0.001).of(3 / 9.0)
        }
        isAtThird("nine are here")
        library.keepPlace(series, before.chapter, 1, 0.4, 0.4, finished = false)
        isAtThird("with the first three")
        // Or it was opened when there were five, before Yomu had looked at those.
        library.keepPlace(series, before.chapter, 1, 0.4, 0.3, finished = false, seen = PageNotes.read(five.notes)!!)
        isAtThird("with five")
        // Whoever reads on in those five is further on.
        library.keepPlace(series, before.chapter, 3, 0.5, 0.7, finished = false, seen = PageNotes.read(five.notes)!!)
        assertThat(rows(id).single().run { page to inPage }).isEqualTo(3 to 0.5)
    }

    /** What becomes of a chapter that was read when it was only this [page], and has the first [count] of the strip now. */
    private suspend fun afterOne(page: ByteArray, count: Int): ChapterRow {
        source.named += "strips-1"
        source.series["Tiny Strips"] = listOf(TestSource.Item("strips-1", "1", "1", listOf(page)))
        val id = downloads.take(offer("tiny"), Keep.ALL, newToo = true)
        library.keepPlace(library.seriesNow(id)!!, allReady(id).single().chapter, 0, 0.0, 1.0, finished = true)
        fill(count)
        downloads.lookForNew(rightNow = true)
        return longer(id, count)
    }

    /** As the check would write them down, in a strip that is so and so high for each of its pages. */
    private fun notes(vararg heights: Int) = PageNotes.write(heights.map { PageNote(ImageSize(300, it)) })

    @Test
    fun `whoever reads a chapter again that has other pages now keeps the place`() = test {
        start()
        val (id, before) = strips(newToo = true)
        val series = library.seriesNow(id)!!
        fun ChapterRow.place() = listOf(page, inPage, isRead)
        library.rest()
        // It was read with twenty pages, and its source has cut it into forty since.
        val old = before.chapter.copy(state = State.AWAY, pages = 20, notes = notes(*IntArray(20) { 900 }))
        db.library().update(listOf(old))
        db.library().save(Progress(series.key, old.key, 19, 0.5, 1.0, finished = true, at = 1))
        val forty = PageNotes.read(notes(*IntArray(40) { 450 }))!!
        for (page in listOf(4, 21, 38)) {
            library.keepPlace(series, old, page, 0.5, page / 39.0, finished = false, seen = forty)
            assertThat(rows(id).single().place()).isEqualTo(listOf(page, 0.5, true))
        }
    }

    @Test
    fun `a chapter that has fewer and longer pages now is read to the last of them, and what comes behind is new`() = test {
        start()
        val (id, before) = strips(newToo = true)
        val series = library.seriesNow(id)!!
        /** Yomu knows it with pages of these heights, and looks at the three that are here now. */
        suspend fun checkedAgain(vararg heights: Int): ChapterRow {
            library.rest()
            db.library().update(listOf(before.chapter.copy(state = State.NEW, pages = heights.size, notes = notes(*heights))))
            db.library().save(Progress(series.key, before.chapter.key, heights.size - 1, 0.5, 1.0, finished = true, at = 1))
            library.check()
            return longer(id, 3)
        }
        assertThat(checkedAgain(200, 200, 200, 200, 200, 200).run { listOf(page, isRead) }).isEqualTo(listOf(2, true))
        library.keepPlace(series, before.chapter, 1, 0.5, 0.5, finished = false)
        assertThat(rows(id).single().run { listOf(page, inPage, isRead) }).isEqualTo(listOf(1, 0.5, true))
        library.keepPlace(series, before.chapter, 2, 0.6, 1.0, finished = true)
        fill(5)
        downloads.lookForNew(rightNow = true)
        assertThat(longer(id, 5).run { listOf(page, inPage, isRead) }).isEqualTo(listOf(3, 0.0, false))
    }

    @Test
    fun `a chapter that only lacks its last pages for a while stays read when they are back`() = test {
        start()
        val (id, before) = strips(newToo = true)
        library.rest()
        // It had nine when it was read, and only the first three of them came this time.
        val nine = PageNotes.read(before.chapter.notes)!! + List(6) { PageNote(ImageSize(300, 900)) }
        db.library().update(listOf(before.chapter.copy(state = State.NEW, pages = 9, notes = PageNotes.write(nine))))
        db.library().save(Progress(library.seriesNow(id)!!.key, before.chapter.key, 8, 0.5, 1.0, finished = true, at = 1))
        library.check()
        assertThat(longer(id, 3).run { listOf(page, isRead) }).isEqualTo(listOf(8, true))
        fill(9)
        downloads.lookForNew(rightNow = true)
        assertThat(longer(id, 9).run { listOf(page, isRead) }).isEqualTo(listOf(8, true))
    }

    @Test
    fun `a chapter of one page from a backup has all of its pages still to read when it is longer here`() = test {
        start()
        val (id, before) = strips(newToo = true)
        library.rest()
        // The file only says how many pages it had.
        db.library().update(listOf(before.chapter.copy(state = State.NEW, pages = 1, notes = PageNotes.write(listOf(PageNote(null))))))
        db.library().save(Progress(library.seriesNow(id)!!.key, before.chapter.key, 0, 0.0, 1.0, finished = true, at = 1))
        library.check()
        assertThat(longer(id, 3).run { listOf(page, inPage, part, isRead) }).isEqualTo(listOf(0, 0.0, 0.0, false))
    }

    @Test
    fun `a chapter that was only a notice has all of its pages still to read when they take its place`() = test {
        start()
        val after = afterOne(blank(300, 150), count = 5)
        assertThat(listOf(after.page, after.inPage, after.part, after.isRead, after.isStarted)).isEqualTo(listOf(0, 0.0, 0.0, false, false))
        assertThat(library.shelf.first().single().read).isEqualTo(0)
    }

    @Test
    fun `a chapter that was one long page and is cut into several now stays read`() = test {
        start()
        val pages = strip.take(3).map { BitmapFactory.decodeByteArray(it, 0, it.size) }
        val after = afterOne(blank(pages[0].width / 2 + 1, pages.sumOf { it.height } / 2), count = 3)
        assertThat(after.isRead).isTrue()
    }

    @Test
    fun `new pages in the place of the last one, which said that there is more to come, are still to read`() = test {
        start()
        fun fillUp(pages: Int) {
            source.series["Tiny Strips"] = listOf(TestSource.Item("strips-1", "1", "1 to $pages", List(pages) { strip[it % strip.size].named("strip $it") } + blank(300, 120).named("to be continued")))
        }
        fillUp(5)
        val id = downloads.take(offer("tiny"), Keep.ALL, newToo = true)
        library.keepPlace(library.seriesNow(id)!!, allReady(id).single().chapter, 5, 0.0, 1.0, finished = true)
        fillUp(9)
        downloads.lookForNew(rightNow = true)
        val after = longer(id, 10)
        assertThat(listOf(after.page, after.inPage, after.part, after.isRead)).isEqualTo(listOf(5, 0.0, 0.5, false))
    }

    @Test
    fun `a chapter that has fewer pages after a repair can be read to its end`() = test {
        start()
        val (id, before) = strips(newToo = true)
        // What the library knows is still about all three.
        library.keepPlace(library.seriesNow(id)!!, before.chapter, 1, 1.0, 1.0, finished = true, seen = PageNotes.read(before.chapter.notes)!!.take(2))
        assertThat(rows(id).single().run { listOf(page, inPage, part, isRead) }).isEqualTo(listOf(1, 1.0, 1.0, true))
    }

    @Test
    fun `a chapter that was read before Yomu had looked at it for the first time has its new pages still to read`() = test {
        start()
        val (id, before) = strips(newToo = true)
        val series = library.seriesNow(id)!!
        fill(5)
        downloads.lookForNew(rightNow = true)
        longer(id, 5)
        library.rest()
        // It was read when it had three, and Yomu was busy with other comics until the other two came.
        val new = before.chapter.copy(state = State.NEW, notes = "")
        db.library().update(listOf(new))
        library.keepPlace(series, new, 2, 0.6, 1.0, finished = true, seen = PageNotes.read(before.chapter.notes)!!)
        downloads.lookForNew(rightNow = true)
        val after = longer(id, 5)
        assertThat(listOf(after.page, after.inPage, after.part, after.isRead)).isEqualTo(listOf(3, 0.0, 0.6, false))
    }

    @Test
    fun `a chapter that gets more pages still gets them when somebody has removed it and takes that back`() = test {
        start()
        val (id, before) = strips(newToo = true)
        fill(5)
        source.hold("Tiny Strips", 1, 1)
        downloads.lookForNew(rightNow = true)
        val origin = db.downloads().origin(id)!!
        val going = downloads.removeSoon(listOf(before.chapter))
        val waiting = downloads.stop(id, forGood = true)
        assertThat(waiting).isEmpty()
        going.undo()
        downloads.goOn(origin, waiting)
        source.letGo()
        assertThat(longer(id, 5).pagesHere()).hasSize(5)
    }

    @Test
    fun `a chapter that was just removed when Yomu saw its new pages gets them after Undo`() = test {
        start()
        val (id, before) = strips(newToo = true)
        fill(5)
        val going = downloads.removeSoon(listOf(before.chapter))
        downloads.lookForNew(rightNow = true)
        assertThat(downloads.status.value.values.single().toFix).isEqualTo(0)
        going.undo()
        // Its list is the same as the last time.
        downloads.lookForNew(rightNow = true)
        assertThat(longer(id, 5).pagesHere()).hasSize(5)
        // From now on a look costs next to nothing again.
        assertThat(db.downloads().origin(id)!!.marker).isEqualTo("strips-1 5")
    }

    /** While Yomu makes room for the longer chapters, and hasn't asked for them yet. */
    private suspend fun beforeItAsks(look: suspend () -> Unit, what: () -> Unit) {
        val me = Any()
        graph.settings.change { it.copy(makesRoom = true) }
        phone.room = 100_000_000
        downloads.keepFor(me) {
            what()
            emptyList()
        }
        look()
        downloads.keepNoMoreFor(me)
        phone.room = 38_000_000_000L
    }

    @Test
    fun `a chapter gets its new pages after all if the app ended before it had asked for them`() = test {
        start()
        val (id, _) = strips(newToo = true)
        fill(5)
        val look = launch(start = CoroutineStart.LAZY) { downloads.lookForNew(rightNow = true) }
        beforeItAsks(look::join) { look.cancel() }
        assertThat(look.isCancelled).isTrue()
        assertThat(downloads.status.value.values.single().toFix).isEqualTo(0)
        downloads.lookForNew(rightNow = true)
        assertThat(longer(id, 5).pagesHere()).hasSize(5)
    }

    @Test
    fun `the whole list is asked for once more if somebody has removed a chapter while Yomu looked at it`() = test {
        start()
        val (id, _) = strips(newToo = true)
        fill(5)
        beforeItAsks({ downloads.lookForNew(rightNow = true) }) { runBlocking { db.downloads().forgetMarker(id) } }
        longer(id, 5)
        assertThat(db.downloads().origin(id)!!.marker).isNull()
    }

    @Test
    fun `a chapter still gets its new pages if somebody saw the new list first, and picked another one out of it`() = test {
        start()
        val (id, _) = strips(newToo = true)
        fill(5)
        source.series["Tiny Strips"] = source.series.getValue("Tiny Strips") + TestSource.Item("strips-2", "2", "6 to 7", List(2) { strip[it].named("next $it") })
        val offer = offer("tiny")
        downloads.begin(offer, setOf(offer.list.chapters[1].key), choice = null)
        until(id) { rows -> rows.size == 2 && rows.all { it.chapter.state == State.READY } }
        downloads.lookForNew(rightNow = true)
        until(id) { rows -> rows.first().chapter.run { pages == 5 && state == State.READY } }
    }

    @Test
    fun `a chapter that was opened while it came, and gets more pages before it is closed, has those still to read`() = test {
        start()
        fill(3)
        source.hold("Tiny Strips", 1, 1)
        val id = downloads.take(offer("tiny"), Keep.ALL, newToo = true)
        withTimeout(60_000) { downloads.status.first { all -> all.values.singleOrNull()?.done == 1 } }
        withReader(id) { reader ->
            val chapter = reader.opens(rows(id).single().chapter)
            assertThat(chapter.isArriving).isTrue()
            source.letGo()
            allReady(id)
            withTimeout(60_000) { while (chapter.isArriving) delay(10) }
            reader.reads(chapter, 2, 0.6, 1.0, toEnd = true)
            assertThat(rows(id).single().isRead).isTrue()
            fill(5)
            downloads.lookForNew(rightNow = true)
            val grown = longer(id, 5)
            assertThat(grown.page to grown.isRead).isEqualTo(3 to false)
            // It writes down the last place once more.
            reader.close()
            val after = until(id) { it.single().readAt != grown.readAt }.single()
            assertThat(listOf(after.page, after.inPage, after.part, after.isRead)).isEqualTo(listOf(3, 0.0, 0.6, false))
        }
    }

    @Test
    fun `a chapter that was read stays read if its new page isn't behind the others`() = test {
        start()
        val (id, before) = strips(newToo = true)
        library.keepPlace(library.seriesNow(id)!!, before.chapter, 2, 0.6, 1.0, finished = true)
        val pages = source.series.getValue("Tiny Strips").single().pages
        source.series["Tiny Strips"] = listOf(TestSource.Item("strips-1", "1", "1 to 3", listOf(blank(300, 500).named("cover")) + pages))
        downloads.lookForNew(rightNow = true)
        val after = longer(id, 4)
        assertThat(listOf(after.page, after.part, after.isRead)).isEqualTo(listOf(2, 1.0, true))
        assertThat(library.shelf.first().single().let { it.read to it.fresh }).isEqualTo(1 to 0)
    }

    @Test
    fun `a chapter that was promised more pages is not asked for again because of another one, and nobody looks at it anew`() = test {
        start()
        val (id, _) = strips(newToo = true)
        library.rest()
        val before = rows(id).single().chapter
        assertThat(before.picture).isGreaterThan(0)
        source.lookedUp.clear()
        source.promised["strips-1"] = 5
        // Paused, so that everybody hears of the promise before it turns out to be wrong.
        downloads.pause(true)
        downloads.lookForNew(rightNow = true)
        assertThat(downloads.status.value.values.single().toFix).isEqualTo(1)
        delay(500)
        downloads.pause(false)
        withTimeout(60_000) { downloads.status.first { source.lookedUp.isNotEmpty() && it.values.single().toFix == 0 } }
        source.series["Tiny Strips"] = source.series.getValue("Tiny Strips") + TestSource.Item("strips-2", "2", "4 to 5", List(2) { strip[it].named("next $it") })
        downloads.lookForNew(rightNow = true)
        allReady(id)
        withTimeout(60_000) { downloads.status.first { all -> all.size == 2 && all.values.all { it.toFix == 0 } } }
        library.rest()
        assertWithMessage("how often it was asked for").that(source.lookedUp.count { it == "strips-1" }).isEqualTo(1)
        assertWithMessage("each look makes a new picture").that(rows(id).first().chapter.picture).isEqualTo(before.picture)
    }

    @Test
    fun `to stop everything also stops a chapter that gets more pages, what is here stays, and that can be taken back`() = test {
        start()
        val (id, before) = strips(newToo = true)
        fill(5)
        source.hold("Tiny Strips", 1, 1)
        downloads.lookForNew(rightNow = true)
        assertThat(downloads.status.value.values.single().toFix).isEqualTo(1)
        val stopped = downloads.stopAll()
        assertThat(stopped.map { (series, some) -> series to some.map { it.id } }).containsExactly(id to listOf(before.chapter.id))
        assertThat(downloads.status.value.values.single().toFix).isEqualTo(0)
        // Nobody takes it off the phone, neither now nor when that can't be taken back any more.
        assertThat(downloads.leaving.value).isEmpty()
        downloads.undoIsOver()
        suspend fun looksAgain(what: String) {
            db.downloads().forgetMarker(id)
            downloads.lookForNew(rightNow = true)
            assertWithMessage(what).that(downloads.status.value.values.single().toFix).isEqualTo(0)
        }
        looksAgain("the same promise")
        downloads.getBack(id, stopped.single().second)
        assertThat(downloads.status.value.values.single().toFix).isEqualTo(1)
        downloads.stopAll()
        looksAgain("the same promise, stopped twice")
        // What was promised is still known when the app was closed meanwhile.
        shutDown()
        start()
        downloads.start()
        source.letGo()
        rows(id).single().let {
            assertThat(listOf(it.chapter.state, it.chapter.pages, it.chapter.dropped)).isEqualTo(listOf(State.READY, 3, false))
            assertThat(it.pagesHere()).hasSize(3)
        }
        downloads.getBack(id, stopped.single().second)
        assertThat(longer(id, 5).pagesHere()).hasSize(5)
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

    @Test
    fun `whoever looks for new chapters of one comic doesn't wait for a server that holds up the look at all of them`() = test {
        val home = TestSource("home", "Home server")
        // Each question waits for an answer of its own.
        val answers = CopyOnWriteArrayList<CompletableDeferred<Unit>>()
        var isSlow = false
        val slow = object : ChapterSource by home {
            override suspend fun chapters(key: SeriesKey, marker: String?): ChapterList? {
                if (isSlow) CompletableDeferred<Unit>().also { answers += it }.await()
                return home.chapters(key, marker)
            }
        }
        suspend fun asked(count: Int) = withTimeout(60_000) { while (answers.size < count) delay(20) }
        try {
            start(more = listOf(slow))
            source.put("Salt Tower", *chapters(1))
            home.put("The Night Porter", *chapters(1))
            val id = downloads.take(offer("salt"), Keep.PICKED, newToo = false)
            val porter = downloads.take(downloads.look(home.search("porter").items.single()), Keep.PICKED, newToo = false)
            isSlow = true
            val all = async { downloads.lookForNew(rightNow = true) }
            asked(1)
            source.put("Salt Tower", *chapters(3))
            assertThat(withTimeout(20_000) { downloads.lookForNew(only = id, rightNow = true) }).isEqualTo(2)
            assertThat(all.isCompleted).isFalse()
            // And of the one that is being asked right now somebody hears what is new, whoever gets the answer first.
            home.put("The Night Porter", *chapters(2))
            val one = async { downloads.lookForNew(only = porter, rightNow = true) }
            asked(2)
            answers[0].complete(Unit)
            withTimeout(60_000) { all.await() }
            assertThat(rows(porter)).hasSize(2)
            answers[1].complete(Unit)
            assertThat(withTimeout(60_000) { one.await() }).isEqualTo(1)
            // Nobody asks for one that was taken out of the library.
            library.remove(id)
            source.put("Salt Tower", *chapters(4))
            assertThat(downloads.lookForNew(only = id, rightNow = true)).isEqualTo(0)
        } finally {
            home.close()
        }
    }

    @Test
    fun `of two taps on the same chapter only the first one has begun something`() = test {
        start()
        for (i in 1..5) {
            source.put("Moss $i", *chapters(3))
            source.most = 0
            val offer = offer("moss $i")
            val both = List(2) { async(Dispatchers.Default) { downloads.begin(offer, setOf(offer.list.chapters[1].key), null) } }.awaitAll()
            assertThat(both.map { it.chapters.size }).containsExactly(1, 0)
            assertThat(both.first { it.chapters.isNotEmpty() }.isNew).isTrue()
            assertThat(both.first { it.chapters.isEmpty() }.isNew).isFalse()
        }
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
