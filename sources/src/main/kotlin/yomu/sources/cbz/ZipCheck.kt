package yomu.sources.cbz

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import yomu.source.OtherFile
import yomu.sources.cbz.LocalComic.Companion.broken

/**
 * One file as the table of contents describes it.
 *
 * @property at where its header starts
 */
internal class ZipItem(
    val key: String,
    val name: ByteArray,
    val saysUtf8: Boolean,
    val method: Int,
    val crc: Long,
    val packed: Long,
    val size: Long,
    val at: Long,
)

/** Reads the file's table of contents. Says why when it cannot: a password, a RAR file and a download cut short are not the same. */
internal fun readTable(raw: RandomAccessFile, maxFiles: Int): List<ZipItem> {
    val head = raw.bytes(0, minOf(raw.length(), 8).toInt())
    when {
        head.starts("Rar!") -> throw OtherFile("This is a RAR file, whatever its name says. Yomu reads ZIP files, so convert it to CBZ first")
        head.starts("7z\u00BC\u00AF") -> throw OtherFile("This is a 7-Zip file, whatever its name says. Yomu reads ZIP files, so convert it to CBZ first")
        head.starts("%PDF") -> throw OtherFile("This is a PDF file, whatever its name says")
    }
    val tailSize = minOf(raw.length(), END_SIZE + 0xFFFFL).toInt()
    val tailStart = raw.length() - tailSize
    val tail = raw.bytes(tailStart, tailSize)
    // The table's end mark is at the very end of the file, followed only by a comment.
    val end = (tailSize - END_SIZE downTo 0).firstOrNull { tail.getInt(it) == END && it + END_SIZE + tail.short(it + 20) <= tailSize }
        ?: throw broken("This is not a CBZ file, or its end is missing. If it was downloaded, download it again")
    var files = tail.short(end + 10).toLong()
    var size = tail.int(end + 12)
    var tableAt = tail.int(end + 16)
    var tableEnd = tailStart + end
    // Files past 4 GB or 65,535 entries keep the real numbers in a second mark.
    if (end >= LOCATOR_SIZE && tail.getInt(end - LOCATOR_SIZE) == LOCATOR) {
        val at = tail.getLong(end - LOCATOR_SIZE + 8)
        if (at < 0 || at + BIG_END_SIZE > raw.length()) throw damaged()
        val big = raw.bytes(at, BIG_END_SIZE)
        if (big.getInt(0) != BIG_END) throw damaged()
        files = big.getLong(32)
        size = big.getLong(40)
        tableAt = big.getLong(48)
        tableEnd = at
    }
    if (size < 0 || size > tableEnd) throw damaged()
    if (files !in 0..maxFiles || size > maxFiles * 1024L) throw tooMany()
    // Addresses count from the start of the ZIP, and something may have been put in front of it.
    val front = tableEnd - size - tableAt
    if (tableAt < 0 || front < 0) throw damaged()
    val table = raw.bytes(tableEnd - size, size.toInt())
    val items = mutableListOf<ZipItem>()
    var at = 0
    while (at < table.limit()) {
        if (at + ENTRY_SIZE > table.limit() || table.getInt(at) != ENTRY) throw damaged()
        // The count above is only what the file claims.
        if (items.size >= maxFiles) throw tooMany()
        val flags = table.short(at + 8)
        if (flags and 1 != 0) throw OtherFile("This file is locked with a password. Unpack it on a computer first")
        val method = table.short(at + 10)
        // 0 is stored and 8 is deflate, the two Java can undo.
        if (method != 0 && method != 8) {
            throw OtherFile("This file is packed in a way Yomu cannot read. Unpack it on a computer and pack it again as a normal ZIP")
        }
        val extra = at + ENTRY_SIZE + table.short(at + 28)
        val comment = extra + table.short(at + 30)
        val next = comment + table.short(at + 32)
        if (next > table.limit()) throw damaged()
        val name = ByteArray(extra - at - ENTRY_SIZE) { table.get(at + ENTRY_SIZE + it) }
        // Always in this order, and in the big field only those that do not fit here.
        val (full, packed, start) = table.big(extra, comment, table.int(at + 24), table.int(at + 20), table.int(at + 42))
        items += ZipItem("${items.size}", name, flags and 0x800 != 0, method, table.int(at + 16), packed, full, start + front)
        at = next
    }
    return items
}

/** Numbers past 4 GB are written as FFFFFFFF, with the real ones in the extra field with the id 1. */
private fun ByteBuffer.big(from: Int, to: Int, vararg numbers: Long): List<Long> {
    if (numbers.none { it == 0xFFFFFFFFL }) return numbers.toList()
    var field = from
    while (field + 4 <= to && short(field) != 1) field += 4 + short(field + 2)
    var at = field + 4
    return numbers.map { if (it != 0xFFFFFFFFL || at + 8 > to) it else getLong(at).also { at += 8 } }
}

/** Null when these bytes are not UTF-8. */
internal fun ByteArray.utf8(): String? = try {
    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(this)).toString()
} catch (_: CharacterCodingException) {
    null
}

private fun tooMany() = OtherFile("This file holds more than a comic should")
private fun damaged() = broken("This CBZ file is damaged. If it was downloaded, download it again")

internal fun RandomAccessFile.bytes(at: Long, size: Int): ByteBuffer {
    val bytes = ByteArray(size)
    seek(at)
    readFully(bytes)
    return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
}

private fun ByteBuffer.starts(text: String) = limit() >= text.length && text.indices.all { get(it).toInt() and 0xFF == text[it].code }
internal fun ByteBuffer.short(at: Int): Int = getShort(at).toInt() and 0xFFFF
private fun ByteBuffer.int(at: Int): Long = getInt(at).toLong() and 0xFFFFFFFFL

private const val END = 0x06054B50
private const val END_SIZE = 22
private const val LOCATOR = 0x07064B50
private const val LOCATOR_SIZE = 20
private const val BIG_END = 0x06064B50
private const val BIG_END_SIZE = 56
private const val ENTRY = 0x02014B50
private const val ENTRY_SIZE = 46
