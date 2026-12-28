package io.github.abuctf.yomu.moving

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Aim
import io.github.abuctf.yomu.data.ChapterRow
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.lowLabel
import io.github.abuctf.yomu.downloads.Says
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.library.ComicRow
import io.github.abuctf.yomu.library.EDGE
import io.github.abuctf.yomu.library.TellingRow
import io.github.abuctf.yomu.library.besideWords
import io.github.abuctf.yomu.library.label
import io.github.abuctf.yomu.library.wide
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.Lit
import io.github.abuctf.yomu.look.LookAt
import io.github.abuctf.yomu.look.PlaceLine
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TextRoom
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.edge
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.listEnd
import io.github.abuctf.yomu.look.meltsToEnd
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.safeArea
import io.github.abuctf.yomu.look.textRoom
import io.github.abuctf.yomu.search.Section
import io.github.abuctf.yomu.search.sight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** So many are a good start for a large library. All of it can be more than a phone has room for. */
private const val LAST = 10

/** From another app into this one: pick its backup file, see what was found, and put that into the library. */
@Composable
fun MovingScreen(graph: Graph, onSeries: (Long) -> Unit, onSearch: (String) -> Unit, onServer: (String) -> Unit, onLibrary: () -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit) {
    val now by graph.movingIn.now.collectAsStateWithLifecycle()
    val picking = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file -> if (file != null) graph.movingIn.open(file) }
    // Hardly any file manager knows this kind of file, and would show it greyed out.
    val pick = {
        try {
            picking.launch(arrayOf("*/*"))
        } catch (_: ActivityNotFoundException) {
            onNotice(Notice("This phone has no app to pick files with. Install a file manager first."))
        }
    }
    val sites by produceState(emptyList<String>(), graph) {
        value = withContext(Dispatchers.IO) {
            graph.downloads.start()
            graph.downloads.sources.all().map { it.name }
        }
    }
    // It is there in the first frame, so somebody who comes back from a comic is where they were in the list.
    val known by graph.known.library.collectAsStateWithLifecycle()
    val shelf = remember(known) { known?.first?.associateBy { it.series.id } }
    val nexts = known?.second.orEmpty()
    val gone by produceState(emptySet<Long>(), now, shelf) { value = shelf?.let { graph.movingIn.gone(now ?: return@produceState, it.keys) }.orEmpty() }
    // Somebody can turn the history off or on after they have read here what comes along.
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val safe = safeArea()
    val direction = LocalLayoutDirection.current
    Column(Modifier.fillMaxSize().page().padding(start = safe.calculateStartPadding(direction), end = safe.calculateEndPadding(direction), top = safe.calculateTopPadding())) {
        TopBar("Move in", onBack)
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val side = maxOf(EDGE, (maxWidth - 640.dp) / 2)
            val list = rememberLazyListState()
            LazyColumn(Modifier.fillMaxSize().edges(list, top = true), list, PaddingValues(start = side, end = side, bottom = listEnd())) {
                val moving = now?.without(gone)?.let { if (prefs.history) it else it.withoutTimes() }
                if (moving == null || moving.comics.isEmpty()) {
                    item(key = "pick") { Pick(moving, sites, pick) }
                    return@LazyColumn
                }
                val here = moving.comics.filter { it.end is End.Here && shelf?.containsKey(it.end.series) == true }
                item(key = "sum") { Sum(graph, moving, onServer, onLibrary) }
                if (moving.found.isNotEmpty()) {
                    if (here.isNotEmpty() || moving.missing.isNotEmpty()) item(key = "found") { Section("Found", top = 0.dp, side = 0.dp) }
                    items(moving.found, key = { it.id }, contentType = { "found" }) { mover -> FoundRow(graph, mover, mover.end as End.Found, moving.aimOf(mover), Modifier.animateItem().padding(bottom = 8.dp)) { graph.movingIn.want(mover.id, it) } }
                }
                if (here.isNotEmpty()) {
                    item(key = "here") { Section("In your library", top = if (moving.found.isEmpty()) 0.dp else 24.dp, side = 0.dp) }
                    items(here, key = { it.id }, contentType = { "here" }) { mover ->
                        val end = mover.end as End.Here
                        HereRow(graph, shelf!!.getValue(end.series), end, nexts[end.series], Modifier.animateItem().padding(bottom = 8.dp)) { onSeries(end.series) }
                    }
                }
                if (moving.missing.isNotEmpty()) {
                    item(key = "missing") {
                        Column(Modifier.padding(top = if (moving.found.isEmpty() && here.isEmpty()) 0.dp else 24.dp, bottom = 8.dp)) {
                            Section("Not found", top = 0.dp, bottom = 4.dp, side = 0.dp)
                            Text("Tap one to search for it yourself. It may have another title here.", Type.small, light.soft)
                        }
                    }
                    items(moving.missing, key = { it.id }, contentType = { "missing" }) { mover -> MissingRow(mover, mover.end.silent - moving.signIns.values.toSet(), Modifier.animateItem()) { onSearch(mover.comic.title) } }
                }
                if (!moving.isLooking && moving.putting == null) item(key = "again") {
                    Box(Modifier.fillMaxWidth().padding(top = 24.dp), Alignment.Center) { Button("Pick another file", Modifier.wide(), kind = ButtonKind.QUIET, onClick = pick) }
                }
            }
        }
    }
}

/** Before there is a file, or when it was the wrong one. */
@Composable
private fun Pick(moving: Moving?, sites: List<String>, onPick: () -> Unit) = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    val why = moving?.why
    if (why == null) Says("Bring your comics along", "Pick a backup file of Mihon or Tachiyomi. Yomu looks for the comics in it, and goes on where you stopped.")
    else Says("Not this file", why.words(moving.isWhole), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    Box(Modifier.padding(top = 24.dp).heightIn(min = 56.dp), Alignment.Center) {
        if (moving?.isReading == true) Text("Reading the file", color = light.soft) else Button(if (why == null) "Pick the file" else "Pick another file", Modifier.wide(), onClick = onPick)
    }
    Column(Modifier.padding(top = 20.dp).widthIn(max = 400.dp), Arrangement.spacedBy(12.dp)) {
        Text("Mihon makes one under More, Data and storage, Create backup.", Type.small, light.soft, Modifier.fillMaxWidth(), align = TextAlign.Center)
        if (sites.isNotEmpty()) Text("${sites.inWords("and")} ${if (sites.size == 1) "is" else "are"} asked for each title. The file itself stays on this phone.", Type.small, light.soft, Modifier.fillMaxWidth(), align = TextAlign.Center)
    }
}

/** How far it is, and the one thing to do next. */
@Composable
private fun Sum(graph: Graph, moving: Moving, onServer: (String) -> Unit, onLibrary: () -> Unit) = Column(Modifier.fillMaxWidth().padding(bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    val isOffline by graph.downloads.isOffline.collectAsStateWithLifecycle(false)
    val (title, more) = moving.words(isOffline)
    // While it counts, a screen reader would say all of this again for each comic.
    Says(title, more, if (moving.isLooking) Modifier else Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    val all = moving.comics.size
    if (moving.isLooking) PlaceLine({ (all - moving.left) / all.toFloat() }, Modifier.padding(top = 20.dp).widthIn(max = 400.dp), waits = isOffline)
    val wide = Modifier.padding(top = 20.dp).wide()
    val (wanted, further) = moving.wanted.size to moving.further.size
    val putting = moving.putting
    if (putting != null) Box(Modifier.padding(top = 20.dp).heightIn(min = 56.dp), Alignment.Center) { Text("Moving in, ${putting.first} of ${putting.second}", color = light.soft) }
    else if (wanted > 0 || further > 0) {
        Button(if (wanted > 0) "Put $wanted in your library" else if (moving.isPlaces) "Take over your place in ${countWords(further, "comic")}" else "Bring ${countWords(further, "comic")} up to date", wide) { graph.scope.launch { graph.movingIn.putIn() } }
        val small = if (moving.isFull) "Your phone is full. Make some room, then try again." else moving.alongWords()
        if (small != null) Text(small, Type.small, light.soft, Modifier.padding(top = 8.dp).widthIn(max = 400.dp), align = TextAlign.Center)
    } else if (moving.new.isNotEmpty()) Next(graph, moving, wide, onLibrary)
    val note = Modifier.padding(top = 16.dp).widthIn(max = 480.dp)
    if (!moving.isWhole) TellingRow("A part of this file is damaged. These are the comics that can still be read.", note, onClose = null)
    if (moving.isLooking) return@Column
    for ((id, name) in moving.signIns) TellingRow("$name wants you to sign in again.", note, "Sign in", onAction = { onServer(id) }, onClose = null)
    if (moving.silent.isNotEmpty()) {
        val quiet = moving.silent - moving.signIns.values.toSet()
        val some = countWords(moving.comics.count { it.end.silent.isNotEmpty() }, "comic")
        val words = if (quiet.isEmpty()) "$some may be on ${moving.silent.toList().inWords("or")} after all." else "${quiet.toList().inWords("and")} didn’t answer. $some may be there after all."
        // Not for one that is on its way into the library right now.
        TellingRow(words, note, "Try again".takeIf { putting == null }, onAction = graph.movingIn::again, onClose = null)
    }
    if (moving.unsearchable.isNotEmpty() && moving.missing.isNotEmpty()) TellingRow("${moving.unsearchable.toList().inWords("and")} ${if (moving.unsearchable.size == 1) "has" else "have"} no search, so nobody could look there.", note, onClose = null)
}

/** They are in the library, and there is nothing to read of them yet. */
@Composable
private fun Next(graph: Graph, moving: Moving, wide: Modifier, onLibrary: () -> Unit) {
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    // Null before anybody has looked. Otherwise the wrong button would stand there for a moment.
    val waiting by produceState<Set<Long>?>(null, graph) { withContext(Dispatchers.IO) { graph.library.waitingNow }.collect { value = it } }
    val waits = waiting ?: return
    val due = moving.going.map { (it.end as End.Here).series }.filter { it in waits }
    // One after the other gets its chapters now. A second tap must not ask for all the others.
    if (moving.isGetting) return Box(Modifier.padding(top = 20.dp).heightIn(min = 56.dp), Alignment.Center) { Text("Asking for their chapters", color = light.soft) }
    val get = graph.movingIn::getNext
    val isFirst = due.size == moving.going.size
    when {
        due.isEmpty() -> return Button("Open the library", wide, onClick = onLibrary)
        due.size > LAST -> {
            Button("Get chapters of the ${moving.whichTen(due.size)}", wide) { get(due.take(LAST)) }
            Button(if (isFirst) "Get them for all ${due.size}" else "Get them for the other ${due.size}", Modifier.padding(top = 8.dp).wide(), kind = ButtonKind.QUIET) { get(due) }
        }
        else -> Button(if (isFirst) "Get the next chapters" else "Get chapters of the other ${due.size}", wide) { get(due) }
    }
    val count = countWords(prefs.stayAhead, "chapter")
    Text("Up to $count of each${if (moving.going.size < moving.new.size) " that you go on with" else ""}${if (prefs.onlyWifi) ", on Wi-Fi only" else ""}. When you finish one, the next one comes.", Type.small, light.soft, Modifier.padding(top = 8.dp).widthIn(max = 400.dp), align = TextAlign.Center)
}

/** One that can come into the library. A tap leaves it out. */
@Composable
private fun FoundRow(graph: Graph, mover: Mover, end: End.Found, aim: Aim?, modifier: Modifier, onWant: (Boolean) -> Unit) {
    val card = end.offer.series.card
    val cover = card.cover
    val sight = graph.pictures.sight(cover)
    val colors by produceState(cover?.let(graph.pictures::knownLight), card.key) { if (cover != null && value == null) value = graph.pictures.light(cover) }
    val isLarge = textRoom != TextRoom.USUAL
    // One that may not be changed stands whole.
    val isWhole = end.offer.series.rights.licenseUrl?.contains("-nd/") == true
    Lit(colors ?: ComicLight.of(card.title)) {
        Row(
            modifier.fillMaxWidth().heightIn(min = if (isLarge) 116.dp else 76.dp).height(IntrinsicSize.Min).clip(Shapes.card).page().edge().toggleable(mover.isWanted, role = Role.Checkbox, onValueChange = onWant),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val picture = sight.picture
            Box(Modifier.besideWords(if (isLarge) 88.dp else 104.dp), Alignment.Center) {
                if (picture != null) Image(
                    picture, null, if (isWhole) Modifier.fillMaxSize().padding(vertical = 6.dp) else Modifier.fillMaxSize().meltsToEnd(37 / 80f),
                    alignment = if (isWhole) Alignment.Center else LookAt(), contentScale = if (isWhole) ContentScale.Fit else ContentScale.Crop,
                )
            }
            Column(Modifier.weight(1f).padding(start = 14.dp, top = 8.dp, bottom = 8.dp)) {
                Text(card.title, Type.name, lines = if (isLarge) 3 else 2, isName = true)
                Text(if (mover.isWanted) "${aim.with(end.next)}\nOn ${end.offer.sourceName}" else "Stays out", Type.small, light.soft, Modifier.padding(top = 1.dp))
            }
            Box(Modifier.padding(start = 8.dp, end = 16.dp).size(24.dp).then(if (mover.isWanted) Modifier.background(light.text, Shapes.round) else Modifier.border(2.dp, light.line, Shapes.round)), Alignment.Center) {
                if (mover.isWanted) Icon(Icons.check, color = light.onWhite, size = 18.dp)
            }
        }
    }
}

@Composable
private fun HereRow(graph: Graph, row: SeriesRow, end: End.Here, next: ChapterRow?, modifier: Modifier, onClick: () -> Unit) {
    val line = if (!end.along.isNothing) end.along.words() else row.aim.takeIf { it.isStill }.with(when {
        next == null -> "Read to the end"
        next.isStarted -> "Goes on in ${next.chapter.lowLabel()}"
        else -> "${next.chapter.lowLabel().replaceFirstChar { it.uppercase() }} is next"
    })
    ComicRow(graph, row.series, row.mayCrop, line, modifier, onClick = onClick)
}

@Composable
private fun MissingRow(mover: Mover, silent: Set<String>, modifier: Modifier, onClick: () -> Unit) = Row(
    modifier.fillMaxWidth().clip(Shapes.card).clickable(onClickLabel = "Search", role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(vertical = 8.dp),
    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(mover.comic.title, Type.name, isName = true)
        if (silent.isNotEmpty()) Text("${silent.toList().inWords("and")} didn’t answer", Type.small, light.soft)
    }
    Icon(Icons.search, modifier = Modifier.ink(end = 2.5.dp), color = light.soft)
}

internal fun List<String>.inWords(last: String): String = if (size < 2) joinToString() else "${dropLast(1).joinToString(", ")} $last ${last()}"

internal fun NoFile.words(isWhole: Boolean): String = when (this) {
    NoFile.UNREADABLE -> "That file can’t be read. Try picking it again."
    NoFile.OTHER -> "That isn’t a backup file of Mihon or Tachiyomi. Look for a name that ends in .tachibk or .proto.gz."
    NoFile.EMPTY -> if (isWhole) "There is no comic in the library of that file." else "That file is damaged, and no comic in it can be read."
}

/** What the first ten of those are that still wait, so many as [due]. A file can be without the times when something was read. */
internal fun Moving.whichTen(due: Int): String = if (due < going.size) "next $LAST" else if (going.count { it.comic.readAt > 0 } >= LAST) "$LAST you read last" else "first $LAST"

/** Where somebody goes on, and before that what they have set it aside as. */
internal fun Aim?.with(next: String): String = when (this) {
    null -> next
    // It isn't begun, so there is no place in it either.
    Aim.LATER -> "Kept for later"
    else -> "$label. $next"
}

/** What the file still knows of a comic that is in the library already. The first of these says enough. */
internal fun Along.words(): String = when {
    places > 0 -> "In the file your place is newer in ${countWords(places, "chapter")}"
    lists.isNotEmpty() -> "In the file it’s on ${if (lists.size > 2) "${lists.size} more lists" else lists.inWords("and")}"
    else -> "The file says when you read it"
}

/** For all that is [Moving.further], it is about places. */
internal val Moving.isPlaces: Boolean get() = further.all { it.along.places > 0 }

/** What comes along beside the comics that go into the library. Null if that is nothing. */
internal fun Moving.alongWords(): String? {
    val some = (wanted + further).map { it.along }
    val lists = some.flatMap { it.lists }.names()
    val isMany = lists.size > 1
    val called = if (lists.size > 3) "your ${lists.size} lists" else "your ${if (isMany) "lists" else "list"} ${lists.inWords("and")}"
    val known = when {
        wanted.isEmpty() || further.isEmpty() -> null
        isPlaces -> "Your place in ${countWords(further.size, "comic")} that you have already comes along too."
        else -> "${countWords(further.size, "comic")} that you have already ${if (further.size == 1) "is" else "are"} brought up to date too."
    }
    val others = when {
        some.any { it.times > 0 } -> if (lists.isEmpty()) "Your history comes along." else "Your history comes along, and so ${if (isMany) "do" else "does"} $called."
        lists.isNotEmpty() -> "${called.replaceFirstChar { it.uppercase() }} ${if (isMany) "come" else "comes"} along."
        else -> null
    }
    return listOfNotNull(known, others).takeIf { it.isNotEmpty() }?.joinToString(" ")
}

/** What stands at the top, and what else there is to say about it. */
internal fun Moving.words(isOffline: Boolean): Pair<String, String?> {
    val all = comics.size
    val there = all - left - missing.size
    // Not before it is known who was asked, and not if one of them hasn't answered.
    val nobody = (asked - unsearchable).takeIf { it.isNotEmpty() && silent.isEmpty() }?.inWords("or")
    return when {
        isLooking && isOffline -> "Waiting for internet" to "$there of ${countWords(all, "comic")} found so far. It carries on as soon as you’re online again."
        isLooking -> "Looking for your comics" to "$there found, $left of $all still to go. You can leave this page meanwhile."
        new.isNotEmpty() && wanted.isEmpty() -> "${countWords(new.size, "comic")} moved in" to (if (new.size == 1) "It is in your library." else "They are in your library.").takeIf { putting == null }
        there == all -> (if (all == 1) "Found it" else "All $all found") to null
        there == 0 -> (if (all == 1) "Not found" else "None of them found") to nobody?.let { if (all == 1) "It isn’t on $it, at least not under this title." else "They aren’t on $it, at least not under these titles." }
        else -> "$there of $all found" to nobody?.let { if (missing.size == 1) "The other one isn’t on $it, at least not under the same title." else "The others aren’t on $it, at least not under the same title." }
    }
}

/** For the settings, where somebody finds it again who has left it. */
internal fun Moving?.shortWords(): String? = when {
    this == null || comics.isEmpty() -> null
    isLooking -> "${comics.size - left} of ${comics.size}"
    wanted.isNotEmpty() -> "${found.size} found"
    else -> null
}
