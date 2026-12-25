package io.github.abuctf.yomu

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import io.github.abuctf.yomu.widget.ArrivingWidget
import io.github.abuctf.yomu.widget.Art
import io.github.abuctf.yomu.widget.ContinueWidget
import io.github.abuctf.yomu.widget.Goes
import io.github.abuctf.yomu.widget.Places
import io.github.abuctf.yomu.widget.Widget
import io.github.abuctf.yomu.widget.arrivingFace
import io.github.abuctf.yomu.widget.goOnFace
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

/** What the two widgets say, and when. */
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
    private fun line(id: Int): String? = home.getViewFor(id).findViewById<TextView>(R.id.widget_line)?.text?.toString()
    private fun name(id: Int): String? = home.getViewFor(id).findViewById<View>(R.id.widget_picture)?.contentDescription?.toString()

    /** What a tap opens. */
    private fun leadsTo(id: Int, view: Int = android.R.id.background): Intent {
        shadowOf(context as android.app.Application).clearNextStartedActivities()
        home.getViewFor(id).findViewById<View>(view).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        return shadowOf(context).nextStartedActivity
    }

    @Test
    fun `before anything is in the library, both lead to something to read`() = test {
        val both = listOf(place(ContinueWidget::class.java), place(ArrivingWidget::class.java))
        until { both.all { line(it) != null } }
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
    fun `the phone finds both widgets, with a name, a size and a picture for its list`() {
        val found = context.packageManager.queryBroadcastReceivers(Intent(AppWidgetManager.ACTION_APPWIDGET_UPDATE).setPackage(context.packageName), PackageManager.GET_META_DATA).map { it.activityInfo }
        assertThat(found.map { it.name to it.loadLabel(context.packageManager).toString() }).containsExactly(ContinueWidget::class.java.name to "Continue", ArrivingWidget::class.java.name to "Arriving")
        for (one in found) context.resources.getXml(one.metaData.getInt(AppWidgetManager.META_DATA_APPWIDGET_PROVIDER)).use { xml ->
            while (xml.next() != XmlPullParser.START_TAG) Unit
            for (what in listOf("minWidth", "minHeight", "previewImage", "initialLayout", "description")) assertWithMessage(what).that(xml.getAttributeValue("http://schemas.android.com/apk/res/android", what)).isNotNull()
        }
    }

    private companion object {
        val NAMES = listOf("First light", "High water", "The lamp", "Low tide", "The bridge")
    }
}
