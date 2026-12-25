package yomu.sources

import java.security.MessageDigest
import yomu.source.Chapter

/** Short fingerprint of a chapter list. Changes when a chapter is added, removed, moved, renamed or replaced. */
internal fun List<Chapter>.marker(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (chapter in this) {
        val line = listOf(chapter.key.chapter, chapter.title, chapter.number, chapter.volume, chapter.revision, chapter.pageCount)
        digest.update(line.joinToString("\u001F").encodeToByteArray())
        digest.update(0x1E)
    }
    return digest.digest().take(12).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
}
