package io.github.abuctf.yomu.settings

import android.text.format.DateUtils
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.BuildConfig
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Backdrop
import io.github.abuctf.yomu.data.Series
import io.github.abuctf.yomu.data.Server
import io.github.abuctf.yomu.downloads.Counts
import io.github.abuctf.yomu.downloads.Downloads
import io.github.abuctf.yomu.downloads.clockWords
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.library.AddRows
import io.github.abuctf.yomu.library.DoRow
import io.github.abuctf.yomu.library.Found
import io.github.abuctf.yomu.library.found
import io.github.abuctf.yomu.library.rememberAdd
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.look.ComicLight
import io.github.abuctf.yomu.look.FittedText
import io.github.abuctf.yomu.look.Group
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LinkRow
import io.github.abuctf.yomu.look.Lit
import io.github.abuctf.yomu.look.LocalDim
import io.github.abuctf.yomu.look.LocalSide
import io.github.abuctf.yomu.look.Look
import io.github.abuctf.yomu.look.LookAt
import io.github.abuctf.yomu.look.PickRow
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.SheetTitle
import io.github.abuctf.yomu.look.SwitchRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.edge
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.melts
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.shade
import io.github.abuctf.yomu.look.upTo
import io.github.abuctf.yomu.moving.shortWords
import io.github.abuctf.yomu.reader.Sheet
import io.github.abuctf.yomu.search.freeComics
import io.github.abuctf.yomu.search.picture
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Ask { NOTHING, BACKDROP, KEEP, FILES, SERVERS, BACKUP }

@Composable
fun SettingsScreen(graph: Graph, onSeries: (Long) -> Unit, onStorage: () -> Unit, onKeepGoing: () -> Unit, onServer: (String?) -> Unit, onSource: (String) -> Unit, onCredits: () -> Unit, onMoveIn: () -> Unit, onNewer: () -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit) {
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val roots by graph.library.roots.collectAsStateWithLifecycle(null)
    val unchecked by graph.library.unchecked.collectAsStateWithLifecycle(0)
    val takenOut by graph.library.takenOut.collectAsStateWithLifecycle(emptyList())
    val stored by remember { graph.library.stored }.collectAsStateWithLifecycle(null)
    val servers by produceState<List<Server>?>(null, graph) { withContext(Dispatchers.IO) { graph.downloads.sources.servers }.collect { value = it } }
    val stoppedAt by graph.background.beat.trial.stoppedAt.collectAsStateWithLifecycle()
    val moving by graph.movingIn.now.collectAsStateWithLifecycle()
    val newer by graph.newer.release.collectAsStateWithLifecycle()
    val add = rememberAdd(graph, onSeries, onNotice)
    val backup = rememberBackup(graph, onNotice)
    var ask by remember { mutableStateOf(Ask.NOTHING) }
    val change = graph.settings::change

    Column(Modifier.fillMaxSize().page().windowInsetsPadding(WindowInsets.safeDrawing)) {
        TopBar("Settings", onBack)
        val scroll = rememberScrollState()
        Column(Modifier.fillMaxWidth().edges(scroll, top = true).verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 672.dp).padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
                Lights(graph, prefs.look) { look -> change { it.copy(look = look) } }

                Section("Downloads") {
                    SwitchRow("Wi-Fi only", prefs.onlyWifi, more = "Chapters wait for Wi-Fi. Covers, search and the check for new chapters still use mobile data.") { on -> change { it.copy(onlyWifi = on) } }
                    LinkRow("Stay ahead", value = countWords(prefs.stayAhead, "chapter")) { ask = Ask.KEEP }
                    SwitchRow("Keep chapters you open", prefs.keepsOpened, more = "Without this, one that you haven’t downloaded is removed a few minutes after you close it") { on -> change { it.copy(keepsOpened = on) } }
                    LinkRow("When Yomu is closed", value = goingWords(stoppedAt), more = "Do downloads go on?", onClick = onKeepGoing)
                    LinkRow("Storage", value = stored?.sumOf { it.bytes }?.let { if (it > 0) sizeWords(it) else "Empty" }, onClick = onStorage)
                }
                Section("Reading") {
                    SwitchRow("One endless strip", prefs.flow, more = "One chapter runs into the next") { on -> change { it.copy(flow = on) } }
                    SwitchRow("Volume keys move the page", prefs.volumeKeys) { on -> change { it.copy(volumeKeys = on) } }
                    SwitchRow("Keep the screen on", prefs.keepScreenOn) { on -> change { it.copy(keepScreenOn = on) } }
                    LinkRow("Background", value = if (prefs.backdrop == Backdrop.BLACK) "Black" else "Dark gray") { ask = Ask.BACKDROP }
                }
                Section("Search") {
                    SwitchRow("Ask ${graph.finder.lookupName} when you search", prefs.lookup, more = "It gets the words you type, and knows other names and official links") { on -> change { it.copy(lookup = on) } }
                }
                Section("Your comics") {
                    LinkRow("Files and folders", value = roots?.let { if (it.isEmpty()) "Add" else countWords(it.size, "folder") }) { ask = Ask.FILES }
                    LinkRow("Your own server", value = servers?.let { if (it.isEmpty()) "Connect" else it.singleOrNull()?.name ?: countWords(it.size, "server") }) { if (servers.isNullOrEmpty()) onServer(null) else ask = Ask.SERVERS }
                    LinkRow("Backup file", value = savedWords(prefs)) { ask = Ask.BACKUP }
                    LinkRow("Move in from Mihon or Tachiyomi", value = moving.shortWords(), onClick = onMoveIn)
                }
                Section("Yomu") {
                    newer?.let { LinkRow("Yomu ${it.version} is out", value = sizeWords(it.bytes), onClick = onNewer) }
                    if (graph.newer.canAsk) SwitchRow("Tell me about new versions", prefs.tellsNewer, more = "Yomu asks GitHub once a day, and says nothing about you or this phone") { on -> change { it.copy(tellsNewer = on) } }
                    LinkRow("Credits and licenses", onClick = onCredits)
                }
                Text("Yomu ${BuildConfig.VERSION_NAME}. No account, no ads, no tracking.", Type.small, light.soft, Modifier.fillMaxWidth().padding(top = 24.dp), align = TextAlign.Center)
            }
        }
    }

    when (ask) {
        Ask.NOTHING -> {}
        Ask.BACKDROP -> Sheet({ ask = Ask.NOTHING }) {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup().padding(bottom = 24.dp)) {
                SheetTitle("Background")
                PickRow("Black", prefs.backdrop == Backdrop.BLACK) {
                    change { it.copy(backdrop = Backdrop.BLACK) }
                    ask = Ask.NOTHING
                }
                PickRow("Dark gray", prefs.backdrop == Backdrop.DARK_GREY, more = "Moves without smearing on some screens") {
                    change { it.copy(backdrop = Backdrop.DARK_GREY) }
                    ask = Ask.NOTHING
                }
            }
        }
        Ask.KEEP -> Sheet({ ask = Ask.NOTHING }) {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup().padding(bottom = 24.dp)) {
                SheetTitle("Stay ahead", "The number that a new comic starts with when you download it. Yomu remembers what you choose for each one.")
                Counts(Downloads.COUNTS, prefs.stayAhead, start = 16.dp, inMiddle = true) { count ->
                    change { it.copy(stayAhead = count) }
                    ask = Ask.NOTHING
                }
            }
        }
        Ask.FILES -> Sheet({ ask = Ask.NOTHING }) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                SheetTitle("Files and folders")
                for (root in roots.orEmpty()) {
                    // In line with the rows below, which have such a sign as well. What is empty in the button of the cross is its margin.
                    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(48.dp).clip(Shapes.cover).background(light.card), Alignment.Center) { Icon(Icons.folder) }
                        Column(Modifier.weight(1f).padding(start = 16.dp)) {
                            Text(root.name, Type.name)
                            Text("Watched for new chapters", Type.small, light.soft, Modifier.padding(top = 2.dp))
                        }
                        IconButton(Icons.close, "Stop looking into ${root.name}") {
                            // The line with "Undo" stands below the sheet, and a second tap would take it away.
                            ask = Ask.NOTHING
                            if (graph.library.letGo(root)) onNotice(
                                Notice("Comics in ${root.name} leave the library. Their files stay where they are.", "Undo", onGone = { graph.scope.launch { graph.library.forgetFolder(root) } }) {
                                    graph.library.keepFolder(root)
                                },
                            )
                        }
                    }
                }
                if (unchecked > 0) Text(if (unchecked == 1) "1 chapter is still being checked" else "$unchecked chapters are still being checked", Type.small, light.soft, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                AddRows(add) { ask = Ask.NOTHING }
                TakenOut(takenOut) { series ->
                    ask = Ask.NOTHING
                    graph.scope.launch {
                        graph.library.putBack(series.id)
                        onNotice(Notice("${series.title} is back in the library", "Open") { onSeries(series.id) })
                    }
                }
            }
        }
        Ask.SERVERS -> Sheet({ ask = Ask.NOTHING }) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                SheetTitle("Your own server")
                for (server in servers.orEmpty()) LinkRow(server.name, more = server.host) {
                    ask = Ask.NOTHING
                    // To its list, as from the search, because all that can be done about it is there. Who has to sign in first has none.
                    if (graph.downloads.sources.opened.value?.contains(server.id) != false) {
                        graph.finder.forgetShelf()
                        onSource(server.id)
                    } else onServer(server.id)
                }
                LinkRow("Connect another one") {
                    ask = Ask.NOTHING
                    onServer(null)
                }
            }
        }
        Ask.BACKUP -> Sheet({ ask = Ask.NOTHING }) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                SheetTitle("Backup file", "Your library, your place in every chapter, your lists, your history and these settings. No pages, no servers and no sign-ins.")
                if (prefs.kept.to != null) SwitchRow("Keep it up to date", true, more = "Yomu writes it again when you leave, once a day at most", sign = Icons.clock) { graph.keeper.stopSaving() }
                DoRow(Icons.download, "Save a backup file") {
                    ask = Ask.NOTHING
                    backup.save()
                }
                DoRow(Icons.again, "Bring one back", "What you’ve read since it was saved stays") {
                    ask = Ask.NOTHING
                    backup.bringBack()
                }
            }
        }
    }
}

/** Comics that somebody has taken out of the library, and whose files are still where they were. */
@Composable
private fun TakenOut(some: List<Series>, onPutBack: (Series) -> Unit) {
    if (some.isEmpty()) return
    Text("Taken out of the library. Tap one to put it back.", Type.small, light.soft, Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp))
    // In line with the rows above, which have a larger sign.
    for (series in some) Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button) { onPutBack(series) }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 4.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp), Alignment.Center) { Icon(Icons.again) }
        Text(series.title, Type.name, modifier = Modifier.weight(1f))
    }
}

/** What is known about this phone, from the test or from a download that was cut off. */
private fun goingWords(stoppedAt: Long?): String = when {
    stoppedAt == null -> "Not tested"
    stoppedAt == 0L -> "Keeps going"
    DateUtils.isToday(stoppedAt) -> "Stopped at ${clockWords(stoppedAt)}"
    else -> "Stopped on ${DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH).format(Instant.ofEpochMilli(stoppedAt).atZone(ZoneId.systemDefault()))}"
}

/** Three small pages of the comic that somebody came with, one for each light. The third is what the phone makes of it. */
@Composable
private fun Lights(graph: Graph, chosen: Look, onChoose: (Look) -> Unit) {
    val now = light.page
    val shelf by produceState(remember(graph) { graph.known.comics.value }, graph) { value = graph.library.shelf.first() }
    val row = remember(shelf) { shelf?.let { all -> all.firstOrNull { row -> listOf(true, false).any { row.series.light.shade(it).page == now } } ?: all.maxByOrNull { maxOf(it.series.openedAt, it.series.addedAt) } } }
    // Before there is any comic, it is the one whose light the app begins with.
    val free = if (shelf?.isEmpty() == true) freeComics(graph)?.firstOrNull { it.mayCrop && it.scene != null } else null
    val found = if (row != null) graph.library.covers.found(row.series, row.mayCrop, isPlace = false) else graph.shelfPictures.picture(free?.scene?.page, wide = true)?.let(::Found)
    val comic = row?.series?.light ?: ComicLight.PEPPER_AND_CARROT
    val name = row?.series?.title.orEmpty()
    Name("Light", top = 8.dp)
    Row(Modifier.padding(top = 4.dp).selectableGroup(), Arrangement.spacedBy(14.dp)) {
        for ((look, label) in listOf(Look.FULL to "Full", Look.DIMMED to "Dimmed", Look.PHONE to "Like the phone")) {
            val on = look == chosen
            Column(Modifier.weight(1f, fill = false).width(128.dp).selectable(on, role = Role.RadioButton) { onChoose(look) }.semantics(mergeDescendants = true) { contentDescription = label }, Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                val white = light.text
                Box(
                    Modifier.fillMaxWidth().height(132.dp).drawBehind {
                        if (!on) return@drawBehind
                        val (out, thick) = 3.dp.toPx() to 2.5.dp.toPx()
                        val away = out + thick / 2
                        drawRoundRect(white, Offset(-away, -away), Size(size.width + 2 * away, size.height + 2 * away), CornerRadius(20.dp.toPx() + away), Stroke(thick))
                    }.clip(Shapes.card).edge(),
                ) {
                    if (look != Look.DIMMED) SmallPage(comic, found, name, dim = false, Modifier)
                    if (look != Look.FULL) SmallPage(comic, found, name, dim = true, if (look == Look.PHONE) Modifier.clip(EndHalf) else Modifier)
                }
                // Three of them share the width of a phone, and no word may break.
                Text(label, Type.chip.upTo(1.3f), if (on) light.text else light.soft, Modifier.clearAndSetSemantics {}, align = TextAlign.Center)
            }
        }
    }
    val about = when (chosen) {
        Look.FULL -> "Colors come from the comic you’re reading."
        Look.DIMMED -> "Darker pages and the strongest contrast. Good at night and in bright sun."
        Look.PHONE -> "Dimmed whenever your phone is in dark mode."
    }
    Text(about, Type.small, light.soft, Modifier.padding(start = 18.dp, end = 18.dp, top = 12.dp))
}

/** A page as this app draws it, small: its picture, that melts into the color, and the one thing to press. */
@Composable
private fun SmallPage(comic: ComicLight, found: Found?, name: String, dim: Boolean, modifier: Modifier) = CompositionLocalProvider(LocalDim provides dim) {
    Lit(comic) {
        Box(modifier.fillMaxSize().page()) {
            if (found?.picture != null) Image(found.picture, null, Modifier.fillMaxWidth().height(97.dp).melts(0.dp, 61.dp), alignment = LookAt(), contentScale = ContentScale.Crop)
            else if (found != null) FittedText(name, Modifier.fillMaxWidth().height(97.dp).padding(start = 10.dp, end = 10.dp, top = 10.dp).clearAndSetSemantics {}, SMALL_NAMES, light.lamp)
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp).size(60.dp, 14.dp).background(light.lamp, Shapes.round))
        }
    }
}

private val SMALL_NAMES = listOf(44, 36, 30, 26, 22, 19, 16)

private val EndHalf = GenericShape { size, direction ->
    val start = if (direction == LayoutDirection.Rtl) 0f else size.width / 2
    addRect(Rect(start, 0f, start + size.width / 2, size.height))
}

/** What the settings below it have in common. It is quiet, because they are what somebody looks for. */
@Composable
private fun Name(title: String, top: Dp = 28.dp) = Heading(title, Type.chip, light.soft, Modifier.padding(start = 18.dp, top = top, bottom = 8.dp))

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Name(title)
    CompositionLocalProvider(LocalSide provides 18.dp) { Group(content = content) }
}
