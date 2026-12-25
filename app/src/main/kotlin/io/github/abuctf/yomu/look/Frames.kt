package io.github.abuctf.yomu.look

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window
import androidx.core.content.edit
import io.github.abuctf.yomu.BuildConfig
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Whether this phone draws a page that grows in time. It looks at the first few after each update, and if they stumble there is the plain fade until the next one. */
class Frames(context: Context) {
    private val saved = context.getSharedPreferences("frames", Context.MODE_PRIVATE)

    // Older ones, and those with little memory, aren't even asked.
    private val isAble = Build.VERSION.SDK_INT >= 29 && context.getSystemService(ActivityManager::class.java)?.isLowRamDevice != true
    private val isNew = saved.getInt(VERSION, 0) != BuildConfig.VERSION_CODE
    private var seen = if (isNew) 0 else saved.getInt(SEEN, 0)
    private var late = if (isNew) 0 else saved.getInt(LATE, 0)

    val areInTime get() = isAble && late < MOST

    /** One large movement had so many frames, and so [many] of them were late. */
    fun add(many: Int, all: Int) {
        if (seen >= LOOKS || all == 0) return
        seen++
        if (many * 4 > all) late++
        saved.edit { putInt(VERSION, BuildConfig.VERSION_CODE).putInt(SEEN, seen).putInt(LATE, late) }
    }

    /** Counts until it is cancelled. */
    suspend fun watch(window: Window) {
        if (seen >= LOOKS) return
        val limit = 1.5 * 1_000_000_000 / window.decorView.display?.refreshRate.let { if (it == null || it <= 0f) 60f else it }
        var (many, all) = 0 to 0
        val listener = Window.OnFrameMetricsAvailableListener { _, frame, _ ->
            all++
            if (frame.getMetric(FrameMetrics.TOTAL_DURATION) > limit) many++
        }
        window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
        try {
            awaitCancellation()
        } finally {
            withContext(NonCancellable) {
                // The last ones are told a little later.
                delay(100)
                window.removeOnFrameMetricsAvailableListener(listener)
                add(many, all)
            }
        }
    }

    private companion object {
        const val VERSION = "version"
        const val SEEN = "seen"
        const val LATE = "late"
        const val LOOKS = 5
        const val MOST = 3
    }
}
