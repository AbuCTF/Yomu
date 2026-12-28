package io.github.abuctf.yomu.search

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.library.AddSheet
import io.github.abuctf.yomu.library.IconRow
import io.github.abuctf.yomu.library.rememberAdd
import io.github.abuctf.yomu.look.BigText
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.look.Group
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LinkRow
import io.github.abuctf.yomu.look.LocalSide
import io.github.abuctf.yomu.look.LookAt
import io.github.abuctf.yomu.look.Pictured
import io.github.abuctf.yomu.look.Poster
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.SideCard
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.Wait
import io.github.abuctf.yomu.look.edge
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.gap
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.listEnd
import io.github.abuctf.yomu.look.now
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.look.upTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import yomu.source.Permission
import yomu.source.Problem
import yomu.source.SeriesCard
import yomu.source.SeriesKey
import yomu.sources.search.Failed
import yomu.sources.search.KnownTitle
import yomu.sources.search.Place
import yomu.sources.search.SearchState
import yomu.sources.shelf.ShelfItem

/** What the list shows for [words]. So many better ones are [waiting] until nobody's finger is on it any more, and so many are [hidden] because they are for adults. If nobody knew of those before the list stood still, they are [late]. */
private class Page(val words: String, val rows: List<Hit>, val waiting: Int, val isGuess: Boolean, val hidden: Int, val late: Int)

/**
 * One search over everything: the library, the servers, the free comics, and the names of what is published elsewhere. With
 * [besideDiscover] that is the screen it came from or goes back to. There the field already stands at the same place.
 */
@Composable
fun SearchScreen(
    graph: Graph, onSeries: (Long) -> Unit, onServer: (String?) -> Unit, onSource: (String) -> Unit, onComic: (SeriesKey) -> Unit, onComics: () -> Unit, onCatalog: () -> Unit, onKnown: (String) -> Unit, onStorage: () -> Unit, onBack: () -> Unit,
    onNotice: (Notice) -> Unit, besideDiscover: Boolean = false,
) {
    val finder = graph.finder
    // What is typed stands here at once, and the search has it from here. If the field had to wait for that, a slow phone would lose letters.
    var text by remember { mutableStateOf(fieldOf(finder.words.value)) }
    val state by finder.state.collectAsStateWithLifecycle()
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val shelf by graph.known.comics.collectAsStateWithLifecycle()
    val origins by graph.known.origins.collectAsStateWithLifecycle()
    val servers = remember { graph.downloads.sources.servers }.collectAsStateWithLifecycle(null).value
    val open by graph.downloads.sources.opened.collectAsStateWithLifecycle()
    val connection by graph.downloads.connection.collectAsStateWithLifecycle()
    val focus = LocalFocusManager.current
    val field = remember { FocusRequester() }
    val list = rememberLazyGridState()
    val free = freeComics(graph)
    val known = if (free == null) emptyList() else graph.shelf.elsewhere.collectAsStateWithLifecycle().value
    val typed = text.text.trim()
    // Null for as long as nobody knows what is on this phone. That isn't the same as nothing.
    LaunchedEffect(graph) { graph.lists.begin() }
    val lists by graph.lists.state.collectAsStateWithLifecycle()
    // Not anew with every page of them that comes while somebody types.
    val partners = remember(typed.isEmpty(), lists == null) { lists }
    val home = remember(shelf, origins, free, known, partners, prefs.showsMature) { shelf?.let { rows -> origins?.let { from -> free?.let { lazy { AtHome(rows, from, it, known, partners, prefs.showsMature, graph.lists::cover) } } } } }
    // The first search in thousands of titles has more to do than the others, so that is done while somebody still types.
    LaunchedEffect(partners) { withContext(Dispatchers.Default) { partners?.prepare() } }
    var isFrozen by remember(typed) { mutableStateOf(false) }
    val page by produceState<Page?>(null, typed, home, state, isFrozen) {
        val before = value?.takeIf { it.words == typed }
        fun made(answers: Answers): Page {
            val (rows, waiting) = settle(before?.rows.orEmpty().filter { it.id !in answers.gone }, answers.hits, isFrozen) { it.id }
            // The line about them would push what is below it away. So one that comes later is at the end, where nothing else comes any more.
            val hidden = before?.hidden?.takeIf { isFrozen && before.rows.isNotEmpty() }
            return Page(typed, rows, waiting, answers.isGuess, hidden ?: answers.hidden, if (hidden == 0 && state?.words == typed && state?.done == true) answers.hidden else 0)
        }
        if (typed.isEmpty()) value = null
        else if (home != null) coroutineScope {
            val all = async(Dispatchers.Default) { home.value.answers(typed, state) }
            // On a slow phone, what is in the library doesn't wait for what the partners have. But whoever comes back to a place further down would lose it in a shorter list.
            if (before == null && list.firstVisibleItemIndex == 0) withContext(Dispatchers.Default) {
                if (withTimeoutOrNull(SLOW) { all.join() } == null) home.value.answers(typed, state, withLists = false).takeIf { it.hits.isNotEmpty() } else null
            }?.let { value = made(it) }
            // Written here, where it ends as soon as somebody types on. Or an old answer could come after a new one.
            value = made(all.await())
        }
    }
    val hasRows = page?.let { it.words == typed && it.rows.isNotEmpty() } == true
    val answered = state?.takeIf { it.words == typed }
    val asked = answered?.asking.orEmpty().filter { it.source != null || prefs.lookup }.map { it.name }.distinct()
    val line = askedLine(page, asked, isOffline = !connection.online)
    LaunchedEffect(typed, hasRows, isFrozen) {
        // Long enough to see what is there, and to reach for it.
        if (hasRows && !isFrozen) delay(2000)
        if (hasRows) isFrozen = true
    }
    // Who was silent without internet, or while the phone was away from home, may answer now.
    LaunchedEffect(graph) {
        graph.downloads.connection.map { it.online to it.wifi }.distinctUntilChanged().drop(1).collect { (isOnline) ->
            if (isOnline && finder.words.value.isNotBlank() && finder.state.value?.failed?.any { it.problem == null } == true) finder.again()
        }
    }
    val add = rememberAdd(graph, onSeries, onNotice)
    var adding by remember { mutableStateOf(false) }
    LaunchedEffect(graph) {
        // Whoever comes back from one of the results wants to see the others, and not the keyboard.
        if (finder.words.value.isEmpty()) field.requestFocus()
        graph.downloads.start()
    }
    // Who scrolls wants to see more, and the keyboard hides half of it.
    LaunchedEffect(list) { list.interactionSource.interactions.collect { if (it is DragInteraction.Start) focus.clearFocus() } }
    fun leave() {
        finder.type("")
        onBack()
    }
    BackHandler { leave() }
    fun look(source: String) {
        finder.forgetShelf()
        onSource(source)
    }

    // Between Discover and here, only what is around the field changes. With any other screen, this one comes and goes as a whole.
    val pane = LocalNavAnimatedContentScope.current.transition
    var wasHere by rememberSaveable { mutableStateOf(false) }
    val isThere = remember { besideDiscover && !wasHere }
    LaunchedEffect(Unit) { wasHere = true }
    val around by pane.animateFloat({ if (targetState == EnterExitState.Visible) tween(130, delayMillis = 70) else tween(70) }, "around the field") {
        if (it == EnterExitState.PreEnter && isThere || it == EnterExitState.PostExit && besideDiscover) 0f else 1f
    }
    val stays by pane.animateFloat({ tween(60, delayMillis = 140) }, "the field") { if (it == EnterExitState.PostExit && besideDiscover) 0f else 1f }
    // What is written in it is gone before. Or two words would stand on each other, while the field on Discover comes up below this one.
    val written by pane.animateFloat({ tween(70) }, "what is in the field") { if (it == EnterExitState.PostExit && besideDiscover) 0f else 1f }

    val safe = safeArea()
    val side = LocalLayoutDirection.current
    Column(Modifier.fillMaxSize().semantics { paneTitle = "Search" }.padding(start = safe.calculateStartPadding(side), end = safe.calculateEndPadding(side), top = safe.calculateTopPadding())) {
        // The best answer is at the top, wherever somebody was before.
        Box(Modifier.graphicsLayer { alpha = stays }.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp), Alignment.Center) {
            SearchField(text, {
                val isOther = it.text != text.text
                text = it
                if (isOther) {
                    finder.type(it.text)
                    list.requestScrollToItem(0)
                }
            }, ::leave, Modifier.focusRequester(field), wasPill = isThere, written = { written }) {
                focus.clearFocus()
                finder.go()
            }
        }
        Box(
            Modifier.graphicsLayer { alpha = around }.fillMaxSize().pointerInput(typed) {
                awaitPointerEventScope { while (true) if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) isFrozen = true }
            },
            Alignment.TopCenter,
        ) {
            val now = page
            // Rows of a few words, as wide as a tablet, would have their signs far away from them.
            val aside = if (now == null) sides(most = 600.dp, least = edge()) else edge()
            // For the moment that the first answer takes. A list without anything would forget how far it was scrolled.
            if (typed.isEmpty() || now != null) LazyVerticalGrid(
                // Two beside each other need so much that a number of chapters fits on its line.
                GridCells.Fixed(if (LocalWindowInfo.current.containerDpSize.width >= 700.dp) 2 else 1), Modifier.fillMaxSize().edges(list, top = true), list,
                PaddingValues(start = aside, end = aside, bottom = listEnd()),
                horizontalArrangement = Arrangement.spacedBy(gap()), verticalArrangement = Arrangement.spacedBy(gap()),
            ) {
                if (now != null) results(
                    graph, now, answered, line, isOffline = !connection.online, prefs.lookup, free.orEmpty(), onSeries, onServer, onComic, onOpenKnown = {
                        finder.remember()
                        onKnown(it)
                    }, onAdd = { adding = true }, onMature = {
                        graph.settings.change { it.copy(showsMature = true) }
                        // They belong between the others, and somebody has just asked for that.
                        isFrozen = false
                    },
                ) else if (free != null && servers != null) { // Not before all is there. What comes later would push what is already shown out of sight.
                    val opened = prefs.titles.mapNotNull { id -> known.firstOrNull { it.id == id } }
                    if (prefs.searches.isNotEmpty() || opened.isNotEmpty()) {
                        line("recent") { Section("Recent", top = 12.dp, bottom = 4.dp, side = 0.dp) }
                        items(opened, key = { "t ${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { title -> OpenedRow(graph, title) { onKnown(title.id) } }
                        items(prefs.searches, key = { "s $it" }, span = { GridItemSpan(maxLineSpan) }) { old ->
                            RecentRow(onClick = {
                                focus.clearFocus()
                                text = fieldOf(old)
                                finder.go(old)
                                list.requestScrollToItem(0)
                            }) {
                                Box(Modifier.width(40.dp), Alignment.Center) { Icon(Icons.clock, color = light.soft) }
                                Text(old, modifier = Modifier.weight(1f), lines = 1)
                                IconButton(Icons.close, "Forget $old", color = light.soft) { finder.forget(old) }
                            }
                        }
                    }
                    // Said before the first search. Later it is at the end.
                    val isNew = prefs.searches.isEmpty()
                    if (isNew) line("asks") { Asks(graph, prefs.lookup, servers.isNotEmpty(), Modifier.padding(top = 8.dp)) }
                    if (servers.isNotEmpty()) line("look") { Section("Your servers", top = 24.dp, bottom = 4.dp, side = 0.dp) }
                    items(servers, key = { "v ${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { server ->
                        // Right after the start nobody has looked yet, and then nothing is wrong with it.
                        val isOpen = open?.contains(server.id) != false
                        Box(Modifier.clip(Shapes.card).background(light.card)) { IconRow(Icons.server, server.name, if (isOpen) "${server.kind.label}, ${server.host}" else "Sign in again", ground = light.button, needsYou = !isOpen) { if (isOpen) look(server.id) else onServer(server.id) } }
                    }
                    line("browse") { Section("Browse", top = 24.dp, bottom = 4.dp, side = 0.dp) }
                    // As far in as the servers above it.
                    line("all") { CompositionLocalProvider(LocalSide provides 16.dp) { Group {
                        if (free.isNotEmpty()) LinkRow("See all ${free.size} comics", onClick = onComics)
                        LinkRow("Filter and sort partner comics", onClick = onCatalog)
                    } } }
                    if (!isNew) line("asks") { Asks(graph, prefs.lookup, servers.isNotEmpty(), Modifier.padding(top = 16.dp)) }
                }
            }
            val waiting = now?.takeIf { it.words == typed }?.waiting ?: 0
            // In the room of the line, between the field and the first card, so that nothing moves for it.
            if (waiting > 0) WaitingPill(closerWords(waiting), Modifier.offset(y = (-8).dp)) {
                isFrozen = false
                list.requestScrollToItem(0)
            }
            Spoken(if (now == null || now.words != typed) "" else spoken(now, answered, line, isAsking = asked.isNotEmpty(), isOffline = !connection.online))
        }
    }
    ChosenSheet(graph, onSeries, onServer, onStorage, onNotice)
    AddSheet(add, onServer = { onServer(null) }, isOpen = adding) { adding = false }
}

/** Over all columns. */
private fun LazyGridScope.line(key: String, content: @Composable LazyGridItemScope.() -> Unit) = item(key, span = { GridItemSpan(maxLineSpan) }, content = content)

/** Who gets to see what is typed here. Said before the first search, and where the search is. */
@Composable
private fun Asks(graph: Graph, on: Boolean, hasServers: Boolean, modifier: Modifier) {
    Column(modifier.widthIn(max = 560.dp)) {
        val name = graph.finder.lookupName
        Text(
            if (on) "Yomu looks ${if (hasServers) "on your servers and " else ""}in its comics. What you type also goes to $name, which knows the other names of a title and where it is published."
            else "Yomu looks ${if (hasServers) "on your servers, " else ""}in its comics and in its own list of well-known titles. $name isn’t asked.",
            Type.small, light.soft,
        )
        // Only words, and they begin where those above them do. With a ground it would be the heaviest thing on the screen before anybody has searched.
        Box(Modifier.offset(x = (-12).dp).heightIn(min = 48.dp).clip(Shapes.round).clickable(role = Role.Button) { graph.settings.change { it.copy(lookup = !on) } }.padding(horizontal = 12.dp), Alignment.Center) { Text(if (on) "Don’t ask $name" else "Ask $name too", Type.chip) }
    }
}

/** With the cursor at its end. */
private fun fieldOf(words: String) = TextFieldValue(words, TextRange(words.length))

/** Its sign and its words stand where they do in the one on Discover. If it [wasPill], that one has just become this one. [written] is how much can be seen of what that one doesn't have. */
@Composable
private fun SearchField(words: TextFieldValue, onWords: (TextFieldValue) -> Unit, onBack: () -> Unit, modifier: Modifier, wasPill: Boolean, written: () -> Float, onGo: () -> Unit) {
    val turned = remember { Animatable(if (wasPill) 0f else 1f) }
    LaunchedEffect(turned) { turned.animateTo(1f, tween(120)) }
    Row(Modifier.widthIn(max = 400.dp).clip(Shapes.round).background(light.button).heightIn(min = 52.dp).padding(start = 6.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(contentAlignment = Alignment.Center) {
            IconButton(Icons.back, "Back", Modifier.graphicsLayer { alpha = turned.value * written() }, onClick = onBack)
            if (wasPill) Icon(Icons.search, modifier = Modifier.graphicsLayer { alpha = 1 - turned.value })
        }
        BasicTextField(
            words, { onWords(it.copy(it.text.take(Finder.MOST))) }, modifier.weight(1f).graphicsLayer { alpha = if (words.text.isEmpty()) 1f else written() }.semantics { contentDescription = "Search for a title" }, textStyle = Type.body.now().copy(color = light.text), singleLine = true, cursorBrush = SolidColor(light.lamp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions { onGo() },
        ) { field ->
            // All of it can be hit, not only the letters.
            Box(Modifier.heightIn(min = 52.dp), Alignment.CenterStart) {
                // Beside the cursor, and not below it or against it.
                if (words.text.isEmpty()) Text("Search for a title", color = light.soft, modifier = Modifier.padding(start = 4.dp).clearAndSetSemantics {}, lines = 1)
                field()
            }
        }
        if (words.text.isNotEmpty()) IconButton(Icons.close, "Clear", Modifier.graphicsLayer { alpha = written() }) { onWords(TextFieldValue()) }
    }
}

/** What somebody was at before. Its words begin at the edge, and the sign in the button at its end reaches the other one. */
@Composable
private fun RecentRow(onClick: () -> Unit, high: Dp = 48.dp, content: @Composable RowScope.() -> Unit) = Row(
    Modifier.toTheSides(12.dp).clip(Shapes.card).clickable(role = Role.Button, onClick = onClick).heightIn(min = high).padding(start = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically, content,
)

/** Lets a row begin and end this much further out than its list does. */
private fun Modifier.toTheSides(edge: Dp): Modifier = layout { measurable, constraints ->
    val wide = constraints.maxWidth + (edge * 2).roundToPx()
    val row = measurable.measure(constraints.copy(minWidth = wide, maxWidth = wide))
    layout(constraints.maxWidth, row.height) { row.placeRelative(-edge.roundToPx(), 0) }
}

/** The name of a part of the page. */
@Composable
internal fun Section(title: String, top: Dp = 32.dp, bottom: Dp = 12.dp, side: Dp = edge()) =
    Heading(title, modifier = Modifier.padding(start = side, end = side, top = top, bottom = bottom))

private fun LazyGridScope.results(
    graph: Graph, page: Page, state: SearchState?, above: String, isOffline: Boolean, asks: Boolean, free: List<ShelfItem>, onSeries: (Long) -> Unit, onServer: (String?) -> Unit, onComic: (SeriesKey) -> Unit, onOpenKnown: (String) -> Unit, onAdd: () -> Unit, onMature: () -> Unit,
) {
    fun choose(cards: List<SeriesCard>) {
        graph.finder.remember()
        graph.finder.choose(cards.first(), cards)
    }
    // Without internet nobody could answer, and the line says so.
    val failed = if (isOffline) emptyList() else state?.failed.orEmpty()
    // Always there, so that nothing below it moves.
    line("line") { Text(above, Type.small, light.soft, Modifier.padding(top = 7.dp, bottom = 5.dp).heightIn(min = 20.dp), lines = 2) }
    val (cards, official) = page.rows.partition { it !is Hit.Official }
    items(cards, key = { it.id }) { hit ->
        when (hit) {
            is Hit.Own -> OwnCard(graph, hit) { onSeries(hit.row.series.id) }
            // One that Yomu knows from the start has a page about it, with its license. Whoever has more than one place for it is asked for one, but without internet none of them can say anything.
            is Hit.Free -> FreeCard(graph, hit, onOpen = {
                if (hit.cards.size > 1 && !isOffline) choose(hit.cards) else {
                    graph.finder.remember()
                    onComic(hit.item.key)
                }
            }) { choose(hit.cards) }
            // Whoever has the most of it comes first. The card opens its page, and the button lets somebody choose a source or download.
            is Hit.Served -> {
                val places = hit.found.places.sortedByDescending { it.card.chapterCount ?: 0 }
                ServerCard(graph, places, onOpen = { onComic(places.first().card.key) }) { choose(it) }
            }
            is Hit.Official -> {}
        }
    }
    val hidden: @Composable (Int) -> Unit = { count ->
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
            Text(hiddenWords(count), Type.small, light.soft, align = TextAlign.Center)
            Button("Show comics for adults", kind = ButtonKind.QUIET, height = 48.dp, onClick = onMature)
        }
    }
    // Before what is only published elsewhere, because this can be read here.
    if (page.hidden > 0 && page.rows.isNotEmpty()) line("hidden") { hidden(page.hidden) }
    val (nowhere, there) = official.filterIsInstance<Hit.Official>().partition { it.isNowhere }
    if (there.isNotEmpty()) {
        line("elsewhere") { Section("On their official sites", top = if (cards.isEmpty()) 0.dp else 24.dp, bottom = 4.dp, side = 0.dp) }
        items(there, key = { it.id }, span = { GridItemSpan(if (it.hasPage) 1 else maxLineSpan) }) { hit ->
            if (hit.hasPage) Poster(hit.title.title, hit.title.placesFor(LocalConfiguration.current.locales[0].language).firstOrNull()?.name, Modifier.fillMaxWidth().height(148.dp)) { onOpenKnown(hit.id) }
            else ElsewhereRow(hit.title)
        }
    }
    if (nowhere.isNotEmpty()) line("nowhere") {
        // With nothing above it, it is the answer.
        if (nowhere.size < page.rows.size) Text(nowhereWords(nowhere), Type.small, light.soft, Modifier.padding(top = 8.dp))
        else Text(nowhereWords(nowhere), Type.body, light.text, Modifier.fillMaxWidth().padding(top = 16.dp), align = TextAlign.Center)
    }
    if (page.rows.isEmpty() && state?.done == true) when {
        state.isShort -> line("short") { Text(SHORT, color = light.soft) }
        else -> {
            line("none") {
                Column(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    val silent = failed.silent()
                    val (none, why) = noneWords(state.words, silent, isOffline)
                    BigText(none, Modifier.widthIn(max = 560.dp), headline(), line = 0.9f)
                    Text(why, Type.body, light.soft, Modifier.padding(horizontal = 8.dp).padding(top = 12.dp), align = TextAlign.Center)
                    val button = Modifier.padding(top = 20.dp).widthIn(max = 400.dp).fillMaxWidth()
                    if (silent?.needsSignIn == true && !isOffline) Button("Sign in", button) { onServer(silent.source) }
                    else if (silent != null && !isOffline) Button("Try again", button, onClick = graph.finder::again)
                    else Button("Add your own comics", button, onClick = onAdd)
                }
            }
            val partners = free.filter { it.series.rights.permission == Permission.CREATOR_SAYS_YES }
            val some = firstOf(partners.ifEmpty { free })
            if (page.hidden > 0) line("hidden") { hidden(page.hidden) }
            if (some.isNotEmpty()) line("free") {
                Column {
                    Section(if (partners.isNotEmpty()) "From our partners" else "Free to read in Yomu", side = 0.dp)
                    val onPhone = comicsOnPhone(graph)
                    LazyRow(Modifier.toTheSides(edge()), contentPadding = PaddingValues(horizontal = edge()), horizontalArrangement = Arrangement.spacedBy(gap())) {
                        items(some, key = { "${it.key.source} ${it.key.series}" }) { item -> ComicCard(graph, item, onPhone[item.key], Modifier.size(144.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.3f), 212.dp), onOpen = onComic) }
                    }
                }
            }
        }
    }
    else items(failed, key = { "x ${it.source}" }, span = { GridItemSpan(maxLineSpan) }) { one -> FailedRow(one, hasLinks = one.source == null && official.isNotEmpty(), onSignIn = { onServer(one.source) }, onRetry = graph.finder::again) }
    state?.credit?.takeIf { asks && it.isNotEmpty() && official.any { hit -> hit.isCredited } }?.let { credit -> line("credit") { Text(credit, Type.tiny, light.soft, Modifier.padding(vertical = 8.dp)) } }
    if (page.late > 0) line("late") { hidden(page.late) }
}

/** What stands above the answers: who is asked right now, or how good they are. */
@Composable
private fun askedLine(page: Page?, asked: List<String>, isOffline: Boolean): String {
    var wait by remember { mutableStateOf(Wait.QUIET) }
    var saidAt by remember { mutableLongStateOf(0) }
    var names by remember { mutableStateOf(asked) }
    LaunchedEffect(asked) { if (asked.isNotEmpty()) names = asked }
    LaunchedEffect(page?.words, asked.isEmpty()) {
        // Once it is there, it stays long enough to be read.
        if (wait != Wait.QUIET) delay(500 - (SystemClock.elapsedRealtime() - saidAt))
        wait = Wait.QUIET
        if (asked.isEmpty()) return@LaunchedEffect
        // Most of them answer before anybody could read this.
        delay(Wait.ASKING.from)
        wait = Wait.ASKING
        saidAt = SystemClock.elapsedRealtime()
        delay(Wait.SLOW.from - Wait.ASKING.from)
        wait = Wait.SLOW
    }
    return when {
        page == null || page.waiting > 0 -> ""
        isOffline -> "No internet. From your phone and Yomu’s own list."
        wait == Wait.ASKING -> "Asking ${names.inWords()}"
        wait == Wait.SLOW -> "${names.inWords()} ${if (names.size == 1) "is" else "are"} slow to answer."
        page.isGuess -> "Close to “${page.words}”"
        else -> ""
    }
}

/** For a screen reader: what has come of the search, in one sentence. Only when it has stayed the same for a moment, and so not after every letter. */
@Composable
private fun Spoken(words: String) {
    var said by remember(words) { mutableStateOf("") }
    LaunchedEffect(words) {
        delay(1_000)
        said = words
    }
    Box(Modifier.size(1.dp).semantics {
        liveRegion = LiveRegionMode.Polite
        contentDescription = said
    })
}

/** What [page] shows, for [Spoken]. As long as somebody is asked, that is only the [line] about them, and nothing before there is one. */
private fun spoken(page: Page, state: SearchState?, line: String, isAsking: Boolean, isOffline: Boolean): String {
    val silent = if (isOffline) null else state?.failed.orEmpty().silent()
    return when {
        page.waiting > 0 -> closerWords(page.waiting)
        state?.done != true -> if (isAsking) line else ""
        page.rows.isNotEmpty() -> listOf(page.rows.count { !it.isNowhere }.let { if (it > 0) "${countWords(it, "comic")} found" else nowhereWords(page.rows).removeSuffix(".") }, line, silent?.sentence().orEmpty()).filter { it.isNotEmpty() }.joinToString(". ")
        state.isShort -> SHORT
        else -> (noneWords(state.words, silent, isOffline).toList() + listOfNotNull(hiddenWords(page.hidden).takeIf { page.hidden > 0 })).joinToString(". ")
    }
}

/** The service can know a title, but no place that has it. */
private val Hit.isNowhere get() = this is Hit.Official && !hasPage && title.places.isEmpty()

private fun nowhereWords(some: List<Hit>): String {
    val names = some.filterIsInstance<Hit.Official>().map { it.title.title }
    return "No official site found for ${(if (names.size > 3) names.take(3) + "${names.size - 3} more" else names).inWords()}."
}

private fun hiddenWords(count: Int) = if (count == 1) "1 comic for adults isn’t shown." else "$count comics for adults aren’t shown."

private fun closerWords(count: Int) = "$count closer ${if (count == 1) "match" else "matches"}"

private val SearchState.isShort get() = words.codePointCount(0, words.length) < 2
private const val SHORT = "Type at least two letters"

/** In milliseconds. Whoever types doesn't notice that much. */
private const val SLOW = 150L

/** Who matters most of those who didn't answer. */
private fun List<Failed>.silent() = firstOrNull { it.source != null } ?: firstOrNull()

/** What stands there if nothing was found, and why. Somebody who didn't answer may have it. */
private fun noneWords(words: String, silent: Failed?, isOffline: Boolean) = when {
    isOffline -> "Nothing so far" to "Yomu looks everywhere else as soon as you’re online."
    silent != null -> "Nothing so far" to silent.sentence()
    else -> "No match for “$words”" to "Try fewer words, or add comics you already have."
}

internal fun List<String>.inWords() = if (size < 2) joinToString() else "${dropLast(1).joinToString(", ")} and ${last()}"

@Composable
private fun Get(title: String, modifier: Modifier = Modifier, onClick: () -> Unit) = RoundButton(Icons.download, "Download $title", modifier, onClick = onClick)

/** One of the comics that Yomu knows from the start. */
@Composable
private fun FreeCard(graph: Graph, hit: Hit.Free, onOpen: () -> Unit, onGet: () -> Unit) {
    val item = hit.item
    SideCard(
        item.title, listOfNotNull(item.series.authors.joinToString(", ").ifEmpty { null }, item.amount().ifEmpty { null }, if (hit.places.isEmpty()) null else "On ${hit.places.inWords()}"), colorsOf(graph, item), shelfArtAside(graph, item),
        corner = { Get(item.title, onClick = onGet) }, spoken = "not on this phone", onClick = onOpen,
    )
}

/** A cover has its title at the top. So what doesn't fit goes at the lower edge and at the end, where it melts anyway. */
@Composable
private fun shelfArtAside(graph: Graph, item: ShelfItem): Pictured? = graph.shelfPictures.pictured(if (item.hasScene) item.scene else item.cover?.copy(focusX = 0f, focusY = 0f), whole = !item.mayCrop)

/** One that only a server has. Nobody knows who made it, so it says whose server that is. */
@Composable
private fun ServerCard(graph: Graph, places: List<Place>, onOpen: () -> Unit, onChoose: (List<SeriesCard>) -> Unit) {
    val card = places.first().card
    val cover = card.cover
    val sight = graph.pictures.sight(cover)
    val colors by produceState(cover?.let(graph.pictures::knownLight), card.key) { if (cover != null && value == null) value = graph.pictures.light(cover) }
    val choose = { onChoose(places.map { it.card }) }
    SideCard(
        card.title, listOfNotNull("On ${places.map { it.sourceName }.distinct().inWords()}", card.chapterCount?.let { chapterWords(it, card.finished) }), colors ?: ComicLight.of(card.title),
        if (sight.isMissing) null else Pictured(sight.picture, LookAt(x = 0f)), corner = { Get(card.title, Modifier.sameAsAround(), choose) }, spoken = "not on this phone", does = "Open", onClick = onOpen,
    )
}

@Composable
private fun OwnCard(graph: Graph, hit: Hit.Own, onClick: () -> Unit) {
    val row = hit.row
    val covers = graph.library.covers
    val cover = covers.picture(covers.cover(row.series.id), row.series.cover)
    val art = if (hit.comic != null) shelfArtAside(graph, hit.comic) else cover?.let { Pictured(it, LookAt(x = 0f), whole = !row.mayCrop) }
    val lines = listOfNotNull("In your library", chapterWords(row.total, hit.finished), if (row.ready > 0) "${row.ready} ready to read" else null)
    SideCard(row.series.title, lines, if (hit.comic != null) colorsOf(graph, hit.comic) else row.series.light, art, onClick = onClick)
}

internal fun chapterWords(count: Int, finished: Boolean?) = countWords(count, "chapter") + when (finished) {
    true -> ", finished"
    false -> ", ongoing"
    null -> ""
}

private val Failed.needsSignIn get() = problem == Problem.SIGN_IN && source != null

private fun Failed.sentence() = when {
    needsSignIn -> "$name wants you to sign in."
    problem == null -> "$name didn’t answer."
    else -> "$name: ${message.removeSuffix(".")}."
}

/** One quiet line for a source that has nothing to say. What the others have is more important. With [hasLinks] nobody misses anything. */
@Composable
private fun FailedRow(failed: Failed, hasLinks: Boolean, onSignIn: () -> Unit, onRetry: () -> Unit) {
    val press = if (hasLinks) Modifier else Modifier.clickable(role = Role.Button, onClick = if (failed.needsSignIn) onSignIn else onRetry)
    Row(Modifier.fillMaxWidth().clip(Shapes.card).then(press).heightIn(min = 48.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Text(failed.sentence() + if (hasLinks) " Links come from Yomu’s own list." else "", Type.small, light.soft, Modifier.weight(1f, fill = false))
        if (!hasLinks) Text(if (failed.needsSignIn) "Sign in" else "Try again", Type.chip)
    }
}

/** A popular title that somebody went on to read at its publisher. */
@Composable
private fun OpenedRow(graph: Graph, title: KnownTitle, onClick: () -> Unit) {
    val context = LocalContext.current
    val place = title.placesFor(LocalConfiguration.current.locales[0].language).firstOrNull()
    val (ground, front) = ComicLight.tileOf(title.title)
    RecentRow(onClick, high = 56.dp) {
        // As on its poster, with only as much of the name as there is room for.
        Box(Modifier.size(40.dp).clip(Shapes.cover).background(Color(ground)).clearAndSetSemantics {}, Alignment.Center) { Text(title.title.take(1).uppercase(), Type.number.upTo(1f), Color(front), lines = 1) }
        Column(Modifier.weight(1f)) {
            Text(title.title, Type.name, lines = 1)
            if (place != null) Text("On ${place.name}", Type.small, light.soft, lines = 1)
        }
        if (place != null) IconButton(Icons.link, "Open ${title.title} on ${place.name}") {
            graph.finder.opened(title.id)
            context.openOfficial(place.url, Color(ground))
        }
    }
}

/** A title that only the service knows. There is no page about it, so its buttons lead straight to where it is published. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ElsewhereRow(title: KnownTitle) {
    val context = LocalContext.current
    val color = light.page
    Column(Modifier.fillMaxWidth().clip(Shapes.card).background(light.card).padding(16.dp), Arrangement.spacedBy(2.dp)) {
        Text(title.title, Type.name, lines = 2)
        title.original?.takeIf { it != title.title }?.let { Text(it, Type.small, light.soft, lines = 1) }
        if (title.mature) Text("Not for children", Type.small, light.soft)
        FlowRow(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
            for (place in title.placesFor(LocalConfiguration.current.locales[0].language)) Button(place.name, icon = Icons.link, kind = ButtonKind.QUIET, height = 48.dp, side = 18.dp) { context.openOfficial(place.url, color) }
        }
    }
}
