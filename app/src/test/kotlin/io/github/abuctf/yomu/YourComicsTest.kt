package io.github.abuctf.yomu

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.view.KeyEvent
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Backup
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.ReadHere
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.Stand
import io.github.abuctf.yomu.downloads.filesLeaving
import io.github.abuctf.yomu.downloads.openedFiles
import io.github.abuctf.yomu.downloads.removeOpened
import io.github.abuctf.yomu.downloads.toMakeRoom
import io.github.abuctf.yomu.library.Seed
import io.github.abuctf.yomu.library.asOf
import io.github.abuctf.yomu.library.nowOf
import io.github.abuctf.yomu.library.sign
import io.github.abuctf.yomu.library.words
import io.github.abuctf.yomu.reader.LoadedChapter
import io.github.abuctf.yomu.reader.Pictures
import io.github.abuctf.yomu.reader.Reader
import io.github.abuctf.yomu.reader.WayBack
import io.github.abuctf.yomu.widget.goOnWith
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import yomu.comic.Place
import yomu.engine.Net
import yomu.engine.Why

/** The library, the downloads and the storage, by hand. */
@RunWith(AndroidJUnit4::class)
class YourComicsTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val source = TestSource()
    private lateinit var phone: Phone
    private val graph get() = phone.graph

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        phone = Phone(compose, temporary.newFolder("Comics"), source)
        val pages = samplePages("The last letter")
        for (title in TITLES) source.put(title, *List(4) { i -> "Chapter ${i + 1}" to pages.map { it.named("$title $i") } }.toTypedArray())
        phone.size(360, 800)
    }

    @After
    fun tearDown() {
        phone.close()
        source.close()
    }

    private suspend fun take(title: String): Long = graph.downloads.take(graph.downloads.look(source.search(title).items.single { it.title == title }), Keep.ALL, newToo = true)
    private suspend fun until(what: suspend (List<SeriesRow>) -> Boolean) = withTimeout(60_000) { graph.library.shelf.first { what(it) } }

    /** The second tap comes when the first one is [done], and before the screen had time to change, as on a slow phone. */
    private suspend fun pressTwice(description: String, done: () -> Boolean = { true }) {
        phone.waitFor(description)
        val button = compose.onAllNodesWithContentDescription(description).onLast().assertIsDisplayed().fetchSemanticsNode()
        val action = generateSequence(button) { it.parent }.firstNotNullOf { it.config.getOrNull(SemanticsActions.OnClick) }
        phone.ask { action.action!!.invoke() }
        waitUntil { done() }
        phone.ask { action.action!!.invoke() }
        phone.settle()
    }

    /** Files that another app hands over, each with other pages, and then the storage. */
    private suspend fun handOver(vararg names: String) {
        phone.start()
        val folder = phone.card.resolve("Moss").apply { mkdirs() }
        for (name in names) {
            folder.putCbz("$name.cbz", *numbered(samplePages("First wind").map { it.named(name) }))
            phone.handOver(TestStorage.file(TestStorage.show(phone.card), "Moss/$name.cbz"))
            withTimeout(60_000) { while (openedFiles(graph).none { it.name == name && it.chapter != null }) delay(20) }
            phone.settle(12)
            // Out of the reader, and then off the page of its comic.
            phone.back()
            phone.back()
        }
    }

    private fun toStorage() {
        phone.tap("Library")
        phone.press("Settings")
        compose.onNodeWithText("Storage").performScrollTo().performClick()
    }

    private fun wanted() = graph.downloads.status.value.values.count { it.state == yomu.engine.State.WANTED }

    private fun comic(id: Long, openedAt: Long = 0, addedAt: Long = id) = SeriesRow(Series(id = id, key = "$id", title = "Comic $id", addedAt = addedAt, openedAt = openedAt), 10, 0, 10, 0, 0, 0, 0, 0, true)
    private fun next(comic: Long, state: State) = comic to ChapterRow(Chapter(id = comic + 100, seriesId = comic, key = "1", position = 1, number = "1", title = null, fileName = "1.cbz", kind = Kind.DOWNLOAD, place = "1", bytes = 0, state = state, pages = 12, addedAt = 0), null, null, null, null, null)

    @Test
    fun `Continue goes on with the comic read last, and without internet with one that is on this phone`() {
        val shelf = listOf(comic(1, openedAt = 50), comic(2, openedAt = 90), comic(3))
        val nexts = mapOf(next(1, State.READY), next(2, State.AWAY), next(3, State.READY))
        assertThat(nowOf(shelf, nexts, isOnline = true)!!.row.series.id).isEqualTo(2)
        val away = nowOf(shelf, nexts, isOnline = false)!!
        assertThat(away.row.series.id).isEqualTo(1)
        assertWithMessage("it says what goes on later").that(away.waits!!.series.id).isEqualTo(2)
        assertWithMessage("read to its end").that(nowOf(shelf, nexts - 2L, isOnline = true)!!.row.series.id).isEqualTo(1)
    }

    @Test
    fun `before anything was read, Continue begins the comic added last`() {
        val shelf = listOf(comic(1), comic(2), comic(3))
        assertThat(nowOf(shelf, mapOf(next(1, State.READY), next(2, State.READY)), isOnline = true)!!.row.series.id).isEqualTo(2)
        assertWithMessage("nothing is here and nothing can come").that(nowOf(shelf, mapOf(next(1, State.AWAY), next(2, State.AWAY)), isOnline = false)!!.row.series.id).isEqualTo(2)
        assertThat(nowOf(shelf, emptyMap(), isOnline = true)).isNull()
    }

    @Test
    fun `Continue passes over a comic that stands still, unless there is no other`() {
        val shelf = listOf(comic(1, openedAt = 50), comic(2, openedAt = 90).copy(aim = Aim.PAUSED), comic(3, openedAt = 70).copy(aim = Aim.DROPPED))
        val nexts = mapOf(next(1, State.READY), next(2, State.READY), next(3, State.READY))
        assertThat(nowOf(shelf, nexts, isOnline = true)!!.row.series.id).isEqualTo(1)
        assertThat(goOnWith(shelf, nexts)!!.series.id).isEqualTo(1)
        assertThat(nowOf(shelf.drop(1), nexts, isOnline = true)!!.row.series.id).isEqualTo(2)
        assertThat(goOnWith(shelf.drop(1), nexts)!!.series.id).isEqualTo(2)
        assertThat(nowOf(shelf.map { it.copy(aim = Aim.GATHERS) }, nexts, isOnline = true)!!.row.series.id).isEqualTo(2)
    }

    @Test
    fun `a cover says what is new, and else what somebody means to do with the comic`() {
        assertThat(comic(1).sign()).isNull()
        assertThat(comic(1).copy(fresh = 3, aim = Aim.GATHERS, gathered = 2).sign()).isEqualTo("3 new")
        assertThat(comic(1).copy(aim = Aim.GATHERS).sign()).isEqualTo("Wait for 10")
        assertThat(comic(1).copy(aim = Aim.GATHERS, gathered = 4).sign()).isEqualTo("4 of 10")
        assertWithMessage("on mobile data there can be more").that(comic(1).copy(aim = Aim.GATHERS, gathered = 14).sign()).isEqualTo("14 wait")
        assertThat(comic(1).copy(aim = Aim.LATER).sign()).isEqualTo("Later")
    }

    @Test
    fun `a cover says what can be read right now`() {
        fun row(total: Int = 10, read: Int = 0, ready: Int = 0, unchecked: Int = 0, here: Int = 0) = SeriesRow(comic(1).series, total, read, ready, 0, 0, unchecked, 0, 0, true, here)
        assertThat(row(ready = 7).words()).isEqualTo("7 ready to read")
        assertWithMessage("the number would count up by itself").that(row(total = 300, ready = 7, unchecked = 293).words()).isEqualTo("300 chapters")
        assertThat(row().words()).isEqualTo("Not on this phone")
        assertThat(row(read = 10, here = 8).words()).isEqualTo("8 on this phone")
        assertThat(row(read = 10, here = 0).words()).isEqualTo("Not on this phone")
    }

    @Test
    fun `the filters are only there if they would show something`() = test {
        phone.startInLibrary()
        for (title in TITLES) take(title)
        until { all -> all.size == TITLES.size && all.all { it.ready == 4 } }
        phone.waitFor("All 5")
        for (words in listOf("New 1", "New 5", "Finished")) assertWithMessage(words).that(phone.sees(words)).isFalse()
        phone.grow("Salt Tower")
        graph.library.setRead(phone.series("Orbit Club"), phone.chapters("Orbit Club"), read = true)
        phone.waitFor("New 1")
        phone.tap("New 1")
        phone.scrollTo("Salt Tower")
        assertThat(phone.sees("Glass Harbor")).isFalse()
        phone.tap("Finished")
        phone.scrollTo("Orbit Club")
    }

    @Test
    fun `everything that waits is stopped with one button, and Undo brings it back`() = test {
        source.letThrough("Salt Tower", 1, pages = 2)
        take("Salt Tower")
        phone.start()
        phone.tap("Downloads")
        phone.scrollTo("Stop all")
        phone.tap("Stop all")
        phone.waitFor("4 downloads stopped")
        assertThat(graph.downloads.status.value.values.none { it.state == yomu.engine.State.WANTED }).isTrue()
        phone.tap("Undo")
        withTimeout(60_000) { graph.downloads.status.first { all -> all.values.count { it.state == yomu.engine.State.WANTED } == 4 } }
    }

    @Test
    fun `a chapter that is here and only gets more pages can't be taken off the phone as one that is on its way`() = test {
        val bends = samplePages("The last letter").map { it.named("road") }
        source.put("Long Road", "1. The first bend" to bends.take(2))
        phone.size(360, 1600)
        phone.start()
        take("Long Road")
        until { all -> all.any { it.series.title == "Long Road" && it.ready == 1 } }
        source.put("Long Road", "1. The first bend" to bends.take(4))
        phone.hardware.net.value = Net(online = true, metered = true, wifi = false)
        graph.downloads.lookForNew(rightNow = true)
        take("Salt Tower")
        phone.tap("Downloads")
        phone.waitFor("The first bend")
        phone.settle()
        /** For each row of the line whether it is about the chapter that is here, and what somebody can do with it. */
        val rows = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNodes()
            .map { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { "The first bend" in it.text } to node.config[SemanticsActions.CustomActions].map { it.label } }
        assertThat(rows.filter { it.first }.map { it.second }).containsExactlyElementsIn(listOf(emptyList<String>()))
        assertThat(rows.filterNot { it.first }.map { it.second }).containsExactlyElementsIn(List(4) { listOf("Don’t download it") })
        phone.scrollTo("Stop all")
        phone.tap("Stop all")
        phone.wasSaid("5 downloads stopped")
        assertThat(phone.chapters("Long Road").single().run { state to pages }).isEqualTo(State.READY to 2)
    }

    @Test
    fun `a second tap on Stop all leaves the way back where it is`() = test {
        source.letThrough("Salt Tower", 1, pages = 2)
        for (title in TITLES) take(title)
        phone.start()
        phone.tap("Downloads")
        phone.scrollTo("Stop all")
        phone.tapTwice("Stop all")
        phone.waitFor("20 downloads stopped")
        // This one comes after both of them.
        assertThat(graph.downloads.stopAll()).isEmpty()
        delay(200)
        phone.settle()
        assertThat(phone.sees("20 downloads stopped")).isTrue()
        phone.tap("Undo")
        waitUntil { wanted() == 20 }
    }

    @Test
    fun `after everything was stopped, nothing looks as if it still came`() = test {
        source.letThrough("Salt Tower", 1, pages = 2)
        take("Salt Tower")
        phone.size(360, 420)
        phone.start()
        phone.tap("Downloads")
        phone.scrollTo("Stop all")
        phone.tap("Stop all")
        phone.wasSaid("4 downloads stopped")
        compose.waitUntil(60_000) { !phone.sees("Stop all") && !phone.sees("Pause") }
    }

    @Test
    fun `a test hears of a line at the bottom also when it has gone again, until the next tap`() = test {
        source.letThrough("Salt Tower", 1, pages = 2)
        take("Salt Tower")
        phone.start()
        phone.tap("Downloads")
        phone.scrollTo("Stop all")
        phone.tap("Stop all")
        compose.waitUntil(60_000) { phone.hasSaid("4 downloads stopped") }
        compose.mainClock.advanceTimeBy(12_000)
        assertThat(phone.sees("4 downloads stopped")).isFalse()
        phone.wasSaid("4 downloads stopped")
        phone.tap("Library")
        assertThat(phone.hasSaid("4 downloads stopped")).isFalse()
    }

    @Test
    fun `the settings begin in the colors of the comic that somebody came with`() = test {
        phone.start()
        take("Salt Tower")
        until { all -> all.any { it.ready == 4 } }
        graph.library.rest()
        phone.tap("Library")
        /** The first of the three small pages. */
        fun small(): List<Int> {
            val place = compose.onNode(hasContentDescription("Full")).fetchSemanticsNode().boundsInRoot
            val screen = phone.screen()
            return (place.top.toInt() until place.bottom.toInt() step 3).flatMap { y -> (place.left.toInt() until place.right.toInt() step 3).map { x -> screen.getPixel(x, y) } }
        }
        val before = phone.whileBusy {
            phone.press("Settings")
            phone.shoot("settings-first")
            small()
        }
        phone.settle(12)
        phone.shoot("settings-then")
        assertThat(small() == before).isTrue()
    }

    @Test
    fun `that the next chapter downloads by itself is said at once`() = test {
        phone.start()
        take("Salt Tower")
        until { all -> all.any { it.ready == 4 } }
        for (chapter in 0..3) phone.read("Salt Tower", chapter, 0, 1.0, finished = true)
        phone.tap("Library")
        phone.waitFor("You’ve read all 4 chapters")
        phone.tap("Discover")
        phone.whileBusy {
            phone.tap("Library")
            compose.onNodeWithText("The next one downloads by itself", substring = true).assertIsDisplayed()
        }
    }

    @Test
    fun `the storage says what is read and what is not, and a file from another app can be removed there`() = test {
        phone.start()
        take("Salt Tower")
        until { all -> all.any { it.ready == 4 } }
        graph.library.setRead(phone.series("Salt Tower"), phone.chapters("Salt Tower").take(1), read = true)
        phone.card.resolve("Moss").mkdirs()
        phone.card.resolve("Moss").putCbz("Moonlit 04.cbz", *numbered(samplePages("First wind")))
        phone.handOver(TestStorage.file(TestStorage.show(phone.card), "Moss/Moonlit 04.cbz"))
        withTimeout(60_000) { while (context.filesDir.walk().none { "Moonlit" in it.name }) kotlinx.coroutines.delay(20) }
        phone.settle(12)
        // Out of the reader, and then off the page of its comic.
        phone.back()
        phone.back()
        phone.tap("Library")
        phone.press("Settings")
        compose.onNodeWithText("Storage").performScrollTo().performClick()
        phone.waitFor("1 read, 3 to read")
        phone.waitFor("1 chapter. You can undo this for 10 seconds.")
        phone.scrollTo("Opened from other apps")
        phone.tap("Opened from other apps")
        phone.waitFor("Moonlit 04")
        phone.tap("Remove 1 file", first = true)
        phone.waitFor("Undo")
        compose.waitUntil(60_000) { !phone.sees("Opened from other apps") }
        phone.tap("Undo")
        phone.waitFor("Opened from other apps")
    }

    @Test
    fun `files from other apps stay on the phone for as long as Undo is there, whatever else is removed`() = test {
        handOver("Moonlit 04", "Night Porter 01", "Kite 02")
        val files = openedFiles(graph).map { it.file }
        assertThat(files).hasSize(3)
        toStorage()
        phone.scrollTo("Opened from other apps")
        phone.tap("Opened from other apps")
        phone.waitFor("Remove 3 files")
        pressTwice("Remove Moonlit 04")
        assertWithMessage("its row goes with the tap").that(phone.sees("Remove Moonlit 04")).isFalse()
        phone.shoot("storage-opened")
        assertThat(files.all { it.exists() }).isTrue()
        phone.film("storage-opened-row", listOf(0, 20, 50, 100, 200, 400)) { compose.onNodeWithContentDescription("Remove Night Porter 01").performClick() }
        phone.press("Remove Kite 02")
        // With the last one the sheet goes too, and the line below it can be seen.
        phone.waitFor("3 files removed")
        phone.shoot("storage-opened-gone")
        delay(300)
        assertThat(files.all { it.exists() }).isTrue()
        phone.tap("Undo")
        until { all -> all.size == 3 }
        phone.waitFor("Opened from other apps")
        phone.settle(12)
        assertWithMessage("the sheet doesn't come back by itself").that(phone.sees("Remove 3 files")).isFalse()
        assertThat(files.all { it.exists() }).isTrue()
        assertThat(filesLeaving.value).isEmpty()
    }

    @Test
    fun `a second tap at the place of a bin leaves the file that comes there alone`() = test {
        handOver("Moonlit 04", "Night Porter 01", "Kite 02")
        toStorage()
        phone.scrollTo("Opened from other apps")
        phone.tap("Opened from other apps")
        phone.waitFor("Remove 3 files")
        phone.settle()
        fun bins() = listOf("Moonlit 04", "Night Porter 01", "Kite 02").filter { phone.sees("Remove $it") }
        val at = bins().map { compose.onNodeWithContentDescription("Remove $it").fetchSemanticsNode().boundsInRoot.center }.minBy { it.y }
        repeat(2) {
            compose.onAllNodes(isRoot()).onLast().performTouchInput { click(at) }
            compose.mainClock.advanceTimeBy(150)
        }
        phone.settle(12)
        assertThat(bins()).hasSize(2)
    }

    @Test
    fun `a comic leaves the library with the last of its files, also if they go one by one`() = test {
        handOver("Moonlit 04", "Moonlit 05")
        until { all -> all.singleOrNull()?.total == 2 }
        suspend fun remove(name: String): Notice {
            val line = CompletableDeferred<Notice>()
            removeOpened(graph, openedFiles(graph).filter { it.name == name }) { line.complete(it) }
            return withTimeout(60_000) { line.await() }
        }
        val first = remove("Moonlit 04")
        assertThat(graph.library.shelf.first()).hasSize(1)
        val both = first.with(remove("Moonlit 05"))!!
        until { it.isEmpty() }
        both.removed!!.undo()
        until { it.size == 1 }
        assertThat(openedFiles(graph)).hasSize(2)
        // And the same if nobody can bring back the first one any more.
        remove("Moonlit 04").onGone()
        waitUntil { filesLeaving.value.isEmpty() }
        assertThat(openedFiles(graph)).hasSize(1)
        remove("Moonlit 05").onGone()
        until { it.isEmpty() }
        waitUntil { filesLeaving.value.isEmpty() }
    }

    @Test
    fun `what was read is counted once, however often somebody taps`() = test {
        phone.start()
        for (title in TITLES) take(title)
        until { all -> all.size == TITLES.size && all.all { it.ready == 4 } }
        for (title in TITLES) graph.library.setRead(phone.series(title), phone.chapters(title).take(2), read = true)
        toStorage()
        phone.waitFor("10 chapters. You can undo this for 10 seconds.")
        phone.tapTwice("Remove what I’ve read")
        phone.waitFor("chapters removed")
        delay(300)
        phone.settle()
        assertThat(phone.sees("10 chapters removed")).isTrue()
        // They are gone in the sheet of their comic as well.
        phone.tap("Salt Tower")
        phone.waitFor("Remove 2 chapters")
        assertThat(phone.sees("What I’ve read")).isFalse()
        phone.tapTwice("Remove 2 chapters")
        phone.waitFor("12 chapters removed")
        delay(300)
        phone.settle()
        assertThat(phone.sees("12 chapters removed")).isTrue()
        phone.tap("Undo")
        phone.waitFor("10 chapters. You can undo this for 10 seconds.")
        assertThat(graph.downloads.leaving.value).isEmpty()
    }

    @Test
    fun `a second tap on Take out of the library leaves the chapters where they are for Undo`() = test {
        phone.start()
        take("Salt Tower")
        until { all -> all.any { it.ready == 4 } }
        phone.tap("Library")
        phone.tap("Salt Tower", first = true)
        phone.press("More")
        phone.tapTwice("Take out of the library")
        phone.waitFor("Salt Tower is out of the library")
        delay(300)
        phone.settle()
        phone.tap("Undo")
        until { all -> all.any { it.ready == 4 } }
        waitUntil { graph.downloads.leaving.value.isEmpty() }
        assertThat(phone.chapters("Salt Tower").map { it.state }.toSet()).containsExactly(State.READY)
        assertThat(phone.hardware.folder.resolve("library").listFiles()).hasLength(4)
    }

    @Test
    fun `the sheet of a comic in the storage comes up with everything that it says`() = test {
        phone.start()
        take("Salt Tower")
        until { all -> all.any { it.ready == 4 } }
        toStorage()
        phone.waitFor("4 to read")
        phone.film("storage-sheet", listOf(0, 50, 100, 150, 200, 300, 400, 600)) { compose.onNodeWithText("Salt Tower").performClick() }
        phone.closeSheet()
        compose.waitUntil(60_000) { !phone.sees("Remove from this phone") }
        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithText("Salt Tower").performClick()
            val sheet = SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)
            var frames = 0
            while (compose.onAllNodes(sheet).fetchSemanticsNodes().isEmpty()) {
                assertThat(frames++).isLessThan(1000)
                Thread.sleep(2)
                compose.mainClock.advanceTimeByFrame()
            }
            assertThat(phone.sees("Remove from this phone")).isTrue()
            assertThat(phone.sees("The comic stays in your library, and nothing new downloads")).isTrue()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun `a second tap on a chapter leaves the way back where it is`() = test {
        phone.close()
        phone = Phone(compose, temporary.newFolder("free", "Comics"), source, free = TestShelf(source, TestShelf.Comic("Salt Tower", listOf("Adventure"), 4), TestShelf.Comic("Orbit Club", listOf("Adventure"), 4)))
        phone.size(360, 800)
        phone.start()
        // Nothing arrives, so what is on its way stays that.
        source.most = 0
        phone.scrollTo("See all 2 comics")
        phone.tap("See all 2 comics")
        phone.tap("Salt Tower")
        phone.scrollTo("Chapter 3")
        pressTwice("Download chapter 3") { wanted() == 1 }
        phone.waitFor("Downloading 1 chapter")
        val id = phone.series("Salt Tower").id
        // This one comes after both of them.
        graph.downloads.begin(id, emptySet(), null)
        delay(200)
        phone.settle()
        phone.tap("Undo")
        until { it.isEmpty() }
        waitUntil { wanted() == 0 }

        // The same for a comic that is in the library, where it stays.
        phone.press("Download chapter 1")
        waitUntil { wanted() == 1 }
        delay(200)
        phone.settle(12)
        pressTwice("Download chapter 3") { wanted() == 2 }
        delay(200)
        phone.settle()
        phone.tap("Undo")
        waitUntil { wanted() == 1 }
        assertThat(graph.library.shelf.first()).hasSize(1)
    }

    @Test
    fun `a second tap on Look for new chapters doesn't hide what the first one has found`() = test {
        phone.start()
        take("Salt Tower")
        until { all -> all.any { it.ready == 4 } }
        phone.tap("Library")
        phone.tap("Salt Tower", first = true)
        phone.press("More")
        val pages = samplePages("The last letter")
        source.put("Salt Tower", *Array(6) { i -> "Chapter ${i + 1}" to pages.map { it.named("Salt Tower $i") } })
        phone.tapTwice("Look for new chapters")
        until { all -> all.any { it.total == 6 } }
        delay(300)
        phone.settle()
        assertThat(phone.sees("2 new chapters")).isTrue()
        // Once there is an answer, somebody can ask again.
        phone.tap("Look for new chapters")
        phone.waitFor("No new chapters")
    }

    @Test
    fun `a file that was removed and is opened again before that is over stays`() = test {
        phone.start()
        phone.card.resolve("Moss").mkdirs()
        phone.card.resolve("Moss").putCbz("Moonlit 05.cbz", *numbered(samplePages("First wind")))
        val file = TestStorage.file(TestStorage.show(phone.card), "Moss/Moonlit 05.cbz")
        phone.handOver(file)
        until { all -> all.any { it.series.title == "Moonlit" } }
        phone.settle(12)
        val opened = openedFiles(graph)
        val copy = opened.single().file
        val line = kotlinx.coroutines.CompletableDeferred<Notice>()
        removeOpened(graph, opened) { line.complete(it) }
        val notice = withTimeout(60_000) { line.await() }
        assertThat(copy in filesLeaving.value).isTrue()
        phone.handOver(file)
        withTimeout(60_000) {
            while (copy in filesLeaving.value) {
                phone.settle(1)
                kotlinx.coroutines.delay(20)
            }
        }
        notice.onGone()
        phone.settle(12)
        assertThat(copy.exists()).isTrue()
    }

    @Test
    fun `a file that is no comic says what it is, until somebody closes that`() = test {
        phone.start()
        val folder = phone.card.resolve("Moss").apply { mkdirs() }
        File(folder, "Moonlit 04.cbz").writeBytes("Rar!".toByteArray() + ByteArray(5000))
        phone.handOver(TestStorage.file(TestStorage.show(phone.card), "Moss/Moonlit 04.cbz"))
        phone.waitFor("This is a CBR file. Yomu reads CBZ and ZIP.")
        phone.shoot("library-file-trouble")
        phone.tap("Close")
        assertThat(phone.sees("This is a CBR file")).isFalse()
        assertWithMessage("nothing of it stays").that(File(context.filesDir, "opened").list().orEmpty().toList()).isEmpty()
    }

    @Test
    fun `nothing goes through the page of a file that is just being opened`() = test {
        phone.card.putCbz("Kite Season/1.cbz", *numbered(samplePages("The last letter")))
        phone.card.putCbz("Moss/Moonlit 04.cbz", *numbered(samplePages("First wind")))
        TestStorage.show(phone.card)
        graph.library.addFolder(TestStorage.tree("Kite Season"))
        until { all -> all.any { it.ready == 1 } }
        phone.start()
        val file = TestStorage.file(TestStorage.tree("Moss"), "Moss/Moonlit 04.cbz")
        TestStorage.held = "root/Moss/Moonlit 04.cbz"
        try {
            val button = compose.onNodeWithText("Read chapter 1").fetchSemanticsNode().boundsInRoot.center
            phone.handOver(file)
            phone.waitFor("Stop")
            phone.shoot("library-file-opening")
            compose.onRoot().performTouchInput { click(button) }
            phone.settle()
            compose.onNodeWithText("Stop").assertIsDisplayed()
            // Its button stands where "Discover" is.
            phone.tap("Stop")
            assertThat(phone.sees("Stop")).isFalse()
            compose.onNodeWithText("Read chapter 1").assertIsDisplayed()

            graph.settings.change { it.copy(volumeKeys = true) }
            phone.tap("Read chapter 1")
            phone.settle(12)
            val page = phone.screen()
            phone.handOver(file)
            phone.waitFor("Stop")
            compose.onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.2f) }
            phone.key(KeyEvent.KEYCODE_VOLUME_DOWN)
            phone.tap("Stop")
            phone.settle(12)
            assertWithMessage("the page below has moved").that(phone.screen().sameAs(page)).isTrue()
        } finally {
            TestStorage.held = null
        }
    }

    @Test
    fun `nothing in the downloads changes its name under a finger`() = test {
        phone.start()
        source.letThrough("Salt Tower", 1, pages = 2)
        take("Salt Tower")
        phone.tap("Downloads")
        // They have to be there before the finger is, and the library names the comic too. On a slow computer the site seems to be silent by then.
        compose.waitUntil(60_000) { phone.sees("Next") || phone.sees("Waiting") }
        val root = compose.onRoot()
        // Nothing can be pressed there, right below the clock.
        root.performTouchInput { down(Offset(centerX, 30f)) }
        phone.hardware.net.value = Net(online = false, wifi = false)
        withTimeout(60_000) { graph.downloads.calmStatus.first { it?.going == Stand.WAITING } }
        phone.settle(12)
        // Who has the screen read aloud hears it at once. That isn't what is seen.
        fun title() = compose.onAllNodesWithText("No internet right now").fetchSemanticsNodes()
        assertThat(title()).isEmpty()
        root.performTouchInput { up() }
        compose.waitUntil(60_000) { title().isNotEmpty() }
    }

    @Test
    fun `on a phone on its side the button of the library can be pressed`() = test {
        phone.start()
        take("Salt Tower")
        until { all -> all.any { it.ready == 4 } }
        phone.tap("Library")
        for ((width, height) in listOf(800 to 480, 800 to 360, 640 to 340)) {
            phone.size(width, height)
            phone.waitFor("Read chapter 1")
            val button = compose.onNodeWithText("Read chapter 1").fetchSemanticsNode().boundsInRoot
            assertWithMessage("$width by $height").that(button.bottom).isAtMost(compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom)
            phone.tap("Read chapter 1")
            compose.waitUntil(60_000) { !phone.sees("Read chapter 1") && !phone.sees("Library") }
            phone.back()
            graph.library.setRead(phone.series("Salt Tower"), phone.chapters("Salt Tower"), read = false)
        }
    }

    @Test
    fun `half of a split screen still has the title and the button of the library`() = test {
        phone.start()
        take("Salt Tower")
        until { all -> all.any { it.ready == 4 } }
        phone.tap("Library")
        for ((width, height) in listOf(411 to 400, 360 to 250, 320 to 280)) {
            phone.size(width, height)
            phone.waitFor("Read chapter 1")
            val button = compose.onNodeWithText("Read chapter 1").fetchSemanticsNode().boundsInRoot
            assertWithMessage("$width by $height").that(button.width).isGreaterThan(200f)
        }
    }

    private fun read(id: Long, day: Int, listed: Boolean? = true, answered: Int = 99, comic: Long = 1) = ReadHere(id, comic, id.toInt(), "$id", 100, listed, day * DAY, "shelf", answered * DAY)
    private fun List<ReadHere>.going(needed: Long = Long.MAX_VALUE) = toMakeRoom(needed, 100 * DAY).map { it.id }

    @Test
    fun `room is only made of what was read long ago and can come back`() {
        val ten = (1..10).map { read(it.toLong(), it) }
        assertThat(ten.going(needed = 250)).containsExactly(1L, 2L, 3L).inOrder()
        assertWithMessage("the last three stay").that(ten.going()).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L).inOrder()
        assertWithMessage("in each comic").that((ten + (11..14).map { read(it.toLong(), it, comic = 2) }).going()).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 11L).inOrder()
        assertWithMessage("the later ones, if they were marked as read together").that((1..5).map { read(it.toLong(), 10) }.going()).containsExactly(1L, 2L).inOrder()
        assertWithMessage("read in the last three days").that((1..10).map { read(it.toLong(), if (it == 1) 96 else 98) }.going()).containsExactly(1L)
        assertWithMessage("its source doesn't have it any more, or nobody knows").that((1..10).map { read(it.toLong(), it, listed = if (it % 2 == 0) false else null) }.going()).isEmpty()
        assertWithMessage("its source hasn't answered for a week").that((1..10).map { read(it.toLong(), it, answered = 92) }.going()).isEmpty()
        assertWithMessage("from a clock that was ahead").that((1..10).map { read(it.toLong(), it, answered = 120) }.going()).isEmpty()
        assertThat((1..10).map { read(it.toLong(), 120) }.going()).isEmpty()
    }

    /** All of them were read ten days ago. */
    private suspend fun readLongAgo(title: String, cameToday: Boolean = false) {
        val places = phone.chapters(title).joinToString { """{"series":"${phone.series(title).key}","chapter":"${it.key}","part":1.0,"finished":true,"at":${System.currentTimeMillis() - 10 * DAY}}""" }
        graph.backup.bringBack("""{"yomu":1,"savedAt":1,"places":[$places]}""".byteInputStream())
        // They were downloaded before that.
        if (!cameToday) File(phone.hardware.folder, "library").listFiles()!!.forEach { assertThat(File(it, "manifest.json").setLastModified(System.currentTimeMillis() - 11 * DAY)).isTrue() }
    }

    @Test
    fun `a phone that is nearly full makes room by itself, once somebody has switched that on`() = test {
        phone.start()
        val id = take("Salt Tower")
        until { all -> all.any { it.ready == 4 } }
        readLongAgo("Salt Tower")
        phone.hardware.room = 300_000_000
        graph.downloads.makeRoom()
        assertWithMessage("it is off at first").that(phone.chapters("Salt Tower").none { it.state == State.AWAY }).isTrue()
        phone.tap("Library")
        phone.press("Settings")
        compose.onNodeWithText("Storage").performScrollTo().performClick()
        phone.waitFor("Nothing is removed unless you ask.")
        phone.tap("Make room by itself")
        phone.waitFor("Only chapters you’ve read are removed by themselves.")
        val first = phone.chapters("Salt Tower").first()

        // What somebody needs right now stays.
        graph.library.ranAlone(listOf(first.id))
        graph.downloads.makeRoom()
        graph.library.ranAlone(emptyList())
        graph.downloads.open(first, "reader")
        graph.downloads.makeRoom()
        graph.downloads.close(first, "reader")
        val undo = graph.downloads.removeSoon(phone.chapters("Salt Tower").takeLast(1))
        graph.downloads.makeRoom()
        undo.undo()
        assertThat(phone.chapters("Salt Tower").none { it.state == State.AWAY }).isTrue()

        phone.hardware.room = 600_000_000
        graph.downloads.makeRoom()
        assertWithMessage("there is enough room").that(phone.chapters("Salt Tower").none { it.state == State.AWAY }).isTrue()
        phone.hardware.room = 300_000_000
        graph.downloads.makeRoom()
        phone.waitFor("Yomu removed 1 chapter you’d read")
        withTimeout(60_000) { graph.library.chapters(id).first { rows -> rows.map { it.chapter.state == State.AWAY } == listOf(true, false, false, false) } }
        assertWithMessage("it is still read").that(phone.progress("Salt Tower", 0)!!.finished).isTrue()
        phone.shoot("storage-room")
        delay(300)
        assertWithMessage("and doesn't come back by itself").that(phone.chapters("Salt Tower").first().state).isEqualTo(State.AWAY)
    }

    @Test
    fun `downloads that stand still on a full phone go on once Yomu may make room`() = test {
        source.put("Long Road", *road(4))
        source.put("Salt Tower 2", *road(1))
        phone.hardware.spare = 200_000_000
        phone.start()
        take("Long Road")
        until { all -> all.any { it.ready == 4 } }
        readLongAgo("Long Road")
        phone.hardware.room = 100_000_000
        take("Salt Tower 2")
        waitUntil { graph.downloads.status.value.values.any { it.why == Why.DISK_FULL } }
        assertThat(gone()).isEmpty()
        graph.settings.change { it.copy(makesRoom = true) }
        waitUntil { gone() == listOf(1) }
        phone.hardware.room = 900_000_000
        until { all -> all.any { it.series.title == "Salt Tower 2" && it.ready == 1 } }
    }

    @Test
    fun `what was read long ago and has just been downloaded again stays on a full phone`() = test {
        source.put("Long Road", *road(6))
        phone.start()
        take("Long Road")
        until { all -> all.any { it.ready == 6 } }
        readLongAgo("Long Road", cameToday = true)
        phone.hardware.room = 100_000_000
        graph.settings.change { it.copy(makesRoom = true) }
        graph.downloads.makeRoom()
        assertThat(gone()).isEmpty()
        readLongAgo("Long Road")
        graph.downloads.makeRoom()
        assertThat(gone()).containsExactly(1, 2, 3)
    }

    @Test
    fun `a chapter whose new pages are on their way stays on a full phone`() = test {
        val days = road(6)
        source.put("Long Road", *days)
        phone.hardware.spare = 200_000_000
        phone.start()
        take("Long Road")
        until { all -> all.any { it.ready == 6 } }
        readLongAgo("Long Road")
        phone.hardware.room = 100_000_000
        source.put("Long Road", days[0].first to days[0].second + samplePages("The last letter")[2].named("longer"), *days.drop(1).toTypedArray())
        graph.downloads.lookForNew(rightNow = true)
        assertThat(graph.downloads.status.value.values.count { it.toFix > 0 }).isEqualTo(1)
        graph.settings.change { it.copy(makesRoom = true) }
        waitUntil { gone().size == 2 }
        assertThat(gone()).containsExactly(2, 3)
        phone.hardware.room = 900_000_000
        waitUntil { phone.chapters("Long Road").first().run { pages == 3 && state == State.READY } }
    }

    private fun road(count: Int) = samplePages("The last letter").take(2).let { pages -> Array(count) { "${it + 1}. Day ${it + 1}" to pages.map { page -> page.named("road $it") } } }

    /** Ten chapters of one comic that were read long ago, on a phone that is nearly full and makes room by itself. */
    private suspend fun longRoad(): List<Chapter> {
        source.put("Long Road", *road(10))
        phone.start()
        take("Long Road")
        until { all -> all.any { it.ready == 10 } }
        readLongAgo("Long Road")
        phone.hardware.room = 300_000_000
        graph.settings.change { it.copy(makesRoom = true) }
        return phone.chapters("Long Road")
    }

    /** The numbers of the chapters that Yomu has removed. That is written down before their files go. */
    private fun gone() = phone.chapters("Long Road").withIndex().filter { it.value.dropped }.map { it.index + 1 }

    private suspend fun waitUntil(what: suspend () -> Boolean) = withTimeout(60_000) { while (!what()) delay(20) }

    private fun hours(): () -> Long {
        var hour = 0L
        return { ++hour * 3_600_000 }
    }

    /** A reader without a screen. All that it does happens on this thread, one after the other. Without another [clock] it is an hour later whenever it asks, so nobody only looks into a chapter. */
    private suspend fun withReader(seriesId: Long, clock: () -> Long = hours(), block: suspend (Reader) -> Unit) {
        val job = SupervisorJob()
        val scope = CoroutineScope(currentCoroutineContext() + job)
        try {
            block(Reader(graph.library, { graph.downloads }, seriesId, scope, scope, clock = clock))
        } finally {
            job.cancelAndJoin()
        }
    }

    private suspend fun Reader.opens(chapter: Chapter): LoadedChapter {
        read(chapter.id)
        waitUntil { current?.chapter?.id == chapter.id }
        return current!!
    }

    private suspend fun Reader.opensNext() = waitUntil {
        prepareNext()
        ahead != null
    }

    private fun LoadedChapter.canBeRead() = pages.size == 2 && pages.all { page -> page.file?.let { runCatching { it.read() }.getOrNull() }?.isNotEmpty() == true }

    @Test
    fun `room is made of what lies before the open chapter, and never of what comes after it`() = test {
        val days = longRoad()
        withReader(days[0].seriesId) { reader ->
            val fifth = reader.opens(days[4])
            reader.opensNext()
            reader.isAt(fifth, Place(1, 0.0), 1.0, hasSeenEnd = true, way = 2.0)
            reader.save()
            waitUntil { gone().isNotEmpty() }
            assertWithMessage("2 to 4 are the last three that were read before it").that(gone()).containsExactly(1)
            assertWithMessage("the next one was open already").that(reader.opens(days[5]).canBeRead()).isTrue()

            // A new chapter needs room while somebody reads.
            source.put("Long Road", *road(11))
            graph.downloads.lookForNew(rightNow = true)
            waitUntil { phone.chapters("Long Road").let { it.size == 11 && it.last().state == State.READY } }
            assertThat(gone()).containsExactly(1, 2)
            assertThat(reader.current!!.canBeRead()).isTrue()

            // Nobody reads any more.
            reader.close()
            waitUntil {
                graph.downloads.makeRoom()
                6 in gone()
            }
        }
    }

    @Test
    fun `a chapter that somebody goes back to stays, although it isn't open yet`() = test {
        val days = longRoad()
        withReader(days[0].seriesId) { reader ->
            reader.opens(days[8])
            reader.read(days[4].id)
            graph.downloads.makeRoom()
            assertThat(gone()).containsExactly(1)
            assertThat(reader.opens(days[4]).canBeRead()).isTrue()
        }
    }

    @Test
    fun `what comes after one of somebody's own files stays as well while that is open`() = test {
        phone.card.putCbz("Long Road/Long Road 005.cbz", *numbered(samplePages("First wind").take(2)))
        phone.addComics()
        val days = longRoad()
        assertThat(days.map { it.kind == Kind.ZIP }).isEqualTo(List(10) { it == 4 })
        withReader(days[0].seriesId) { reader ->
            reader.opens(days[4])
            graph.downloads.makeRoom()
            assertThat(gone()).containsExactly(1)
        }
    }

    @Test
    fun `a chapter that was removed after the reader had opened it ahead comes once more`() = test {
        val days = longRoad()
        withReader(days[0].seriesId) { reader ->
            reader.opens(days[0])
            reader.opensNext()
            graph.downloads.remove(listOf(days[1]))
            waitUntil { reader.next()?.chapter?.state == State.AWAY }
            assertWithMessage("there is nothing to put below the open one").that(reader.goOn()).isNull()
            val second = reader.opens(days[1])
            waitUntil { !second.isArriving }
            assertThat(second.canBeRead()).isTrue()
        }
    }

    /** Five chapters of one comic, all here and none of them read. */
    private suspend fun newRoad(): List<Chapter> {
        source.put("Long Road", *road(5))
        phone.start()
        take("Long Road")
        until { all -> all.any { it.ready == 5 } }
        return phone.chapters("Long Road")
    }

    private suspend fun Reader.opensBefore(): LoadedChapter {
        val first = open.first()
        waitUntil {
            if (open.first() === first) prepareBefore()
            open.first() !== first
        }
        return open.first()
    }

    /** Somebody is so many screens from the start of a chapter. It is ten screens long. */
    private fun Reader.isIn(chapter: LoadedChapter, way: Double) = isAt(chapter, Place(if (way < 5) 0 else 1, 0.0), way / 10, hasSeenEnd = way >= 9, way)

    @Test
    fun `a look into the chapter before reads nothing, and whoever goes further up or stays there reads it`() = test {
        val days = newRoad()
        var now = 0L
        withReader(days[0].seriesId, clock = { now }) { reader ->
            val fifth = reader.opens(days[4])
            reader.isIn(fifth, 0.5)
            val fourth = reader.opensBefore()
            assertThat(fourth.chapter.id).isEqualTo(days[3].id)
            now += 60_000
            reader.save()
            waitUntil { phone.progress("Long Road", 4) != null }

            reader.isIn(fourth, 9.5)
            assertWithMessage("the screen says where they are").that(reader.current).isSameInstanceAs(fourth)
            assertWithMessage("and this is what they read").that(reader.readIn()).isSameInstanceAs(fifth)
            reader.isIn(fourth, 8.0)
            // Making the page larger or turning the phone moves nobody.
            reader.turned(2.0)
            reader.isIn(fourth, 1.8)
            reader.leaves()
            now += 8 * 3_600_000
            reader.comesBack()
            assertWithMessage("after a night in which Yomu wasn't on the screen").that(reader.readIn()).isSameInstanceAs(fifth)
            reader.isIn(fifth, 0.2)
            assertThat(reader.current).isSameInstanceAs(fifth)
            reader.save()
            waitUntil { phone.progress("Long Road", 4)!!.part == 0.02 }
            assertThat(phone.progress("Long Road", 3)).isNull()

            reader.isIn(fourth, 9.5)
            now += 21_000
            assertWithMessage("after 20 seconds without a movement").that(reader.readIn()).isSameInstanceAs(fourth)
            reader.isIn(fifth, 0.2)
            waitUntil { phone.progress("Long Road", 3)?.finished == true }

            val third = reader.opensBefore()
            reader.isIn(fourth, 0.5)
            reader.isIn(third, 9.5)
            reader.isIn(third, 6.0)
            assertWithMessage("three screens further up").that(reader.readIn()).isSameInstanceAs(third)
            reader.save()
            waitUntil { phone.progress("Long Road", 2)?.part == 0.6 }
        }
    }

    @Test
    fun `whoever looks up so far that their own chapter is closed still only looks`() = test {
        val days = newRoad()
        var now = 0L
        withReader(days[0].seriesId, clock = { now }) { reader ->
            reader.isIn(reader.opens(days[4]), 0.5)
            val fourth = reader.opensBefore()
            val third = reader.opensBefore()
            now += 60_000
            reader.isIn(fourth, 9.5)
            reader.isIn(third, 9.5)
            reader.keep(listOf(third, fourth))
            assertThat(reader.open).hasSize(2)
            reader.isIn(fourth, 0.5)
            assertThat(reader.readIn()?.chapter?.id).isEqualTo(days[4].id)
            reader.opensNext()
            val fifth = reader.goOn()!!
            reader.isIn(fifth, 0.3)
            assertThat(reader.current).isSameInstanceAs(fifth)
            reader.save()
            waitUntil { phone.progress("Long Road", 4)?.part == 0.03 }
            for (i in 2..3) assertThat(phone.progress("Long Road", i)).isNull()
        }
    }

    @Test
    fun `whoever only looked up when Yomu left the screen has read nothing there, also if Android closes it hours later`() = test {
        val days = newRoad()
        var now = 0L
        withReader(days[0].seriesId, clock = { now }) { reader ->
            val fifth = reader.opens(days[4])
            reader.isIn(fifth, 0.5)
            val fourth = reader.opensBefore()
            now += 60_000
            reader.isIn(fourth, 9.5)
            reader.leaves()
            waitUntil { phone.progress("Long Road", 4)?.part == 0.05 }
            now += 8 * 3_600_000
            reader.close()
            delay(300)
            assertThat(phone.progress("Long Road", 3)).isNull()
        }
    }

    @Test
    fun `whoever turns a strip into a book during a look still only looks`() = test {
        val days = newRoad()
        withReader(days[0].seriesId, clock = { 0 }) { reader ->
            val fifth = reader.opens(days[4])
            reader.isIn(fifth, 0.5)
            val fourth = reader.opensBefore()
            reader.isIn(fourth, 9.5)
            reader.stayHere()
            // A book counts pages, and a strip screens.
            reader.isAt(fourth, Place(1, 0.0), 1.0, hasSeenEnd = true, way = 1.0)
            assertThat(reader.readIn()).isSameInstanceAs(fifth)
            reader.isAt(fourth, Place(1, 0.0), 1.0, hasSeenEnd = true, way = 4.0)
            assertWithMessage("from there every page counts").that(reader.readIn()).isSameInstanceAs(fourth)
        }
    }

    @Test
    fun `whoever only looks into a chapter hasn't read there because they jumped and went back`() = test {
        val days = newRoad()
        phone.read("Long Road", 1, 0, 0.4)
        var now = 0L
        withReader(days[0].seriesId, clock = { now }) { reader ->
            val fifth = reader.opens(days[4])
            fun jumpsAndGoesBack() {
                reader.landed(6.0, WayBack(days[4].id, Place(0, 0.1), 0.05f, "5%"))
                reader.goBack()
            }
            reader.isIn(fifth, 0.5)
            jumpsAndGoesBack()
            delay(300)
            assertThat(phone.progress("Long Road", 4)).isNull()
            assertThat(graph.library.nexts.first()[days[0].seriesId]?.chapter?.id).isEqualTo(days[1].id)
            now += 21_000
            reader.isIn(fifth, 0.6)
            reader.save()
            waitUntil { phone.progress("Long Road", 4)?.inPage == 0.0 }
            jumpsAndGoesBack()
            waitUntil { phone.progress("Long Road", 4)?.inPage == 0.1 }
        }
    }

    @Test
    fun `a missing page that comes after all is shown to whoever looks into its chapter, where they are`() = test {
        source.put("Long Road", *road(5))
        source.refused["${source.series.getValue("Long Road")[3].id}/2"] = 404
        phone.hardware.second = 1_000
        phone.start()
        take("Long Road")
        waitUntil { phone.chapters("Long Road").map { it.state } == List(5) { if (it == 3) State.FLAWED else State.READY } }
        val days = phone.chapters("Long Road")
        withReader(days[0].seriesId, clock = { 0 }) { reader ->
            reader.isIn(reader.opens(days[4]), 0.5)
            val fourth = reader.opensBefore()
            reader.isIn(fourth, 9.5)
            source.refused.clear()
            reader.tryAgain(fourth.pages[1], Pictures(CoroutineScope(currentCoroutineContext()), 1_000_000, inGraphicsMemory = false, workers = 0))
            waitUntil {
                Snapshot.sendApplyNotifications()
                reader.current.let { it !== fourth && it?.chapter?.id == days[3].id }
            }
            assertThat(reader.order.place).isEqualTo(Place(1, 0.0))
            assertThat(reader.current!!.canBeRead()).isTrue()
        }
    }

    @Test
    fun `a chapter that couldn't be opened ahead comes in by itself again once somebody has opened it`() = test {
        phone.card.putCbz("Moss/Moss 1.cbz", *numbered(samplePages("First wind").take(2)))
        phone.card.putCbz("Moss/Moss 2.cbz", *numbered(samplePages("First wind").drop(2).take(2)))
        phone.addComics()
        val (first, second) = phone.chapters("Moss")
        withReader(first.seriesId) { reader ->
            reader.opens(first)
            TestStorage.endsEarly += "Moss 2.cbz"
            waitUntil {
                reader.prepareNext()
                TestStorage.endsEarly.isEmpty()
            }
            graph.library.rest()
            waitUntil { phone.chapters("Moss")[1].state == State.READY }
            delay(300)
            assertThat(reader.ahead).isNull()
            reader.opens(second)
            reader.opens(first)
            reader.opensNext()
            assertThat(reader.ahead!!.chapter.id).isEqualTo(second.id)
        }
    }

    @Test
    fun `whoever only looks up from the very beginning of a chapter still goes on with that one`() = test {
        val days = newRoad()
        var now = 0L
        withReader(days[0].seriesId, clock = { now }) { reader ->
            val fifth = reader.opens(days[4])
            reader.isIn(fifth, 0.0)
            val fourth = reader.opensBefore()
            now += 60_000
            reader.isIn(fourth, 9.8)
            reader.leaves()
            waitUntil { phone.progress("Long Road", 4) != null }
            assertThat(graph.library.nexts.first()[days[0].seriesId]?.chapter?.id).isEqualTo(days[4].id)
            assertThat(phone.progress("Long Road", 3)).isNull()
        }
    }

    @Test
    fun `a chapter that somebody opens and reads to its end stays read after the way back`() = test {
        val days = newRoad()
        phone.read("Long Road", 1, 0, 0.6)
        withReader(days[0].seriesId) { reader ->
            reader.isIn(reader.opens(days[0]), 4.0)
            val second = reader.opens(days[1])
            assertThat(reader.wayBack!!.chapter).isEqualTo(days[0].id)
            reader.isIn(second, 8.0)
            reader.isIn(second, 9.5)
            reader.save()
            waitUntil { phone.progress("Long Road", 1)!!.finished }
            reader.goBack()
            waitUntil { reader.current?.chapter?.id == days[0].id && phone.progress("Long Road", 0)?.part?.toFloat() == 0.4f }
            assertThat(phone.progress("Long Road", 1)!!.finished).isTrue()
        }
    }

    @Test
    fun `a way back into a chapter that somebody only looks at doesn't make it one that they read`() = test {
        val days = newRoad()
        phone.read("Long Road", 4, 0, 0.6)
        var now = 0L
        withReader(days[0].seriesId, clock = { now }) { reader ->
            reader.isIn(reader.opens(days[3]), 2.0)
            val fifth = reader.opens(days[4])
            assertThat(reader.wayBack!!.chapter).isEqualTo(days[3].id)
            val fourth = reader.opensBefore()
            reader.isIn(fifth, 0.1)
            reader.isIn(fourth, 9.5)
            reader.goBack()
            waitUntil { reader.order.chapter === fourth }
            reader.isIn(fourth, 2.0)
            now += 3_000
            reader.save()
            delay(300)
            assertThat(phone.progress("Long Road", 3)).isNull()
            now += 2_000
            reader.save()
            waitUntil { phone.progress("Long Road", 3)?.part == 0.2 }
        }
    }

    @Test
    fun `a chapter in which a stroke only came to rest is as it was before after the way back`() = test {
        val days = newRoad()
        phone.read("Long Road", 1, 0, 0.6)
        val before = phone.progress("Long Road", 1)!!
        var now = 0L
        withReader(days[0].seriesId, clock = { now }) { reader ->
            val first = reader.opens(days[0])
            reader.isIn(first, 4.0)
            now += 60_000
            reader.save()
            // One stroke past two chapters, and then nobody touches the phone for a minute.
            for (day in 1..2) {
                val stroke = reader.touched(WayBack(days[0].id, Place(0, 0.0), 0.4f, "40%"))
                reader.opensNext()
                val next = reader.goOn()!!
                reader.isIn(next, 9.5)
                reader.raced(9.5, stroke)
                now += 60_000
                reader.save()
                waitUntil { phone.progress("Long Road", day)?.finished == true }
            }
            reader.goBack()
            waitUntil { phone.progress("Long Road", 1)?.finished == false && phone.progress("Long Road", 2) == null }
            phone.progress("Long Road", 1)!!.let { assertThat(it.part to it.at).isEqualTo(before.part to before.at) }
        }
    }

    @Test
    fun `the way back into the chapter above counts at once, whatever the strip still says about where it was`() = test {
        val days = newRoad()
        phone.read("Long Road", 3, 0, 0.2)
        withReader(days[0].seriesId, clock = { 0 }) { reader ->
            val fifth = reader.opens(days[4])
            val fourth = reader.opensBefore()
            reader.isIn(fifth, 1.0)
            reader.landed(1.0, WayBack(days[3].id, Place(0, 0.25), 0.43f, "43%"))
            reader.goBack()
            waitUntil { reader.current === fourth }
            reader.isIn(fifth, 1.2)
            assertThat(reader.current).isSameInstanceAs(fourth)
            assertThat(reader.readIn()).isSameInstanceAs(fourth)
            waitUntil { phone.progress("Long Road", 3)?.let { Triple(it.page, it.inPage, it.finished) } == Triple(0, 0.25, false) }
            reader.isIn(fourth, 4.3)
            reader.isIn(fifth, 0.5)
            assertWithMessage("from there they go on as always").that(reader.current).isSameInstanceAs(fifth)
        }
    }

    @Test
    fun `a chapter that was removed a moment ago doesn't come in above, and one that is just coming in stays`() = test {
        val days = longRoad()
        withReader(days[0].seriesId) { reader ->
            reader.opens(days[4])
            val going = graph.downloads.removeSoon(listOf(days[3]))
            reader.prepareBefore()
            delay(300)
            assertThat(reader.open).hasSize(1)
            going.finish()
            waitUntil { phone.chapters("Long Road")[3].state == State.AWAY }
            reader.prepareBefore()
            delay(300)
            assertThat(reader.open).hasSize(1)
        }
        withReader(days[0].seriesId) { reader ->
            reader.opens(days[8])
            reader.prepareBefore()
            graph.downloads.makeRoom()
            waitUntil { reader.open.size == 2 }
            assertThat(gone()).doesNotContain(8)
            assertThat(reader.open.first().canBeRead()).isTrue()
        }
    }

    @Test
    fun `comics from a backup file stand there at once, and one tap gets their next chapters`() = test {
        phone.start()
        for (title in TITLES.take(3)) take(title)
        until { all -> all.size == 3 && all.all { it.ready == 4 } }
        val file = graph.backup.make().bytes
        phone.close()
        compose.waitForIdle()

        phone = Phone(compose, temporary.newFolder("other", "Comics"), source)
        phone.size(360, 800)
        phone.startInLibrary()
        phone.waitFor("Bring back a backup file")
        val result = graph.backup.bringBack(file.inputStream()) as Backup.Result.Done
        graph.downloads.dress(result.comics)
        phone.waitFor("3 comics are back, their chapters aren’t yet")
        phone.settle(12)
        phone.shoot("library-back")
        assertThat(phone.chapters("Salt Tower").all { it.state == State.AWAY }).isTrue()
        phone.scrollTo("Get the next chapters")
        phone.tap("Get the next chapters")
        until { all -> all.all { it.ready == 4 } }
        compose.waitUntil(60_000) { !phone.sees("are back, their chapters") }
    }

    @Test
    fun `a folder that Android doesn't show any more can be picked again on the page of its comic`() = test {
        phone.start()
        phone.card.putCbz("Kite Season/1.cbz", *samplePages("The last letter").mapIndexed { i, page -> "$i.jpg" to page }.toTypedArray())
        phone.addComics()
        val tree = context.contentResolver.persistedUriPermissions.single().uri
        context.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        graph.library.lookAgain()
        phone.tap("Library")
        phone.waitFor("Pick the folder again")
        phone.tap("Kite Season", first = true)
        compose.waitUntil(60_000) { !phone.sees("Discover") }
        compose.onNodeWithText("Pick the folder again").assertIsDisplayed()
        compose.onNodeWithText("Yomu can’t look into the folder Comics anymore.").assertIsDisplayed()
        assertWithMessage("nothing is wrong with the file").that(phone.sees("The file isn’t there anymore")).isFalse()
        phone.settle(12)
        phone.shoot("comic-lost-folder")
        graph.library.addFolder(tree, shows = false)
        compose.waitUntil(60_000) { !phone.sees("Pick the folder again") }
        phone.waitFor("Read chapter 1")
    }

    @Test
    fun `the page of a comic whose folder is lost begins with the button for that, and keeps it until the folder was looked through`() = test {
        phone.card.putCbz("Kite Season/1.cbz", *numbered(samplePages("The last letter")))
        phone.addComics()
        val tree = context.contentResolver.persistedUriPermissions.single().uri
        context.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        graph.library.lookAgain()
        phone.start()
        phone.waitFor("Pick the folder again")
        phone.settle(12)
        phone.holdDatabase {
            phone.tap("Kite Season", first = true)
            assertThat(phone.sees("Discover")).isFalse()
            compose.onNodeWithText("Pick the folder again").assertIsDisplayed()
            compose.onNodeWithText("Yomu can’t look into the folder Comics anymore.").assertIsDisplayed()
            assertThat(phone.sees("Read chapter 1")).isFalse()
        }
        TestStorage.held = "root"
        try {
            val adding = launch(Dispatchers.Default) { graph.library.addFolder(tree, shows = false) }
            phone.waitFor("Looking through the folder")
            phone.settle(12)
            compose.onNodeWithText("Pick the folder again").assertIsDisplayed()
            TestStorage.held = null
            compose.waitUntil(60_000) {
                assertThat(phone.sees("Yomu can’t look into the folder")).isFalse()
                phone.sees("Read chapter 1")
            }
            adding.join()
        } finally {
            TestStorage.held = null
        }
    }

    /** Somebody has deleted some of its files with another app. */
    private suspend fun without(title: String, vararg numbers: Int, of: Int) {
        for (i in 1..of) phone.card.putCbz("$title/$i.cbz", *numbered(samplePages("The last letter").map { it.named("$title $i") }))
        phone.addComics()
        graph.library.rest()
        for (i in numbers) assertThat(phone.card.resolve("$title/$i.cbz").delete()).isTrue()
        graph.library.lookAgain()
        until { all -> all.any { it.broken == numbers.size } }
    }

    private fun hold(name: String) {
        phone.scrollTo(name, part = true)
        compose.onAllNodesWithText(name, substring = true)[0].performTouchInput { longClick() }
        phone.settle()
    }

    /** Each comic with one chapter, in a folder that somebody has picked. */
    private suspend fun pick(folder: String, vararg titles: String) {
        for (title in titles) phone.card.putCbz("$folder/$title/1.cbz", *numbered(samplePages("The last letter").map { it.named(title) }))
        graph.library.addFolder(TestStorage.tree(folder))
        until { all -> all.none { it.unchecked > 0 } }
        graph.library.rest()
    }

    private fun lose(folder: String) = context.contentResolver.releasePersistableUriPermission(TestStorage.tree(folder), Intent.FLAG_GRANT_READ_URI_PERMISSION)

    /** With the usual text and the largest, on a usual phone and a small one. */
    private fun shootBoth(name: String) {
        phone.shoot(name)
        phone.size(320, 640, text = 2f)
        phone.shoot("$name-small-huge")
        phone.size(360, 800)
    }

    private fun toFolders() {
        compose.onNodeWithText("Files and folders").performScrollTo().performClick()
        phone.settle()
    }

    @Test
    fun `a chapter whose file was deleted is taken out of the list by hand, and Undo brings it back`() = test {
        without("Kite Season", 2, of = 4)
        phone.start()
        phone.waitFor("1 file can’t be opened")
        phone.tap("1 file can’t be opened")
        phone.waitFor("The file isn’t there anymore")
        hold("Chapter 3")
        phone.press("More about this chapter")
        assertWithMessage("a file that is there").that(phone.sees("Take it out of the list")).isFalse()
        phone.closeSheet()
        phone.back()
        hold("Chapter 2")
        phone.shoot("comic-gone-chosen")
        phone.press("More about this chapter")
        compose.onNodeWithText("Take it out of the list").assertIsDisplayed()
        phone.shoot("comic-gone-sheet")
        phone.film("comic-gone-leaves", listOf(0, 60, 120, 200, 300, 500, 800)) { compose.onNodeWithText("Take it out of the list").performClick() }
        phone.waitFor("Chapter 2 is out of the list")
        phone.shoot("comic-gone-out")
        assertThat(phone.chapters("Kite Season").map { it.number }).containsExactly("1", "3", "4").inOrder()
        assertThat(until { all -> all.all { it.broken == 0 } }.single().total).isEqualTo(3)
        phone.tap("Undo")
        until { all -> all.any { it.broken == 1 } }
        phone.waitFor("The file isn’t there anymore")
        assertThat(phone.chapters("Kite Season").map { it.number }).containsExactly("1", "2", "3", "4").inOrder()
    }

    @Test
    fun `several chapters that are gone are taken out at once, and nothing unread is folded away for that`() = test {
        without("Kite Season", 1, 3, 5, of = 8)
        for (i in 0..3) phone.read("Kite Season", i, 5, 1.0, finished = true)
        phone.start()
        phone.tap("Library")
        phone.tap("Kite Season", first = true)
        phone.tap("Show 4 read")
        hold("Chapter 1")
        phone.scrollTo("Chapter 5", part = true)
        phone.tap("Chapter 5", first = true)
        phone.tap("Also pick 2 to 4")
        phone.waitFor("5 chosen")
        compose.onNodeWithText("Take out 3").assertIsDisplayed()
        phone.shoot("comic-gone-several")
        phone.size(320, 640, text = 2f)
        phone.shoot("comic-gone-several-large")
        phone.size(320, 640)
        phone.shoot("comic-gone-several-320")
        phone.size(360, 800)
        phone.tapTwice("Take out 3")
        phone.waitFor("3 chapters are out of the list")
        assertThat(phone.chapters("Kite Season").map { it.number }).containsExactly("2", "4", "6", "7", "8").inOrder()
        phone.waitFor("Hide 2 read")
        phone.tap("Hide 2 read")
        phone.waitFor("Show 2 read")
        compose.onNodeWithText("Chapter 6").assertIsDisplayed()
        phone.tap("Undo")
        phone.waitFor("Show 4 read")
        until { all -> all.any { it.total == 8 } }
    }

    @Test
    fun `a chapter whose memory card is out stays, and says why`() = test {
        without("Kite Season", 2, of = 3)
        phone.start()
        phone.tap("1 file can’t be opened")
        hold("Chapter 2")
        TestStorage.failing = true
        phone.tap("Take out 1")
        phone.waitFor("Chapter 2 stays. Its file may only be away for now, such as on a memory card that is out.")
        phone.shoot("comic-gone-stays")
        assertThat(phone.chapters("Kite Season")).hasSize(3)
        // Somebody can know that better.
        phone.tap("Take it out")
        phone.waitFor("Chapter 2 is out of the list")
        assertThat(phone.chapters("Kite Season").map { it.number }).containsExactly("1", "3").inOrder()
        phone.tap("Undo")
        until { all -> all.any { it.total == 3 } }
    }

    @Test
    fun `the last chapter of a comic goes with it, and a comic that was taken out is put back in the settings`() = test {
        without("Kite Season", 1, of = 1)
        phone.card.putCbz("Salt Tower/1.cbz", *numbered(samplePages("First wind")))
        graph.library.lookAgain()
        until { all -> all.any { it.ready == 1 } }
        phone.read("Salt Tower", 0, 2, 0.4)
        phone.start()
        phone.tap("1 file can’t be opened")
        hold("The file isn’t there anymore")
        phone.press("More about this chapter")
        assertThat(phone.sees("Take it out of the list")).isFalse()
        phone.tap("Take out of the library")
        phone.waitFor("Kite Season is out of the library")

        phone.tap("Salt Tower", first = true)
        phone.press("More")
        phone.waitFor("The files and your place in them stay. You can put it back in Settings")
        phone.shoot("comic-more-own")
        phone.size(320, 640, text = 2f)
        compose.onNodeWithText("Take out of the library").performScrollTo()
        phone.shoot("comic-more-own-large")
        phone.size(360, 800)
        phone.tap("Take out of the library")
        phone.waitFor("Salt Tower is out of the library")
        until { it.isEmpty() }

        phone.tap("Library")
        phone.press("Settings")
        // Well above the line with "Undo".
        compose.onNodeWithText("Credits and licenses").performScrollTo()
        phone.tap("Files and folders")
        phone.waitFor("Taken out of the library. Tap one to put it back.")
        compose.onNodeWithText("Salt Tower").assertIsDisplayed()
        // Nothing of it is on this phone any more.
        assertThat(phone.sees("Kite Season")).isFalse()
        phone.shoot("settings-taken-out")
        phone.size(320, 640, text = 2f)
        compose.onNodeWithText("Salt Tower").performScrollTo()
        phone.shoot("settings-taken-out-large")
        phone.size(360, 800)
        phone.tap("Salt Tower")
        phone.waitFor("Salt Tower is back in the library")
        phone.shoot("settings-put-back")
        assertThat(until { it.size == 1 }.single().series.title).isEqualTo("Salt Tower")
        phone.tap("Open")
        phone.waitFor("Continue chapter 1")
    }

    @Test
    fun `the cross beside a folder can be taken back, and after that its comics leave the library without a word of trouble`() = test {
        TestStorage.show(phone.card)
        pick("Manga", "Kite Season", "Paper Tigers")
        pick("Zines", "Orbit Club")
        phone.start()
        phone.press("Settings")
        toFolders()
        phone.shoot("folders")
        pressTwice("Stop looking into Manga")
        phone.settle(12)
        compose.onNodeWithText("Undo").assertIsDisplayed()
        compose.onNodeWithText("Comics in Manga leave the library. Their files stay where they are.").assertIsDisplayed()
        compose.onNodeWithText("1 folder").performScrollTo().assertIsDisplayed()
        shootBoth("folder-gone")
        phone.tap("Undo")
        phone.waitFor("2 folders")
        delay(200)
        assertThat(graph.library.shelf.first()).hasSize(3)

        // The other folder is looked through for it, which can take a while.
        toFolders()
        TestStorage.held = "root/Zines"
        try {
            phone.press("Stop looking into Manga")
            phone.back()
            phone.waitFor("Kite Season")
            compose.mainClock.advanceTimeBy(12_000)
            compose.waitUntil(60_000) { !phone.sees("Undo") }
            delay(200)
            phone.settle()
            assertThat(phone.sees("Kite Season")).isTrue()
            TestStorage.held = null
            compose.waitUntil(60_000) {
                assertThat(phone.sees("an’t be opened") || phone.sees("can’t look into")).isFalse()
                !phone.sees("Kite Season")
            }
        } finally {
            TestStorage.held = null
        }
        phone.settle(12)
        assertThat(until { it.size == 1 }.single().series.title).isEqualTo("Orbit Club")
        assertThat(phone.sees("an’t be opened")).isFalse()
        phone.shoot("folder-gone-library")
    }

    @Test
    fun `a folder that Android doesn't show any more is one line in the library, and none of its comics is called broken`() = test {
        TestStorage.show(phone.card)
        File(phone.card, "Zines/Torn Pages").mkdirs()
        File(phone.card, "Zines/Torn Pages/1.cbz").writeBytes(ByteArray(3000))
        pick("Zines", "Orbit Club")
        pick("Manga", "Kite Season", "Paper Tigers")
        phone.read("Kite Season", 0, 1, 0.3)
        phone.start()
        phone.waitFor("1 file can’t be opened")
        lose("Manga")
        graph.library.lookAgain()
        phone.waitFor("Yomu can’t look into the folder Manga anymore.")
        phone.settle(12)
        // The comic at the top is in it, so its button does that, and nothing says it twice.
        compose.onNodeWithText("Pick the folder again").assertIsDisplayed()
        assertThat(phone.sees("Pick it again") || phone.sees("Continue")).isFalse()
        assertWithMessage("only the one that is broken").that(phone.sees("1 file can’t be opened")).isTrue()
        shootBoth("library-lost-folder")
        phone.scrollTo("Kite Season")
        phone.shoot("library-lost-folder-below")
        assertWithMessage("a comic of the lost folder").that(phone.sees("Can’t be opened")).isFalse()
        phone.scrollTo("Torn Pages")
        phone.settle(12)
        phone.shoot("library-lost-folder-end")
        assertWithMessage("the one that is broken").that(phone.sees("Can’t be opened")).isTrue()
        phone.scrollTo("Paper Tigers")
        phone.tap("Paper Tigers")
        phone.waitFor("Pick the folder again")
        phone.settle(12)
        shootBoth("comic-lost-folder")
        phone.back()

        // Until all of it was looked through its own line says so, and only that one.
        TestStorage.held = "root/Manga"
        try {
            val adding = launch(Dispatchers.Default) { graph.library.addFolder(TestStorage.tree("Manga"), shows = false) }
            phone.waitFor("Looking through the folder")
            phone.settle(12)
            assertThat(phone.sees("Looking through “Manga”")).isFalse()
            compose.onNodeWithText("Looking through the folder", substring = true).performScrollTo().assertIsDisplayed()
            phone.shoot("library-lost-folder-again")
            TestStorage.held = null
            compose.waitUntil(60_000) {
                assertThat(phone.sees("Yomu can’t look into")).isFalse()
                !phone.sees("Pick it again")
            }
            adding.join()
        } finally {
            TestStorage.held = null
        }
        until { all -> all.count { it.ready == 1 } == 3 }
        phone.waitFor("1 file can’t be opened")
    }

    @Test
    fun `whoever picks a folder hears how many of its files Yomu can't read, for long enough to read it`() = test {
        TestStorage.show(phone.card)
        fun put(name: String) = phone.card.putCbz("$name/1.cbz", *numbered(samplePages("The last letter").map { it.named(name) }))
        listOf("Zines/Orbit Club", "Manga/Kite Season", "Manga/Paper Tigers").forEach(::put)
        for (name in listOf("Zines/Orbit Club/2.cbr", "Manga/Kite Season/2.cbr", "Manga/Kite Season/3.cbr", "Manga/Paper Tigers/2.cb7")) File(phone.card, name).writeBytes(ByteArray(100))
        fun pickOnScreen(folder: String) {
            phone.tap("Pick a folder")
            phone.ask { shadowOf(it).run { receiveResult(nextStartedActivityForResult.intent, Activity.RESULT_OK, Intent().setData(TestStorage.tree(folder))) } }
        }
        phone.startInLibrary()
        phone.tap("Add your own comics")
        pickOnScreen("Zines")
        phone.waitFor("Yomu can’t read 1 other")
        phone.settle(12)
        compose.onNodeWithText("Orbit Club, 1 new chapter. Yomu can’t read 1 other, a CBR or the like. Save it as CBZ first.").assertIsDisplayed()
        shootBoth("library-left-out-one")

        // Or the line would lie above the row that is tapped.
        compose.mainClock.advanceTimeBy(12_000)
        compose.waitUntil(60_000) { !phone.sees("Yomu can’t read") }
        phone.press("Settings")
        toFolders()
        pickOnScreen("Manga")
        phone.waitFor("Yomu can’t read 3 others")
        phone.settle(12)
        compose.mainClock.advanceTimeBy(6_000)
        compose.onNodeWithText("2 series, 2 new chapters. Yomu can’t read 3 others, CBR or the like. Save them as CBZ first.").assertIsDisplayed()
        shootBoth("folders-left-out")
    }

    @Test
    fun `an empty library says that the places are back and what they wait for`() = test {
        for (title in listOf("Kite Season", "Paper Tigers")) phone.card.putCbz("$title/1.cbz", *numbered(samplePages("The last letter").map { it.named(title) }))
        phone.addComics()
        phone.read("Kite Season", 0, 1, 0.3)
        val file = graph.backup.make().bytes
        val card = phone.card
        phone.close()
        compose.waitForIdle()

        phone = Phone(compose, temporary.newFolder("other", "Comics"), source)
        phone.size(360, 800)
        phone.startInLibrary()
        phone.waitFor("Whatever you read or download stays here.")
        graph.backup.bringBack(file.inputStream())
        phone.waitFor("Your places are back. Add your own comics, and they go on where you stopped.")
        phone.settle(12)
        compose.onNodeWithText("Your places are back. Add your own comics, and they go on where you stopped.").assertIsDisplayed()
        compose.onNodeWithText("Add your own comics").assertIsDisplayed()
        shootBoth("library-places-back")
        phone.tap("Discover")
        phone.whileBusy {
            phone.tap("Library")
            assertThat(phone.sees("Your places are back.")).isTrue()
        }
        graph.library.addFolder(TestStorage.show(card))
        until { all -> all.size == 2 && all.all { it.ready == 1 } }
        phone.waitFor("Continue")
        assertThat(phone.progress("Kite Season", 0)!!.page).isEqualTo(1)
        assertThat(phone.sees("Your places are back")).isFalse()
    }

    @Test
    fun `a folder that waits for another one shows the library at once, and never ends what somebody reads by then`() = test {
        for (name in listOf("Kite Season", "Large/Salt Tower", "Small/Orbit Club")) phone.card.putCbz("$name/1.cbz", *numbered(samplePages("The last letter")))
        TestStorage.show(phone.card)
        graph.library.addFolder(TestStorage.tree("Kite Season"))
        until { all -> all.any { it.ready == 1 } }
        phone.start()
        TestStorage.held = "root/Large"
        try {
            val large = launch(Dispatchers.Default) { graph.library.addFolder(TestStorage.tree("Large")) }
            phone.waitFor("Looking through “Large”")
            phone.press("Settings")
            assertThat(phone.sees("Looking through")).isFalse()
            val small = launch(Dispatchers.Default) { graph.library.addFolder(TestStorage.tree("Small")) }
            phone.waitFor("Looking through “Large”. “Small” is next")
            phone.shoot("library-two-folders")
            phone.tap("Read chapter 1")
            compose.waitUntil(60_000) { !phone.sees("Library") }
            // Also if Android closes Yomu meanwhile.
            phone.restart()
            assertThat(phone.sees("Library")).isFalse()
            TestStorage.held = null
            large.join()
            small.join()
            phone.settle(12)
            assertWithMessage("the chapter is still open").that(phone.sees("Library")).isFalse()
            assertThat(until { it.size == 3 }.map { it.series.title }).containsExactly("Kite Season", "Salt Tower", "Orbit Club")
        } finally {
            TestStorage.held = null
        }
    }

    @Test
    fun `an empty library says that a folder is looked through until its comics are there`() = test {
        phone.card.putCbz("Kite Season/1.cbz", *numbered(samplePages("The last letter")))
        val tree = TestStorage.show(phone.card)
        phone.startInLibrary()
        phone.waitFor("Whatever you read or download stays here.")
        TestStorage.held = "root"
        try {
            val adding = launch(Dispatchers.Default) { graph.library.addFolder(tree) }
            phone.waitFor("Looking through “Comics”")
            phone.holdDatabase {
                TestStorage.held = null
                phone.settle(12)
                compose.onNodeWithText("Looking through “Comics”", substring = true).assertIsDisplayed()
            }
            compose.waitUntil(60_000) {
                assertThat(phone.sees("Whatever you read")).isFalse()
                phone.sees("Kite Season")
            }
            adding.join()
        } finally {
            TestStorage.held = null
        }
        // And if there is nothing in it, it says that instead, until the next touch.
        phone.settle(12)
        graph.library.remove(phone.series("Kite Season").id)
        phone.card.resolve("Empty").mkdirs()
        phone.waitFor("Whatever you read or download stays here.")
        graph.library.addFolder(TestStorage.tree("Empty"))
        phone.waitFor("No comics in “Empty”")
        compose.onRoot().performTouchInput { click(Offset(centerX, 30f)) }
        phone.waitFor("Whatever you read or download stays here.")
    }

    @Test
    fun `the page of a comic begins with the chapter that the library goes on with, also when it was open before`() = test {
        phone.start()
        take("Salt Tower")
        until { all -> all.any { it.ready == 4 } }
        phone.tap("Library")
        phone.tap("Salt Tower", first = true)
        phone.waitFor("Read chapter 1")
        phone.shoot("comic-first-visit")
        phone.back()
        // From the button at the top of the library.
        graph.library.setRead(phone.series("Salt Tower"), phone.chapters("Salt Tower").take(2), read = true)
        withTimeout(60_000) { graph.known.library.first { all -> all?.second?.values?.singleOrNull()?.chapter?.number == "3" && all.first.single().read == 2 } }
        phone.settle(12)
        val begins = phone.holdDatabase {
            phone.tap("Salt Tower", first = true)
            compose.onNodeWithText("Read chapter 3").assertIsDisplayed()
            compose.onNodeWithText("Show 2 read").assertIsDisplayed()
            phone.shoot("comic-second-visit")
            phone.screen()
        }
        phone.settle(12)
        assertWithMessage("nothing changes when the chapters are there").that(phone.screen().sameAs(begins)).isTrue()
    }

    @Test
    fun `a list from the last visit is marked with what was read since then, if it is clear what that was`() {
        val old = List(8) { i -> next(1, State.READY).second.let { it.copy(chapter = it.chapter.copy(id = i + 1L), finished = i < 2) } }
        fun read(next: Int?, read: Int) = old.asOf(Seed(comic(1).copy(total = 8, read = read), next?.let { old[it - 1] }, null)).count { it.isRead }
        assertThat(read(next = 3, read = 2)).isEqualTo(2)
        assertWithMessage("3 to 5").that(read(next = 6, read = 5)).isEqualTo(5)
        assertWithMessage("all of it").that(read(next = null, read = 8)).isEqualTo(8)
        assertWithMessage("somebody has jumped ahead, and nobody knows which one it was").that(read(next = 6, read = 3)).isEqualTo(2)
        assertWithMessage("it has only come since then").that(old.dropLast(1).asOf(Seed(comic(1).copy(total = 8, read = 7), old[7], null)).count { it.isRead }).isEqualTo(2)
    }

    @Test
    fun `back in the library the picture at the top is the page where somebody stopped, from the first moment`() = test {
        phone.card.putCbz("Kite Season/1.cbz", *numbered(samplePages("The last letter")))
        phone.addComics()
        phone.read("Kite Season", 0, 1, 0.3)
        phone.start()
        phone.tap("Kite Season", first = true)
        phone.waitFor("Continue chapter 1")
        phone.settle(12)
        val id = phone.series("Kite Season").id
        val covers = graph.library.covers
        assertWithMessage("the page has loaded the large picture").that(covers.inMemory(covers.scene(id), phone.series("Kite Season").scene)).isNotNull()
        val red = Bitmap.createBitmap(1080, 1500, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 20, 20)) }.jpeg()
        // The library has looked for this picture before it was there. On Windows that leaves an empty file, which can only be replaced when it is let go.
        compose.waitUntil(20_000) {
            System.gc()
            covers.savePlace(id, red, 0.3)
        }
        // It would take a slow phone a while to read it.
        assertThat(covers.place(id).delete()).isTrue()
        phone.film("library-comes-back") { phone.ask { it.onBackPressedDispatcher.onBackPressed() } }
        val seen = phone.screen().getPixel(360, 200)
        assertThat(Color.red(seen)).isGreaterThan(Color.green(seen) + 80)
    }

    private companion object {
        const val DAY = 24 * 3_600_000L
        val TITLES = listOf("Salt Tower", "Orbit Club", "Glass Harbor", "Paper Tigers", "Winter Line")
    }
}
