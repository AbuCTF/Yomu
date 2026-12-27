package io.github.abuctf.yomu

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.view.KeyEvent
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntSize
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Arriving
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.PageFile
import io.github.abuctf.yomu.data.PageNote
import io.github.abuctf.yomu.data.Settings
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.reader.LoadedChapter
import io.github.abuctf.yomu.reader.Part
import io.github.abuctf.yomu.reader.StripState
import io.github.abuctf.yomu.reader.partsOf
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSystemClock
import yomu.comic.ImageSize
import yomu.comic.Place
import yomu.comic.Shape
import yomu.comic.Slot
import yomu.engine.Net
import yomu.engine.Why

/** Reading a chapter that isn't whole yet, and what comes before others because somebody reads. */
@RunWith(AndroidJUnit4::class)
class ArrivingTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val source = TestSource()
    private lateinit var phone: Phone
    private val graph get() = phone.graph

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        shadowOf(context as android.app.Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        phone = Phone(compose, temporary.newFolder("Comics"), source)
        val strip = samplePages("The last letter")
        source.put("The Lantern Courier", *List(12) { i -> "${i + 1}. ${NAMES[i % NAMES.size]}" to strip.map { it.named("$i") } }.toTypedArray())
        val book = samplePages("First wind")
        source.put("Kite Season", *List(3) { i -> "${i + 1}. ${listOf("First", "Second", "Third")[i]} wind" to book.map { it.named("$i") } }.toTypedArray())
        phone.size(360, 800)
    }

    @After
    fun tearDown() {
        phone.close()
        source.close()
    }

    private suspend fun take(title: String, keep: Keep = Keep.ALL): Long = graph.downloads.take(graph.downloads.look(source.search(title).items.single()), keep, newToo = true)
    private suspend fun until(what: suspend () -> Boolean) = withTimeout(60_000) { while (!what()) delay(20) }
    private fun chapter(title: String, number: Int): Chapter = phone.chapters(title)[number - 1]
    private fun state(title: String, number: Int): State = chapter(title, number).state

    /** The first chapter comes up to this page, and then nothing more of it. Nobody has it open, so the first pages come first. */
    private suspend fun comeUpTo(title: String, pages: Int) {
        source.letThrough(title, 1, pages)
        val first = chapter(title, 1)
        graph.downloads.get(first.seriesId, listOf(first))
        until { here(title, 1) == pages }
    }
    private fun here(title: String, number: Int): Int = graph.downloads.status.value[chapter(title, number).download!!]?.done ?: 0

    private fun down(times: Int = 1) = repeat(times) { phone.key(KeyEvent.KEYCODE_PAGE_DOWN) }

    /** All of what is below the last page. One more press would open the next chapter. */
    private fun toEnd() {
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        down()
    }

    /** The page that waits for the first one. What it says about that depends on how fast the source hangs up. */
    private fun waitsForFirst() = phone.sees("The first page is coming") || phone.sees("No internet right now")

    @Test
    fun `the first pages can be read while the others come`() = test {
        source.most = 0
        val id = take("lantern")
        phone.start()
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Read chapter 1")
        phone.settle()
        until {
            phone.settle(1)
            waitsForFirst()
        }
        phone.shoot("arriving-none")

        source.letThrough("The Lantern Courier", 1, pages = 3)
        until { here("The Lantern Courier", 1) >= 2 }
        phone.settle()
        assertWithMessage("the first page took the place of the panel").that(waitsForFirst()).isFalse()
        phone.waitFor(" percent")
        phone.shoot("arriving-first")
        until {
            down()
            phone.sees("is coming")
        }
        down(3)
        phone.shoot("arriving-panel")
        assertWithMessage("nobody has read to its end").that(phone.progress("The Lantern Courier", 0)?.finished ?: false).isFalse()

        source.most = Int.MAX_VALUE
        until { state("The Lantern Courier", 1) == State.READY }
        until {
            down()
            phone.sees("The bridge is out")
        }
        assertThat(phone.sees("is coming")).isFalse()
        until {
            down()
            phone.progress("The Lantern Courier", 0)?.finished == true
        }
        assertThat(id).isGreaterThan(0)
    }

    /** A strip without a screen: 100 wide and 150 high, with pages of 200 and panels of 300. */
    private class Strip(scope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined)) {
        val chapter = LoadedChapter(Chapter(id = 1, seriesId = 1, position = 0, kind = Kind.DOWNLOAD, place = "yomu:a/b/c", fileName = "c", key = "1", addedAt = 0))
        val state = StripState(scope, exponentialDecay(), panelHeight = 300, dp = 1f).apply { resize(IntSize(100, 150), 100) }
        private val file = object : PageFile {
            override val name = "1.jpg"
            override fun read() = ByteArray(0)
            override fun head(count: Int) = ByteArray(0)
        }

        /** Something can happen [meanwhile], between a look at the phone and what comes of it. */
        fun arrive(count: Int, late: Set<Int> = emptySet(), total: Int = 6, meanwhile: () -> Unit = {}) {
            val now = Arriving(List(count) { if (it in late) Slot.Missing(it + 1) else Slot.File(it + 1, file) }, late, total)
            val notes = chapter.newIn(now).associateWith { PageNote(ImageSize(100, 200).takeIf { _ -> it !in late }) }
            meanwhile()
            chapter.arrived(now, notes)
        }

        /** The upper part of this page is here. */
        fun begin(page: Int) = chapter.begun(page, ImageSize(100, 200), file)

        fun parts() = chapter.pages.map { Part.OfPage(it) } + if (chapter.isArriving) Part.Arriving(chapter) else Part.End(chapter)
    }

    @Test
    fun `somebody who comes back stays where they are when more pages come`() = with(Strip()) {
        arrive(3)
        state.show(parts())
        state.goTo(chapter, Place(2, 0.5))
        val before = state.offset
        assertThat(state.pageInView()?.number).isEqualTo(3)
        for (count in 4..6) {
            arrive(count)
            state.show(parts())
            assertWithMessage("with $count pages").that(state.offset).isEqualTo(before)
        }
    }

    @Test
    fun `a first page that comes late, together with the chapter before, moves nothing`() = with(Strip()) {
        arrive(6, late = setOf(0))
        state.show(parts())
        state.scrollNow(750f)
        val before = state.top(3)
        val above = Strip().apply { arrive(6) }.chapter
        arrive(6)
        state.show(partsOf(listOf(above, chapter), flow = true))
        assertThat(state.top(7 + 3)).isEqualTo(before)
    }

    @Test
    fun `whoever waits for a page waits at the same place when the chapter before comes in above`() = with(Strip()) {
        arrive(1)
        state.show(parts())
        state.goTo(chapter, Place(4, 0.5))
        state.scrollNow(100f)
        val above = Strip().apply { arrive(6) }.chapter
        state.show(partsOf(listOf(above, chapter), flow = true))
        assertThat(state.awaited).isEqualTo(4)
        assertThat(state.top(state.parts.lastIndex)).isEqualTo(-100f)
        arrive(5)
        state.show(partsOf(listOf(above, chapter), flow = true))
        assertThat(state.awaited).isNull()
        assertThat(state.pageInView()?.number).isEqualTo(5)
    }

    @Test
    fun `the place somebody comes back to is taken as soon as its page is there`() = with(Strip()) {
        arrive(2)
        state.show(parts())
        state.goTo(chapter, Place(3, 0.5))
        assertThat(state.isShortOfPlace).isTrue()
        arrive(3)
        state.show(parts())
        assertThat(state.isShortOfPlace).isTrue()
        arrive(5)
        state.show(parts())
        assertThat(state.isShortOfPlace).isFalse()
        assertThat(state.pageInView()?.number).isEqualTo(4)
    }

    @Test
    fun `whoever comes back to a page that isn't here yet sees that it is coming, until they move away`() = with(Strip()) {
        arrive(1)
        state.show(parts())
        state.goTo(chapter, Place(4, 0.5))
        // What says so is as high as the screen.
        state.measured(state.parts.last(), 150)
        for (count in 1..3) {
            arrive(count)
            state.show(parts())
            assertWithMessage("with $count pages").that(state.top(count)).isEqualTo(0f)
            assertThat(state.awaited).isEqualTo(4)
        }
        // There is nothing below it, so a finger that pulls it up has moved nothing.
        state.touch()
        state.drag(Offset(0f, -50f))
        assertThat(state.awaited).isEqualTo(4)
        // Neither has a key that is held, a mouse wheel or two quick taps.
        state.scrollNow(50f)
        state.zoomBy(2f, Offset(50f, 50f))
        assertThat(state.awaited).isEqualTo(4)
        assertThat(state.zoom).isEqualTo(1f)
        assertThat(state.awaitedPlace).isEqualTo(Place(4, 0.5))
        state.drag(Offset(0f, 200f))
        assertThat(state.awaited).isNull()
        arrive(5)
        state.show(parts())
        assertThat(state.pageInView()?.number).isEqualTo(3)
    }

    @Test
    fun `a panel that is higher than the screen can be read to its end while somebody waits`() = with(Strip()) {
        arrive(1)
        state.show(parts())
        state.goTo(chapter, Place(4, 0.5))
        state.scrollNow(100f)
        assertThat(state.top(1)).isEqualTo(-100f)
        arrive(2)
        state.show(parts())
        assertWithMessage("what is under the finger stays there").that(state.top(2)).isEqualTo(-100f)
        state.scrollNow(-100f)
        assertThat(state.awaited).isEqualTo(4)
        state.scrollNow(-1f)
        assertThat(state.awaited).isNull()
    }

    @Test
    fun `a step down on that panel ends there, also if another page comes while it moves`() = test {
        val clock = BroadcastFrameClock()
        with(Strip(this + clock + Dispatchers.Unconfined)) {
            arrive(1)
            state.show(parts())
            state.goTo(chapter, Place(4, 0.5))
            state.step(0.8f)
            clock.sendFrame(0)
            clock.sendFrame(50_000_000)
            arrive(2)
            state.show(parts())
            for (i in 1..100) clock.sendFrame(50_000_000 + i * 20_000_000L)
            assertThat(state.awaited).isEqualTo(4)
            assertWithMessage("all of the panel").that(state.top(2)).isWithin(1f).of(-150f)
        }
    }

    @Test
    fun `whoever comes back to a chapter that has fewer pages now waits for the last one`() = with(Strip()) {
        arrive(2)
        state.show(parts())
        state.goTo(chapter, Place(44, 0.3))
        assertThat(state.awaited).isEqualTo(5)
        assertThat(state.partOf(chapter)).isWithin(0.001).of(5.3 / 6)
        arrive(6)
        state.show(parts())
        assertThat(state.awaited).isNull()
        assertThat(state.pageInView()?.number).isEqualTo(6)
    }

    @Test
    fun `the page that comes begins on the screen, also if the phone was turned while somebody waited for it`() = with(Strip()) {
        arrive(3)
        state.show(parts())
        state.scrollNow(2000f)
        state.resize(IntSize(300, 100), 300)
        assertThat(state.offset).isEqualTo(2000.0)
        arrive(4)
        state.show(parts())
        assertThat(state.offset).isEqualTo(2000.0)
        assertThat(state.pageInView()?.number).isEqualTo(4)
    }

    @Test
    fun `a page that somebody jumped to before it was here begins at the top of the screen`() = with(Strip()) {
        arrive(2)
        state.show(parts())
        state.goTo(chapter, Place(3, 0.0), isTop = true)
        assertThat(state.awaited).isEqualTo(3)
        assertThat(state.awaitedTiles()).isEmpty()
        arrive(4)
        assertWithMessage("its picture is read first").that(state.awaitedTiles().map { it.page.number }.distinct()).containsExactly(4)
        assertThat(state.awaited).isEqualTo(3)
        for (count in 4..6) {
            arrive(count)
            state.show(parts())
            assertWithMessage("with $count pages").that(state.top(3)).isEqualTo(0f)
        }
        assertThat(state.awaited).isNull()
    }

    @Test
    fun `the first page can be the late one`() = with(Strip()) {
        arrive(6, late = setOf(0))
        state.show(parts())
        state.goTo(chapter, Place.Start)
        state.scrollNow(750f)
        assertThat(state.pageInView()?.number).isEqualTo(4)
        val top = state.top(3)
        arrive(6)
        state.show(parts())
        assertThat(state.pageInView()?.number).isEqualTo(4)
        assertThat(state.top(3)).isEqualTo(top)
    }

    @Test
    fun `a late page begins where its card began, and only the whole chapter has an end`() = with(Strip()) {
        arrive(6, late = setOf(1))
        state.show(parts())
        state.goTo(chapter, Place.Start)
        state.scrollNow(2000f)
        assertWithMessage("page 2 is still missing").that(state.hasSeenEnd(chapter)).isFalse()
        state.scrollNow(-2000f)
        // The card is from 200 to 500, and its middle is in the middle of the screen.
        state.scrollNow(275f)
        assertThat(state.top(1)).isEqualTo(-75f)
        arrive(6)
        state.show(parts())
        assertThat(state.top(1)).isEqualTo(-75f)
        state.scrollNow(2000f)
        assertThat(state.hasSeenEnd(chapter)).isTrue()
    }

    @Test
    fun `a page that comes takes the place where it was announced, and nothing jumps`() = with(Strip()) {
        arrive(2)
        state.show(parts())
        state.goTo(chapter, Place.Start)
        assertThat(state.layout.height).isEqualTo(700)
        // The announcement of page 3 begins 40 above the middle of the screen.
        state.scrollNow(400f - 75f + 40f)
        val before = state.offset
        arrive(4)
        state.show(parts())
        assertThat(state.offset).isEqualTo(before)
        assertThat(state.pageInView()?.number).isEqualTo(3)
        assertThat(state.top(2)).isEqualTo(35f)

        // Page 5 is late, and page 6 doesn't wait for it.
        arrive(6, late = setOf(4))
        state.show(parts())
        assertThat(state.offset).isEqualTo(before)
        assertThat(chapter.isArriving).isTrue()
        assertThat(chapter.pages[4].isLate).isTrue()
        val kept = chapter.pages[3]
        arrive(6)
        state.show(parts())
        assertThat(chapter.isArriving).isFalse()
        assertThat(chapter.pages[4].isLate).isFalse()
        assertThat(chapter.pages[3]).isSameInstanceAs(kept)
        assertThat(state.offset).isEqualTo(before)
    }

    @Test
    fun `whoever has jumped ahead reads there, and one card stands for all that is passed over`() = with(Strip()) {
        arrive(2, total = 12)
        state.show(parts())
        state.goTo(chapter, Place(7, 0.0), isTop = true)
        assertThat(state.awaited).isEqualTo(7)
        // Page 8 and the one after it are here, and pages 3 to 7 come last.
        arrive(9, late = setOf(2, 3, 4, 5, 6), total = 12)
        state.show(parts())
        assertThat(state.awaited).isNull()
        assertThat(state.top(7)).isEqualTo(0f)
        assertThat(state.layout.height).isEqualTo(2 * 200 + 300 + 2 * 200 + 300)
        assertThat(state.partOf(chapter)).isWithin(0.05).of(7 / 12.0)
        assertWithMessage("up to the card and back").that(state.pageInView()?.number).isEqualTo(8)
        val before = state.offset
        state.scrollNow(-200f)
        assertThat(state.pageInView()?.number).isEqualTo(3)
        assertThat(state.partOf(chapter)).isWithin(0.1).of(2 / 12.0)
        state.goTo(chapter, 7 / 12.0 / chapter.here)
        assertWithMessage("where the slider says").that(state.place()?.second?.page).isEqualTo(7)
        state.scrollNow((before - state.offset).toFloat())

        // They take their places above, and nothing on the screen moves.
        for (left in listOf(setOf(3, 4, 5, 6), setOf(4, 5, 6), setOf(6), emptySet())) {
            val top = state.top(7)
            arrive(9, late = left, total = 12)
            state.show(parts())
            assertWithMessage("without $left").that(state.top(7)).isEqualTo(top)
        }
    }

    @Test
    fun `whoever jumps to a page that was passed over waits for it at its card, and reads on past it`() = with(Strip()) {
        arrive(9, late = setOf(2, 3, 4, 5, 6), total = 12)
        state.show(parts())
        state.goTo(chapter, Place(4, 0.0), isTop = true)
        assertThat(state.awaited).isEqualTo(4)
        assertWithMessage("the card of pages 3 to 7").that(state.top(2)).isEqualTo(0f)
        state.scrollNow(40f)
        assertThat(state.awaited).isEqualTo(4)
        arrive(9, late = setOf(2, 3, 5, 6), total = 12)
        state.show(parts())
        assertThat(state.awaited).isNull()
        assertThat(state.top(4)).isEqualTo(0f)

        state.goTo(chapter, Place(5, 0.0), isTop = true)
        assertThat(state.awaited).isEqualTo(5)
        state.scrollNow(260f)
        assertWithMessage("they have gone on to page 8").that(state.awaited).isNull()
        assertThat(state.pageInView()?.number).isEqualTo(8)
    }

    @Test
    fun `a book turns from the last page that is here to the next one that comes`() = test {
        source.most = 0
        take("kite")
        phone.start()
        phone.tap("Kite Season", first = true)
        phone.tap("Read chapter 1")
        until {
            phone.settle(1)
            waitsForFirst()
        }
        source.letThrough("Kite Season", 1, pages = 5)
        until { here("Kite Season", 1) >= 3 }
        until {
            down()
            phone.sees("is coming")
        }
        down()
        phone.shoot("arriving-book")
        source.most = Int.MAX_VALUE
        until { state("Kite Season", 1) == State.READY }
        phone.settle()
        assertThat(phone.sees("is coming")).isFalse()
        phone.shoot("arriving-book-after")
    }

    @Test
    fun `a chapter that was read and made room for others isn't downloaded again only because Yomu starts`() = test {
        take("kite")
        phone.start()
        until { state("Kite Season", 3) == State.READY }
        val read = chapter("Kite Season", 1)
        graph.library.setRead(phone.series("Kite Season"), listOf(read), read = true)
        graph.downloads.remove(listOf(read))
        until { state("Kite Season", 1) == State.AWAY }
        phone.startAgain(leftOpen = read.id to System.currentTimeMillis())
        phone.waitFor("Continue")
        assertThat(state("Kite Season", 1)).isEqualTo(State.AWAY)

        // One that is on this phone does open.
        phone.startAgain(leftOpen = chapter("Kite Season", 2).id to System.currentTimeMillis())
        phone.waitFor("Page 1 of 8")
    }

    @Test
    fun `a book goes on at the page where it was left, once that page is there`() = test {
        take("kite")
        phone.start()
        until { state("Kite Season", 1) == State.READY }
        val before = chapter("Kite Season", 1)
        graph.library.keepPlace(graph.library.seriesNow(before.seriesId)!!, before, 3, 0.0, 0.6, finished = false)
        graph.downloads.remove(listOf(before))
        until { state("Kite Season", 1) == State.AWAY }
        comeUpTo("Kite Season", pages = 3)
        phone.tap("Kite Season", first = true)
        phone.tap("First wind", first = true)
        phone.settle()
        assertThat(phone.sees("is coming")).isTrue()
        assertWithMessage("nothing is written down before that").that(phone.progress("Kite Season", 0)?.page).isEqualTo(3)
        source.most = Int.MAX_VALUE
        until { state("Kite Season", 1) == State.READY }
        phone.settle()
        until {
            phone.settle(1)
            phone.sees("Page 4 of 8")
        }
        assertThat(phone.progress("Kite Season", 0)?.page).isEqualTo(3)
        down(4)
        until {
            phone.settle(1)
            phone.progress("Kite Season", 0)?.finished == true
        }
    }

    private val courier = "The Lantern Courier"
    /** The next screens of a book are there before they are to be seen, and can say the same. */
    private fun isInSight(text: String) = compose.onAllNodesWithText(text).let { all -> all.fetchSemanticsNodes().indices.any { all[it].isDisplayed() } }

    @Test
    fun `a strip says which page it waits for, and goes on there once that page has come`() = test {
        take("lantern")
        phone.start()
        until { state(courier, 1) == State.READY }
        val before = chapter(courier, 1)
        graph.library.keepPlace(graph.library.seriesNow(before.seriesId)!!, before, 4, 0.3, 0.72, finished = false)
        graph.downloads.remove(listOf(before))
        until { state(courier, 1) == State.AWAY }
        comeUpTo(courier, pages = 2)
        // The server takes its time for that page.
        val fifth = source.series.getValue(courier)[0].id + "/5"
        source.halted[fifth] = 0
        source.letThrough(courier, 1, listOf(1, 2, 5))
        phone.tap(courier, first = true)
        phone.tap("The last letter", first = true)
        phone.settle()
        compose.onNodeWithText("Page 5 is coming").assertIsDisplayed()
        compose.onNodeWithText("Start at page 1").assertIsDisplayed()
        phone.shoot("arriving-strip-back")
        fun top() = compose.onNodeWithText("Page 5 is coming").fetchSemanticsNode().boundsInRoot.top
        val top = top()
        assertWithMessage("nothing moves").that(top()).isEqualTo(top)
        phone.size(320, 640, text = 2f)
        phone.shoot("arriving-strip-back-small-large")
        compose.onNodeWithText("Page 5 is coming").assertIsDisplayed()
        phone.size(360, 800)
        phone.leave()
        assertWithMessage("nothing is written down before that").that(phone.progress(courier, 0)?.page).isEqualTo(4)

        // Whoever looks somewhere else meanwhile finds back to the page they wait for, and not to the last one that is here.
        touchMiddle()
        phone.waitFor("72%, chapter 1")
        compose.onNode(hasContentDescription("Place in the chapter")).performTouchInput {
            down(Offset(width * 0.72f, centerY))
            moveTo(Offset(width * 0.3f, centerY))
            up()
        }
        phone.settle()
        assertThat(isInSight("Page 5 is coming")).isFalse()
        phone.tap("Back to 72%")
        phone.settle()
        compose.onNodeWithText("Page 5 is coming").assertIsDisplayed()
        phone.leave()
        phone.progress(courier, 0)!!.let { assertThat(it.page to it.inPage).isEqualTo(4 to 0.3) }

        // One step of the slider is less than a page here, and leads to another one all the same.
        val slider = compose.onNode(hasContentDescription("Place in the chapter"))
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(0.77f) }
        phone.settle()
        compose.onNodeWithText("Page 6 is coming").assertIsDisplayed()
        phone.tap("Back to 72%")
        phone.settle()
        compose.onNodeWithText("Page 5 is coming").assertIsDisplayed()

        // A part that ends above their place would only be an empty page.
        source.halted[fifth] = source.series.getValue(courier)[0].pages[4].size / 5
        delay(1500)
        phone.settle()
        compose.onNodeWithText("Page 5 is coming").assertIsDisplayed()

        source.halted.clear()
        compose.mainClock.autoAdvance = false
        until {
            compose.mainClock.advanceTimeByFrame()
            assertWithMessage("not for a moment is it another one").that(isInSight("Page 6 is coming")).isFalse()
            !isInSight("Page 5 is coming")
        }
        compose.mainClock.autoAdvance = true
        phone.settle()
        phone.shoot("arriving-strip-back-after")
        assertThat(isInSight("Page 6 is coming")).isFalse()
        phone.leave()
        phone.progress(courier, 0)!!.let {
            assertThat(it.page).isEqualTo(4)
            assertThat(it.inPage).isWithin(0.004).of(0.3)
        }
    }

    @Test
    fun `whoever looks at the first page while theirs is still coming finds back, also from another chapter`() = test {
        take("lantern")
        phone.start()
        until { state(courier, 1) == State.READY && state(courier, 2) == State.READY }
        val before = chapter(courier, 1)
        graph.library.keepPlace(graph.library.seriesNow(before.seriesId)!!, before, 4, 0.3, 0.72, finished = false)
        graph.downloads.remove(listOf(before))
        until { state(courier, 1) == State.AWAY }
        // It is lower than the screen, so the way there is a short one.
        comeUpTo(courier, pages = 1)
        phone.tap(courier, first = true)
        phone.tap("The last letter", first = true)
        phone.settle()
        compose.onNodeWithText("Page 5 is coming").assertIsDisplayed()
        touchMiddle()
        phone.waitFor("72%, chapter 1")
        compose.onNode(hasContentDescription("Place in the chapter")).performTouchInput {
            down(Offset(width * 0.72f, centerY))
            moveTo(Offset(width * 0.1f, centerY))
            up()
        }
        phone.settle()
        compose.onNodeWithText("Back to 72%").assertIsDisplayed()
        phone.leave()
        assertThat(phone.progress(courier, 0)?.page).isEqualTo(0)

        phone.press("Next chapter")
        phone.waitFor("Back to chapter 1, 72%")
        phone.tap("Back to chapter 1, 72%")
        phone.waitFor("Page 5 is coming")
        phone.leave()
        phone.progress(courier, 0)!!.let { assertThat(it.page to it.inPage).isEqualTo(4 to 0.3) }
    }

    private fun touchMiddle() = compose.onRoot().performTouchInput {
        down(center)
        up()
    }

    @Test
    fun `the slider leads to a page that isn't here yet, and there the strip waits for it`() = test {
        source.letThrough(courier, 1, pages = 3)
        take("lantern")
        phone.start()
        until { here(courier, 1) == 3 }
        phone.tap(courier, first = true)
        phone.tap("Read the 3 pages now")
        down()
        phone.leave()
        val before = phone.progress(courier, 0)!!
        touchMiddle()
        phone.waitFor("Reading settings")
        val slider = compose.onNode(hasContentDescription("Place in the chapter"))
        slider.performTouchInput {
            down(Offset(width * 0.2f, centerY))
            moveTo(Offset(width * 0.75f, centerY))
        }
        phone.settle()
        compose.onNodeWithText("Page 5 is coming").assertIsDisplayed()
        phone.shoot("arriving-strip-slider")
        slider.performTouchInput { up() }
        phone.settle()
        compose.onNodeWithText("Page 5 is coming").assertIsDisplayed()
        phone.shoot("arriving-strip-slider-after")
        phone.size(320, 640, text = 2f)
        phone.shoot("arriving-strip-slider-small-large")
        phone.size(360, 800)
        source.most = Int.MAX_VALUE
        until { state(courier, 1) == State.READY }
        phone.settle(12)
        assertThat(phone.sees("Page 5 is coming")).isFalse()
        phone.shoot("arriving-strip-slider-came")
        phone.leave()
        assertThat(phone.progress(courier, 0)!!.page).isAtLeast(4)
        // They have only landed there now, so nothing of that is read yet.
        assertThat(phone.progress(courier, 0)!!.finished).isFalse()
        val back = "Back to ${Math.round(before.part * 100)}%"
        compose.onNodeWithText(back).assertIsDisplayed()
        phone.tap(back)
        phone.leave()
        phone.progress(courier, 0)!!.let {
            assertThat(it.page).isEqualTo(before.page)
            assertThat(it.inPage).isWithin(0.004).of(before.inPage)
        }
    }

    @Test
    fun `what has begun keeps its place when an older look at the phone says that it isn't here`() = with(Strip()) {
        arrive(2)
        arrive(5, late = setOf(2)) { begin(2) }
        assertThat(chapter.pages.map { it.isPart }).containsExactly(false, false, true, false, false).inOrder()
        assertThat(chapter.pages[2].isMissing).isFalse()
        arrive(6)
        assertThat(chapter.pages.none { it.isPart || it.isLate || it.isMissing }).isTrue()
        assertThat(chapter.isArriving).isFalse()
    }

    /** A long chapter of which three pages are here, in the reader. */
    private suspend fun openLongWay(count: Int = 24) {
        val pages = samplePages("The last letter")
        source.put("The Long Way", "1. One" to List(count) { pages[it % pages.size].named("page $it") })
        source.letThrough("The Long Way", 1, pages = 3)
        take("long way")
        phone.start()
        until { here("The Long Way", 1) == 3 }
        phone.tap("The Long Way", first = true)
        phone.tap("Read the 3 pages now")
        down()
    }

    @Test
    fun `whoever has jumped to the end still finds back after all that was passed over has come in above`() = test {
        openLongWay()
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        phone.settle()
        compose.onNodeWithText("Page 24 is coming").assertIsDisplayed()
        source.letThrough("The Long Way", 1, listOf(1, 2, 3, 24))
        until {
            phone.settle(1)
            !phone.sees("Page 24 is coming")
        }
        source.most = Int.MAX_VALUE
        until { state("The Long Way", 1) == State.READY }
        phone.settle(12)
        phone.leave()
        // The way back is with the controls.
        touchMiddle()
        phone.waitFor("Reading settings")
        assertWithMessage("nobody has moved").that(phone.sees("Back to ")).isTrue()
        assertWithMessage("they have only had a look at the end").that(phone.progress("The Long Way", 0)?.finished ?: false).isFalse()
        phone.shoot("arriving-end-back")
    }

    @Test
    fun `whoever jumps ahead in a book before that page is here finds back too`() = test {
        source.letThrough("Kite Season", 1, pages = 3)
        take("kite")
        phone.start()
        until { here("Kite Season", 1) == 3 }
        phone.tap("Kite Season", first = true)
        phone.tap("Read the 3 pages now")
        phone.settle()
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        phone.settle()
        compose.onNodeWithText("Page 8 is coming").assertIsDisplayed()
        touchMiddle()
        phone.waitFor("Reading settings")
        assertThat(phone.sees("Back to page 1")).isTrue()
        source.most = Int.MAX_VALUE
        until { state("Kite Season", 1) == State.READY }
        phone.settle(12)
        phone.leave()
        assertWithMessage("they have only had a look at the end").that(phone.progress("Kite Season", 0)?.finished ?: false).isFalse()
        phone.tap("Back to page 1")
        phone.leave()
        assertThat(phone.progress("Kite Season", 0)!!.page).isEqualTo(0)
    }

    /** A long chapter of which the first page is here and this part of the second one, in the reader. */
    private suspend fun openBegun(part: Int): String {
        val pages = samplePages("The last letter")
        source.put("The Long Way", "1. One" to List(24) { pages[if (it == 1) 5 else it % 5].named("page $it") })
        val chapter = source.series.getValue("The Long Way")[0]
        source.halted["${chapter.id}/2"] = chapter.pages[1].size / part
        for (later in 3..24) source.halted["${chapter.id}/$later"] = 0
        val id = take("long way")
        graph.library.chooseShape(id, Shape.STRIP)
        phone.start()
        until { here("The Long Way", 1) == 1 }
        phone.tap("The Long Way", first = true)
        phone.tap("Read the page now")
        return chapter.id
    }

    /** Jumps to page 19, which isn't here, and back again. */
    private suspend fun lookAhead(chapter: String) {
        phone.settle()
        touchMiddle()
        phone.waitFor("Reading settings")
        compose.onNode(hasContentDescription("Place in the chapter")).performSemanticsAction(SemanticsActions.SetProgress) { it(0.77f) }
        until { "$chapter/19" in source.asked }
        phone.tap("Back to ", first = true)
        phone.settle()
    }

    /** The page that is asked for once page 19 is here. */
    private suspend fun afterThat(chapter: String): Int {
        delay(300)
        val asked = source.asked.size
        source.halted.remove("$chapter/19")
        until { source.asked.size > asked }
        return source.asked[asked].substringAfterLast('/').toInt()
    }

    @Test
    fun `whoever comes back from a jump to a page that had begun gets the pages after it first again`() = test {
        val chapter = openBegun(part = 3)
        until { isInSight("The rest of page 2 is coming").also { if (!it) down() } }
        lookAhead(chapter)
        assertThat(isInSight("The rest of page 2 is coming")).isTrue()
        assertThat(afterThat(chapter)).isLessThan(19)
        source.halted.clear()
        until { state("The Long Way", 1) == State.READY }
    }

    @Test
    fun `a strip that moves by itself asks for the page that it waits for`() = test {
        graph.settings.change { it.copy(rollSpeed = 4) }
        val chapter = openBegun(part = 5)
        until {
            phone.settle(1)
            phone.sees("The rest of page 2 is coming")
        }
        lookAhead(chapter)
        phone.press("Reading settings")
        // It comes to rest with that just below the screen.
        fun rest() = compose.onNode(hasText("The rest of page 2 is coming")).fetchSemanticsNode().positionInRoot.y
        val start = rest()
        var at = start
        compose.mainClock.autoAdvance = false
        phone.tap("Start")
        until {
            phone.settle(4)
            val before = at
            at = rest()
            at == before && at < start
        }
        assertThat(isInSight("The rest of page 2 is coming")).isFalse()
        assertThat(afterThat(chapter)).isLessThan(19)
        touchMiddle()
        compose.mainClock.autoAdvance = true
        source.halted.clear()
        until { state("The Long Way", 1) == State.READY }
    }

    @Test
    fun `a page of which only a part is here says that it is coming in a book, and no page after the last one is announced`() = test {
        val pages = samplePages("The last letter")
        source.put("The Long Way", "1. One" to listOf(0, 5).map { pages[it].named("page $it") })
        val chapter = source.series.getValue("The Long Way")[0]
        source.halted["${chapter.id}/2"] = chapter.pages[1].size / 3
        val id = take("long way")
        graph.library.chooseShape(id, Shape.STRIP)
        phone.start()
        until { here("The Long Way", 1) == 1 }
        phone.tap("The Long Way", first = true)
        phone.tap("Read the page now")
        until { isInSight("The rest of page 2 is coming").also { if (!it) down() } }
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        down(2)
        phone.shoot("arriving-part-last")
        assertThat(phone.sees("Page 3 is coming")).isFalse()
        until { isInSight("The rest of page 2 is coming").also { if (!it) phone.key(KeyEvent.KEYCODE_PAGE_UP) } }
        touchMiddle()
        phone.press("Reading settings")
        phone.tap("Page by page")
        phone.closeSheet()
        phone.settle()
        phone.shoot("arriving-part-book")
        assertThat(isInSight("Page 2 is coming")).isTrue()
        source.halted.clear()
        until { state("The Long Way", 1) == State.READY }
        phone.settle(12)
        assertThat(phone.sees("is coming")).isFalse()
        phone.shoot("arriving-part-book-whole")
    }

    @Test
    fun `the page that somebody jumps to comes before those that lie above it`() = test {
        val pages = samplePages("The last letter")
        source.put("The Long Way", "1. One" to List(24) { pages[it % pages.size].named("page $it") })
        source.letThrough("The Long Way", 1, pages = 3)
        take("long way")
        phone.start()
        until { here("The Long Way", 1) == 3 }
        phone.tap("The Long Way", first = true)
        phone.tap("Read the 3 pages now")
        down()
        touchMiddle()
        phone.waitFor("Reading settings")
        val asked = source.asked.size
        compose.onNode(hasContentDescription("Place in the chapter")).performSemanticsAction(SemanticsActions.SetProgress) { it(0.77f) }
        phone.settle()
        phone.shoot("arriving-jump")
        compose.onNodeWithText("Page 19 is coming").assertIsDisplayed()
        val path = source.series.getValue("The Long Way")[0].id
        until { "$path/19" in source.asked.drop(asked) }
        assertWithMessage("it comes next").that(source.asked.drop(asked).none { it.startsWith(path) && it.substringAfterLast('/').toInt() in 6..18 }).isTrue()
        source.letThrough("The Long Way", 1, listOf(1, 2, 3, 19, 20))
        until {
            phone.settle(1)
            !phone.sees("Page 19 is coming")
        }
        phone.settle()
        phone.shoot("arriving-jumped")
        phone.leave()
        assertThat(phone.progress("The Long Way", 0)!!.page).isEqualTo(18)
        // Not far above it is the card for all that was passed over.
        for (press in 1..3) if (!isInSight("Pages 4 to 18 are coming")) {
            phone.key(KeyEvent.KEYCODE_PAGE_UP)
            phone.settle()
        }
        phone.shoot("arriving-jumped-card")
        assertThat(isInSight("Pages 4 to 18 are coming")).isTrue()
        source.most = Int.MAX_VALUE
        until { state("The Long Way", 1) == State.READY }
        phone.settle()
        assertThat(phone.sees("are coming")).isFalse()
    }

    @Test
    fun `a page that is here already shows at once when somebody goes to it, although one before it is missing`() = test {
        source.halted[source.series.getValue(courier)[0].id + "/4"] = 0
        take("lantern")
        phone.start()
        until { here(courier, 1) == 5 }
        phone.tap(courier, first = true)
        phone.tap("Read the 5 pages now")
        phone.settle()
        touchMiddle()
        phone.waitFor("Reading settings")
        compose.onNode(hasContentDescription("Place in the chapter")).performSemanticsAction(SemanticsActions.SetProgress) { it(0.92f) }
        until {
            phone.settle(1)
            !isInSight("Page 6 is coming")
        }
        phone.leave()
        assertThat(here(courier, 1)).isEqualTo(5)
        assertThat(phone.progress(courier, 0)!!.page).isEqualTo(5)
    }

    @Test
    fun `the card for the page that somebody waits for never names another one`() = test {
        val pages = samplePages("The last letter")
        source.put("The Long Way", "1. One" to List(12) { pages[it % pages.size].named("page $it") })
        val path = source.series.getValue("The Long Way")[0].id
        for (late in 3..7) source.refused["$path/$late"] = 503
        take("long way")
        phone.start()
        until { here("The Long Way", 1) == 7 }
        phone.tap("The Long Way", first = true)
        phone.tap("Read the 7 pages now")
        phone.settle()
        touchMiddle()
        phone.waitFor("Reading settings")
        compose.onNode(hasContentDescription("Place in the chapter")).performSemanticsAction(SemanticsActions.SetProgress) { it(0.37f) }
        phone.settle()
        compose.onNodeWithText("Page 5 is coming").assertIsDisplayed()
        source.refused -= "$path/5"
        compose.mainClock.autoAdvance = false
        until {
            compose.mainClock.advanceTimeByFrame()
            assertThat(isInSight("Page 3 is coming")).isFalse()
            !isInSight("Page 5 is coming")
        }
        compose.mainClock.autoAdvance = true
        phone.leave()
        assertThat(phone.progress("The Long Way", 0)!!.page).isEqualTo(4)
    }

    @Test
    fun `turning back to a page of a book that was passed over makes it come next`() = test {
        val pages = samplePages("First wind")
        source.put("The Long Book", "1. One" to List(24) { pages[it % pages.size].named("page $it") })
        source.letThrough("The Long Book", 1, pages = 3)
        take("long book")
        phone.start()
        until { here("The Long Book", 1) == 3 }
        phone.tap("The Long Book", first = true)
        phone.tap("Read the 3 pages now")
        phone.settle()
        touchMiddle()
        phone.waitFor("Reading settings")
        compose.onNode(hasContentDescription("Place in the chapter")).performSemanticsAction(SemanticsActions.SetProgress) { it(0.77f) }
        phone.settle()
        val there = (15..22).first { isInSight("Page $it is coming") }
        source.letThrough("The Long Book", 1, listOf(1, 2, 3, there))
        // In a test the pager moves on whatever thread the page comes from, and that must not be while this one lays something out.
        until { here("The Long Book", 1) == 4 }
        delay(500)
        until {
            phone.settle(1)
            !phone.sees("Page $there is coming")
        }
        phone.settle()
        phone.key(KeyEvent.KEYCODE_PAGE_UP)
        phone.settle()
        assertThat(isInSight("Page ${there - 1} is coming")).isTrue()
        phone.shoot("arriving-book-back")
        val path = source.series.getValue("The Long Book")[0].id
        val asked = source.asked.size
        until { "$path/${there - 1}" in source.asked.drop(asked) }
        // One may have been on its way.
        assertThat(source.asked.drop(asked).takeWhile { it != "$path/${there - 1}" }.count { it.startsWith(path) }).isAtMost(1)
        source.most = Int.MAX_VALUE
        until { state("The Long Book", 1) == State.READY }
        phone.settle()
        assertThat(phone.sees("is coming")).isFalse()
        phone.leave()
        assertThat(phone.progress("The Long Book", 0)!!.page).isEqualTo(there - 2)
    }

    @Test
    fun `a tall page can be read from its top while the rest of it still comes`() = test {
        val pages = samplePages("The last letter")
        source.put("The Long Way", "1. One" to listOf(0, 5, 2, 3, 4).map { pages[it].named("page $it") })
        val chapter = source.series.getValue("The Long Way")[0]
        val path = "${chapter.id}/2"
        val all = chapter.pages[1].size
        source.halted[path] = all / 3
        for (later in 3..5) source.halted["${chapter.id}/$later"] = 0
        val id = take("long way")
        graph.library.chooseShape(id, Shape.STRIP)
        phone.start()
        until { here("The Long Way", 1) == 1 }
        phone.tap("The Long Way", first = true)
        phone.tap("Read the page now")
        until {
            phone.settle(1)
            phone.sees("The rest of page 2 is coming")
        }
        phone.shoot("arriving-part-far")
        fun top(words: String) = compose.onNode(hasText(words)).fetchSemanticsNode().positionInRoot.y
        val left = { top("The rest of page 2 is coming") }
        until { isInSight("The rest of page 2 is coming").also { if (!it) down() } }
        phone.settle()
        phone.shoot("arriving-part")
        assertWithMessage("it begins where the picture ends, about a third down").that(top("Page 3 is coming") - left()).isGreaterThan(1150f)
        val before = left()
        source.halted[path] = all * 2 / 3
        until {
            phone.settle(1)
            !isInSight("The rest of page 2 is coming") || left() > before + 50
        }
        phone.shoot("arriving-part-more")
        source.halted.clear()
        until { state("The Long Way", 1) == State.READY }
        phone.settle()
        assertThat(phone.sees("The rest of page 2 is coming")).isFalse()
        phone.shoot("arriving-part-whole")
        assertWithMessage("all of it came with one request").that(source.asked.count { it == path }).isEqualTo(1)
    }

    @Test
    fun `a strip that moves by itself waits for a page that is on its way, and not for ever`() = test {
        source.letThrough(courier, 1, pages = 3)
        take("lantern")
        phone.start()
        until { here(courier, 1) == 3 }
        graph.settings.change { it.copy(rollSpeed = 4) }
        phone.tap(courier, first = true)
        phone.tap("Read the 3 pages now")
        until {
            down()
            isInSight("Page 4 is coming")
        }
        touchMiddle()
        phone.press("Reading settings")
        compose.mainClock.autoAdvance = false
        phone.tap("Start")
        phone.settle(20)
        assertThat(isInSight("Page 4 is coming")).isTrue()
        source.letThrough(courier, 1, pages = 4)
        until {
            phone.settle(1)
            isInSight("Page 5 is coming")
        }
        assertWithMessage("nobody has touched it").that(phone.sees("Reading settings")).isFalse()
        phone.settle(20)
        // Nobody is there anymore.
        ShadowSystemClock.advanceBy(Duration.ofMinutes(20))
        compose.mainClock.advanceTimeBy(20 * 60_000L)
        compose.mainClock.autoAdvance = true
        phone.waitFor("Reading settings")
        compose.onNodeWithText("Page 5 is coming").assertIsDisplayed()
    }

    @Test
    fun `whoever waits for a page of a book still waits for it when the phone turns`() = test {
        graph.settings.change { it.copy(twoPages = true) }
        source.letThrough("Kite Season", 1, pages = 5)
        take("kite")
        phone.start()
        until { here("Kite Season", 1) == 5 }
        phone.tap("Kite Season", first = true)
        phone.tap("Read the 5 pages now")
        until {
            down()
            phone.sees("Page 6 is coming")
        }
        // The panel is there before it is on the screen.
        down()
        fun staysAt(words: String) {
            for ((width, height) in listOf(800 to 480, 360 to 800)) {
                phone.size(width, height)
                phone.settle(12)
                compose.onNodeWithText(words).assertIsDisplayed()
            }
        }
        staysAt("Page 6 is coming")
        // Somebody can go further than to the next one.
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        staysAt("Page 8 is coming")
    }

    @Test
    fun `the last page of a book counts when it comes to somebody who waits for it`() = test {
        source.most = 7
        source.refused[source.series.getValue("Kite Season")[0].id + "/8"] = 503
        take("kite")
        phone.start()
        phone.tap("Kite Season", first = true)
        phone.tap("First wind", first = true)
        until { here("Kite Season", 1) == 7 }
        until {
            down()
            phone.sees("Page 8 is coming")
        }
        // The panel is there before it is on the screen.
        down()
        phone.settle()
        assertThat(phone.progress("Kite Season", 0)?.finished ?: false).isFalse()
        source.refused.clear()
        source.most = Int.MAX_VALUE
        graph.downloads.retry(listOf(chapter("Kite Season", 1).download!!))
        until { state("Kite Season", 1) == State.READY }
        until {
            phone.settle(1)
            phone.progress("Kite Season", 0)?.finished == true
        }
    }

    @Test
    fun `a chapter that was read to its end counts once its late page is there`() = test {
        val late = source.series.getValue("The Lantern Courier")[0].id + "/2"
        source.refused[late] = 503
        take("lantern")
        phone.start()
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Read the 5 pages now")
        until {
            down()
            phone.sees("Page 2 is coming")
        }
        down(5)
        phone.settle()
        assertThat(phone.sees("Page 7 is coming")).isFalse()
        assertThat(phone.progress("The Lantern Courier", 0)?.finished ?: false).isFalse()
        source.refused.clear()
        graph.downloads.retry(listOf(chapter("The Lantern Courier", 1).download!!))
        until { state("The Lantern Courier", 1) == State.READY }
        until {
            phone.settle(1)
            phone.progress("The Lantern Courier", 0)?.finished == true
        }
    }

    @Test
    fun `a page that its source no longer had can be asked for again while reading`() = test {
        val lost = source.series.getValue("The Lantern Courier")[0].id + "/2"
        source.refused[lost] = 404
        phone.hardware.second = 1_000
        phone.startInLibrary()
        take("lantern")
        until { state("The Lantern Courier", 1) == State.FLAWED }
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Read chapter 1")
        until {
            down()
            phone.sees("Page 2 is missing")
        }
        phone.shoot("lost-page")
        phone.tap("Try again")
        phone.waitFor("Page 2 is missing")
        source.refused.clear()
        until {
            phone.tapIfSeen("Try again")
            phone.settle(2)
            state("The Lantern Courier", 1) == State.READY
        }
        until {
            phone.settle(2)
            !phone.sees("Page 2 is missing")
        }
        assertThat(phone.sees("Try again")).isFalse()
    }

    @Test
    fun `asking for a lost page on a full phone says so and leaves the reader open`() = test {
        val lost = source.series.getValue("The Lantern Courier")[0].id + "/2"
        source.refused[lost] = 404
        phone.hardware.second = 1_000
        phone.startInLibrary()
        take("lantern")
        until { state("The Lantern Courier", 1) == State.FLAWED }
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Read chapter 1")
        until {
            down()
            phone.sees("Page 2 is missing")
        }
        until { phone.chapters("The Lantern Courier").drop(1).all { it.state == State.READY } }
        phone.isFull(true)
        phone.tap("Try again")
        phone.waitFor("Yomu couldn’t save that")
        assertThat(phone.sees("Page 2 is missing")).isTrue()
        phone.isFull(false)
        source.refused.clear()
        until {
            phone.tapIfSeen("Try again")
            state("The Lantern Courier", 1) == State.READY
        }
    }

    @Test
    fun `a chapter stays open for the reader that has it now`() = test {
        source.most = 0
        take("kite")
        val chapter = phone.chapters("Kite Season")[1]
        fun lane() = graph.downloads.status.value.getValue(chapter.download!!).lane
        graph.downloads.open(chapter, loaded = "first")
        graph.downloads.open(chapter, loaded = "second")
        graph.downloads.close(chapter, loaded = "first")
        graph.downloads.close(chapter, loaded = "first")
        delay(300)
        assertThat(lane()).isEqualTo(yomu.engine.Lane.OPENED)
        graph.downloads.close(chapter, loaded = "second")
        until { lane() == yomu.engine.Lane.NEXT_UP }

        // Closed so fast that the downloader hears of both at the same time.
        repeat(50) { i ->
            val opening = launch(Dispatchers.Default) { graph.downloads.open(chapter, loaded = i) }
            if (i % 2 == 0) delay(1)
            graph.downloads.close(chapter, loaded = i)
            opening.join()
            // In that order nobody could have closed it before it was open.
            graph.downloads.close(chapter, loaded = i)
        }
        until { lane() == yomu.engine.Lane.NEXT_UP }
    }

    @Test
    fun `three pages don't say for good that a strip in short pieces is a book`() = test {
        val pieces = listOf(400, 500, 240, 850, 560, 270, 900, 520).mapIndexed { i, height -> blank(480, height).named("piece $i") }
        source.put("Short Pieces", "1. One" to pieces)
        source.most = 3
        val id = take("short")
        phone.start()
        phone.tap("Short Pieces", first = true)
        phone.tap("One", first = true)
        until { here("Short Pieces", 1) == 3 }
        phone.settle()
        assertWithMessage("nobody knows yet").that(graph.library.seriesNow(id)!!.shape).isNull()
        source.most = Int.MAX_VALUE
        until { state("Short Pieces", 1) == State.READY }
        until { graph.library.seriesNow(id)!!.shape == Shape.STRIP }
    }

    @Test
    fun `a page that a server holds back doesn't hold up the others`() = test {
        val late = source.series.getValue("The Lantern Courier")[0].id + "/2"
        source.refused[late] = 503
        // As long as in the app. A reason that is gone after a moment isn't shown.
        phone.hardware.pause = 60_000
        take("lantern")
        phone.start()
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Read the 5 pages now")
        until {
            down()
            phone.sees("Page 2 is coming")
        }
        until { graph.downloads.status.value[chapter("The Lantern Courier", 1).download!!]?.why == yomu.engine.Why.PAGE_REFUSED }
        phone.shoot("arriving-late")
        source.refused.clear()
        phone.tap("Try again")
        until { state("The Lantern Courier", 1) == State.READY }
        phone.settle()
        assertThat(phone.sees("Page 2 is coming")).isFalse()
    }

    @Test
    fun `the end of a chapter says how far the next one is, and somebody can wait for it`() = test {
        take("kite")
        val offer = graph.downloads.look(source.search("lantern").items.single())
        val id = graph.downloads.begin(offer, setOf(offer.list.chapters.first().key), choice = null).series
        phone.start()
        until { state("The Lantern Courier", 1) == State.READY && state("Kite Season", 3) == State.READY }
        // Otherwise the next two come as soon as somebody reads the first one.
        graph.downloads.remove(phone.chapters("The Lantern Courier").drop(1))
        source.speed = 40_000
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Read chapter 1")
        until {
            toEnd()
            phone.sees("The bridge is out")
        }
        phone.waitFor("It isn’t on this phone yet")
        phone.waitFor("Read what’s on this phone")
        phone.shoot("next-away")
        // Nobody has to be told of something that is here in less than a minute.
        val net = phone.hardware.net.value
        // The downloader hears of it a moment later, and what it asks for until then would come all the same.
        source.most = source.asked.size
        phone.hardware.net.value = Net(online = false)
        // Only this one. After a try without internet it would wait until all the others are here.
        graph.downloads.get(id, listOf(chapter("The Lantern Courier", 2)))
        phone.waitFor("Tell me when it’s ready")
        toEnd()
        phone.tap("Tell me when it’s ready")
        source.hold("The Lantern Courier", 2, pages = 2)
        source.most = Int.MAX_VALUE
        phone.hardware.net.value = net
        toEnd()
        until { here("The Lantern Courier", 2) == 2 }
        phone.settle()
        phone.shoot("next-arriving")
        assertThat(phone.sees("Yomu will tell you")).isTrue()

        graph.isSeen.value = false
        val notes = context.getSystemService(NotificationManager::class.java)
        source.speed = 0
        source.letGo()
        graph.background.run {}
        val titles = notes.activeNotifications.map { it.notification.extras.getString(Notification.EXTRA_TITLE) }
        assertThat(titles).contains("The Lantern Courier, chapter 2 is ready")
        assertThat(graph.background.waitedFor.value).isEmpty()
    }

    @Test
    fun `what the reader says about a chapter on its way doesn't change with every gap in the line`() = test {
        source.letThrough("The Lantern Courier", 1, pages = 3)
        take("lantern")
        phone.start()
        until { here("The Lantern Courier", 1) == 3 }
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Read the 3 pages now")
        until {
            down()
            phone.sees("Page 4 is coming")
        }
        phone.hardware.net.value = Net(online = false)
        until { graph.downloads.status.value[chapter("The Lantern Courier", 1).download!!]?.why == Why.NO_CONNECTION }
        phone.settle(1)
        assertThat(phone.sees("internet")).isFalse()
        // It lasts, so it's worth a word.
        phone.waitFor("internet")
    }

    @Test
    fun `a chapter can be read without keeping it, and kept after all`() = test {
        take("lantern", Keep.PICKED)
        phone.start()
        phone.tap(courier, first = true)
        phone.settle()
        compose.onAllNodesWithText("The last letter", substring = true)[0].performTouchInput { longClick() }
        phone.waitFor("1 chosen")
        phone.press("More about this chapter")
        phone.waitFor("Read it without keeping it")
        phone.shoot("passing-sheet")
        phone.tap("Read it without keeping it")
        until { state(courier, 1) == State.READY && state(courier, 2) == State.READY }
        phone.waitFor(" percent")
        assertWithMessage("the next one is here for the same reason").that(graph.downloads.passing.value.left.keys).containsExactly(chapter(courier, 1).id, chapter(courier, 2).id)
        assertThat(state(courier, 3)).isEqualTo(State.AWAY)

        touchMiddle()
        phone.press("Reading settings")
        phone.waitFor("Keep this chapter")
        phone.waitFor("It goes again a few minutes after you close it")
        phone.shoot("passing-settings")
        phone.tap("Keep this chapter")
        phone.waitFor("It stays on this phone")
        until { chapter(courier, 1).id !in graph.downloads.passing.value }
        phone.tap("Keep this chapter")
        phone.waitFor("It goes again a few minutes after you close it")
        until { chapter(courier, 1).id in graph.downloads.passing.value }
        phone.closeSheet()

        // One press too many would open the next chapter.
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        for (press in 1..3) if (!isInSight("Keep chapter 1 on this phone")) down()
        phone.shoot("passing-end")
        phone.tap("Keep chapter 1 on this phone")
        phone.wasSaid("Chapter 1 stays on this phone")
        until { chapter(courier, 1).id !in graph.downloads.passing.value }
        phone.settle()
        assertThat(phone.sees("Keep chapter 1 on this phone")).isFalse()
        graph.downloads.passingStays = 300
        phone.back()
        assertWithMessage("nobody is choosing chapters any more").that(phone.sees("1 chosen")).isFalse()
        until { state(courier, 2) == State.AWAY }
        assertThat(state(courier, 1)).isEqualTo(State.READY)
    }

    @Test
    fun `whoever wants to be told of a chapter that was only to be read keeps it`() = test {
        take("kite", Keep.PICKED)
        phone.start()
        val chapter = chapter("Kite Season", 1)
        source.most = 0
        graph.downloads.letPass(chapter.id)
        graph.downloads.open(chapter, loaded = 1)
        graph.background.tellOf(chapter.id, true)
        until { chapter.id !in graph.downloads.passing.value }
        graph.downloads.close(chapter, loaded = 1)
        source.most = Int.MAX_VALUE
        until { state("Kite Season", 1) == State.READY }
    }

    @Test
    fun `a chapter that is only here to be read stays if somebody downloads others around it`() = test {
        source.put("Salt Tower", *listOf("Salt", "Tide", "Rope", "Bell").mapIndexed { i, name -> "${i + 1}. $name" to samplePages("First wind").map { it.named("$i") } }.toTypedArray())
        for (title in listOf("lantern", "salt")) take(title, Keep.PICKED)
        phone.start()
        val firsts = listOf(chapter(courier, 1), chapter("Salt Tower", 1))
        for (first in firsts) {
            graph.downloads.letPass(first.id)
            graph.downloads.open(first, loaded = 1)
        }
        until { listOf(courier, "Salt Tower").all { state(it, 1) == State.READY } }

        // "How many chapters?" counts from the first one that isn't read, and that is this one.
        phone.tap(courier, first = true)
        phone.press("Choose how many chapters to download")
        phone.tap("Download 1 chapter")
        until { firsts[0].id !in graph.downloads.passing.value }
        phone.back()

        // And in the list it was chosen together with the next one.
        phone.tap("Salt Tower", first = true)
        phone.waitFor("Chapter 1, on this phone for now")
        phone.settle()
        phone.shoot("passing-row")
        compose.onAllNodesWithText("Salt")[0].performTouchInput { longClick() }
        phone.waitFor("1 chosen")
        phone.tap("Tide", first = true)
        phone.waitFor("2 chosen")
        assertThat(firsts[1].id in graph.downloads.passing.value).isTrue()
        phone.tap("Download 1")
        until { firsts[1].id !in graph.downloads.passing.value }
        graph.downloads.passingStays = 100
        for (first in firsts) graph.downloads.close(first, loaded = 1)
        until { state("Salt Tower", 2) == State.READY }
        delay(500)
        assertThat(listOf(state(courier, 1), state("Salt Tower", 1))).containsExactly(State.READY, State.READY)
    }

    @Test
    fun `whoever gets the next chapters at the end of one also keeps the one that has come in below`() = test {
        source.put("Salt Tower", *List(5) { i -> "${i + 1}. Wind ${i + 1}" to samplePages("The last letter").map { it.named("$i") } }.toTypedArray())
        // Nothing of the second one, before somebody is at the end of the first.
        source.letThrough("Salt Tower", 1, pages = 50)
        val id = take("salt", Keep.PICKED)
        graph.library.chooseShape(id, Shape.STRIP)
        graph.settings.change { it.copy(keepsOpened = false, flow = true) }
        phone.start()
        phone.tap("Salt Tower", first = true)
        phone.tap("Read chapter 1")
        until { state("Salt Tower", 1) == State.READY }
        phone.settle()
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        down()
        source.most = Int.MAX_VALUE
        until { state("Salt Tower", 2) == State.READY }
        phone.settle(12)
        phone.shoot("passing-next-below")
        phone.tap("Get the next 3", first = true)
        until { chapter("Salt Tower", 2).id !in graph.downloads.passing.value }
        assertWithMessage("nothing was said about this one").that(chapter("Salt Tower", 1).id in graph.downloads.passing.value).isTrue()
        until { (3..5).all { state("Salt Tower", it) == State.READY } }
    }

    @Test
    fun `whoever keeps no chapter they open can go on reading all the same`() = test {
        take("kite", Keep.PICKED)
        phone.start()
        graph.settings.change { it.copy(keepsOpened = false) }
        phone.tap("Kite Season", first = true)
        phone.tap("Read chapter 1")
        until { state("Kite Season", 1) == State.READY && state("Kite Season", 2) == State.READY }
        assertThat(graph.downloads.passing.value.left).hasSize(2)
        assertWithMessage("it is written down").that(Settings(context).prefs.value.keepsOpened).isFalse()
        graph.downloads.passingStays = 300
        phone.waitFor("Page 1 of 8")
        delay(900)
        assertWithMessage("not under somebody's eyes").that(state("Kite Season", 1)).isEqualTo(State.READY)
        phone.back()
        until { (1..2).all { state("Kite Season", it) == State.AWAY } }
    }

    @Test
    fun `whoever keeps nothing they open also keeps nothing of a paused comic that stays ahead otherwise`() = test {
        source.put("Salt Tower", *List(3) { i -> "${i + 1}. Wind ${i + 1}" to samplePages("The last letter").map { it.named("$i") } }.toTypedArray())
        source.most = 0
        val id = take("salt", Keep.NEXT)
        graph.library.chooseShape(id, Shape.STRIP)
        phone.start()
        graph.downloads.aim(id, Aim.PAUSED)
        source.most = Int.MAX_VALUE
        graph.settings.change { it.copy(keepsOpened = false) }
        phone.tap("Salt Tower", first = true)
        phone.tap("Read chapter 1")
        until { state("Salt Tower", 1) == State.READY }
        assertThat(graph.downloads.passing.value.left.keys).containsExactly(chapter("Salt Tower", 1).id)
        until {
            toEnd()
            phone.sees("Read chapter 2")
        }
        phone.tap("Read chapter 2")
        until { state("Salt Tower", 2) == State.READY }
        assertThat(chapter("Salt Tower", 2).id in graph.downloads.passing.value).isTrue()
        graph.downloads.passingStays = 200
        phone.back()
        until { (1..2).all { state("Salt Tower", it) == State.AWAY } }
        assertWithMessage("nobody has removed the second one").that(chapter("Salt Tower", 2).dropped).isFalse()
    }

    @Test
    fun `how long somebody waits for the next chapter counts from when they asked for it`() = test {
        val offer = graph.downloads.look(source.search("lantern").items.single())
        graph.downloads.begin(offer, setOf(offer.list.chapters.first().key), choice = null)
        phone.start()
        until { state("The Lantern Courier", 1) == State.READY }
        // Otherwise the next two come as soon as somebody reads the first one.
        graph.downloads.remove(phone.chapters("The Lantern Courier").drop(1))
        source.hold("The Lantern Courier", 2, pages = 0)
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Read chapter 1")
        phone.waitFor(" percent")
        // Somebody reads it for a minute.
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
        until {
            toEnd()
            phone.sees("Download and read it")
        }
        phone.tap("Download and read it")
        phone.waitFor("The first page is coming")
        assertThat(phone.sees("Still waiting for the first page")).isFalse()
        assertThat(phone.sees("Tell me when it’s ready")).isFalse()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(8))
        compose.mainClock.advanceTimeBy(8000)
        phone.waitFor("Still waiting for the first page. The connection is slow.")
    }

    @Test
    fun `only on Wi-Fi holds for a chapter that was opened too`() = test {
        take("kite")
        phone.start()
        until { state("Kite Season", 3) == State.READY }
        phone.hardware.net.value = Net(online = true, metered = true, wifi = false)
        take("lantern")
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Read chapter 1")
        phone.waitFor("This chapter waits for Wi-Fi.")
        assertThat(phone.sees("Read what’s on this phone")).isTrue()
        assertThat(source.asked.none { it.startsWith("the-lantern") }).isTrue()
        phone.shoot("arriving-wifi")
        phone.tap("Use mobile data once")
        until { here("The Lantern Courier", 1) == 6 }
        delay(300)
        assertWithMessage("the yes was for this chapter, and the others go on waiting").that(source.asked.filter { it.startsWith("the-lantern") && !it.startsWith("the-lantern-courier-1.") }).isEmpty()
        // It doesn't change under a finger that was there a moment ago.
        phone.tap("pages now", first = true)
        phone.waitFor(" percent")
    }

    @Test
    fun `the chapters after the open one come before all others`() = test {
        source.most = 0
        take("kite")
        take("lantern")
        phone.start()
        // It is the next one to read. Any other counts only after a while.
        for (chapter in 0..1) phone.read("The Lantern Courier", chapter, 0, 1.0, finished = true)
        phone.tap("The Lantern Courier", first = true)
        phone.tap("The wrong address", first = true)
        until { graph.downloads.status.value[chapter("The Lantern Courier", 3).download!!]?.lane == yomu.engine.Lane.OPENED }
        until { graph.downloads.status.value[chapter("The Lantern Courier", 5).download!!]?.lane == yomu.engine.Lane.NEXT_UP }
        assertThat(graph.downloads.status.value[chapter("The Lantern Courier", 6).download!!]?.lane).isEqualTo(yomu.engine.Lane.BULK)
        val before = source.asked.size
        source.most = Int.MAX_VALUE
        until { state("The Lantern Courier", 3) == State.READY }
        until { state("The Lantern Courier", 5) == State.READY }
        // Whatever comes after the last page of chapter 5 may be anything. One page may have been on its way already.
        val asked = source.asked.drop(before).map { it.substringBefore('/') }
        val order = asked.take(asked.indexOfLast { "courier-5" in it } + 1).distinct()
        assertThat(order.filter { "courier" in it }).hasSize(3)
        assertThat(order.filter { "courier" !in it }.size).isAtMost(1)
        phone.back()
        until { state("Kite Season", 3) == State.READY }
        until { graph.library.unchecked.first() == 0 }
    }

    /** The next chapter comes as slowly as a test wants, and somebody is at the end of this one. */
    private suspend fun readToEnd() {
        graph.settings.change { it.copy(flow = true) }
        source.letThrough(courier, 1, pages = 6)
        take("lantern")
        phone.start()
        until { state(courier, 1) == State.READY }
        phone.tap(courier, first = true)
        phone.tap("Read chapter 1")
        phone.waitFor(" percent")
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        // The panel is in sight. It gets higher and lower with what the downloader says, so the middle of the screen is on the last page.
        phone.scroll(600f)
    }

    @Test
    fun `in one endless strip a chapter that is still coming comes in with its first page, and nothing on the screen moves`() = test {
        readToEnd()
        phone.waitFor("Go to chapter 2")
        val (above, below) = phone.above() to phone.below()
        fun lane() = graph.downloads.status.value[chapter(courier, 2).download!!]?.lane
        for (count in 1..4) {
            source.letThrough(courier, 2, pages = count)
            until { here(courier, 2) == count }
            until {
                phone.settle(1)
                phone.below() > below + count * 1000
            }
            assertWithMessage("with $count pages").that(phone.above()).isEqualTo(above)
        }
        assertWithMessage("nobody has asked for it yet").that(lane()).isNotEqualTo(yomu.engine.Lane.OPENED)
        phone.shoot("reader-end-joined")
        until {
            phone.scroll(1000f)
            phone.sees(", chapter 2")
        }
        phone.shoot("reader-joined-arriving")
        until { lane() == yomu.engine.Lane.OPENED }
        val there = phone.above()
        source.most = Int.MAX_VALUE
        until { state(courier, 2) == State.READY }
        phone.settle(12)
        // The end of chapter 1 is a line by now, and that is all that has changed above.
        assertThat(phone.above()).isAtMost(there)
        assertThat(phone.sees("is coming")).isFalse()
    }

    @Test
    fun `a chapter whose first page is late doesn't come in without a page`() = test {
        val first = source.series.getValue(courier)[1].id + "/1"
        source.refused[first] = 503
        readToEnd()
        source.letThrough(courier, 2, pages = 3)
        until { here(courier, 2) == 2 }
        val below = phone.below()
        phone.settle(20)
        assertThat(phone.sees("is coming")).isFalse()
        assertThat(phone.below()).isLessThan(below + 1000)
        source.refused.clear()
        graph.downloads.retry(listOf(chapter(courier, 2).download!!))
        until {
            phone.settle(1)
            phone.below() > below + 3000
        }
    }

    @Test
    fun `one endless strip ends where nobody has asked for the next chapter`() = test {
        val offer = graph.downloads.look(source.search("lantern").items.single())
        graph.downloads.begin(offer, setOf(offer.list.chapters.first().key), choice = null)
        graph.settings.change { it.copy(flow = true) }
        phone.start()
        until { state(courier, 1) == State.READY }
        graph.downloads.remove(phone.chapters(courier).drop(1))
        phone.tap(courier, first = true)
        phone.tap("Read chapter 1")
        phone.waitFor(" percent")
        until {
            toEnd()
            phone.sees("Download and read it")
        }
        phone.settle(20)
        assertThat(source.asked.none { "courier-2." in it }).isTrue()
    }

    @Test
    fun `whoever is in a chapter that was taken off the list can get the rest of it`() = test {
        readToEnd()
        source.letThrough(courier, 2, pages = 3)
        until { here(courier, 2) == 3 }
        until {
            phone.scroll(1500f)
            phone.sees("Page 4 is coming") && phone.below() < 1
        }
        graph.downloads.remove(listOf(chapter(courier, 2)))
        phone.waitFor("Page 4 isn’t here")
        phone.shoot("reader-rest-is-gone")
        source.most = Int.MAX_VALUE
        phone.tap("Download the rest")
        until { state(courier, 2) == State.READY }
        until {
            phone.settle(1)
            !phone.sees("Page 4 isn’t here")
        }
    }

    private companion object {
        val NAMES = listOf("The last letter", "The bridge is out", "The wrong address", "Rain at the depot")
    }
}
