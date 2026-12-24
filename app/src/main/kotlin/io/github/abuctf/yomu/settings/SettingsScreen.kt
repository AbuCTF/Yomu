package io.github.abuctf.yomu.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.BuildConfig
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Backdrop
import io.github.abuctf.yomu.look.Choice
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.IconButton
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LinkRow
import io.github.abuctf.yomu.look.Look
import io.github.abuctf.yomu.look.PickRow
import io.github.abuctf.yomu.look.SwitchRow
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.reader.Sheet
import kotlinx.coroutines.launch

private enum class Ask { NOTHING, END, BACKDROP, CREDITS }

@Composable
fun SettingsScreen(graph: Graph, onStorage: () -> Unit, onKeepGoing: () -> Unit, onBack: () -> Unit, onNotice: (Notice) -> Unit) {
    val prefs by graph.settings.prefs.collectAsStateWithLifecycle()
    val roots by graph.library.roots.collectAsStateWithLifecycle(emptyList())
    val unchecked by graph.library.unchecked.collectAsStateWithLifecycle(0)
    var ask by remember { mutableStateOf(Ask.NOTHING) }
    val change = graph.settings::change

    Column(Modifier.fillMaxSize().background(ink.ground).windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())) {
        TopBar("Settings", onBack)
        Column(Modifier.widthIn(max = 600.dp).padding(bottom = 24.dp)) {
            Section("Look")
            Choice(listOf(Triple(Look.PHONE, "Phone", null), Triple(Look.DAY, "Day", null), Triple(Look.NIGHT, "Night", null)), prefs.look, Modifier.padding(horizontal = 16.dp)) { look -> change { it.copy(look = look) } }

            Section("Reading")
            LinkRow("End of a chapter", value = if (prefs.flow) "Flow on" else "Pull to go on") { ask = Ask.END }
            LinkRow("Background", value = if (prefs.backdrop == Backdrop.BLACK) "Black" else "Dark grey") { ask = Ask.BACKDROP }
            SwitchRow("Volume keys move the page", prefs.volumeKeys) { on -> change { it.copy(volumeKeys = on) } }
            SwitchRow("Keep the screen on", prefs.keepScreenOn) { on -> change { it.copy(keepScreenOn = on) } }
            SwitchRow("Stay upright", prefs.stayUpright) { on -> change { it.copy(stayUpright = on) } }

            Section("Downloads")
            SwitchRow("Only on Wi-Fi", prefs.onlyWifi) { on -> change { it.copy(onlyWifi = on) } }
            SwitchRow("Get new chapters too", prefs.newToo, more = "For the next series you download. Each series has its own switch") { on -> change { it.copy(newToo = on) } }
            SwitchRow("Ask ${graph.finder.lookupName} when you search", prefs.lookup, more = "It gets the words you type, and knows other names and official links") { on -> change { it.copy(lookup = on) } }
            LinkRow("Storage", more = "What the downloads take up", onClick = onStorage)
            LinkRow("Background downloads", more = "What to do if your phone stops them", onClick = onKeepGoing)

            Section("Your library")
            for (root in roots) {
                Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(root.name)
                        Text("New chapters in this folder show up by themselves", Type.small, ink.second)
                    }
                    IconButton(Icons.close, "Stop looking into ${root.name}", color = ink.third) {
                        graph.scope.launch { graph.library.forgetFolder(root) }
                        onNotice(Notice("Yomu no longer looks into ${root.name}. Its files stay where they are."))
                    }
                }
            }
            if (roots.isEmpty()) Text("No folder picked yet", color = ink.second, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            if (unchecked > 0) Text(if (unchecked == 1) "1 chapter is still being checked" else "$unchecked chapters are still being checked", Type.small, ink.second, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))

            Section("About")
            LinkRow("Made with", value = "Fonts and libraries") { ask = Ask.CREDITS }
            Text("Yomu ${BuildConfig.VERSION_NAME}. It has no account, no ads and no tracking. It only uses the internet to search and to download.", Type.small, ink.second, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }

    when (ask) {
        Ask.NOTHING -> {}
        Ask.END -> Sheet({ ask = Ask.NOTHING }) {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup().padding(bottom = 24.dp)) {
                Heading("End of a chapter", modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                PickRow("Pull to go on", !prefs.flow, more = "A panel says what comes next. Pull once more, or tap") {
                    change { it.copy(flow = false) }
                    ask = Ask.NOTHING
                }
                PickRow("Flow on", prefs.flow, more = "The next chapter follows right below") {
                    change { it.copy(flow = true) }
                    ask = Ask.NOTHING
                }
            }
        }
        Ask.BACKDROP -> Sheet({ ask = Ask.NOTHING }) {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup().padding(bottom = 24.dp)) {
                Heading("Background", modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
                PickRow("Black", prefs.backdrop == Backdrop.BLACK) {
                    change { it.copy(backdrop = Backdrop.BLACK) }
                    ask = Ask.NOTHING
                }
                PickRow("Dark grey", prefs.backdrop == Backdrop.DARK_GREY, more = "Moves without smearing on some screens") {
                    change { it.copy(backdrop = Backdrop.DARK_GREY) }
                    ask = Ask.NOTHING
                }
            }
        }
        Ask.CREDITS -> Sheet({ ask = Ask.NOTHING }) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 32.dp), Arrangement.spacedBy(16.dp)) {
                Heading("Made with")
                Credit("Archivo", "The typeface, by Omnibus-Type. SIL Open Font License 1.1")
                Credit("AndroidX and Jetpack Compose", "The Android Open Source Project. Apache License 2.0")
                Credit("Kotlin, coroutines and serialization", "JetBrains. Apache License 2.0")
                Credit("OkHttp and Okio", "Square. Apache License 2.0")
                Credit("MangaBaka", "The titles and official links in the search come from mangabaka.org")
                Credit("Yomu itself", "MIT License. The code is at github.com/AbuCTF/Yomu")
            }
        }
    }
}

@Composable
private fun Credit(name: String, more: String) = Column {
    Text(name, Type.strong)
    Text(more, Type.small, ink.second)
}

@Composable
private fun Section(title: String) = Heading(title, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 12.dp))
