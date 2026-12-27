package io.github.abuctf.yomu

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.MihonFile.Item
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Progress
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.Sitting
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.Waiting
import io.github.abuctf.yomu.data.dayOf
import io.github.abuctf.yomu.data.with
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.moving.Along
import io.github.abuctf.yomu.moving.Elsewhere
import io.github.abuctf.yomu.moving.End
import io.github.abuctf.yomu.moving.Mover
import io.github.abuctf.yomu.moving.Moving
import io.github.abuctf.yomu.moving.NoFile
import io.github.abuctf.yomu.moving.alongWords
import io.github.abuctf.yomu.moving.daysIn
import io.github.abuctf.yomu.moving.isPlaces
import io.github.abuctf.yomu.moving.longer
import io.github.abuctf.yomu.moving.newer
import io.github.abuctf.yomu.moving.nextWords
import io.github.abuctf.yomu.moving.placesIn
import io.github.abuctf.yomu.moving.together
import io.github.abuctf.yomu.moving.whichTen
import io.github.abuctf.yomu.moving.with
import io.github.abuctf.yomu.moving.words
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import yomu.comic.AimElsewhere
import yomu.comic.ChapterElsewhere
import yomu.comic.ComicElsewhere
import yomu.engine.Net
import yomu.source.Problem
import yomu.source.SourceException
import yomu.sources.opds.NoSearch

/** Somebody comes from Mihon or Tachiyomi, with the backup file that it makes. */
@RunWith(AndroidJUnit4::class)
class MovingTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val big = TestSource("big", "Big Shelf")
    private val small = TestSource("small", "Small Shelf")
    private lateinit var phone: Phone
    private val graph get() = phone.graph
    private val moving get() = graph.movingIn
    private val today = System.currentTimeMillis() - 3_600_000

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        phone = Phone(compose, temporary.newFolder("Comics"), big, small)
        val pages = samplePages("The last letter")
        fun chapters(title: String, count: Int) = Array(count) { i -> "${i + 1}. Chapter ${i + 1}" to pages.map { it.named("$title $i") } }
        for ((title, count) in listOf("Salt Tower" to 30, "Lantern Street" to 12, "Kite Season" to 6, "Moss Kingdom" to 9)) big.put(title, *chapters(title, count))
        for ((title, count) in listOf("Salt Tower" to 20, "Orbit Club" to 8)) small.put(title, *chapters(title, count))
        phone.size(360, 800)
    }

    @After
    fun tearDown() {
        phone.close()
        big.close()
        small.close()
    }

    private fun file(bytes: ByteArray): Uri = Uri.fromFile(temporary.newFile().apply { writeBytes(bytes) })
    private fun open(file: MihonFile) = moving.open(file(file.make()))
    private suspend fun until(what: (Moving) -> Boolean): Moving = withTimeout(60_000) { moving.now.first { it != null && what(it) }!! }
    private suspend fun looked(): Moving = until { !it.isLooking && !it.isReading }
    private suspend fun row(title: String): SeriesRow = graph.library.shelf.first().single { it.series.title == title }
    private suspend fun place(title: String, chapter: Int): Progress? = row(title).series.let { graph.library.progress(it, graph.library.chaptersNow(it.id)[chapter - 1]) }

    private fun Moving.said() = comics.associate { mover ->
        mover.comic.title to when (val end = mover.end) {
            End.Coming -> "coming"
            is End.Found -> "${end.offer.sourceName}, ${end.next}"
            is End.Here -> "here, ${end.along.places}"
            is End.Nowhere -> "nowhere" + end.silent.joinToString("") { ", $it is silent" }
        }
    }

    // Where somebody is

    private fun one(number: String?, volume: String? = null, name: String = "Chapter $number", pages: Int = 0, key: String = listOfNotNull(volume?.let { "v$it" }, number ?: name).joinToString(" ")) =
        Chapter(id = 0, seriesId = 1, key = key, position = 0, volume = volume, number = number, title = null, fileName = name, kind = Kind.DOWNLOAD, place = "", bytes = 0, state = State.AWAY, pages = pages, addedAt = 0)

    private fun read(number: String?, volume: String? = null, at: Long = 50, name: String = "Chapter $number") = ChapterElsewhere(name, volume, number, finished = true, page = 0, at = at)
    private fun begun(number: String, page: Int, at: Long = 60) = ChapterElsewhere("Chapter $number", null, number, finished = false, page = page, at = at)
    private fun comic(vararg chapters: ChapterElsewhere, site: String? = "Big Shelf", aims: Set<AimElsewhere> = emptySet()) = Elsewhere(listOf(ComicElsewhere("Salt Tower", site, chapters.toList(), aims = aims)))
    private fun Elsewhere.said(rows: List<Chapter>, from: String? = "Big Shelf", now: Long = 100) = placesIn(rows, "salt tower", from, now).map { "${it.chapterKey}: ${if (it.finished) "read" else "page ${it.page}, ${Math.round(it.part * 100)}%"} at ${it.at}" }

    @Test
    fun `a chapter is found by its number, or by its name if it has none`() {
        val rows = listOf(one("1"), one("2"), one("2.5"), one("10.1"), one("10.10"), one(null, name = "A side story"))
        assertThat(comic(read("1"), read("2.5"), read("10.10"), read(null, name = "A Side-Story"), read("7")).said(rows)).containsExactly("1: read at 50", "2.5: read at 50", "10.10: read at 50", "A side story: read at 50")
        // The other app may only know 10.10 as the number 10.1, and then it means the first of the two.
        assertThat(comic(read("10.1")).said(rows)).containsExactly("10.1: read at 50")
    }

    @Test
    fun `where every volume begins with a chapter 1, only the volume says which one was read`() {
        val rows = listOf(one("1", "1"), one("2", "1"), one("1", "2"))
        assertThat(comic(read("1", "2")).said(rows)).containsExactly("v2 1: read at 50")
        assertThat(comic(read("1")).said(rows)).isEmpty()
        assertWithMessage("only one of them can be meant").that(comic(read("2")).said(rows)).containsExactly("v1 2: read at 50")
        // The same chapter twice, from two people who have put it there.
        assertThat(comic(read("3")).said(listOf(one("3"), one("3", key = "3 chapter 3 again")))).containsExactly("3: read at 50", "3 chapter 3 again: read at 50")
    }

    @Test
    fun `a chapter 3 is not all of volume 3, also where a server gives each volume a number`() {
        val rows = listOf(one("1", name = "Salt Tower v01"), one("3", name = "Salt Tower v03.cbz"))
        assertThat(comic(read("1"), read("3")).said(rows)).isEmpty()
        assertThat(comic(read("3", volume = "1", name = "Vol.1 Ch.3 - Rain")).said(rows)).isEmpty()
        assertWithMessage("whoever read it from that server has read the volume").that(comic(read("3", volume = "3", name = "3 - Salt Tower v03")).said(rows)).containsExactly("3: read at 50")
    }

    @Test
    fun `what stands in brackets doesn't keep a chapter from being found`() {
        val rows = listOf(one(null, name = "A side story", key = "side"), one(null, name = "The end (Digital)", key = "end"))
        assertThat(comic(read(null, name = "A side story (Digital)"), read(null, name = "The end (Digital)")).said(rows)).containsExactly("side: read at 50", "end: read at 50")
    }

    @Test
    fun `the same site can have a longer name, but not another word`() {
        fun isSame(theirs: String, ours: String) = comic(site = theirs).isFrom(ours) to comic(site = ours).isFrom(theirs)
        for ((theirs, ours) in listOf("Big Shelf (EN)" to "Big Shelf", "BigShelf" to "Big Shelf EN", "Komga" to "Komga at home", "big shelf" to "Big Shelf")) assertWithMessage("$theirs, $ours").that(isSame(theirs, ours)).isEqualTo(true to true)
        for ((theirs, ours) in listOf("MangaDex" to "Manga", "Shelf" to "Big Shelf", "Big Shelf" to "Small Shelf", "Big" to "Big Shelf")) assertWithMessage("$theirs, $ours").that(isSame(theirs, ours)).isEqualTo(false to false)
    }

    @Test
    fun `a page only counts where the pages are the same`() {
        val rows = listOf(one("4", pages = 20), one("5"))
        assertThat(comic(begun("4", 5)).said(rows)).containsExactly("4: page 5, 25% at 60")
        assertThat(comic(begun("4", 500)).said(rows)).containsExactly("4: page 19, 95% at 60")
        assertWithMessage("cut in another way there").that(comic(begun("4", 5)).said(rows, from = "Small Shelf")).isEmpty()
        assertWithMessage("nobody knows how many it has").that(comic(begun("5", 5)).said(rows)).isEmpty()
    }

    @Test
    fun `the time of a place is never one that is still to come, and one without a time is as old as can be`() {
        assertThat(comic(read("1", at = 500), read("2", at = 0)).said(listOf(one("1"), one("2")))).containsExactly("1: read at 100", "2: read at 100")
        assertThat(comic(read("1", at = 0)).said(listOf(one("1")))).containsExactly("1: read at 1")
    }

    @Test
    fun `what was read later on this phone stays, and so does what was read to its end`() {
        fun place(chapter: String, at: Long, finished: Boolean = true) = Progress("salt tower", chapter, 1, 0.0, 0.5, finished, at)
        val file = listOf(place("1", 50), place("2", 50), place("3", 50), place("4", 50, finished = false))
        val here = listOf(place("1", 60, finished = false), place("2", 40, finished = false), place("4", 10))
        assertThat(file.newer(here).map { it.chapterKey }).containsExactly("2", "3")
    }

    @Test
    fun `a comic that somebody had from two sites is one comic`() {
        val twice = together(listOf(
            ComicElsewhere("Kite Season", null, emptyList()),
            ComicElsewhere("Salt Tower", "Small Shelf", listOf(read("1", at = 10), begun("2", 3, at = 20))),
            ComicElsewhere("Salt Tower (Official)", "Big Shelf (EN)", listOf(read("2", at = 30))),
        ))
        assertThat(twice.map { it.title }).containsExactly("Salt Tower (Official)", "Kite Season").inOrder()
        assertThat(twice.first().said(listOf(one("1", pages = 9), one("2", pages = 9)))).containsExactly("1: read at 10", "2: read at 30")
        assertThat(twice.first().isFrom("Big Shelf")).isTrue()
        assertThat(twice.last().isFrom("Big Shelf")).isFalse()
    }

    @Test
    fun `what is set aside there is set aside here, unless the file says two different things`() {
        fun aim(vararg aims: AimElsewhere, chapters: Array<ChapterElsewhere> = emptyArray()) = comic(*chapters, aims = aims.toSet()).aim
        assertThat(listOf(aim(AimElsewhere.PAUSED), aim(AimElsewhere.DROPPED), aim(AimElsewhere.LATER))).containsExactly(Aim.PAUSED, Aim.DROPPED, Aim.LATER).inOrder()
        assertThat(aim()).isNull()
        assertThat(aim(AimElsewhere.READING)).isNull()
        assertThat(aim(AimElsewhere.PAUSED, AimElsewhere.READING)).isNull()
        assertThat(aim(AimElsewhere.PAUSED, chapters = arrayOf(read("1")))).isEqualTo(Aim.PAUSED)
        assertWithMessage("somebody has begun with it").that(aim(AimElsewhere.LATER, chapters = arrayOf(begun("1", 4)))).isNull()
        assertWithMessage("somebody has marked it as not read").that(aim(AimElsewhere.LATER, chapters = arrayOf(begun("1", 0)))).isEqualTo(Aim.LATER)
        // From two sites, and only one of them says anything.
        fun two(one: Set<AimElsewhere>, other: Set<AimElsewhere>) = Elsewhere(listOf(ComicElsewhere("Salt Tower", "Big Shelf", emptyList(), listOf("Rainy  days", "New"), one), ComicElsewhere("Salt Tower", "Small Shelf", emptyList(), listOf("rainy days", " "), other)))
        assertThat(two(setOf(AimElsewhere.PAUSED), emptySet()).aim).isEqualTo(Aim.PAUSED)
        assertThat(two(setOf(AimElsewhere.PAUSED), setOf(AimElsewhere.DROPPED)).aim).isNull()
        assertThat(two(emptySet(), emptySet()).lists).containsExactly("Rainy days", "New").inOrder()
    }

    @Test
    fun `a chapter counts for the day on which it was read last, and only once`() {
        val day = 86_400_000L
        val rows = listOf(one("1"), one("2"), one("2", key = "2 again"), one("3"), one("4"))
        fun some(vararg chapters: ChapterElsewhere) = comic(*chapters).daysIn(rows, "salt tower", "Salt Tower", now = 100 * day)
        val days = some(read("1", at = 7 * day + 5).copy(time = 90_000), read("2", at = 9 * day).copy(time = 60_000), read("3", at = 0), begun("4", 0, at = 50 * day).copy(time = 5 * day), read("8", at = 9 * day))
        assertThat(days).containsExactly(
            Sitting(dayOf(7 * day + 5), "salt tower", "1", "Salt Tower", "Chapter 1", 90_000, 7 * day + 5),
            Sitting(dayOf(9 * day), "salt tower", "2", "Salt Tower", "Chapter 2", 60_000, 9 * day),
            Sitting(dayOf(50 * day), "salt tower", "4", "Salt Tower", "Chapter 4", day, 50 * day),
        ).inOrder()
        assertWithMessage("the clock was ahead there, and each day this would be another day").that(some(read("1", at = 200 * day))).isEmpty()
        // From two sites on one day, and nobody has read it twice.
        assertThat(some(read("1", at = 7 * day + 5).copy(time = 90_000), read("1", at = 7 * day + 9).copy(time = 20_000)).single().time).isEqualTo(90_000)
        assertThat(some(read("1", at = 7 * day + 5), read("1", at = 7 * day + 9).copy(time = 20_000)).single().time).isEqualTo(20_000)

        fun sat(chapter: String, on: Long, time: Long, at: Long = on * day) = Sitting(on, "salt tower", chapter, "Salt Tower", "Chapter $chapter", time, at)
        val known = listOf(sat("1", 7, 50), sat("2", 7, 50))
        assertThat(listOf(sat("1", 7, 50), sat("2", 7, 80), sat("3", 7, 0)).longer(known)).containsExactly(sat("2", 7, 80), sat("3", 7, 0))
        assertWithMessage("a newer file has all of the time in it that the older one had").that(listOf(sat("1", 8, 70)).longer(known)).containsExactly(sat("1", 8, 20))
        assertThat(listOf(sat("1", 8, 70)).longer(known + sat("1", 8, 20))).isEmpty()
        assertWithMessage("and the older one once more says nothing new").that(listOf(sat("1", 7, 50)).longer(listOf(sat("1", 7, 50), sat("1", 8, 20)))).isEmpty()
        assertThat(listOf(sat("1", 8, 20)).longer(known)).containsExactly(sat("1", 8, 0))
        assertWithMessage("it was another day where the phone was then").that(listOf(sat("1", 8, 50, at = 7 * day)).longer(known)).isEmpty()
    }

    @Test
    fun `what comes along is said before anything goes in`() = test {
        val offer = graph.downloads.look(big.search("Salt Tower").items.single())
        fun found(id: Int, along: Along, isWanted: Boolean = true) = Mover(id, comic(), End.Found(offer, "Chapter 4 is next", along), isWanted)
        fun here(id: Int, along: Along) = Mover(id, comic(), End.Here(id.toLong(), along))
        fun words(vararg some: Mover) = Moving(file = Any(), comics = some.toList()).alongWords()
        assertThat(words(found(1, Along(places = 3)))).isNull()
        assertThat(words(found(1, Along(times = 3)))).isEqualTo("Your history comes along.")
        assertThat(words(found(1, Along(lists = listOf("New"))))).isEqualTo("Your list New comes along.")
        assertThat(words(found(1, Along(lists = listOf("New"), times = 1)), found(2, Along(lists = listOf("new", "Rainy days"))))).isEqualTo("Your history comes along, and so do your lists New and Rainy days.")
        assertThat(words(found(1, Along(lists = listOf("A", "B", "C", "D"))))).isEqualTo("Your 4 lists come along.")
        assertWithMessage("that one stays out").that(words(found(1, Along(lists = listOf("New"), times = 1), isWanted = false))).isNull()
        assertThat(words(found(1, Along()), here(2, Along(places = 4)))).isEqualTo("Your place in 1 comic that you have already comes along too.")
        assertThat(words(found(1, Along()), here(2, Along(places = 4)), here(3, Along(lists = listOf("New"))), here(4, Along()))).isEqualTo("2 comics that you have already are brought up to date too. Your list New comes along.")
        assertThat(words(here(2, Along(times = 4)))).isEqualTo("Your history comes along.")

        val some = Moving(file = Any(), comics = listOf(found(1, Along(places = 3, times = 3)), here(2, Along(times = 4)), here(3, Along(places = 1, times = 4))))
        assertThat(some.further).hasSize(2)
        assertWithMessage("whoever has turned the history off meanwhile gets none").that(some.withoutTimes().run { further.map { it.id } to alongWords() }).isEqualTo(listOf(3) to "Your place in 1 comic that you have already comes along too.")

        assertThat(listOf(null, Aim.PAUSED, Aim.LATER).map { it.with("Chapter 4 is next") }).containsExactly("Chapter 4 is next", "Paused. Chapter 4 is next", "Kept for later").inOrder()
        assertThat(listOf(Along(places = 1, lists = listOf("New")), Along(lists = listOf("New", "Rainy days")), Along(lists = listOf("A", "B", "C")), Along(times = 1)).map { it.words() })
            .containsExactly("In the file your place is newer in 1 chapter", "In the file it’s on New and Rainy days", "In the file it’s on 3 more lists", "The file says when you read it").inOrder()
    }

    @Test
    fun `what comes next is said in words`() {
        val rows = (1..5).map { one("$it", pages = 10) }
        fun words(comic: Elsewhere) = comic.nextWords(rows.map { it.with(null) }, comic.placesIn(rows, "", "Big Shelf", 100), "Big Shelf")
        assertThat(words(comic(read("1"), read("2")))).isEqualTo("Chapter 3 is next")
        assertThat(words(comic(read("1"), begun("2", 4)))).isEqualTo("Goes on in chapter 2")
        assertThat(words(comic(*(1..5).map { read("$it") }.toTypedArray()))).isEqualTo("Read to the end")
        assertThat(words(comic(read("5"), read("6")))).isEqualTo("You’ve read to chapter 6, and it ends at 5 here")
        assertThat(words(comic(read(null, name = "The bridge is out")))).isEqualTo("Your place in it wasn’t found")
        assertThat(words(comic())).isEqualTo("Not begun yet")
        assertWithMessage("all of it was marked as not read").that(words(comic(begun("5", 0), begun("6", 0)))).isEqualTo("Not begun yet")
    }

    @Test
    fun `the lines at the top say nothing that isn't known`() {
        fun at(vararg ends: End, asked: List<String> = listOf("Big Shelf", "Small Shelf")) = Moving(file = Any(), comics = ends.mapIndexed { i, end -> Mover(i, comic(read("1", at = if (i < 9) 5 else 0)), end) }, asked = asked)
        fun said(moving: Moving) = moving.words(isOffline = false)
        assertThat(said(at(End.Nowhere(), End.Nowhere()))).isEqualTo("None of them found" to "They aren’t on Big Shelf or Small Shelf, at least not under these titles.")
        assertThat(said(at(End.Nowhere(), End.Here(1)))).isEqualTo("1 of 2 found" to "The other one isn’t on Big Shelf or Small Shelf, at least not under the same title.")
        assertWithMessage("nobody knows yet who was asked").that(said(at(End.Nowhere(), End.Nowhere(), asked = emptyList()))).isEqualTo("None of them found" to null)
        assertWithMessage("it may be there after all").that(said(at(End.Nowhere(setOf("Small Shelf")), End.Here(1)))).isEqualTo("1 of 2 found" to null)
        assertThat(said(at(End.Here(1, isNew = true)))).isEqualTo("1 comic moved in" to "It is in your library.")
        assertThat(said(at(End.Here(1, isNew = true), End.Here(2, isNew = true)))).isEqualTo("2 comics moved in" to "They are in your library.")

        val new = { count: Int -> Array<End>(count) { End.Here(it + 1L, isNew = true) } }
        assertWithMessage("only nine have a time").that(at(*new(12)).whichTen(12)).isEqualTo("first 10")
        assertThat(at(*new(12)).copy(comics = List(12) { Mover(it, comic(read("1")), End.Here(it + 1L, isNew = true)) }).run { whichTen(12) to whichTen(11) }).isEqualTo("10 you read last" to "next 10")
    }

    // The whole way

    @Test
    fun `a library comes in with its places, and what nobody has stays on a list`() = test {
        open(MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(12, today), Item("Chapter 13", 13f, today + 60_000, page = 1)).comic("Orbit Club", "Somewhere else", *readUpTo(3, today - 100)).comic("Winter Line", "Somewhere else", *readUpTo(2, today)).comic("Kite Season", "Big Shelf"))
        val found = looked()
        assertThat(found.said()).containsExactly("Salt Tower", "Big Shelf, Goes on in chapter 13", "Orbit Club", "Small Shelf, Chapter 4 is next", "Winter Line", "nowhere", "Kite Season", "Big Shelf, Not begun yet")
        assertWithMessage("nothing is in the library before somebody wants that").that(graph.library.shelf.first()).isEmpty()

        graph.settings.change { it.copy(stayAhead = 5) }
        moving.putIn()
        assertThat(moving.now.value!!.said()).containsExactly("Salt Tower", "here, 0", "Orbit Club", "here, 0", "Winter Line", "nowhere", "Kite Season", "here, 0")
        assertThat(row("Salt Tower").run { total to read }).isEqualTo(30 to 12)
        assertThat(place("Salt Tower", 12)!!.run { finished to at }).isEqualTo(true to today)
        assertThat(place("Salt Tower", 13)!!.run { page to finished }).isEqualTo(1 to false)
        assertThat(place("Salt Tower", 14)).isNull()
        assertThat(row("Salt Tower").series.openedAt).isEqualTo(today + 60_000)
        assertWithMessage("the last one that was read stands on top").that(graph.library.shelf.first().sortedByDescending { it.series.addedAt }.map { it.series.title }).containsExactly("Salt Tower", "Orbit Club", "Kite Season").inOrder()

        assertWithMessage("no chapter comes before somebody asks for one").that(graph.downloads.status.value).isEmpty()
        val (tower, orbit, kite) = listOf("Salt Tower", "Orbit Club", "Kite Season").map { row(it).series.id }
        assertThat(moving.now.value!!.new).containsExactly(tower, orbit, kite).inOrder()
        graph.downloads.getNext(listOf(tower))
        val wanted = withTimeout(60_000) { graph.downloads.status.first { it.size == 5 } }.keys
        assertThat(graph.library.chaptersNow(tower).filter { it.download in wanted }.map { it.number }).containsExactly("13", "14", "15", "16", "17").inOrder()
        assertThat(graph.library.waitingNow.first()).containsExactly(orbit, kite)
        assertThat(graph.library.origin(tower).first()!!.run { Triple(keep, ahead, newToo) }).isEqualTo(Triple(Keep.NEXT, 5, true))
        graph.downloads.getNext(listOf(orbit, kite))
        assertThat(graph.library.waitingNow.first()).isEmpty()
    }

    @Test
    fun `what is set aside there, the lists and the history come in with it`() = test {
        graph.settings.change { it.copy(stayAhead = 4) }
        val mine = graph.library.newList("rainy days")!!
        fun file() = MihonFile().lists("Favorites", "Nobody is on it", "Rainy days", "Winter")
            .comic("Salt Tower", "Big Shelf", *readUpTo(12, today, time = 90_000), on = listOf("Rainy days", "Winter"), tracked = listOf(MihonFile.Tracked(2, 3)))
            .comic("Kite Season", "Big Shelf", on = listOf("Favorites"), tracked = listOf(MihonFile.Tracked(1, 6)))
            .comic("Moss Kingdom", "Big Shelf", *readUpTo(2, today - 10), tracked = listOf(MihonFile.Tracked(1, 4)))
            .comic("Lantern Street", "Big Shelf", *readUpTo(3, today - 20), tracked = listOf(MihonFile.Tracked(1, 3), MihonFile.Tracked(2, 1)))
        open(file())
        val found = looked()
        assertThat(found.comics.associate { it.comic.title to it.along.run { Triple(aim, lists, times) } }).containsExactly(
            "Salt Tower", Triple(Aim.PAUSED, listOf("Rainy days", "Winter"), 12), "Kite Season", Triple(Aim.LATER, listOf("Favorites"), 0), "Moss Kingdom", Triple(Aim.DROPPED, emptyList<String>(), 2), "Lantern Street", Triple(null, emptyList<String>(), 3),
        )
        assertWithMessage("nothing is written down before somebody wants that").that(graph.library.lists.first().map { it.name }).containsExactly("rainy days")
        assertThat(graph.library.history(30).first()).isEmpty()

        moving.putIn()
        val ids = listOf("Salt Tower", "Kite Season", "Moss Kingdom", "Lantern Street").associateWith { row(it).series.id }
        assertThat(ids.keys.map { row(it).aim }).containsExactly(Aim.PAUSED, Aim.LATER, Aim.DROPPED, Aim.READING).inOrder()
        val lists = graph.library.lists.first()
        assertWithMessage("in the order that they have there, behind those that are here").that(lists.map { it.name }).containsExactly("rainy days", "Favorites", "Winter").inOrder()
        assertThat(lists.first().id).isEqualTo(mine)
        assertThat(lists.map { it.keys }).containsExactly(setOf(row("Salt Tower").series.key), setOf(row("Kite Season").series.key), setOf(row("Salt Tower").series.key)).inOrder()
        assertThat(graph.library.timeIn(ids.getValue("Salt Tower")).first()).isEqualTo(12 * 90_000)
        val days = graph.library.history(30).first()
        assertThat(days.first().day).isEqualTo(dayOf(today))
        assertThat(days.flatMap { day -> day.comics.flatMap { comic -> comic.chapters.map { comic.title to it.chapter } } }.groupBy({ it.first }, { it.second }).mapValues { it.value.size }).containsExactly("Salt Tower", 12, "Moss Kingdom", 2, "Lantern Street", 3)

        assertWithMessage("no chapter comes before somebody asks for one").that(graph.downloads.status.value).isEmpty()
        assertWithMessage("nobody waits for the chapters of the others").that(graph.library.waitingNow.first()).containsExactly(ids.getValue("Lantern Street"))
        assertThat(moving.now.value!!.run { new.size to going.map { it.comic.title } }).isEqualTo(4 to listOf("Lantern Street"))
        // As if somebody had paused it here: whoever goes on with it gets the next ones.
        graph.downloads.aim(ids.getValue("Salt Tower"), Aim.READING)
        val coming = withTimeout(60_000) { graph.downloads.status.first { it.size == 4 } }.keys
        assertThat(graph.library.chaptersNow(ids.getValue("Salt Tower")).filter { it.download in coming }.map { it.number }).containsExactly("13", "14", "15", "16").inOrder()

        // The same file once more has nothing new to say, and doesn't take back what somebody has chosen since.
        open(file())
        assertThat(looked().further).isEmpty()
        assertThat(row("Salt Tower").aim).isEqualTo(Aim.READING)
        assertThat(graph.library.timeIn(ids.getValue("Salt Tower")).first()).isEqualTo(12 * 90_000)
    }

    @Test
    fun `one that is in the library stays as somebody has it there, and only gets onto the lists and into the history`() = test {
        val id = graph.downloads.take(graph.downloads.look(big.search("Salt Tower").items.single()), Keep.PICKED, newToo = false)
        graph.library.setRead(row("Salt Tower").series, graph.library.chaptersNow(id).take(3), true)
        open(MihonFile().lists("Favorites").comic("Salt Tower", "Big Shelf", *readUpTo(3, today, time = 60_000), on = listOf("Favorites"), tracked = listOf(MihonFile.Tracked(2, 4))))
        val found = looked()
        assertThat(found.further.single().along.run { listOf(places, lists, times, aim) }).containsExactly(0, listOf("Favorites"), 3, null).inOrder()
        assertThat(found.isPlaces).isFalse()
        moving.putIn()
        assertThat(moving.now.value!!.run { further.size to new.size }).isEqualTo(0 to 0)
        assertThat(row("Salt Tower").aim).isEqualTo(Aim.READING)
        assertThat(graph.library.lists.first().single().keys).containsExactly(row("Salt Tower").series.key)
        assertThat(graph.library.timeIn(id).first()).isEqualTo(180_000)
    }

    @Test
    fun `what somebody has chosen on this phone or read since then counts more than what the file says`() = test {
        val titles = listOf("Salt Tower", "Kite Season", "Moss Kingdom")
        val (tower, kite, moss) = titles.map { graph.downloads.take(graph.downloads.look(big.search(it).items.single()), Keep.PICKED, newToo = false) }
        graph.downloads.aim(tower, Aim.DROPPED)
        graph.library.setRead(row("Kite Season").series, graph.library.chaptersNow(kite).take(3), true)
        for (id in listOf(tower, kite, moss)) graph.library.remove(id)
        open(titles.fold(MihonFile()) { file, title -> file.comic(title, "Big Shelf", *readUpTo(2, today), tracked = listOf(MihonFile.Tracked(2, 3))) })
        assertWithMessage("it is said before that").that(looked().found.associate { it.comic.title to it.along.aim }).containsExactly("Salt Tower", Aim.DROPPED, "Kite Season", null, "Moss Kingdom", Aim.PAUSED)
        moving.putIn()
        assertThat(titles.map { row(it).aim }).containsExactly(Aim.DROPPED, Aim.READING, Aim.PAUSED).inOrder()
        assertWithMessage("nobody waits for what is set aside").that(graph.library.waitingNow.first()).containsExactly(kite)
        assertThat(moving.now.value!!.going.map { it.comic.title }).containsExactly("Kite Season")
        assertThat(graph.downloads.status.value).isEmpty()
    }

    @Test
    fun `a comic that the file has under two names is only set aside if both say so`() = test {
        big.otherTitles["Moss Kingdom"] = listOf("The Kingdom of Moss")
        open(MihonFile().comic("The Kingdom of Moss", "Somewhere else", tracked = listOf(MihonFile.Tracked(2, 5))).comic("Moss Kingdom", "Big Shelf", *readUpTo(4, today)))
        assertWithMessage("the page says the same").that(looked().run { found.map { aimOf(it) } }).containsExactly(null, null)
        moving.want(moving.now.value!!.found.single { it.comic.title == "Moss Kingdom" }.id, false)
        assertThat(moving.now.value!!.run { wanted.map { aimOf(it) } }).containsExactly(Aim.LATER)
        moving.want(moving.now.value!!.found.single { it.comic.title == "Moss Kingdom" }.id, true)
        moving.putIn()
        assertThat(row("Moss Kingdom").run { aim to read }).isEqualTo(Aim.READING to 4)
        assertThat(graph.library.waitingNow.first()).hasSize(1)
    }

    @Test
    fun `a newer file only adds what was read since the older one`() = test {
        val before = today - 5 * 86_400_000L
        open(MihonFile().comic("Salt Tower", "Big Shelf", Item("Chapter 1", 1f, before, time = 600_000)))
        looked()
        moving.putIn()
        val id = row("Salt Tower").series.id
        open(MihonFile().comic("Salt Tower", "Big Shelf", Item("Chapter 1", 1f, today, time = 900_000), Item("Chapter 2", 2f, today, time = 60_000)))
        assertThat(looked().further.single().along.times).isEqualTo(2)
        moving.putIn()
        assertThat(graph.library.timeIn(id).first()).isEqualTo(960_000)
        assertThat(graph.library.history(30).first().map { it.day }).containsExactly(dayOf(today), dayOf(before)).inOrder()
    }

    @Test
    fun `a list whose only comic is left out meanwhile isn't there either`() = test {
        open(MihonFile().lists("Winter", "Favorites").comic("Salt Tower", "Big Shelf", *readUpTo(3, today), on = listOf("Winter")).comic("Kite Season", "Big Shelf", *readUpTo(2, today - 10), on = listOf("Favorites")))
        val last = looked().comics.single { it.comic.title == "Salt Tower" }.id
        val watching = launch(Dispatchers.Unconfined) {
            moving.now.first { it?.putting?.first == 1 }
            moving.want(last, false)
        }
        moving.putIn()
        watching.join()
        assertThat(graph.library.lists.first().map { it.name }).containsExactly("Favorites")
        moving.want(last, true)
        moving.putIn()
        assertThat(graph.library.lists.first().map { it.name }).containsExactly("Favorites", "Winter")
    }

    @Test
    fun `whoever keeps no history gets none from the file either`() = test {
        graph.settings.change { it.copy(history = false) }
        open(MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(3, today, time = 60_000)))
        assertThat(looked().withoutTimes().alongWords()).isNull()
        moving.putIn()
        assertThat(row("Salt Tower").read).isEqualTo(3)
        assertThat(graph.library.history(30).first()).isEmpty()
        moving.putIn()
        assertWithMessage("there is nothing else to take over").that(graph.library.history(30).first()).isEmpty()
        // Whoever wants one after all still has the file.
        graph.settings.change { it.copy(history = true) }
        open(MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(3, today, time = 60_000)))
        assertThat(looked().alongWords()).isEqualTo("Your history comes along.")
        moving.putIn()
        assertThat(graph.library.timeIn(row("Salt Tower").series.id).first()).isEqualTo(180_000)
    }

    @Test
    fun `one that is taken out of the library after it was found there gets nothing any more`() = test {
        val id = graph.downloads.take(graph.downloads.look(big.search("Salt Tower").items.single()), Keep.PICKED, newToo = false)
        open(MihonFile().lists("Winter").comic("Salt Tower", "Big Shelf", *readUpTo(3, today), on = listOf("Winter")).comic("Kite Season", "Big Shelf", *readUpTo(2, today - 10)))
        assertThat(looked().further).hasSize(1)
        graph.library.remove(id)
        moving.putIn()
        assertThat(graph.library.shelf.first().map { it.series.title }).containsExactly("Kite Season")
        assertThat(graph.library.lists.first()).isEmpty()
        assertThat(graph.library.history(30).first().flatMap { it.comics }.map { it.title }.distinct()).containsExactly("Kite Season")
    }

    @Test
    fun `nobody is asked again about the others because of one that comes in set aside`() = test {
        open(MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(3, today)))
        looked()
        moving.putIn()
        val tower = row("Salt Tower").series.id
        withTimeout(60_000) { graph.library.waiting.first { it?.why == Waiting.MOVED_TOLD } }
        graph.library.tell(null)
        open(MihonFile().comic("Kite Season", "Big Shelf", *readUpTo(2, today), tracked = listOf(MihonFile.Tracked(2, 3))))
        looked()
        moving.putIn()
        // At first it still has what it knew when somebody looked the last time.
        assertThat(withTimeout(60_000) { graph.library.waiting.first { it?.ids == setOf(tower) && it.why == null } }).isNotNull()
    }

    @Test
    fun `one that somebody only picks chapters of stays as it is, also if it is kept for later`() = test {
        val offer = graph.downloads.look(big.search("Salt Tower").items.single())
        val id = graph.downloads.begin(offer, emptySet(), null, aim = Aim.LATER).series
        // From a backup file it waits until somebody asks for its chapters.
        val kept = graph.backup.make().bytes
        graph.library.remove(id)
        graph.backup.bringBack(kept.inputStream())
        assertThat(graph.library.waitingNow.first()).containsExactly(id)
        open(MihonFile().lists("Winter").comic("Salt Tower", "Big Shelf", on = listOf("Winter")))
        assertThat(looked().further).hasSize(1)
        moving.putIn()
        assertThat(graph.library.lists.first().single().keys).hasSize(1)
        assertThat(row("Salt Tower").aim).isEqualTo(Aim.LATER)
        assertThat(graph.library.chaptersNow(id).map { it.aside }.distinct()).containsExactly(0)
        assertThat(graph.library.waitingNow.first()).containsExactly(id)
    }

    @Test
    fun `what was set aside isn't lost when the phone had no room to write it down`() = test {
        fun file() = MihonFile().lists("Favorites").comic("Salt Tower", "Big Shelf", *readUpTo(3, today), on = listOf("Favorites"), tracked = listOf(MihonFile.Tracked(2, 3)))
        open(file())
        looked()
        for (table in listOf("Purpose", "Listed")) {
            phone.isFull(true, table)
            moving.putIn()
            assertWithMessage(table).that(moving.now.value!!.run { isFull to found.size }).isEqualTo(true to 1)
            phone.isFull(false, table)
        }
        assertWithMessage("it is never there without that").that(row("Salt Tower").run { aim to read }).isEqualTo(Aim.PAUSED to 0)
        assertWithMessage("nor is a list with nothing on it").that(graph.library.lists.first()).isEmpty()
        // If Android has ended Yomu since then, somebody picks the file once more.
        val again = suspend {
            open(file())
            looked()
        }
        assertThat(again().further.single().along.run { places to lists }).isEqualTo(3 to listOf("Favorites"))
        moving.putIn()
        assertThat(row("Salt Tower").run { aim to read }).isEqualTo(Aim.PAUSED to 3)
        assertThat(graph.library.lists.first().single().keys).hasSize(1)
        assertWithMessage("nobody is asked about its chapters").that(graph.library.waitingNow.first()).isEmpty()
        assertThat(again().further).isEmpty()
    }

    @Test
    fun `one whose places had no room is still one that nobody waits for when there is some`() = test {
        open(MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(3, today), tracked = listOf(MihonFile.Tracked(2, 3))))
        looked()
        phone.isFull(true, "Progress")
        moving.putIn()
        phone.isFull(false)
        moving.putIn()
        assertThat(moving.now.value!!.run { new.size to going.size }).isEqualTo(1 to 0)
        assertThat(row("Salt Tower").run { aim to read }).isEqualTo(Aim.PAUSED to 3)
        assertThat(graph.library.waitingNow.first()).isEmpty()
    }

    @Test
    fun `of two sites that have it, the one where it was read counts, and otherwise the one with more chapters`() = test {
        open(MihonFile().comic("Salt Tower", "Small Shelf (EN)", *readUpTo(3, today)))
        assertThat(looked().said()).containsExactly("Salt Tower", "Small Shelf, Chapter 4 is next")
        assertWithMessage("nobody else has to be asked for its chapters then").that(big.described).isEmpty()
        open(MihonFile().comic("Salt Tower", "Somewhere else", *readUpTo(3, today)))
        assertThat(looked().said()).containsExactly("Salt Tower", "Big Shelf, Chapter 4 is next")
    }

    @Test
    fun `a comic with another title or a similar one`() = test {
        big.otherTitles["Moss Kingdom"] = listOf("The Kingdom of Moss")
        big.put("Salt Tower 2", "1. One" to samplePages("The last letter"))
        open(MihonFile().comic("the kingdom of moss (Official)", "Somewhere else", *readUpTo(2, today)).comic("Salt Tower 3", "Somewhere else").comic("Lantern", "Somewhere else"))
        assertThat(looked().said()).containsExactly("the kingdom of moss (Official)", "Big Shelf, Chapter 3 is next", "Salt Tower 3", "nowhere", "Lantern", "nowhere")
    }

    @Test
    fun `one that is in the library already only gets the places that are newer, and nothing else changes for it`() = test {
        val id = graph.downloads.take(graph.downloads.look(big.search("Salt Tower").items.single()), Keep.PICKED, newToo = false)
        val rows = graph.library.chaptersNow(id)
        graph.library.keepPlace(row("Salt Tower").series, rows[4], 2, 0.0, 0.4, finished = false)
        val mine = place("Salt Tower", 5)
        val before = graph.library.origin(id).first()

        open(MihonFile().comic("Salt Tower", "Small Shelf", *readUpTo(6, today)))
        val found = looked()
        // The fifth was opened here a moment ago.
        assertThat(found.said()).containsExactly("Salt Tower", "here, 5")
        assertThat(found.further).hasSize(1)
        moving.putIn()
        assertThat(moving.now.value!!.said()).containsExactly("Salt Tower", "here, 0")
        assertThat(moving.now.value!!.new).isEmpty()
        assertThat(place("Salt Tower", 5)).isEqualTo(mine)
        assertThat(place("Salt Tower", 6)!!.finished).isTrue()
        assertThat(graph.library.origin(id).first()).isEqualTo(before)
        assertThat(graph.library.waitingNow.first()).isEmpty()

        // The same file once more has nothing new to say.
        open(MihonFile().comic("Salt Tower", "Small Shelf", *readUpTo(6, today)))
        assertThat(looked().run { said().values.single() to further.size }).isEqualTo("here, 0" to 0)
    }

    @Test
    fun `one that was taken out of the library comes back, and one that nobody wants stays out`() = test {
        val id = graph.downloads.take(graph.downloads.look(big.search("Salt Tower").items.single()), Keep.PICKED, newToo = false)
        graph.library.remove(id)
        open(MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(6, today)).comic("Kite Season", "Big Shelf"))
        val found = looked()
        assertThat(found.said()).containsExactly("Salt Tower", "Big Shelf, Chapter 7 is next", "Kite Season", "Big Shelf, Not begun yet")
        moving.want(found.comics.single { it.comic.title == "Kite Season" }.id, false)
        moving.putIn()
        assertThat(row("Salt Tower").run { series.id to read }).isEqualTo(id to 6)
        assertThat(graph.library.shelf.first()).hasSize(1)
        assertThat(moving.now.value!!.found.single().comic.title).isEqualTo("Kite Season")
    }

    @Test
    fun `a source that doesn't answer is left alone after a few tries, and asked again when somebody wants that`() = test {
        small.trouble = IOException("nobody there")
        open(MihonFile().comic("Orbit Club", "Small Shelf", *readUpTo(3, today)).comic("Salt Tower", "Big Shelf", *readUpTo(3, today - 10)).comic("Winter Line", "Big Shelf").comic("Glass Harbor", "Big Shelf").comic("Paper Tigers", "Big Shelf"))
        val found = looked()
        assertThat(found.said()).containsExactly(
            "Orbit Club", "nowhere, Small Shelf is silent", "Salt Tower", "Big Shelf, Chapter 4 is next", "Winter Line", "nowhere, Small Shelf is silent", "Glass Harbor", "nowhere, Small Shelf is silent", "Paper Tigers", "nowhere, Small Shelf is silent",
        )
        assertThat(found.silent).containsExactly("Small Shelf")
        small.trouble = null
        moving.again()
        assertThat(looked().said()).containsExactly("Orbit Club", "Small Shelf, Chapter 4 is next", "Salt Tower", "Big Shelf, Chapter 4 is next", "Winter Line", "nowhere", "Glass Harbor", "nowhere", "Paper Tigers", "nowhere")
    }

    @Test
    fun `if the site that the file names is silent, another one is only what there is for now`() = test {
        big.trouble = IOException("nobody there")
        open(MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(3, today)).comic("Orbit Club", "Small Shelf", *readUpTo(3, today - 10)))
        val found = looked()
        assertThat(found.said()).containsExactly("Salt Tower", "Small Shelf, Chapter 4 is next", "Orbit Club", "Small Shelf, Chapter 4 is next")
        assertThat(found.comics.associate { it.comic.title to it.end.silent }).containsExactly("Salt Tower", setOf("Big Shelf"), "Orbit Club", emptySet<String>())
        moving.want(found.comics.single { it.comic.title == "Salt Tower" }.id, false)
        big.trouble = null
        moving.again()
        val again = looked()
        assertThat(again.said()).containsExactly("Salt Tower", "Big Shelf, Chapter 4 is next", "Orbit Club", "Small Shelf, Chapter 4 is next")
        assertThat(again.silent).isEmpty()
        assertWithMessage("whoever has left it out still does").that(again.wanted.map { it.comic.title }).containsExactly("Orbit Club")
    }

    @Test
    fun `one that wants a new sign-in, and one without a search`() = test {
        small.trouble = SourceException(Problem.SIGN_IN, "Sign in again")
        big.trouble = NoSearch()
        phone.startInLibrary()
        phone.press("Settings")
        compose.onNodeWithText("Move in from Mihon or Tachiyomi").performScrollTo()
        phone.tap("Move in from Mihon or Tachiyomi")
        open(MihonFile().comic("Orbit Club", "Small Shelf", *readUpTo(3, today)).comic("Salt Tower", "Big Shelf", *readUpTo(3, today - 10)))
        val found = looked()
        assertThat(found.said()).containsExactly("Orbit Club", "nowhere, Small Shelf is silent", "Salt Tower", "nowhere, Small Shelf is silent")
        assertThat(found.signIns.values.toList() to found.unsearchable).isEqualTo(listOf("Small Shelf") to setOf("Big Shelf"))
        phone.waitFor("Small Shelf wants you to sign in again.")
        phone.waitFor("2 comics may be on Small Shelf after all.")
        phone.waitFor("Big Shelf has no search, so nobody could look there.")
        assertWithMessage("both have answered").that(phone.sees("didn’t answer")).isFalse()
        phone.shoot("moving-sign-in")
        small.trouble = null
        phone.tap("Try again")
        assertThat(looked().said()).containsExactly("Orbit Club", "Small Shelf, Chapter 4 is next", "Salt Tower", "Small Shelf, Chapter 4 is next")
        assertThat(moving.now.value!!.signIns).isEmpty()
    }

    @Test
    fun `without internet it waits, and goes on by itself`() = test {
        phone.hardware.net.value = Net(online = false)
        open(MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(3, today)))
        until { it.isLooking }
        delay(300)
        assertThat(moving.now.value!!.said()).containsExactly("Salt Tower", "coming")
        assertThat(big.described).isEmpty()
        phone.hardware.net.value = Net(online = true)
        assertThat(looked().said()).containsExactly("Salt Tower", "Big Shelf, Chapter 4 is next")
    }

    @Test
    fun `another file that is picked meanwhile begins anew, and nothing of the first one gets into it`() = test {
        big.answer = CompletableDeferred()
        open(MihonFile().comic("Salt Tower", "Big Shelf").comic("Kite Season", "Big Shelf"))
        until { it.isLooking }
        open(MihonFile().comic("Orbit Club", "Small Shelf"))
        big.answer!!.complete(Unit)
        assertThat(looked().said()).containsExactly("Orbit Club", "Small Shelf, Not begun yet")
        delay(200)
        assertThat(moving.now.value!!.comics).hasSize(1)
    }

    @Test
    fun `a file that is no backup of theirs, a damaged one, and one that is gone`() = test {
        moving.open(file(sample("Salt Tower 001")))
        assertThat(looked().why).isEqualTo(NoFile.OTHER)
        moving.open(file("""{"yomu":1}""".encodeToByteArray()))
        assertThat(looked().why).isEqualTo(NoFile.OTHER)
        moving.open(Uri.fromFile(temporary.root.resolve("gone.tachibk")))
        assertThat(looked().why).isEqualTo(NoFile.UNREADABLE)
        moving.open(file(MihonFile().make()))
        assertThat(looked().why).isEqualTo(NoFile.OTHER)
        // A storage app in its own words.
        val theirs = Uri.parse("content://io.example.files/1")
        shadowOf(context.contentResolver).registerInputStreamSupplier(theirs) { throw IllegalStateException("no such document") }
        moving.open(theirs)
        assertThat(looked().why).isEqualTo(NoFile.UNREADABLE)

        val whole = MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(3, today)).comic("Kite Season", "Big Shelf", *readUpTo(2, today)).make()
        moving.open(file(whole.copyOf(whole.size - 40)))
        val half = looked()
        assertThat(half.isWhole).isFalse()
        assertThat(half.said()).containsEntry("Salt Tower", "Big Shelf, Chapter 4 is next")
    }

    @Test
    fun `a phone that is full keeps what is in, and goes on when there is room again`() = test {
        open(MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(3, today)).comic("Kite Season", "Big Shelf", *readUpTo(2, today - 10)))
        looked()
        phone.isFull(true)
        moving.putIn()
        assertThat(moving.now.value!!.run { isFull to putting }).isEqualTo(true to null)
        phone.isFull(false)
        moving.putIn()
        assertThat(moving.now.value!!.isFull).isFalse()
        assertThat(moving.now.value!!.run { found.size to new.size }).isEqualTo(0 to 2)
        assertThat(graph.library.waitingNow.first()).hasSize(2)
        assertThat(row("Salt Tower").read to row("Kite Season").read).isEqualTo(3 to 2)
    }

    @Test
    fun `a comic whose places had no room any more is still new when there is some`() = test {
        open(MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(3, today)))
        looked()
        phone.isFull(true, "Progress")
        moving.putIn()
        assertThat(moving.now.value!!.run { isFull to found.size }).isEqualTo(true to 1)
        assertThat(row("Salt Tower").read).isEqualTo(0)
        phone.isFull(false)
        moving.putIn()
        assertThat(moving.now.value!!.new).containsExactly(row("Salt Tower").series.id)
        assertThat(row("Salt Tower").read).isEqualTo(3)
    }

    @Test
    fun `one that somebody leaves out while the others go in stays out`() = test {
        open(MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(3, today)).comic("Kite Season", "Big Shelf", *readUpTo(2, today - 10)))
        // The last one that was read goes last.
        val last = looked().comics.single { it.comic.title == "Salt Tower" }.id
        val watching = launch(Dispatchers.Unconfined) {
            moving.now.first { it?.putting?.first == 1 }
            moving.want(last, false)
        }
        moving.putIn()
        watching.join()
        assertThat(graph.library.shelf.first().map { it.series.title }).containsExactly("Kite Season")
        assertThat(moving.now.value!!.run { found.single().id to putting }).isEqualTo(last to null)
    }

    // By hand

    /** Android's own picker opens, and somebody picks this [file] there. */
    private fun pick(button: String, file: ByteArray) {
        phone.tap(button)
        phone.ask { shadowOf(it).run { receiveResult(nextStartedActivityForResult.intent, Activity.RESULT_OK, Intent().setData(file(file))) } }
        phone.settle()
    }

    @Test
    fun `from the empty library to the next chapter, by hand`() = test {
        phone.startInLibrary()
        phone.tap("Add your own comics")
        phone.tap("Move in from Mihon or Tachiyomi")
        phone.waitFor("Pick the file")
        phone.waitFor("The file itself stays on this phone")
        phone.shootAll("moving-pick")
        pick("Pick the file", "no".encodeToByteArray())
        phone.waitFor("That isn’t a backup file of Mihon or Tachiyomi")
        phone.shoot("moving-wrong")

        small.answer = CompletableDeferred()
        pick("Pick another file", MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(12, today)).comic("Orbit Club", "Small Shelf", *readUpTo(3, today - 100)).comic("Lantern Street", "Big Shelf", *readUpTo(12, today - 200)).comic("Kite Season", "Big Shelf").comic("Winter Line", "Somewhere else", *readUpTo(2, today)).comic("I’m the Max-Level Lamplighter", "Somewhere else").make())
        phone.waitFor("Looking for your comics")
        phone.waitFor("Put 3 in your library")
        phone.shoot("moving-looking")
        small.answer!!.complete(Unit)
        phone.waitFor("4 of 6 found")
        phone.settle(12)
        phone.shootAll("moving-found")
        phone.tap("Kite Season")
        phone.waitFor("Put 3 in your library")
        compose.onNode(hasText("Kite Season") and isToggleable()).performScrollTo().assertIsOff()
        phone.scrollTo("Winter Line")
        phone.shoot("moving-missing")
        phone.tap("Winter Line")
        phone.waitFor("No match for “Winter Line”")
        phone.back()

        phone.scrollTo("Put 3 in your library")
        phone.tap("Put 3 in your library")
        phone.waitFor("3 comics moved in")
        phone.waitFor("Get the next chapters")
        phone.settle(12)
        phone.shoot("moving-in")
        phone.tap("Get the next chapters")
        phone.waitFor("Open the library")
        phone.tap("Open the library")
        withTimeout(60_000) { graph.library.shelf.first { all -> all.single { it.series.title == "Salt Tower" }.ready > 0 } }
        phone.settle(12)
        phone.shoot("moving-library")
        phone.press("Settings")
        compose.onNodeWithText("Move in from Mihon or Tachiyomi").performScrollTo()
        phone.shoot("moving-settings")
        phone.tap("Move in from Mihon or Tachiyomi")
        phone.waitFor("3 comics moved in")
    }

    @Test
    fun `with lists and what is set aside, by hand`() = test {
        graph.downloads.take(graph.downloads.look(big.search("Lantern Street").items.single()), Keep.PICKED, newToo = false)
        phone.startInLibrary()
        phone.press("Settings")
        compose.onNodeWithText("Move in from Mihon or Tachiyomi").performScrollTo()
        phone.tap("Move in from Mihon or Tachiyomi")
        val file = MihonFile().lists("Favorites", "Rainy days")
            .comic("Salt Tower", "Big Shelf", *readUpTo(12, today, time = 240_000), on = listOf("Favorites", "Rainy days"))
            .comic("Moss Kingdom", "Big Shelf", *readUpTo(4, today - 86_400_000, time = 180_000), tracked = listOf(MihonFile.Tracked(2, 3)))
            .comic("Kite Season", "Big Shelf", on = listOf("Rainy days"), tracked = listOf(MihonFile.Tracked(2, 5)))
            .comic("Lantern Street", "Big Shelf", on = listOf("Favorites"))
        pick("Pick the file", file.make())
        phone.waitFor("All 4 found")
        phone.waitFor("1 comic that you have already is brought up to date too. Your history comes along, and so do your lists Favorites and Rainy days.")
        phone.waitFor("Paused. Chapter 5 is next")
        phone.settle(12)
        phone.shootAll("moving-along")
        phone.scrollTo("In the file it’s on Favorites")
        phone.scrollTo("Put 3 in your library")
        phone.tap("Put 3 in your library")
        phone.waitFor("3 comics moved in")
        phone.waitFor("of each that you go on with")
        phone.settle(12)
        phone.shoot("moving-along-in")
        phone.tap("Get the next chapters")
        phone.waitFor("Open the library")
        assertThat(graph.library.waitingNow.first()).isEmpty()
        phone.tap("Open the library")
        phone.waitFor("Rainy days")
        phone.settle(12)
        phone.shoot("moving-along-library")
        phone.press("History")
        phone.waitFor("Moss Kingdom")
        phone.settle(12)
        phone.shoot("moving-along-history")
    }

    @Test
    fun `whoever leaves the screen hears when all of them were looked for`() = test {
        big.answer = CompletableDeferred()
        phone.startInLibrary()
        phone.press("Settings")
        compose.onNodeWithText("Move in from Mihon or Tachiyomi").performScrollTo()
        phone.tap("Move in from Mihon or Tachiyomi")
        pick("Pick the file", MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(12, today)).comic("Winter Line", "Big Shelf").make())
        phone.waitFor("1 of 2 still to go")
        phone.back()
        phone.waitFor("1 of 2")
        phone.isHeard()
        big.answer!!.complete(Unit)
        phone.waitFor("Yomu has looked for your comics")
        phone.tap("Show")
        phone.waitFor("1 of 2 found")
    }

    @Test
    fun `that they were looked for is said after a line with an Undo, and not in its place`() = test {
        graph.downloads.take(graph.downloads.look(big.search("Kite Season").items.single()), Keep.PICKED, newToo = false)
        big.answer = CompletableDeferred()
        phone.isHeard()
        phone.startInLibrary()
        open(MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(12, today)))
        until { it.isLooking }
        phone.tap("Kite Season", first = true)
        phone.press("More")
        phone.tap("Mark as read up to a chapter")
        phone.type("5", into = "Chapter")
        phone.tap("Mark 5 chapters as read")
        phone.waitFor("5 chapters marked as read")
        big.answer!!.complete(Unit)
        looked()
        phone.settle(12)
        assertThat(phone.sees("Undo")).isTrue()
        assertThat(phone.sees("Yomu has looked for your comics")).isFalse()
        phone.tap("Undo")
        phone.waitFor("Yomu has looked for your comics")
    }

    @Test
    fun `one that is taken out of the library again is not counted, and nobody is offered its chapters`() = test {
        open(MihonFile().comic("Salt Tower", "Big Shelf", *readUpTo(3, today)).comic("Kite Season", "Big Shelf", *readUpTo(2, today - 10)))
        looked()
        moving.putIn()
        phone.startInLibrary()
        phone.press("Settings")
        compose.onNodeWithText("Move in from Mihon or Tachiyomi").performScrollTo()
        phone.tap("Move in from Mihon or Tachiyomi")
        phone.waitFor("2 comics moved in")
        phone.waitFor("Get the next chapters")
        graph.library.remove(row("Kite Season").series.id)
        phone.waitFor("1 comic moved in")
        phone.waitFor("It is in your library.")
        phone.waitFor("Get the next chapters")
        assertThat(phone.sees("Kite Season")).isFalse()
        graph.library.remove(row("Salt Tower").series.id)
        phone.waitFor("Pick the file")
    }

    @Test
    fun `a large library begins with the ten that were read last`() = test {
        val some = List(14) { "Harbor Tales ${it + 1}" }
        for (title in some) big.put(title, "1. One" to samplePages("The last letter").map { it.named(title) }, "2. Two" to samplePages("The last letter").map { it.named("$title 2") })
        open(some.foldIndexed(MihonFile()) { i, file, title -> file.comic(title, "Big Shelf", *readUpTo(1, today - i * 1000)) })
        looked()
        moving.putIn()
        phone.startInLibrary()
        phone.press("Settings")
        compose.onNodeWithText("Move in from Mihon or Tachiyomi").performScrollTo()
        phone.tap("Move in from Mihon or Tachiyomi")
        phone.waitFor("Get them for all 14")
        phone.shoot("moving-many")
        // The other button is where this one was, and the second tap must not reach it.
        phone.tapTwice("Get chapters of the 10 you read last")
        phone.waitFor("Get chapters of the other 4")
        val others = some.drop(10).map { row(it).series.id }
        assertThat(graph.library.waitingNow.first()).containsExactlyElementsIn(others)
        // While these have their turn, nobody can ask for more.
        moving.getNext(others.take(1))
        moving.getNext(others)
        until { !it.isGetting }
        assertThat(graph.library.waitingNow.first()).containsExactlyElementsIn(others.drop(1))
    }
}
