package io.github.abuctf.yomu.background

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.words
import io.github.abuctf.yomu.library.EDGE
import io.github.abuctf.yomu.library.wide
import io.github.abuctf.yomu.look.BigText
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.isLow
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.rememberTouch
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.look.textRoom
import io.github.abuctf.yomu.look.upTo
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The maker of this phone, if it is one that stops apps soon after somebody has left them, and calls its settings by the names on this page. */
internal val stepMaker: String? get() = listOf("Infinix", "Tecno", "itel").firstOrNull { it.equals(Build.MANUFACTURER.orEmpty().substringBefore(' '), ignoreCase = true) }

/** Android lets a transfer go on for as long as it takes. Some makers stop it anyway, and only their own settings help. */
@Composable
fun KeepGoingScreen(graph: Graph, onNight: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current as? LifecycleOwner
    val trial = graph.background.beat.trial
    val isOn by trial.isOn.collectAsStateWithLifecycle()
    val outcome by trial.outcome.collectAsStateWithLifecycle()
    var free by remember { mutableStateOf(context.isFree()) }
    var isOffline by remember { mutableStateOf(false) }
    var showsHow by remember { mutableStateOf(false) }
    val isBusy by remember(graph) { graph.downloads.calmStatus.map { calm -> calm?.all?.values?.any { it.canGoOn } == true }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    val touch = rememberTouch()
    // Whoever came here by themselves has heard of it, and it doesn't have to open by itself any more.
    LaunchedEffect(trial) { trial.shown() }
    LaunchedEffect(outcome) { if (outcome?.end == Trial.End.KEPT) touch.done() else if (outcome?.end == Trial.End.STOPPED) touch.failed() }
    LifecycleResumeEffect(Unit) {
        free = context.isFree()
        onPauseOrDispose {}
    }
    // Of the whole app, and at once: what comes later may not come at all.
    DisposableEffect(activity, trial) {
        val follow = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_START) trial.comeBack() else if (event == Lifecycle.Event.ON_STOP) trial.leave() }
        activity?.lifecycle?.addObserver(follow)
        onDispose {
            activity?.lifecycle?.removeObserver(follow)
            if (activity?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true) trial.end()
        }
    }
    fun test() {
        isOffline = !trial.begin()
    }

    val steps = @Composable { all: Boolean ->
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (all || !free) Step(1, "Battery", "Set it to No restrictions", free, "Open") { context.openSettings() }
            if (stepMaker != null) {
                Step(2, "Auto-start", "Turn it on", false, "Open") { context.openAutoStart() }
                Step(3, "Lock it in recent apps", "Pull its card down", false, "Show me") { showsHow = true }
            }
        }
    }
    when (val end = outcome?.end) {
        Trial.End.KEPT -> Page(onBack, isMiddle = true, buttons = { Button("Done", Modifier.wide(), onClick = onBack) }) {
            Seconds(outcome?.seconds ?: 0, 136, 112, "and it kept going")
            Says("Yomu worked while you were away. You can leave it while it downloads.", Modifier.padding(start = 40.dp, end = 40.dp, top = 12.dp))
        }
        Trial.End.STOPPED -> Page(onBack, buttons = {
            Button("Test it again", Modifier.wide(), onClick = ::test)
            if (graph.widgets.canAdd) Button("Add the widget", Modifier.wide(), kind = ButtonKind.QUIET) { graph.widgets.askToAdd() }
            Button("Carry on while I watch", Modifier.wide(), kind = ButtonKind.QUIET, onClick = onNight)
        }) {
            val some = if (stepMaker == null) (if (free) 0 else 1) else if (free) 2 else 3
            // As large as when it went well, unless all the steps have to fit below it.
            if (some < 3) Seconds(outcome?.seconds ?: 0, 136, 112, "then your phone stopped it") else Seconds(outcome?.seconds ?: 0, 96, 80, "then your phone stopped it")
            val hasWidget = graph.widgets.canAdd
            val words = if (some == 0) "The widget helps.".takeIf { hasWidget } else "Look at ${if (some == 1) "this" else if (some == 2) "these two" else "these"} once more${if (hasWidget) ", or try the widget" else ""}."
            if (words != null) Says(words, Modifier.padding(top = 12.dp))
            Box(Modifier.padding(top = 20.dp)) { steps(false) }
        }
        else -> Page(onBack, buttons = {
            val words = when {
                isOn -> "Leave Yomu now, and come back after 30 seconds."
                isOffline -> "The test needs internet."
                end == Trial.End.TOO_SOON -> "That was ${countWords(outcome?.seconds ?: 0, "second")}. It takes 30."
                end == Trial.End.NEVER_BEGAN -> "The test couldn’t begin. Try it once more."
                else -> "Then leave for 30 seconds and come back."
            }
            Text(words, Type.small, light.soft, Modifier.padding(bottom = 4.dp).semantics { liveRegion = LiveRegionMode.Polite }, align = TextAlign.Center)
            if (isOn) Button("Stop the test", Modifier.wide(), kind = ButtonKind.QUIET) { trial.end() } else {
                Button("Test it", Modifier.wide(), onClick = ::test)
                if (isBusy) Button("Carry on while I watch", Modifier.wide(), kind = ButtonKind.QUIET, onClick = onNight)
            }
        }) {
            val maker = stepMaker
            BigText("Keep your downloads going", sizes = listOf(46, 40), line = 42 / 46f)
            Says(if (maker != null) "Your phone stops apps soon after you leave them. Three steps prevent that. These are the names on $maker." else "Your phone may stop apps soon after you leave them. This step helps.", Modifier.padding(top = 8.dp))
            Box(Modifier.padding(top = 20.dp, bottom = 16.dp)) { steps(true) }
            if (maker == null) {
                val browser = LocalUriHandler.current
                Button("What helps on other phones", kind = ButtonKind.QUIET, height = 48.dp) { runCatching { browser.openUri("https://dontkillmyapp.com") } }
            }
        }
    }
    Sheet(Unit.takeIf { showsHow }, onGone = { showsHow = false }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = EDGE, end = EDGE, bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Heading("Lock it in recent apps", align = TextAlign.Center)
            LockPicture(Modifier.padding(vertical = 20.dp))
            Text("Open recent apps, then pull Yomu’s card down until a lock appears.", color = light.soft, modifier = Modifier.widthIn(max = 296.dp), align = TextAlign.Center)
            Button("Got it", Modifier.padding(top = 20.dp).wide(), kind = ButtonKind.QUIET) { showsHow = false }
        }
    }
}

/** A cross at the top, the [buttons] at the lower edge, and all of it scrolls where there is no room for that. */
@Composable
private fun Page(onClose: () -> Unit, isMiddle: Boolean = false, buttons: @Composable () -> Unit, content: @Composable () -> Unit) {
    val safe = safeArea()
    val side = LocalLayoutDirection.current
    BoxWithConstraints(Modifier.fillMaxSize().page().semantics { paneTitle = "Keep your downloads going" }.padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side))) {
        val high = maxHeight
        val scroll = rememberScrollState()
        Column(Modifier.fillMaxSize().edges(scroll).verticalScroll(scroll)) {
            Column(Modifier.fillMaxWidth().heightIn(min = high).padding(top = safe.calculateTopPadding() + 8.dp, bottom = safe.calculateBottomPadding() + 16.dp), Arrangement.SpaceBetween, Alignment.CenterHorizontally) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    RoundButton(Icons.close, "Close", Modifier.align(Alignment.Start).padding(start = EDGE), onClick = onClose)
                    // A little above the middle, where the eye looks for it.
                    if (isMiddle) Spacer(Modifier.height(high * 0.16f))
                    Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = EDGE), horizontalAlignment = Alignment.CenterHorizontally) { content() }
                }
                Column(Modifier.fillMaxWidth().padding(start = EDGE, end = EDGE, top = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) { buttons() }
            }
        }
    }
}

/** What came of the test, as one sentence that begins with the number. */
@Composable
private fun Seconds(count: Int, size: Int, line: Int, what: String) = Column(
    // A number has nothing below its line. Without this it would stand apart from its words.
    Modifier.semantics(mergeDescendants = true) { heading() }, Arrangement.spacedBy((size * -0.09f).dp), Alignment.CenterHorizontally,
) {
    Text("$count", Type.big.copy(fontSize = size.sp, lineHeight = (line / size.toFloat()).em).upTo(1.08f), light.lamp, lines = 1)
    BigText("${if (count == 1) "second" else "seconds"}, $what", sizes = listOf(34, 30), line = 1f, isHeading = false)
}

@Composable
private fun Says(words: String, modifier: Modifier) = Text(words, color = light.soft, modifier = modifier, align = TextAlign.Center)

/** One of the steps. What is done is only an outline with a tick, because nothing is left to do there. */
@Composable
private fun Step(number: Int, title: String, more: String, done: Boolean, label: String, onClick: () -> Unit) {
    val large = textRoom != TextRoom.USUAL
    val button = @Composable { Button(label, kind = ButtonKind.QUIET, height = 48.dp, side = 18.dp, onClick = onClick) }
    Row(
        // On a small phone all three leave room for the button at the end.
        Modifier.fillMaxWidth().heightIn(min = if (isLow()) 72.dp else 88.dp).clip(Shapes.card).then(if (done) Modifier.border(light.outline, light.line, Shapes.card) else Modifier.background(light.card)).padding(end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$number", Type.big.copy(fontSize = 46.sp, lineHeight = 1.em).upTo(1.08f), if (done) light.soft else light.lamp, Modifier.width(54.dp).padding(start = 18.dp), lines = 1)
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, Type.name)
            Text(more, Type.small, light.soft, Modifier.padding(top = 2.dp))
            if (large && !done) Box(Modifier.padding(top = 8.dp)) { button() }
        }
        if (done) Box(Modifier.size(48.dp), Alignment.Center) { Icon(Icons.check, "Done", light.lamp) } else if (!large) button()
    }
}

/** The cards of the recent apps. The one in the middle is pulled down, and a lock has appeared above it. */
@Composable
private fun LockPicture(modifier: Modifier) {
    val light = light
    Canvas(modifier.size(264.dp, 208.dp).clearAndSetSemantics {}) {
        val (wide, high) = 112.dp.toPx() to 156.dp.toPx()
        val round = CornerRadius(16.dp.toPx())
        val thick = 1.5.dp.toPx()
        val gap = 14.dp.toPx()
        val left = (size.width - wide) / 2
        for (x in listOf(left - wide - gap, left + wide + gap)) drawRoundRect(light.line, Offset(x, 16.dp.toPx()), Size(wide, high), round, Stroke(thick))
        val top = size.height - high - thick
        drawRoundRect(light.line, Offset(left, 16.dp.toPx()), Size(wide, high), round, Stroke(thick, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 6.dp.toPx()))))
        drawRoundRect(light.solid, Offset(left, top), Size(wide, high), round)
        drawRoundRect(light.text, Offset(left, top), Size(wide, high), round, Stroke(2.dp.toPx()))
        // The lock, in the color of what to look for.
        val middle = size.width / 2
        val (body, start) = 34.dp.toPx() to top + 44.dp.toPx()
        drawArc(light.lamp, 180f, 180f, false, Offset(middle - body * 0.32f, start - body * 0.36f), Size(body * 0.64f, body * 0.72f), style = Stroke(3.5.dp.toPx()))
        drawRoundRect(light.lamp, Offset(middle - body / 2, start), Size(body, body * 0.8f), CornerRadius(6.dp.toPx()))
        // And the way that the finger goes.
        val end = size.height - 26.dp.toPx()
        val pen = 3.dp.toPx()
        drawLine(light.text, Offset(middle, end - 34.dp.toPx()), Offset(middle, end), pen, StrokeCap.Round)
        for (way in listOf(-1, 1)) drawLine(light.text, Offset(middle + way * 9.dp.toPx(), end - 9.dp.toPx()), Offset(middle, end), pen, StrokeCap.Round)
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

/** Android has no word for this page, so each maker's own app is asked by its name. Where that has moved, the page about Yomu leads there too. */
private fun Context.openAutoStart() {
    for ((app, page) in AUTO_START) try {
        return startActivity(Intent().setComponent(ComponentName(app, page)))
    } catch (_: ActivityNotFoundException) {
        continue
    } catch (_: SecurityException) {
        continue
    }
    openSettings()
}

private val AUTO_START = listOf(
    "com.transsion.phonemaster" to "com.cyin.himgr.autostart.AutoStartActivity",
    "com.transsion.phonemanager" to "com.itel.autobootmanager.activity.AutoBootMgrActivity",
)
