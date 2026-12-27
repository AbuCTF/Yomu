package io.github.abuctf.yomu

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.KeyEvent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ComicFiles
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.SoftCopies
import io.github.abuctf.yomu.data.measure
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.reader.LoadedChapter
import io.github.abuctf.yomu.reader.Page
import io.github.abuctf.yomu.reader.Pictures
import io.github.abuctf.yomu.reader.Tile
import io.github.abuctf.yomu.reader.drawPage
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import yomu.comic.Shape
import yomu.comic.Tiles

/** The reader as pictures in app/build/shots, with the real comics. Nothing is compared: a person looks at them. */
@RunWith(AndroidJUnit4::class)
class ReaderShotsTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val source = TestSource()
    private val free = RealShelf(source)
    private lateinit var phone: Phone
    private val pepper = "Pepper&Carrot"
    private val kites = "Kite Season"

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(ApplicationProvider.getApplicationContext())
        phone = Phone(compose, temporary.newFolder("Comics"), source, free = free)
        val chapters = listOf(pages("ep01_Potion-of-Flight", 5), pages("ep02_Rainbow-potions", 7), pages("ep03_The-secret-ingredients", 9))
        val names = listOf("The Potion of Flight", "Rainbow Potions", "The Secret Ingredients")
        free.fill(source) { count -> List(count) { i -> "${i + 1}. ${names.getOrNull(i) ?: MORE[i % MORE.size]}" to (chapters.getOrNull(i) ?: chapters[i % 3].take(3)) } }
        val book = samplePages("First wind")
        source.put(kites, *List(5) { i -> "${i + 1}. ${listOf("First wind", "The tower", "Rain", "The second key", "Home")[i]}" to List(24) { book[it % book.size].named("$i $it") } }.toTypedArray())
        phone.size(360, 800)
    }

    @After
    fun tearDown() {
        phone.close()
        source.close()
    }

    /** Pages of the comics inside the app. */
    private fun pages(at: String, count: Int): List<ByteArray> =
        (1..count).mapNotNull { n -> javaClass.getResourceAsStream("/yomu/shelf/inside/peppercarrot/en/$at/${"%03d".format(n)}.webp")?.use { it.readBytes() } }

    private suspend fun until(what: suspend () -> Boolean) = withTimeout(60_000) { while (!what()) delay(20) }
    private fun here(title: String, number: Int): Int = phone.graph.downloads.status.value[phone.chapters(title)[number - 1].download!!]?.done ?: 0

    private suspend fun download(title: String, count: Int, wait: Boolean = true) {
        val downloads = phone.graph.downloads
        val offer = downloads.look(source.search(title).items.first { it.title == title })
        downloads.begin(offer, offer.list.chapters.take(count).mapTo(HashSet()) { it.key }, null)
        if (wait) withTimeout(60_000) { phone.graph.library.shelf.first { shelf -> shelf.any { it.series.title == title && it.ready + it.flawed + it.read >= count } } }
        if (title == pepper) phone.graph.library.chooseShape(phone.series(title).id, Shape.STRIP)
    }

    private fun read(title: String, chapter: Int, page: Int, part: Double) {
        phone.read(title, chapter, page, part)
        phone.tap("Library", first = true)
        phone.tap(title, first = true)
        phone.tap("Continue", first = true)
    }

    private fun tapMiddle() {
        compose.onRoot().performTouchInput {
            down(center)
            up()
        }
        phone.settle()
    }

    /** The end of the last page, and then all of what is below it. */
    private fun toEnd() {
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        phone.key(KeyEvent.KEYCODE_SPACE)
        phone.settle()
    }

    @Test
    fun `a strip and its controls`() = test {
        phone.start()
        download(pepper, 3)
        read(pepper, 0, 2, 0.43)
        phone.shoot("reader")
        phone.film("reader-tap") {
            compose.onRoot().performTouchInput {
                down(center)
                up()
            }
        }
        phone.shootAll("reader-controls")
        phone.size(800, 360)
        phone.shoot("reader-lying")
        phone.size(360, 800)
        val slider = compose.onNode(hasContentDescription("Place in the chapter"))
        slider.performTouchInput {
            down(Offset(width * 0.42f, centerY))
            moveTo(Offset(width * 0.6f, centerY))
            moveTo(Offset(width * 0.81f, centerY))
        }
        phone.shoot("reader-dragging")
        slider.performTouchInput { moveTo(Offset(width * 1f, centerY)) }
        phone.shoot("reader-dragging-end")
        slider.performTouchInput { up() }
        phone.settle(12)
        assertWithMessage("a jump to the end reads nothing, also in a short chapter").that(phone.progress(pepper, 0)!!.finished).isFalse()

        phone.press("Chapters")
        phone.shootAll("reader-chapters")
    }

    @Test
    fun `the sheet with the settings`() = test {
        phone.start()
        download(pepper, 3)
        read(pepper, 0, 2, 0.43)
        tapMiddle()
        phone.press("Reading settings")
        phone.shootAll("reader-settings")
        val slider = compose.onAllNodes(hasContentDescription("Brightness")).onLast()
        slider.performTouchInput {
            down(Offset(width * 0.8f, centerY))
            moveTo(Offset(width * 0.5f, centerY))
        }
        phone.shoot("reader-settings-brightness")
        slider.performTouchInput {
            moveTo(Offset(width * 1f, centerY))
        }
        phone.shoot("reader-settings-brightness-most")
        slider.performTouchInput { up() }
        phone.settle(12)
        phone.size(320, 640, text = 1.5f)
        val warmth = compose.onAllNodes(hasContentDescription("Warmth")).onLast()
        warmth.performScrollTo()
        warmth.performTouchInput {
            down(Offset(width * 0.3f, centerY))
            moveTo(Offset(width * 0.6f, centerY))
        }
        phone.shoot("reader-settings-warmth-small-large")
        warmth.performTouchInput {
            moveTo(Offset(0f, centerY))
            up()
        }
        phone.size(360, 800)
        phone.settle(12)
        phone.tap("Page by page")
        phone.shoot("reader-settings-pages")
        phone.size(800, 1280)
        phone.shoot("reader-settings-pages-800")
    }

    @Test
    fun `a strip that is thrown faster than the phone reads`() = test {
        val file = temporary.root.putCbz("soft.cbz", *numbered(pages("ep03_The-secret-ingredients", 9)))
        val row = Chapter(id = 1, seriesId = 1, key = "1", position = 0, fileName = "soft.cbz", kind = Kind.ZIP, place = Uri.fromFile(file).toString(), addedAt = 0)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val opened = ComicFiles(context).open(row)
        val chapter = LoadedChapter(row, opened, opened.measure())
        val copies = SoftCopies(temporary.newFolder("copies"))
        copies.make(1, chapter.pages.map { it.file!!::read })
        chapter.soft = copies.read(1, 4L shl 20)
        // Nobody reads the first page here, as if it were still on its way out of the file.
        val scope = CoroutineScope(Dispatchers.Default)
        val pictures = Pictures(scope, 40_000_000L, inGraphicsMemory = false)
        val (first, second) = chapter.pages.drop(1)
        val screen = Bitmap.createBitmap(720, 1600, Bitmap.Config.ARGB_8888)
        fun high(page: Page) = page.note.size!!.let { it.height * 720f / it.width }
        pictures.want((0 until Tiles.count(second.note.size!!.height)).map { Tile(second, it, 1) })
        until { pictures.isDone() }
        CanvasDrawScope().draw(Density(2f), LayoutDirection.Ltr, Canvas(screen.asImageBitmap()), Size(720f, 1600f)) {
            val top = 900 - high(first)
            for ((page, y) in listOf(first to top, second to 900f)) drawPage(page, page.note.size!!, 0f, 720f, 1, pictures) { y + it * high(page) / page.note.size!!.height }
        }
        File("build/shots/reader-soft.png").outputStream().use { screen.compress(Bitmap.CompressFormat.PNG, 100, it) }
        scope.stop()
        chapter.close()
    }

    @Test
    fun `several pages that are missing`() = test {
        for (page in 2..4) source.refused["${source.series.getValue(pepper)[0].id}/$page"] = 404
        phone.hardware.second = 1_000
        phone.start()
        download(pepper, 1)
        read(pepper, 0, 1, 0.3)
        phone.shootAll("reader-missing-pages")
        phone.graph.library.chooseShape(phone.series(pepper).id, Shape.PAGES)
        // Until it is a book, the key would move the strip.
        phone.waitFor("Page 1 of 5")
        phone.key(KeyEvent.KEYCODE_SPACE)
        assertThat(phone.sees("Pages 2 to 4 are missing")).isTrue()
        phone.shoot("reader-missing-pages-one")
    }

    @Test
    fun `the end of a chapter`() = test {
        phone.start()
        download(pepper, 3)
        read(pepper, 0, 4, 0.9)
        toEnd()
        phone.shootAll("reader-end")
        phone.tap("Get the next 10", first = true)
        phone.shoot("reader-end-asked")
    }

    @Test
    fun `where two chapters of one endless strip meet`() = test {
        phone.graph.settings.change { it.copy(flow = true) }
        phone.start()
        download(pepper, 3)
        read(pepper, 0, 1, 0.3)
        until {
            phone.settle(1)
            phone.below() > 5000
        }
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        phone.scroll(900f)
        phone.shootAll("reader-seam")
    }

    @Test
    fun `the end of a chapter whose next one is on its way`() = test {
        phone.start()
        source.letThrough(pepper, 1, 9)
        download(pepper, 6, wait = false)
        until { phone.graph.library.shelf.first().any { it.series.title == pepper && it.ready > 0 } }
        read(pepper, 0, 4, 0.9)
        source.speed = 60_000
        source.letThrough(pepper, 2, 3)
        until { here(pepper, 2) == 3 }
        toEnd()
        phone.shootAll("reader-end-arriving")
    }

    @Test
    fun `after the last chapter of a comic that goes on`() = test {
        source.series[pepper] = source.series.getValue(pepper).take(3)
        phone.start()
        download(kites, 2)
        read(kites, 0, 2, 0.1)
        phone.settle(20)
        phone.back()
        phone.back()
        download(pepper, 3)
        read(pepper, 2, 8, 0.97)
        toEnd()
        assertThat(phone.sees("You’re up to date")).isTrue()
        phone.shootAll("reader-last-up-to-date")
    }

    @Test
    fun `after the last chapter of a comic that has ended`() = test {
        source.series[pepper] = source.series.getValue(pepper).take(3)
        source.finished += pepper
        phone.start()
        download(pepper, 3)
        phone.read(pepper, 0, 0, 1.0, finished = true)
        phone.read(pepper, 1, 0, 1.0, finished = true)
        read(pepper, 2, 8, 0.97)
        toEnd()
        assertThat(phone.sees("You’ve read all 3 chapters of $pepper.")).isTrue()
        phone.shoot("reader-last-finished")
    }

    @Test
    fun `after the last file`() = test {
        samples.copyRecursively(phone.card)
        phone.addComics()
        phone.read(kites, phone.chapters(kites).lastIndex, 0, 0.1)
        phone.start()
        phone.tap("Continue")
        phone.key(KeyEvent.KEYCODE_MOVE_END)
        phone.key(KeyEvent.KEYCODE_SPACE)
        phone.waitFor("That was the last file")
        phone.shoot("reader-last-file")
    }

    @Test
    fun `a chapter without a single page yet`() = test {
        phone.start()
        source.letThrough(pepper, 1, 0)
        download(pepper, 1, wait = false)
        until { phone.graph.library.shelf.first().any { it.series.title == pepper } }
        phone.tap("Library")
        phone.tap(pepper, first = true)
        phone.tap("Read chapter 1", first = true)
        phone.shootAll("reader-nothing-yet")
    }

    @Test
    fun `a page that is missing`() = test {
        source.refused["${source.series.getValue(pepper)[0].id}/2"] = 404
        phone.hardware.second = 1_000
        phone.start()
        download(pepper, 1)
        read(pepper, 0, 1, 0.3)
        phone.shootAll("reader-missing-page")
    }

    @Test
    fun `a book from right to left`() = test {
        phone.start()
        download(kites, 5)
        phone.graph.library.chooseShape(phone.series(kites).id, Shape.PAGES)
        phone.graph.library.chooseDirection(phone.series(kites).id, true)
        read(kites, 3, 8, 0.35)
        tapMiddle()
        phone.shootAll("reader-right-to-left")
        compose.onNode(hasContentDescription("Place in the chapter")).performTouchInput {
            down(Offset(width * 0.6f, centerY))
            moveTo(Offset(width * 0.4f, centerY))
        }
        phone.shoot("reader-right-to-left-dragging")
        compose.onNode(hasContentDescription("Place in the chapter")).performTouchInput { up() }
        phone.size(1280, 800)
        phone.graph.settings.change { it.copy(twoPages = true) }
        phone.shoot("reader-two-1280")
    }


    private companion object {
        val MORE = listOf("The Potion Contest", "The Birthday Party", "The Wish", "Autumn Clearout", "The Remedy")
    }
}
