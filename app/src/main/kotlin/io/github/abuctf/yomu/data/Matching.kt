package io.github.abuctf.yomu.data

import android.net.Uri
import android.provider.DocumentsContract
import yomu.comic.FoundChapter

/** A file that was found, and the key of the series that its folder or name speaks for. */
internal class FoundFile(val seriesKey: String, val chapter: FoundChapter<Doc>) {
    val document = documentOf(chapter.ref.uri)
    val kind get() = kindOf(chapter)
    val bytes get() = chapter.ref.bytes

    /** Kept by Yomu itself, because another app only lent it. */
    val isCopy get() = document.startsWith("file:")
}

/**
 * Which of the files that were found Yomu knows already, by their documents.
 *
 * What was read hangs on this, so it goes over everything at once, the surest first. Only then can a file take the place
 * of another one because it has the same number, see [Library].
 */
internal fun whichIsWhich(found: List<FoundFile>, known: List<KnownFile>): Map<String, KnownFile> {
    val claims = HashMap<String, KnownFile>()
    val taken = HashSet<Long>()
    fun claim(file: FoundFile, row: KnownFile) {
        claims[file.document] = row
        taken += row.id
    }

    // The same document, wherever it is in the library. If it is there twice, the one that works.
    val byDocument = known.groupBy { documentOf(it.place) }
    fun FoundFile.sameDocument(fits: (KnownFile) -> Boolean) = byDocument[document].orEmpty().filter { it.id !in taken && fits(it) }
        .minWithOrNull(compareBy({ it.state == State.GONE }, { it.hidden }, { it.seriesKey != seriesKey }))
    for (file in found) file.sameDocument { it.bytes == file.bytes || it.bytes <= 0 || file.bytes <= 0 }?.let { claim(file, it) }

    // Somebody moved it: the same name and the same size.
    val gone = known.filter { it.state == State.GONE && it.bytes > 0 }
    val byName = gone.groupBy { Triple(it.fileName, it.bytes, it.kind) }
    for (file in found) {
        if (file.document in claims) continue
        val rows = byName[Triple(file.chapter.fileName, file.bytes, file.kind)].orEmpty().filter { it.id !in taken }
        (rows.firstOrNull { it.seriesKey == file.seriesKey } ?: rows.firstOrNull())?.let { claim(file, it) }
    }

    // Somebody renamed it: the same number and the same size, and there is no other file it could be.
    val byNumber = gone.filter { it.id !in taken }.groupBy { Triple(it.number, it.bytes, it.kind) }
    for ((what, files) in found.filter { it.document !in claims }.groupBy { Triple(it.chapter.name.number, it.bytes, it.kind) }) {
        val row = byNumber[what]?.singleOrNull() ?: continue
        files.singleOrNull()?.let { claim(it, row) }
    }

    // Another file under the old name: a better one, if the old one didn't turn up anywhere else.
    for (file in found) if (file.document !in claims) file.sameDocument { true }?.let { claim(file, it) }
    return claims
}

/** The same document has another address in each folder that was picked. This one stays the same. */
internal fun documentOf(place: String): String {
    val uri = Uri.parse(place)
    val id = if (uri.scheme == "content") runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() else null
    return if (id == null) place else "${uri.authority} $id"
}

internal fun kindOf(chapter: FoundChapter<Doc>) = if (chapter.isFolder) Kind.FOLDER else Kind.ZIP
