package io.github.abuctf.yomu.background

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.content.edit
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Notices when a phone stopped a download that Android had allowed.
 *
 * While one runs in the background, the time is written down every half minute, and taken away at a proper end. If an
 * old time is still there later, nobody ended it properly.
 */
class Beat(private val context: Context) {
    private val store = context.getSharedPreferences("background", Context.MODE_PRIVATE)

    /** [byUser] if Android says so. It says the same when an app is wiped away in the list of recent ones, so help is still welcome. */
    data class Stop(val at: Long, val byUser: Boolean)

    /** How the last download was cut off, until somebody has seen it. */
    val stopped = MutableStateFlow<Stop?>(null)

    /** The same question, for somebody who doesn't want to wait for the next download. */
    val trial by lazy { Trial(context) }

    suspend fun during(block: suspend () -> Unit) {
        lookBack()
        try {
            block()
        } finally {
            store.edit { remove(LAST) }
        }
    }

    /** Runs next to the download. Some phones don't end an app, they only let it stand still, and that shows here. */
    suspend fun go() {
        while (true) {
            lookBack()
            store.edit { putLong(LAST, System.currentTimeMillis()) }
            delay(TimeUnit.SECONDS.toMillis(30))
        }
    }

    fun lookBack() {
        val last = store.getLong(LAST, 0)
        val now = System.currentTimeMillis()
        if (last == 0L || now - last < LONG) return
        store.edit { remove(LAST) }
        if (hasReason(last)) return
        trial.wasStopped(last)
        stopped.value = Stop(last, Build.VERSION.SDK_INT >= 30 && endedBy(last, setOf(ApplicationExitInfo.REASON_USER_REQUESTED)))
    }

    /** The phone was switched off, Yomu was updated, or it crashed. No setting of the phone would help. */
    private fun hasReason(last: Long): Boolean {
        val started = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        if (last < started) return true
        if (last < context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime) return true
        return Build.VERSION.SDK_INT >= 30 && endedBy(last, OWN_FAULT)
    }

    @RequiresApi(30)
    private fun endedBy(last: Long, reasons: Set<Int>): Boolean =
        context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 1).any { it.timestamp >= last && it.reason in reasons }

    private companion object {
        const val LAST = "beat"

        /** Shorter gaps happen on every phone. */
        val LONG = TimeUnit.MINUTES.toMillis(5)
        val OWN_FAULT = if (Build.VERSION.SDK_INT >= 30) setOf(ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR) else emptySet()
    }
}
