package io.github.abuctf.yomu

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.view.View
import android.widget.TextView
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.background.Notes
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.clockWords
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.widget.ArrivingWidget
import io.github.abuctf.yomu.widget.Art
import io.github.abuctf.yomu.widget.Book
import io.github.abuctf.yomu.widget.ContinueWidget
import io.github.abuctf.yomu.widget.Drawing
import io.github.abuctf.yomu.widget.Goes
import io.github.abuctf.yomu.widget.LastWidget
import io.github.abuctf.yomu.widget.Places
import io.github.abuctf.yomu.widget.Widget
import io.github.abuctf.yomu.widget.arrivingFace
import io.github.abuctf.yomu.widget.goOnFace
import io.github.abuctf.yomu.widget.iconOf
import io.github.abuctf.yomu.widget.lastFace
import io.github.abuctf.yomu.widget.squareOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.xmlpull.v1.XmlPullParser
import yomu.comic.Shape
import yomu.engine.Net

/** What the widgets say, and when, and what the icon of the app offers. */
@RunWith(AndroidJUnit4::class)
class WidgetsTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val source = TestSource()
    private lateinit var phone: Phone
    private val graph get() = phone.graph
    private val home get() = shadowOf(AppWidgetManager.getInstance(context))

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        phone = Phone(compose, temporary.newFolder("Comics"), source)
        ApplicationProvider.getApplicationContext<TestApp>().graph = graph
        val strip = samplePages("The last letter")
        source.put("Salt Tower", *List(5) { day -> "${day + 1}. ${NAMES[day]}" to strip.map { it.named("$day") } }.toTypedArray())
        phone.size(360, 800)
    }

    @After
    fun tearDown() {
        phone.close()
        source.close()
    }

    private suspend fun until(what: suspend () -> Boolean) = withTimeout(60_000) {
        while (!what()) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            delay(20)
        }
        // This home screen takes over one part of a widget after the other, and the button comes after the words. A real one shows all of it at once.
        delay(200)
    }

    private suspend fun take(title: String = "salt"): Long = graph.downloads.take(graph.downloads.look(source.search(title).items.single()), Keep.ALL, newToo = true)
    private suspend fun takeAll(title: String = "salt"): Long = take(title).also { id ->
        graph.downloads.work(500)
        until { graph.library.chaptersNow(id).all { it.state == State.READY } }
    }

    private fun place(kind: Class<out Widget>): Int = home.createWidget(kind, R.layout.widget_start)
    private fun line(id: Int): String? = home.getViewFor(id).findViewById<TextView>(R.id.widget_line)?.text?.toString()?.replace('\u00A0', ' ')
    private fun name(id: Int): String? = home.getViewFor(id).findViewById<View>(R.id.widget_picture)?.contentDescription?.toString()

    /** What a tap opens. */
    private fun leadsTo(id: Int, view: Int = android.R.id.background): Intent {
        shadowOf(context as android.app.Application).clearNextStartedActivities()
        home.getViewFor(id).findViewById<View>(view).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return shadowOf(context).nextStartedActivity
    }

    @Test
    fun `before anything is in the library, each leads to something to read`() = test {
        val both = listOf(place(ContinueWidget::class.java), place(ArrivingWidget::class.java))
        val last = place(LastWidget::class.java)
        until { (both + last).all { line(it) != null } }
        assertThat(line(last)).isEqualTo("Find something to read")
        assertThat(books(last)).isEmpty()
        for (height in listOf(80f, 100f, 200f)) assertWithMessage("where no comic says anything, the words stay").that(Drawing(context).places(graph.lastFace(), 336f, height, 2f).hasWords).isTrue()
        assertThat(leadsTo(last).getStringExtra(Notes.TO)).isEqualTo(Notes.DISCOVER)
        assertThat(both.map { name(it) to line(it) }).containsExactly("Nothing to continue yet" to "Find something to read", "Nothing is downloading" to "Chapters you download arrive here").inOrder()
        for (id in both) assertThat(leadsTo(id).getStringExtra(Notes.TO)).isEqualTo(Notes.DISCOVER)
        phone.start()
        phone.send(leadsTo(both[0]))
        phone.waitFor("Search for a title")
        phone.back()
        assertWithMessage("the same tab isn't there twice").that(phone.ask { it.isFinishing }).isTrue()
    }

    @Test
    fun `another app that knows the words of a widget leads nowhere`() = test {
        take()
        phone.start()
        graph.downloads.pause(true)
        val theirs = Intent(context, MainActivity::class.java).putExtra(Notes.TO, Notes.DOWNLOADS).putExtra(Notes.GO_ON, true)
        phone.send(theirs)
        // With one of ours after it, there is something to wait for.
        phone.send(shadowOf(graph.background.notes.open(1) { putExtra(Notes.TO, Notes.DISCOVER) }).savedIntent)
        phone.waitFor("Search for a title")
        assertThat(graph.downloads.engine.paused.value).isTrue()
    }

    @Test
    fun `it goes on in the chapter that was read last, and follows whoever reads on`() = test {
        val id = takeAll()
        val widget = place(ContinueWidget::class.java)
        until { line(widget) == "Chapter 1, on this phone" }
        graph.library.chooseShape(id, Shape.PAGES)
        phone.read("Salt Tower", 1, page = 2, part = 0.5)
        until { line(widget) == "Chapter 2, 3 of 6 pages read" }
        assertThat(name(widget)).isEqualTo("Salt Tower, High water")
        val second = phone.chapters("Salt Tower")[1].id
        for (view in listOf(android.R.id.background, R.id.widget_button)) leadsTo(widget, view).let {
            assertThat(it.getLongExtra(Notes.SERIES, 0) to it.getLongExtra(Notes.CHAPTER, 0)).isEqualTo(id to second)
        }
        // A long strip has no pages that anybody could count.
        graph.library.chooseShape(id, Shape.STRIP)
        until { line(widget) == "Chapter 2, 50% read" }
        for (chapter in 0..4) phone.read("Salt Tower", chapter, page = 5, part = 1.0, finished = true)
        until { line(widget) == "You’ve read all 5 chapters" }
        leadsTo(widget).let { assertThat(it.getLongExtra(Notes.SERIES, 0) to it.getLongExtra(Notes.CHAPTER, 0)).isEqualTo(id to 0L) }
        assertThat(leadsTo(widget, R.id.widget_button).getStringExtra(Notes.TO)).isEqualTo(Notes.DISCOVER)
    }

    /** What a screen reader says for each cover. */
    private fun books(id: Int): List<String> = BOOKS.map { home.getViewFor(id).findViewById<View>(it) }.filter { (it.parent as View).visibility == View.VISIBLE }.map { it.contentDescription.toString() }

    @Test
    fun `the last five comics stand side by side, and each goes on where somebody is by then`() = test {
        val names = List(6) { "Harbor Tales ${it + 1}" }
        for (name in names) source.put(name, *List(3) { "${it + 1}. Tale ${it + 1}" to samplePages("The last letter").map { page -> page.named("$name $it") } }.toTypedArray())
        val ids = names.associateWith { name ->
            takeAll(name).also {
                phone.read(name, 0, page = 5, part = 1.0, finished = true)
                delay(5)
            }
        }
        val widget = place(LastWidget::class.java)
        until { line(widget) != null }
        assertThat(books(widget)).containsExactlyElementsIn(names.drop(1).reversed().map { "$it, Chapter 2, on this phone" }).inOrder()
        assertThat(name(widget) to line(widget)).isEqualTo("Harbor Tales 6" to "Chapter 2, on this phone")
        assertThat(leadsTo(widget).getStringExtra(Notes.TO)).isEqualTo(Notes.LIBRARY)
        assertThat(home.getViewFor(widget).findViewById<View>(android.R.id.background).contentDescription.toString()).isEqualTo("Open Library")
        leadsTo(widget, R.id.widget_button).let { assertThat(it.getLongExtra(Notes.SERIES, 0) to it.getLongExtra(Notes.CHAPTER, 0)).isEqualTo(ids["Harbor Tales 6"] to phone.chapters("Harbor Tales 6")[1].id) }

        // The phone has frozen Yomu, and the widget doesn't know yet that somebody has read on.
        val tap = leadsTo(widget, R.id.widget_book_3)
        assertThat(tap.getLongExtra(Notes.SERIES, 0)).isEqualTo(ids["Harbor Tales 4"])
        phone.start()
        phone.read("Harbor Tales 4", 1, page = 5, part = 1.0, finished = true)
        phone.send(tap)
        assertThat(isReading()).isEqualTo(phone.chapters("Harbor Tales 4")[2].id)
        phone.back()

        // One where all is read makes room for the others.
        phone.read("Harbor Tales 4", 2, page = 5, part = 1.0, finished = true)
        assertThat((graph.lastFace().art as Art.Row).all.map { it.title }).containsExactly("Harbor Tales 6", "Harbor Tales 5", "Harbor Tales 3", "Harbor Tales 2", "Harbor Tales 1").inOrder()
        graph.library.remove(ids.getValue("Harbor Tales 6"))
        assertThat((graph.lastFace().art as Art.Row).all.last().said).isEqualTo("Harbor Tales 4, You’ve read all 3 chapters")
    }

    @Test
    fun `in every size as many comics as a finger can tell apart, and none lies over the words or another one`() = test {
        for (text in listOf(1f, 2f)) {
            phone.size(360, 800, text = text)
            val face = graph.lastFace().copy(art = Art.Row(List(5) { Book(it + 1L, "Harbor Tales", "Harbor Tales", ComicLight.of("Harbor Tales"), null, whole = false) }))
            for ((width, height) in listOf(336 to 182, 336 to 220, 276 to 200, 360 to 420, 560 to 300, 150 to 150, 110 to 80, 336 to 80, 336 to 100, 700 to 110)) {
                val drawing = Drawing(context)
                val at = drawing.places(face, width.toFloat(), height.toFloat(), 2f)
                val row = drawing.row(at, 2f)
                val what = "$width by $height with text of $text"
                assertWithMessage(what).that(row.size).isEqualTo(if (width >= 276) 5 else if (width == 150) (if (at.hasWords) 2 else 4) else 1)
                for ((i, one) in row.withIndex()) {
                    assertWithMessage(what).that(minOf(one.width, one.height)).isAtLeast(44f)
                    assertWithMessage(what).that(one.left >= 13.9f && one.top >= 13.9f && one.right <= width - 13.9f && one.bottom <= (if (at.hasWords) at.lineTop - 12 else height - 13.9f)).isTrue()
                    assertWithMessage(what).that(row.drop(i + 1).none { it.overlaps(one) }).isTrue()
                }
            }
        }
    }

    @Test
    fun `a cover that nobody may cut keeps its corners in the row too`() = test {
        takeAll()
        until { (graph.lastFace().art as Art.Row).all.single().shot != null }
        val face = graph.lastFace()
        val book = (face.art as Art.Row).all.single()
        fun corner(whole: Boolean): Boolean {
            val drawing = Drawing(context)
            val at = drawing.places(face.copy(art = Art.Row(listOf(book.copy(whole = whole)))), 336f, 220f, 4f)
            val place = drawing.row(at, 4f).first()
            val own = BitmapFactory.decodeFile(book.shot!!.file.path)
            val fit = minOf(place.width / own.width, place.height / own.height)
            val (x, y) = if (whole) place.left + (place.width - own.width * fit) / 2 to place.top + (place.height - own.height * fit) / 2 else place.left to place.top
            return drawing.draw(at, dim = false, 4f).getPixel((x * 4).toInt() + 3, (y * 4).toInt() + 3) != face.light.shine(false).page
        }
        assertThat(corner(whole = false) to corner(whole = true)).isEqualTo(false to true)
    }

    /** The chapter that is open now. */
    private suspend fun isReading(): Long? {
        until { graph.isReading.value }
        phone.settle()
        phone.leave()
        return graph.settings.leftOpen?.first
    }

    private val icon get() = context.getSystemService(ShortcutManager::class.java)

    @Test
    fun `the icon offers the comics that were read last, and the search`() = test {
        source.put("Moss Kingdom", "1. The gate" to samplePages("The last letter").map { it.named("moss") })
        val (moss, salt) = take("moss") to take("salt")
        phone.read("Salt Tower", 0, page = 5, part = 1.0, finished = true)
        graph.shortcuts.draw()
        assertThat(icon.dynamicShortcuts.sortedBy { it.rank }.map { "${it.shortLabel}" }).containsExactly("Salt Tower", "Moss Kingdom", "Search").inOrder()
        val (first, _, search) = icon.dynamicShortcuts.sortedBy { it.rank }
        phone.start()
        phone.send(search.intent!!)
        until { phone.sees("Search for a title") }
        phone.send(first.intent!!)
        assertWithMessage("the first one is read").that(isReading()).isEqualTo(phone.chapters("Salt Tower")[1].id)
        phone.back()

        // Somebody has put it on the home screen as well, and then takes the comic out of the library.
        icon.requestPinShortcut(first, null)
        assertThat(icon.pinnedShortcuts.map { it.id }).containsExactly("comic $salt")
        graph.library.remove(salt)
        graph.shortcuts.draw()
        assertThat(icon.dynamicShortcuts.map { "${it.shortLabel}" }).containsExactly("Moss Kingdom", "Search")
        assertThat(icon.dynamicShortcuts.first { it.id != "search" }.id).isEqualTo("comic $moss")
    }

    @Test
    fun `a comic on the home screen is switched off when it is taken out, also if the icon offers the same as before`() = test {
        val names = List(4) { "Harbor Tales ${it + 1}" }
        for (name in names) source.put(name, *List(2) { "${it + 1}. Tale ${it + 1}" to samplePages("The last letter").map { page -> page.named("$name $it") } }.toTypedArray())
        val ids = names.map { name ->
            take(name).also {
                phone.read(name, 0, page = 5, part = 1.0, finished = true)
                delay(5)
                graph.shortcuts.draw()
                if (name == names[0]) icon.requestPinShortcut(icon.dynamicShortcuts.first { one -> one.id == "comic $it" }, null)
            }
        }
        // This one doesn't say so by itself. But nothing can be made any more of one that is switched off.
        fun isOn() = try {
            icon.createShortcutResultIntent(icon.pinnedShortcuts.single { it.id == "comic ${ids[0]}" })
            true
        } catch (_: IllegalArgumentException) {
            false
        }
        fun offered() = icon.dynamicShortcuts.sortedBy { it.rank }.map { "${it.shortLabel}" }
        assertThat(isOn() to offered()).isEqualTo(true to listOf("Harbor Tales 4", "Harbor Tales 3", "Harbor Tales 2", "Search"))
        graph.library.remove(ids[0])
        graph.shortcuts.draw()
        assertThat(isOn() to offered()).isEqualTo(false to listOf("Harbor Tales 4", "Harbor Tales 3", "Harbor Tales 2", "Search"))
    }

    @Test
    fun `a picture for the icon fills it, unless nobody may cut that comic`() = test {
        take("salt")
        val row = graph.library.shelf.first().single()
        until { graph.library.covers.cover(row.series.id).exists() }
        val ground = row.series.light.shine().page
        assertThat(graph.iconOf(row, 216).run { Triple(width, height, getPixel(108, 1) == ground) }).isEqualTo(Triple(216, 216, false))
        for (at in listOf(0 to 0, 215 to 0, 0 to 215, 215 to 215)) assertThat(graph.iconOf(row.copy(mayCrop = false), 216).getPixel(at.first, at.second)).isEqualTo(ground)
    }

    @Test
    fun `nothing is drawn while the app is open, or if it would look the same`() = test {
        takeAll()
        home.setAlwaysRecreateViewsDuringUpdate(true)
        val widget = place(ContinueWidget::class.java)
        until { line(widget) == "Chapter 1, on this phone" }
        val before = home.getViewFor(widget)
        graph.widgets.draw()
        assertThat(home.getViewFor(widget)).isSameInstanceAs(before)
        graph.isSeen.value = true
        phone.read("Salt Tower", 0, page = 2, part = 0.5)
        delay(2500)
        assertThat(line(widget)).isEqualTo("Chapter 1, on this phone")
        graph.isSeen.value = false
        until { line(widget) == "Chapter 1, 50% read" }
    }

    @Test
    fun `it says since when a chapter is as far as it is, and that stays true if the phone freezes the app`() = test {
        source.letThrough("Salt Tower", 1, pages = 3)
        take()
        val working = launch(Dispatchers.Default) { graph.background.run {} }
        until { graph.downloads.status.value.values.any { it.done == 3 } }
        source.speed = 50
        source.most = Int.MAX_VALUE
        until { graph.downloads.status.value.values.any { it.active } }
        val widget = place(ArrivingWidget::class.java)
        val hour = clockWords(graph.downloads.engine.pace.value.lastProgress)
        until { line(widget) == "Chapter 1, 3 of 6 pages at $hour" }
        assertThat(name(widget)).isEqualTo("Salt Tower, First light")
        val tiles = graph.arrivingFace().art as Art.Tiles
        assertThat(tiles.all.map { it.shot != null }).containsExactly(true, true, true, false, false, false).inOrder()
        assertThat(tiles.all[tiles.next].number).isEqualTo(4)
        assertThat(leadsTo(widget).getStringExtra(Notes.TO)).isEqualTo(Notes.DOWNLOADS)

        fun button() = home.getViewFor(widget).findViewById<View>(R.id.widget_button)
        assertThat(button().contentDescription.toString()).isEqualTo("Pause")
        button().performClick()
        until { line(widget) == "Paused, 5 chapters" }
        assertThat(graph.downloads.engine.paused.value).isTrue()
        assertThat(button().contentDescription.toString()).isEqualTo("Go on")
        working.join()
        source.speed = 0
        // A download may only start while the app is on the screen, so this leads there.
        phone.start()
        phone.send(leadsTo(widget, R.id.widget_button))
        until { !graph.downloads.engine.paused.value }
        until { graph.library.shelf.first().single().ready == 5 }
        graph.isSeen.value = false
        until { name(widget) == "Nothing is downloading" }
        assertThat(line(widget)).isEqualTo("5 chapters on this phone")
        assertThat(leadsTo(widget, R.id.widget_button).getStringExtra(Notes.TO)).isEqualTo(Notes.LIBRARY)
    }

    @Test
    fun `a widget says what the downloads wait for, or that they have stopped`() = test {
        source.letThrough("Salt Tower", 1, pages = 3)
        take()
        val working = launch(Dispatchers.Default) { graph.background.run {} }
        until { graph.downloads.status.value.values.any { it.done == 3 } }
        working.cancelAndJoin()
        val hour = clockWords(graph.downloads.engine.pace.value.lastProgress)
        assertThat(graph.arrivingFace().run { line to sign?.words }).isEqualTo("Stopped at $hour" to "Go on")
        phone.hardware.net.value = Net(online = true, metered = true, wifi = false)
        until { graph.arrivingFace().line == "Waiting for Wi-Fi, 5 chapters" }
        phone.hardware.net.value = Net(online = false)
        until { graph.arrivingFace().line == "Waiting for internet, 5 chapters" }
    }

    @Test
    fun `a comic that nobody may cut has its name in the place of a picture`() = test {
        source.licenseUrl = "https://creativecommons.org/licenses/by-nc-nd/4.0/"
        takeAll()
        assertThat(graph.goOnFace().art).isEqualTo(Art.Name("Salt Tower"))
        assertThat((graph.arrivingFace().art as Art.Tiles).all).isEmpty()
        assertThat(graph.goOnFace().goes).isInstanceOf(Goes.Read::class.java)
    }

    @Test
    fun `where a widget has one line for its words, they end at a comma and not in the middle`() = test {
        val face = graph.goOnFace().copy(line = "Chapter 13, 42% read")
        fun line(width: Float, height: Float, words: String = face.line) = Drawing(context).places(face.copy(line = words), width, height, 2f).line.replace('\u00A0', ' ')
        assertThat(listOf(line(110f, 80f), line(336f, 100f), line(150f, 150f))).containsExactly("Chapter 13", "Chapter 13, 42% read", "Chapter 13, 42% read").inOrder()
        assertWithMessage("a comma in a number or in a name is not one of those").that(listOf("1,024 chapters on this phone", "Wind, sand and stars and the sea, 42% read").map { line(110f, 80f, it) }).containsExactly("1,024 chapters on this phone", "Wind, sand and stars and the sea, 42% read").inOrder()
        val long = Drawing(context).places(face.copy(line = "Chapter 21, 5 of 8 pages at 10:54 AM"), 150f, 170f, 2f)
        assertWithMessage("nothing of it is cut off only to keep some words together").that(long.line).isEqualTo("Chapter 21, 5 of 8 pages at 10:54 AM")
    }

    @Test
    fun `what is said outside of Yomu shows a cover that nobody may cut with all four corners`() = test {
        source.licenseUrl = "https://creativecommons.org/licenses/by-nc-nd/4.0/"
        val id = takeAll()
        for ((width, height) in listOf(480 to 480, 480 to 644, 480 to 720, 720 to 480, 200 to 900)) {
            graph.library.covers.saveCover(id, Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.jpeg(), whole = true)
            val seen = graph.squareOf(graph.library.seriesNow(id)!!, null, 120)!!
            val red = (0 until 120 * 120).filter { at -> seen.getPixel(at % 120, at / 120).let { Color.red(it) > 200 && Color.green(it) < 60 && Color.alpha(it) > 200 } }
            val (across, down) = red.map { it % 120 }.let { it.max() - it.min() + 1 } to red.map { it / 120 }.let { it.max() - it.min() + 1 }
            assertWithMessage("$width by $height").that(red.size).isEqualTo(across * down)
            assertWithMessage("$width by $height").that(across / down.toFloat()).isWithin(0.04f).of(width / height.toFloat())
        }
    }

    @Test
    fun `the words never reach the button, and a widget that is too narrow has none`() = test {
        val face = graph.goOnFace()
        for (width in listOf(110f, 200f, 229f, 230f, 336f, 700f)) {
            val at = Places(context, face, width, 180f)
            assertThat(at.hasButton).isEqualTo(width >= 230f)
            if (at.hasButton) assertThat(at.right).isAtLeast(16 + 56f)
            assertWithMessage("$width").that(width - at.left - at.right).isAtLeast(80f)
        }
    }

    @Test
    fun `the phone finds all widgets, with a name, a size and a picture for its list`() {
        val found = context.packageManager.queryBroadcastReceivers(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setPackage(context.packageName), PackageManager.GET_META_DATA).map { it.activityInfo }
        assertThat(found.map { it.name to it.loadLabel(context.packageManager).toString() }).containsExactly(ContinueWidget::class.java.name to "Continue", LastWidget::class.java.name to "Last read", ArrivingWidget::class.java.name to "Arriving")
        for (one in found) context.resources.getXml(one.metaData.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER)).use { xml ->
            while (xml.next() != XmlPullParser.START_TAG) Unit
            for (what in listOf("minWidth", "minHeight", "previewImage", "initialLayout", "description")) assertWithMessage(what).that(xml.getAttributeValue("http://schemas.android.com/apk/res/android", what)).isNotNull()
        }
    }

    private companion object {
        val BOOKS = listOf(R.id.widget_book_1, R.id.widget_book_2, R.id.widget_book_3, R.id.widget_book_4, R.id.widget_book_5)
        val NAMES = listOf("First light", "High water", "The lamp", "Low tide", "The bridge")
    }
}
