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
import androidx.compose.runtime.rememberCoroutineScope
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
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.search.openOfficial
import kotlinx.coroutines.launch
import yomu.engine.Net
import yomu.engine.Status
import yomu.engine.Why

/** Where [source] is, and how that looks from here right now. [name] is what somebody has called it. */
fun Graph.routeTo(source: String, name: String, reach: Reach = downloads.reach.value, net: Net = downloads.connection.value): Route {
    val isHome = downloads.sources[source]?.limits?.local == true
    return Route(if (downloads.sources.isOwn(source)) name else THE_SITE, isHome, reach, dates.wrong.takeIf { !isHome }, net.leadsHome)
}

/** What holds a chapter up, for every screen, note and widget that says so. Null if nothing does. [now] is one of [Downloads.calmStatus], and [load] is for a large title only. */
fun Graph.trouble(now: Status, sourceName: String, load: Load = Load(), reach: Reach = downloads.reach.value, net: Net = downloads.connection.value): Trouble? =
    now.why?.takeIf { !now.active }?.let { trouble(it, routeTo(now.label.source, sourceName, reach, net), now.until, load) }

/** Where a browser shows a chapter that its source won't give to Yomu. Null for every other one, and where nobody knows its page. */
internal fun Graph.pageElsewhere(now: Status?): String? = now?.takeIf { it.why == Why.NOT_ALLOWED && !it.active }?.let { downloads.sources[it.label.source]?.pageOf(it.label.key) }

/** "Open it on its site", or on the server that somebody has added and named. */
internal fun Graph.elsewhereWords(source: String): String = "Open it on ${if (downloads.sources.isOwn(source)) downloads.sources[source]?.name ?: "its server" else "its site"}"

/**
 * The one thing that helps a chapter that waits, if there is one. If it can only be read on its site, the way there comes first, and asking again stands below it. A yes to mobile data is for
 * everything that waits, or only for what [onMobile] asks for. Where nothing leads to the servers or to the storage, there is no [onServer] and no [onStorage]. A chapter that somebody has opened comes
 * also while the others are paused, so it only counts as paused if it says so itself.
 */
@Composable
internal fun PushOn(
    graph: Graph, now: Status, kind: ButtonKind = ButtonKind.QUIET, onMobile: () -> Unit = { graph.downloads.mobileOnce.value = true }, onServer: ((String?) -> Unit)? = null,
    onStorage: (() -> Unit)? = null,
) {
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val once by graph.downloads.mobileOnce.collectAsStateWithLifecycle()
    val reach by graph.downloads.reach.collectAsStateWithLifecycle()
    val net by graph.downloads.connection.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val isPaused = now.why == Why.PAUSED
    val help = if (isPaused) null else graph.trouble(now, "", reach = reach, net = net)?.help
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
    if (isPaused) return Button("Go on", Modifier.fillMaxWidth(), Icons.play, kind) { graph.scope.launch { graph.downloads.pause(false) } }
    if (help == null || act == null) return
    val words = if (help == Help.SPACE && onStorage == null) Help.RETRY.words else help.words
    val page = graph.pageElsewhere(now) ?: return Button(words, Modifier.fillMaxWidth(), kind = kind, onClick = act)
    val color = light.page
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        Button(graph.elsewhereWords(now.label.source), Modifier.fillMaxWidth(), Icons.link, kind) { context.openOfficial(page, color) }
        Button(words, Modifier.fillMaxWidth(), kind = ButtonKind.QUIET, onClick = act)
    }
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
internal fun rememberAskForNotes(graph: Graph, isAllowed: () -> Boolean = { graph.background.notes.areAllowed }, onYes: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val latest by rememberUpdatedState(onYes)
    var isAsked by rememberSaveable { mutableStateOf(false) }
    var isThere by rememberSaveable { mutableStateOf(false) }
    fun openTheirs() {
        isThere = context.openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { yes ->
        if (yes) latest() else if (!isAsked && activity != null && !activity.mayExplain()) openTheirs()
    }
    LifecycleResumeEffect(Unit) {
        if (isThere && isAllowed()) {
            isThere = false
            latest()
        }
        onPauseOrDispose {}
    }
    return {
        // It is true from the first no to the second one, so that one was seen.
        isAsked = activity?.mayExplain() == true
        isThere = false
        if (isAllowed()) onYes()
        else if (graph.background.notes.hasPermission) openTheirs()
        else {
            // This is the question that comes once by itself otherwise, and whoever has answered it here isn't asked again.
            graph.scope.launch { graph.asks.mayAskNow() }
            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/** Whether anybody would see that a chapter is out. Looked at again whenever somebody comes back, because they can come from the settings of the phone. */
@Composable
internal fun rememberCanTellNews(graph: Graph): Boolean {
    var can by remember { mutableStateOf(graph.background.notes.canTellNews) }
    LifecycleResumeEffect(Unit) {
        can = graph.background.notes.canTellNews
        onPauseOrDispose {}
    }
    return can
}

/** For something that also works without notes, but says less then. Android's question comes once at most, and a no changes nothing. */
@Composable
internal fun rememberMayAskForNotes(graph: Graph): () -> Unit {
    val scope = rememberCoroutineScope()
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    return { if (Build.VERSION.SDK_INT >= 33 && !graph.background.notes.hasPermission) scope.launch { if (graph.asks.mayAskNow()) ask.launch(Manifest.permission.POST_NOTIFICATIONS) } }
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
