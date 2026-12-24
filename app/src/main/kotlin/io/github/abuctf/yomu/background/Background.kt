package io.github.abuctf.yomu.background

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.YomuApp
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.downloads.needsYou
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import yomu.engine.Rest
import yomu.engine.Status
import yomu.engine.Why

/**
 * Keeps the downloads going while Yomu isn't on the screen, as far as Android allows it.
 *
 * Android has three ways, and which one is right depends on its version and on whether someone is looking. From 14 on, a
 * transfer that the user asked for may run for as long as it takes. Before that, a worker with a notification may. Both
 * can only be started while the app is on the screen. When they have ended, a plain worker comes back at the right time
 * and goes on for a few minutes.
 */
class Background(private val context: Context, private val graph: Graph) {
    val notes by lazy { Notes(context) }
    val beat = Beat(context)

    /** Chapters that somebody wants to hear of, each on its own. */
    val waitedFor = MutableStateFlow<Set<Long>>(emptySet())

    private val isSeen get() = graph.isSeen
    private val work get() = WorkManager.getInstance(context)
    private val downloads get() = graph.downloads

    /** Call it while the app is on the screen, and it runs until then. Starts the long way as soon as there is something to do. */
    suspend fun watch() {
        beat.lookBack()
        downloads.start()
        coroutineScope {
            launch { combine(downloads.origins, wifiOnly) { origins, wifi -> origins.any { it.newToo } to wifi }.distinctUntilChanged().collect { (some, wifi) -> lookDaily(some, wifi) } }
            combine(downloads.status, downloads.engine.paused, wifiOnly) { all, paused, wifi -> Triple(!paused && all.values.any { it.canGoOn }, all.values.any { it.active }, wifi) }
                .distinctUntilChanged().collect { (some, _, wifi) -> if (some) startLong(wifi) }
        }
    }

    private val wifiOnly: Flow<Boolean> get() = combine(graph.settings.prefs, downloads.mobileOnce) { prefs, once -> prefs.onlyWifi && !once }.distinctUntilChanged()

    private fun startLong(wifi: Boolean) {
        if (Build.VERSION.SDK_INT >= 34) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            val network = if (wifi) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
            // The same one again would stop it first.
            @Suppress("DEPRECATION")
            if (jobs.getPendingJob(TRANSFER)?.networkType == network) return
            val left = downloads.engine.pace.value.bytesLeft
            val job = JobInfo.Builder(TRANSFER, ComponentName(context, TransferJob::class.java)).setUserInitiated(true).setRequiredNetworkType(network)
                .setEstimatedNetworkBytes(if (left > 0) left else JobInfo.NETWORK_BYTES_UNKNOWN.toLong(), JobInfo.NETWORK_BYTES_UNKNOWN.toLong()).build()
            // It says no if the app has just left the screen. Then the plain way has to do.
            if (jobs.schedule(job) != JobScheduler.RESULT_SUCCESS) later(Rest(null))
        } else {
            val request = OneTimeWorkRequestBuilder<TransferWorker>().setConstraints(Constraints(if (wifi) NetworkType.UNMETERED else NetworkType.CONNECTED)).build()
            // Two names, because one that waits for Wi-Fi would keep the other one out.
            work.cancelUniqueWork(if (wifi) "transfer" else "transfer on Wi-Fi")
            work.enqueueUniqueWork(if (wifi) "transfer on Wi-Fi" else "transfer", ExistingWorkPolicy.KEEP, request)
        }
    }

    /** Downloads until there is nothing to do for now, and tells whoever isn't looking what came of it. */
    suspend fun run(say: (android.app.Notification) -> Unit): Rest? {
        var rest: Rest? = null
        beat.during { rest = runNow(say) }
        return rest
    }

    private suspend fun runNow(say: (android.app.Notification) -> Unit): Rest? = coroutineScope {
        downloads.start()
        notes.stopWaiting()
        val before = graph.library.shelf.first().associate { it.series.id to it.ready }
        var rest: Rest? = null
        val telling = launch {
            downloads.status.collect {
                say(notes.arriving(it.values))
                delay(1000)
            }
        }
        val news = launch { tellReady(before) }
        val beating = launch { beat.go() }
        val working = launch { rest = downloads.work(PATIENCE) }
        // Nobody has to wait for a minute of nothing after the last page.
        val end = launch {
            while (true) {
                combine(downloads.status, downloads.engine.paused, graph.library.unchecked) { all, paused, unchecked -> (paused || all.values.none { it.canGoOn }) && unchecked == 0 }.first { it }
                delay(1500)
                if ((downloads.engine.paused.value || downloads.status.value.values.none { it.canGoOn }) && graph.library.unchecked.first() == 0) break
            }
            working.cancel()
        }
        working.join()
        end.cancel()
        beating.cancel()
        telling.cancel()
        // The last chapter is looked at once more after it arrived, and the note about its series waits for that.
        withTimeoutOrNull(20_000) { graph.library.unchecked.first { it == 0 } }
        delay(500)
        news.cancel()
        rest
    }

    private suspend fun tellReady(before: Map<Long, Int>) {
        val told = HashMap(before)
        combine(downloads.status, graph.library.shelf, downloads.origins, ::Triple).conflate().collect { (all, shelf, origins) ->
            for (id in waitedFor.value) {
                val chapter = graph.library.chapterNow(id)
                if (chapter != null && (chapter.state == State.AWAY || chapter.state == State.NEW)) continue
                waitedFor.update { it - id }
                if (chapter != null && !isSeen.value) notes.ready(chapter, graph.library.seriesNow(chapter.seriesId)?.title ?: continue)
            }
            for (origin in origins) {
                val row = shelf.firstOrNull { it.series.id == origin.seriesId } ?: continue
                if (row.unchecked > 0 || all.values.any { it.canGoOn && it.label.source == origin.source && it.label.series == origin.series }) continue
                val arrived = row.ready - (told[origin.seriesId] ?: 0)
                if (arrived <= 0) continue
                told[origin.seriesId] = row.ready
                if (!isSeen.value) notes.ready(origin.seriesId, row.series.title, graph.library.chapters(origin.seriesId).first(), arrived)
            }
            delay(300)
        }
    }

    /** What is left is tried again when it makes sense, for a few minutes each time. */
    fun after(rest: Rest?, fromWorker: Boolean = false) {
        val left = downloads.status.value.values.filter { it.canGoOn }
        if (left.isEmpty() || downloads.engine.paused.value) return
        tellWaiting()
        // Without a time, only something outside can change it. The network that is asked for below is that, but it may not be all of it.
        val soon = if (rest == null) 1L else 15L
        later(rest?.takeIf { it.until != null } ?: Rest(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(soon), rest?.whys.orEmpty()), fromWorker)
    }

    /** [lostNetwork] is what Android has seen a moment before the downloader does. */
    fun tellWaiting(lostNetwork: Boolean = false) {
        val left = downloads.status.value.values.filter { it.canGoOn }
        val needsWifi = lostNetwork && graph.settings.prefs.value.onlyWifi && !downloads.mobileOnce.value || left.all { it.why == Why.NEEDS_WIFI }
        if (left.isNotEmpty() && !isSeen.value && needsWifi) notes.waitsForWifi(left.size)
    }

    private fun later(rest: Rest, fromWorker: Boolean = false) {
        val wifi = Why.NEEDS_WIFI in rest.whys || graph.settings.prefs.value.onlyWifi && !downloads.mobileOnce.value
        val delay = ((rest.until ?: 0) - System.currentTimeMillis()).coerceIn(0, TimeUnit.HOURS.toMillis(24))
        val request = OneTimeWorkRequestBuilder<CatchUp>().setConstraints(Constraints(if (wifi) NetworkType.UNMETERED else NetworkType.CONNECTED)).setInitialDelay(delay, TimeUnit.MILLISECONDS).build()
        // A worker that replaced its own name would stop itself.
        work.enqueueUniqueWork("later", if (fromWorker) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE, request)
    }

    /** Twice a day, so that a new chapter is here before somebody looks for it. */
    private fun lookDaily(some: Boolean, wifi: Boolean) {
        if (!some) {
            work.cancelUniqueWork("daily")
            return
        }
        val network = if (wifi) NetworkType.UNMETERED else NetworkType.CONNECTED
        val request = PeriodicWorkRequestBuilder<CatchUp>(12, TimeUnit.HOURS).setConstraints(Constraints(network, requiresBatteryNotLow = true)).setInitialDelay(6, TimeUnit.HOURS).build()
        work.enqueueUniquePeriodicWork("daily", ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** From the button on the note that waits for Wi-Fi. */
    fun useMobileOnce() {
        downloads.mobileOnce.value = true
        notes.stopWaiting()
        later(Rest(null))
    }

    companion object {
        const val PATIENCE = 60_000L
        private const val TRANSFER = 1

        /** Android ends a plain worker after ten minutes. */
        val SHORT = TimeUnit.MINUTES.toMillis(9)
    }
}

/** It isn't here yet, and it can come without anybody's help. */
val Status.canGoOn: Boolean get() = (state == yomu.engine.State.WANTED || toFix > 0) && why != Why.PAUSED && why?.needsYou != true

private val Context.graph get() = (applicationContext as YomuApp).graph

/** From Android 14 on. */
@RequiresApi(34)
class TransferJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val background = graph.background
        fun say(note: android.app.Notification) = setNotification(params, Notes.ARRIVING, note, JOB_END_NOTIFICATION_POLICY_REMOVE)
        say(background.notes.arriving())
        running = scope.launch {
            val rest = try {
                background.run(::say)
            } catch (_: java.io.IOException) {
                null
            }
            background.after(rest)
            jobFinished(params, false)
        }
        return true
    }

    /** The network is gone, or Android needs the phone for something else. It starts it again when that has passed. */
    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        if (params.stopReason == JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY) graph.background.tellWaiting(lostNetwork = true)
        return true
    }

    override fun onDestroy() {
        running?.cancel()
        super.onDestroy()
    }
}

/** Up to Android 13. */
class TransferWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo = info(applicationContext.graph.background.notes.arriving())

    private fun info(note: android.app.Notification) =
        if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(Notes.ARRIVING, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(Notes.ARRIVING, note)

    override suspend fun doWork(): Result {
        val background = applicationContext.graph.background
        val long = try {
            setForeground(getForegroundInfo())
            true
        } catch (_: IllegalStateException) {
            // Android 12 and 13 allow this only while the app is on the screen. It was, but the network took too long.
            false
        }
        var rest: Rest? = null
        withTimeoutOrNull(if (long) Long.MAX_VALUE else Background.SHORT) { rest = background.run { if (long) background.notes.show(it) } }
        background.after(rest)
        return Result.success()
    }
}

/** Goes on where the others stopped, and looks for new chapters. */
class CatchUp(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = applicationContext.graph
        if (!graph.hasDownloads.first()) return Result.success()
        val background = graph.background
        var rest: Rest? = null
        withTimeoutOrNull(Background.SHORT) {
            graph.downloads.lookForNew()
            rest = background.run {}
        }
        background.after(rest, fromWorker = true)
        return Result.success()
    }
}

/** The buttons on the notes. */
class Press : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val graph = context.graph
        when (intent.action) {
            PAUSE -> {
                val pending = goAsync()
                graph.scope.launch {
                    try {
                        graph.downloads.pause(true)
                    } finally {
                        pending.finish()
                    }
                }
            }
            MOBILE -> graph.background.useMobileOnce()
        }
    }

    companion object {
        const val PAUSE = "pause"
        const val MOBILE = "mobile"
    }
}
