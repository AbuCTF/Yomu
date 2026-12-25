package io.github.abuctf.yomu.background

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.downloads.Queue
import io.github.abuctf.yomu.downloads.Reach
import io.github.abuctf.yomu.downloads.clockWords
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.trouble
import io.github.abuctf.yomu.look.BigText
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.Unlit
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import yomu.engine.Why

/** Black, and on until the last chapter is here. For phones that stop every app that isn't on the screen. */
@Composable
fun NightScreen(graph: Graph, onBack: () -> Unit) {
    val calm by graph.downloads.calmStatus.collectAsStateWithLifecycle()
    val queue = remember(calm) { Queue(calm?.all?.values.orEmpty()) }
    val left = queue.coming.size
    val stuck = queue.stuck.sumOf { it.chapters.size }
    var most by rememberSaveable { mutableIntStateOf(0) }
    if (left + stuck > most) most = left + stuck
    val isLow by isBatteryLow()
    val origins by graph.downloads.origins.collectAsStateWithLifecycle(emptyList())
    // This screen ends a pause, so that isn't one of the reasons.
    val reach by graph.downloads.reach.collectAsStateWithLifecycle()
    val why = calm?.arrives?.takeIf { it.why != Why.PAUSED }?.let { now ->
        val name = origins.firstOrNull { it.source == now.label.source && it.series == now.label.series }?.sourceName ?: "The source"
        graph.trouble(now, name, reach = reach)?.run { if (now.why == Why.NO_CONNECTION && reach == Reach.NONE) title else line }
    }
    val done = remember { Done() }.at(calm?.allLeft?.takeIf { why == null })

    val view = LocalView.current
    val window = (view.context as? Activity)?.window
    // Once all of it is here, the phone may sleep as it always does. A phone that is nearly empty is worth more than a chapter.
    DisposableEffect(left > 0 && !isLow) {
        view.keepScreenOn = left > 0 && !isLow
        onDispose { view.keepScreenOn = false }
    }
    val before = remember(window) { window?.attributes?.screenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
    fun brightness(value: Float) {
        window?.attributes = window.attributes.apply { screenBrightness = value }
    }
    DisposableEffect(window) {
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            bars?.show(WindowInsetsCompat.Type.systemBars())
            brightness(before)
        }
    }
    val dark = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var isLeaving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (graph.downloads.engine.paused.value) graph.downloads.pause(false)
        dark.animateTo(1f, tween(600))
        brightness(0.01f)
    }
    // Nothing stays in one place long enough to burn in.
    val place by produceState(0) {
        while (true) {
            delay(60_000)
            value = (value + 1) % PLACES.size
        }
    }
    Unlit {
        val soft = Color.White.copy(alpha = 0.6f)
        // The whole screen is the way back, so that nobody has to look for a button in the dark.
        Column(
            Modifier.fillMaxSize().semantics { paneTitle = "Downloads on a dark screen" }.drawBehind { drawRect(Color.Black, alpha = dark.value) }
                .clickable(interactionSource = null, indication = null, enabled = !isLeaving, role = Role.Button, onClickLabel = "Back") {
                    isLeaving = true
                    brightness(before)
                    scope.launch {
                        dark.animateTo(0f, tween(150))
                        onBack()
                    }
                }
                .windowInsetsPadding(WindowInsets.safeDrawing).padding(32.dp)
                .graphicsLayer {
                    alpha = dark.value
                    val (x, y) = PLACES[place]
                    translationX = x.dp.toPx()
                    translationY = y.dp.toPx()
                },
            Arrangement.Center, Alignment.CenterHorizontally,
        ) {
            fun here(count: Int) = "${countWords(count, "chapter")} ${if (count == 1) "is" else "are"} here"
            val words = when {
                left > 0 && isLow -> "Stopped at $LOW% battery. ${countWords(left, "chapter")} ${if (left == 1) "is" else "are"} left."
                left > 0 && why != null -> why
                left > 0 -> "${countWords(left, "chapter")}${if (done == null) " left" else ", done at about ${clockWords(done)}"}"
                stuck > 0 -> (if (most > stuck) "${here(most - stuck)}, $stuck" else countWords(stuck, "chapter")) + if (stuck == 1) " needs you" else " need you"
                most > 1 -> "All ${here(most)}"
                else -> "Everything is here"
            }
            // Until the downloads are known there is nothing true to say about them.
            if (calm != null) {
                BigText(words, Modifier.widthIn(max = 296.dp), listOf(46, 40, 34), line = 42 / 46f, color = soft, lines = 4)
                if (left > 0 && !isLow) Text(if (why == null) "Plug your phone in. The screen stays on." else "${countWords(left, "chapter")} left", color = soft, modifier = Modifier.widthIn(max = 296.dp).padding(top = 12.dp), align = TextAlign.Center)
            }
            Text("Tap to go back", Type.small, soft, Modifier.padding(top = 24.dp), align = TextAlign.Center)
        }
    }
}

/** Right, down, left and up again, in dp. */
private val PLACES = listOf(0 to 0, 8 to 0, 8 to 8, 0 to 8)

/** In percent. */
private const val LOW = 20
private const val STEP = 5 * 60_000L

/** The time of day at which all of it will be here, in steps of five minutes. The pace changes with every page, so a new one has to be more than a step away. */
internal class Done(private val now: () -> Long = System::currentTimeMillis) {
    private var shown = 0L

    fun at(msLeft: Long?): Long? {
        val exact = now() + (msLeft ?: return null)
        if (shown == 0L || abs(exact - shown) > STEP) shown = (exact + STEP - 1) / STEP * STEP
        return shown
    }
}

/** Nearly empty, and nothing charges it. */
@Composable
private fun isBatteryLow() = LocalContext.current.let { context ->
    produceState(false) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 100) * 100 / intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                value = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) == 0 && level <= LOW
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        awaitDispose { context.unregisterReceiver(receiver) }
    }
}
