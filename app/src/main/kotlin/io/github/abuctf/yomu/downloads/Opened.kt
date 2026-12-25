package io.github.abuctf.yomu.downloads

import android.net.Uri
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.Removed
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.State
import io.github.abuctf.yomu.library.sizeWords
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The copy of a file that another app has handed over, with its [chapter] in the library. Without one, nobody could reach it any more. */
class Opened(val file: File, val chapter: Chapter? = null, val isWhole: Boolean = false) {
    val name get() = file.name.substringBeforeLast('.')
    val bytes = file.length()
}

/** Those that "Undo" can still bring back. They aren't counted any more, even if somebody leaves the storage and comes back to it. */
private val _filesLeaving = MutableStateFlow(emptySet<File>())
val filesLeaving: StateFlow<Set<File>> = _filesLeaving

/** All of them. [Opened.isWhole] if its comic has nothing else. Only comics that have one are looked into, so this is quick in a large library too. */
suspend fun openedFiles(graph: Graph): List<Opened> = withContext(Dispatchers.IO) {
    val files = graph.library.files.opened.listFiles { file -> file.extension == "cbz" && file !in filesLeaving.value }.orEmpty()
    if (files.isEmpty()) return@withContext emptyList()
    val known = graph.library.filesNow().filter { !it.hidden }.associateBy { it.place }
    val whole = HashMap<Long, Boolean>()
    files.map { file ->
        val chapter = known[Uri.fromFile(file).toString()]?.let { graph.library.chapterNow(it.id) }
        Opened(file, chapter, chapter != null && whole.getOrPut(chapter.seriesId) { graph.library.chaptersNow(chapter.seriesId).all { it.kind != Kind.DOWNLOAD && it.place.startsWith("file:") } })
    }.sortedBy { it.name.lowercase() }
}

/** Somebody has opened it again, so it stays. [place] is where its chapter says it is. */
fun keepOpened(place: String) = _filesLeaving.update { all -> all.filterNotTo(HashSet()) { Uri.fromFile(it).toString() == place } }

/** They leave the library at once, and the phone when the line at the bottom has left without "Undo". */
fun removeOpened(graph: Graph, all: List<Opened>, onNotice: (Notice) -> Unit) {
    // A second tap can come before the list has heard of the first one.
    val before = _filesLeaving.getAndUpdate { it + all.map { one -> one.file } }
    val some = all.filter { it.file !in before }
    if (some.isEmpty()) return
    val library = graph.library
    val files = some.mapTo(HashSet()) { it.file }
    val whole = some.filter { it.isWhole }.mapNotNullTo(HashSet()) { it.chapter?.seriesId }
    graph.scope.launch {
        // One that keeps another file stays in the library. Those that were removed one by one before this don't keep it there.
        val going = _filesLeaving.value.mapTo(HashSet()) { Uri.fromFile(it).toString() }
        val gone = whole.filter { id -> library.chaptersNow(id).all { it.place in going || it.state == State.GONE } }
        for (id in gone) library.remove(id)
        val removed = Removed(some.size, some.sumOf { it.bytes }, what = "file") {
            for (id in gone) library.putBack(id)
            _filesLeaving.update { it - files }
        }
        val words = some.singleOrNull()?.let { "${it.name} removed, ${sizeWords(it.bytes)}" } ?: removed.words()
        onNotice(
            Notice(words, "Undo", onGone = {
                graph.scope.launch {
                    withContext(Dispatchers.IO) { for (one in some) if (one.file in _filesLeaving.value) one.file.delete() }
                    library.lookAgain()
                    _filesLeaving.update { it - files }
                }
            }, removed = removed),
        )
    }
}
