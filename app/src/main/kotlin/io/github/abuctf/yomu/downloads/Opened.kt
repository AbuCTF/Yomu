package io.github.abuctf.yomu.downloads

import android.net.Uri
import io.github.abuctf.yomu.Graph
import io.github.abuctf.yomu.Notice
import io.github.abuctf.yomu.data.Chapter
import io.github.abuctf.yomu.data.Kind
import io.github.abuctf.yomu.data.SeriesRow
import io.github.abuctf.yomu.library.sizeWords
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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

/** All of them. [Opened.isWhole] if its comic has nothing else. Most phones have none, and then the library isn't looked through. */
suspend fun openedFiles(graph: Graph, shelf: List<SeriesRow>): List<Opened> = withContext(Dispatchers.IO) {
    val files = graph.library.files.opened.listFiles { file -> file.extension == "cbz" && file !in filesLeaving.value }.orEmpty().associateByTo(HashMap()) { Uri.fromFile(it).toString() }
    val found = ArrayList<Opened>()
    for (row in shelf) {
        if (files.isEmpty()) break
        val chapters = graph.library.chaptersNow(row.series.id)
        val isWhole = chapters.all { it.kind != Kind.DOWNLOAD && it.place.startsWith("file:") }
        for (chapter in chapters) if (chapter.kind != Kind.DOWNLOAD) files.remove(chapter.place)?.let { found += Opened(it, chapter, isWhole) }
    }
    (found + files.values.map { Opened(it) }).sortedBy { it.name.lowercase() }
}

/** Somebody has opened it again, so it stays. [place] is where its chapter says it is. */
fun keepOpened(place: String) = _filesLeaving.update { all -> all.filterNotTo(HashSet()) { Uri.fromFile(it).toString() == place } }

/** They leave the library at once, and the phone when the line at the bottom has left without "Undo". */
fun removeOpened(graph: Graph, some: List<Opened>, onNotice: (Notice) -> Unit) {
    val library = graph.library
    val files = some.mapTo(HashSet()) { it.file }
    _filesLeaving.update { it + files }
    val whole = some.filter { it.isWhole }.mapNotNullTo(HashSet()) { it.chapter?.seriesId }
    graph.scope.launch {
        // One that keeps another file stays in the library.
        val gone = whole.filter { id -> library.chaptersNow(id).all { chapter -> some.any { it.chapter?.id == chapter.id } } }
        for (id in gone) library.remove(id)
        val words = "${some.singleOrNull()?.name ?: countWords(some.size, "file")} removed, ${sizeWords(some.sumOf { it.bytes })}"
        onNotice(
            Notice(words, "Undo", onGone = {
                graph.scope.launch {
                    withContext(Dispatchers.IO) { for (one in some) if (one.file in _filesLeaving.value) one.file.delete() }
                    library.lookAgain()
                    _filesLeaving.update { it - files }
                }
            }) {
                graph.scope.launch {
                    for (id in gone) library.putBack(id)
                    _filesLeaving.update { it - files }
                }
            },
        )
    }
}
