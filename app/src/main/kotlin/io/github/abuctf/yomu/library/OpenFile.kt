package io.github.abuctf.yomu.library

import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.FullPhoneException
import io.github.abuctf.yomu.data.OpenException
import io.github.abuctf.yomu.data.OpenTrouble
import io.github.abuctf.yomu.downloads.keepOpened
import io.github.abuctf.yomu.look.BigText
import io.github.abuctf.yomu.look.Button
import io.github.abuctf.yomu.look.ButtonKind
import io.github.abuctf.yomu.look.Heading
import io.github.abuctf.yomu.look.PlaceLine
import io.github.abuctf.yomu.look.Sheet
import io.github.abuctf.yomu.look.Text
import io.github.abuctf.yomu.look.light
import io.github.abuctf.yomu.look.page
import io.github.abuctf.yomu.look.rememberProgress
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What came of a file that another app has handed over. */
private sealed interface Opens {
    /** [got] of [size] bytes are copied. The size is 0 if the other app doesn't say it. */
    data class Copies(val got: Long, val size: Long) : Opens
    data class Fails(val words: String, val needsSpace: Boolean = false) : Opens
}

/** Copies [file] and opens it, with its name on the screen for as long as that takes. [onChapter] gets what it became in the library, and [onEnd] comes when there is nothing to open. */
@Composable
fun OpenFile(graph: Graph, file: Uri, onChapter: (Chapter) -> Unit, onStorage: () -> Unit, onEnd: () -> Unit) {
    val context = LocalContext.current
    var full by remember(file) { mutableStateOf("") }
    var now by remember(file) { mutableStateOf<Opens>(Opens.Copies(0, 0)) }
    var isSlow by remember(file) { mutableStateOf(false) }
    val done by rememberUpdatedState(onChapter)
    LaunchedEffect(file) {
        val files = graph.library.files
        launch {
            delay(400)
            isSlow = true
        }
        // The other app can take its time with every answer.
        val (title, size) = withContext(Dispatchers.IO) { files.nameOf(file).orEmpty() to files.sizeOf(file) }
        full = title
        now = Opens.Copies(0, size)
        val free = withContext(Dispatchers.IO) { files.free() }
        if (size > free) {
            now = Opens.Fails("It needs ${sizeWords(size)}, and ${sizeWords(free)} are free.", needsSpace = true)
            return@LaunchedEffect
        }
        try {
            val id = graph.library.openFile(file) { got -> now = Opens.Copies(got, size) }
            graph.library.chapterNow(id)?.let {
                keepOpened(it.place)
                done(it)
            }
        } catch (e: IOException) {
            now = withContext(Dispatchers.IO) { why(context, file, e, files.free()) }
        } catch (_: SQLiteException) {
            // The copy has just fitted, and then there was no room to write it down.
            now = withContext(Dispatchers.IO) { needsRoom(files.free()) }
        }
    }
    BackHandler(onBack = onEnd)
    // It takes every touch. What lies below it can't be seen, and must not move.
    Column(Modifier.fillMaxSize().page().pointerInput(Unit) {}.windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = EDGE, vertical = 16.dp).semantics { paneTitle = "Opening a file" }, horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        BigText(full.substringBeforeLast('.'), Modifier.widthIn(max = 480.dp), listOf(46, 40, 34, 30), line = 0.915f)
        val copies = now as? Opens.Copies
        // Most files are there before anybody could read this.
        if (isSlow && copies != null) {
            Text(if (copies.size > 0 && copies.got > 0) "Opening, ${megabytes(copies.got)} of ${sizeWords(copies.size)}" else "Opening", color = light.soft, modifier = Modifier.padding(top = 12.dp), align = TextAlign.Center)
            val at = rememberProgress(file, if (copies.size > 0) copies.got / copies.size.toFloat() else 0f)
            if (copies.size > 0) PlaceLine({ at.value }, Modifier.wide().padding(top = 16.dp).height(6.dp))
        }
        Spacer(Modifier.weight(1f))
        if (isSlow && copies != null) Button("Stop", Modifier.wide(), kind = ButtonKind.QUIET, onClick = onEnd)
    }
    Sheet(now as? Opens.Fails, onEnd) { fails ->
        Column(Modifier.fillMaxWidth().padding(start = EDGE, end = EDGE, bottom = 16.dp), Arrangement.spacedBy(8.dp)) {
            Heading(full.ifEmpty { "This file can’t be opened" }, modifier = Modifier.fillMaxWidth(), lines = 3, align = TextAlign.Center)
            Text(fails.words, color = light.soft, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp), align = TextAlign.Center)
            if (fails.needsSpace) Button("Open Storage", Modifier.fillMaxWidth()) {
                onEnd()
                onStorage()
            }
            Button("Close", Modifier.fillMaxWidth(), kind = ButtonKind.QUIET, onClick = onEnd)
        }
    }
}

/** "31" for the first half of "31 of 180 MB". */
private fun megabytes(bytes: Long) = "${bytes / 1_000_000}"

/** In words that say what to do about it. The file itself tells what it is, because many a CBR is called CBZ. */
private fun why(context: Context, file: Uri, e: IOException, free: Long): Opens.Fails {
    // What was copied until then is gone again, so the phone may have more room now than the file has found.
    if (e is FullPhoneException) return needsRoom(free)
    return Opens.Fails(
        when ((e as? OpenException)?.trouble) {
            OpenTrouble.NOT_A_COMIC -> if (isRar(context, file)) "This is a CBR file. Yomu reads CBZ and ZIP." else "This isn’t a comic that Yomu knows. It reads CBZ and ZIP."
            OpenTrouble.EMPTY -> "There are no pictures in this file."
            OpenTrouble.LOCKED -> "It’s locked with a password."
            OpenTrouble.UNREADABLE -> "The file is damaged. Try to get it again."
            else -> if (free < 10_000_000) return needsRoom(free) else "The other app didn’t hand the file over. Save it to the phone first, then open it from there."
        },
    )
}

private fun needsRoom(free: Long) = Opens.Fails("It needs more space, and ${sizeWords(free)} are free.", needsSpace = true)

private fun isRar(context: Context, file: Uri): Boolean = try {
    context.contentResolver.openInputStream(file)?.use { from -> ByteArray(4).let { from.read(it) == 4 && it.decodeToString() == "Rar!" } } == true
} catch (_: IOException) {
    false
} catch (_: RuntimeException) {
    false
}
