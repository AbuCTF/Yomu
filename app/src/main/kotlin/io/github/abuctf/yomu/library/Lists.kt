package io.github.abuctf.yomu.library

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.LONGEST_NAME
import io.github.abuctf.yomu.data.ReadingList
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.data.Sort
import io.github.abuctf.yomu.data.listName
import io.github.abuctf.yomu.data.picture
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.downloads.isKeyboardOpen
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Cover
import io.github.abuctf.yomu.look.Field
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.held
import io.github.abuctf.yomu.look.isLying
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.rememberTouch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** With more comics than this somebody can type a part of the name instead of looking through all of them. */
private const val MANY = 8

private val SMALL = RoundedCornerShape(6.dp)

/** "Weekend, For the train", or that there is none with this comic on it. */
internal fun List<ReadingList>.wordsOf(series: Series): String = filter { series.key in it.keys }.joinToString(", ") { it.name }.ifEmpty { if (isEmpty()) "Make one of your own" else "It’s on none of your lists" }

/** On which of somebody's own lists a comic is, and a new one if none of them fits. */
@Composable
internal fun ListsPage(series: Series, lists: List<ReadingList>, onPut: (ReadingList, Boolean) -> Unit, onNew: (String) -> Unit) = ListPage("Lists") {
    @Suppress("NAME_SHADOWING") val lists = held(lists)
    for (list in lists) TickRow(list.name, series.key in list.keys) { onPut(list, it) }
    // Whoever has none yet comes here to make one.
    var isTyping by rememberSaveable { mutableStateOf(lists.isEmpty()) }
    if (isTyping) NameFields("Name of the list", "Make the list", hasFocus = lists.isNotEmpty(), taken = lists.map { it.name }) {
        isTyping = false
        onNew(it)
    } else DoRow(Icons.add, "New list") { isTyping = true }
    Text("A list never downloads or removes anything.", Type.small, light.soft, Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp), align = TextAlign.Center)
}

/** A row that is on or off, with a ring in front of it or something else that [stands] there. */
@Composable
private fun TickRow(label: String, on: Boolean, stands: (@Composable () -> Unit)? = null, onChange: (Boolean) -> Unit) {
    val touch = rememberTouch()
    // It changes at once, and doesn't wait until the phone has kept it.
    var shown by remember(on) { mutableStateOf(on) }
    LaunchedEffect(shown, on) {
        delay(1_500)
        shown = on
    }
    Row(
        Modifier.fillMaxWidth().toggleable(shown, role = Role.Checkbox) { to ->
            shown = to
            if (to) touch.on() else touch.off()
            onChange(to)
        }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = if (stands == null) 11.dp else 6.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        if (stands != null) stands() else PickMark(shown, Modifier.size(24.dp))
        Text(label, Type.name, modifier = Modifier.weight(1f), lines = 2, isName = true)
        if (stands != null) PickMark(shown)
    }
}

/** A field for the name of a list and the button for it. It says so if there is one with this name already. */
@Composable
private fun NameFields(label: String, does: String, hasFocus: Boolean, taken: List<String>, before: String = "", onName: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(before) }
    val clean = name.listName()
    // From then on one of the lists has it, and that is this one.
    var isDone by remember { mutableStateOf(false) }
    val isTaken = !isDone && clean != null && taken.any { it.equals(clean, ignoreCase = true) }
    val take = {
        if (clean != null && !isTaken) {
            isDone = true
            onName(clean)
        }
    }
    val focus = remember { FocusRequester() }
    Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
        Field(name, { name = it.take(LONGEST_NAME); isDone = false }, label, Modifier.focusRequester(focus), hint = "For the train", keys = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Done), onDone = take)
        // Something is always there, or the sheet would jump with the first letter.
        Button(if (isTaken) "You have a list with this name" else does, Modifier.fillMaxWidth(), kind = if (clean == null || isTaken) ButtonKind.QUIET else ButtonKind.MAIN, onClick = take)
    }
    // Only once the field is there and listens. Before that it would have the cursor, and not look like it.
    LaunchedEffect(Unit) { if (hasFocus) focus.requestFocus() }
}

/** What somebody does with their lists in the library. [chosen] is the one that is shown there instead of all comics. */
@Stable
internal class OwnLists {
    enum class Ask { NOTHING, NEW, MORE, NAME, COMICS }

    var ask by mutableStateOf(Ask.NOTHING)
    var chosen by mutableStateOf<Long?>(null)

    companion object {
        val Saver = listSaver<OwnLists, Any?>({ listOf(it.ask.name, it.chosen) }, { from -> OwnLists().apply { ask = Ask.valueOf(from[0] as String); chosen = from[1] as Long? } })
    }
}

/** Stands behind the words above the covers, and looks like something to add and not like one of them. */
@Composable
internal fun NewListButton(onClick: () -> Unit) = Row(
    Modifier.clip(Shapes.round).clickable(role = Role.Button, onClick = onClick).border(light.outline, light.line, Shapes.round).heightIn(min = 48.dp).padding(start = 12.dp, end = 18.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
) {
    Icon(Icons.add, size = 20.dp)
    Text("New list", Type.chip, lines = 1)
}

/** Above the covers of one list: how many there are, and the way to change it. If there are none, the words below say so. */
@Composable
internal fun ListLine(count: Int, modifier: Modifier, onChange: () -> Unit) = Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    if (count > 0) Text(countWords(count, "comic"), Type.small, light.soft, Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
    Box(Modifier.clip(Shapes.round).clickable(role = Role.Button, onClick = onChange).heightIn(min = 48.dp).padding(horizontal = 12.dp), Alignment.Center) { Text("Change the list", Type.chip) }
}

/** The one sheet for all of that. */
@Composable
internal fun ListsSheet(graph: Graph, own: OwnLists, lists: List<ReadingList>, shelf: List<SeriesRow>, onNotice: (Notice) -> Unit) {
    val library = graph.library
    val scope = rememberCoroutineScope()
    val list = lists.firstOrNull { it.id == own.chosen }
    val close = { own.ask = OwnLists.Ask.NOTHING }
    Sheet(own.ask.takeIf { it == OwnLists.Ask.NEW || it != OwnLists.Ask.NOTHING && list != null }, close, page = { it }) { ask ->
        val now = held(list)
        val others = held(lists).filter { it.id != now?.id }
        when (ask) {
            OwnLists.Ask.NOTHING -> {}
            OwnLists.Ask.NEW -> ListPage("New list") {
                NameFields("Name of the list", "Make the list", hasFocus = true, taken = held(lists).map { it.name }) { name ->
                    scope.launch {
                        val id = library.newList(name) ?: return@launch
                        // Its page needs it.
                        graph.known.lists.first { all -> all?.any { it.id == id } == true }
                        own.chosen = id
                        own.ask = OwnLists.Ask.COMICS
                    }
                }
            }
            OwnLists.Ask.MORE -> if (now != null) ListPage(now.name) {
                val here = held(shelf).count { it.series.key in now.keys }
                DoRow(Icons.choose, "Choose its comics", listOfNotNull(countWords(here, "comic").takeIf { here > 0 || now.keys.isEmpty() }, notHere(now.keys.size - here).takeIf { now.keys.size > here }).joinToString(". ")) { own.ask = OwnLists.Ask.COMICS }
                DoRow(Icons.pen, "Rename the list") { own.ask = OwnLists.Ask.NAME }
                if (held(lists).firstOrNull()?.id != now.id) DoRow(Icons.up, "Put it first", "Before your other lists") {
                    close()
                    graph.scope.launch { library.putFirst(now.id) }
                }
                Spacer(Modifier.height(16.dp))
                DoRow(Icons.bin, "Delete the list", "Its comics stay in your library") {
                    close()
                    own.chosen = null
                    graph.scope.launch {
                        val gone = library.deleteList(now.id) ?: return@launch
                        onNotice(Notice("The list “${now.name}” is deleted", "Undo") { graph.scope.launch { library.bringBack(gone) } })
                    }
                }
            }
            OwnLists.Ask.NAME -> if (now != null) ListPage("Rename the list") {
                NameFields("Name of the list", "Rename it", hasFocus = true, taken = others.map { it.name }, before = now.name) { name ->
                    close()
                    graph.scope.launch { library.renameList(now.id, name) }
                }
            }
            OwnLists.Ask.COMICS -> if (now != null) ComicsPage(graph, now, held(shelf), close)
        }
    }
}

/** All comics of the library, with a tick at those on the [list]. */
@Composable
private fun ComicsPage(graph: Graph, list: ReadingList, shelf: List<SeriesRow>, onDone: () -> Unit) = Column(Modifier.fillMaxWidth()) {
    // Those on it come first, and all of them stay where they are while somebody taps on them.
    val all = remember(list.id) { shelf.sortedWith(compareByDescending<SeriesRow> { it.series.key in list.keys }.then(Sort.TITLE.order())) }
    var typed by rememberSaveable { mutableStateOf("") }
    val shown = remember(all, typed) { typed.trim().plain().let { part -> all.filter { it.series.title.plain().contains(part, ignoreCase = true) } } }
    val scroll = rememberLazyListState()
    val covers = graph.library.covers
    val focus = LocalFocusManager.current
    // Between the keyboard and the top of a phone on its side is only room for the list.
    val doneStays = !isKeyboardOpen() || !isLying()
    val done = @Composable { Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp), Alignment.Center) { Button("Done", Modifier.wide(), onClick = onDone) } }
    LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth().edges(scroll, top = true), scroll, PaddingValues(bottom = 8.dp)) {
        // They go with the list. On a phone that lies on its side nothing would be left of it otherwise.
        item(key = "title") { Heading("Comics on “${list.name}”", modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 8.dp), align = TextAlign.Center) }
        if (all.size > MANY) item(key = "field") { Field(typed, { typed = it }, "Find a comic", Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp), keys = KeyboardOptions(imeAction = ImeAction.Done), onDone = { focus.clearFocus() }) }
        items(shown, key = { it.series.id }) { row ->
            TickRow(row.series.title, row.series.key in list.keys, stands = {
                val picture = covers.picture(covers.cover(row.series.id), row.series.cover)
                Box(contentAlignment = Alignment.Center) {
                    Cover(picture, "", Modifier.size(44.dp, 60.dp), SMALL, whole = !row.mayCrop)
                    // Its name has no room there, and nothing at all would look like a picture that didn't come.
                    if (picture == null) Icon(Icons.book, color = light.soft)
                }
            }) { on ->
                graph.scope.launch { if (on) graph.library.putOn(list.id, listOf(row.series.key)) else graph.library.takeOff(list.id, row.series.key) }
            }
        }
        if (shown.isEmpty()) item(key = "none") { Text("None of your comics has that in its title", color = light.soft, modifier = Modifier.fillMaxWidth().padding(24.dp), align = TextAlign.Center) }
        if (!doneStays) item(key = "done") { done() }
    }
    if (doneStays) done()
}

/** Of a list, and somebody has taken them out of the library, or they came with a backup file. */
internal fun notHere(count: Int): String = "$count of its comics ${if (count == 1) "isn’t" else "aren’t"} in your library right now"

/** The same if there is nothing else on it. */
internal fun awayWords(count: Int): String = "${notHere(count)}. ${if (count == 1) "When it comes back, it’s" else "When they come back, they’re"} on this list again."
