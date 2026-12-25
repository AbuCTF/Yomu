package io.github.abuctf.yomu.downloads

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.library.EDGE
import io.github.abuctf.yomu.library.HereCard
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icons
import kotlinx.coroutines.launch
import yomu.engine.Status
import yomu.engine.Why

/** The one thing that helps a chapter that waits, if there is one. A yes to mobile data is for everything that waits, or only for what [onMobile] asks for. */
@Composable
internal fun PushOn(graph: Graph, now: Status, paused: Boolean, kind: ButtonKind = ButtonKind.QUIET, onMobile: () -> Unit = { graph.downloads.mobileOnce.value = true }) {
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val once by graph.downloads.mobileOnce.collectAsStateWithLifecycle()
    val why = now.why.takeIf { !now.active }
    when {
        paused -> Button("Go on", Modifier.fillMaxWidth(), Icons.play, kind) { graph.scope.launch { graph.downloads.pause(false) } }
        why == Why.NEEDS_WIFI && prefs.onlyWifi && !once -> Button("Use mobile data once", Modifier.fillMaxWidth(), kind = kind, onClick = onMobile)
        why in CAN_TRY -> Button("Try again", Modifier.fillMaxWidth(), kind = kind) { graph.scope.launch { graph.downloads.retry(listOf(now.label.key)) } }
    }
}

private val CAN_TRY = setOf(Why.DISK_FULL, Why.SERVER_BUSY, Why.SERVER_NOT_REACHABLE, Why.LINE_TOO_BAD, Why.DISK_ERROR, Why.PAGE_REFUSED, Why.PAGES_GONE, Why.FILE_DAMAGED)

/** Something to read in the meantime. */
@Composable
internal fun ReadyElsewhere(graph: Graph, notThis: Long, onRead: (Long, Long) -> Unit) {
    val shelf by remember { graph.library.shelf }.collectAsStateWithLifecycle(emptyList())
    val others = shelf.filter { it.series.id != notThis && it.ready > 0 }.sortedByDescending { maxOf(it.series.openedAt, it.series.addedAt) }.take(5)
    if (others.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 24.dp)) {
        Heading("Read what’s on this phone", modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(others, key = { it.series.id }) { HereCard(graph, it, onRead = onRead) } }
    }
}
