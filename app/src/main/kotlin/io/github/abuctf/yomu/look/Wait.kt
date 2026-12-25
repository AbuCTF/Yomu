package io.github.abuctf.yomu.look

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

/**
 * How long somebody has been waiting for an answer. What is said changes with it, and that is the only sign of life: nothing spins,
 * and nothing shimmers.
 */
enum class Wait(internal val from: Long) {
    /** Says nothing. Most answers come before anybody could read it. */
    QUIET(0),

    /** Names who is asked: "Asking Pepper&Carrot". */
    ASKING(400),

    /** "Pepper&Carrot is slow to answer." */
    SLOW(8_000),

    /** There has to be a way out now. */
    LONG(20_000),
}

/** [since] is when the asking began, in [SystemClock.elapsedRealtime]. */
@Composable
fun waitWords(since: Long): Wait {
    var now by remember(since) { mutableStateOf(Wait.entries.last { it == Wait.QUIET || SystemClock.elapsedRealtime() - since >= it.from }) }
    LaunchedEffect(since) {
        for (next in Wait.entries.filter { it > now }) {
            delay(since + next.from - SystemClock.elapsedRealtime())
            now = next
        }
    }
    return now
}
