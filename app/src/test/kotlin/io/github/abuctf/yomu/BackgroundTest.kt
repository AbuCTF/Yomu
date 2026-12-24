package io.github.abuctf.yomu

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.junit4.createEmptyComposeRule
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
import io.github.abuctf.yomu.background.CatchUp
import io.github.abuctf.yomu.background.Press
import io.github.abuctf.yomu.background.TransferJob
import io.github.abuctf.yomu.background.TransferWorker
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.data.State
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
import yomu.engine.Net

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
        source.put("Salt Tower", *List(5) { day -> "${day + 1}. Day ${day + 1}" to strip.map { it.named("$day") } }.toTypedArray())
    }

    @After
    fun tearDown() {
        phone.close()
        source.close()
    }

    private suspend fun take(): Long = graph.downloads.take(graph.downloads.look(source.search("salt").items.single()), Keep.ALL, newToo = true)
    private fun shown(): Map<String, String> = notes.activeNotifications.associate { it.notification.extras.getString(Notification.EXTRA_TITLE).orEmpty() to it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty() }
    private fun note(title: String): Notification = notes.activeNotifications.first { title in it.notification.extras.getString(Notification.EXTRA_TITLE).orEmpty() }.notification
    private suspend fun until(what: () -> Boolean) = withTimeout(30_000) { while (!what()) delay(20) }

    private fun parameters(stopReason: Int = 0): JobParameters {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        return (unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, JobParameters::class.java) as JobParameters).also { ReflectionHelpers.setField(it, "mStopReason", stopReason) }
    }

    @Test
    fun `the job downloads all of it, ends at once, and says that the series is ready`() = test {
        source.speed = 200_000
        val id = take()
        val job = Robolectric.buildService(TransferJob::class.java).create().get()
        assertThat(job.onStartJob(parameters())).isTrue()
        until { shadowOf(job).isJobFinished }
        assertThat(graph.library.chapters(id).first().map { it.chapter.state }.distinct()).containsExactly(State.READY)
        assertThat(shown()["Salt Tower is ready"]).isEqualTo("All 5 chapters are on your phone")
        assertThat(note("Salt Tower is ready").actions.single().title.toString()).isEqualTo("Read chapter 1")
        assertThat(shadowOf(job).isRescheduleNeeded).isFalse()
    }

    @Test
    fun `the note says which chapter arrives, and how far it is`() = test {
        source.speed = 100_000
        take()
        val said = java.util.concurrent.CopyOnWriteArrayList<Notification>()
        graph.background.run { said += it }
        val titles = said.map { it.extras.getString(Notification.EXTRA_TITLE) }
        assertThat(titles).contains("Downloading chapter 1 of Salt Tower")
        assertThat(said.map { it.extras.getCharSequence(Notification.EXTRA_TEXT).toString() }.any { Regex("[1-6] of 6 pages, [1-4] chapters? after it").matches(it) }).isTrue()
        assertThat(said.first { "Salt Tower" in it.extras.getString(Notification.EXTRA_TITLE).orEmpty() }.actions.map { it.title.toString() }).containsExactly("Pause")
    }

    @Test
    fun `whoever has the app open isn't told what is on the screen anyway`() = test {
        take()
        graph.isSeen.value = true
        graph.background.run {}
        assertThat(shown()).isEmpty()
    }

    @Test
    fun `pause ends the job, and nothing starts it again`() = test {
        source.speed = 30_000
        take()
        val job = Robolectric.buildService(TransferJob::class.java).create().get()
        job.onStartJob(parameters())
        until { graph.downloads.status.value.values.any { it.active } }
        context.sendBroadcast(Intent(context, Press::class.java).setAction(Press.PAUSE))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        until { shadowOf(job).isJobFinished }
        assertThat(graph.downloads.engine.paused.value).isTrue()
        assertThat(WorkManager.getInstance(context).getWorkInfosForUniqueWork("later").get()).isEmpty()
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
        assertWithMessage("a proper end leaves nothing behind").that(context.getSharedPreferences("background", Context.MODE_PRIVATE).contains("beat")).isFalse()
    }

    @Test
    fun `without Wi-Fi it says what it waits for, and one press lets it use mobile data`() = test {
        phone.hardware.net.value = Net(online = true, metered = true, wifi = false)
        take()
        val working = launch { graph.downloads.work() }
        until { graph.downloads.status.value.values.run { isNotEmpty() && all { it.why == yomu.engine.Why.NEEDS_WIFI } } }
        working.cancel()
        graph.background.after(null)
        assertThat(shown()["Waiting for Wi-Fi"]).isEqualTo("5 chapters left. It carries on by itself.")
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
    fun `the older way downloads as well`() = test {
        val id = take()
        assertThat(TestListenableWorkerBuilder<TransferWorker>(context).build().doWork()).isEqualTo(ListenableWorker.Result.success())
        assertThat(graph.library.chapters(id).first().map { it.chapter.state }.distinct()).containsExactly(State.READY)
        assertThat(shown().keys).contains("Salt Tower is ready")
    }

    @Test
    fun `new chapters are found without anybody looking`() = test {
        val id = take()
        graph.background.run {}
        phone.graph.background.notes.clear()
        assertThat(shown().keys).doesNotContain("Salt Tower is ready")
        val more = samplePages("The bridge is out")
        source.series["Salt Tower"] = source.series.getValue("Salt Tower") + TestSource.Item("salt-tower-6", "6", "Day 6", more)
        // It was looked at a moment ago, and a source isn't asked again that soon.
        assertThat(graph.downloads.lookForNew()).isEqualTo(0)
        assertThat(graph.downloads.lookForNew(rightNow = true)).isEqualTo(1)
        assertThat(TestListenableWorkerBuilder<CatchUp>(context).build().doWork()).isEqualTo(ListenableWorker.Result.success())
        assertThat(graph.library.chapters(id).first()).hasSize(6)
        assertThat(shown()["Salt Tower is ready"]).isEqualTo("1 more chapter is on your phone")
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
    fun `a phone that stops a download is told on, once`() = test {
        source.speed = 20_000
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofHours(3))
        val store = context.getSharedPreferences("background", Context.MODE_PRIVATE)
        fun cutOff(minutesAgo: Long) = store.edit().putLong("beat", System.currentTimeMillis() - minutesAgo * 60_000).commit()
        val beat = graph.background.beat
        cutOff(2)
        beat.lookBack()
        assertWithMessage("a short gap is nothing").that(beat.stoppedAt.value).isNull()
        cutOff(4 * 60)
        beat.lookBack()
        assertWithMessage("the phone was off since").that(beat.stoppedAt.value).isNull()
        assertThat(store.contains("beat")).isFalse()

        take()
        cutOff(70)
        phone.size(360, 800)
        phone.start()
        phone.tap("Downloads")
        phone.waitFor("Nothing was lost. It’s downloading again now.")
        phone.shoot("stopped")
        phone.tap("Stop this happening")
        phone.waitFor("Let it use the battery")
        phone.shoot("keep-going")
        phone.back()
        phone.tap("Finish with the screen on")
        phone.waitFor("Tap to go back")
        phone.shoot("night")
        phone.back()
        phone.press("Close")
        compose.waitForIdle()
        assertThat(phone.sees("Nothing was lost. It’s downloading again now.")).isFalse()
        assertWithMessage("a proper end leaves nothing behind").that(store.contains("beat")).isFalse()
    }

    @Test
    fun `a note leads to what it speaks of`() = test {
        val id = take()
        graph.background.run {}
        val note = note("Salt Tower is ready")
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
}
