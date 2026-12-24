package io.github.abuctf.yomu.background

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.downloads.PageGrid
import io.github.abuctf.yomu.downloads.Queue
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.pageWords
import io.github.abuctf.yomu.downloads.words
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.ReadyMark
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.reader.ReaderTheme

/** Android lets a transfer go on for as long as it takes. Some makers stop it anyway, and only their own settings help. */
@Composable
fun KeepGoingScreen(graph: Graph, onNight: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val browser = LocalUriHandler.current
    var free by remember { mutableStateOf(context.isFree()) }
    LifecycleResumeEffect(Unit) {
        free = context.isFree()
        onPauseOrDispose {}
    }
    Column(Modifier.fillMaxSize().background(ink.ground).windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())) {
        TopBar("Background downloads", onBack)
        Column(Modifier.widthIn(max = 600.dp).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp), Arrangement.spacedBy(24.dp)) {
            Text("Yomu downloads on while you do other things, and says so at the top of the screen. Some phones stop it to save their battery. What has arrived is never lost, but the rest waits until you open Yomu again.", color = ink.second)
            Step(1, "Let it use the battery", if (free) "Done. Android doesn’t hold it back" else "On the page that opens: Battery, then Unrestricted", free) {
                Button("Open the settings for Yomu", kind = ButtonKind.QUIET) { context.openSettings() }
            }
            Step(2, "Let it start by itself", "Some phones have a list called Auto-start, App launch or Startup manager, in the settings or in the maker’s own phone manager. Switch Yomu on there.") {
                Button("Look up your phone", kind = ButtonKind.QUIET) { runCatching { browser.openUri("https://dontkillmyapp.com") } }
            }
            Step(3, "Don’t swipe it away", "On some phones that ends the download as well. In the list of recent apps, a long press or a lock keeps it there.") {}
            Column(Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).background(ink.raised).padding(16.dp), Arrangement.spacedBy(8.dp)) {
                Heading("Or finish with the screen on")
                Text("The screen goes as dark as it can and stays on until everything is here. This works on every phone. Plug it in for a long one.", Type.small, ink.second)
                Button("Finish with the screen on", Modifier.fillMaxWidth().padding(top = 8.dp), kind = ButtonKind.QUIET, onClick = onNight)
            }
        }
    }
}

@Composable
private fun Step(number: Int, title: String, more: String, done: Boolean = false, button: @Composable () -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
    if (done) ReadyMark(Modifier.size(32.dp)) else Box(Modifier.size(32.dp).clip(CircleShape).background(ink.pressed), Alignment.Center) { Text("$number", Type.chip) }
    Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
        Heading(title, modifier = Modifier.heightIn(min = 32.dp), lines = 3)
        Text(more, color = ink.second)
        Box(Modifier.padding(top = 4.dp)) { button() }
    }
}

private fun Context.isFree(): Boolean = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

private fun Context.openSettings() {
    try {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    } catch (_: ActivityNotFoundException) {
        // Every phone should have it. Without it there is nothing else to open.
    }
}

/** Nearly black, and on until the last page is here. */
@Composable
fun NightScreen(graph: Graph, onBack: () -> Unit) {
    val status by graph.downloads.status.collectAsStateWithLifecycle()
    val queue = remember(status) { Queue(status.values) }
    val now = queue.now
    val view = LocalView.current
    val window = (view.context as? Activity)?.window
    DisposableEffect(now == null) {
        // Once all of it is here, the phone may sleep as it always does.
        view.keepScreenOn = now != null
        onDispose { view.keepScreenOn = false }
    }
    DisposableEffect(window) {
        val before = window?.attributes?.screenBrightness ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window?.attributes = window.attributes.apply { screenBrightness = 0.01f }
        onDispose { window?.attributes = window.attributes.apply { screenBrightness = before } }
    }
    LaunchedEffect(Unit) { if (graph.downloads.engine.paused.value) graph.downloads.pause(false) }
    ReaderTheme {
        // The whole screen is the way back, so that nobody has to look for a button in the dark.
        Column(
            Modifier.fillMaxSize().background(Color.Black).clickable(role = Role.Button, onClickLabel = "Back", onClick = onBack).windowInsetsPadding(WindowInsets.safeDrawing).padding(32.dp),
            Arrangement.Center, Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 320.dp).fillMaxWidth(), Arrangement.spacedBy(16.dp)) {
                if (now == null) Text("Everything is here", color = ink.second) else {
                    Text("${now.words()} of ${now.label.seriesTitle}", color = ink.second)
                    if (now.total > 0) PageGrid(now.done, 0, now.total)
                    val after = queue.next.sumOf { it.chapters.size }
                    Text(listOfNotNull(now.pageWords(), if (after > 0) "${countWords(after, "chapter")} after it" else null).joinToString(", "), Type.small, ink.third)
                }
                Text("Tap to go back", Type.small, ink.third, Modifier.padding(top = 32.dp))
            }
        }
    }
}
