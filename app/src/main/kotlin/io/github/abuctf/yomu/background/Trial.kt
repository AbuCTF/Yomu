package io.github.abuctf.yomu.background

import android.app.Notification
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.abuctf.yomu.R
import io.github.abuctf.yomu.YomuApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Finds out whether this phone lets Yomu work after somebody has left it.
 *
 * It runs in the same kind of job as a download, and writes down every moment that it got. Some phones end the app, and others only
 * let it stand still. Both leave a gap.
 */
class Trial(private val context: Context, private val clock: () -> Long = System::currentTimeMillis) {
    enum class End { KEPT, STOPPED, TOO_SOON, NEVER_BEGAN }

    /** What came of it, and how many [seconds] Yomu got. */
    data class Outcome(val end: End, val seconds: Int = 0)

    private val store = context.getSharedPreferences("trial", Context.MODE_PRIVATE)
    private val on = MutableStateFlow(store.getBoolean(ON, false))
    private val last = MutableStateFlow(if (store.contains(STOPPED)) store.getLong(STOPPED, 0) else null)
    private val wanted = MutableStateFlow(false)

    /** Somebody is to leave Yomu now, or has done that. */
    val isOn: StateFlow<Boolean> = on
    val outcome = MutableStateFlow<Outcome?>(null)

    /** When this phone stopped Yomu, in a trial or in a real download. 0 if it doesn't do that, and null as long as nobody knows. */
    val stoppedAt: StateFlow<Long?> = last

    /** The page with the steps is to open by itself. */
    val isWanted: StateFlow<Boolean> = wanted

    /** Several chapters were asked for. On a phone that is known to stop them, the first time is when somebody should hear of it. */
    fun offer() {
        if (stepMaker != null && !store.getBoolean(SHOWN, false)) wanted.value = true
    }

    /** Once is enough. After that it stands in the settings. */
    fun shown() {
        wanted.value = false
        store.edit { putBoolean(SHOWN, true) }
    }

    /** False without internet, because Android starts a job for downloads only with it. */
    fun begin(): Boolean {
        outcome.value = null
        if (Build.VERSION.SDK_INT >= 34 && context.getSystemService(ConnectivityManager::class.java).activeNetwork == null) return false
        store.edit(commit = true) { putBoolean(ON, true).remove(RUNS).remove(LEFT).remove(GOT) }
        on.value = true
        if (Build.VERSION.SDK_INT >= 34) {
            val unknown = JobInfo.NETWORK_BYTES_UNKNOWN.toLong()
            context.getSystemService(JobScheduler::class.java).schedule(
                JobInfo.Builder(JOB, ComponentName(context, TrialJob::class.java)).setUserInitiated(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setEstimatedNetworkBytes(unknown, unknown).build(),
            )
        } else WorkManager.getInstance(context).enqueueUniqueWork("trial", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<TrialWorker>().build())
        return true
    }

    /** The app has left the screen. From now on every moment counts. */
    fun leave() {
        if (on.value) clock().let { now -> store.edit(commit = true) { putLong(LEFT, now).putLong(GOT, now) } }
    }

    fun comeBack() {
        val left = store.getLong(LEFT, 0)
        if (!on.value || left == 0L) return
        val got = store.getLong(GOT, left)
        val found = if (store.getBoolean(RUNS, false)) judge(left, got, clock()) else Outcome(End.NEVER_BEGAN)
        if (found.end == End.KEPT) keep(0) else if (found.end == End.STOPPED) keep(got)
        end()
        outcome.value = found
    }

    /** Nobody wants to know any more. */
    fun end() {
        on.value = false
        outcome.value = null
        store.edit { remove(ON).remove(RUNS).remove(LEFT).remove(GOT) }
    }

    /** A download was cut off at this time. */
    fun wasStopped(at: Long) = keep(at)

    private fun keep(at: Long) {
        last.value = at
        store.edit { putLong(STOPPED, at) }
    }

    /** What the job does. It ends when it has enough, or when nobody leaves. */
    suspend fun run() {
        val begun = clock()
        if (on.value) store.edit(commit = true) { putBoolean(RUNS, true) }
        while (on.value) {
            delay(500)
            val left = store.getLong(LEFT, 0)
            val now = clock()
            if (left == 0L) {
                if (now - begun > PATIENCE) return end()
                continue
            }
            // It stood still, and goes on only because somebody came back. What it had until then has to stay.
            if (now - store.getLong(GOT, left) > GAP || !on.value) return
            store.edit(commit = true) { putLong(GOT, now) }
            if (now - left >= ENOUGH) return
        }
    }

    companion object {
        const val ENOUGH = 30_000L

        /** A slow phone can be this late without having stopped anything. */
        private const val GAP = 4000L
        private const val PATIENCE = 120_000L
        private const val JOB = 2
        private const val ON = "on"
        private const val RUNS = "runs"
        private const val LEFT = "left"
        private const val GOT = "got"
        private const val STOPPED = "stopped"
        private const val SHOWN = "shown"

        /** From when somebody [left], the last moment that Yomu [got], and [now]. */
        fun judge(left: Long, got: Long, now: Long): Outcome {
            fun seconds(ms: Long) = (ms / 1000).toInt().coerceAtLeast(1)
            return when {
                got - left >= ENOUGH - 1000 -> Outcome(End.KEPT, seconds(ENOUGH))
                now - got > GAP -> Outcome(End.STOPPED, seconds(got - left))
                else -> Outcome(End.TOO_SOON, seconds(now - left))
            }
        }
    }
}

private val Context.background get() = (applicationContext as YomuApp).graph.background

/** Android wants to see one while it runs, as with a download. */
private fun Context.trialNote(): Notification {
    // They make the channel that it is said in.
    background.notes
    return Notification.Builder(this, "downloads").setSmallIcon(R.drawable.ic_note).setContentTitle("Testing if downloads keep going").setContentText("Come back after 30 seconds").setOngoing(true).build()
}

private const val NOTE = 9

/** From Android 14 on. */
@RequiresApi(34)
class TrialJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        setNotification(params, NOTE, trialNote(), JOB_END_NOTIFICATION_POLICY_REMOVE)
        running = scope.launch {
            background.beat.trial.run()
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return false
    }

    override fun onDestroy() {
        running?.cancel()
        super.onDestroy()
    }
}

/** Up to Android 13. */
class TrialWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo =
        if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTE, applicationContext.trialNote(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(NOTE, applicationContext.trialNote())

    override suspend fun doWork(): Result {
        try {
            setForeground(getForegroundInfo())
        } catch (_: IllegalStateException) {
            // Somebody was faster than Android. Then it goes on without it, and gets what a download would get.
        }
        applicationContext.background.beat.trial.run()
        return Result.success()
    }
}
