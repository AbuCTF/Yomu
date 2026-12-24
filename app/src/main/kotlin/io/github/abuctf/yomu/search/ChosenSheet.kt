package io.github.abuctf.yomu.search

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.downloads.Begun
import io.github.abuctf.yomu.downloads.HowSheet
import io.github.abuctf.yomu.downloads.Plan
import io.github.abuctf.yomu.downloads.Room
import io.github.abuctf.yomu.downloads.Wish
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.downloads.sourceWords
import io.github.abuctf.yomu.look.Chip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yomu.engine.State
import yomu.source.Problem
import yomu.source.SourceException

/** The room on the phone, asked for again whenever the pace changes. */
@Composable
fun roomNow(graph: Graph): Room {
    val pace by graph.downloads.engine.pace.collectAsStateWithLifecycle()
    val free by produceState(Long.MAX_VALUE, pace) { value = withContext(Dispatchers.IO) { graph.downloads.free() } }
    val waits by remember { graph.downloads.waitsForWifi }.collectAsStateWithLifecycle(false)
    return Room(free, pace.bytesPerSecond, waits, promised = pace.bytesLeft)
}

/** What was chosen begins, and a line at the bottom says so for as long as it can be taken back. [title] and [onSeries] are for where the series itself isn't on the screen. */
fun begin(graph: Graph, wish: Wish, isLocal: Boolean, onNotice: (Notice) -> Unit, title: String? = null, onSeries: ((Long) -> Unit)? = null, start: suspend (Wish) -> Begun): Job =
    graph.scope.launch {
        val downloads = graph.downloads
        val waits = !wish.onMobile && downloads.waitsForWifi.first()
        val begun = start(wish)
        val open = onSeries?.takeIf { begun.isNew }?.let { to -> "Open" to { to(begun.series) } }
        // Who chose to wait in the sheet has just said so.
        val hurry = if (waits && !isLocal && wish.choice == null) "Use mobile data" to { graph.scope.launch { downloads.useMobile(begun.series, begun.chapters) }; Unit } else null
        val words = (if (waits) "Waiting for Wi-Fi with " else "Downloading ") + countWords(wish.picked.size, "chapter") + title?.let { " of $it" }.orEmpty()
        onNotice(Notice(words, "Undo", other = hurry ?: open) { graph.scope.launch { downloads.takeBack(begun) } })
    }

/** The sheet for the series that was tapped in a list of a source. With only a few chapters there is nothing to choose, and they come at once. */
@Composable
fun ChosenSheet(graph: Graph, onSeries: (Long) -> Unit, onServer: (String?) -> Unit, onStorage: () -> Unit, onNotice: (Notice) -> Unit) {
    val finder = graph.finder
    val chosen by finder.chosen.collectAsStateWithLifecycle()
    val now = chosen ?: return
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val offer = (now as? Finder.Chosen.Here)?.offer
    val isLocal = graph.downloads.sources[now.card.key.source]?.limits?.local == true
    val plan = remember(offer) { offer?.let { Plan.of(it, prefs.stayAhead, isLocal) { key -> graph.downloads.status.value[key]?.takeIf { now -> now.state == State.WANTED } } } }
    val why = (now as? Finder.Chosen.Failed)?.why
    val signIn = (why as? SourceException)?.problem == Problem.SIGN_IN
    val shelf = freeComics(graph)
    val isMature = shelf?.firstOrNull { it.key == now.card.key }?.mature == true
    val room = roomNow(graph)
    val take = { wish: Wish ->
        finder.drop()
        if (offer != null) begin(graph, wish, isLocal, onNotice, now.card.title, onSeries) { graph.downloads.begin(offer, it.picked, it.choice, it.onMobile) }
    }
    val atOnce = plan?.takeIf { shelf != null && !isMature && now.cards.size == 1 && it.isFew(room.left) }
    LaunchedEffect(atOnce) { if (atOnce != null) take(Wish(atOnce.left.mapNotNullTo(HashSet()) { it.key }, null, onMobile = false)) }
    val hasAll = offer != null && now.cards.size == 1 && plan?.chapters?.all { it.here } == true
    LaunchedEffect(hasAll) {
        if (!hasAll) return@LaunchedEffect
        finder.drop()
        val home = offer.home
        if (home != null) return@LaunchedEffect onNotice(Notice("Every chapter is on this phone or on its way", "Open") { onSeries(home) })
        // It was taken out of the library, and its files are still there.
        graph.scope.launch {
            val back = graph.downloads.begin(offer, emptySet(), null)
            onNotice(Notice("${now.card.title} is in your library again", "Undo", other = "Open" to { onSeries(back.series) }) { graph.scope.launch { graph.downloads.takeBack(back) } })
        }
    }
    // Most answers are there before anybody misses them. A sheet that comes and goes again would only flicker.
    var isSlow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(250)
        isSlow = true
    }
    if (atOnce != null || hasAll || now is Finder.Chosen.Asking && !isSlow) return
    HowSheet(
        plan, room, prefs.useMobile, onUseMobile = { on -> graph.settings.change { it.copy(useMobile = on) } }, onTake = take,
        onStorage = {
            finder.drop()
            onStorage()
        },
        onClose = finder::drop, title = now.card.title, trouble = why?.let { it.sourceWords() to if (signIn) "Sign in again" else "Try again" },
        onTrouble = {
            if (signIn) {
                finder.drop()
                onServer(now.card.key.source)
            } else finder.choose(now.card, now.cards)
        },
    ) {
        if (isMature) MatureNote(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 8.dp))
        // The same title at several places. They are shown as one, and the user says from where.
        if (now.cards.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 4.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
            for (card in now.cards) Chip(graph.downloads.sources[card.key.source]?.name ?: card.title, card.key == now.card.key) { if (card.key != now.card.key) finder.choose(card, now.cards) }
        }
    }
}
