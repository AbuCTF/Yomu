package io.github.abuctf.yomu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ComicFiles
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.SoftCopies
import io.github.abuctf.yomu.data.measure
import io.github.abuctf.yomu.reader.LoadedChapter
import io.github.abuctf.yomu.reader.Pictures
import io.github.abuctf.yomu.reader.Tile
import io.github.abuctf.yomu.reader.drawPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
        scope.stop()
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
            withTimeout(60_000) { while (!pictures.isDone()) delay(5) }
            for (tile in wanted) assertWithMessage("page $page, piece ${tile.index}").that(pictures.has(tile)).isTrue()
            assertThat(pictures.used()).isAtMost(budget)
        }
    }

    @Test
    fun `a few very large scans don't fill the memory with their files`() = test {
        val page = samplePages("The last letter")[0]
        // Decoders don't look at what comes after the picture.
        val file = temporary.root.putCbz("scans.cbz", *Array(8) { "$it.jpg" to page + ByteArray(8 shl 20) })
        val row = Chapter(seriesId = 1, key = "2", position = 1, fileName = "scans.cbz", kind = Kind.ZIP, place = Uri.fromFile(file).toString(), addedAt = 0)
        val opened = ComicFiles(context).open(row)
        val scans = LoadedChapter(row, opened, opened.measure())
        val pictures = Pictures(scope, 80_000_000L, inGraphicsMemory = false)
        // There and back again, so that a page is needed whose file is gone from the memory.
        for (i in listOf(0, 1, 2, 3, 4, 5, 6, 7, 0)) {
            val tiles = (0 until Tiles.count(scans.pages[i].note.size!!.height)).map { Tile(scans.pages[i], it, if (i == 0) 2 else 1) }
            pictures.want(tiles)
            withTimeout(60_000) { while (!pictures.isDone()) delay(5) }
            assertThat(tiles.all(pictures::has)).isTrue()
            assertThat(pictures.usedByFiles()).isAtMost(Pictures.MOST_FILES)
        }
        assertThat(scans.pages.mapNotNull { it.note.trouble }).isEmpty()
        scans.close()
    }

    private fun Bitmap.color(rows: IntRange): List<Int> {
        val all = IntArray(width * rows.count()).also { getPixels(it, 0, width, 0, rows.first, width, rows.count()) }
        return listOf(16, 8, 0).map { shift -> all.sumOf { (it shr shift and 255).toLong() }.div(all.size).toInt() }
    }

    private fun assertAlike(what: String, seen: List<Int>, page: List<Int>) = seen.zip(page).forEach { (a, b) -> assertWithMessage("$what: $seen and $page").that(a).isIn(b - 14..b + 14) }

    @Test
    fun `whoever scrolls faster than the phone reads sees a soft copy of each page`() = test {
        val copies = SoftCopies(temporary.newFolder("copies"))
        copies.make(1, chapter.pages.map { page -> page.file!!::read })
        val copy = copies.read(1, 4L shl 20)!!
        assertThat(copy.bytes).isAtMost(4L shl 20)
        chapter.soft = copy
        val pictures = Pictures(scope, 40_000_000L, inGraphicsMemory = false)
        for (i in listOf(0, 57, 58, 199)) {
            val page = chapter.pages[i]
            val whole = page.file!!.read().let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            val screen = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(screen.asImageBitmap()), Size(360f, 640f)) {
                drawPage(page, page.note.size!!, 0f, 360f, 1, pictures) { row -> row * 640f / page.note.size!!.height }
            }
            for (half in 0..1) assertAlike("page $i, half $half", screen.color(half * 320 until (half + 1) * 320), whole.color(half * whole.height / 2 until (half + 1) * whole.height / 2))
        }
    }

    @Test
    fun `a chapter whose small copy ends the app three times stays without one`() = test {
        val folder = temporary.newFolder("copies")
        val copies = SoftCopies(folder)
        val pages: List<(() -> ByteArray)?> = listOf({ throw OutOfMemoryError("as if Android had ended the app") })
        repeat(3) {
            assertThat(copies.isDone(1)).isFalse()
            try {
                copies.make(1, pages)
            } catch (_: OutOfMemoryError) {
                // Nobody is left to write anything down.
            }
        }
        assertThat(copies.isDone(1)).isTrue()
        assertThat(copies.read(1, 4L shl 20)).isNull()
        // A new file under the same chapter begins anew, and pages that aren't there leave no room in it.
        copies.forget(1)
        copies.make(1, listOf(null, chapter.pages[0].file!!::read, { "no picture".toByteArray() }))
        copies.read(1, 4L shl 20)!!.let { copy -> assertThat((0..2).map { copy.rowsOf(it) == null }).containsExactly(true, false, true).inOrder() }
        copies.keepOnly(listOf(2))
        assertThat(folder.list()).isEmpty()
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
