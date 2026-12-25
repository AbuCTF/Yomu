package yomu.sources.cbz

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.io.SequenceInputStream
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipException
import yomu.source.OtherFile
import yomu.source.Problem
import yomu.source.SourceException

/**
 * A CBZ file, which is a ZIP file full of pictures.
 *
 * Not read with Java's ZipFile, because Android's version of it refuses healthy comics and calls them damaged: with a
 * name used twice, with anything in front of the ZIP (Android 8 to 13), with "/1.jpg" or ".." in a name (since 14), and
 * with many names that are not UTF-8 (since 14).
 */
class Cbz private constructor(private val raw: RandomAccessFile, items: List<ZipItem>, limits: ComicLimits) : LocalComic(limits) {
    private val items = items.associateBy { it.key }
    override val pages: List<ComicPage>
    override val info: ComicInfo?
    override val allowance: Long = limits.forAll(raw.length())

    init {
        val old = items.any { !it.saysUtf8 && it.name.utf8() == null }
        // The same page twice is one page. Two pages that only share their name are both kept.
        val paths = items.map { it to path(it, old) }.filter { (_, path) -> path.isNotEmpty() && !isClutter(path) }
            .distinctBy { (item, path) -> Triple(path, item.crc, item.size) }
        pages = paths.map { (item, path) -> page(path, item.key, item.size.takeIf { it >= 0 }, head(item)) }.checked().ifEmpty {
            val packed = paths.any { (_, path) -> path.last().substringAfterLast('.').lowercase() in COMIC_ENDINGS }
            // An empty file, or one with a spot that can't be read, may be better the next time it is fetched.
            if (paths.isEmpty() || paths.any { (item, _) -> head(item) == null }) throw broken("There are no pictures in this file")
            throw OtherFile(if (packed) "This file holds other comic files. Unpack it, then open those" else "There are no pictures in this file")
        }
        // Tools that add a new label often leave the old one in front of it.
        info = paths.asReversed().filter { (_, path) -> path.last().equals("ComicInfo.xml", ignoreCase = true) }
            .minByOrNull { (_, path) -> path.size }
            ?.let { (item, _) -> readInfo(item) }
    }

    override fun open(page: ComicPage): InputStream = open(items.getValue(page.key), limits.pageBytes)

    override fun close() = raw.close()

    private fun open(item: ZipItem, most: Long): InputStream =
        CheckedStream(unpacked(item), minOf(most, limits.forPage(minOf(item.packed, raw.length()))), item.crc)

    private fun unpacked(item: ZipItem): InputStream {
        val packed = Section(raw, start(item), item.packed)
        if (item.method == 0) return packed
        // The spare byte at the end is one zlib may ask for.
        return object : InflaterInputStream(SequenceInputStream(packed, ByteArrayInputStream(ByteArray(1))), Inflater(true), 16 * 1024) {
            override fun close() {
                super.close()
                inf.end()
            }
        }
    }

    /** Where the packed bytes begin, which only the header right in front of them says. */
    private fun start(item: ZipItem): Long {
        if (item.at !in 0..raw.length() || item.packed < 0) throw ZipException("Points outside the file")
        val head = synchronized(raw) { raw.bytes(item.at, HEADER_SIZE) }
        if (head.getInt(0) != HEADER) throw ZipException("Not where the table says")
        return item.at + HEADER_SIZE + head.short(26) + head.short(28)
    }

    /** Null when the entry is damaged. */
    private fun head(item: ZipItem): ByteArray? = try {
        unpacked(item).use { it.head(ImageType.HEAD) }
    } catch (_: ZipException) {
        null
    } catch (_: EOFException) {
        null
    }

    /** Pages matter more than their label, so nothing in here may stop the comic from opening. */
    private fun readInfo(item: ZipItem): ComicInfo? = try {
        ComicInfo.parse(open(item, ComicInfo.LARGEST).use { it.readBytes() })
    } catch (_: IOException) {
        null
    }

    companion object {
        private val COMIC_ENDINGS = setOf("cbz", "zip", "cbr", "rar", "cb7", "7z", "pdf", "epub")
        private const val HEADER = 0x04034B50
        private const val HEADER_SIZE = 30

        /** A letter that takes two bytes, as Shift-JIS, GBK and EUC-KR write it. */
        private val TWO_BYTES = Regex("[\u0081-\u00FE][\u0040-\u00FE]")

        fun open(file: File, limits: ComicLimits = ComicLimits()): Cbz {
            if (!file.isFile) throw SourceException(Problem.GONE, "This file is no longer there")
            val raw = RandomAccessFile(file, "r")
            try {
                return Cbz(raw, readTable(raw, limits.files), limits)
            } catch (e: Throwable) {
                raw.close()
                throw e
            }
        }

        /**
         * Folders and file name, without "..", "." and a leading "/". Names in an [old] alphabet are read one letter a
         * byte: that looks odd, but keeps the order and beats refusing the comic.
         */
        private fun path(item: ZipItem, old: Boolean): List<String> {
            val utf8 = if (old && !item.saysUtf8) null else item.name.utf8()
            val name = when {
                utf8 == null -> TWO_BYTES.replace(String(item.name, Charsets.ISO_8859_1)) { it.value.plainDigit() }
                // Old Windows tools write "\" between folders. In an old alphabet it can be half a letter.
                '/' in utf8 -> utf8
                else -> utf8.replace('\\', '/')
            }
            if (name.endsWith('/')) return emptyList()
            return name.split('/').filter { it.isNotEmpty() && it != "." && it != ".." }
        }

        /** Full-width digits are 82 4F to 82 58 in Shift-JIS, and A3 B0 to A3 B9 in the Chinese and Korean alphabets. */
        private fun String.plainDigit(): String = when {
            this[0].code == 0x82 && this[1].code in 0x4F..0x58 -> '0' + (this[1].code - 0x4F)
            this[0].code == 0xA3 && this[1].code in 0xB0..0xB9 -> '0' + (this[1].code - 0xB0)
            else -> this
        }.toString()
    }
}

/** The packed bytes of one page. */
private class Section(private val raw: RandomAccessFile, private var at: Long, private var left: Long) : InputStream() {
    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return -1
        val size = synchronized(raw) {
            raw.seek(at)
            raw.read(buffer, offset, minOf(length.toLong(), left).toInt())
        }
        if (size < 0) throw EOFException("The file ends inside this page")
        at += size
        left -= size
        return size
    }
}

/** Compares the checksum when the page has been read to its end. */
private class CheckedStream(source: InputStream, limit: Long, private val expected: Long) : LimitedStream(source, limit) {
    private val crc = CRC32()

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val size = super.read(buffer, offset, length)
        if (size > 0) crc.update(buffer, offset, size)
        if (size < 0 && crc.value != expected) throw ZipException("Checksum does not match")
        return size
    }
}
