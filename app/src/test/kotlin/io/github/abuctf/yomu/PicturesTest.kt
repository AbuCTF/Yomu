package io.github.abuctf.yomu

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ComicFiles
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.measure
import io.github.abuctf.yomu.reader.LoadedChapter
import io.github.abuctf.yomu.reader.Pictures
import io.github.abuctf.yomu.reader.Tile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import yomu.comic.Tiles
import java.util.Random

/** What the reader keeps in memory while someone throws a long chapter around. */
@RunWith(AndroidJUnit4::class)
class PicturesTest {
    @get:Rule val temporary = TemporaryFolder()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var chapter: LoadedChapter

    /** 200 pages, 280,000 pixels high. */
    @Before
    fun open() {
        val pages = samplePages("The last letter")
        val file = temporary.root.putCbz("long.cbz", *(1..200).map { "%03d.jpg".format(it) to pages[it % pages.size] }.toTypedArray())
        val row = Chapter(seriesId = 1, key = "1", position = 0, fileName = "long.cbz", kind = Kind.ZIP, place = Uri.fromFile(file).toString(), addedAt = 0)
        val opened = ComicFiles(context).open(row)
        chapter = LoadedChapter(row, opened, opened.measure())
    }

    @After
    fun close() {
        scope.cancel()
        chapter.close()
    }

    private fun tilesFrom(page: Int, count: Int = 8) = chapter.pages.drop(page).flatMap { p -> (0 until Tiles.count(p.note.size!!.height)).map { Tile(p, it, 1) } }.take(count)

    @Test
    fun `a chapter of 280,000 pixels stays within its share of the memory, and what is on the screen always arrives`() = test {
        val budget = 40_000_000L
        val pictures = Pictures(scope, budget, inGraphicsMemory = false)
        val random = Random(7)
        repeat(300) {
            pictures.want(tilesFrom(random.nextInt(195)))
            delay(random.nextInt(12).toLong())
            assertThat(pictures.used()).isAtMost(budget + 6_000_000)
        }
        for (page in listOf(0, 199, 100, 3)) {
            val wanted = tilesFrom(page)
            pictures.want(wanted)
            withTimeout(5000) { while (!pictures.isDone()) delay(5) }
            for (tile in wanted) assertWithMessage("page $page, piece ${tile.index}").that(pictures.has(tile)).isTrue()
            assertThat(pictures.used()).isAtMost(budget)
        }
    }

    @Test
    fun `closing the chapter in the middle of it doesn't call its pages damaged`() = test {
        val pictures = Pictures(scope, 40_000_000L, inGraphicsMemory = false)
        repeat(20) {
            pictures.want(tilesFrom(it * 9))
            delay(3)
        }
        chapter.close()
        delay(200)
        assertThat(chapter.pages.mapNotNull { it.note.trouble }).isEmpty()
    }
}
