package io.github.abuctf.yomu

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import io.github.abuctf.yomu.background.Trial
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.Stand
import io.github.abuctf.yomu.widget.Art
import io.github.abuctf.yomu.widget.Face
import io.github.abuctf.yomu.widget.Goes
import io.github.abuctf.yomu.widget.arrivingFace
import io.github.abuctf.yomu.widget.goOnFace
import io.github.abuctf.yomu.widget.iconOf
import io.github.abuctf.yomu.widget.lastFace
import java.io.File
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import yomu.comic.Shape
import yomu.engine.Net
import yomu.engine.Rest
import yomu.engine.Why

/** The notifications and the widgets as pictures in app/build/shots, with the real comics. Nothing is compared: a person looks at them. */
@RunWith(AndroidJUnit4::class)
class OutsideShotsTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val source = TestSource()
    private lateinit var phone: Phone
    private val graph get() = phone.graph
    private val notes get() = context.getSystemService(NotificationManager::class.java).activeNotifications.map { it.notification }

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        shadowOf(context as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val free = RealShelf(source)
        phone = Phone(compose, temporary.newFolder("Comics"), source, free = free)
        ApplicationProvider.getApplicationContext<TestApp>().graph = graph
        val pages = listOf("ep01_Potion-of-Flight" to 2..3, "ep02_Rainbow-potions" to 2..7, "ep03_The-secret-ingredients" to 2..6).flatMap { (at, numbers) ->
            numbers.mapNotNull { n -> javaClass.getResourceAsStream("/yomu/shelf/inside/peppercarrot/en/$at/${"%03d".format(n)}.webp")?.use { it.readBytes() } }
        }.ifEmpty { samplePages("First wind") }
        free.fill(source) { count -> List(count) { i -> "${i + 1}. ${NAMES[i] ?: "Episode ${i + 1}"}" to List(8) { pages[(i * 3 + it) % pages.size].named("$i $it") } } }
        source.put("The Ninth Sword", *Array(9) { i -> "Chapter ${i + 1}" to List(4) { pages[(i + it) % pages.size].named("sword $i $it") } })
        phone.size(360, 800)
    }

    @After
    fun tearDown() {
        phone.close()
        source.close()
    }

    private suspend fun until(what: suspend () -> Boolean) = withTimeout(60_000) { while (!what()) delay(20) }

    private suspend fun take(title: String, vararg chapters: Int): Long {
        val offer = graph.downloads.look(source.search(title).items.first { it.title == title })
        return graph.downloads.take(offer, Keep.PICKED, newToo = false, picked = chapters.mapTo(HashSet()) { offer.list.chapters[it - 1].key })
    }

    private fun picture(view: RemoteViews, width: Int, height: Int?): Bitmap {
        val density = context.resources.displayMetrics.density
        val inside = view.apply(context, FrameLayout(context))
        // Android gives a note as much room as it needs, up to 256. Without any limit its texts take no room at all.
        inside.measure(MeasureSpec.makeMeasureSpec((width * density).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(((height ?: 256) * density).toInt(), if (height == null) MeasureSpec.AT_MOST else MeasureSpec.EXACTLY))
        inside.layout(0, 0, inside.measuredWidth, inside.measuredHeight)
        return createBitmap(inside.measuredWidth, inside.measuredHeight).also { inside.draw(Canvas(it)) }
    }

    /** One below the other, on a ground like that of the drawing. */
    private fun shoot(name: String, ground: Int, all: List<Bitmap>, card: Int? = null) {
        val whole = createBitmap(maxOf(720, all.maxOf { it.width } + 48), 80 + all.sumOf { it.height + 32 })
        val canvas = Canvas(whole).apply { drawColor(ground) }
        var y = 80f
        for (one in all) {
            val x = if (card != null) 16f else 24f
            if (card != null) canvas.drawRoundRect(x, y, x + one.width, y + one.height, 56f, 56f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = card })
            canvas.drawBitmap(one, x, y, null)
            y += one.height + if (card != null) 16 else 32
        }
        File("build/shots").mkdirs()
        File("build/shots/$name.png").outputStream().use { whole.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** On a phone that is dark, as they are drawn. */
    private fun shootNotes(name: String, all: List<Notification>) {
        RuntimeEnvironment.setQualifiers("+night")
        shoot(name, 0xFF0B0D0E.toInt(), all.map { note ->
            // The clock of the test stands still in 1970, and that of the downloader doesn't.
            if (note.actions.size == 2) note.`when` = all.last().`when` - 120_000
            picture(Notification.Builder.recoverBuilder(context, note).run { createBigContentView() ?: createContentView() }, 344, null)
        }, card = 0xFF25292C.toInt())
        RuntimeEnvironment.setQualifiers("+notnight")
    }

    private fun widget(face: Face, width: Int, height: Int, dim: Boolean = false) =
        picture(graph.widgets.views(if (face.art is Art.Row) R.layout.widget_last else if (face.art is Art.Tiles || face.art is Art.Filling) R.layout.widget_arriving else R.layout.widget_continue, face, listOf(android.util.SizeF(width.toFloat(), height.toFloat())), dim), width, height)

    private fun shootWidgets(name: String, vararg all: Bitmap) = shoot(name, 0xFF2A3235.toInt(), all.toList())

    /** Five of eight pages of a chapter are here, the sixth is on its way, and nine more chapters wait. */
    private suspend fun arriving(): Long {
        source.letThrough("Pepper&Carrot", 21, pages = 5)
        val id = take("Pepper&Carrot", *(21..30).toList().toIntArray())
        return id
    }

    @Test
    fun `what is said outside of the app`() = test {
        val id = arriving()
        val said = java.util.concurrent.CopyOnWriteArrayList<Notification>()
        val working = launch { graph.background.run { said += it } }
        until { graph.downloads.status.value.values.any { it.done == 5 } }
        source.speed = 50
        source.most = Int.MAX_VALUE
        fun five() = said.lastOrNull { it.extras.getCharSequence(Notification.EXTRA_TEXT).toString() == "Chapter 21, 5 of 8 pages" }
        until { five() != null }
        val now = five()!!
        source.speed = 0
        working.join()
        graph.background.tellNews()
        until { graph.library.chaptersNow(id).count { it.state == State.READY } == 10 }
        val here = notes.single()
        graph.background.notes.clear()
        phone.hardware.net.value = Net(online = true, metered = true, wifi = false)
        val sword = take("The Ninth Sword", *(1..9).toList().toIntArray())
        graph.library.saveCover(sword, File(System.getenv("YOMU_PICTURES").orEmpty(), "covers/scarlet-61d63052.webp").takeIf { it.exists() }?.readBytes() ?: samplePages("First wind").first(), of = 0)
        graph.background.after(Rest(null, setOf(Why.NEEDS_WIFI)))
        val waits = notes.single()
        shootNotes("notifications", listOf(now, here, waits))
        graph.background.stop()
        until { notes.any { "stopped" in it.extras.getString(Notification.EXTRA_TITLE).orEmpty() } }
        shootNotes("notifications-stopped", notes)
        phone.size(360, 800, text = 1.5f)
        shootNotes("notifications-large", listOf(now, here, waits))
    }

    @Test
    fun `both widgets`() = test {
        shootWidgets("widgets-empty", widget(graph.goOnFace(), 336, 220), widget(graph.arrivingFace(), 336, 182))
        val free = take("Pepper&Carrot", 13)
        graph.downloads.work(500)
        until { graph.library.chaptersNow(free).any { it.state == State.READY } }
        val series = graph.library.seriesNow(free)!!
        graph.library.keepPlace(series, graph.library.chaptersNow(free)[12], 3, 0.4, 0.42, false)
        graph.library.chooseShape(free, Shape.STRIP)
        until { graph.goOnFace().line == "Chapter 13, 42% read" }
        val goOn = graph.goOnFace()
        val resting = graph.arrivingFace()

        source.letThrough("Pepper&Carrot", 21, pages = 5)
        take("Pepper&Carrot", *(21..30).toList().toIntArray())
        val working = launch { graph.background.run {} }
        until { graph.downloads.status.value.values.any { it.done == 5 } }
        source.speed = 50
        source.most = Int.MAX_VALUE
        until { graph.arrivingFace().line.startsWith("Chapter 21, 5 of 8 pages at ") }
        val arriving = graph.arrivingFace()
        graph.downloads.pause(true)
        until { graph.arrivingFace().line.startsWith("Paused") }
        val paused = graph.arrivingFace()
        working.cancel()

        shootWidgets("widgets", widget(goOn, 336, 220), widget(arriving, 336, 182))
        // These two are the pictures in the phone's own list of widgets, res/drawable-nodpi.
        for ((name, one) in listOf("widget_continue_preview" to widget(goOn, 336, 220), "widget_arriving_preview" to widget(arriving.copy(line = "Chapter 21, 5 of 8 pages"), 336, 182))) File("build/shots/$name.webp").outputStream().use { one.compress(Bitmap.CompressFormat.WEBP_LOSSY, 82, it) }
        shootWidgets("widgets-dimmed", widget(goOn, 336, 220, dim = true), widget(arriving, 336, 182, dim = true))
        shootWidgets("widgets-other", widget(paused, 336, 182), widget(resting, 336, 182), widget(arriving.copy(line = "Waiting for internet, 10 chapters"), 276, 200))
        shootWidgets("widgets-small", widget(goOn, 150, 150), widget(arriving, 150, 170), widget(goOn, 336, 100), widget(arriving, 336, 100), widget(goOn, 110, 80), widget(arriving, 110, 80))
        shootWidgets("widgets-wide", widget(goOn, 560, 300), widget(arriving, 560, 420), widget(goOn, 360, 420))
        shootWidgets(
            "widgets-odd", widget(goOn.copy(name = "The Extraordinarily Long Afternoon of Professor Wintergreen"), 336, 220), widget(arriving.copy(name = "The Extraordinarily Long Afternoon of Professor Wintergreen", line = "Open Shelf needs a break, next try at 9:41 PM"), 336, 182),
            widget(goOn.copy(name = "겨울의 노래"), 336, 220), widget(goOn.copy(name = "Vattu", line = "Chapter 3, on this phone", art = Art.Name("Vattu")), 336, 220), widget(goOn.copy(art = Art.Name("Order of Tales")), 336, 220),
            widget(arriving.copy(line = "Chapter 21, 31 of 48 MB at 21:40", art = Art.Filling((goOn.art as? Art.Melting)?.shot, "Pepper&Carrot", 31 / 48f, false)), 336, 182), widget(arriving.copy(art = Art.Filling(null, "Order of Tales", 0.3f, true)), 336, 182),
            widget(Face("Pepper&Carrot", "You’ve read all 39 chapters", goOn.light, goOn.art, Goes.Comic(1)), 336, 220),
        )
        phone.size(360, 800, text = 1.5f)
        shootWidgets("widgets-large", widget(goOn, 336, 220), widget(arriving, 336, 182), widget(goOn, 150, 150))
        phone.size(360, 800, text = 2f)
        shootWidgets("widgets-largest", widget(goOn, 336, 220), widget(arriving, 336, 182), widget(arriving, 336, 260))
        phone.size(360, 800)
    }

    @Test
    fun `the widget with five comics, and the pictures for the icon`() = test {
        shootWidgets("widget-last-empty", widget(graph.lastFace(), 336, 182))
        // Their covers were drawn for these tests, so they may stand in the phone's own list of widgets too.
        val titles = listOf("Kite Season", "Moss Kingdom", "Orbit Club", "Lantern Street", "Salt Tower")
        for (title in titles) {
            source.put(title, *Array(3) { i -> "${i + 1}. Part ${i + 1}" to samplePages("First wind").map { it.named("$title $i") } })
            val id = take(title, 1)
            val series = graph.library.seriesNow(id)!!
            graph.library.keepPlace(series, graph.library.chaptersNow(id).first(), 1, 0.4, 0.42, false)
            graph.library.chooseShape(id, Shape.STRIP)
            graph.library.opened(id)
            delay(5)
        }
        until { graph.library.shelf.first().let { all -> all.size == 5 && all.all { graph.library.covers.cover(it.series.id).exists() } } }
        val five = graph.lastFace()
        val row = five.art as Art.Row
        assertThat(row.all.map { it.title }).containsExactlyElementsIn(titles.reversed()).inOrder()
        shootWidgets("widget-last", widget(five, 336, 182), widget(five, 336, 182, dim = true), widget(five, 336, 220), widget(five.copy(art = Art.Row(row.all.take(2))), 336, 182))
        File("build/shots/widget_last_preview.webp").outputStream().use { widget(five, 336, 182).compress(Bitmap.CompressFormat.WEBP_LOSSY, 82, it) }
        shootWidgets("widget-last-sizes", widget(five, 336, 100), widget(five, 336, 80), widget(five, 150, 150), widget(five, 110, 80), widget(five, 276, 200), widget(five, 360, 420), widget(five, 560, 300))
        shootWidgets("widget-last-names", widget(five.copy(art = Art.Row(row.all.map { it.copy(shot = null) })), 336, 182), widget(five.copy(art = Art.Row(row.all.map { it.copy(whole = true) })), 336, 182))
        shootWidgets("shortcut-icons", *graph.library.shelf.first().map { graph.iconOf(it, 216) }.toTypedArray(), graph.iconOf(graph.library.shelf.first().first().let { it.copy(series = it.series.copy(id = 99)) }, 216))
        phone.size(360, 800, text = 2f)
        shootWidgets("widget-last-large", widget(five, 336, 182), widget(five, 336, 260))
        phone.size(360, 800)
    }

    @Test
    fun `the three steps and the dark screen`() = test {
        org.robolectric.shadows.ShadowBuild.setManufacturer("INFINIX")
        source.letThrough("Pepper&Carrot", 21, pages = 5)
        take("Pepper&Carrot", *(21..30).toList().toIntArray())
        phone.start()
        phone.press("Settings")
        phone.waitFor("When Yomu is closed")
        compose.onNodeWithText("When Yomu is closed").performScrollTo().performClick()
        phone.waitFor("Lock it in recent apps")
        phone.waitFor("Carry on while I watch")
        phone.shoot("three-steps")
        val trial = graph.background.beat.trial
        trial.outcome.value = Trial.Outcome(Trial.End.KEPT, 30)
        phone.waitFor("Yomu worked while you were away. You can leave it while it downloads.")
        phone.shoot("three-steps-passed")
        trial.outcome.value = Trial.Outcome(Trial.End.STOPPED, 5)
        phone.waitFor("Test it again")
        phone.shoot("three-steps-failed")
        phone.size(360, 800, text = 1.5f)
        phone.shoot("three-steps-failed-large")
        phone.size(320, 640)
        phone.shoot("three-steps-failed-small")
        trial.outcome.value = null
        phone.waitFor("Test it")
        phone.shoot("three-steps-small")
        phone.size(360, 800, text = 1.5f)
        phone.shoot("three-steps-large")
        phone.size(360, 800)
        source.speed = 50
        source.most = Int.MAX_VALUE
        // On a slow computer the site has said nothing for too long by now.
        graph.downloads.retry(graph.downloads.status.value.keys)
        phone.tap("Carry on while I watch")
        phone.waitFor("Plug your phone in. The screen stays on.")
        phone.shoot("night")
        phone.hardware.net.value = Net(online = false)
        // On a phone the page on the line breaks off as well.
        graph.downloads.pause(true)
        until { graph.downloads.status.value.values.none { it.active } }
        graph.downloads.pause(false)
        // It says so when that has lasted for a while.
        until { graph.downloads.calmStatus.value?.going == Stand.WAITING }
        phone.waitFor("No internet right now")
        phone.shoot("night-waiting")
    }

    private val moments = listOf(0, 32, 64, 96, 128, 176, 240, 320, 480)

    /** A finger that comes from the left edge and has moved so far, from 0 to 1. */
    private fun finger(far: Float) = phone.ask { app ->
        val now = androidx.activity.BackEventCompat(20f + 300 * far, 800f, far, androidx.activity.BackEventCompat.EDGE_LEFT)
        if (far == 0f) app.onBackPressedDispatcher.dispatchOnBackStarted(now) else app.onBackPressedDispatcher.dispatchOnBackProgressed(now)
    }

    private fun swipe(name: String) {
        finger(0f)
        for (part in listOf(10, 25, 50, 75, 90)) {
            finger(part / 100f)
            phone.shoot("$name-swipe-$part")
        }
    }

    @Test
    fun `a comic comes out of its card and goes back into it`() = test {
        take("Pepper&Carrot", 1)
        take("The Ninth Sword", 1)
        until { graph.library.shelf.first().size == 2 }
        phone.start()
        phone.tap("Library")
        phone.waitFor("The Ninth Sword")
        fun cover(title: String) = compose.onAllNodesWithContentDescription(title, substring = true).onLast().performClick()
        phone.shoot("grows-library")
        phone.film("grows-cover", moments) { cover("The Ninth Sword") }
        phone.film("grows-cover-back", moments) { phone.back() }
        phone.film("grows-scene", moments) { cover("Pepper&Carrot") }
        phone.film("grows-scene-back", moments) { phone.back() }
        phone.tap("Discover")
        phone.scrollTo("See all 20 free comics")
        phone.tap("See all 20 free comics")
        phone.waitFor("All 20 free comics")
        phone.scrollTo("Rice Boy")
        phone.film("grows-name", moments) { phone.tap("Rice Boy", first = true) }
        phone.film("grows-name-back", moments) { phone.back() }
        phone.scrollTo("Bonkers World")
        phone.film("grows-whole", moments) { phone.tap("Bonkers World", first = true) }
        phone.film("grows-whole-back", moments) { phone.back() }
        phone.scrollTo("MiniFantasyTheater")
        phone.film("grows-card", moments) { phone.tap("MiniFantasyTheater", first = true) }
        swipe("grows-card")
        phone.film("grows-card-kept", listOf(0, 50, 100, 200)) { phone.ask { it.onBackPressedDispatcher.dispatchOnBackCancelled() } }
        phone.film("grows-card-back", moments) { phone.back() }
        phone.back()
        phone.tap("Discover")
        phone.tap("Search for a title")
        phone.type("tower of")
        phone.waitFor("On their official sites")
        phone.waitFor("Tower of God")
        phone.film("grows-tile", moments) { phone.tap("Tower of God", first = true) }
        phone.film("grows-tile-back", moments) { phone.back() }
        phone.tap("Discover")
        phone.film("grows-first", moments) { compose.onNode(hasClickLabel("Open")).performClick() }
        swipe("grows-first")
        phone.film("grows-first-back", moments) { phone.back() }
        phone.tap("Search for a title")
        phone.type("pepper")
        phone.waitFor("Pepper&Carrot")
        phone.film("grows-result", moments) { phone.tap("Pepper&Carrot", first = true) }
        phone.back()
        phone.back()
        phone.tap("Library")
        phone.size(800, 1280)
        phone.film("grows-wide", moments) { cover("Pepper&Carrot") }
        phone.film("grows-wide-back", moments) { phone.back() }
        phone.size(800, 360)
        phone.film("grows-lying", moments) { cover("Pepper&Carrot") }
        phone.back()
        phone.size(360, 800)
        phone.press("Settings")
        swipe("shrinks")
    }

    private fun hasClickLabel(label: String) = androidx.compose.ui.test.SemanticsMatcher("opens") { it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsActions.OnClick) { null }?.label == label }

    /** As the start of the app and a home screen show them: a circle, a square with round corners, and small. */
    @Test
    fun `the icon and the start screen`() {
        val icon = context.getDrawable(R.mipmap.ic_launcher) as android.graphics.drawable.AdaptiveIconDrawable
        fun icon(size: Int, round: Float) = createBitmap(size, size).also { bitmap ->
            val canvas = Canvas(bitmap)
            canvas.clipPath(android.graphics.Path().apply { addRoundRect(0f, 0f, size.toFloat(), size.toFloat(), size * round, size * round, android.graphics.Path.Direction.CW) })
            // A quarter on each side is only there for movement.
            for (layer in listOf(icon.background, icon.foreground)) layer.apply { setBounds(-size / 4, -size / 4, size + size / 4, size + size / 4) }.draw(canvas)
        }
        shoot("icon", 0xFF2A3235.toInt(), listOf(icon(432, 0.5f), icon(432, 0.24f), icon(96, 0.5f), icon(96, 0.24f)))
        val start = createBitmap(720, 1600)
        val canvas = Canvas(start).apply { drawColor(context.getColor(R.color.ground)) }
        context.getDrawable(R.drawable.ic_start)!!.apply { setBounds(72, 512, 648, 1088) }.draw(canvas)
        File("build/shots").mkdirs()
        File("build/shots/start.png").outputStream().use { start.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private companion object {
        val NAMES = mapOf(12 to "The Pyjama Party", 20 to "The Magic Contest", 21 to "The Voting System", 22 to "Take a Chance", 23 to "The Unity Tree")
    }
}
