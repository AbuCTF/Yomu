package io.github.abuctf.yomu.search

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.downloads.sourceWords
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LinkRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.reader.Sheet
import kotlinx.coroutines.launch
import yomu.source.Problem
import yomu.source.SourceException

/** Everything one source has, in its own order. */
@Composable
fun SourceScreen(graph: Graph, id: String, onSeries: (Long) -> Unit, onServer: (String?) -> Unit, onStorage: () -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit) {
    val shelf by remember { graph.library.shelf }.collectAsStateWithLifecycle(emptyList())
    val origins by remember { graph.downloads.origins }.collectAsStateWithLifecycle(emptyList())
    val servers by remember { graph.downloads.sources.servers }.collectAsStateWithLifecycle(emptyList())
    val browse = remember(id) { graph.finder.browse(id) }
    val state by browse.state.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    val server = servers.firstOrNull { it.id == id }
    val list = rememberLazyListState()
    val nearEnd by remember { derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - 8 } }
    LaunchedEffect(nearEnd, state.items.size) { if (nearEnd && state.why == null) browse.more() }

    val safe = safeArea()
    val side = LocalLayoutDirection.current
    Column(Modifier.fillMaxSize().background(ink.ground).padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side), top = safe.calculateTopPadding())) {
        TopBar(server?.name ?: browse.name, onBack) { if (server != null) IconButton(Icons.more, "More") { menu = true } }
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize(), list, PaddingValues(bottom = 24.dp + safe.calculateBottomPadding())) {
            items(state.items, key = { it.key.series }) { card ->
                val origin = origins.firstOrNull { it.source == id && it.series == card.key.series }
                val mine = origin?.let { shelf.firstOrNull { row -> row.series.id == it.seriesId } }
                if (mine != null) OwnRow(graph, mine, "In your library", origin.finished) { onSeries(mine.series.id) } else OfferRow(graph, card, card.chapterCount, null) { graph.finder.choose(card, listOf(card)) }
            }
            val why = state.why
            if (why != null) item(key = "why") {
                val signIn = (why as? SourceException)?.problem == Problem.SIGN_IN
                Column(Modifier.padding(16.dp), Arrangement.spacedBy(16.dp)) {
                    Text(why.sourceWords(), color = ink.second)
                    Button(if (signIn) "Sign in again" else "Try again", kind = ButtonKind.QUIET) { if (signIn) onServer(id) else browse.more() }
                }
            } else if (state.loading) item(key = "loading") { Text("Loading", Type.small, ink.second, Modifier.padding(16.dp)) }
            else if (state.items.isEmpty() && state.isWhole) item(key = "none") { Text("There is nothing on it yet", color = ink.second, modifier = Modifier.padding(16.dp)) }
        }
    }
    ChosenSheet(graph, onSeries, onServer, onStorage, onNotice)
    if (menu && server != null) Sheet({ menu = false }) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Heading(server.name, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
            LinkRow("Change the address or the sign-in") {
                menu = false
                onServer(id)
            }
            LinkRow("Disconnect", more = "What you downloaded from it stays on this phone") {
                menu = false
                onBack()
                graph.scope.launch { graph.downloads.sources.forget(id) }
                onNotice(Notice("${server.name} is disconnected", "Undo") { graph.scope.launch { graph.downloads.sources.putBack(server) } })
            }
        }
    }
}
