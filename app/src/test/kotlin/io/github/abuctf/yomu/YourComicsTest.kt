package io.github.abuctf.yomu

import android.content.Context
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.filesLeaving
import io.github.abuctf.yomu.downloads.openedFiles
import io.github.abuctf.yomu.downloads.removeOpened
import io.github.abuctf.yomu.library.nowOf
import io.github.abuctf.yomu.library.words
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith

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
    private suspend fun until(what: suspend (List<SeriesRow>) -> Boolean) = withTimeout(30_000) { graph.library.shelf.first { what(it) } }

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
    fun `a cover says what can be read right now`() {
        fun row(total: Int = 10, read: Int = 0, ready: Int = 0, unchecked: Int = 0) = SeriesRow(comic(1).series, total, read, ready, 0, 0, unchecked, 0, 0, true)
        assertThat(row(ready = 7).words()).isEqualTo("7 ready to read")
        assertWithMessage("the number would count up by itself").that(row(total = 300, ready = 7, unchecked = 293).words()).isEqualTo("300 chapters")
        assertThat(row().words()).isEqualTo("Not on this phone")
        assertThat(row(read = 10).words(here = 8)).isEqualTo("8 on this phone")
        assertThat(row(read = 10).words(here = 0)).isEqualTo("Not on this phone")
    }

    @Test
    fun `the filters are only there if they would show something`() = test {
        phone.startInLibrary()
        for (title in TITLES) take(title)
        until { all -> all.size == TITLES.size && all.all { it.ready == 4 } }
        phone.waitFor("All 5")
        assertThat(phone.sees("New")).isFalse()
        assertThat(phone.sees("Finished")).isFalse()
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
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Stop all"))
        phone.tap("Stop all")
        phone.waitFor("4 downloads stopped")
        assertThat(graph.downloads.status.value.values.none { it.state == yomu.engine.State.WANTED }).isTrue()
        phone.tap("Undo")
        withTimeout(10_000) { graph.downloads.status.first { all -> all.values.count { it.state == yomu.engine.State.WANTED } == 4 } }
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
        withTimeout(20_000) { while (context.filesDir.walk().none { "Moonlit" in it.name }) kotlinx.coroutines.delay(20) }
        phone.settle(12)
        // Out of the reader, and then off the page of its comic.
        phone.back()
        phone.back()
        phone.tap("Library")
        phone.press("Settings")
        compose.onNodeWithText("Storage").performScrollTo().performClick()
        phone.waitFor("1 read, 3 to read")
        phone.waitFor("1 chapter. You can undo this for 10 seconds.")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Opened from other apps"))
        phone.tap("Opened from other apps")
        phone.waitFor("Moonlit 04")
        phone.tap("Remove 1 file", first = true)
        phone.waitFor("Undo")
        compose.waitUntil(10_000) { !phone.sees("Opened from other apps") }
        phone.tap("Undo")
        phone.waitFor("Opened from other apps")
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
        val opened = openedFiles(graph, graph.library.shelf.first())
        val copy = opened.single().file
        val line = kotlinx.coroutines.CompletableDeferred<Notice>()
        removeOpened(graph, opened) { line.complete(it) }
        val notice = withTimeout(10_000) { line.await() }
        assertThat(copy in filesLeaving.value).isTrue()
        phone.handOver(file)
        withTimeout(20_000) {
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

    private companion object {
        val TITLES = listOf("Salt Tower", "Orbit Club", "Glass Harbor", "Paper Tigers", "Winter Line")
    }
}
