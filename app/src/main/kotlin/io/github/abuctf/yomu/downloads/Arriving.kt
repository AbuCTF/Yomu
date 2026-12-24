package io.github.abuctf.yomu.downloads

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.Origin
import io.github.abuctf.yomu.data.fullTitle
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Divider
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import yomu.engine.Status
import yomu.engine.Why

/** How far a chapter is, why it waits if it does, and what can be done about that. Null while nothing is known of it. */
@Composable
internal fun Arrival(graph: Graph, chapter: Chapter, sourceName: String) {
    val downloads = graph.downloads
    val status by remember(chapter.id) { downloads.progress(chapter) }.collectAsStateWithLifecycle(null)
    val paused by downloads.engine.paused.collectAsStateWithLifecycle()
    val pace by downloads.engine.pace.collectAsStateWithLifecycle()
    val now = status ?: return
    val why = now.why.takeIf { !now.active && !paused && it != Why.PAUSED }
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (now.total > 0) PageGrid(now.done, if (now.active) 2 else 0, now.total, Modifier, "${now.pageWords()} are here")
        val here = now.pageWords()?.let { "$it ${if (now.done == 1 && now.total == 1) "is" else "are"} here." }
        val left = now.bytesLeft()?.takeIf { now.active && pace.bytesPerSecond > 0 }?.let { timeWords(it * 1000 / pace.bytesPerSecond) }
        val rest = when {
            paused -> "Downloads are paused."
            why != null -> "${why.words(sourceName, now.until)}."
            left != null -> "The rest should take ${if (left.startsWith("less")) left else if (left == "1 min") "a minute" else "about $left"}."
            now.total == 0 -> "It’s about to start."
            else -> null
        }
        Text(listOfNotNull(here, rest).joinToString(" "), color = ink.second)
        PushOn(graph, now, paused)
    }
}

/** The one thing that helps a chapter that waits, if there is one. */
@Composable
internal fun PushOn(graph: Graph, now: Status, paused: Boolean) {
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val once by graph.downloads.mobileOnce.collectAsStateWithLifecycle()
    val why = now.why.takeIf { !now.active }
    when {
        paused -> Button("Go on", Modifier.fillMaxWidth(), Icons.play, ButtonKind.QUIET) { graph.scope.launch { graph.downloads.pause(false) } }
        why == Why.NEEDS_WIFI && prefs.onlyWifi && !once -> Button("Use mobile data once", Modifier.fillMaxWidth(), kind = ButtonKind.QUIET) { graph.downloads.mobileOnce.value = true }
        why in CAN_TRY -> Button("Try now", Modifier.fillMaxWidth(), kind = ButtonKind.QUIET) { graph.scope.launch { graph.downloads.retry(listOf(now.label.key)) } }
    }
}

private val CAN_TRY = setOf(Why.DISK_FULL, Why.SERVER_BUSY, Why.SERVER_NOT_REACHABLE, Why.LINE_TOO_BAD, Why.DISK_ERROR, Why.PAGE_REFUSED, Why.PAGES_GONE, Why.FILE_DAMAGED)

/** After the last chapter that is ready. It says how far the next one is, and what else there is to read. */
@Composable
fun NextArriving(graph: Graph, origin: Origin?, next: ChapterRow, onNext: () -> Unit, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit) {
    val chapter = next.chapter
    val status by remember(chapter.id) { graph.downloads.progress(chapter) }.collectAsStateWithLifecycle(null)
    val waited by graph.background.waitedFor.collectAsStateWithLifecycle()
    val now = status?.takeIf { it.state == yomu.engine.State.WANTED || it.state == yomu.engine.State.READY }
    Column(Modifier.fillMaxWidth().background(ink.ground).navigationBarsPadding().padding(top = 32.dp, bottom = 32.dp)) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            val name = chapter.title?.takeIf { chapter.number != null || chapter.volume != null }
            Text(if (name != null) "Next is ${chapter.lowLabel()}" else "Next", Type.small, ink.second)
            Heading(name ?: chapter.label(), Type.screen, modifier = Modifier.padding(top = 4.dp, bottom = 20.dp), lines = 4)
            if (now == null) {
                Text("It isn’t on this phone yet.", color = ink.second, modifier = Modifier.padding(bottom = 24.dp))
                Button("Download and read it", Modifier.fillMaxWidth(), Icons.download, height = 56.dp, onClick = onNext)
            } else {
                Arrival(graph, chapter, origin?.sourceName ?: "The source")
                val pages = now.done.takeIf { !now.inMegabytes } ?: 0
                val label = if (now.state == yomu.engine.State.READY) "Read ${chapter.lowLabel()}" else if (pages > 0) "Read the ${countWords(pages, "page").removePrefix("1 ")} now" else "Go to ${chapter.lowLabel()}"
                Column(Modifier.padding(top = 24.dp), Arrangement.spacedBy(8.dp)) {
                    if (now.state == yomu.engine.State.READY) Button(label, Modifier.fillMaxWidth(), Icons.play, height = 56.dp, onClick = onNext) else {
                        TellMe(graph, chapter.id in waited) { on -> graph.background.tellOf(chapter.id, on) }
                        Button(label, Modifier.fillMaxWidth(), kind = ButtonKind.QUIET, height = 56.dp, onClick = onNext)
                    }
                }
            }
        }
        ReadyElsewhere(graph, chapter.seriesId, onSeries, onRead)
    }
}

@Composable
private fun TellMe(graph: Graph, on: Boolean, onChange: (Boolean) -> Unit) {
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes -> if (yes) onChange(true) }
    Button(if (on) "Yomu will tell you" else "Tell me when it’s ready", Modifier.fillMaxWidth(), if (on) Icons.check else Icons.bell, ButtonKind.MAIN, 56.dp) {
        if (on || Build.VERSION.SDK_INT < 33 || graph.background.notes.areAllowed) onChange(!on) else ask.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

/** Something to read in the meantime. */
@Composable
internal fun ReadyElsewhere(graph: Graph, notThis: Long, onSeries: (Long) -> Unit, onRead: (Long, Long) -> Unit) {
    val shelf by remember { graph.library.shelf }.collectAsStateWithLifecycle(emptyList())
    val others = shelf.filter { it.series.id != notThis && it.ready > 0 }.sortedByDescending { maxOf(it.series.openedAt, it.series.addedAt) }.take(3)
    if (others.isEmpty()) return
    Column(Modifier.widthIn(max = 720.dp).padding(top = 24.dp)) {
        Divider(Modifier.padding(horizontal = 16.dp))
        Heading("Ready in other series", modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp))
        for (row in others) ReadyLine(graph, row, Modifier, onSeries, onRead)
    }
}
