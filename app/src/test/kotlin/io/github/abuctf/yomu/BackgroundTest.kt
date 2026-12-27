package io.github.abuctf.yomu

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.github.abuctf.yomu.background.Background
import io.github.abuctf.yomu.background.CatchUp
import io.github.abuctf.yomu.background.Done
import io.github.abuctf.yomu.background.Notes
import io.github.abuctf.yomu.background.Press
import io.github.abuctf.yomu.background.TransferJob
import io.github.abuctf.yomu.background.TransferWorker
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.PageNote
import io.github.abuctf.yomu.data.PageNotes
import io.github.abuctf.yomu.data.PageTrouble
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.download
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
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.util.ReflectionHelpers
import yomu.comic.ImageSize
import yomu.engine.Net
import yomu.engine.Rest

/** What goes on while nobody looks, and what is said about it. */
@RunWith(AndroidJUnit4::class)
class BackgroundTest {
    @get:Rule(order = 0) val temporary = TemporaryFolder()
    @get:Rule(order = 1) val compose = createEmptyComposeRule()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val source = TestSource()
    private lateinit var phone: Phone
    private val notes get() = context.getSystemService(NotificationManager::class.java)
    private val jobs get() = context.getSystemService(JobScheduler::class.java)
    private val graph get() = phone.graph

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        shadowOf(context as android.app.Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        phone = Phone(compose, temporary.newFolder("Comics"), source)
        ApplicationProvider.getApplicationContext<TestApp>().graph = graph
        val strip = samplePages("The last letter")
        source.put("Salt Tower", *List(5) { day -> "${day + 1}. ${NAMES[day]}" to strip.map { it.named("$day") } }.toTypedArray())
    }

    @After
    fun tearDown() {
        phone.close()
        source.close()
    }

    private suspend fun take(): Long = graph.downloads.take(graph.downloads.look(source.search("salt").items.single()), Keep.ALL, newToo = true)
    private fun shown(): Map<String, String> = notes.activeNotifications.associate { it.notification.extras.getString(Notification.EXTRA_TITLE).orEmpty() to it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty() }
    private fun note(title: String): Notification = notes.activeNotifications.first { title in it.notification.extras.getString(Notification.EXTRA_TITLE).orEmpty() }.notification
    /** All of the way in the background, up to what is said at its end. */
    private suspend fun download(say: (Notification) -> Unit = {}) {
        graph.background.run(say = say)
        graph.background.tellNews()
    }
    private suspend fun until(what: () -> Boolean) = withTimeout(60_000) { while (!what()) delay(20) }

    private fun parameters(stopReason: Int = 0): JobParameters {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return (unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, JobParameters::class.java) as JobParameters).also { ReflectionHelpers.setField(it, "mStopReason", stopReason) }
    }

    @Test
    fun `the job downloads all of it, ends at once, and says which chapters are here`() = test {
        source.speed = 200_000
        val id = take()
        val job = Robolectric.buildService(TransferJob::class.java).create().get()
        assertThat(job.onStartJob(parameters())).isTrue()
        until { shadowOf(job).isJobFinished }
        assertThat(graph.library.chapters(id).first().map { it.chapter.state }.distinct()).containsExactly(State.READY)
        // It waits for the end of the job, because the note about what arrives goes with that.
        until { "5 new chapters are here" in shown() }
        assertThat(shown()["5 new chapters are here"]).isEqualTo("Salt Tower, chapters 1 to 5")
        assertThat(note("5 new chapters are here").actions.single().title.toString()).isEqualTo("Read chapter 1")
        assertThat(shadowOf(job).isRescheduleNeeded).isFalse()
    }

    @Test
    fun `the note says which chapter arrives, and how far it is`() = test {
        source.speed = 100_000
        take()
        val said = java.util.concurrent.CopyOnWriteArrayList<Notification>()
        download { said += it }
        val titles = said.map { it.extras.getString(Notification.EXTRA_TITLE) }
        assertThat(titles).contains("First light")
        // How many come after it stands beside the name of the app, where nothing cuts it off.
        assertThat(said.map { it.extras.run { getCharSequence(Notification.EXTRA_TEXT).toString() to getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty() } }.any { (text, more) -> Regex("Chapter [1-5], [1-6] of 6 pages").matches(text) && Regex("[1-4] more").matches(more) }).isTrue()
        val first = said.last { it.extras.getString(Notification.EXTRA_TITLE) == "First light" }
        assertThat(first.actions.map { it.title.toString() }).containsExactly("Pause", "Stop").inOrder()
        assertWithMessage("the picture and the color of the comic").that(first.getLargeIcon()).isNotNull()
        // The comic has its own colors only after its cover came, which can be later than the first chapter.
        val last = said.last { it.extras.getString(Notification.EXTRA_TITLE) in NAMES }
        assertThat(last.color).isEqualTo(graph.library.shelf.first().single().series.light.shine().lamp)
    }

    @Test
    fun `a chapter without a name is told apart by its comic`() = test {
        source.put("Night Bus", "1. " to samplePages("The last letter"), "2. " to samplePages("The bridge is out"))
        graph.downloads.take(graph.downloads.look(source.search("night").items.single()), Keep.ALL, newToo = true)
        source.speed = 100_000
        val said = java.util.concurrent.CopyOnWriteArrayList<Notification>()
        download { said += it }
        val note = said.first { it.extras.getString(Notification.EXTRA_TITLE) == "Chapter 1" }
        assertThat(note.extras.getCharSequence(Notification.EXTRA_TEXT).toString()).startsWith("Night Bus")
    }

    @Test
    fun `whoever has the app open isn't told what is on the screen anyway`() = test {
        take()
        graph.isSeen.value = true
        download()
        assertThat(shown()).isEmpty()
    }

    @Test
    fun `pause ends the job, and nothing starts it again`() = test {
        source.speed = 100_000
        take()
        val job = Robolectric.buildService(TransferJob::class.java).create().get()
        job.onStartJob(parameters())
        until { graph.downloads.status.value.values.any { it.state == yomu.engine.State.READY } }
        source.speed = 5_000
        context.sendBroadcast(Intent(context, Press::class.java).setAction(Press.PAUSE))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        until { shadowOf(job).isJobFinished }
        assertThat(graph.downloads.engine.paused.value).isTrue()
        assertWithMessage("the others are only paused").that(shown().keys.filter { "here" in it }).isEmpty()
        assertThat(WorkManager.getInstance(context).getWorkInfosForUniqueWork("later").get()).isEmpty()
    }

    @Test
    fun `stop in the note stops everything, and one press there brings it back`() = test {
        source.speed = 100_000
        val id = take()
        val job = Robolectric.buildService(TransferJob::class.java).create().get()
        job.onStartJob(parameters())
        until { graph.downloads.status.value.values.any { it.state == yomu.engine.State.READY } }
        source.speed = 5_000
        graph.background.tellOf(graph.library.chapters(id).first().last().chapter.id, true)
        fun press(what: Intent) {
            context.sendBroadcast(what)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        press(Intent(context, Press::class.java).setAction(Press.STOP))
        until { shown().keys.any { "stopped" in it } && shadowOf(job).isJobFinished }
        val rows = graph.library.chapters(id).first().map { it.chapter }
        val here = rows.count { it.state != State.AWAY }
        assertThat(here).isAtLeast(1)
        assertThat(shown()).containsExactly("${5 - here} downloads stopped", "What has arrived stays")
        assertThat(graph.downloads.status.value.values.none { it.state == yomu.engine.State.WANTED }).isTrue()
        source.speed = 0
        // The note is there longer than the line in the app.
        graph.downloads.undoIsOver()
        until { graph.background.waitedFor.value.isEmpty() }
        press(shadowOf(note("stopped").actions.single().actionIntent).savedIntent)
        until { graph.downloads.status.value.size == 5 }
        assertThat(shown()).isEmpty()
        assertWithMessage("whoever waited for one still does").that(graph.background.waitedFor.value).containsExactly(rows.last().id)
        download()
        assertThat(graph.library.chapters(id).first().map { it.chapter.state }.distinct()).containsExactly(State.READY)
    }

    @Test
    fun `Undo on that note leaves a chapter that is only read as it was, removed or not`() = test {
        source.most = 0
        val working = launch { graph.downloads.work() }
        val id = graph.downloads.take(graph.downloads.look(source.search("salt").items.single()), Keep.PICKED, newToo = false)
        val (first, second) = graph.library.chaptersNow(id)
        graph.downloads.get(id, listOf(second))
        graph.downloads.stop(id)
        graph.downloads.undoIsOver()
        suspend fun removed() = graph.library.chaptersNow(id).filter { it.dropped }.map { it.id }
        for (one in listOf(first, second)) {
            graph.downloads.letPass(one.id)
            graph.downloads.open(one, loaded = 1)
        }
        fun coming() = graph.downloads.status.value.values.count { it.state == yomu.engine.State.WANTED }
        until { coming() == 2 }
        assertThat(removed()).containsExactly(second.id)
        press(Notification.Action.Builder(null, "Stop", graph.background.notes.press(Press.STOP)).build())
        until { shown().keys.any { "stopped" in it } }
        assertThat(removed()).containsExactly(first.id, second.id)
        press(note("stopped").actions.single())
        until { coming() == 2 }
        withTimeout(60_000) { while (removed() != listOf(second.id)) delay(20) }
        assertThat(graph.downloads.passing.value.left.keys).containsExactly(first.id, second.id)

        // Now somebody closes the reader before they press it.
        press(Notification.Action.Builder(null, "Stop", graph.background.notes.press(Press.STOP)).build())
        until { shown().keys.any { "stopped" in it } }
        graph.downloads.close(second, loaded = 1)
        until { second.id !in graph.downloads.passing.value }
        press(note("stopped").actions.single())
        until { coming() == 2 }
        until { coming() == 1 && second.id !in graph.downloads.passing.value }
        assertThat(removed()).containsExactly(second.id)
        assertThat(graph.downloads.passing.value.left.keys).containsExactly(first.id)
        working.cancel()
    }

    @Test
    fun `when the Wi-Fi goes, the job ends at once and wants to come back`() = test {
        source.speed = 30_000
        take()
        val job = Robolectric.buildService(TransferJob::class.java).create().get()
        job.onStartJob(parameters())
        until { graph.downloads.status.value.values.any { it.active } }
        assertThat(job.onStopJob(parameters(JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY))).isTrue()
        assertThat(shown().keys).containsExactly("Waiting for Wi-Fi")
        until { graph.downloads.status.value.values.none { it.active } }
        assertThat(shadowOf(job).isJobFinished).isFalse()
        // A proper end leaves nothing behind.
        until { !context.getSharedPreferences("background", Context.MODE_PRIVATE).contains("beat") }
    }

    @Test
    fun `without Wi-Fi it says what it waits for, and one press lets it use mobile data`() = test {
        phone.hardware.net.value = Net(online = true, metered = true, wifi = false)
        take()
        val working = launch { graph.downloads.work() }
        until { graph.downloads.status.value.values.run { isNotEmpty() && all { it.why == yomu.engine.Why.NEEDS_WIFI } } }
        working.cancel()
        working.join()
        graph.background.after(Rest(null, setOf(yomu.engine.Why.NEEDS_WIFI)))
        assertThat(note("Waiting for Wi-Fi").actions.map { it.title.toString() }).containsExactly("Use mobile data")
        assertThat(shown()["Waiting for Wi-Fi"]).isEqualTo("Salt Tower, 5 chapters left. It carries on by itself.")
        val later = WorkManager.getInstance(context).getWorkInfosForUniqueWork("later").get().single()
        assertThat(later.state).isEqualTo(WorkInfo.State.ENQUEUED)
        assertThat(later.constraints.requiredNetworkType).isEqualTo(NetworkType.UNMETERED)

        context.sendBroadcast(Intent(context, Press::class.java).setAction(Press.MOBILE))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        until { shown().isEmpty() }
        assertThat(WorkManager.getInstance(context).getWorkInfosForUniqueWork("later").get().single().constraints.requiredNetworkType).isEqualTo(NetworkType.CONNECTED)
        assertThat(TestListenableWorkerBuilder<CatchUp>(context).build().doWork()).isEqualTo(ListenableWorker.Result.success())
        assertThat(graph.downloads.status.value.values.map { it.state }.distinct()).containsExactly(yomu.engine.State.READY)
    }

    @Test
    fun `a chapter whose pages are refused doesn't make the series ready, and is tried again`() = test {
        source.refused["salt-tower-2.-high-water/3"] = 500
        take()
        val before = System.currentTimeMillis()
        assertThat(TestListenableWorkerBuilder<CatchUp>(context).build().doWork()).isEqualTo(ListenableWorker.Result.success())
        assertThat(shown()).containsExactly("4 new chapters are here", "Salt Tower, chapters 1, 3, 4 and 5. 1 chapter needs you, see Downloads.")
        val stuck = graph.downloads.status.value.values.single { it.state == yomu.engine.State.WANTED }
        assertThat(stuck.until).isGreaterThan(before)
        val later = WorkManager.getInstance(context).getWorkInfosForUniqueWork("later").get().last { !it.state.isFinished }
        assertThat(later.initialDelayMillis).isIn(com.google.common.collect.Range.closed(60_000, stuck.until!! - before))
    }

    @Test
    fun `a chapter from a server at home doesn't keep the others from mobile data`() = test {
        graph.settings.change { it.copy(onlyWifi = false) }
        take()
        fun network() = WorkManager.getInstance(context).getWorkInfosForUniqueWork("later").get().last { !it.state.isFinished }.constraints.requiredNetworkType
        graph.background.after(Rest(System.currentTimeMillis() + 600_000, setOf(yomu.engine.Why.NEEDS_WIFI, yomu.engine.Why.SERVER_BUSY)))
        assertThat(network()).isEqualTo(NetworkType.CONNECTED)
        assertThat(shown()).isEmpty()
        graph.background.after(Rest(null, setOf(yomu.engine.Why.NEEDS_WIFI)))
        assertThat(network()).isEqualTo(NetworkType.UNMETERED)
        assertThat(shown().keys).containsExactly("Waiting for Wi-Fi")
    }

    @Test
    fun `chapters that only a server at home has can't use mobile data`() = test {
        val home = TestSource("home", "My server", local = true)
        val other = Phone(compose, temporary.newFolder("Other"), home)
        try {
            home.put("Salt Tower", "1. First light" to samplePages("The last letter"))
            other.graph.downloads.take(other.graph.downloads.look(home.search("salt").items.single()), Keep.ALL, newToo = true)
            other.graph.background.after(Rest(null, setOf(yomu.engine.Why.NEEDS_WIFI)))
            assertThat(note("Waiting for Wi-Fi").actions.orEmpty()).isEmpty()
        } finally {
            other.close()
            home.close()
        }
    }

    @Test
    fun `with a tunnel that leads home they can, and every place that says they wait offers it`() = test {
        val home = TestSource("home", "My server", local = true)
        val other = Phone(compose, temporary.newFolder("Other"), home)
        try {
            val page = samplePages("The last letter").first()
            for ((title, count) in listOf("Salt Tower" to 1, "Night Bus" to 3, "Paper Kite" to 12)) home.put(title, *Array(count) { "${it + 1}. Night ${it + 1}" to listOf(page.named("$title $it")) })
            other.hardware.net.value = Net(online = true, metered = true, wifi = false, tunnel = true)
            val downloads = other.graph.downloads
            downloads.take(downloads.look(home.search("salt").items.single()), Keep.ALL, newToo = true)
            other.graph.background.after(Rest(null, setOf(yomu.engine.Why.NEEDS_WIFI)))
            assertThat(note("Waiting for Wi-Fi").actions.map { it.title.toString() }).containsExactly("Use mobile data")
            fun shoot(name: String) {
                other.shoot(name)
                other.size(320, 640, text = 2f)
                other.shoot("$name-200")
                other.size(360, 800)
            }
            fun areHere(title: String, count: Int) = compose.waitUntil(60_000) { other.chapters(title).count { it.state == State.READY } == count }

            for (title in listOf("night", "paper")) downloads.begin(downloads.look(home.search(title).items.single()), emptySet(), null)
            other.size(360, 800)
            other.startInLibrary()
            // So few come at once, and the line at the bottom offers it.
            other.tap("Night Bus", first = true)
            other.press("Choose how many chapters to download")
            other.waitFor("Waiting for Wi-Fi with 3 chapters")
            shoot("tunnel-line")
            other.tap("Use mobile data")
            areHere("Night Bus", 3)
            other.back()
            // With more there is a choice.
            other.tap("Paper Kite", first = true)
            other.press("Choose how many chapters to download")
            other.waitFor("Wait for Wi-Fi")
            shoot("tunnel-sheet")
            other.tap("Use mobile data")
            other.tap("Download 10 chapters")
            areHere("Paper Kite", 10)
            assertThat(other.chapters("Salt Tower").single().state).isEqualTo(State.AWAY)

            other.back()
            other.scrollTo("Salt Tower")
            other.tap("Salt Tower", first = true)
            other.tap("Read chapter 1")
            other.waitFor("This chapter waits for your home Wi-Fi.")
            other.back()
            other.back()
            other.tap("Downloads")
            other.waitFor("Waiting for your home Wi-Fi")
            shoot("tunnel-waits")
            other.tap("Use mobile data once")
            areHere("Salt Tower", 1)
        } finally {
            other.close()
            home.close()
        }
    }

    @Test
    fun `who asked to be told is told, also after Android ended the app`() = test {
        source.swapped["salt-tower-2.-high-water/3"] = "<html>Not found</html>".toByteArray()
        val chapters = graph.library.chapters(take()).first().map { it.chapter }
        graph.background.tellOf(chapters[0].id, true)
        graph.background.tellOf(chapters[2].id, true)
        graph.background.tellOf(chapters[4].id, true)
        graph.background.tellOf(chapters[4].id, false)
        val anew = Background(context, graph)
        assertThat(anew.waitedFor.value).containsExactly(chapters[0].id, chapters[2].id)
        anew.run(short = true) {}
        anew.tellNews()
        assertThat(anew.waitedFor.value).isEmpty()
        assertThat(shown()["Salt Tower, chapter 1 is ready"]).isEqualTo("First light")
        assertWithMessage("nobody hears of the same chapter twice").that(shown()["2 new chapters are here"]).isEqualTo("Salt Tower, chapters 4 and 5. 1 chapter needs you, see Downloads.")
        // Each of them leads to its own chapter.
        fun leadsTo(title: String) = shadowOf(note(title).contentIntent).savedIntent.getLongExtra(Notes.CHAPTER, 0)
        assertThat(listOf("Salt Tower, chapter 1 is ready", "Salt Tower, chapter 3 is ready").map(::leadsTo)).containsExactly(chapters[0].id, chapters[2].id).inOrder()
    }

    @Test
    fun `a chapter with a page missing says so`() = test {
        val notes = PageNotes.write(List(6) { i -> if (i == 2) PageNote(null, PageTrouble.MISSING) else PageNote(ImageSize(800, 1200)) })
        val chapter = graph.library.chapters(take()).first().first().chapter
        graph.background.notes.ready(chapter.copy(state = State.FLAWED, pages = 6, notes = notes), "Salt Tower")
        assertThat(shown()).containsExactly("Salt Tower, chapter 1 is ready", "Page 3 is missing")
        graph.background.notes.clear()
        graph.background.notes.ready(chapter.copy(state = State.BROKEN), "Salt Tower")
        assertThat(shown()).isEmpty()
    }

    @Test
    fun `the older way downloads as well`() = test {
        val id = take()
        assertThat(TestListenableWorkerBuilder<TransferWorker>(context).build().doWork()).isEqualTo(ListenableWorker.Result.success())
        assertThat(graph.library.chapters(id).first().map { it.chapter.state }.distinct()).containsExactly(State.READY)
        assertThat(shown().keys).contains("5 new chapters are here")
    }

    @Test
    fun `only what somebody asked to hear of makes a sound`() = test {
        val chapters = graph.library.chapters(take()).first().map { it.chapter }
        graph.background.tellOf(chapters[1].id, true)
        download()
        fun sound(title: String) = notes.getNotificationChannel(note(title).channelId).importance
        assertThat(sound("4 new chapters are here")).isEqualTo(NotificationManager.IMPORTANCE_LOW)
        assertThat(sound("Salt Tower, chapter 2 is ready")).isEqualTo(NotificationManager.IMPORTANCE_DEFAULT)
    }

    @Test
    fun `the only chapter that came was announced already, and isn't told a second time`() = test {
        val chapter = graph.library.chapters(take()).first().last().chapter
        download()
        graph.background.notes.clear()
        source.series["Salt Tower"] = source.series.getValue("Salt Tower") + TestSource.Item("salt-tower-6", "6", "The last stair", samplePages("The bridge is out"))
        graph.downloads.lookForNew(rightNow = true)
        graph.background.tellOf(graph.library.chapters(chapter.seriesId).first().last().chapter.id, true)
        download()
        assertThat(shown()).containsExactly("Salt Tower, chapter 6 is ready", "The last stair")
    }

    @Test
    fun `whoever had switched the old notes off doesn't get the new ones`() {
        notes.createNotificationChannel(NotificationChannel("ready", "Ready to read", NotificationManager.IMPORTANCE_NONE))
        Notes(context)
        assertThat(listOf("news", "asked").map { notes.getNotificationChannel(it).importance }.distinct()).containsExactly(NotificationManager.IMPORTANCE_NONE)
        assertThat(notes.getNotificationChannel("ready")).isNull()
    }

    @Test
    fun `what is here is told when nothing arrives any more, and only what came while nobody looked`() = test {
        source.speed = 60_000
        take()
        graph.isSeen.value = true
        val said = java.util.concurrent.CopyOnWriteArrayList<Notification>()
        val running = launch(kotlinx.coroutines.Dispatchers.Default) { graph.background.run { said += it } }
        until { said.any { it.`when` > 0 && "of 6 pages" in it.extras.getCharSequence(Notification.EXTRA_TEXT).toString() } }
        graph.isSeen.value = false
        source.speed = 0
        running.join()
        assertWithMessage("the note about what arrives is still there").that(shown()).isEmpty()
        assertWithMessage("its age is that of the last page").that(said.last { it.actions != null }.`when`).isAtMost(graph.downloads.engine.pace.value.lastProgress)
        graph.background.tellNews()
        assertThat(shown().keys.single()).isEqualTo("5 new chapters are here")
        graph.background.notes.clear()
        graph.background.tellNews()
        assertThat(shown()).isEmpty()
    }

    @Test
    fun `new chapters are found without anybody looking`() = test {
        val id = take()
        download()
        phone.graph.background.notes.clear()
        assertThat(shown()).isEmpty()
        val more = samplePages("The bridge is out")
        source.series["Salt Tower"] = source.series.getValue("Salt Tower") + TestSource.Item("salt-tower-6", "6", "The last stair", more)
        // It was looked at a moment ago, and a source isn't asked again that soon.
        assertThat(graph.downloads.lookForNew()).isEqualTo(0)
        assertThat(graph.downloads.lookForNew(rightNow = true)).isEqualTo(1)
        assertThat(TestListenableWorkerBuilder<CatchUp>(context).build().doWork()).isEqualTo(ListenableWorker.Result.success())
        assertThat(graph.library.chapters(id).first()).hasSize(6)
        assertWithMessage("only what just came").that(shown()).containsExactly("1 new chapter is here", "Salt Tower, chapter 6")
    }

    /** One more chapter is out, and its source may be asked for it. */
    private fun comesOut(number: Int) {
        source.series["Salt Tower"] = source.series.getValue("Salt Tower") + TestSource.Item("salt-tower-$number", "$number", "The stair $number", samplePages("The bridge is out").map { it.named("new $number") })
        phone.lookedLongAgo()
    }
    private suspend fun lookAndCatchUp() = assertThat(TestListenableWorkerBuilder<CatchUp>(context).build().doWork()).isEqualTo(ListenableWorker.Result.success())
    private suspend fun away() = graph.library.chaptersNow(graph.downloads.origins.first().single().seriesId).filter { it.state == State.AWAY }.map { it.number }
    private fun press(button: Notification.Action) {
        context.sendBroadcast(shadowOf(button.actionIntent).savedIntent)
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }
    private fun later(name: String = "later") = WorkManager.getInstance(context).getWorkInfosForUniqueWork(name).get().filter { !it.state.isFinished }
    private val onMobile = Net(online = true, metered = true, wifi = false)

    @Test
    fun `a new chapter that waits for Wi-Fi is told at once, with how large it is`() = test {
        take()
        download()
        graph.background.notes.clear()
        phone.hardware.net.value = onMobile
        comesOut(6)
        lookAndCatchUp()
        val size = Regex("\\d+ KB")
        assertThat(shown().keys).containsExactly("Chapter 6 is out")
        assertThat(shown().values.single().replace(size, "SIZE")).isEqualTo("Salt Tower, SIZE. It downloads on Wi-Fi.")
        assertThat(note("is out").actions.map { it.title.toString() }).containsExactly("Use mobile data")
        assertWithMessage("it comes by itself").that(later().map { it.constraints.requiredNetworkType }).containsExactly(NetworkType.UNMETERED)

        // The next one goes into the same note.
        comesOut(7)
        lookAndCatchUp()
        assertThat(shown().mapValues { it.value.replace(size, "SIZE") }).containsExactly("2 new chapters are out", "Salt Tower, chapters 6 and 7, SIZE. They download on Wi-Fi.")
        assertWithMessage("one is enough").that(later()).hasSize(1)

        // Whoever has wiped that away isn't told a second time.
        graph.background.notes.clear()
        phone.lookedLongAgo()
        lookAndCatchUp()
        assertThat(shown()).isEmpty()

        phone.hardware.net.value = Net(online = true)
        lookAndCatchUp()
        assertThat(shown()).containsExactly("2 new chapters are here", "Salt Tower, chapters 6 and 7")
    }

    @Test
    fun `one press gets a new chapter over mobile data, and the note says what comes of it`() = test {
        take()
        download()
        graph.background.notes.clear()
        phone.hardware.net.value = onMobile
        comesOut(6)
        lookAndCatchUp()
        press(note("Chapter 6 is out").actions.single())
        until { "on its way" in shown()["Chapter 6 is out"].orEmpty() }
        assertThat(note("Chapter 6 is out").actions.orEmpty()).isEmpty()
        until { later().any { it.constraints.requiredNetworkType == NetworkType.CONNECTED } }
        assertThat(graph.settings.prefs.value.onlyWifi).isTrue()
        lookAndCatchUp()
        assertThat(away()).isEmpty()
        assertThat(shown()).containsExactly("1 new chapter is here", "Salt Tower, chapter 6")
    }

    @Test
    fun `a yes to mobile data is for the chapters in that note, and the next one is told while they come`() = test {
        take()
        download()
        graph.background.notes.clear()
        phone.hardware.net.value = onMobile
        comesOut(6)
        lookAndCatchUp()
        press(note("Chapter 6 is out").actions.single())
        until { "on its way" in shown()["Chapter 6 is out"].orEmpty() }
        comesOut(7)
        lookAndCatchUp()
        assertThat(away()).containsExactly("7")
        assertThat(shown().keys).containsExactly("Chapter 7 is out", "1 new chapter is here")
        assertThat(shown()["Chapter 7 is out"]).endsWith("It downloads on Wi-Fi.")
        assertThat(shown()["1 new chapter is here"]).isEqualTo("Salt Tower, chapter 6")
    }

    @Test
    fun `whoever stops everything isn't told any more that a new chapter comes`() = test {
        take()
        download()
        graph.background.notes.clear()
        phone.hardware.net.value = onMobile
        comesOut(6)
        lookAndCatchUp()
        assertThat(shown().keys).containsExactly("Chapter 6 is out")
        press(Notification.Action.Builder(null, "Stop", graph.background.notes.press(Press.STOP)).build())
        until { shown().keys.any { "stopped" in it } }
        assertThat(shown().keys.none { "is out" in it }).isTrue()
    }

    @Test
    fun `somebody who only wants to hear of new chapters decides about each of them`() = test {
        val id = take()
        download()
        graph.background.notes.clear()
        graph.downloads.followNew(id, false)
        comesOut(6)
        lookAndCatchUp()
        assertThat(graph.library.chapters(id).first()).hasSize(6)
        assertWithMessage("nobody has asked for that").that(shown()).isEmpty()

        graph.downloads.tellNew(id, true)
        comesOut(7)
        lookAndCatchUp()
        assertThat(shown().keys).containsExactly("Chapter 7 is out")
        assertThat(away()).containsExactly("6", "7")
        press(note("is out").actions.single { it.title == "Download" })
        until { "on its way" in shown()["Chapter 7 is out"].orEmpty() }
        lookAndCatchUp()
        assertThat(away()).containsExactly("6")
        assertThat(shown()).containsExactly("1 new chapter is here", "Salt Tower, chapter 7")

        // With mobile data there are two ways.
        graph.background.notes.clear()
        WorkManager.getInstance(context).cancelUniqueWork("later").result.get()
        phone.hardware.net.value = onMobile
        comesOut(8)
        lookAndCatchUp()
        assertThat(note("Chapter 8 is out").actions.map { it.title.toString() }).containsExactly("Download on Wi-Fi", "Use mobile data").inOrder()
        assertThat(later()).isEmpty()
        press(note("is out").actions.first())
        until { "It downloads on Wi-Fi" in shown()["Chapter 8 is out"].orEmpty() }
        assertThat(note("is out").actions.map { it.title.toString() }).containsExactly("Use mobile data")
        until { later().any { it.constraints.requiredNetworkType == NetworkType.UNMETERED } }
        assertThat(away()).containsExactly("6", "8")
    }

    @Test
    fun `on mobile data only those comics are asked for that somebody wants to hear of`() = test {
        val id = take()
        download()
        graph.background.notes.clear()
        graph.downloads.followNew(id, false)
        phone.hardware.net.value = onMobile
        comesOut(6)
        lookAndCatchUp()
        assertThat(graph.library.chapters(id).first()).hasSize(5)
        graph.downloads.tellNew(id, true)
        // Whoever has the app open sees it there.
        graph.isSeen.value = true
        lookAndCatchUp()
        assertThat(graph.library.chapters(id).first()).hasSize(6)
        assertThat(shown()).isEmpty()

        // It has come from a file, and its chapters come only once somebody has asked for them.
        graph.downloads.followNew(id, true)
        graph.downloads.tellNew(id, false)
        phone.cameBack(id)
        comesOut(7)
        lookAndCatchUp()
        assertThat(graph.library.chapters(id).first()).hasSize(6)
        phone.hardware.net.value = Net(online = true)
        lookAndCatchUp()
        assertThat(graph.library.chapters(id).first()).hasSize(7)
    }

    @Test
    fun `a look that begins as the phone gets another network knows that one already`() = test {
        val chapter = graph.library.chaptersNow(take()).first().download!!
        repeat(50) {
            phone.hardware.net.value = onMobile
            assertThat(graph.downloads.hasToWait to graph.downloads.canCome(chapter)).isEqualTo(true to false)
            phone.hardware.net.value = Net(online = true)
            assertThat(graph.downloads.hasToWait to graph.downloads.canCome(chapter)).isEqualTo(false to true)
        }
    }

    @Test
    fun `while downloads are paused, no note says that something comes`() = test {
        val id = take()
        download()
        graph.background.notes.clear()
        graph.downloads.pause(true)
        comesOut(6)
        lookAndCatchUp()
        assertThat(shown()["Chapter 6 is out"]).endsWith("Downloads are paused.")
        press(note("is out").actions.single { it.title == "Go on" })
        until { "on its way" in shown()["Chapter 6 is out"].orEmpty() }
        assertThat(graph.downloads.engine.paused.value).isFalse()
        until { later().isNotEmpty() }
        lookAndCatchUp()
        assertThat(shown()).containsExactly("1 new chapter is here", "Salt Tower, chapter 6")

        // The same for one that somebody gets from the note, and for a pause that comes later.
        graph.background.notes.clear()
        graph.downloads.followNew(id, false)
        graph.downloads.tellNew(id, true)
        graph.downloads.pause(true)
        phone.hardware.net.value = onMobile
        comesOut(7)
        lookAndCatchUp()
        press(note("Chapter 7 is out").actions.single { it.title == "Download on Wi-Fi" })
        until { "Downloads are paused" in shown()["Chapter 7 is out"].orEmpty() }
        press(note("is out").actions.single())
        until { "It downloads on Wi-Fi" in shown()["Chapter 7 is out"].orEmpty() }
        press(Notification.Action.Builder(null, "Pause", graph.background.notes.press(Press.PAUSE)).build())
        until { "Downloads are paused" in shown()["Chapter 7 is out"].orEmpty() }
    }

    @Test
    fun `a new chapter doesn't wait for one that is only tried again hours later`() = test {
        val id = take()
        download()
        val refused = "salt-tower-6/2"
        source.refused[refused] = 404
        comesOut(6)
        lookAndCatchUp()
        until { later().singleOrNull()?.let { it.nextScheduleTimeMillis > System.currentTimeMillis() + 30 * 60_000 } == true }
        phone.hardware.net.value = onMobile
        comesOut(7)
        lookAndCatchUp()
        assertThat(shown()["Chapter 7 is out"]).endsWith("It downloads on Wi-Fi.")
        assertThat(later().single().nextScheduleTimeMillis).isLessThan(System.currentTimeMillis() + 20 * 60_000)
        assertThat(graph.library.chapters(id).first()).hasSize(7)
    }

    @Test
    fun `a chapter that is here isn't said to be out any more, also if Android had ended the run in which it came`() = test {
        val id = take()
        download()
        graph.background.notes.clear()
        phone.hardware.net.value = onMobile
        comesOut(6)
        lookAndCatchUp()
        assertThat(shown().keys).containsExactly("Chapter 6 is out")
        // Nobody gets to the end of this one.
        phone.hardware.net.value = Net(online = true)
        val run = launch(kotlinx.coroutines.Dispatchers.Default) { graph.background.run(short = true) {} }
        withTimeout(60_000) { while (graph.library.chaptersNow(id).any { it.state != State.READY }) delay(20) }
        run.cancel()
        run.join()
        assertThat(shown().keys).containsExactly("Chapter 6 is out")
        phone.hardware.net.value = onMobile
        lookAndCatchUp()
        assertThat(shown()).containsExactly("1 new chapter is here", "Salt Tower, chapter 6")
    }

    @Test
    fun `a chapter that came over mobile data is told, whatever else waits for Wi-Fi`() = test {
        val id = take()
        download()
        graph.background.notes.clear()
        graph.downloads.followNew(id, false)
        graph.downloads.tellNew(id, true)
        phone.hardware.net.value = onMobile
        comesOut(6)
        lookAndCatchUp()
        press(note("Chapter 6 is out").actions.single { it.title == "Download on Wi-Fi" })
        until { "on Wi-Fi" in shown()["Chapter 6 is out"].orEmpty() }
        comesOut(7)
        lookAndCatchUp()
        press(note("Chapter 7 is out").actions.single { it.title == "Use mobile data" })
        until { "on its way" in shown()["Chapter 7 is out"].orEmpty() }
        lookAndCatchUp()
        assertThat(away()).containsExactly("6")
        assertThat(shown()["1 new chapter is here"]).isEqualTo("Salt Tower, chapter 7")
        assertThat(shown().keys.none { "is out" in it }).isTrue()
    }

    @Test
    fun `without a network a press on the note says what the chapter waits for`() = test {
        val id = take()
        download()
        graph.background.notes.clear()
        graph.downloads.followNew(id, false)
        graph.downloads.tellNew(id, true)
        comesOut(6)
        lookAndCatchUp()
        phone.hardware.net.value = Net(online = false)
        press(note("Chapter 6 is out").actions.single())
        until { "It downloads on Wi-Fi" in shown()["Chapter 6 is out"].orEmpty() }
        press(note("is out").actions.single { it.title == "Use mobile data" })
        until { "on its way" in shown()["Chapter 6 is out"].orEmpty() }
        assertThat(note("is out").actions.orEmpty()).isEmpty()
        until { later().any { it.constraints.requiredNetworkType == NetworkType.CONNECTED } }
    }

    @Test
    fun `a comic that is back without its chapters can be told of too, but not of what somebody has skipped`() = test {
        val id = take()
        download()
        graph.background.notes.clear()
        graph.downloads.followNew(id, false)
        graph.downloads.tellNew(id, true)
        phone.cameBack(id)
        // Whoever reads chapter 4 has left the first ones out, and one of those comes into the list only now.
        val rows = graph.library.chapters(id).first()
        graph.library.keepPlace(graph.library.seriesNow(id)!!, rows[3].chapter, page = 1, inPage = 0.0, part = 0.3, finished = false)
        source.series["Salt Tower"] = source.series.getValue("Salt Tower").toMutableList().apply { add(2, TestSource.Item("salt-tower-2.5", "2.5", "In between", samplePages("The bridge is out").map { it.named("between") })) }
        comesOut(6)
        lookAndCatchUp()
        assertThat(graph.library.chapters(id).first()).hasSize(7)
        assertThat(shown().keys).containsExactly("Chapter 6 is out")
    }

    @Test
    fun `whoever waits for ten new chapters hears of them once, when there are ten`() = test {
        val id = take()
        download()
        graph.background.notes.clear()
        graph.downloads.aim(id, Aim.GATHERS)
        phone.hardware.net.value = onMobile
        for (number in 6..14) {
            comesOut(number)
            lookAndCatchUp()
        }
        assertWithMessage("nine are not ten").that(shown()).isEmpty()
        assertThat(later("gathered")).isEmpty()
        comesOut(15)
        lookAndCatchUp()
        val size = Regex("[\\d.]+ MB")
        assertThat(shown().mapValues { it.value.replace(size, "SIZE") }).containsExactly("10 new chapters are out", "Salt Tower, chapters 6 to 15, SIZE. They download on Wi-Fi.")
        assertThat(note("are out").actions.map { it.title.toString() }).containsExactly("Use mobile data")
        assertThat(away()).hasSize(10)
        assertWithMessage("they come by themselves").that(later("gathered").map { it.constraints.requiredNetworkType }).containsExactly(NetworkType.UNMETERED)
        assertWithMessage("and hold up nothing that has a time of its own").that(later()).isEmpty()

        // Whoever has wiped that away isn't told a second time.
        graph.background.notes.clear()
        phone.lookedLongAgo()
        lookAndCatchUp()
        assertThat(shown()).isEmpty()
        assertWithMessage("one is enough").that(later("gathered")).hasSize(1)

        comesOut(16)
        lookAndCatchUp()
        press(note("11 new chapters are out").actions.single())
        until { "on their way" in shown()["11 new chapters are out"].orEmpty() }
        lookAndCatchUp()
        assertThat(away()).isEmpty()
        assertThat(shown()).containsExactly("11 new chapters are here", "Salt Tower, chapters 6 to 16")
    }

    @Test
    fun `nobody hears of the new chapters of a comic that is paused, until it goes on`() = test {
        val id = take()
        download()
        graph.background.notes.clear()
        graph.downloads.followNew(id, false)
        graph.downloads.tellNew(id, true)
        graph.downloads.aim(id, Aim.PAUSED)
        comesOut(6)
        lookAndCatchUp()
        assertThat(graph.library.chapters(id).first()).hasSize(6)
        assertThat(shown()).isEmpty()

        // Whoever asks to hear of them means that it goes on.
        val aimed = graph.downloads.tellNew(id, true)!!
        assertThat(graph.library.aim(id).first()).isEqualTo(Aim.READING)
        comesOut(7)
        lookAndCatchUp()
        assertThat(shown().keys).containsExactly("Chapter 7 is out")
        assertThat(away()).containsExactly("6", "7")
        graph.downloads.takeBack(aimed)
        assertThat(graph.library.aim(id).first()).isEqualTo(Aim.PAUSED)
        assertWithMessage("it is about a comic that stands still, and nothing else").that(graph.downloads.tellNew(id, false)).isNull()
        assertThat(graph.library.aim(id).first()).isEqualTo(Aim.PAUSED)
    }

    @Test
    fun `on mobile data nobody asks for the new chapters of a comic that is paused`() = test {
        val id = take()
        download()
        graph.downloads.aim(id, Aim.PAUSED)
        phone.hardware.net.value = onMobile
        comesOut(6)
        lookAndCatchUp()
        assertThat(graph.library.chapters(id).first()).hasSize(5)
        phone.hardware.net.value = Net(online = true)
        lookAndCatchUp()
        assertThat(graph.library.chapters(id).first()).hasSize(6)
    }

    @Test
    fun `the daily look needs no Wi-Fi, but spends nothing abroad`() = test {
        val id = take()
        fun daily() = WorkManager.getInstance(context).getWorkInfosForUniqueWork("daily").get().filter { !it.state.isFinished }.map { it.constraints.requiredNetworkType }
        val watching = launch(kotlinx.coroutines.Dispatchers.Default) { graph.background.watch() }
        until { daily() == listOf(NetworkType.NOT_ROAMING) }
        graph.downloads.followNew(id, false)
        until { daily().isEmpty() }
        graph.downloads.tellNew(id, true)
        until { daily() == listOf(NetworkType.NOT_ROAMING) }
        watching.cancel()
    }

    @Test
    fun `the job is asked for once, and again when only the network it may use has changed`() = test {
        source.speed = 20_000
        take()
        val watching = launch(kotlinx.coroutines.Dispatchers.Default) { graph.background.watch() }
        until { jobs.allPendingJobs.any { it.isUserInitiated } }
        val job = jobs.allPendingJobs.single { it.isUserInitiated }
        @Suppress("DEPRECATION")
        assertThat(job.networkType).isEqualTo(JobInfo.NETWORK_TYPE_UNMETERED)
        graph.settings.change { it.copy(onlyWifi = false) }
        @Suppress("DEPRECATION")
        until { jobs.allPendingJobs.single { it.isUserInitiated }.networkType == JobInfo.NETWORK_TYPE_ANY }
        val same = jobs.allPendingJobs.single { it.isUserInitiated }
        graph.downloads.pause(true)
        graph.downloads.pause(false)
        delay(300)
        assertWithMessage("a second one would stop the first").that(jobs.allPendingJobs.single { it.isUserInitiated }).isSameInstanceAs(same)
        watching.cancel()
    }

    @Test
    fun `whoever stops a chapter doesn't wait for it any more, once they can't take that back`() = test {
        phone.hardware.net.value = Net(online = false, wifi = false)
        val id = take()
        val chapter = graph.library.chapters(id).first().first().chapter.id
        graph.background.tellOf(chapter, true)
        val stopped = graph.downloads.stop(id)
        graph.downloads.getBack(id, stopped)
        graph.downloads.undoIsOver()
        delay(300)
        assertWithMessage("taken back").that(graph.background.waitedFor.value).containsExactly(chapter)
        // The app ends before that is over, and "Undo" on the note starts it anew.
        val again = graph.downloads.stop(id)
        val next = phone.anew()
        next.background.undoStop(again.map { it.id }, listOf(chapter))
        assertWithMessage("taken back after a new start").that(next.background.waitedFor.value).containsExactly(chapter)
        graph.downloads.getBack(id, again)
        graph.downloads.stop(id)
        assertWithMessage("as long as there is Undo").that(graph.background.waitedFor.value).containsExactly(chapter)
        graph.downloads.undoIsOver()
        until { graph.background.waitedFor.value.isEmpty() }
    }

    @Test
    fun `a phone that stops a download is told on, once`() = test {
        source.speed = 20_000
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofHours(3))
        val store = context.getSharedPreferences("background", Context.MODE_PRIVATE)
        fun cutOff(minutesAgo: Long) = store.edit().putLong("beat", System.currentTimeMillis() - minutesAgo * 60_000).commit()
        val beat = graph.background.beat
        cutOff(2)
        beat.lookBack()
        assertWithMessage("a short gap is nothing").that(beat.stopped.value).isNull()
        cutOff(4 * 60)
        beat.lookBack()
        assertWithMessage("the phone was off since").that(beat.stopped.value).isNull()
        assertThat(store.contains("beat")).isFalse()

        take()
        cutOff(70)
        phone.size(360, 800)
        phone.start()
        phone.tap("Downloads")
        phone.waitFor("Your phone stopped the download")
        phone.shoot("stopped")
        phone.tap("Show me the step")
        phone.waitFor("Set it to No restrictions")
        phone.shoot("keep-going")
        phone.tap("Carry on while I watch")
        phone.waitFor("Tap to go back")
        phone.shoot("night")
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Downloads on a dark screen")).assertExists()
        phone.back()
        phone.press("Close")
        compose.waitForIdle()
        assertThat(phone.sees("Your phone stopped the download")).isFalse()
        assertWithMessage("a proper end leaves nothing behind").that(store.contains("beat")).isFalse()
    }

    @Test
    fun `the dark screen lets the phone sleep before its battery is empty`() = test {
        // Slow, and not silent: after a moment of silence the screen would speak of the internet instead.
        source.speed = 500
        val id = take()
        fun battery(level: Int, plugged: Int) = @Suppress("DEPRECATION") context.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_LEVEL, level).putExtra(BatteryManager.EXTRA_SCALE, 100).putExtra(BatteryManager.EXTRA_PLUGGED, plugged))
        battery(60, plugged = 0)
        phone.size(360, 800)
        phone.start()
        phone.press("Settings")
        phone.waitFor("When Yomu is closed")
        compose.onNodeWithText("When Yomu is closed").performScrollTo().performClick()
        phone.tap("Carry on while I watch")
        phone.waitFor("Plug your phone in. The screen stays on.")
        fun staysOn() = phone.ask { activity -> generateSequence(listOf(activity.window.decorView)) { all -> all.flatMap { view -> (view as? android.view.ViewGroup)?.let { group -> List(group.childCount, group::getChildAt) }.orEmpty() }.ifEmpty { null } }.flatten().any { it.keepScreenOn } }
        assertThat(staysOn()).isTrue()
        battery(20, plugged = 0)
        phone.waitFor("Stopped at 20% battery. 5 chapters are left.")
        assertThat(staysOn()).isFalse()
        battery(20, plugged = BatteryManager.BATTERY_PLUGGED_AC)
        phone.waitFor("Plug your phone in. The screen stays on.")
        assertThat(staysOn()).isTrue()
        // What is on the line already would go on as slowly, so it begins again.
        source.speed = 0
        graph.downloads.pause(true)
        until { graph.downloads.status.value.values.none { it.active } }
        graph.downloads.pause(false)
        withTimeout(60_000) { graph.library.chapters(id).first { rows -> rows.all { it.chapter.state == State.READY } } }
        phone.waitFor("All 5 chapters are here")
        assertThat(staysOn()).isFalse()
        phone.tap("Tap to go back")
        phone.waitFor("Test it")
    }

    @Test
    fun `the hour on the dark screen is a whole step of five minutes, and doesn't move with every page`() {
        var now = 0L
        val done = Done { now }
        fun minutes(count: Double) = (count * 60_000).toLong()
        assertThat(done.at(null)).isNull()
        assertThat(done.at(minutes(21.0))).isEqualTo(minutes(25.0))
        now = minutes(10.0)
        assertThat(done.at(minutes(17.0))).isEqualTo(minutes(25.0))
        assertThat(done.at(null)).isNull()
        assertThat(done.at(minutes(28.0))).isEqualTo(minutes(40.0))
    }

    @Test
    fun `a note leads to what it speaks of`() = test {
        val id = take()
        download()
        val note = note("5 new chapters are here")
        phone.size(360, 800)
        phone.start()
        // Whoever opens the app has seen it.
        until { shown().isEmpty() }
        phone.send(shadowOf(note.contentIntent).savedIntent)
        phone.waitFor("Read chapter 1")
        phone.send(shadowOf(note.actions.single().actionIntent).savedIntent)
        compose.waitForIdle()
        until { phone.settle(1); !phone.sees("Read chapter 1") }
        phone.back()
        phone.waitFor("5 chapters")
        assertThat(id).isGreaterThan(0)
    }

    private companion object {
        val NAMES = listOf("First light", "High water", "The lamp", "Low tide", "The bridge")
    }
}
