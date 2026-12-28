package io.github.abuctf.yomu.search

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.downloads.clockWords
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.library.wide
import io.github.abuctf.yomu.look.BigText
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Chip
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.Lit
import io.github.abuctf.yomu.look.LoneName
import io.github.abuctf.yomu.look.On
import io.github.abuctf.yomu.look.RoundButton
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.SheetTitle
import io.github.abuctf.yomu.look.SwitchRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.chosen
import io.github.abuctf.yomu.look.dims
import io.github.abuctf.yomu.look.edge
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.gap
import io.github.abuctf.yomu.look.grows
import io.github.abuctf.yomu.look.growsAlong
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.onChosen
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.press
import io.github.abuctf.yomu.look.whole
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import yomu.source.SeriesKey
import yomu.sources.catalog.Catalog
import yomu.sources.catalog.Entry
import yomu.sources.catalog.Found
import yomu.sources.catalog.Kind
import yomu.sources.catalog.Length
import yomu.sources.catalog.Order
import yomu.sources.catalog.Stand
import yomu.sources.catalog.Wanted
import yomu.sources.catalog.fitting
import yomu.sources.catalog.genres
import yomu.sources.open.PARTNERS
import yomu.sources.shelf.Picture

/** What the screen shows for [wanted]: these [rows] of [count] comics, and the [genres] that somebody can choose from. So many that belong between them are [waiting] until somebody is back at the top. */
@Immutable
internal class Wall(val wanted: Wanted, val rows: List<Found>, val count: Int, val genres: List<String>, val waiting: Int = 0)

/**
 * What of the [shown] rows can stay where it is, although [fit] is what there is now. One that somebody else turns out to have as well becomes that one.
 * And what has left the lists goes at once, and so does what they have only now found out to be for adults.
 */
internal fun staying(shown: List<Found>, fit: List<Found>, lists: Catalog.State, showsMature: Boolean): List<Found> {
    if (shown.isEmpty()) return shown
    val now = HashMap<SeriesKey, Found>()
    for (found in fit) for (one in found.all) now[one.key] = found
    return shown.mapNotNull { old -> now[old.entry.key] ?: old.takeIf { lists[it.entry.key]?.let { entry -> showsMature || !entry.mature } == true } }.distinctBy { it.entry.key }
}

/** The order and the two switches are the same everywhere, and stay in the settings. The rest is for this visit. */
private val WantedSaver = listSaver<Wanted, String>(
    save = { listOf(it.partners.joinToString("\n"), it.with.joinToString("\n"), it.without.joinToString("\n"), it.kinds.joinToString("\n") { kind -> kind.name }, it.finished?.toString().orEmpty(), it.length?.name.orEmpty()) },
    restore = { all ->
        fun some(i: Int) = all[i].split('\n').filterTo(LinkedHashSet()) { it.isNotEmpty() }
        Wanted(some(0), some(1), some(2), Kind.entries.filterTo(LinkedHashSet()) { it.name in some(3) }, all[4].toBooleanStrictOrNull(), Length.entries.firstOrNull { it.name == all[5] })
    },
)

/**
 * The comics of our partners, as somebody wants to see them: those of one [partner] or of all, with some genres and without others, and in an order.
 * It all comes from the lists on this phone, so it answers at once, and without internet too. [genre] is the one that somebody came for.
 */
@Composable
fun CatalogScreen(graph: Graph, partner: String?, genre: String?, onOpen: (SeriesKey) -> Unit, onSearch: () -> Unit, onBack: () -> Unit) {
    val lists = graph.lists
    DisposableEffect(lists) {
        val leave = lists.watch()
        onDispose { leave() }
    }
    val state by lists.state.collectAsStateWithLifecycle()
    val trouble by lists.trouble.collectAsStateWithLifecycle()
    val wantsAll by lists.wantsAll.collectAsStateWithLifecycle()
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val connection by graph.downloads.connection.collectAsStateWithLifecycle()
    val own = graph.known.owned.collectAsStateWithLifecycle().value
    val onPhone = comicsOnPhone(graph)
    var chosen by rememberSaveable(stateSaver = WantedSaver) { mutableStateOf(Wanted(partners = setOfNotNull(partner), with = setOfNotNull(genre))) }
    val wanted = chosen.copy(order = prefs.listOrder, hidesOwn = prefs.hidesOwn, showsMature = prefs.showsMature)
    val list = rememberLazyListState()
    fun change(to: Wanted) {
        chosen = to
        graph.settings.change { it.copy(listOrder = to.order, hidesOwn = to.hidesOwn, showsMature = to.showsMature) }
        list.requestScrollToItem(0)
    }
    var isChoosing by remember { mutableStateOf(false) }
    // The partner that somebody came for may be beside the screen.
    val cameFor = rememberCameFor()
    var wasShown by rememberSaveable { mutableStateOf(partner == null) }
    // While the lists come, better ones can belong further up. Below a finger nothing moves for them.
    var isHeld by remember { mutableStateOf(false) }
    val isFree by remember { derivedStateOf { !isHeld && list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 } }
    val isFar by remember { derivedStateOf { list.firstVisibleItemIndex > 0 } }
    val wall by produceState(remember { lists.walls[wanted] }, state, wanted, own, isFree) {
        val known = state ?: return@produceState
        val all = known.entries
        val mine = own ?: return@produceState
        val before = value?.takeIf { it.wanted == wanted }
        value = withContext(Dispatchers.Default) {
            val fit = all.fitting(wanted, mine)
            val (rows, waiting) = settle(staying(before?.rows.orEmpty(), fit, known, wanted.showsMature), fit, frozen = !isFree) { it.entry.key }
            Wall(wanted, rows, fit.size, all.filter { (wanted.partners.isEmpty() || it.key.source in wanted.partners) && (wanted.showsMature || !it.mature) }.genres().map { it.first }, waiting)
        }.also { lists.walls[wanted] = it }
    }
    val sites = state?.sites.orEmpty().filter { wanted.partners.isEmpty() || it.id in wanted.partners }
    val isOffline = !connection.online
    val now = wall
    // A list with nothing in it yet would forget how far down somebody was.
    if (now == null && list.firstVisibleItemIndex > 0) return Box(Modifier.fillMaxSize().page())
    val across = LocalWindowInfo.current.containerDpSize.width.let { if (it >= 840.dp) 6 else if (it >= 600.dp) 5 else if (LocalDensity.current.fontScale >= 1.3f) 2 else 3 }
    // On its side a phone has more of them in a row. What somebody was looking at is further up then, and where it was when they turn it back.
    var was by rememberSaveable { mutableIntStateOf(across) }
    var first by rememberSaveable { mutableIntStateOf(0) }
    var turnedTo by rememberSaveable { mutableIntStateOf(0) }
    if (was != across) SideEffect {
        if (list.firstVisibleItemIndex > 0) {
            // Of the first row there may only be the room below it.
            val isWhereItWas = list.firstVisibleItemIndex == turnedTo && list.firstVisibleItemScrollOffset == 0
            if (!isWhereItWas) first = ((list.layoutInfo.visibleItemsInfo.firstOrNull { it.index > 0 && it.offset + it.size / 2 > 0 }?.index ?: list.firstVisibleItemIndex) - 1) * was
            turnedTo = 1 + first / across
            list.requestScrollToItem(turnedTo)
        }
        was = across
    }
    val title = wanted.with.singleOrNull()?.takeIf { it == genre } ?: state?.sites?.singleOrNull { it.id in wanted.partners }?.name ?: "Partner comics"
    val held = Modifier.pointerInput(Unit) { awaitPointerEventScope { while (true) isHeld = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed } } }
    Box(held) { WallScreen(title, if (now == null) "" else if (now.count == 0) null else "${amount(now.count)}, ${orderWords(wanted.order)}", list, onBack, onSearch, chips = {
        Button(if (wanted.count == 0) "Filter" else "Filter, ${wanted.count} on", icon = Icons.sliders, kind = ButtonKind.QUIET, height = 48.dp, side = 18.dp) { isChoosing = true }
        Chip("All", wanted.partners.isEmpty()) { change(wanted.copy(partners = emptySet())) }
        for (site in state?.sites.orEmpty().sortedBy { PARTNERS.keys.indexOf(it.id) }) Chip(site.name, site.id in wanted.partners, if (site.id == partner) cameFor.place else Modifier) { change(wanted.copy(partners = setOf(site.id))) }
        // The partners come with the lists. Whoever comes back finds the row as they left it.
        if (!wasShown && state != null) LaunchedEffect(Unit) {
            cameFor.show()
            wasShown = true
        }
    }, below = {
        val on = filtersOf(wanted)
        // They begin where the chips above them do: at the edge of a phone, and in the middle of a tablet.
        if (on.isNotEmpty()) Row((if (isWide()) Modifier else Modifier.fillMaxWidth()).horizontalScroll(rememberScrollState()).padding(horizontal = edge()).padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
            for ((words, without) in on) TakeOff(words) { change(without) }
        }
        val status = if (state == null) null else listStatus(sites, trouble.keys, isOffline, isSparing = connection.metered && !wantsAll, needsGenres = wanted.with.isNotEmpty() || wanted.without.isNotEmpty())
        // It is above the covers, and they would move with it.
        val kept = remember { arrayOf(status) }
        if (!isHeld) kept[0] = status
        kept[0]?.let { (words, help) ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                Text(words, Type.small, light.soft, Modifier.widthIn(max = 400.dp), align = TextAlign.Center)
                if (help != null) Button(help.words, kind = ButtonKind.QUIET, height = 48.dp) { if (help == ListHelp.ALL) lists.getAll() else lists.again() }
            }
        }
    }, beside = {
        // Somebody who is far down in thousands of comics doesn't have to go back to the top for it.
        if (isFar) RoundButton(Icons.sliders, "Filter") { isChoosing = true }
    }, over = {
        val waiting = now?.waiting ?: 0
        if (isFar && waiting > 0) WaitingPill(if (waiting == 1) "1 more comic" else "${String.format(Locale.ENGLISH, "%,d", waiting)} more comics", Modifier.offset(y = (-4).dp)) { list.requestScrollToItem(0) }
    }) {
        items(now?.rows.orEmpty().chunked(across), key = { row -> row.first().entry.key.let { "${it.source} ${it.series}" } }) { row ->
            Row(Modifier.fillMaxWidth().padding(start = edge(), end = edge(), bottom = 8.dp), Arrangement.spacedBy(gap())) {
                for (found in row) key(found.entry.key) {
                    EntryCard(graph, found.entry, isOwn = own != null && found.all.any { it in own }, lineOf(found.entry, wanted.order), Modifier.weight(1f), if (across == 3) Type.nameSmall else Type.name, found.all.firstNotNullOfOrNull { onPhone[it.key] }, rows = false) {
                        // One that is here already opens as it is here, whoever else has more of it.
                        onOpen((found.all.firstOrNull { it.key in onPhone } ?: found.entry).key)
                    }
                }
                repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
        if (now != null && now.count == 0 && now.wanted == wanted) item(key = "none") {
            val isNone = sites.all { it.count == 0 }
            // Without anything yet, but with internet, the line above says how far it is.
            if (!isNone || isOffline) Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                // The screen has its title already, so this one is smaller.
                BigText(if (isNone) "Nothing here yet" else "Nothing fits", sizes = headline().drop(2), line = 0.9f)
                Text(if (isNone) "The lists of our partners come as soon as you’re online. After that they are on this phone." else "None of these comics is all of that at once.", color = light.soft, modifier = Modifier.padding(horizontal = 8.dp).padding(top = 12.dp), align = TextAlign.Center)
                if (!isNone) Button("Clear all filters", Modifier.padding(top = 20.dp).widthIn(max = 400.dp).fillMaxWidth()) { change(wanted.withoutFilters()) }
            }
        }
    } }
    Sheet(wanted.takeIf { isChoosing }, onGone = { isChoosing = false }) { FilterPage(it, now, ::change) { isChoosing = false } }
}

private fun Wanted.withoutFilters() = Wanted(partners, order = order)

internal fun amount(count: Int): String = if (count == 1) "1 comic" else "${String.format(Locale.ENGLISH, "%,d", count)} comics"

private fun orderWords(order: Order) = when (order) {
    Order.NEWEST -> "newest chapter first"
    Order.BEST -> "best rated first"
    Order.LONGEST -> "most chapters first"
    Order.NAME -> "from A to Z"
}

private val Order.label get() = when (this) {
    Order.NEWEST -> "Newest chapter"
    Order.BEST -> "Best rated"
    Order.LONGEST -> "Most chapters"
    Order.NAME -> "A to Z"
}

private val Kind.label get() = when (this) {
    Kind.MANHWA -> "Manhwa"
    Kind.MANHUA -> "Manhua"
    Kind.MANGA -> "Manga"
    Kind.COMIC -> "Comic"
}

private val Length.label get() = when (this) {
    Length.SHORT -> "Under 30"
    Length.MIDDLE -> "30 to 99"
    Length.LONG -> "100 or more"
}

/** Everything that is on, in a few words, and what is left without it. */
internal fun filtersOf(wanted: Wanted): List<Pair<String, Wanted>> = buildList {
    for (genre in wanted.with) add(genre to wanted.copy(with = wanted.with - genre))
    for (genre in wanted.without) add("No $genre" to wanted.copy(without = wanted.without - genre))
    for (kind in wanted.kinds) add(kind.label to wanted.copy(kinds = wanted.kinds - kind))
    wanted.finished?.let { add((if (it) "Finished" else "Ongoing") to wanted.copy(finished = null)) }
    wanted.length?.let { add("${it.label} chapters" to wanted.copy(length = null)) }
    if (wanted.hidesOwn) add("Not in my library" to wanted.copy(hidesOwn = false))
    if (wanted.showsMature) add("For adults too" to wanted.copy(showsMature = false))
}

/** What somebody can do about a list that isn't whole. */
internal enum class ListHelp(val words: String) { AGAIN("Try again"), ALL("Get all of it now") }

@Immutable
internal data class ListStatus(val words: String, val help: ListHelp? = null)

/** How much of the lists is here, for as long as that isn't all, or as nobody can say what is new. [trouble] are the ids of those that didn't answer the last time. */
internal fun listStatus(sites: List<Catalog.Site>, trouble: Set<String>, isOffline: Boolean, isSparing: Boolean, needsGenres: Boolean, now: Long = System.currentTimeMillis()): ListStatus? {
    fun names(some: List<Catalog.Site>) = some.map { it.name }.inWords()
    fun percent(some: List<Catalog.Site>, part: (Catalog.Site) -> Float) = (some.sumOf { part(it).toDouble() } / some.size * 100).toInt().coerceIn(1, 99)
    val missing = sites.filter { !it.isWhole }
    val isOne = missing.size == 1
    val hasSome = missing.any { it.count > 0 }
    val silent = missing.filter { it.id in trouble }
    val poor = if (needsGenres) sites.filter { it.genres < 1f } else emptyList()
    val quiet = poor.filter { it.id in trouble }
    val oldest = sites.mapNotNull { it.asOf }.minOrNull()
    return when {
        // The screen itself says that there is nothing yet.
        isOffline && missing.size == sites.size && !hasSome -> null
        isOffline && missing.isNotEmpty() -> ListStatus("Only a part of the ${if (isOne) "list" else "lists"} of ${names(missing)} is here. The rest comes as soon as you’re online.")
        isOffline && oldest != null -> ListStatus("No internet. This is from your phone, as it was ${asOfWords(oldest.toEpochMilli(), now)}.")
        silent.isNotEmpty() -> ListStatus("${names(silent)} didn’t answer, so ${if (silent.size == 1) "a part of its list is" else "parts of their lists are"} still missing.", ListHelp.AGAIN)
        isSparing && missing.isNotEmpty() && missing.all { it.count > 0 } -> ListStatus("To save mobile data, only the newest comics of ${names(missing)} are here.", ListHelp.ALL)
        missing.isNotEmpty() -> ListStatus("Getting the ${if (isOne) "list" else "lists"} of ${names(missing)}, ${percent(missing) { it.part }}% so far.${if (hasSome) " You can look around meanwhile." else ""}")
        quiet.isNotEmpty() -> ListStatus("${names(quiet)} didn’t answer, so some of ${if (quiet.size == 1) "its" else "their"} genres are still missing, and some comics can be missing here.", ListHelp.AGAIN)
        isSparing && poor.isNotEmpty() -> ListStatus("To save mobile data, not all genres of ${names(poor)} are here, and some comics can be missing.", ListHelp.ALL)
        poor.isNotEmpty() -> ListStatus("The genres of ${names(poor)} are still coming, ${percent(poor) { it.genres }}% so far. Until then some comics can be missing here.")
        else -> null
    }
}

/** "at 14:20", "yesterday", "on Tuesday", "on Dec 12, 2026". */
private fun asOfWords(at: Long, now: Long): String = dayWords(at, now) { "at ${clockWords(it)}" }.let { if (it == "yesterday" || it.startsWith("at ")) it else "on $it" }

/** What stands below the name of a comic says why it stands where it does. */
internal fun lineOf(entry: Entry, order: Order, now: Instant = Instant.now()): String {
    val chapters = entry.chapters?.let { countWords(it, "chapter") }
    return when (order) {
        Order.NEWEST -> entry.newest?.let { agoWords(it, now) } ?: chapters
        Order.BEST -> entry.rating?.let { "${String.format(Locale.ENGLISH, "%.1f", it)} of 10" } ?: "No rating"
        Order.LONGEST, Order.NAME -> chapters
    }.orEmpty()
}

/** When a chapter came: "Today", "3 days ago", "5 weeks ago", "March 2024". */
internal fun agoWords(at: Instant, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String {
    val day = at.atZone(zone).toLocalDate()
    return when (val days = ChronoUnit.DAYS.between(day, now.atZone(zone).toLocalDate())) {
        in Long.MIN_VALUE..0L -> "Today"
        1L -> "Yesterday"
        in 2L..13L -> "$days days ago"
        in 14L..69L -> "${days / 7} weeks ago"
        else -> DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH).format(day)
    }
}

/** Said of a comic that should go on, and hasn't for half a year. Null if nobody has to wonder. */
internal fun stoppedWords(newest: Instant?, stand: Stand?, finished: Boolean?, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String? {
    if (newest == null || finished == true || stand != null && stand != Stand.GOES_ON) return null
    val months = ChronoUnit.MONTHS.between(newest.atZone(zone), now.atZone(zone))
    if (months < 6) return null
    return "Nothing new for ${if (months < 24) "$months months" else "${months / 12} years"}, so it may have stopped"
}

/** A filter that is on. A tap takes it off. */
@Composable
private fun TakeOff(words: String, onClick: () -> Unit) = Row(
    Modifier.clip(Shapes.round).border(light.outline, light.line, Shapes.round).clickable(null, press(On.LINE), onClickLabel = "Take it off", role = Role.Button, onClick = onClick).heightIn(min = 48.dp).padding(start = 16.dp, end = 12.dp),
    Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
) {
    Text(words, Type.chip, lines = 1)
    Icon(Icons.close, size = 16.dp)
}

/** One of the partners' comics, with a [line] about it. [isReady] says whether one from the library can be read at once, and is null if only its name is the same. For [rows] see [NamedCover]. */
@Composable
internal fun EntryCard(graph: Graph, entry: Entry, isOwn: Boolean, line: String, modifier: Modifier, name: TextStyle = Type.name, isReady: Boolean? = null, rows: Boolean = true, onOpen: () -> Unit) =
    NamedCover(entry.title, if (isOwn) "In your library" else line, isReady, modifier, name, rows, saysWhere = !isOwn || isReady != null, onOpen = onOpen) { EntryCover(graph, entry, Modifier.fillMaxWidth(), it) }

/** Its cover, or its name on a color of its own while there is none. */
@Composable
private fun EntryCover(graph: Graph, entry: Entry, modifier: Modifier, touches: MutableInteractionSource) {
    val cover = remember(entry.key, entry.cover) { graph.lists.cover(entry)?.let(::Picture) }
    val colors = cover?.let { graph.pictures.knownLight(it.page) } ?: remember(entry.title) { ComicLight.of(entry.title) }
    Lit(colors) {
        val art = graph.pictures.pictured(cover)
        val picture = art?.picture
        Box(modifier.aspectRatio(2 / 3f).grows(entry.title, 12.dp, cover = true)) {
            if (picture == null) Box(Modifier.matchParentSize().clip(Shapes.cover).page().edge(Shapes.cover).indication(touches, press(On.PICTURE, Shapes.cover)))
            else Image(picture, null, Modifier.matchParentSize().indication(touches, press(On.PICTURE, Shapes.cover)).growsAlong().then(art.arriving).clip(Shapes.cover).dims().whole(picture, art.focus, ContentScale.Crop), alignment = art.focus, contentScale = ContentScale.Crop)
            if (art == null) LoneName(entry.title, Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 8.dp).clearAndSetSemantics {})
        }
    }
}

/** Everything that somebody can choose by. What is tapped counts at once, and the button only says what is left. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterPage(wanted: Wanted, wall: Wall?, onChange: (Wanted) -> Unit, onDone: () -> Unit) {
    val count = wall?.count
    // More of them can come while somebody reads them, and then none may move away from under a finger. New ones come after the others.
    val shown = remember(wall?.wanted?.partners, wall?.wanted?.showsMature) { LinkedHashSet<String>() }.apply { addAll(wall?.genres.orEmpty()) }.toList()
    var isLong by rememberSaveable { mutableStateOf(false) }
    // One that was chosen from the long list stays in the short one, also when it is turned off again.
    val short = remember(shown.take(FEW), isLong) { shown.take(FEW) + (wanted.with + wanted.without).filter { it !in shown.take(FEW) } }
    // Read aloud once for each choice. While the lists come, the number on the button is another one every few seconds.
    var choices by remember { mutableIntStateOf(0) }
    var heard by remember { mutableStateOf("") }
    val isAnswer = wall?.wanted == wanted
    LaunchedEffect(choices, isAnswer) { if (choices > 0 && isAnswer && count != null) heard = countLeft(count) }
    fun change(to: Wanted) {
        choices++
        onChange(to)
    }
    val scroll = rememberScrollState()
    Column {
        Column(Modifier.weight(1f, fill = false).edges(scroll).verticalScroll(scroll)) {
            SheetTitle("Filter and sort")
            Part("Order", above = 12.dp) { for (order in Order.entries) Chip(order.label, order == wanted.order) { change(wanted.copy(order = order)) } }
            if (shown.isNotEmpty()) Part("Genres", "Tap once to include it, twice to leave it out.", isOne = false) {
                for (genre in if (isLong) shown + (wanted.with + wanted.without).filter { it !in shown } else short) GenreChip(genre, if (genre in wanted.with) true else if (genre in wanted.without) false else null) { change(wanted.turned(genre)) }
                if (shown.size > FEW) Button(if (isLong) "Fewer genres" else "All ${shown.size} genres", kind = ButtonKind.LINE, height = 48.dp, side = 18.dp) { isLong = !isLong }
            }
            Part("Type") {
                Chip("Any", wanted.kinds.isEmpty()) { change(wanted.copy(kinds = emptySet())) }
                for (kind in listOf(Kind.MANHWA, Kind.MANHUA, Kind.MANGA)) Chip(kind.label, kind in wanted.kinds) { change(wanted.copy(kinds = setOf(kind))) }
            }
            Part("Finished or not") { for ((words, finished) in listOf("Any" to null, "Ongoing" to false, "Finished" to true)) Chip(words, finished == wanted.finished) { change(wanted.copy(finished = finished)) } }
            Part("How many chapters") { for (length in listOf(null) + Length.entries) Chip(length?.label ?: "Any", length == wanted.length) { change(wanted.copy(length = length)) } }
            Spacer(Modifier.padding(top = 12.dp))
            SwitchRow("Hide what’s in my library", wanted.hidesOwn) { change(wanted.copy(hidesOwn = it)) }
            SwitchRow("Show comics for adults", wanted.showsMature, more = "Those with sex, gore or other hard subjects") { change(wanted.copy(showsMature = it)) }
        }
        Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp), Alignment.Center) {
            Row(Modifier.wide(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                if (wanted.count > 0) Button("Clear all", kind = ButtonKind.QUIET, side = 18.dp) { change(wanted.withoutFilters()) }
                Button(if (count == null) "Show them" else countLeft(count), Modifier.weight(1f), kind = if (count == 0) ButtonKind.QUIET else ButtonKind.MAIN, side = 16.dp, onClick = onDone)
            }
        }
        Box(Modifier.size(1.dp).semantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = heard
        })
    }
}

private fun countLeft(count: Int) = if (count == 0) "Nothing fits" else "Show ${amount(count)}"

/** One thing to choose by, with its choices below its name. Only one of them counts if it [isOne]. The first one has less room [above] it, because the title brings some of its own. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Part(name: String, more: String? = null, isOne: Boolean = true, above: Dp = 20.dp, chips: @Composable () -> Unit) {
    Text(name, Type.name, modifier = Modifier.padding(horizontal = 16.dp).padding(top = above))
    if (more != null) Text(more, Type.small, light.soft, Modifier.padding(horizontal = 16.dp).padding(top = 2.dp))
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp).then(if (isOne) Modifier.selectableGroup() else Modifier), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) { chips() }
}

/** White if it is [wanted], crossed out if it isn't, and dark if nobody cares. */
@Composable
private fun GenreChip(genre: String, wanted: Boolean?, onClick: () -> Unit) {
    val light = light
    Box(
        Modifier.heightIn(min = 48.dp).clip(Shapes.round).chosen(wanted == true).then(if (wanted == false) Modifier.border(light.outline, light.line, Shapes.round) else Modifier)
            .clickable(null, press(if (wanted == true) On.WHITE else On.DARK), role = Role.Button, onClick = onClick)
            .semantics { stateDescription = when (wanted) { true -> "with it"; false -> "without it"; null -> "" } }.padding(horizontal = 18.dp),
        Alignment.Center,
    ) {
        Text(genre, Type.chip, if (wanted == false) light.soft else onChosen(wanted == true), lines = 1, modifier = if (wanted != false) Modifier else Modifier.drawWithContent {
            drawContent()
            drawLine(light.soft, Offset(0f, size.height * 0.54f), Offset(size.width, size.height * 0.54f), 1.5.dp.toPx())
        })
    }
}

/** So many genres are in sight. The others are one tap away. */
private const val FEW = 16
