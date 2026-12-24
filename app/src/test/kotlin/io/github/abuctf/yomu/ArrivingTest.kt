package io.github.abuctf.yomu

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.view.KeyEvent
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Arriving
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.PageFile
import io.github.abuctf.yomu.data.PageNote
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.reader.LoadedChapter
import io.github.abuctf.yomu.reader.Part
import io.github.abuctf.yomu.reader.StripState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import yomu.comic.ImageSize
import yomu.comic.Place
import yomu.comic.Slot
import yomu.engine.Net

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
        source.put("Kite Season", *List(3) { i -> "${i + 1}. Wind ${i + 1}" to book.map { it.named("$i") } }.toTypedArray())
        phone.size(360, 800)
    }

    @After
    fun tearDown() {
        phone.close()
        source.close()
    }

    private suspend fun take(title: String, keep: Keep = Keep.ALL): Long = graph.downloads.take(graph.downloads.look(source.search(title).items.single()), keep, newToo = true)
    private suspend fun until(what: suspend () -> Boolean) = withTimeout(20_000) { while (!what()) delay(20) }
    private fun chapter(title: String, number: Int): Chapter = phone.chapters(title)[number - 1]
    private fun state(title: String, number: Int): State = chapter(title, number).state
    private fun here(title: String, number: Int): Int = graph.downloads.status.value[chapter(title, number).download!!]?.done ?: 0

    /** Lets so many more pages through, and then holds the rest back again. */
    private fun letThrough(pages: Int) {
        source.most = source.asked.size + pages
    }

    private fun down(times: Int = 1) = repeat(times) { phone.key(KeyEvent.KEYCODE_PAGE_DOWN) }

    @Test
    fun `the first pages can be read while the others come`() = test {
        source.most = 0
        val id = take("lantern")
        phone.start()
        phone.tap("The Lantern Courier", first = true)
        phone.waitFor("Chapter 1 is on its way")
        phone.tap("Chapter 1 is on its way")
        phone.settle()
        phone.waitFor("Chapter 1 is on its way")
        phone.waitFor("0 of 6 pages are here")
        phone.shoot("arriving-none")

        letThrough(3)
        until { here("The Lantern Courier", 1) >= 2 }
        phone.settle()
        assertWithMessage("the first page took the place of the panel").that(phone.sees("Chapter 1 is on its way")).isFalse()
        assertThat(phone.sees("Page 1 of 6")).isTrue()
        phone.shoot("arriving-first")
        until {
            down()
            phone.sees("is on its way")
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
        assertThat(phone.sees("is on its way")).isFalse()
        until {
            down()
            phone.progress("The Lantern Courier", 0)?.finished == true
        }
        assertThat(id).isGreaterThan(0)
    }

    @Test
    fun `a page that comes takes the place where it was announced, and nothing jumps`() {
        val chapter = LoadedChapter(Chapter(id = 1, seriesId = 1, position = 0, kind = Kind.DOWNLOAD, place = "yomu:a/b/c", fileName = "c", key = "1", addedAt = 0))
        val file = object : PageFile {
            override val name = "1.jpg"
            override fun read() = ByteArray(0)
            override fun head(count: Int) = ByteArray(0)
        }
        fun arrive(count: Int, late: Set<Int> = emptySet(), total: Int = 6) {
            val now = Arriving(List(count) { if (it in late) Slot.Missing(it + 1) else Slot.File(it + 1, file) }, late, total)
            chapter.arrived(now, chapter.newIn(now).associateWith { PageNote(ImageSize(100, 200).takeIf { _ -> it !in late }) })
        }
        fun parts() = chapter.pages.map { Part.OfPage(it) } + if (chapter.isArriving) Part.Arriving(chapter) else Part.End(chapter)
        val state = StripState(CoroutineScope(Dispatchers.Unconfined), exponentialDecay(), panelHeight = 300, pullDistance = 96f)
        arrive(2)
        state.resize(IntSize(100, 150), 100)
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
    fun `a book turns from the last page that is here to the next one that comes`() = test {
        source.most = 0
        take("kite")
        phone.start()
        phone.tap("Kite Season", first = true)
        phone.waitFor("Chapter 1 is on its way")
        phone.tap("Chapter 1 is on its way")
        letThrough(5)
        until { here("Kite Season", 1) >= 3 }
        until {
            down()
            phone.sees("is on its way")
        }
        down()
        phone.shoot("arriving-book")
        source.most = Int.MAX_VALUE
        until { state("Kite Season", 1) == State.READY }
        phone.settle()
        assertThat(phone.sees("is on its way")).isFalse()
        phone.shoot("arriving-book-after")
    }

    @Test
    fun `a page that a server holds back doesn't hold up the others`() = test {
        val late = source.series.getValue("The Lantern Courier")[0].id + "/2"
        source.refused[late] = 503
        take("lantern")
        phone.start()
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Read the 5 pages now")
        until {
            down()
            phone.sees("Page 2 is late")
        }
        until { graph.downloads.status.value[chapter("The Lantern Courier", 1).download!!]?.why == yomu.engine.Why.PAGE_REFUSED }
        phone.shoot("arriving-late")
        source.refused.clear()
        phone.tap("Try now")
        until { state("The Lantern Courier", 1) == State.READY }
        phone.settle()
        assertThat(phone.sees("Page 2 is late")).isFalse()
    }

    @Test
    fun `the end of a chapter says how far the next one is, and somebody can wait for it`() = test {
        take("kite")
        val id = take("lantern")
        phone.start()
        until { state("The Lantern Courier", 1) == State.READY && state("Kite Season", 3) == State.READY }
        graph.downloads.remove(phone.chapters("The Lantern Courier").drop(1))
        until { state("The Lantern Courier", 2) == State.AWAY }
        source.speed = 40_000
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Read chapter 1")
        until {
            down()
            phone.sees("The bridge is out")
        }
        down(4)
        assertThat(phone.sees("It isn’t on this phone yet.")).isTrue()
        assertThat(phone.sees("Ready in other series")).isTrue()
        phone.shoot("next-away")
        graph.downloads.get(id, phone.chapters("The Lantern Courier").drop(1))
        phone.waitFor("Tell me when it’s ready")
        down(4)
        until { here("The Lantern Courier", 2) >= 2 }
        phone.settle()
        phone.shoot("next-arriving")
        phone.tap("Tell me when it’s ready")
        assertThat(phone.sees("Yomu will tell you")).isTrue()

        graph.isSeen.value = false
        val notes = context.getSystemService(NotificationManager::class.java)
        source.speed = 0
        graph.background.run {}
        val titles = notes.activeNotifications.map { it.notification.extras.getString(Notification.EXTRA_TITLE) }
        assertThat(titles).contains("Chapter 2 of The Lantern Courier is ready")
        assertThat(graph.background.waitedFor.value).isEmpty()
    }

    @Test
    fun `only on Wi-Fi holds for a chapter that was opened too`() = test {
        take("kite")
        phone.start()
        until { state("Kite Season", 3) == State.READY }
        phone.hardware.net.value = Net(online = true, metered = true, wifi = false)
        take("lantern")
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Chapter 1 is on its way")
        phone.waitFor("Waiting for Wi-Fi")
        assertThat(phone.sees("Ready in other series")).isTrue()
        assertThat(source.asked.none { it.startsWith("the-lantern") }).isTrue()
        phone.shoot("arriving-wifi")
        phone.tap("Use mobile data once")
        until { here("The Lantern Courier", 1) == 6 }
        phone.settle()
        assertThat(phone.sees("Page 1 of 6")).isTrue()
    }

    @Test
    fun `the chapters after the open one come before all others`() = test {
        source.most = 0
        take("kite")
        take("lantern")
        phone.start()
        phone.tap("The Lantern Courier", first = true)
        phone.tap("The wrong address", first = true)
        until { graph.downloads.status.value[chapter("The Lantern Courier", 3).download!!]?.lane == yomu.engine.Lane.OPENED }
        until { graph.downloads.status.value[chapter("The Lantern Courier", 8).download!!]?.lane == yomu.engine.Lane.NEXT_UP }
        assertThat(graph.downloads.status.value[chapter("The Lantern Courier", 9).download!!]?.lane).isEqualTo(yomu.engine.Lane.BULK)
        source.most = Int.MAX_VALUE
        until { state("The Lantern Courier", 3) == State.READY }
        until { state("The Lantern Courier", 8) == State.READY }
        val order = source.asked.map { it.substringBefore('/') }.distinct().filter { "kite" in it || "9" in it }
        assertThat(order.size).isAtMost(1)
        phone.back()
        until { state("Kite Season", 3) == State.READY }
        assertThat(graph.library.unchecked.first()).isEqualTo(0)
    }

    private companion object {
        val NAMES = listOf("The last letter", "The bridge is out", "The wrong address", "Rain at the depot")
    }
}
