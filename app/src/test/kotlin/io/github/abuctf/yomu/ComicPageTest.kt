package io.github.abuctf.yomu

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.graphics.applyCanvas
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Covers
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.data.next
import io.github.abuctf.yomu.downloads.nearestOf
import io.github.abuctf.yomu.downloads.placeOf
import io.github.abuctf.yomu.downloads.plainDigits
import io.github.abuctf.yomu.library.Seed
import io.github.abuctf.yomu.library.elsewhereWords
import io.github.abuctf.yomu.library.factWords
import io.github.abuctf.yomu.library.lineWords
import io.github.abuctf.yomu.library.lookedWords
import io.github.abuctf.yomu.library.numbered
import io.github.abuctf.yomu.library.readElsewhere
import io.github.abuctf.yomu.library.spokenWords
import io.github.abuctf.yomu.look.FIRST
import io.github.abuctf.yomu.look.Lights
import io.github.abuctf.yomu.look.Look
import io.github.abuctf.yomu.look.LookAt
import io.github.abuctf.yomu.look.Melting
import io.github.abuctf.yomu.look.YomuTheme
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.together
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import yomu.engine.Label
import yomu.engine.Net
import yomu.engine.Status

/** The page of a comic, by hand and as pictures in app/build/shots, for each kind of picture that a comic can have. */
@RunWith(AndroidJUnit4::class)
class ComicPageTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val shelf = TestSource()
    private lateinit var phone: Phone

    private val names = listOf("The last letter", "The bridge is out", "The wrong address", "Rain on the roof")
    private fun days(count: Int, isNamed: Boolean = true): Array<Pair<String, List<ByteArray>>> {
        val pages = listOf("The last letter", "First wind").map(::samplePages)
        return Array(count) { (if (isNamed) "${it + 1}. ${names[it % 4]}" else "Chapter ${it + 1}") to pages[it % 2].map { page -> page.named("$it") } }
    }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        val free = TestShelf(
            shelf,
            TestShelf.Comic("Salt Tower", listOf("Adventure"), 8),
            TestShelf.Comic("Orbit Club", listOf("Mystery"), 5, hasScene = true, mature = true),
            TestShelf.Comic("Winter Line", listOf("Mystery"), 3, "CC BY-NC-ND 4.0"),
            TestShelf.Comic("Nobody Drew This One Yet", listOf("Mystery"), 3),
        )
        phone = Phone(compose, temporary.newFolder("Comics"), shelf, free = free)
        shelf.put("Salt Tower", *days(8, isNamed = false))
        shelf.put("Orbit Club", *days(5))
        shelf.put("Winter Line", *days(3))
        shelf.put("Nobody Drew This One Yet", *days(3))
        shelf.put("The Lantern Courier", *days(24))
    }

    @After
    fun tearDown() {
        phone.close()
        shelf.close()
    }

    private fun all(name: String) {
        phone.shoot("page-$name")
        phone.size(320, 640)
        phone.shoot("page-$name-320")
        phone.size(360, 800, text = 1.5f)
        phone.shoot("page-$name-large")
        phone.size(360, 800, text = 2f)
        phone.shoot("page-$name-largest")
        phone.size(1280, 800)
        phone.shoot("page-$name-1280")
        phone.size(720, 1000)
        phone.shoot("page-$name-720")
        phone.size(800, 360)
        phone.shoot("page-$name-lying")
        phone.size(360, 800, look = Look.DIMMED)
        phone.shoot("page-$name-dimmed")
        phone.size(360, 800)
    }

    private fun open(title: String) {
        phone.size(360, 800)
        phone.start()
        phone.tap("Discover")
        phone.scrollTo("See all 4 comics")
        phone.tap("See all 4 comics")
        phone.scrollTo(title)
        phone.tap(title)
        phone.waitFor("By Hana Seo")
    }

    private fun ready(title: String, count: Int) = runBlocking {
        withTimeout(60_000) { phone.graph.library.shelf.first { shelf -> shelf.any { it.series.title == title && it.ready + it.read >= count } } }
    }

    private suspend fun download(title: String, count: Int): Long {
        val downloads = phone.graph.downloads
        val offer = downloads.look(shelf.search(title).items.first { it.title == title })
        return downloads.begin(offer, offer.list.chapters.take(count).mapTo(HashSet()) { it.key }, null).series.also { if (count > 0) ready(title, count) }
    }

    @Test
    fun `one with only a cover`() {
        open("Salt Tower")
        phone.waitFor("to download")
        all("cover")
    }

    @Test
    fun `one with a large picture says that it isn't for children, and can be read at once`() = test {
        open("Orbit Club")
        phone.waitFor("The bridge is out")
        assertThat(phone.sees("5 chapters, finished.")).isTrue()
        assertThat(phone.sees("Not for children")).isTrue()
        assertThat(phone.sees("CC BY 4.0")).isTrue()
        all("scene")
        // Only looking at it leaves the library as it is.
        assertThat(phone.graph.library.shelf.first()).isEmpty()
        phone.tap("Read chapter 1")
        withTimeout(60_000) { phone.graph.library.shelf.first { it.size == 1 } }
        ready("Orbit Club", 1)
        val origin = phone.graph.library.origin(phone.series("Orbit Club").id).first()!!
        assertThat(origin.keep).isEqualTo(Keep.PICKED)
        assertThat(origin.newToo).isFalse()
        phone.back()
        phone.waitFor("Chapter 1, on this phone")
        phone.shoot("page-scene-mine")
        assertThat(phone.sees("Not for children")).isTrue()
    }

    @Test
    fun `one that may not be changed stands whole`() {
        open("Winter Line")
        phone.waitFor("to download")
        assertThat(phone.sees("CC BY-NC-ND 4.0")).isTrue()
        all("whole")
    }

    @Test
    fun `one without a picture has its name in its place`() {
        open("Nobody Drew This One Yet")
        phone.waitFor("The bridge is out")
        all("name")
    }

    @Test
    fun `chapters can be chosen before the comic is in the library`() = test {
        open("Salt Tower")
        phone.waitFor("to download")
        phone.press("More")
        phone.waitFor("Its license")
        phone.tap("Choose chapters")
        phone.waitFor("Tap the chapters you want")
        assertWithMessage("nothing to do with nothing").that(phone.sees("Download 1")).isFalse()
        phone.press("Stop choosing")
        compose.onAllNodesWithText("Chapter 2", substring = true)[0].performTouchInput { longClick() }
        phone.waitFor("1 chosen")
        phone.tap("Chapter 4", first = true)
        phone.waitFor("2 chosen")
        phone.waitFor("Also pick chapter 3")
        phone.back()
        assertWithMessage("back only ends the choosing").that(phone.sees("chosen")).isFalse()
        assertThat(phone.graph.library.shelf.first()).isEmpty()
        compose.onAllNodesWithText("Chapter 2", substring = true)[0].performTouchInput { longClick() }
        phone.tap("Chapter 4", first = true)
        phone.tap("Download 2")
        ready("Salt Tower", 2)
        assertThat(phone.chapters("Salt Tower").filter { it.state == State.READY }.map { it.position }).containsExactly(1, 3)
        val origin = phone.graph.library.origin(phone.series("Salt Tower").id).first()!!
        assertThat(origin.keep).isEqualTo(Keep.PICKED)
        // It is still the same page, and it can be left from here.
        // The number may stand beside it, or in the same line.
        phone.waitFor("n this phone")
        phone.press("Back")
        phone.waitFor("All 4 comics")
    }

    @Test
    fun `turning a tablet at the top stays at the top`() {
        open("Salt Tower")
        phone.waitFor("to download")
        phone.size(1280, 800)
        phone.size(800, 1280)
        assertThat(phone.sees("Read chapter 1")).isTrue()
        phone.size(360, 800)
        assertThat(phone.sees("Read chapter 1")).isTrue()
    }

    @Test
    fun `without an answer it says so, and tries again`() {
        shelf.trouble = java.io.IOException()
        open("Salt Tower")
        phone.waitFor("Try again")
        phone.shoot("page-no-answer")
        shelf.trouble = null
        phone.tap("Try again")
        phone.waitFor("to download")
    }

    @Test
    fun `what was read is folded away, and any chapter is two taps away`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        download("The Lantern Courier", 20)
        phone.graph.library.setRead(phone.series("The Lantern Courier"), phone.chapters("The Lantern Courier").take(12), read = true)
        phone.read("The Lantern Courier", 12, 2, 0.5)
        shelf.most = 0
        phone.graph.downloads.get(phone.series("The Lantern Courier").id, phone.chapters("The Lantern Courier").slice(20..21))
        phone.tap("The Lantern Courier", first = true)
        phone.waitFor("Continue chapter 13")
        phone.waitFor("Show 12 read")
        assertThat(phone.sees("24 chapters, from Open Shelf. 13 to 20 are ready to read.")).isTrue()
        assertThat(phone.sees("Chapter 13, 3 of 6 pages read")).isTrue()
        assertThat(phone.sees("Chapter 12, read")).isFalse()
        all("mine")
        phone.tap("Show 12 read")
        phone.scrollTo("Chapter 12, read")
        phone.shoot("page-mine-unfolded")
        assertWithMessage("the bar stays at the top").that(phone.sees("Hide 12 read")).isTrue()
        phone.tap("Hide 12 read")
        phone.tap("Go to")
        phone.shoot("page-go-to")
        // One of those that were folded away.
        phone.type("9", into = "Go to chapter")
        phone.waitFor("Chapter 9, read")
        compose.onNode(hasText("Chapter 9, read", substring = true)).assertIsDisplayed()
        phone.shoot("page-go-to-9")
        phone.type("45", into = "Go to chapter")
        phone.waitFor("There’s no chapter 45. The last one is 24.")
        phone.shoot("page-go-to-45")
        phone.press("Close")
        compose.onNode(hasText("Chapter 24, ", substring = true)).assertIsDisplayed()
        phone.shoot("page-mine-end")
        phone.press("Back")
        phone.waitFor("Continue")
    }

    @Test
    fun `a tap on read before the chapters are known is remembered`() = test {
        val answer = CompletableDeferred<Unit>().also { shelf.answer = it }
        open("Salt Tower")
        phone.waitFor("Asking Open Shelf for the chapters")
        phone.shoot("page-asking")
        phone.tap("Read chapter 1")
        phone.waitFor("Getting chapter 1")
        phone.shoot("page-asking-wanted")
        answer.complete(Unit)
        compose.waitUntil(60_000) { runBlocking { phone.graph.library.shelf.first().size == 1 } }
        assertThat(phone.graph.library.origin(phone.series("Salt Tower").id).first()!!.keep).isEqualTo(Keep.PICKED)
    }

    /** From the tap to the last frame, with a source that lets somebody wait as long as a real one does. */
    @Test
    fun `a source that takes its time, as a film`() = test {
        fun slowly(name: String, start: () -> Unit) {
            val answer = CompletableDeferred<Unit>().also { shelf.answer = it }
            phone.film("late-$name", listOf(0, 100, 200, 400, 700, 1_500, 9_000, 21_000), start)
            phone.film("late-$name-here", listOf(0, 50, 100, 200, 400, 700)) {
                shelf.answer = null
                answer.complete(Unit)
                Thread.sleep(400)
            }
        }
        phone.size(360, 800)
        phone.start()
        phone.tap("Discover")
        phone.scrollTo("See all 4 comics")
        phone.tap("See all 4 comics")
        phone.scrollTo("Salt Tower")
        slowly("page") { phone.tap("Salt Tower") }
        phone.waitFor("to download")
        phone.back()
        phone.back()
        phone.search()
        phone.type("courier")
        phone.waitFor("Download The Lantern Courier")
        slowly("sheet") { phone.press("Download The Lantern Courier") }
        phone.waitFor("new chapters")
        phone.closeSheet()
        phone.press("Back")
        slowly("read") { phone.tap("Read chapter 1", first = true) }
        phone.shoot("late-read-end")
    }

    @Test
    fun `a second tap takes that back`() = test {
        val answer = CompletableDeferred<Unit>().also { shelf.answer = it }
        open("Salt Tower")
        phone.tap("Read chapter 1")
        phone.tap("Getting chapter 1")
        assertThat(phone.sees("Read chapter 1")).isTrue()
        answer.complete(Unit)
        phone.waitFor("to download")
        assertThat(phone.sees("Read chapter 1")).isTrue()
        assertThat(phone.graph.library.shelf.first()).isEmpty()
    }

    @Test
    fun `whoever wants to choose after all finds the sheet, and no reader over it`() = test {
        val answer = CompletableDeferred<Unit>().also { shelf.answer = it }
        open("Salt Tower")
        phone.tap("Read chapter 1")
        phone.waitFor("Getting chapter 1")
        phone.press("Choose how many chapters to download")
        phone.waitFor("Read chapter 1")
        answer.complete(Unit)
        phone.waitFor("Get new chapters too")
        phone.settle(12)
        assertThat(phone.graph.library.shelf.first()).isEmpty()
    }

    @Test
    fun `whoever chooses on the page of a comic doesn't wait for its source once more`() = test {
        open("Salt Tower")
        phone.waitFor("to download")
        assertThat(shelf.described).containsExactly("Salt Tower")
        shelf.answer = CompletableDeferred()
        phone.press("Choose how many chapters to download")
        phone.waitFor("Get new chapters too")
        assertThat(shelf.described).containsExactly("Salt Tower")
    }

    @Test
    fun `whoever looks behind the three dots finds that, and no reader over it`() = test {
        val answer = CompletableDeferred<Unit>().also { shelf.answer = it }
        open("Salt Tower")
        phone.tap("Read chapter 1")
        phone.waitFor("Getting chapter 1")
        phone.press("More")
        phone.waitFor("Choose chapters")
        answer.complete(Unit)
        phone.waitFor("to download")
        phone.settle(12)
        compose.onNodeWithText("Choose chapters").assertIsDisplayed()
        assertThat(phone.graph.library.shelf.first()).isEmpty()
        phone.closeSheet()
        compose.onNodeWithText("Read chapter 1").assertIsDisplayed()
    }

    @Test
    fun `whoever goes back while the comic is still written down stays there`() = test {
        open("Salt Tower")
        phone.waitFor("to download")
        phone.isBusy {
            phone.tap("Read chapter 1")
            phone.back()
        }
        compose.waitUntil(60_000) { runBlocking { phone.graph.library.shelf.first().size == 1 } }
        phone.settle(12)
        assertThat(phone.graph.isReading.value).isFalse()
        compose.onNodeWithText("Winter Line").assertExists()
    }

    @Test
    fun `whoever keeps nothing they open doesn't keep what they read from Discover either`() = test {
        phone.size(360, 800)
        phone.start()
        phone.graph.settings.change { it.copy(keepsOpened = false) }
        phone.tap("Discover")
        phone.tap("Read chapter 1", first = true)
        compose.waitUntil(60_000) { runBlocking { phone.graph.library.shelf.first().size == 1 && phone.graph.isReading.value } }
        val id = phone.graph.library.shelf.first().single().series.id
        withTimeout(60_000) { phone.graph.library.chapters(id).first { it.first().chapter.state == State.READY } }
        assertThat(phone.graph.library.chapters(id).first().first().chapter.id in phone.graph.downloads.passing.value).isTrue()
        phone.graph.downloads.passingStays = 200
        phone.back()
        withTimeout(60_000) { phone.graph.library.chapters(id).first { rows -> rows.all { it.chapter.state == State.AWAY } } }

        // The comic is in the library now, and that changes nothing.
        phone.graph.downloads.passingStays = 600_000
        phone.settle()
        phone.tap("Read chapter 1", first = true)
        withTimeout(60_000) { phone.graph.library.chapters(id).first { it.first().chapter.state == State.READY } }
        assertThat(phone.graph.library.chapters(id).first().first().chapter.id in phone.graph.downloads.passing.value).isTrue()
    }

    @Test
    fun `who downloads a comic from Discover also gets the chapter that was only here to be read`() = test {
        phone.size(360, 800)
        phone.start()
        phone.tap("Discover")
        phone.settle()
        val downloads = phone.graph.downloads
        val library = phone.graph.library
        suspend fun card(title: String) = shelf.search(title).items.single { it.title == title }
        /** With so many [others] in the library, somebody has the first chapter open. */
        suspend fun read(title: String, others: Int): Chapter {
            val offer = downloads.look(card(title))
            val id = downloads.begin(offer, offer.list.chapters.drop(1).take(others).mapTo(HashSet()) { it.key }, null).series
            val first = library.chaptersNow(id).first()
            downloads.letPass(first.id)
            downloads.open(first, loaded = 1)
            withTimeout(60_000) { library.chapters(id).first { rows -> rows.count { it.chapter.state == State.READY } == others + 1 } }
            return first
        }
        val whole = read("Winter Line", others = 2)
        card("Winter Line").let { phone.graph.finder.choose(it, listOf(it)) }
        phone.wasSaid("Every chapter is on this phone or on its way")
        withTimeout(60_000) { downloads.passing.first { whole.id !in it } }

        // This one goes while the sheet is open, which has counted it as here.
        val first = read("Salt Tower", others = 0)
        card("Salt Tower").let { phone.graph.finder.choose(it, listOf(it)) }
        phone.waitFor("How many chapters?")
        downloads.passingStays = 1
        downloads.close(first, loaded = 1)
        withTimeout(60_000) { library.chapters(first.seriesId).first { it.first().chapter.state == State.AWAY } }
        downloads.passingStays = 600_000
        phone.tap("All 7")
        phone.tap("Download 7 chapters")
        phone.wasSaid("Downloading 8 chapters")
        withTimeout(60_000) { library.chapters(first.seriesId).first { rows -> rows.all { it.chapter.state == State.READY } } }
        assertThat(downloads.passing.value.left).isEmpty()
    }

    @Test
    fun `the page of a comic never shows the sheet of another one`() = test {
        open("Salt Tower")
        phone.waitFor("to download")
        fun choose(title: String) = runBlocking { shelf.search(title).items.single { it.title == title } }.let { phone.graph.finder.choose(it, listOf(it)) }
        choose("Orbit Club")
        phone.settle(12)
        assertThat(phone.sees("How many chapters?")).isFalse()
        choose("Salt Tower")
        phone.waitFor("How many chapters?")
        compose.onNodeWithText("All 8").assertIsDisplayed()
    }

    @Test
    fun `chapters that were read somewhere else are marked with one tap, and that can be taken back`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        val id = download("The Lantern Courier", 8)
        val library = phone.graph.library
        library.setRead(phone.series("The Lantern Courier"), phone.chapters("The Lantern Courier").slice(6..6), read = true)
        phone.tap("The Lantern Courier", first = true)
        phone.waitFor("Chapters 1 to 6 aren’t marked as read")
        phone.shoot("page-elsewhere")
        phone.size(320, 640, text = 1.5f)
        phone.shoot("page-elsewhere-large")
        phone.size(1280, 800)
        phone.shoot("page-elsewhere-1280")
        phone.size(360, 800)
        suspend fun read(count: Int) = withTimeout(60_000) { library.chapters(id).first { rows -> rows.count { it.isRead } == count } }
        phone.tap("Mark them")
        read(7)
        phone.waitFor("6 chapters marked as read")
        assertThat(phone.sees("aren’t marked as read")).isFalse()
        phone.tap("Undo")
        read(1)
        // Nobody is asked a second time.
        phone.press("Back")
        phone.tap("The Lantern Courier", first = true)
        phone.waitFor("Show 7 earlier")
        assertThat(phone.sees("aren’t marked as read")).isFalse()
        assertThat(phone.series("The Lantern Courier").earlierAsked).isTrue()
    }

    private fun row(number: Int, state: State = State.READY, title: String? = null, part: Double? = null, finished: Boolean = false) = ChapterRow(
        Chapter(id = number.toLong(), seriesId = 1, key = "$number", position = number - 1, number = "$number", title = title, fileName = "", kind = Kind.DOWNLOAD, place = "", state = state, pages = 12, addedAt = 0), null, null, part, finished, null,
    )

    @Test
    fun `only what was never opened before the first read chapter counts as read somewhere else`() {
        fun rows(vararg read: Int, started: Int? = null) = List(20) { row(it + 1, part = 0.4.takeIf { _ -> it + 1 == started }, finished = it + 1 in read) }
        assertThat(rows(7).readElsewhere()?.size).isEqualTo(6)
        assertThat(rows(4, 5).readElsewhere()?.size).isEqualTo(3)
        assertWithMessage("a slip").that(rows(3).readElsewhere()).isNull()
        assertWithMessage("somebody was there").that(rows(7, started = 2).readElsewhere()).isNull()
        assertWithMessage("began at the beginning").that(rows(1, 7).readElsewhere()).isNull()
        assertWithMessage("nothing was read").that(rows().readElsewhere()).isNull()
        val all = rows(7)
        assertThat(elsewhereWords(all.take(6), all)).isEqualTo("Chapters 1 to 6 aren’t marked as read")
        assertThat(elsewhereWords(all.take(2) + all.slice(3..5), all)).isEqualTo("5 earlier chapters aren’t marked as read")
    }

    @Test
    fun `read aloud a chapter says what its card shows`() {
        fun said(row: ChapterRow, waits: Status? = null) = spokenWords(row, lineWords(row, waits, "Open Shelf"), waits)
        assertThat(said(row(14, title = "The Dragon’s Tooth"))).isEqualTo("The Dragon’s Tooth. Chapter 14, on this phone")
        assertThat(said(row(13, title = "The Pyjama Party", part = 0.5))).isEqualTo("The Pyjama Party. Chapter 13, 6 of 12 pages read")
        assertWithMessage("an outline can't be heard").that(said(row(17, State.AWAY, "A Fresh Start"))).isEqualTo("A Fresh Start. Chapter 17, not on this phone, 12 pages")
        val coming = Status(Label("", "", ""), yomu.engine.State.WANTED, 5, 8, active = true)
        assertThat(said(row(21, State.AWAY, "The Magic Contest"), coming)).isEqualTo("The Magic Contest. Chapter 21, arriving, 5 of 8 pages")
        assertThat(said(row(14))).isEqualTo("Chapter 14. On this phone")
        assertWithMessage("its name is all it has").that(said(row(1, title = "Prologue").let { it.copy(chapter = it.chapter.copy(number = null)) })).isEqualTo("Prologue. On this phone")
    }

    @Test
    fun `read aloud each chapter is one stop, and the bar comes before all of them`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        val id = download("The Lantern Courier", 6)
        phone.graph.library.setRead(phone.series("The Lantern Courier"), phone.chapters("The Lantern Courier").take(2), read = true)
        phone.tap("The Lantern Courier", first = true)
        phone.waitFor("Show 2 read")
        fun acts(chapter: String) = compose.onNode(hasContentDescription(chapter, substring = true) and SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription("Chapter 7, ", substring = true))
        assertThat(acts("Chapter 7, ").map { it.label }).containsExactly("Download this chapter", "Read it without keeping it", "Mark as read", "Choose this chapter", "More about this chapter").inOrder()
        assertThat(acts("Chapter 5, ").map { it.label }).containsExactly("Mark as read", "Choose this chapter", "More about this chapter").inOrder()
        compose.runOnUiThread { acts("Chapter 5, ").first().action() }
        withTimeout(60_000) { phone.graph.library.chapters(id).first { it[4].isRead } }
        fun place(text: String) = generateSequence(compose.onNodeWithText(text).fetchSemanticsNode()) { it.parent }.firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.TraversalIndex) }
        assertThat(place("Go to")).isLessThan(0f)
        compose.onNode(hasContentDescription("Chapters. 2 read ones are hidden")).assertIsDisplayed()
    }

    @Test
    fun `the page begins with as many words as it has when its chapters are there`() = test {
        phone.startInLibrary()
        for (read in listOf(0, 3, 6)) {
            val id = download("The Lantern Courier", 6)
            phone.graph.library.setRead(phone.series("The Lantern Courier"), phone.chapters("The Lantern Courier").take(read), read = true)
            val rows = phone.graph.library.chapters(id).first()
            withTimeout(60_000) { phone.graph.known.library.first { all -> all?.first?.any { it.series.id == id && it.read == read } == true && all.second[id]?.chapter?.id == rows.next()?.chapter?.id } }
            val seed = Seed.of(phone.graph, id)!!
            fun sentences(words: String) = words.count { it == '.' }
            assertThat(sentences(seed.facts("Open Shelf"))).isEqualTo(sentences(factWords(rows, false, "Open Shelf")))
            assertThat(seed.isStarted).isEqualTo(read > 0)
        }
    }

    @Test
    fun `the day of the last look has a year only if that is another one`() {
        val today = LocalDate.of(2026, 3, 5)
        fun at(day: LocalDate) = day.atTime(9, 12).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertThat(lookedWords(0, today)).isEqualTo("Yomu hasn’t looked yet")
        assertThat(lookedWords(at(today), today)).startsWith("Last looked today, ")
        assertThat(lookedWords(at(LocalDate.of(2026, 1, 24)), today)).isEqualTo("Last looked on 24 January")
        assertThat(lookedWords(at(LocalDate.of(2025, 12, 24)), today)).isEqualTo("Last looked on 24 December 2025")
    }

    /** Only the picture, on the page of the app. */
    private fun melting(picture: Bitmap, high: Int, solid: Int, focus: LookAt = LookAt(), under: Int = 0, name: Int = 0): Bitmap {
        phone.ask { activity ->
            activity.setContent {
                val words = with(LocalDensity.current) { name.dp.roundToPx() }
                YomuTheme(Look.FULL, remember { Lights(FIRST) }) { Box(Modifier.fillMaxSize().page()) { Melting(picture.asImageBitmap(), high.dp, solid = solid.dp, fade = 270.dp, focus = focus, under = under.dp) { words } } }
            }
        }
        return phone.screen()
    }

    @Test
    fun `a picture of any shape has melted before it ends`() {
        phone.size(360, 800)
        phone.start()
        for ((width, height) in listOf(1800 to 600, 1600 to 900, 1000 to 1020, 1000 to 1330, 1000 to 1400, 600 to 2000)) for (solid in listOf(42, 148)) {
            val screen = melting(createBitmap(width, height).apply { eraseColor(Color.WHITE) }, 560, solid)
            // White on a dark page. Where it goes over, each row is only a little darker than the one above it.
            val rows = List(screen.height) { Color.red(screen.getPixel(screen.width / 2, it)) }
            assertWithMessage("$width × $height, $solid").that(rows.zipWithNext { above, below -> above - below }.max()).isLessThan(8)
            assertWithMessage("$width × $height, $solid").that(rows.max() - rows.last()).isGreaterThan(100)
        }
    }

    @Test
    fun `on a phone on its side a face is between the search field and the name`() {
        phone.size(640, 360)
        phone.start()
        for ((width, height) in listOf(1000 to 1400, 1000 to 1020)) {
            val picture = createBitmap(width, height).applyCanvas { drawRect(0f, height * 0.28f, width.toFloat(), height * 0.32f, Paint().apply { color = Color.WHITE }) }
            val screen = melting(picture, 300, solid = 138, LookAt(0.5f, 0.3f), under = 84, name = 46)
            val rows = List(screen.height) { Color.red(screen.getPixel(screen.width / 2, it)) }
            assertWithMessage("$width × $height").that(rows.indexOf(rows.max()) * 360 / screen.height).isIn(Range.open(84, 116))
        }
    }

    @Test
    fun `no line ends between a number and what belongs to it`() {
        fun parts(words: String) = words.together().split(' ').map { it.replace('\u00A0', ' ') }
        assertThat(parts("39 chapters. 13 to 20 are ready.")).containsExactly("39 chapters.", "13 to 20", "are ready.").inOrder()
        assertThat(parts("Chapter 13, 2 of 3 pages read")).containsExactly("Chapter 13,", "2 of 3 pages read").inOrder()
        assertThat(parts("Chapter 2, on this phone")).containsExactly("Chapter 2,", "on", "this phone").inOrder()
        assertThat(parts("All but the next 10")).containsExactly("All", "but", "the", "next 10").inOrder()
        assertThat(parts("Finish one and the next one downloads, so 35 stay ready")).containsExactly("Finish", "one", "and", "the", "next", "one", "downloads,", "so 35 stay ready").inOrder()
    }

    @Test
    fun `numbers from a keyboard in another language are understood`() {
        val rows = List(30) { row(it + 1) }
        for (typed in listOf("25", "٢٥", "۲۵", "२५")) {
            assertWithMessage(typed).that(rows.numbered(typed)?.chapter?.number).isEqualTo("25")
            assertWithMessage(typed).that(placeOf(rows.map { it.chapter.number }, typed, near = 0)).isEqualTo(24)
            assertWithMessage(typed).that(nearestOf(rows.map { it.chapter.number }, typed, near = 0)).isEqualTo(24)
        }
        assertThat("١٠٫٥".plainDigits()).isEqualTo("10.5")
    }

    @Test
    fun `on a phone in Arabic the English words stand as they do elsewhere`() {
        open("Salt Tower")
        phone.waitFor("to download")
        phone.size(360, 800, language = "ar")
        phone.shoot("page-arabic")
        val back = compose.onNodeWithContentDescription("Back").fetchSemanticsNode().boundsInRoot
        val more = compose.onNodeWithContentDescription("More").fetchSemanticsNode().boundsInRoot
        assertThat(back.left).isLessThan(more.left)
    }

    @Test
    fun `a picture is read only as large as its place needs it`() = test {
        val covers = Covers(ApplicationProvider.getApplicationContext())
        val page = ByteArrayOutputStream().also { Bitmap.createBitmap(1080, 1620, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        assertThat(covers.saveScene(1, page, 0.5f, 0.5f)).isTrue()
        val file = covers.scene(1)
        val row = IntSize(312, 342)
        val small = covers.load(file, 1, row)!!
        assertThat(small.width to small.height).isEqualTo(540 to 810)
        assertWithMessage("found again without reading it").that(covers.inMemory(file, 1, row)).isSameInstanceAs(small)
        assertWithMessage("a low and wide place needs its width").that(covers.load(file, 1, IntSize(800, 100))!!.width).isEqualTo(1080)
        assertWithMessage("a high and narrow one needs its height").that(covers.load(file, 1, IntSize(100, 900))!!.height).isEqualTo(1620)
        assertWithMessage("the small one doesn't stand in for the large one").that(covers.inMemory(file, 1)).isNull()
        val full = covers.load(file, 1)!!
        assertThat(full.width).isEqualTo(1080)
        assertWithMessage("what is there in full is good enough").that(covers.inMemory(file, 1, IntSize(10, 10))).isSameInstanceAs(full)
        covers.letGo()
        assertThat(covers.inMemory(file, 1)).isNull()
    }

    @Test
    fun `without internet the first unread chapter that is here can be read`() = test {
        phone.startInLibrary()
        val id = download("The Lantern Courier", 6)
        val library = phone.graph.library
        library.setRead(phone.series("The Lantern Courier"), phone.chapters("The Lantern Courier").slice(listOf(0, 7)), read = true)
        assertWithMessage("the one to go on with isn't here").that(library.nexts.first().getValue(id).chapter.state).isEqualTo(State.AWAY)
        assertThat(library.firstReady(id).first()?.number).isEqualTo("2")
        library.setRead(phone.series("The Lantern Courier"), phone.chapters("The Lantern Courier").take(6), read = true)
        assertThat(library.firstReady(id).first()).isNull()
    }

    @Test
    fun `with the largest text a stuck chapter still says what is wrong`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        download("The Lantern Courier", 1)
        shelf.series.getValue("The Lantern Courier")[1].let { chapter -> for (page in 1..chapter.pages.size) shelf.refused["${chapter.id}/$page"] = 404 }
        phone.graph.downloads.get(phone.series("The Lantern Courier").id, phone.chapters("The Lantern Courier").slice(1..1))
        phone.tap("The Lantern Courier", first = true)
        phone.waitFor("Try again")
        phone.scrollTo("Try again")
        phone.shoot("page-stuck")
        for (text in listOf(1.5f, 2f)) {
            phone.size(360, 800, text = text)
            phone.scrollTo("Try again")
            phone.shoot("page-stuck-$text")
            val row = compose.onNode(hasContentDescription("Chapter 2", substring = true) and SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNode().boundsInRoot
            val button = compose.onNodeWithText("Try again", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertWithMessage("the button stands below the words").that(button.left - row.left).isLessThan(row.width / 2)
        }
    }

    @Test
    fun `undo brings back the place in a chapter that was only started`() = test {
        phone.startInLibrary()
        download("The Lantern Courier", 6)
        phone.read("The Lantern Courier", 3, 2, 0.4)
        val before = phone.progress("The Lantern Courier", 3)!!
        phone.tap("The Lantern Courier", first = true)
        phone.press("More")
        phone.tap("Mark as read up to a chapter")
        phone.type("5", into = "Chapter")
        phone.tap("Mark 5 chapters as read")
        phone.waitFor("5 chapters marked as read")
        assertThat(phone.progress("The Lantern Courier", 3)!!.finished).isTrue()
        phone.tap("Undo")
        compose.waitUntil(60_000) { phone.progress("The Lantern Courier", 3)?.finished == false }
        assertThat(phone.progress("The Lantern Courier", 3)).isEqualTo(before)
        assertThat(phone.progress("The Lantern Courier", 4)).isNull()
    }

    @Test
    fun `whoever begins again by mistake gets every place back, and keeps what they have read since`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        download("The Lantern Courier", 6)
        for (i in 0..2) phone.read("The Lantern Courier", i, 5, 1.0, finished = true)
        phone.read("The Lantern Courier", 3, 2, 0.4)
        fun places() = List(6) { phone.progress("The Lantern Courier", it) }
        val before = places()
        phone.tap("The Lantern Courier", first = true)
        phone.waitFor("Continue chapter 4")
        phone.press("More")
        phone.tap("Mark as read up to a chapter")
        phone.shoot("page-begin-again")
        phone.tapTwice("Begin again")
        phone.waitFor("The Lantern Courier begins again")
        compose.onNodeWithText("Undo").assertIsDisplayed()
        phone.shoot("page-began-again")
        phone.waitFor("Read chapter 1")
        assertThat(places()).containsExactly(null, null, null, null, null, null)
        phone.read("The Lantern Courier", 5, 1, 0.2)
        val since = phone.progress("The Lantern Courier", 5)!!
        phone.tap("Undo")
        compose.waitUntil(60_000) { phone.progress("The Lantern Courier", 0) != null }
        phone.settle()
        assertThat(places()).isEqualTo(before.take(5) + since)
    }

    @Test
    fun `many chapters that were marked at once can be taken back`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        val id = download("The Lantern Courier", 6)
        phone.read("The Lantern Courier", 0, 5, 1.0, finished = true)
        phone.read("The Lantern Courier", 1, 3, 0.6, finished = true)
        phone.read("The Lantern Courier", 2, 2, 0.4)
        val before = List(4) { phone.progress("The Lantern Courier", it) }
        suspend fun read(vararg numbers: Int) = withTimeout(60_000) { phone.graph.library.chapters(id).first { rows -> rows.filter { it.isRead }.map { it.chapter.number } == numbers.map { "$it" } } }
        fun hold(name: String) {
            compose.onAllNodesWithText(name, substring = true)[0].performTouchInput { longClick() }
            phone.settle()
        }
        fun undo() {
            compose.onNodeWithText("Undo").assertIsDisplayed()
            phone.tap("Undo")
            compose.waitUntil(60_000) { List(4) { phone.progress("The Lantern Courier", it) } == before }
        }
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Show 2 read")
        phone.scrollTo("Chapter 1, ", part = true)
        hold("Chapter 1, ")
        phone.tap("Chapter 2, ", first = true)
        phone.tap("Mark as not read")
        read()
        phone.waitFor("2 chapters marked as not read")
        phone.shoot("page-marked")
        undo()
        phone.scrollTo("Chapter 3, ", part = true)
        hold("Chapter 3, ")
        phone.tap("Mark as read")
        read(1, 2, 3)
        phone.waitFor("Chapter 3 marked as read")
        undo()
        phone.scrollTo("Chapter 4, ", part = true)
        hold("Chapter 4, ")
        phone.press("More about this chapter")
        phone.tap("Mark everything up to here as read")
        read(1, 2, 3, 4)
        phone.waitFor("2 chapters marked as read")
        undo()
    }

    @Test
    fun `everything else is behind one button`() = test {
        phone.size(360, 800)
        phone.startInLibrary()
        val id = download("The Lantern Courier", 6)
        phone.tap("The Lantern Courier", first = true)
        phone.press("More")
        phone.shoot("page-more")
        phone.size(320, 640, text = 1.5f)
        phone.shoot("page-more-large")
        phone.size(360, 800)
        phone.tap("Stay ahead")
        phone.shoot("page-keep")
        phone.tap("All chapters")
        assertThat(phone.graph.library.origin(id).first { it?.keep != Keep.PICKED }?.keep).isEqualTo(Keep.ALL)
        ready("The Lantern Courier", 24)
        phone.press("More")
        phone.tap("Reading settings")
        phone.shoot("page-reading")
        phone.tap("Page by page")
        phone.press("More")
        phone.tap("Mark as read up to a chapter")
        phone.type("45", into = "Chapter")
        phone.waitFor("There is no such chapter")
        phone.type("10", into = "Chapter")
        phone.shoot("page-up-to")
        phone.tap("Mark 10 chapters as read")
        phone.waitFor("10 chapters marked as read")
        phone.waitFor("Read chapter 11")
        phone.tap("Undo")
        phone.waitFor("Read chapter 1")
        phone.press("More")
        phone.tap("Choose chapters")
        phone.waitFor("Tap the chapters you want")
        phone.shoot("page-choosing")
        phone.tap("Chapter 2, on this phone")
        phone.tap("Chapter 4, on this phone")
        phone.waitFor("Also pick chapter 3")
        phone.shoot("page-choosing-2")
        phone.size(1280, 800)
        phone.shoot("page-choosing-1280")
        phone.size(320, 640, text = 1.5f)
        phone.shoot("page-choosing-large")
    }

    @Test
    fun `without internet the page of a comic still says who drew it and what it is about`() = test {
        shelf.about["The Lantern Courier"] = {
            copy(card = card.copy(otherTitles = listOf("등불 배달부")), artist = "Jun Park", publisher = "Open Press", status = "Ongoing", genres = listOf("Drama", "Far away"), description = "She has one letter left, and nobody knows that street.")
        }
        phone.size(360, 800)
        phone.startInLibrary()
        download("The Lantern Courier", 3)
        phone.hardware.net.value = Net(online = false, wifi = false)
        shelf.trouble = java.io.IOException("off")
        shelf.described.clear()
        val said = listOf("Jun Park", "Open Press", "Ongoing", "Drama, Far away", "등불 배달부", "She has one letter left")
        phone.tap("The Lantern Courier", first = true)
        for (words in said) phone.waitFor(words)
        assertThat(shelf.described).isEmpty()
        phone.shootAll("page-offline")
        phone.back()
        // There from the first moment on, before anything else is read.
        phone.holdDatabase {
            phone.tap("The Lantern Courier", first = true)
            for (words in said) assertWithMessage(words).that(phone.sees(words)).isTrue()
        }
        // The internet is back, and the source has more to say by now.
        shelf.trouble = null
        shelf.about["The Lantern Courier"] = { copy(status = "Completed") }
        phone.hardware.net.value = Net(online = true)
        phone.waitFor("Completed")
        for (words in said - "Ongoing") assertWithMessage(words).that(phone.sees(words)).isTrue()
    }

    @Test
    fun `a long comic has a handle, and rows that are lower`() = test {
        shelf.put("The Long Road", *Array(140) { "${it + 1}. ${names[it % 4]}" to samplePages("The last letter").take(1).map { page -> page.named("long $it") } })
        phone.size(360, 800)
        phone.startInLibrary()
        download("The Long Road", 3)
        phone.tap("The Long Road", first = true)
        phone.waitFor("140 chapters, from Open Shelf. 1 to 3 are ready to read.")
        phone.shoot("page-long")
        phone.scrollTo("Chapter 90, 51 KB")
        phone.shoot("page-long-90")
        compose.onAllNodesWithText("Chapter 90, ", substring = true)[0].performTouchInput { longClick() }
        phone.waitFor("1 chosen")
        assertWithMessage("held").that(phone.sees("More")).isTrue()
        phone.shoot("page-long-held")
        phone.press("More about this chapter")
        phone.shoot("page-chapter")
        phone.tap("Mark everything up to here as read")
        withTimeout(60_000) { phone.graph.library.chapters(phone.series("The Long Road").id).first { rows -> rows.map { it.isRead } == List(140) { it < 90 } } }
    }
}
