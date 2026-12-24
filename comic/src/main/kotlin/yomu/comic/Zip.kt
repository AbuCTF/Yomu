package yomu.comic

import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater

/** A file that can be read at any place, from several threads at once. */
interface Bytes : Closeable {
    val size: Long

    /** Reads up to [count] bytes from [at]. Returns how many there were, 0 at the end. */
    fun read(at: Long, into: ByteArray, offset: Int, count: Int): Int
}

class ChannelBytes(private val channel: FileChannel, private val owner: Closeable = channel) : Bytes {
    override val size: Long get() = channel.size()

    override fun read(at: Long, into: ByteArray, offset: Int, count: Int): Int {
        if (at < 0) return 0
        var done = 0
        while (done < count) {
            // In small pieces, because the system makes a second copy as large as the piece and keeps it as long as the thread lives.
            val n = channel.read(ByteBuffer.wrap(into, offset + done, minOf(count - done, 65_536)), at + done)
            if (n <= 0) break
            done += n
        }
        return done
    }

    override fun close() = owner.close()
}

class ArrayBytes(private val array: ByteArray) : Bytes {
    override val size: Long get() = array.size.toLong()

    override fun read(at: Long, into: ByteArray, offset: Int, count: Int): Int {
        if (at < 0 || at >= array.size) return 0
        val n = minOf(count.toLong(), array.size - at).toInt()
        System.arraycopy(array, at.toInt(), into, offset, n)
        return n
    }

    override fun close() {}
}

enum class ZipTrouble { NOT_A_ZIP, CUT, DAMAGED, LOCKED, UNKNOWN_PACKING, TOO_BIG }

class ZipException(val trouble: ZipTrouble, message: String) : IOException(message)

class ZipEntry internal constructor(
    val name: String,
    val size: Long,
    internal val packedSize: Long,
    internal val crc: Long,
    internal val method: Int,
    internal val headerAt: Long,
    internal val locked: Boolean,
)

/**
 * Reads a ZIP or CBZ where it is, without unpacking it.
 *
 * java.util.zip.ZipFile needs a path, and Android gives an app a file without one. This reader also gives an error for
 * one page, not for the whole file, and reads what is left of a file that was cut off.
 */
class Zip private constructor(private val bytes: Bytes, val entries: List<ZipEntry>, val cut: Boolean) : Closeable {

    /** The whole entry, checked against the checksum that the ZIP keeps for it. Refuses one that is larger than [most]. */
    fun read(entry: ZipEntry, most: Long = MAX_ENTRY): ByteArray {
        if (entry.size > minOf(most, MAX_ENTRY)) throw ZipException(ZipTrouble.TOO_BIG, "${entry.name} is ${entry.size} bytes")
        val out = unpack(entry, entry.size.toInt())
        if (out.size.toLong() != entry.size) throw ZipException(ZipTrouble.DAMAGED, "${entry.name} is shorter than the ZIP says")
        val crc = CRC32().apply { update(out) }.value
        if (crc != entry.crc) throw ZipException(ZipTrouble.DAMAGED, "${entry.name} doesn't match its checksum")
        return out
    }

    /**
     * Whether [other] has the same comic in it, perhaps with pages that are missing or damaged here.
     *
     * It goes by what the ZIPs say is in their files, not by names. Every comic has a "001.jpg".
     */
    fun isMostlyIn(other: Zip): Boolean {
        fun Zip.pages() = entries.filter { isImageFile(it.name) && it.size > 0 }.mapTo(HashSet()) { it.size to it.crc }
        val mine = pages()
        return mine.count(other.pages()::contains) * 2 > mine.size
    }

    /** The first bytes of an entry, enough to see what it is. Not checked. */
    fun head(entry: ZipEntry, count: Int): ByteArray = unpack(entry, minOf(entry.size, count.toLong()).toInt())

    private fun unpack(entry: ZipEntry, want: Int): ByteArray {
        if (entry.locked) throw ZipException(ZipTrouble.LOCKED, "${entry.name} needs a password")
        if (entry.headerAt < 0) throw ZipException(ZipTrouble.DAMAGED, "${entry.name} isn't in the ZIP")
        // Before any memory is set aside: a ZIP can claim any size, but nothing unpacks to more than about 1,032 times its own.
        val possible = if (entry.method == STORED) entry.packedSize else entry.packedSize * 1040 + 1000
        if (entry.method in PACKINGS && entry.size > possible) throw ZipException(ZipTrouble.DAMAGED, "${entry.name} can't be as large as the ZIP says")
        val header = ByteArray(LOCAL_HEADER)
        if (bytes.read(entry.headerAt, header, 0, LOCAL_HEADER) < LOCAL_HEADER) throw ZipException(ZipTrouble.CUT, "${entry.name} is past the end")
        if (header.int(0) != LOCAL) throw ZipException(ZipTrouble.DAMAGED, "${entry.name} isn't where the ZIP says")
        val dataAt = entry.headerAt + LOCAL_HEADER + header.short(26) + header.short(28)
        return when (entry.method) {
            STORED -> {
                val out = ByteArray(want)
                val n = bytes.read(dataAt, out, 0, want)
                if (n < want) throw ZipException(ZipTrouble.CUT, "${entry.name} ends early")
                out
            }
            DEFLATED -> inflate(entry, dataAt, want)
            else -> throw ZipException(ZipTrouble.UNKNOWN_PACKING, "${entry.name} is packed with method ${entry.method}")
        }
    }

    private fun inflate(entry: ZipEntry, dataAt: Long, want: Int): ByteArray {
        val out = ByteArray(want)
        val packed = ByteArray(minOf(entry.packedSize + 1, 65_536L).toInt())
        val inflater = Inflater(true)
        try {
            var at = dataAt
            val end = dataAt + entry.packedSize
            var done = 0
            while (done < want && !inflater.finished()) {
                if (inflater.needsInput()) {
                    val n = bytes.read(at, packed, 0, minOf(end - at, packed.size.toLong()).toInt())
                    if (n <= 0) {
                        if (at < end) throw ZipException(ZipTrouble.CUT, "${entry.name} ends early")
                        throw ZipException(ZipTrouble.DAMAGED, "${entry.name} unpacks to less than the ZIP says")
                    }
                    inflater.setInput(packed, 0, n)
                    at += n
                }
                done += inflater.inflate(out, done, want - done)
            }
            return if (done == want) out else out.copyOf(done)
        } catch (e: DataFormatException) {
            throw ZipException(ZipTrouble.DAMAGED, "${entry.name} can't be unpacked: ${e.message}")
        } finally {
            inflater.end()
        }
    }

    override fun close() = bytes.close()

    companion object {
        private const val LOCAL = 0x04034b50
        private const val CENTRAL = 0x02014b50
        private const val END = 0x06054b50
        private const val END_64 = 0x06064b50
        private const val LOCATOR_64 = 0x07064b50
        private const val LOCAL_HEADER = 30
        private const val STORED = 0
        private const val DEFLATED = 8

        /** Far more than any page or chapter. A file that claims more is broken, or made to fill the memory. */
        private val PACKINGS = setOf(STORED, DEFLATED)
        private const val MAX_ENTRY = 128L * 1024 * 1024
        private const val MAX_ENTRIES = 50_000
        private const val MAX_DIRECTORY = 16L * 1024 * 1024

        /** Opens the ZIP. On an error [bytes] is closed. */
        fun open(bytes: Bytes): Zip = try {
            val directory = readDirectory(bytes)
            if (directory != null) Zip(bytes, directory, cut = false) else Zip(bytes, scan(bytes), cut = true)
        } catch (e: Throwable) {
            runCatching { bytes.close() }
            throw e
        }

        /** The list at the end of the ZIP, or null if the end isn't there. */
        private fun readDirectory(bytes: Bytes): List<ZipEntry>? {
            val size = bytes.size
            val tail = ByteArray(minOf(size, 22L + 65_535).toInt())
            if (bytes.read(size - tail.size, tail, 0, tail.size) < tail.size) return null
            val end = (tail.size - 22 downTo 0).firstOrNull { tail.int(it) == END } ?: return null
            var count = tail.short(end + 10).toLong()
            var length = tail.unsigned(end + 12)
            var at = tail.unsigned(end + 16)
            val endAt = size - tail.size + end

            if (count == 0xFFFFL || length == 0xFFFFFFFFL || at == 0xFFFFFFFFL) {
                val locator = ByteArray(20)
                if (endAt >= 20 && bytes.read(endAt - 20, locator, 0, 20) == 20 && locator.int(0) == LOCATOR_64) {
                    val record = ByteArray(56)
                    if (bytes.read(locator.long(8), record, 0, 56) < 56 || record.int(0) != END_64) return null
                    count = record.long(32)
                    length = record.long(40)
                    at = record.long(48)
                }
            }
            if (count < 0) return null
            if (count > MAX_ENTRIES || length > MAX_DIRECTORY) throw ZipException(ZipTrouble.TOO_BIG, "$count files in one ZIP")
            if (length < 0 || at < 0 || at + length > size) return null

            // Something was put in front of the ZIP, and its places weren't moved along with it.
            val shift = if (count > 0 && !bytes.isAt(at, CENTRAL) && bytes.isAt(endAt - length, CENTRAL)) endAt - length - at else 0
            val list = ByteArray(length.toInt())
            if (bytes.read(at + shift, list, 0, list.size) < list.size) return null

            val entries = ArrayList<ZipEntry>(count.toInt())
            var p = 0
            repeat(count.toInt()) {
                if (p + 46 > list.size || list.int(p) != CENTRAL) return null
                val flags = list.short(p + 8)
                val nameLength = list.short(p + 28)
                val extraLength = list.short(p + 30)
                val next = p + 46 + nameLength + extraLength + list.short(p + 32)
                if (next > list.size) return null
                val sizes = Sizes(list.unsigned(p + 24), list.unsigned(p + 20), list.unsigned(p + 42))
                sizes.readExtra(list, p + 46 + nameLength, extraLength)
                entries += ZipEntry(
                    name = decodeName(list, p + 46, nameLength, flags),
                    size = sizes.size,
                    packedSize = sizes.packed,
                    crc = list.unsigned(p + 16),
                    method = list.short(p + 10),
                    headerAt = if (sizes.arePossible(size)) sizes.headerAt + shift else -1,
                    locked = flags and 1 != 0,
                )
                p = next
            }
            return entries
        }

        /** Goes from file to file, as far as they go. For a ZIP that lost its end. */
        private fun scan(bytes: Bytes): List<ZipEntry> {
            if (!bytes.isAt(0, LOCAL)) throw ZipException(ZipTrouble.NOT_A_ZIP, "no ZIP starts here")
            val entries = ArrayList<ZipEntry>()
            val header = ByteArray(LOCAL_HEADER)
            var at = 0L
            while (entries.size < MAX_ENTRIES && bytes.read(at, header, 0, LOCAL_HEADER) == LOCAL_HEADER && header.int(0) == LOCAL) {
                val flags = header.short(6)
                val nameLength = header.short(26)
                val extraLength = header.short(28)
                val more = ByteArray(nameLength + extraLength)
                if (bytes.read(at + LOCAL_HEADER, more, 0, more.size) < more.size) break
                val sizes = Sizes(header.unsigned(22), header.unsigned(18), at)
                sizes.readExtra(more, nameLength, extraLength)
                val dataAt = at + LOCAL_HEADER + more.size
                var crc = header.unsigned(14)
                var next = dataAt + sizes.packed
                if (flags and 8 != 0 && sizes.packed == 0L) {
                    // The sizes come after the data. Look for the next file, they stand right in front of it.
                    val after = bytes.findNext(dataAt) ?: break
                    val end = ByteArray(16)
                    bytes.read(after - 16, end, 0, 16)
                    val signed = end.int(0) == 0x08074b50
                    crc = end.unsigned(4)
                    sizes.packed = end.unsigned(8)
                    sizes.size = end.unsigned(12)
                    if (after - dataAt - sizes.packed !in 12L..16L) break
                    if (!signed && after - dataAt - sizes.packed == 16L) break
                    next = after
                }
                if (sizes.size < 0 || sizes.packed < 0 || next <= at) break
                entries += ZipEntry(decodeName(more, 0, nameLength, flags), sizes.size, sizes.packed, crc, header.short(8), at, flags and 1 != 0)
                at = next
            }
            return entries
        }

        private fun Bytes.isAt(at: Long, signature: Int): Boolean {
            val four = ByteArray(4)
            return at >= 0 && read(at, four, 0, 4) == 4 && four.int(0) == signature
        }

        private fun Bytes.findNext(from: Long): Long? {
            val block = ByteArray(65_536 + 3)
            var at = from
            while (true) {
                val n = read(at, block, 0, block.size)
                if (n < 4) return null
                for (i in 0..n - 4) {
                    if (block[i] == 'P'.code.toByte() && block[i + 1] == 'K'.code.toByte()) {
                        val signature = block.int(i)
                        if (signature == LOCAL || signature == CENTRAL) return at + i
                    }
                }
                at += n - 3
            }
        }

        private class Sizes(var size: Long, var packed: Long, var headerAt: Long) {
            fun arePossible(whole: Long) = size >= 0 && packed in 0..whole && headerAt in 0..whole

            /** Sizes past 4 GB stand in an extra field, only the ones that didn't fit. */
            fun readExtra(b: ByteArray, from: Int, length: Int) {
                var p = from
                while (p + 4 <= from + length) {
                    val id = b.short(p)
                    val end = p + 4 + b.short(p + 2)
                    if (end > from + length) return
                    if (id == 1) {
                        var q = p + 4
                        fun next(old: Long) = if (old == 0xFFFFFFFFL && q + 8 <= end) b.long(q).also { q += 8 } else old
                        size = next(size)
                        packed = next(packed)
                        headerAt = next(headerAt)
                        return
                    }
                    p = end
                }
            }
        }

        private fun decodeName(b: ByteArray, at: Int, length: Int, flags: Int): String {
            val name = if (flags and 0x800 != 0) String(b, at, length, Charsets.UTF_8) else try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b, at, length)).toString()
            } catch (_: CharacterCodingException) {
                String(b, at, length, Charsets.ISO_8859_1)
            }
            return name.replace('\\', '/')
        }
    }
}

private fun ByteArray.u(at: Int) = this[at].toInt() and 255
private fun ByteArray.short(at: Int) = u(at) or (u(at + 1) shl 8)
private fun ByteArray.int(at: Int) = short(at) or (short(at + 2) shl 16)
private fun ByteArray.unsigned(at: Int) = int(at).toLong() and 0xFFFFFFFFL
private fun ByteArray.long(at: Int) = unsigned(at) or (unsigned(at + 4) shl 32)
