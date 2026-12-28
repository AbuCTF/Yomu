package io.github.abuctf.yomu

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.Choice
import io.github.abuctf.yomu.downloads.Going
import io.github.abuctf.yomu.downloads.Mark
import io.github.abuctf.yomu.downloads.Offer
import io.github.abuctf.yomu.downloads.Plan
import io.github.abuctf.yomu.downloads.Removal
import io.github.abuctf.yomu.downloads.Room
import io.github.abuctf.yomu.downloads.costWords
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.downloads.listing
import io.github.abuctf.yomu.downloads.nearestOf
import io.github.abuctf.yomu.downloads.placeOf
import io.github.abuctf.yomu.downloads.saidRanges
import io.github.abuctf.yomu.downloads.spanWords
import io.github.abuctf.yomu.downloads.tileFor
import io.github.abuctf.yomu.library.Handful
import io.github.abuctf.yomu.library.More
import io.github.abuctf.yomu.library.OpenSheets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import yomu.engine.Net
import yomu.engine.State as Stage
import yomu.source.ChapterKey

/** What "How many chapters?" counts, and what it stores. */
@RunWith(AndroidJUnit4::class)
class HowManyTest {
    @get:Rule val temporary = TemporaryFolder()
    private val source = TestSource()
    private val page = samplePages("The last letter").take(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val db by lazy { Db.open(context, "how-many.db") }
    private val phone by lazy { TestHardware(temporary.newFolder("chapters")) }
    private val graph by lazy { testGraph(context, db, scope, phone, source).also { scope.launch { it.downloads.work() } } }
    private val downloads get() = graph.downloads
    private val library get() = graph.library

    @After
    fun close() {
        scope.stop()
        db.close()
        source.close()
    }

    private fun chapters(count: Int) = List(count) { "${it + 1}. Day ${it + 1}" to page.map { page -> page.named("day $it") } }.toTypedArray()
    private suspend fun offer(): Offer = downloads.look(source.search("moss").items.single())
    private suspend fun rows(id: Long): List<ChapterRow> = library.chapters(id).first()
    private suspend fun until(id: Long, what: (List<ChapterRow>) -> Boolean): List<ChapterRow> = withTimeout(60_000) { library.chapters(id).first(what) }
    private suspend fun ready(id: Long, count: Int) = until(id) { rows -> rows.count { it.chapter.state == State.READY } == count }
    private suspend fun waiting(count: Int) = withTimeout(60_000) { downloads.status.first { all -> all.values.count { it.state == Stage.WANTED } == count } }
    private suspend fun plan(id: Long) = downloads.origin(id).first()!!.let { origin -> Plan.of(origin, rows(id), 10) { row -> downloads.status.value[row.chapter.download]?.takeIf { it.state == Stage.WANTED && row.chapter.state == State.AWAY } } }
    private fun List<Plan.Item>.keys(): Set<ChapterKey> = mapNotNullTo(HashSet()) { it.key }
    private fun Offer.first(count: Int): Set<ChapterKey> = list.chapters.take(count).mapTo(HashSet()) { it.key }

    @Test
    fun `the number means new chapters, and staying ahead counts what was here before`() = test {
        source.put("Moss Kingdom", *chapters(40))
        val offer = offer()
        assertThat(Plan.of(offer, 10).run { left.size to wished }).isEqualTo(40 to 10)
        val id = downloads.begin(offer, offer.first(25), null).series
        ready(id, 25)
        // Nobody has chosen anything for the whole series yet.
        assertThat(downloads.origin(id).first()!!.let { Triple(it.keep, it.newToo, it.wished) }).isEqualTo(Triple(Keep.PICKED, false, null))
        val plan = plan(id)
        assertThat(Triple(plan.left.size, plan.ready, plan.chosen)).isEqualTo(Triple(15, 25, null))
        assertThat(plan.left.first().number).isEqualTo("26")
        downloads.begin(id, plan.left.take(10).keys(), Choice(Keep.NEXT, newToo = true, count = 10))
        assertThat(downloads.origin(id).first()!!.let { listOf(it.keep, it.ahead, it.newToo, it.wished) }).isEqualTo(listOf(Keep.NEXT, 35, true, 10))
        ready(id, 35)
        assertThat(plan(id).run { Triple(left.size, wished, chosen) }).isEqualTo(Triple(5, 10, true to true))
        // One is finished, and the next one comes without anybody opening another one.
        library.setRead(library.seriesNow(id)!!, listOf(rows(id).first().chapter), true)
        downloads.readOn(id)
        ready(id, 36)
        delay(300)
        assertThat(rows(id).count { it.chapter.state == State.READY }).isEqualTo(36)
    }

    @Test
    fun `what is here already belongs to a choice that begins before it`() = test {
        source.put("Moss Kingdom", *chapters(20))
        val offer = offer()
        val some = offer.list.chapters.filterIndexed { i, _ -> i in listOf(0, 2, 5, 9) }.mapTo(HashSet()) { it.key }
        val id = downloads.begin(offer, some, null).series
        ready(id, 4)
        library.setRead(library.seriesNow(id)!!, listOf(rows(id).first().chapter), true)
        val plan = plan(id)
        fun numbers(keys: Set<ChapterKey>) = plan.chapters.filter { it.key in keys }.map { it.number }
        assertWithMessage("2, 4 and 5").that(numbers(plan.hereAmong(3))).containsExactly("3")
        assertWithMessage("2, 4, 5 and 7").that(numbers(plan.hereAmong(4))).containsExactly("3", "6").inOrder()
        assertWithMessage("all of them, but not what is read").that(numbers(plan.hereAmong(plan.left.size))).containsExactly("3", "6", "10").inOrder()
    }

    @Test
    fun `counting ahead stops at the first gap`() = test {
        source.put("Moss Kingdom", *chapters(20))
        val offer = offer()
        val some = offer.list.chapters.filterIndexed { i, _ -> i in 0..4 || i in 10..14 }.mapTo(HashSet()) { it.key }
        val id = downloads.begin(offer, some, null).series
        ready(id, 10)
        val plan = plan(id)
        // Chapters 6 to 9, and 10 to 15 is only here from 11 on.
        assertThat(plan.left.take(4).map { it.number }).isEqualTo(listOf("6", "7", "8", "9"))
        downloads.begin(id, plan.left.take(4).keys(), Choice(Keep.NEXT, newToo = false, count = 4))
        assertThat(downloads.origin(id).first()!!.ahead).isEqualTo(9)
    }

    @Test
    fun `a smaller number takes nothing out of the line`() = test {
        source.put("Moss Kingdom", *chapters(30))
        source.most = 0
        val offer = offer()
        val id = downloads.begin(offer, offer.first(20), Choice(Keep.NEXT, newToo = true, count = 20)).series
        waiting(20)
        val plan = plan(id)
        assertThat(plan.left.map { it.number }).isEqualTo((21..30).map { "$it" })
        downloads.begin(id, plan.left.take(3).keys(), Choice(Keep.PICKED, newToo = false, count = 3))
        waiting(23)
        assertThat(downloads.origin(id).first()!!.let { Triple(it.keep, it.newToo, it.wished) }).isEqualTo(Triple(Keep.PICKED, false, 3))
    }

    @Test
    fun `a start can be taken back, with all that it has changed`() = test {
        source.put("Moss Kingdom", *chapters(12))
        val offer = offer()
        val new = downloads.begin(offer, offer.first(5), Choice(Keep.NEXT, newToo = true, count = 5))
        val id = new.series
        assertThat(new.isNew).isTrue()
        ready(id, 5)
        // The sixth and the seventh had been here and were removed.
        downloads.get(id, rows(id).slice(5..6).map { it.chapter })
        ready(id, 7)
        downloads.remove(rows(id).slice(5..6).map { it.chapter })
        ready(id, 5)
        val before = downloads.origin(id).first()!!
        val dropped = rows(id).map { it.chapter.dropped }
        val more = downloads.begin(id, plan(id).left.keys(), Choice(Keep.ALL, newToo = false, count = 7))
        assertThat(more.isNew).isFalse()
        ready(id, 12)
        downloads.takeBack(more)
        ready(id, 5)
        assertThat(downloads.origin(id).first()).isEqualTo(before)
        assertThat(rows(id).map { it.chapter.dropped }).isEqualTo(dropped)
        assertThat(rows(id).map { it.chapter.state == State.READY }).isEqualTo(List(12) { it < 5 })
        // What was new to the library goes with its first chapters.
        downloads.takeBack(new)
        ready(id, 0)
        assertThat(library.shelf.first()).isEmpty()
        // Not only hidden, or files of this title would stay hidden with it.
        assertThat(library.seriesNow(id)).isNull()
        // One that somebody had taken out of the library before is only out of it again.
        val again = downloads.begin(offer(), offer.first(2), null)
        ready(again.series, 2)
        library.remove(again.series)
        val third = downloads.begin(offer(), offer.first(3), null)
        assertThat(third.series to third.isNew).isEqualTo(again.series to true)
        downloads.takeBack(third)
        assertThat(library.seriesNow(again.series)!!.hidden).isTrue()
        assertThat(ready(again.series, 2)).hasSize(12)
    }

    @Test
    fun `staying ahead brings back what was removed once, and exact chapters don't`() = test {
        source.put("Moss Kingdom", *chapters(8))
        val offer = offer()
        val id = downloads.begin(offer, offer.first(8), null).series
        ready(id, 8)
        downloads.remove(rows(id).map { it.chapter })
        ready(id, 0)
        downloads.begin(id, setOf(offer.list.chapters[7].key), null)
        ready(id, 1)
        assertThat(rows(id).count { it.chapter.dropped }).isEqualTo(7)
        downloads.begin(id, plan(id).left.take(2).keys(), Choice(Keep.NEXT, newToo = false, count = 2))
        ready(id, 3)
        assertThat(rows(id).count { it.chapter.dropped }).isEqualTo(0)
        library.setRead(library.seriesNow(id)!!, rows(id).take(2).map { it.chapter }, true)
        downloads.readOn(id)
        assertThat(ready(id, 5).map { it.chapter.state == State.READY }).isEqualTo(listOf(true, true, true, true, false, false, false, true))
    }

    @Test
    fun `new chapters come without staying ahead, if somebody wants that`() = test {
        for (yes in listOf(true, false)) {
            source.put("Moss Kingdom", *chapters(4))
            val offer = offer()
            val id = downloads.begin(offer, offer.first(2), Choice(Keep.PICKED, newToo = yes, count = 2)).series
            ready(id, 2)
            source.put("Moss Kingdom", *chapters(5))
            assertThat(downloads.lookForNew(rightNow = true)).isEqualTo(1)
            if (yes) ready(id, 3) else delay(300)
            assertWithMessage("$yes").that(rows(id).map { it.chapter.state == State.READY }).isEqualTo(listOf(true, true, false, false, yes))
            downloads.remove(rows(id).map { it.chapter })
            library.remove(id)
            source.put("Moss Kingdom", *chapters(4))
            downloads.lookForNew(rightNow = true)
        }
    }

    @Test
    fun `mobile data is only for the chapters that somebody has said yes for`() = test {
        source.put("Moss Kingdom", *chapters(6))
        phone.net.value = Net(online = true, metered = true, wifi = false)
        val offer = offer()
        assertThat(downloads.waitsForWifi.first()).isTrue()
        val id = downloads.begin(offer, offer.first(2), null, onMobile = true).series
        ready(id, 2)
        val more = downloads.begin(id, offer.first(4), null)
        delay(500)
        assertThat(rows(id).count { it.chapter.state == State.READY }).isEqualTo(2)
        downloads.useMobile(id, more.chapters)
        ready(id, 4)
    }

    @Test
    fun `what was read counts again, also after the series was taken out and in a new library`() = test {
        source.put("Moss Kingdom", *chapters(20))
        val first = offer()
        assertThat(first.home).isNull()
        val id = downloads.begin(first, first.first(5), null).series
        ready(id, 5)
        library.setRead(library.seriesNow(id)!!, rows(id).take(5).map { it.chapter }, true)
        assertThat(offer().run { home to read.size }).isEqualTo(id to 5)
        library.remove(id)
        val again = offer()
        assertThat(again.home).isNull()
        assertThat(again.before).isNull()
        assertThat(again.read).isEqualTo(first.first(5))
        assertThat(Plan.of(again, 10).left.first().number).isEqualTo("6")
        // As in a backup that was put into a new app: only the places are there.
        downloads.remove(rows(id).map { it.chapter })
        db.openHelper.writableDatabase.execSQL("DELETE FROM Series")
        assertThat(offer().run { here.size to read }).isEqualTo(0 to first.first(5))
    }

    @Test
    fun `taking back the first download of a series that was only files leaves the files`() = test {
        source.put("Moss Kingdom", *chapters(6))
        val id = db.library().insert(Series(key = "moss kingdom", title = "Moss Kingdom", addedAt = 1))
        // The fifth is damaged, and the sixth can't be reached at the moment.
        val states = mapOf(0 to State.READY, 4 to State.BROKEN, 5 to State.GONE)
        val made = listing(id, emptyList(), offer().list.chapters, 0).insert
        db.library().insert(
            states.entries.mapIndexed { i, (at, state) ->
                Chapter(seriesId = id, key = made[at].key, position = i, number = "${at + 1}", fileName = "${at + 1}.cbz", kind = Kind.ZIP, place = "content://comics/${at + 1}", bytes = 9, state = state, pages = 1, addedAt = 1)
            },
        )
        val files = db.library().chapters(id)
        library.covers.saveCover(id, samplePages("First wind")[0])
        db.library().coverChanged(id, files[0].id)
        val offer = offer()
        assertThat(offer.home).isEqualTo(id)
        assertThat(offer.here).isEqualTo(offer.first(1))
        val begun = downloads.begin(offer, Plan.of(offer, 10).left.take(2).keys(), Choice(Keep.NEXT, newToo = true, count = 2))
        assertThat(begun.series to begun.isNew).isEqualTo(id to false)
        ready(id, 3)
        downloads.takeBack(begun)
        assertThat(until(id) { it.size == 3 }.map { it.chapter }).isEqualTo(files)
        assertThat(downloads.origin(id).first()).isNull()
        delay(300)
        assertThat(downloads.lookForNew(rightNow = true)).isEqualTo(0)
        assertThat(db.library().chapters(id)).isEqualTo(files)
        // With the cover that was made of its first page.
        assertThat(library.seriesNow(id)!!.let { it.hidden to it.coverOf }).isEqualTo(false to files[0].id)
    }

    @Test
    fun `a start that chose nothing takes nothing back that was chosen since`() = test {
        source.put("Moss Kingdom", *chapters(12))
        val offer = offer()
        val id = downloads.begin(offer, offer.first(3), Choice(Keep.PICKED, newToo = false, count = 3)).series
        val few = downloads.begin(id, offer.first(4), null)
        val more = downloads.begin(id, offer.first(5), Choice(Keep.PICKED, newToo = true, count = 1))
        downloads.takeBack(few)
        assertThat(downloads.origin(id).first()!!.let { it.newToo to it.wished }).isEqualTo(true to 1)
        // And the same if somebody has changed it on the page of the series.
        downloads.choose(id, Keep.NEXT, newToo = true, ahead = 5)
        downloads.takeBack(more)
        assertThat(downloads.origin(id).first()!!.let { it.keep to it.ahead }).isEqualTo(Keep.NEXT to 5)
    }

    @Test
    fun `what is just being removed can come again by itself`() = test {
        source.put("Moss Kingdom", *chapters(10))
        val offer = offer()
        val id = downloads.begin(offer, offer.first(6), null).series
        ready(id, 6)
        val going = downloads.removeSoon(rows(id).slice(3..5).map { it.chapter })
        // Chapter 4 is asked for again, and 5 and 6 aren't. So it stays 4 ahead.
        val begun = downloads.begin(id, setOf(offer.list.chapters[3].key), Choice(Keep.NEXT, newToo = false, count = 1))
        going.finish()
        assertThat(downloads.origin(id).first()!!.ahead).isEqualTo(4)
        assertThat(ready(id, 4).map { it.chapter.state == State.READY }).isEqualTo(List(10) { it < 4 })
        delay(300)
        assertThat(rows(id).count { it.chapter.dropped }).isEqualTo(0)
        library.setRead(library.seriesNow(id)!!, rows(id).take(1).map { it.chapter }, true)
        downloads.readOn(id)
        ready(id, 5)
        downloads.takeBack(begun)
        assertThat(rows(id).filter { it.chapter.dropped }.map { it.chapter.number }).isEqualTo(listOf("5", "6"))
    }

    @Test
    fun `a yes to mobile data outlasts a stop that was taken back`() = test {
        source.put("Moss Kingdom", *chapters(4))
        source.most = 0
        val offer = offer()
        val id = downloads.begin(offer, offer.first(2), null, onMobile = true).series
        downloads.begin(id, offer.first(4), null)
        suspend fun onMobile() = waiting(4).filterValues { it.onMobile }.keys
        assertThat(onMobile()).isEqualTo(offer.first(2))
        val before = downloads.origin(id).first()!!
        val gone = downloads.stop(id, forGood = true)
        assertThat(gone).hasSize(4)
        waiting(0)
        downloads.goOn(before, gone)
        assertThat(onMobile()).isEqualTo(offer.first(2))
        // Who stops it and asks for it anew hasn't said so.
        downloads.stop(id)
        downloads.get(id, gone)
        waiting(4)
        downloads.goOn(before, downloads.stop(id))
        assertThat(onMobile()).isEmpty()
        // The same for a few that were picked out of the list.
        val some = rows(id).take(3).map { it.chapter }
        downloads.remove(some)
        waiting(1)
        downloads.get(id, some.take(1), onMobile = true)
        downloads.get(id, some.drop(1))
        waiting(4)
        downloads.remove(some)
        waiting(1)
        downloads.getBack(id, some)
        assertThat(onMobile()).isEqualTo(offer.first(1))
    }

    @Test
    fun `the number that somebody types`() {
        fun items(count: Int) = List<String?>(count) { "${it + 1}" }
        val seasons = items(50) + items(50)
        assertThat(placeOf(seasons, "5", near = 54)).isEqualTo(54)
        assertThat(placeOf(seasons, "5", near = 3)).isEqualTo(4)
        assertThat(placeOf(seasons, "9", near = 10, notBefore = 54)).isEqualTo(58)
        assertThat(placeOf(seasons, "3", near = 60, notBefore = 54)).isEqualTo(52)
        // The end can be the end of the season, but never in one before.
        val second = items(50) + items(24)
        assertThat(placeOf(second, "99", near = 60, notBefore = 54)).isEqualTo(73)
        assertThat(placeOf(second, "40", near = 60, notBefore = 54)).isEqualTo(73)
        assertThat(placeOf(second, "99", near = 9, notBefore = 4)).isEqualTo(49)
        assertThat(placeOf(second, "40", near = 60)).isEqualTo(39)
        assertThat(placeOf(seasons, "99", near = 90)).isEqualTo(99)
        val all = items(24)
        assertThat(placeOf(all, "07", near = 0)).isEqualTo(6)
        assertThat(placeOf(all, "500", near = 0)).isEqualTo(23)
        for (nothing in listOf("", " ", "0", "7.5", "seven", "."))  assertWithMessage(nothing).that(placeOf(all, nothing, near = 0)).isNull()
        val half = all + "24.5"
        assertThat(placeOf(half, "24,5", near = 0)).isEqualTo(24)
        assertThat(placeOf(listOf(null), "5", near = 0)).isNull()
        // "Go to" always leads somewhere: to the nearest, and to the lower of two that are as near.
        val holes = listOf("1", "2", null, "6", "44", "46")
        assertThat(nearestOf(holes, "4", near = 0)).isEqualTo(1)
        assertThat(nearestOf(holes, "5", near = 0)).isEqualTo(3)
        assertThat(nearestOf(holes, "45", near = 0)).isEqualTo(4)
        assertThat(nearestOf(holes, "900", near = 0)).isEqualTo(5)
        assertThat(nearestOf(holes, "0", near = 0)).isEqualTo(0)
        assertThat(nearestOf(listOf(null, null, null), "2", near = 0)).isEqualTo(1)
        assertThat(nearestOf(holes, ".", near = 0)).isNull()
    }

    @Test
    fun `the picture of a comic is said in ranges`() {
        val numbers = List(186) { "${it + 1}" }
        val marks = List(186) { if (it < 31) Mark.READ else if (it < 56) Mark.HERE else Mark.AWAY }
        assertThat(saidRanges(marks, numbers)).isEqualTo("186 chapters. Read, 1 to 31. On this phone, 32 to 56. Not here, 57 to 186.")
        assertThat(saidRanges(listOf(Mark.HERE, Mark.AWAY, Mark.HERE), listOf("1", "2", "3"))).isEqualTo("3 chapters. On this phone, 1 and 3. Not here, 2.")
        assertThat(saidRanges(List(9) { if (it % 2 == 0) Mark.HERE else Mark.AWAY }, List(9) { null })).isEqualTo("9 chapters. On this phone, 5 chapters between 1 and 9. Not here, 4 chapters between 2 and 8.")
    }

    @Test
    fun `where there is little room the tiles get lower, and a long series goes without them`() {
        val phone = 328.dp
        assertThat(listOf(1, 24, 60).map { tileFor(it, 300.dp, phone) }).containsExactly(32.dp, 32.dp, 32.dp)
        assertThat(listOf(104, 103, 91, 80, 79).map { tileFor(24, it.dp, phone) }).containsExactly(32.dp, 28.dp, 24.dp, 24.dp, null).inOrder()
        assertThat(listOf(60, 186, 400, 1000).map { tileFor(it, 130.dp, phone) }).containsExactly(null, 32.dp, null, 32.dp).inOrder()
        assertWithMessage("on a tablet more of them stand beside each other").that(listOf(60, 186, 400).map { tileFor(it, 120.dp, 608.dp) }).containsExactly(32.dp, 32.dp, null).inOrder()
        assertThat(tileFor(3000, Dp.Infinity, phone)).isNotNull()
    }

    /** What the sheet does with one of its ways to make room. */
    private suspend fun waysToRemove(id: Long) = Removal.of(rows(id)).associate { way -> way.going to way.rows.map { it.chapter.number!!.toInt() } }

    @Test
    fun `the ways to make room`() = test {
        source.put("Moss Kingdom", *chapters(24))
        val offer = offer()
        val id = downloads.begin(offer, offer.first(16), null).series
        ready(id, 16)
        assertThat(waysToRemove(id)).isEqualTo(mapOf(Going.LATER to (11..16).toList(), Going.EVERYTHING to (1..16).toList()))
        library.setRead(library.seriesNow(id)!!, rows(id).take(3).map { it.chapter }, true)
        assertThat(waysToRemove(id)).isEqualTo(mapOf(Going.READ to listOf(1, 2, 3), Going.LATER to listOf(1, 2, 3, 14, 15, 16), Going.EVERYTHING to (1..16).toList()))
        // The next ones count from the one that somebody is in the middle of. It stays, and what is before it can go.
        library.keepPlace(library.seriesNow(id)!!, rows(id)[14].chapter, 0, 0.4, 0.4, false)
        assertThat(waysToRemove(id)[Going.LATER]).isEqualTo((1..14).toList())
        library.setRead(library.seriesNow(id)!!, listOf(rows(id)[14].chapter), false)
        // With nothing further on, "all but the next 10" is the same as what was read, and isn't said twice.
        downloads.remove(rows(id).slice(13..15).map { it.chapter })
        ready(id, 13)
        assertThat(waysToRemove(id).keys).isEqualTo(setOf(Going.READ, Going.EVERYTHING))
        library.setRead(library.seriesNow(id)!!, rows(id).take(13).map { it.chapter }, true)
        assertThat(waysToRemove(id).keys).isEqualTo(setOf(Going.READ))
        downloads.remove(rows(id).map { it.chapter })
        ready(id, 0)
        assertThat(waysToRemove(id)).isEmpty()
    }

    @Test
    fun `all but the next 10 stays that way, and the others come again when somebody reads on`() = test {
        source.put("Moss Kingdom", *chapters(24))
        val offer = offer()
        val id = downloads.begin(offer, offer.first(24), Choice(Keep.ALL, newToo = true, count = 24)).series
        ready(id, 24)
        library.setRead(library.seriesNow(id)!!, rows(id).take(2).map { it.chapter }, true)
        val before = downloads.origin(id).first()!!
        val way = Removal.of(rows(id)).first { it.going == Going.LATER }
        val going = downloads.removeSoon(way.rows.map { it.chapter }, comeBack = way.rows.filter { !it.isRead }.mapTo(HashSet()) { it.chapter.id })
        assertThat(downloads.stayAtMost(id, Removal.STAY)).isEmpty()
        going.finish()
        ready(id, 10)
        delay(300)
        assertThat(rows(id).map { it.chapter.state == State.READY }).isEqualTo(List(24) { it in 2..11 })
        assertThat(downloads.origin(id).first()!!.let { Triple(it.keep, it.ahead, it.newToo) }).isEqualTo(Triple(Keep.NEXT, 10, true))
        library.setRead(library.seriesNow(id)!!, rows(id).slice(2..2).map { it.chapter }, true)
        downloads.readOn(id)
        assertThat(ready(id, 11).map { it.chapter.state == State.READY }).isEqualTo(List(24) { it in 2..12 })
        // And the choice from before comes back with "Undo", without a download that nobody asked for.
        downloads.goOn(before, emptyList())
        assertThat(downloads.origin(id).first()!!.keep).isEqualTo(Keep.ALL)
        delay(300)
        assertThat(rows(id).count { it.chapter.state == State.READY }).isEqualTo(11)
    }

    @Test
    fun `what waits further on than the next 10 leaves the line, and comes back with Undo`() = test {
        source.put("Moss Kingdom", *chapters(20))
        source.most = 0
        val offer = offer()
        val id = downloads.begin(offer, offer.first(20), Choice(Keep.NEXT, newToo = false, count = 20)).series
        waiting(20)
        val before = downloads.origin(id).first()!!
        val gone = downloads.stayAtMost(id, 10)
        assertThat(gone.map { it.number }).isEqualTo((11..20).map { "$it" })
        waiting(10)
        assertThat(rows(id).count { it.chapter.dropped }).isEqualTo(0)
        val after = downloads.origin(id).first()!!
        downloads.goOn(before, gone, after)
        waiting(20)
        assertThat(downloads.origin(id).first()).isEqualTo(before)
        // Whoever has chosen something else in the meantime keeps that.
        val again = downloads.stayAtMost(id, 10)
        downloads.followNew(id, true)
        downloads.goOn(before, again, after)
        waiting(20)
        assertThat(downloads.origin(id).first()!!.let { it.ahead to it.newToo }).isEqualTo(10 to true)
        // Who picks chapters by hand still does.
        downloads.choose(id, Keep.PICKED, newToo = false)
        downloads.stayAtMost(id, 10)
        assertThat(downloads.origin(id).first()!!.keep).isEqualTo(Keep.PICKED)
    }

    @Test
    fun `the words for what else can be picked`() {
        fun rows(vararg names: Pair<String?, String?>) = names.mapIndexed { i, (volume, number) ->
            ChapterRow(Chapter(id = i.toLong(), seriesId = 1, key = "$i", position = i, volume = volume, number = number, fileName = "Moss ${volume ?: "end"}.cbz", kind = Kind.ZIP, place = "$i", addedAt = 0), null, null, null, null, null)
        }
        fun words(all: List<ChapterRow>, vararg picked: Long) = Handful(all, picked.toSet()) { false }.gapWords
        val volumes = rows("1" to null, "2" to null, "3" to null, null to null)
        assertThat(words(volumes, 2)).isEqualTo("Also pick volume 1 to 2")
        assertThat(words(volumes, 1)).isEqualTo("Also pick volume 1")
        assertThat(words(volumes, 3)).isEqualTo("Also pick volume 1 to 3")
        val again = rows("1" to "8", "1" to "9", "1" to "10", "2" to "1", "2" to "2")
        assertThat(words(again, 0, 4)).isEqualTo("Also pick the 3 between")
        assertThat(words(again, 0, 3)).isEqualTo("Also pick 9 to 10")
        assertThat(words(again, 1)).isEqualTo("Also pick chapter 8")
        assertThat(words(rows(null to null, "1" to null), 1)).isEqualTo("Also pick Moss end")
    }

    @Test
    fun `whoever goes to another series is done with the one before`() {
        val sheets = OpenSheets()
        sheets.of(1).picked = setOf(3L)
        sheets.of(2).ask = More.REMOVE
        sheets.only(2)
        assertThat(sheets.open()).isEqualTo(2)
        assertThat(sheets.of(1).isOpen).isFalse()
        sheets.only(5)
        assertThat(sheets.open()).isNull()
    }

    private fun items(count: Int, bytes: Long = 0, read: Int = 0, here: IntRange = IntRange.EMPTY) = List(count) { Plan.Item(ChapterKey("shelf", "moss", "$it"), "${it + 1}", null, bytes, 0, it + 1 in here, it < read) }

    @Test
    fun `how many fit leaves the phone a gigabyte`() {
        val plan = Plan(items(100, bytes = 10_000_000), finished = false, wished = 10)
        assertThat(plan.fits(3_000_000_000)).isEqualTo(100)
        assertThat(plan.fits(1_500_000_000)).isEqualTo(50)
        assertThat(plan.fits(1_009_999_999)).isEqualTo(0)
        assertThat(plan.fits(0)).isEqualTo(0)
        // Without any size nobody can say, and then nobody is held up.
        assertThat(Plan(items(5), finished = false, wished = 10).fits(0)).isEqualTo(5)
        assertThat(Plan.amounts(12)).isEqualTo(listOf(3, 5, 10))
        assertThat(Plan.amounts(10)).isEqualTo(listOf(3, 5))
        assertThat(Plan.amounts(38)).isEqualTo(listOf(5, 10, 25))
        assertThat(Plan.amounts(130)).isEqualTo(listOf(10, 25, 50))
        assertThat(Plan.amounts(900)).isEqualTo(listOf(25, 50, 100))
    }

    @Test
    fun `chapters in words`() {
        val all = items(60, read = 3, here = 10..12)
        assertThat(spanWords(all, (3..8).toList())).isEqualTo("Chapters 4 to 9")
        assertThat(spanWords(all, listOf(4))).isEqualTo("Chapter 5")
        // Those in between are here already, so it is one row of chapters.
        assertThat(spanWords(all, listOf(8, 12)) { it.here }).isEqualTo("Chapters 9 to 13")
        assertThat(spanWords(all, listOf(8, 12))).isEqualTo("Chapters 9 and 13")
        assertThat(spanWords(all, (0..30) + (41..55))).isEqualTo("Chapters 1 to 31 and 42 to 56")
        assertThat(spanWords(all, listOf(0, 2, 4, 6))).isEqualTo("4 chapters between 1 and 7")
        assertThat(spanWords(emptyList(), emptyList())).isEmpty()
        val named = listOf(Plan.Item(null, null, "Prologue", 0, 0, here = false, read = false)) + all
        assertThat(spanWords(named, listOf(0))).isEqualTo("Prologue")
        assertThat(spanWords(named, listOf(0, 1, 2))).isEqualTo("Prologue to chapter 2")
        assertThat(costWords(96_000_000, Room(38_000_000_000, 400_000))).isEqualTo("About 96 MB and 4 min. 38 GB free.")
        assertThat(costWords(null, Room(38_000_000_000, 400_000))).isEqualTo("38 GB free.")
        assertThat(costWords(96_000_000, Room(Long.MAX_VALUE, 0))).isEqualTo("About 96 MB.")
    }
}
