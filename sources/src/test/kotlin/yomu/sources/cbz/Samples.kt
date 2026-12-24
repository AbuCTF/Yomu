package yomu.sources.cbz

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.jupiter.api.Assumptions.assumeTrue

/** Enough of each format to be recognised, with [tail] to tell one page from the next. */
internal object Samples {
    fun jpeg(tail: String = "") = bytes(0xFF, 0xD8, 0xFF, 0xE0) + tail.encodeToByteArray()
    fun png(tail: String = "") = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + tail.encodeToByteArray()
    fun gif() = "GIF89a....".encodeToByteArray()
    fun webp() = "RIFF".encodeToByteArray() + bytes(20, 0, 0, 0) + "WEBPVP8 ".encodeToByteArray()
    fun ftyp(major: String, vararg compatible: String) =
        bytes(0, 0, 0, 16 + 4 * compatible.size) + ("ftyp" + major).encodeToByteArray() + bytes(0, 0, 0, 0) +
            compatible.joinToString("").encodeToByteArray() + "....meta avif".encodeToByteArray()

    fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
}

internal fun File.zip(vararg entries: Pair<String, ByteArray>, stored: Boolean = false, charset: Charset = Charsets.UTF_8): File {
    ZipOutputStream(outputStream(), charset).use { zip ->
        for ((name, content) in entries) {
            val entry = ZipEntry(name)
            if (stored) {
                entry.method = ZipEntry.STORED
                entry.size = content.size.toLong()
                entry.crc = CRC32().apply { update(content) }.value
            }
            zip.putNextEntry(entry)
            zip.write(content)
            zip.closeEntry()
        }
    }
    return this
}

/** Changes a finished file in ways no honest tool would. */
internal fun File.patch(change: (ByteBuffer) -> Unit): File {
    val bytes = readBytes()
    change(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN))
    writeBytes(bytes)
    return this
}

internal fun ByteBuffer.find(text: ByteArray, from: Int = 0): Int =
    (from..limit() - text.size).firstOrNull { at -> text.indices.all { get(at + it) == text[it] } } ?: -1

/** Where each entry starts in the table at the end of the file. */
internal fun ByteBuffer.tableEntries(): List<Int> =
    (0..limit() - 4).filter { getInt(it) == 0x02014B50 }

internal fun ByteBuffer.localEntries(): List<Int> =
    (0..limit() - 4).filter { getInt(it) == 0x04034B50 }

internal fun zeros(size: Int): ByteArray = ByteArrayOutputStream().apply { write(Samples.png()); write(ByteArray(size)) }.toByteArray()

/** Windows only lets some accounts make links. The test is then skipped, not failed. */
internal fun makeLink(at: Path, target: Path) {
    val made = runCatching { Files.createSymbolicLink(at, target) }
    assumeTrue(made.isSuccess, "This computer does not let tests make links: ${made.exceptionOrNull()}")
}
