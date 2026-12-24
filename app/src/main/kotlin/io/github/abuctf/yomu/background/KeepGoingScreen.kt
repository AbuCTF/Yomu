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
import androidx.compose.foundation.border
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.ReadyMark
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.titleHeight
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
    // The way that works on every phone. It stays in sight, unless the phone lies on its side and has no height for it.
    val without = @Composable {
        Column(Modifier.widthIn(max = 600.dp).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp), Arrangement.spacedBy(12.dp)) {
            Text("With the app open, the screen goes dark and stays on until everything is here.", Type.small, ink.second)
            Button("Skip, and keep the app open instead", Modifier.fillMaxWidth(), kind = ButtonKind.QUIET, height = 56.dp, onClick = onNight)
        }
    }
    val low = LocalWindowInfo.current.containerDpSize.height < 480.dp
    Column(Modifier.fillMaxSize().background(ink.ground).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth().heightIn(min = titleHeight()).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) { IconButton(Icons.close, "Close", onClick = onBack) }
            Column(Modifier.widthIn(max = 600.dp).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp)) {
                Heading("Let downloads finish", Type.screen, lines = 3)
                Text("Some phones stop an app a few seconds after you leave it. These settings help. What has arrived is never lost.", color = ink.second, modifier = Modifier.padding(top = 8.dp, bottom = 16.dp))
                Step(1, "Battery: No restrictions", if (free) "Done. Android doesn’t hold it back" else "On the page that opens: Battery, then Unrestricted", free) {
                    Button("Open", kind = ButtonKind.QUIET, side = 16.dp) { context.openSettings() }
                }
                Step(2, "Allow auto-start", "Some phones call it App launch") {
                    Button("Look up", kind = ButtonKind.QUIET, side = 16.dp) { runCatching { browser.openUri("https://dontkillmyapp.com") } }
                }
                Text("Don’t swipe Yomu away in the list of recent apps. On some phones that ends the download as well.", Type.small, ink.second, Modifier.padding(top = 12.dp))
            }
            if (low) without()
        }
        if (!low) without()
    }
}

/** A ring with a number, or with a tick once it is done. Not in jade: that color only says that something is on this phone. */
@Composable
private fun Step(number: Int, title: String, more: String, done: Boolean = false, button: @Composable () -> Unit) {
    val large = LocalDensity.current.fontScale > 1.3f
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(vertical = 12.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        val ring = with(LocalDensity.current) { 24.sp.toDp() }
        Box(Modifier.size(ring).border(2.dp, ink.third, CircleShape), Alignment.Center) { if (done) Icon(Icons.check, "Done", size = 14.dp) else Text("$number", Type.tiny) }
        Column(Modifier.weight(1f)) {
            Text(title, Type.strong)
            Text(more, Type.small, ink.second)
            if (large) Box(Modifier.padding(top = 8.dp)) { button() }
        }
        if (!large) button()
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
