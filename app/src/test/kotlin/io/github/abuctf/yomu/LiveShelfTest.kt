package io.github.abuctf.yomu

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.Hardware
import io.github.abuctf.yomu.downloads.download
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import yomu.engine.Clock
import yomu.engine.FileDisk
import yomu.engine.HttpFetcher
import yomu.engine.Net
import yomu.source.ChapterKey

/**
 * The only test that goes to the internet, so it only runs for somebody who asks for it:
 * `YOMU_LIVE=1 ./gradlew :app:testDebugUnitTest --tests "*LiveShelfTest*"`. It takes the shortest chapter of every free
 * comic from where it really is, with the pace and the patience of the app, and writes what came to `build/live-shelf.txt`.
 * With `YOMU_LIVE=large` whole books in one file come too, about 70 MB more.
 */
@RunWith(AndroidJUnit4::class)
class LiveShelfTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `the shortest chapter of every free comic arrives whole`() = runBlocking {
        assumeTrue(System.getenv("YOMU_LIVE") != null)
        val most = if (System.getenv("YOMU_LIVE") == "large") Long.MAX_VALUE else MOST
        val context: Context = ApplicationProvider.getApplicationContext()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val db = Db.open(context, "live.db")
        val folder = temporary.newFolder("chapters")
        val clock = object : Clock {
            override fun running() = System.nanoTime() / 1_000_000
            override fun wall() = System.currentTimeMillis()
        }
        val graph = Graph(context, db, scope, graphicsMemory = false, vault = TestVault(), hardware = { http ->
            Hardware(MutableStateFlow(Net(online = true)), clock, FileDisk(folder.toPath()), folder, 1, HttpFetcher(http))
        })
        val report = File("build/live-shelf.txt").apply { writeText("") }
        fun say(line: String) = report.appendText("$line\n")
        val failed = mutableListOf<String>()
        try {
            scope.launch { graph.downloads.work() }
            val wanted = HashMap<ChapterKey, Triple<String, Long, Long>>()
            for (item in graph.shelf.items.value) {
                val title = item.series.card.title
                try {
                    val offer = graph.downloads.look(item.series.card)
                    // Without "large", a whole book in one file is left out. Whether those can be had shows with a smaller one.
                    val chapter = offer.list.chapters.filter { (it.bytes ?: 0) < most }.minByOrNull { it.pageCount ?: Int.MAX_VALUE }
                    if (chapter == null) { say("$title: left out, too large"); continue }
                    val id = graph.downloads.take(offer, Keep.PICKED, newToo = false, picked = setOf(chapter.key))
                    wanted[chapter.key] = Triple("$title, ${chapter.title}, ${chapter.pageCount} pages", id, System.nanoTime())
                } catch (e: Exception) {
                    failed += title
                    say("$title: ${e.javaClass.simpleName} ${e.message}")
                }
            }
            withTimeoutOrNull(TIME) {
                for ((key, what) in wanted) launch {
                    val (words, id, since) = what
                    graph.library.chapters(id).first { rows -> rows.any { it.chapter.download == key && it.chapter.state == State.READY } }
                    say("$words: ready after ${(System.nanoTime() - since) / 1_000_000_000} s, cover ${if (graph.library.covers.cover(id).exists()) "here" else "missing"}")
                }
            }
            for ((key, what) in wanted) {
                val row = graph.library.chapters(what.second).first().first { it.chapter.download == key }.chapter
                if (row.state == State.READY) continue
                failed += what.first
                val status = graph.downloads.status.value[key]
                say("${what.first}: ${row.state}, ${status?.done} of ${status?.total}, ${status?.why}")
            }
        } finally {
            scope.stop()
            db.close()
        }
        assertWithMessage(report.readText()).that(failed).isEmpty()
    }

    private companion object {
        const val MOST = 12L shl 20
        const val TIME = 9 * 60 * 1000L
    }
}
