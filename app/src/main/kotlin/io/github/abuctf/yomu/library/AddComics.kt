package io.github.abuctf.yomu.library

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Added
import io.github.abuctf.yomu.data.Root
import io.github.abuctf.yomu.downloads.countWords
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.Icon
import io.github.abuctf.yomu.look.Icons
import io.github.abuctf.yomu.look.NeedsYouMark
import io.github.abuctf.yomu.look.Shapes
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.SheetTitle
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.Type
import io.github.abuctf.yomu.look.ink
import io.github.abuctf.yomu.look.light
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class AddActions(val folder: () -> Unit, val files: () -> Unit)

private val NO_PICKER = Notice("This phone has no app to pick files with. Install a file manager first.")

/** Android's own pickers, and what came of it as a line at the bottom. Without [onSeries] whoever picks a folder stays where they are. */
@Composable
fun rememberAdd(graph: Graph, onSeries: ((Long) -> Unit)?, onNotice: (Notice) -> Unit): AddActions {
    val library = graph.library
    fun tell(added: Added): Unit = onNotice(
        when (added) {
            Added.Forgotten -> return
            is Added.Done -> Notice(added.words(), "Open".takeIf { added.series.size == 1 && onSeries != null }) { onSeries?.invoke(added.firstSeries) }
            is Added.Nothing -> Notice(if (!added.whole) "That folder is still loading. Yomu looks again the next time you open it." else if (added.other > 0) "Those are CBR or other files that Yomu can’t read. Save them as CBZ first." else "No comics there. Yomu reads CBZ, ZIP and folders of pictures.")
            Added.TooMany -> Notice("Too many files for Android to keep open for one app. Pick the folder they are in instead.")
            Added.NoAccess -> Notice("Android didn’t give Yomu access to that. Try picking it again.")
        },
    )
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) graph.scope.launch {
            val added = library.addFolder(uri, shows = onSeries != null)
            // That there was nothing in it stands in the library until somebody has read it.
            if (onSeries == null || added !is Added.Nothing || !added.whole || added.other > 0) tell(added)
        }
    }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) graph.scope.launch { tell(library.addFiles(uris)) } }
    // File managers don't agree on a type for CBZ. Some know none, so anything can be picked, and Yomu says so if it can't be read.
    return AddActions(folder = { runCatching { pickFolder.launch(null) }.onFailure { onNotice(NO_PICKER) } }, files = { runCatching { pickFiles.launch(arrayOf("*/*")) }.onFailure { onNotice(NO_PICKER) } })
}

internal fun Added.Done.words(): String {
    val chapters = if (newChapters == 1) "1 new chapter" else "$newChapters new chapters"
    val name = if (series.size == 1) series.first() else countWords(series.size, "comic")
    val left = when (other) {
        0 -> ""
        1 -> ". Yomu can’t read 1 other, a CBR or the like. Save it as CBZ first."
        else -> ". Yomu can’t read $other others, CBR or the like. Save them as CBZ first."
    }
    val more = if (whole) left else "${left.ifEmpty { "." }} The folder is still loading, and Yomu looks again the next time you open it"
    return (if (newChapters == 0) "$name ${if (series.size == 1) "was" else "were"} already in your library" else "$name, $chapters") + more
}

/** The files of a comic are still there, but Android doesn’t show them to Yomu anymore. As soon as the folder was picked again they are back, with all that was read of them. */
@Composable
internal fun LostFolder(graph: Graph, lost: Root, onNotice: (Notice) -> Unit, modifier: Modifier = Modifier) = TellingRow(lost.words(graph), modifier, "Pick it again", rememberAdd(graph, onSeries = null, onNotice).folder, onClose = null)

/** The same in the place of the main button, if the next chapter is in there. */
@Composable
internal fun PickAgain(graph: Graph, lost: Root, onNotice: (Notice) -> Unit) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Button("Pick the folder again", Modifier.fillMaxWidth(), Icons.folder, onClick = rememberAdd(graph, onSeries = null, onNotice).folder)
    Text(lost.words(graph), Type.small, light.soft, Modifier.padding(top = 8.dp), align = TextAlign.Center)
}

@Composable
private fun Root.words(graph: Graph): String {
    val looking by graph.library.looking.collectAsStateWithLifecycle()
    val picked by graph.library.picked.collectAsStateWithLifecycle()
    // Another one may be looked through right now.
    val now = looking.takeIf { picked.firstOrNull() == name }
    var last by remember { mutableStateOf<Int?>(null) }
    // When its files are back this leaves, and until then it doesn’t say once more that Yomu can’t look into it.
    LaunchedEffect(now) {
        if (now == null) delay(500)
        last = now
    }
    return (now ?: last)?.let { "Looking through the folder" + if (it > 0) ", ${countWords(it, "file")} so far" else "" } ?: "Yomu can’t look into the folder $name anymore."
}

@Composable
fun AddSheet(add: AddActions, onServer: (() -> Unit)? = null, isOpen: Boolean = true, onMoveIn: (() -> Unit)? = null, onClose: () -> Unit) = Sheet(Unit.takeIf { isOpen }, onClose) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        SheetTitle("Add comics")
        AddRows(add, onClose)
        if (onServer != null) IconRow(Icons.server, "Connect your own server", "Komga, Kavita or an OPDS address") {
            onClose()
            onServer()
        }
        if (onMoveIn != null) IconRow(Icons.book, "Move in from Mihon or Tachiyomi", "With a backup file from there") {
            onClose()
            onMoveIn()
        }
    }
}

/** The two ways to add comics that are on this phone. From Android 11 on it gives no app the folder where most of them are, and only says so after somebody has picked it. */
@Composable
fun AddRows(add: AddActions, onClose: () -> Unit) {
    val more = if (Build.VERSION.SDK_INT >= 30) " Android doesn’t give apps the Download folder itself, so make a folder in it, or pick the files." else ""
    IconRow(Icons.folder, "Pick a folder", "One comic or a whole shelf. New chapters show up by themselves.$more") {
        onClose()
        add.folder()
    }
    IconRow(Icons.file, "Pick single files", "CBZ or ZIP") {
        onClose()
        add.files()
    }
}

/** A way to somewhere, with a picture of what is there. */
@Composable
fun IconRow(icon: ImageVector, title: String, more: String, ground: Color = light.card, needsYou: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(16.dp),
        Alignment.CenterVertically,
    ) {
        Box(Modifier.size(48.dp).clip(Shapes.cover).background(ground), Alignment.Center) { Icon(icon) }
        Column(Modifier.weight(1f)) {
            Text(title, Type.name)
            Text(more, Type.small, if (needsYou) light.text else light.soft, Modifier.padding(top = 2.dp))
        }
        if (needsYou) NeedsYouMark(description = null) else Icon(Icons.right, modifier = Modifier.ink(end = 7.5.dp))
    }
}
