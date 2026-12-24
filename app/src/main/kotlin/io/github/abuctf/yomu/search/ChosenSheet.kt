package io.github.abuctf.yomu.search

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Keep
import io.github.abuctf.yomu.downloads.DownloadSheet
import io.github.abuctf.yomu.downloads.Offer
import io.github.abuctf.yomu.downloads.PickScreen
import io.github.abuctf.yomu.downloads.Plan
import io.github.abuctf.yomu.downloads.Room
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.download
import io.github.abuctf.yomu.downloads.sourceWords
import io.github.abuctf.yomu.look.Chip
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import yomu.source.ChapterKey
import yomu.source.Problem
import yomu.source.SourceException

/** The room on the phone, asked for again whenever the pace changes. */
@Composable
fun roomNow(graph: Graph): Room {
    val pace by graph.downloads.engine.pace.collectAsStateWithLifecycle()
    val free by produceState(Long.MAX_VALUE, pace) { value = withContext(Dispatchers.IO) { graph.downloads.free() } }
    return Room(free, pace.bytesPerSecond)
}

/** Starts it, and says so at the bottom of whatever screen comes next. */
fun startDownload(graph: Graph, offer: Offer, keep: Keep, ahead: Int, newToo: Boolean, picked: Set<ChapterKey>, onSeries: (Long) -> Unit, onNotice: (Notice) -> Unit) {
    graph.finder.drop()
    // Somebody who picks says nothing about the next series.
    if (keep != Keep.PICKED) graph.settings.change { it.copy(keep = keep, ahead = if (keep == Keep.NEXT) ahead else it.ahead, newToo = newToo) }
    graph.scope.launch {
        try {
            val id = graph.downloads.take(offer, keep, newToo, picked, ahead)
            val title = offer.series.card.title
            onNotice(Notice(if (keep == Keep.PICKED) "Downloading ${countWords(picked.size, "chapter")} of $title" else "Downloading $title", "Open") { onSeries(id) })
        } catch (_: java.io.IOException) {
            onNotice(Notice("Your phone is full. Free some room and try again."))
        }
    }
}

/** The sheet for the series that was tapped in a list of a source. */
@Composable
fun ChosenSheet(graph: Graph, onSeries: (Long) -> Unit, onServer: (String?) -> Unit, onPick: () -> Unit, onNotice: (Notice) -> Unit) {
    val finder = graph.finder
    val chosen by finder.chosen.collectAsStateWithLifecycle()
    val now = chosen?.takeIf { !it.isPicking } ?: return
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val offer = (now as? Finder.Chosen.Here)?.offer
    val plan = remember(offer) { offer?.let { Plan.of(it, prefs.keep, prefs.ahead, prefs.newToo) } }
    val why = (now as? Finder.Chosen.Failed)?.why
    val signIn = (why as? SourceException)?.problem == Problem.SIGN_IN
    val free = freeComics(graph)?.firstOrNull { it.key == now.card.key }
    DownloadSheet(
        now.card.title, graph.pictures.picture(now.card.cover), plan, why?.let { it.sourceWords() to if (signIn) "Sign in again" else "Try again" }, roomNow(graph), prefs.onlyWifi,
        onOnlyWifi = { on -> graph.settings.change { it.copy(onlyWifi = on) } },
        onTrouble = {
            if (signIn) {
                finder.drop()
                onServer(now.card.key.source)
            } else finder.choose(now.card, now.cards)
        },
        onPick = {
            finder.pick()
            onPick()
        },
        onTake = { keep, ahead, newToo -> if (offer != null) startDownload(graph, offer, keep, ahead, newToo, emptySet(), onSeries, onNotice) },
        onClose = finder::drop, whole = free?.mayCrop == false, around = free?.around,
    ) {
        free?.series?.rights?.credit?.let { Text(it, Type.tiny, ink.second, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) }
        if (free?.mature == true) MatureNote(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
        // The same title at several places. They are shown as one, and the user says from where.
        if (now.cards.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp).selectableGroup(), Arrangement.spacedBy(8.dp)) {
            for (card in now.cards) Chip(graph.downloads.sources[card.key.source]?.name ?: card.title, card.key == now.card.key) { if (card.key != now.card.key) finder.choose(card, now.cards) }
        }
    }
}

/** The screen to pick chapters, for a series in the library or for the one that was just found. */
@Composable
fun Pick(graph: Graph, seriesId: Long?, onSeries: (Long) -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit) {
    val room = roomNow(graph)
    if (seriesId == null) {
        val chosen by graph.finder.chosen.collectAsStateWithLifecycle()
        val offer = (chosen as? Finder.Chosen.Here)?.offer
        // Android closed the app in the meantime. What the source has isn't known any more.
        LaunchedEffect(offer) { if (offer == null) onBack() }
        val ahead = graph.settings.prefs.collectAsStateWithLifecycle().value.ahead
        val plan = remember(offer) { offer?.let { Plan.of(it, Keep.PICKED, ahead, false) } } ?: return
        DisposableEffect(Unit) { onDispose { graph.finder.drop() } }
        PickScreen(plan, room, onTake = { picked -> startDownload(graph, offer!!, Keep.PICKED, ahead, newToo = false, picked, onSeries, onNotice) }, onBack)
    } else {
        val plan by produceState<Plan?>(null, seriesId) {
            val library = graph.library
            val series = library.seriesNow(seriesId)
            val origin = library.origin(seriesId).first()
            if (series == null || origin == null) onBack() else {
                val wanted = graph.downloads.status.value
                val rows = library.chapters(seriesId).first()
                value = Plan.of(series, origin, rows) { row -> wanted[row.chapter.download]?.takeIf { it.state == yomu.engine.State.WANTED } }
            }
        }
        val now = plan ?: return Box(Modifier.fillMaxSize().background(ink.ground))
        PickScreen(
            now, room,
            onTake = { picked ->
                graph.scope.launch { graph.downloads.get(seriesId, graph.library.chaptersNow(seriesId).filter { it.download in picked }) }
                onBack()
            },
            onBack,
        )
    }
}
