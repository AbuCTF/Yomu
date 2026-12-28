package io.github.abuctf.yomu.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.BuildConfig
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.downloads.Says
import io.github.abuctf.yomu.library.sizeWords
import io.github.abuctf.yomu.library.wide
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.Group
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.LinkRow
import io.github.abuctf.yomu.look.LocalSide
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.TopBar
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.edges
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.search.show
import kotlinx.coroutines.delay
import yomu.sources.release.Change

/** What is different in a newer Yomu, how large it is, and where it is. */
@Composable
fun NewerScreen(graph: Graph, onBack: () -> Unit) {
    val found by graph.newer.release.collectAsStateWithLifecycle()
    val browser = LocalUriHandler.current
    val release = found ?: return LaunchedEffect(Unit) {
        // It is read from the phone in a moment, unless somebody has the newest one by now.
        delay(1000)
        onBack()
    }
    Column(Modifier.fillMaxSize().page().windowInsetsPadding(WindowInsets.safeDrawing)) {
        TopBar("Update", onBack)
        val scroll = rememberScrollState()
        Column(Modifier.fillMaxWidth().edges(scroll, top = true).verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 672.dp).padding(start = 16.dp, end = 16.dp, bottom = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Says("Yomu ${release.version} is out", "You have ${BuildConfig.VERSION_NAME}. Your comics, places and settings stay.", lines = 1)
                Button("Download it, ${sizeWords(release.bytes)}", Modifier.padding(top = 20.dp).wide(), icon = Icons.download) { browser.show(release.file) }
                Text("Your browser downloads it. Open the file there, and Android asks before it updates Yomu.", Type.small, light.soft, Modifier.padding(horizontal = 16.dp, vertical = 12.dp), align = TextAlign.Center)
                if (release.changes.isNotEmpty()) {
                    Heading("What’s new", Type.chip, light.soft, Modifier.fillMaxWidth().padding(start = 18.dp, top = 16.dp, bottom = 8.dp))
                    // The same part of the app can come up in several versions.
                    Group { for ((part, some) in release.changes.groupBy { it.part }) Changed(part, some) }
                }
                CompositionLocalProvider(LocalSide provides 18.dp) { Group(Modifier.padding(top = 16.dp)) { LinkRow("Read about it on GitHub") { browser.show(release.page) } } }
            }
        }
    }
}

@Composable
private fun Changed(part: String?, some: List<Change>) = Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp), Arrangement.spacedBy(8.dp)) {
    // The first one belongs to the name, and the others stand apart from it, or they would read as one text.
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (part != null) Text(part.capital(), Type.name)
        Text(some.first().what.capital(), Type.small, light.soft)
    }
    for (change in some.drop(1)) Text(change.what.capital(), Type.small, light.soft)
}

private fun String.capital() = replaceFirstChar { it.uppercaseChar() }
