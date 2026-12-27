package io.github.abuctf.yomu

import android.content.Context
import android.net.Uri
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.download
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import yomu.engine.Net
import yomu.engine.Why

/** A chapter that its site shows, but doesn't hand out. */
@RunWith(AndroidJUnit4::class)
class RefusedTest {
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
        source.put("The Lantern Courier", *listOf("The last letter", "The bridge is out", "The wrong address").mapIndexed { i, name -> "${i + 1}. $name" to samplePages("The last letter").map { it.named("$i") } }.toTypedArray())
        phone.size(360, 1200)
    }

    @After
    fun tearDown() {
        phone.close()
        source.close()
    }

    private suspend fun until(what: suspend () -> Boolean) = withTimeout(60_000) { while (!what()) delay(20) }
    private fun id(number: Int) = source.series.getValue("The Lantern Courier")[number - 1].id
    private fun chapter(number: Int) = phone.chapters("The Lantern Courier")[number - 1]
    private fun status(number: Int) = graph.downloads.status.value[chapter(number).download!!]

    /** The comic is in the library, all is here that may be, and the chapters that are [locked] have been turned down. */
    private suspend fun take(vararg locked: Int) {
        source.locked += locked.map(::id)
        phone.startInLibrary()
        graph.downloads.take(graph.downloads.look(source.search("lantern").items.single()), Keep.ALL, newToo = true)
        until { (1..3).all { if (it in locked) status(it)?.why == Why.NOT_ALLOWED && status(it)?.active == false else chapter(it).state == State.READY } }
        phone.settle()
    }

    private fun opened(): Uri? = shadowOf(context as android.app.Application).nextStartedActivity?.data

    private fun opensSite(number: Int) {
        while (opened() != null) Unit
        phone.tap("Open it on its site")
        assertThat(opened()).isEqualTo(Uri.parse("https://comics.example/read/${id(number)}"))
    }

    /** What somebody who has the screen read aloud can do with the rows on it. */
    private fun acts(): List<String> = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNodes().flatMap { node -> node.config[SemanticsActions.CustomActions].map { it.label } }

    @Test
    fun `the first page of a refused chapter leads to its site, and asks again`() = test {
        take(1)
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Read chapter 1")
        phone.waitFor("The site won’t open this chapter. It may be locked there, or only for members.")
        phone.shoot("refused-first")
        opensSite(1)
        source.locked.clear()
        phone.tap("Try again")
        until { chapter(1).state == State.READY }
        until {
            phone.settle(2)
            !phone.sees("Open it on its site")
        }
    }

    @Test
    fun `a refused chapter says so too while the downloads are paused`() = test {
        take(1)
        graph.downloads.pause(true)
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Read chapter 1")
        phone.waitFor("The site won’t open this chapter")
        assertThat(phone.sees("Try again")).isTrue()
        assertThat(phone.sees("Downloads are paused")).isFalse()
        assertThat(compose.onAllNodesWithText("Go on").fetchSemanticsNodes()).isEmpty()
    }

    @Test
    fun `the end of a chapter says that the next one is refused, with both ways on`() = test {
        take(2)
        phone.read("The Lantern Courier", 0, page = 7, part = 0.99)
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Continue chapter 1")
        phone.settle()
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        phone.waitFor("The site won’t open this chapter")
        phone.shoot("refused-next")
        assertThat(phone.sees("Try again")).isTrue()
        assertThat(phone.sees("Open it on its site")).isTrue()
    }

    @Test
    fun `the list of the downloads and the page of the comic can ask for it again`() = test {
        take(2)
        phone.tap("Downloads")
        phone.waitFor("Chapter 2, the site won’t open it")
        phone.shoot("refused-downloads")
        opensSite(2)
        source.lookedUp.clear()
        phone.tap("Try again")
        until { id(2) in source.lookedUp }
        until { status(2)?.why == Why.NOT_ALLOWED && status(2)?.active == false }
        phone.tap("Library")
        phone.tap("The Lantern Courier", first = true)
        phone.waitFor("Chapter 2, the site won’t open this chapter")
        phone.shoot("refused-row")
        assertThat(acts()).contains("Try again")
        val more = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions)).fetchSemanticsNodes().firstNotNullOf { node ->
            node.config[SemanticsActions.CustomActions].takeIf { all -> all.any { it.label == "Try again" } }?.first { it.label == "More about this chapter" }
        }
        phone.ask { more.action() }
        phone.waitFor("Open it on its site")
        phone.shoot("refused-sheet")
        opensSite(2)
        phone.closeSheet()
        source.locked.clear()
        phone.tap("Try again")
        until { chapter(2).state == State.READY }
    }

    @Test
    fun `a chapter that only waits for the internet has no way to its site`() = test {
        source.most = 0
        phone.startInLibrary()
        graph.downloads.take(graph.downloads.look(source.search("lantern").items.single()), Keep.ALL, newToo = true)
        phone.tap("The Lantern Courier", first = true)
        phone.tap("Read chapter 1")
        phone.hardware.net.value = Net(online = false)
        phone.waitFor("No internet right now")
        assertThat(phone.sees("Open it on its site")).isFalse()
    }
}
