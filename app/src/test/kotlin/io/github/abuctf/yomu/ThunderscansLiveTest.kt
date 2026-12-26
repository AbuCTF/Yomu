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
import yomu.comic.ImageSize
import yomu.comic.Shape
import yomu.engine.Clock
import yomu.engine.FileDisk
import yomu.engine.HttpFetcher
import yomu.engine.Net

/**
 * The Thunderscans chapter end to end, over the real line. Skipped unless asked for:
 * `YOMU_THUNDERSCANS=1 ./gradlew :app:testDebugUnitTest --tests "*ThunderscansLiveTest*"`.
 */
@RunWith(AndroidJUnit4::class)
class ThunderscansLiveTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun `the first chapter arrives whole, in the order the site lists it, as a strip`() = runBlocking {
        assumeTrue(System.getenv("YOMU_THUNDERSCANS") != null)
        val context: Context = ApplicationProvider.getApplicationContext()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val db = Db.inMemory(context)
        val folder = temporary.newFolder("chapters")
        val clock = object : Clock {
            override fun running() = System.nanoTime() / 1_000_000
            override fun wall() = System.currentTimeMillis()
        }
        val graph = Graph(context, db, scope, graphicsMemory = false, vault = TestVault(), hardware = { http ->
            Hardware(MutableStateFlow(Net(online = true)), clock, FileDisk(folder.toPath()), folder, 1, HttpFetcher(http))
        })
        try {
            scope.launch { graph.downloads.work() }
            val item = graph.shelf.items.value.first { it.id == "thunderscans-chaebol" }
            val offer = graph.downloads.look(item.series.card)
            val chapter = offer.list.chapters.first { it.number == "1" }
            val id = graph.downloads.take(offer, Keep.PICKED, newToo = false, picked = setOf(chapter.key))
            val row = withTimeoutOrNull(120_000) {
                graph.library.chapters(id).first { rows -> rows.any { it.chapter.download == chapter.key && it.chapter.state == State.READY } }
            }
            assertWithMessage("chapter 1 did not become ready").that(row).isNotNull()
            val done = row!!.first { it.chapter.download == chapter.key }.chapter
            assertWithMessage("pages").that(done.pages).isEqualTo(18)
            assertWithMessage("state").that(done.state).isEqualTo(State.READY)
            assertWithMessage("shape").that(graph.library.seriesNow(id)!!.shape).isEqualTo(Shape.STRIP)

            // Chapter 1 starts with 0013 and ends with 0012. The pages must keep that order.
            val pages = graph.downloads.pages(done.place)
            assertWithMessage("pages on the phone").that(pages).hasSize(18)
            assertWithMessage("first page").that(pages.first().size).isEqualTo(ImageSize(800, 8066))
            assertWithMessage("last page").that(pages.last().size).isEqualTo(ImageSize(800, 1133))
        } finally {
            scope.stop()
            db.close()
        }
    }
}
