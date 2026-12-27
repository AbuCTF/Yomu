package io.github.abuctf.yomu.downloads

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.label
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.library.EDGE
import io.github.abuctf.yomu.library.HereCard
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icons
import kotlinx.coroutines.launch
import yomu.engine.Net
import yomu.engine.Status

/** Where [source] is, and how that looks from here right now. [name] is what somebody has called it. */
fun Graph.routeTo(source: String, name: String, reach: Reach = downloads.reach.value, net: Net = downloads.connection.value): Route {
    val isHome = downloads.sources[source]?.limits?.local == true
    return Route(if (downloads.sources.isOwn(source)) name else THE_SITE, isHome, reach, dates.wrong.takeIf { !isHome }, net.leadsHome)
}

/** What holds a chapter up, for every screen, note and widget that says so. Null if nothing does. [now] is one of [Downloads.calmStatus], and [load] is for a large title only. */
fun Graph.trouble(now: Status, sourceName: String, load: Load = Load(), reach: Reach = downloads.reach.value, net: Net = downloads.connection.value): Trouble? =
    now.why?.takeIf { !now.active }?.let { trouble(it, routeTo(now.label.source, sourceName, reach, net), now.until, load) }

/**
 * The one thing that helps a chapter that waits, if there is one. A yes to mobile data is for everything that waits, or only for what
 * [onMobile] asks for. Where nothing leads to the servers or to the storage, there is no [onServer] and no [onStorage].
 */
@Composable
internal fun PushOn(
    graph: Graph, now: Status, paused: Boolean, kind: ButtonKind = ButtonKind.QUIET, onMobile: () -> Unit = { graph.downloads.mobileOnce.value = true }, onServer: ((String?) -> Unit)? = null,
    onStorage: (() -> Unit)? = null,
) {
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val once by graph.downloads.mobileOnce.collectAsStateWithLifecycle()
    val reach by graph.downloads.reach.collectAsStateWithLifecycle()
    val net by graph.downloads.connection.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val help = if (paused) null else graph.trouble(now, "", reach = reach, net = net)?.help
    val retry: () -> Unit = { graph.scope.launch { graph.downloads.retry(listOf(now.label.key)) } }
    val act: (() -> Unit)? = when (help) {
        null -> null
        Help.MOBILE -> onMobile.takeIf { prefs.onlyWifi && !once }
        Help.RETRY -> retry
        Help.WIFI -> { -> context.openSettings(Settings.ACTION_WIFI_SETTINGS) }
        Help.DATE -> { -> context.openSettings(Settings.ACTION_DATE_SETTINGS) }
        Help.SIGN_IN, Help.CONNECT -> onServer?.let { { it(now.label.source) } }
        Help.SPACE -> onStorage ?: retry
    }
    if (paused) Button("Go on", Modifier.fillMaxWidth(), Icons.play, kind) { graph.scope.launch { graph.downloads.pause(false) } }
    else if (help != null && act != null) Button(if (help == Help.SPACE && onStorage == null) Help.RETRY.words else help.words, Modifier.fillMaxWidth(), kind = kind, onClick = act)
}

/** A page of the phone's own settings. Not every phone has all of them. */
internal fun Context.openSettings(page: String): Boolean = openSettings(Intent(page))

private fun Context.openSettings(page: Intent): Boolean = try {
    startActivity(page)
    true
} catch (_: ActivityNotFoundException) {
    false
}

/**
 * Asks Android whether Yomu may show notes, and then does [onYes]. Android asks only twice, and after that it says no without showing
 * anybody the question. Then its settings open, or the button would do nothing at all.
 */
@Composable
internal fun rememberAskForNotes(graph: Graph, onYes: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val latest by rememberUpdatedState(onYes)
    var isAsked by rememberSaveable { mutableStateOf(false) }
    var isThere by rememberSaveable { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        if (yes) latest() else if (!isAsked && activity != null && !activity.mayExplain()) isThere = context.openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }
    LifecycleResumeEffect(Unit) {
        if (isThere && graph.background.notes.areAllowed) {
            isThere = false
            latest()
        }
        onPauseOrDispose {}
    }
    return {
        // It is true from the first no to the second one, so that one was seen.
        isAsked = activity?.mayExplain() == true
        isThere = false
        if (Build.VERSION.SDK_INT < 33 || graph.background.notes.areAllowed) onYes() else ask.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

private fun Activity.mayExplain(): Boolean = Build.VERSION.SDK_INT >= 33 && shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)

/** Something to read in the meantime. */
@Composable
internal fun ReadyElsewhere(graph: Graph, notThis: Long, onRead: (Long, Long) -> Unit) {
    val shelf by remember { graph.library.shelf }.collectAsStateWithLifecycle(emptyList())
    val others = shelf.filter { it.series.id != notThis && it.ready > 0 && it.aim != Aim.DROPPED }.sortedByDescending { maxOf(it.series.openedAt, it.series.addedAt) }.take(5)
    if (others.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 24.dp)) {
        Heading("Read what’s on this phone", modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(others, key = { it.series.id }) { HereCard(graph, it, onRead = onRead) } }
    }
}
