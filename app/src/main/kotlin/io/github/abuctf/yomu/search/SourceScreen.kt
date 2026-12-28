package io.github.abuctf.yomu.search

import android.os.SystemClock
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.Server
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.downloads.Says
import io.github.abuctf.yomu.downloads.clockWords
import io.github.abuctf.yomu.downloads.sourceWords
import io.github.abuctf.yomu.library.DoRow
import io.github.abuctf.yomu.look.BigText
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Cover
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.SheetTitle
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.Wait
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.listEnd
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.look.textRoom
import io.github.abuctf.yomu.look.waitWords
import kotlinx.coroutines.launch
import yomu.source.Problem
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.source.SourceException

/** Everything one source has, in its own order. */
@Composable
fun SourceScreen(graph: Graph, id: String, onSeries: (Long) -> Unit, onServer: (String?) -> Unit, onStorage: () -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit, onComic: ((SeriesKey) -> Unit)? = null) {
    val shelf by graph.known.comics.collectAsStateWithLifecycle()
    val origins by graph.known.origins.collectAsStateWithLifecycle()
    // What of it is in the library, by the name that the source has for it. Null as long as nobody knows, or a row would say one thing and then another.
    val mine = remember(shelf, origins, id) {
        val rows = shelf?.associateBy { it.series.id }
        origins?.let { all -> rows?.let { all.filter { it.source == id }.mapNotNull { from -> it[from.seriesId]?.let { row -> from.series to (row to from.finished) } }.toMap() } }
    }
    val servers by remember { graph.downloads.sources.servers }.collectAsStateWithLifecycle(emptyList())
    val browse = remember(id) { graph.finder.browse(id) }
    val state by browse.state.collectAsStateWithLifecycle()
    var menu by remember { mutableStateOf(false) }
    val server = servers.firstOrNull { it.id == id }
    val list = rememberLazyListState()
    val nearEnd by remember { derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - 24 } }
    LaunchedEffect(nearEnd, state.items.size) { if (nearEnd && state.why == null) browse.more() }

    val connection by graph.downloads.connection.collectAsStateWithLifecycle()
    // Who couldn't be reached may answer in this network.
    LaunchedEffect(connection.online, connection.wifi) { if (browse.state.value.why.let { it != null && it !is SourceException }) browse.more() }
    val name = server?.name ?: browse.name
    // Why it is still the old list. That stays while the server is asked once more, or the line about it would go and come back.
    var old by remember(browse) { mutableStateOf<Exception?>(null) }
    if (state.since == null) old = null else state.why?.let { old = it }
    // The list would hold on to its first comic, and the line above that would come in out of sight. Who has scrolled down stays there.
    val wasOld = remember(browse) { booleanArrayOf(false) }
    SideEffect {
        if (old != null && !wasOld[0] && list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) list.requestScrollToItem(0)
        wasOld[0] = old != null
    }

    val safe = safeArea()
    val side = LocalLayoutDirection.current
    Column(Modifier.fillMaxSize().page().padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side), top = safe.calculateTopPadding())) {
        TopBar(name, onBack) { if (server != null) RoundButton(Icons.more, "More") { menu = true } }
        val aside = sides(most = 720.dp)
        LazyColumn(Modifier.fillMaxSize().edges(list, top = true), list, PaddingValues(start = aside, end = aside, bottom = listEnd())) {
            val (why, since) = state.why to state.since
            old?.let { why -> if (since != null) item(key = "old") {
                OldList(name, why, since, isAsked = state.why == null, Modifier.animateItem(tween(120, delayMillis = 60), GLIDE, tween(50)), onAgain = browse::again) { onServer(id) }
            } }
            if (mine != null) items(state.items, key = { it.key.series }) { card ->
                val own = mine[card.key.series]
                // They make room for the line at the top, and close up again when it goes.
                Box(Modifier.animateItem(null, GLIDE, null)) {
                    if (own != null) OwnRow(graph, own.first, own.second) { onSeries(own.first.series.id) }
                    else if (onComic != null) OfferRow(graph, card, onClick = { onComic(card.key) }) { graph.finder.choose(card, listOf(card)) }
                    else OfferRow(graph, card, does = "Download", onClick = { graph.finder.choose(card, listOf(card)) }, onDownload = { graph.finder.choose(card, listOf(card)) })
                }
            }
            if (why != null && since == null) item(key = "why") {
                val isFirst = state.items.isEmpty()
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (isFirst) 32.dp else 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (isFirst) BigText(why.about(name).removeSuffix("."), sizes = headline(), line = 0.9f)
                    val more = if (why is SourceException) why.sourceWords().takeIf { !why.needsSignIn }?.let { "$it." } else "It may be off, or this phone isn’t on its Wi-Fi."
                    Text(if (isFirst) more.orEmpty() else why.about(name), Type.body, light.soft, Modifier.padding(top = 12.dp, bottom = 20.dp), align = TextAlign.Center)
                    val wide = Modifier.widthIn(max = 400.dp).fillMaxWidth()
                    Button(if (why.needsSignIn) "Sign in" else "Try again", wide, kind = if (isFirst) ButtonKind.MAIN else ButtonKind.QUIET) { if (why.needsSignIn) onServer(id) else browse.more() }
                    if (isFirst && server != null && !why.needsSignIn) Button("Change the address", Modifier.padding(top = 8.dp).then(wide), kind = ButtonKind.QUIET) { onServer(id) }
                }
            } else if (state.loading && since == null) item(key = "asking") { Asking(name, isFirst = state.items.isEmpty(), onAgain = browse::again, onAddress = if (server == null) null else ({ onServer(id) })) }
            else if (state.items.isEmpty() && state.isWhole) item(key = "none") { Says("Nothing here yet", "Comics that you put on this server show up here.", Modifier.fillMaxWidth().padding(horizontal = 16.dp)) }
        }
    }
    ChosenSheet(graph, onSeries, onServer, onStorage, onNotice)
    Sheet(server.takeIf { menu }, onGone = { menu = false }) { server ->
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            SheetTitle(server.name)
            DoRow(Icons.pen, "Change the address or the sign-in") {
                menu = false
                onServer(id)
            }
            DisconnectRow(graph, server, onNotice) {
                menu = false
                onBack()
            }
        }
    }
}

/** Takes a [server] away, for as long as nobody presses "Undo". */
@Composable
internal fun DisconnectRow(graph: Graph, server: Server, onNotice: (Notice) -> Unit, onGone: () -> Unit) {
    // A second tap can come before the screen has gone, and would lead back once more.
    var isGone by remember { mutableStateOf(false) }
    DoRow(Icons.close, "Disconnect", "What you downloaded from it stays on this phone") {
        if (isGone) return@DoRow
        isGone = true
        onGone()
        graph.scope.launch {
            graph.downloads.sources.forget(server.id)
            graph.finder.forgetList(server.id)
        }
        onNotice(Notice("${server.name} is disconnected", "Undo") { graph.scope.launch { graph.downloads.sources.putBack(server) } })
    }
}

private val Exception.needsSignIn get() = (this as? SourceException)?.problem == Problem.SIGN_IN

private fun Exception.about(name: String) = if (needsSignIn) "$name wants you to sign in." else if (this is SourceException) "$name can’t show it." else "$name didn’t answer."

private val GLIDE = spring(0.9f, 700f, IntOffset.VisibilityThreshold)

/** The line above a list from [since], with what can be done about it. While the server is asked once more only its words change, and nothing moves. */
@Composable
private fun OldList(name: String, why: Exception, since: Long, isAsked: Boolean, modifier: Modifier, onAgain: () -> Unit, onSignIn: () -> Unit) {
    var asked by remember(isAsked) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val wait = if (isAsked) waitWords(asked) else null
    val isWaiting = wait != null && wait < Wait.LONG
    val day = remember(since) { dayWords(since, System.currentTimeMillis(), clock = ::clockWords) }
    val words = if (wait == null) why.about(name) else if (wait < Wait.SLOW) "Asking $name." else "$name is slow to answer."
    val row = modifier.fillMaxWidth().clickable(!isWaiting, role = Role.Button) {
        asked = SystemClock.elapsedRealtime()
        if (why.needsSignIn) onSignIn() else onAgain()
    }.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 6.dp)
    val says = @Composable { place: Modifier -> Text("$words This is its list from $day.", Type.small, light.soft, place.semantics { liveRegion = LiveRegionMode.Polite }) }
    // Its place stays free, or the words would run anew.
    val does = @Composable { Text(if (why.needsSignIn) "Sign in" else "Try again", Type.chip, modifier = if (isWaiting) Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics {} else Modifier) }
    // Large text needs the whole width.
    if (textRoom != TextRoom.USUAL) Column(row, Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
        says(Modifier)
        does()
    } else Row(row, Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        says(Modifier.weight(1f))
        does()
    }
}

/** Only when it takes long enough to wonder about it. In the end somebody can do something about it as well. */
@Composable
private fun Asking(name: String, isFirst: Boolean, onAgain: () -> Unit, onAddress: (() -> Unit)?) {
    var since by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val wait = waitWords(since)
    val words = when (wait) {
        Wait.QUIET -> ""
        Wait.ASKING -> "Asking $name"
        Wait.SLOW, Wait.LONG -> if (isFirst) "$name is slow to answer.\nA server that sleeps can take half a minute." else "$name is slow to answer."
    }
    // Where it says later that nothing came, so that the words don't jump.
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (isFirst) 32.dp else 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        Text(words, if (isFirst) Type.body else Type.small, light.soft, Modifier.widthIn(max = 400.dp).heightIn(min = 20.dp).semantics { liveRegion = LiveRegionMode.Polite }, align = TextAlign.Center)
        if (wait == Wait.LONG) {
            val wide = Modifier.widthIn(max = 400.dp).fillMaxWidth()
            Button("Try again", Modifier.padding(top = 12.dp).then(wide), kind = ButtonKind.QUIET) {
                since = SystemClock.elapsedRealtime()
                onAgain()
            }
            if (isFirst && onAddress != null) Button("Change the address", wide, kind = ButtonKind.QUIET, onClick = onAddress)
        }
    }
}

@Composable
private fun OfferRow(graph: Graph, card: SeriesCard, does: String = "Open", onClick: () -> Unit, onDownload: () -> Unit = onClick) =
    SeriesRow(graph.pictures.picture(card.cover), whole = false, card.title, listOfNotNull(card.chapterCount?.let { chapterWords(it, card.finished) }), does, onClick) {
        RoundButton(Icons.download, "${if (does == "Open") "Download" else does} ${card.title}", Modifier.sameAsAround(), onClick = if (does == "Open") onDownload else onClick)
    }

/** For a button that does the same as the row or the card around it. A finger can hit it, and nobody who listens or has a keyboard stops there twice. */
internal fun Modifier.sameAsAround(): Modifier = focusProperties { canFocus = false }.semantics { hideFromAccessibility() }

@Composable
private fun OwnRow(graph: Graph, row: SeriesRow, finished: Boolean?, onClick: () -> Unit) {
    val covers = graph.library.covers
    SeriesRow(covers.picture(covers.cover(row.series.id), row.series.cover), whole = !row.mayCrop, row.series.title, listOf("In your library", chapterWords(row.total, finished) + if (row.ready > 0) ", ${row.ready} ready to read" else ""), "Open", onClick) {
        Box(Modifier.size(48.dp), Alignment.Center) { Icon(Icons.right, color = light.soft) }
    }
}

@Composable
private fun SeriesRow(cover: ImageBitmap?, whole: Boolean, title: String, lines: List<String>, does: String, onClick: () -> Unit, end: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = does, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Box(contentAlignment = Alignment.Center) {
            Cover(cover, "", Modifier.width(56.dp).aspectRatio(2 / 3f), whole = whole)
            if (cover == null) Icon(Icons.book, color = light.soft)
        }
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(title, Type.name, lines = 2, isName = true)
            for (line in lines) Text(line, Type.small, light.soft, lines = 2)
        }
        end()
    }
}
