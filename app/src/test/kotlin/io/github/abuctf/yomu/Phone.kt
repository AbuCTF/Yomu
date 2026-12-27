package io.github.abuctf.yomu

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.view.KeyEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.Lifecycle
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Db
import io.github.abuctf.yomu.data.Progress
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.Server
import io.github.abuctf.yomu.look.Look
import java.io.Closeable
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import yomu.source.ChapterSource
import yomu.sources.ServerKind
import yomu.sources.release.Releases

/** The app with a graph that a test gives it. */
class TestApp : YomuApp() {
    override lateinit var graph: Graph

    override fun onCreate() {
        super.onCreate()
        // Robolectric's drawing code looks up a few classes when it is first used. On Linux it ends the whole test program if two
        // threads do that at once, so it happens here, before there are any.
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).copyPixelsToBuffer(java.nio.ByteBuffer.allocate(4))
    }
}

/** The whole app on a phone of any size, with the comics that are in [card]. */
@OptIn(ExperimentalRoborazziApi::class)
class Phone(private val compose: ComposeTestRule, val card: File, private vararg val sources: ChapterSource, private val releases: ((OkHttpClient) -> Releases)? = null, free: (String) -> java.io.InputStream? = { null }, isReal: Boolean = false) : Closeable {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val db = Db.inMemory(context)
    val hardware = TestHardware(File(card.parentFile, "chapters").apply { mkdirs() })
    val lookup = TestLookup()
    val graph = if (isReal) insideGraph(context, db, scope, hardware) else testGraph(context, db, scope, hardware, *sources, lookup = lookup, releases = releases, free = free)

    /** As it is when Android has ended Yomu and it starts anew: only what was written down is there. */
    fun anew(): Graph = testGraph(context, db, scope, hardware, *sources, releases = releases)

    private var scenario: ActivityScenario<MainActivity>? = null

    /** The lines that have stood at the bottom since the last tap. The clock of a test runs through their ten seconds in a moment, and on a slow computer they are gone before anybody looks. */
    private val lines = CopyOnWriteArrayList<Notice>()

    /** Hears of everything that changes on the screen. */
    private val listening = Snapshot.registerApplyObserver { changed, _ ->
        Snapshot.withoutReadObservation { for (one in changed) ((one as? MutableState<*>)?.value as? Notice)?.let(lines::add) }
    }

    init {
        // On nearly every phone somebody has read before. The very first time has a test of its own.
        graph.settings.hasRead = true
    }

    fun size(width: Int, height: Int, text: Float = 1f, look: Look = Look.FULL, language: String = "en") {
        val density = if (width >= 600) "hdpi" else "xhdpi"
        RuntimeEnvironment.setQualifiers("$language-w${width}dp-h${height}dp-${if (width > height) "land" else "port"}-$density")
        RuntimeEnvironment.setFontScale(text)
        graph.settings.change { it.copy(look = look) }
        compose.waitForIdle()
    }

    /** All comics of [card], as if they had come one after the other. The last one is the newest, and stands on top. */
    fun addComics() = runBlocking {
        graph.library.addFolder(TestStorage.show(card))
        withTimeout(60_000) { graph.library.shelf.first { shelf -> shelf.isNotEmpty() && shelf.none { it.unchecked > 0 } } }
        db.withTransaction { db.openHelper.writableDatabase.execSQL("UPDATE Series SET addedAt = addedAt + id") }
    }

    fun series(title: String): Series = runBlocking { graph.library.shelf.first().first { it.series.title == title }.series }
    fun chapters(title: String): List<Chapter> = runBlocking { graph.library.chaptersNow(series(title).id) }

    fun read(title: String, chapter: Int, page: Int, part: Double, finished: Boolean = false) = runBlocking {
        graph.library.keepPlace(series(title), chapters(title)[chapter], page, 0.4, part, finished)
        graph.library.opened(series(title).id)
    }

    fun progress(title: String, chapter: Int): Progress? = runBlocking { graph.library.progress(series(title), chapters(title)[chapter]) }

    /** Android closed the app to get memory, and the user comes back to it. */
    fun restart() {
        scenario!!.recreate()
        settle()
    }

    fun key(code: Int) {
        scenario!!.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)) }
        scenario!!.onActivity { it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)) }
        settle()
    }

    fun back() {
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        settle()
    }

    /** Leaves the app for another one, and comes back. */
    fun leave() {
        scenario!!.moveToState(Lifecycle.State.CREATED)
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        settle()
    }

    fun screen(): Bitmap {
        settle()
        // Several test programs run in this folder at once.
        val file = File.createTempFile("check", ".png")
        captureScreenRoboImage(file.path)
        return BitmapFactory.decodeFile(file.path).also { file.delete() }
    }

    fun open(file: Uri) {
        ApplicationProvider.getApplicationContext<TestApp>().graph = graph
        scenario = ActivityScenario.launch(Intent(Intent.ACTION_VIEW, file, context, MainActivity::class.java))
        settle()
    }

    /** Another app hands over a file while Yomu is open. */
    fun handOver(file: Uri) {
        scenario!!.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, Intent(Intent.ACTION_VIEW, file, context, MainActivity::class.java)) }
        settle(12)
    }

    /** What Android does with the intent of a note that is tapped. */
    fun send(intent: Intent) {
        scenario!!.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, intent) }
        settle(12)
    }

    fun <T> ask(block: (MainActivity) -> T): T {
        var answer: T? = null
        scenario!!.onActivity { answer = block(it) }
        return answer!!
    }

    fun start() {
        ApplicationProvider.getApplicationContext<TestApp>().graph = graph
        scenario = ActivityScenario.launch(MainActivity::class.java)
        settle()
    }

    /** Android ended the app while nobody saw it, and it is opened with its icon. With [leftOpen] that chapter was being read then, at that time. */
    fun startAgain(leftOpen: Pair<Long, Long>? = null) {
        scenario!!.close()
        // Not before, because an app that is closed in the library forgets it.
        if (leftOpen != null) graph.settings.leftOpen = leftOpen
        start()
    }

    /** The app begins with "Discover" as long as there is nothing in the library. */
    fun startInLibrary() {
        start()
        tap("Library")
    }

    /** Pictures are read on other threads, and the place is written down a moment after the page rests. Waits for both. */
    private var isFilming = false

    fun settle(times: Int = 8) = if (isFilming) Unit else repeat(times) {
        compose.waitForIdle()
        Thread.sleep(40)
        compose.mainClock.advanceTimeBy(120)
    }

    /** Taps on the only thing with this text, or on the [first] one of several. */
    fun tap(text: String, first: Boolean = false) {
        waitFor(text)
        val node = (if (first) compose.onAllNodesWithText(text, substring = true)[0] else compose.onNodeWithText(text)).inSight(text)
        lines.clear()
        node.performClick()
        settle()
    }

    /** One of the words above the covers of the library. They stand in a row that goes sideways. */
    fun filter(text: String) {
        waitFor(text)
        scrollTo("All ", part = true)
        compose.onNode(hasText(text, substring = true) and isSelectable()).performScrollTo().performClick()
        settle()
    }

    /** Words can be there although no finger reaches them, such as those of a sheet that has left the screen. */
    private fun SemanticsNodeInteraction.inSight(text: String) = apply {
        if (!isDisplayed()) try {
            compose.waitUntil(20_000) { isDisplayed() }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("“$text” is there, but nobody can see it.", e)
        }
    }

    /** For a button that can go away by itself at any moment. */
    fun tapIfSeen(text: String) {
        lines.clear()
        try {
            compose.onNodeWithText(text).performClick()
        } catch (_: AssertionError) {
            // It has just gone.
        }
        settle()
    }

    /** The second tap comes before the screen had time to change. */
    fun tapTwice(text: String) {
        val node = compose.onAllNodesWithText(text, substring = true)[0]
        val action = node.fetchSemanticsNode().let { start -> generateSequence(start) { it.parent }.firstNotNullOf { it.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsActions.OnClick) { null } } }
        lines.clear()
        scenario!!.onActivity {
            action.action!!.invoke()
            action.action!!.invoke()
        }
        settle()
    }

    /** To where a title can be typed. */
    fun search() {
        tap("Discover")
        tap("Search for a title")
    }

    fun type(text: String, into: String = "Search for a title") {
        compose.onNodeWithContentDescription(into).performTextReplacement(text)
        settle()
    }

    /** With a finger and the keyboard, one key after the other. The cursor is where the finger was: in the middle, or so far [left] of the field. */
    fun write(text: String, into: String, left: Dp? = null) {
        compose.onNodeWithContentDescription(into).performTouchInput { click(if (left == null) center else Offset(-left.toPx(), centerY)) }
        settle()
        for (key in text) {
            compose.onNodeWithContentDescription(into).performTextInput("$key")
            settle(1)
        }
        settle()
    }

    fun press(description: String) {
        // A slow computer may still be drawing the screen that it is on.
        compose.waitUntil(60_000) { compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }
        // What is on top comes last, such as a sheet with a button like one of the page below.
        val node = compose.onAllNodesWithContentDescription(description).onLast().inSight(description)
        lines.clear()
        node.performClick()
        settle()
    }

    fun sees(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() ||
        compose.onAllNodesWithContentDescription(text, substring = true).fetchSemanticsNodes().isNotEmpty() ||
        compose.onAllNodes(SemanticsMatcher("says $text") { node -> node.config.getOrElseNullable(SemanticsProperties.StateDescription) { null }?.contains(text) == true }).fetchSemanticsNodes().isNotEmpty()

    /** If it doesn't come, what is on the screen says more than how long somebody has waited. */
    fun waitFor(text: String) = try {
        compose.waitUntil(60_000) { sees(text) }
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("“$text” didn’t come. On the screen: ${words().joinToString(" | ")}", e)
    }

    /** Whether a line at the bottom had these words, or a button with them, at any time since the last tap. */
    fun hasSaid(text: String) = lines.any { line -> listOfNotNull(line.text, line.action, line.other?.first).any { text in it } }

    /** Waits for a line at the bottom, also for one that has gone again meanwhile. Whoever taps a button in it next needs [waitFor], because it has to be there still. */
    fun wasSaid(text: String) = try {
        compose.waitUntil(60_000) { hasSaid(text) }
    } catch (e: ComposeTimeoutException) {
        throw AssertionError("Nobody said “$text”, only: ${lines.joinToString(" | ") { it.text }}", e)
    }

    /** Somebody listens to the screen. Then a line with a button stays for two minutes, and that is long enough to tap it on any computer. */
    fun isHeard() = shadowOf(context.getSystemService(AccessibilityManager::class.java)).setTouchExplorationEnabled(true)

    private fun words() = compose.onAllNodes(SemanticsMatcher("says something") { SemanticsProperties.Text in it.config || SemanticsProperties.ContentDescription in it.config }).fetchSemanticsNodes()
        .flatMap { node -> node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text } + node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() } }

    /** As if somebody had added [source] as a server of their own. */
    fun connect(source: TestSource) = runBlocking { db.downloads().save(Server(source.id, ServerKind.KOMGA, source.name, "192.168.1.20", "", 0)) }

    /** Its last chapter came long after the comic itself, and nobody has seen it yet. */
    fun grow(title: String) = db.openHelper.writableDatabase.execSQL("UPDATE Chapter SET addedAt = addedAt + 86400000 WHERE id = (SELECT c.id FROM Chapter c JOIN Series s ON s.id = c.seriesId WHERE s.title = ? ORDER BY c.position DESC LIMIT 1)", arrayOf(title))

    /** The same as it really happens: somebody has read in it two days ago, and its last chapter came today. */
    fun growToday(title: String) = db.openHelper.writableDatabase.run {
        execSQL("UPDATE Chapter SET addedAt = addedAt - 172800000 WHERE seriesId = (SELECT id FROM Series WHERE title = ?) AND id != (SELECT c.id FROM Chapter c JOIN Series s ON s.id = c.seriesId WHERE s.title = ? ORDER BY c.position DESC LIMIT 1)", arrayOf(title, title))
        execSQL("UPDATE Series SET addedAt = addedAt - 172800000, openedAt = openedAt - 172800000 WHERE title = ?", arrayOf(title))
    }

    /** Its source was asked so long ago that it may be asked again. */
    fun lookedLongAgo() = db.openHelper.writableDatabase.execSQL("UPDATE Origin SET lookedAt = 0")

    /** The comic has come from a file or another phone, without its chapters. */
    suspend fun cameBack(id: Long) = db.downloads().wait(setOf(id), io.github.abuctf.yomu.data.Waiting.FROM_FILE)

    /** Nobody gets anything out of the database during [block], as on a slow phone. What is on the screen then is what somebody sees first. */
    fun <T> holdDatabase(block: () -> T): T {
        val (isHeld, isOver) = CountDownLatch(1) to CountDownLatch(1)
        val holds = thread {
            db.openHelper.writableDatabase.run {
                beginTransaction()
                isHeld.countDown()
                isOver.await()
                endTransaction()
            }
        }
        isHeld.await()
        try {
            return block()
        } finally {
            isOver.countDown()
            holds.join()
        }
    }

    /** The downloader can't write anything down while this is so. */
    fun isFull(yes: Boolean, table: String = "Note") = db.openHelper.writableDatabase.execSQL(if (yes) "CREATE TRIGGER isFull BEFORE INSERT ON $table BEGIN SELECT RAISE(ABORT, 'full'); END" else "DROP TRIGGER isFull")

    /** Nothing can be written down until [meanwhile] is over, as on a phone with a slow memory. */
    fun isBusy(meanwhile: () -> Unit) = db.openHelper.writableDatabase.run {
        beginTransaction()
        try { meanwhile() } finally { endTransaction() }
    }

    /** The library gives no answer while [block] runs, as when the phone is busy with something else. */
    fun <T> whileBusy(block: () -> T): T {
        val isBusy = CountDownLatch(1)
        val isOver = CountDownLatch(1)
        // In a thread of its own, because the one that is busy with the library can still read in it.
        val busy = thread {
            val library = db.openHelper.writableDatabase
            library.beginTransaction()
            isBusy.countDown()
            isOver.await()
            library.endTransaction()
        }
        isBusy.await()
        return try {
            block()
        } finally {
            isOver.countDown()
            busy.join()
        }
    }

    /**
     * For what is further down in the list, and may only come into it in a moment. Rows of covers in it go sideways.
     * At least so far that it isn't behind the tabs, or into the [middle] of the list.
     */
    fun scrollTo(text: String, middle: Boolean = false, part: Boolean = false) {
        val list = compose.onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
        var last: AssertionError? = null
        try {
            compose.waitUntil(60_000) {
                try {
                    list.performScrollToNode(hasText(text, substring = part))
                    true
                } catch (e: AssertionError) {
                    last = e
                    false
                }
            }
        } catch (e: ComposeTimeoutException) {
            // Why it wasn't found says more than how long somebody has waited for it.
            throw last ?: e
        }
        compose.waitForIdle()
        // It can still be behind the bar with the tabs, or under the bar at the top. A finger pulls the list until it is well in sight.
        val far = compose.onAllNodesWithText(text, substring = part)[0].fetchSemanticsNode().boundsInRoot.center.y - list.fetchSemanticsNode().boundsInRoot.center.y
        if (kotlin.math.abs(far) > 4f || middle) list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, far) }
        settle()
    }

    fun shoot(name: String) {
        settle()
        captureScreenRoboImage("build/shots/$name.png")
    }

    /** The screen as it is now, on phones and with settings that all have to work. With [wide] also on a tablet. */
    fun shootAll(name: String, wide: Boolean = true) {
        size(360, 800)
        shoot(name)
        size(360, 800, look = Look.DIMMED)
        shoot("$name-dimmed")
        size(320, 640)
        shoot("$name-small")
        size(360, 800, text = 1.5f)
        shoot("$name-large")
        if (wide) {
            size(800, 1280)
            shoot("$name-800")
            size(1280, 800)
            shoot("$name-1280")
        }
        size(360, 800)
    }

    /** With the way out that every sheet has for a screen reader, which is the same as a tap beside it. */
    fun closeSheet() {
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)).performSemanticsAction(SemanticsActions.Dismiss)
        settle()
    }

    private fun strip() = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
    private fun place() = strip().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]

    /** How many pixels of the strip in the reader are above the screen, and below it. A chapter that comes in above changes only the first one, and one that comes in below only the other. */
    fun above(): Float = place().value()
    fun below(): Float = place().run { maxValue() - value() }

    /** Moves the strip by exactly so many pixels. A finger loses some at the start. */
    fun scroll(by: Float) {
        strip().performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, by) }
        settle()
    }

    /** The words of the button that leads back, if it is there. The arrow at the top begins with the same ones. */
    fun wayBack(): String? = compose.onAllNodesWithText("Back to ", substring = true).fetchSemanticsNodes().firstOrNull()?.config?.get(SemanticsProperties.Text)?.joinToString { it.text }

    /** What a movement looks like so many milliseconds after [start]. */
    fun film(name: String, at: List<Int> = listOf(0, 50, 100, 200, 300, 400), start: () -> Unit) {
        settle()
        compose.mainClock.autoAdvance = false
        try {
            isFilming = true
            start()
            isFilming = false
            var now = 0
            for (moment in at) {
                compose.mainClock.advanceTimeBy((moment - now).toLong())
                now = moment
                captureScreenRoboImage("build/shots/$name-$moment.png")
            }
        } finally {
            isFilming = false
            compose.mainClock.autoAdvance = true
        }
        settle()
    }

    override fun close() {
        listening.dispose()
        scenario?.close()
        scope.stop()
        // A cover that was just coming is given up with its screen, but the last thing it wrote to the database may still be on its way.
        if (scenario != null) Thread.sleep(80)
        db.close()
    }
}

/** Ends everything in it and waits for that, so that nothing asks a database that is closed already. */
fun CoroutineScope.stop() = runBlocking {
    withTimeoutOrNull(10_000) { this@stop.coroutineContext[Job]!!.cancelAndJoin() }
}
