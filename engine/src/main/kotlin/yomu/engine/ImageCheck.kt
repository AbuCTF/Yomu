package yomu.engine

import java.util.zip.CRC32

/** What a downloaded page turned out to be. */
sealed interface Check {
    /** Whole. Dimensions are 0 when the format hides them (AVIF, HEIC). */
    data class Whole(val format: String, val width: Int, val height: Int) : Check
    data class CutShort(val format: String, val why: String) : Check
    data class Corrupt(val format: String, val why: String) : Check
    data class NotAnImage(val looksLike: String) : Check
}

/**
 * Walks an image file to its real end without decoding a pixel.
 * Android's own decoders report success on half an image, so they cannot answer this question.
 */
object ImageCheck {
    fun check(b: ByteArray): Check {
        val format = sniff(b) ?: return Check.NotAnImage(describe(b))
        return try {
            when (format) {
                "jpg" -> jpeg(b)
                "png" -> png(b)
                "gif" -> gif(b)
                "webp" -> webp(b)
                else -> boxes(b, format)
            }
        } catch (_: RanOut) {
            Check.CutShort(format, "ends early, at ${b.size} bytes")
        } catch (e: Wrong) {
            Check.Corrupt(format, e.message!!)
        }
    }

    fun sniff(b: ByteArray): String? = when {
        b.has(0, "\u00FF\u00D8\u00FF") -> "jpg"
        b.has(0, "\u0089PNG\r\n\u001A\n") -> "png"
        b.has(0, "GIF87a") || b.has(0, "GIF89a") -> "gif"
        b.has(0, "RIFF") && b.has(8, "WEBP") -> "webp"
        b.has(4, "ftypavif") || b.has(4, "ftypavis") || b.has(4, "ftypmif1") -> "avif"
        b.has(4, "ftypheic") || b.has(4, "ftypheix") || b.has(4, "ftyphevc") || b.has(4, "ftypmsf1") -> "heic"
        else -> null
    }

    /** Not text of any kind: a picture this check does not know, perhaps. */
    fun binary(b: ByteArray) = (0 until minOf(b.size, 256)).any { val c = b[it].toInt(); c in 0..8 || c in 14..31 }

    private fun describe(b: ByteArray): String {
        if (b.isEmpty()) return "nothing"
        val s = String(b, 0, minOf(b.size, 256), Charsets.ISO_8859_1).trimStart()
        return if (s.startsWith("<")) "a web page" else if (s.startsWith("{") || s.startsWith("[")) "a data reply" else "something unknown"
    }

    private fun jpeg(b: ByteArray): Check {
        val r = Reader(b, 2)
        var width = 0; var height = 0; var scans = 0
        while (true) {
            var marker = r.u8()
            while (marker == 0) marker = r.u8() // padding, which decoders skip
            if (marker != 0xFF) throw Wrong("no marker at ${r.at - 1}")
            while (marker == 0xFF) marker = r.u8()
            when (marker) {
                0xD9 -> { if (scans == 0) throw Wrong("no picture data"); return Check.Whole("jpg", width, height) }
                in 0xD0..0xD7, 0x01 -> {}
                0xDA -> {
                    if (width == 0) throw Wrong("picture data before the frame header")
                    r.skip(r.be16() - 2L); scans++
                    // Compressed data runs up to the next marker that is neither a stuffed zero nor a restart.
                    while (true) {
                        if (r.u8() != 0xFF) continue
                        var next = r.u8()
                        while (next == 0xFF) next = r.u8()
                        if (next != 0 && next !in 0xD0..0xD7) { r.at -= 2; break }
                    }
                }
                else -> {
                    val start = r.at; val length = r.be16()
                    if (length < 2) throw Wrong("segment of $length bytes")
                    if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) { r.u8(); height = r.be16(); width = r.be16() }
                    r.at = start; r.skip(length.toLong())
                }
            }
        }
    }

    private fun png(b: ByteArray): Check {
        val r = Reader(b, 8)
        var width = 0; var height = 0; var data = false
        while (true) {
            val length = r.be32(); val start = r.at; val type = r.tag()
            if (type == "IHDR") { width = r.be32().toInt(); height = r.be32().toInt() }
            r.at = start; r.skip(4 + length)
            if (CRC32().apply { update(b, start, (4 + length).toInt()) }.value != r.be32()) throw Wrong("checksum of $type")
            if (type == "IDAT") data = true
            if (type == "IEND") { if (!data) throw Wrong("no picture data"); return Check.Whole("png", width, height) }
        }
    }

    private fun gif(b: ByteArray): Check {
        val r = Reader(b, 6)
        val width = r.le16(); val height = r.le16(); val flags = r.u8(); var frames = 0
        fun table(f: Int) { if (f and 0x80 != 0) r.skip(3L shl ((f and 7) + 1)) }
        fun blocks() { while (true) { val n = r.u8(); if (n == 0) return; r.skip(n.toLong()) } }
        r.skip(2); table(flags)
        while (true) when (val kind = r.u8()) {
            0x3B -> { if (frames == 0) throw Wrong("no picture data"); return Check.Whole("gif", width, height) }
            0x00 -> {} // an empty block too many, which decoders skip
            0x21 -> { r.u8(); blocks() }
            0x2C -> { r.skip(8); table(r.u8()); r.u8(); blocks(); frames++ }
            else -> throw Wrong("block of kind $kind")
        }
    }

    private fun webp(b: ByteArray): Check {
        val r = Reader(b, 4)
        val end = r.le32() + 8
        if (end > b.size) throw RanOut()
        r.at = 12
        var width = 0; var height = 0; var data = false
        while (r.at + 8 <= end) {
            val type = r.tag(); val length = r.le32(); val start = r.at
            when (type) {
                "VP8X" -> { r.skip(4); width = 1 + r.le16() + (r.u8() shl 16); height = 1 + r.le16() + (r.u8() shl 16) }
                "VP8 " -> { data = true; r.skip(6); val w = r.le16() and 0x3FFF; val h = r.le16() and 0x3FFF; if (width == 0) { width = w; height = h } }
                "VP8L" -> { data = true; r.skip(1); val v = r.le32(); if (width == 0) { width = 1 + (v and 0x3FFF).toInt(); height = 1 + ((v shr 14) and 0x3FFF).toInt() } }
                "ANMF" -> data = true
            }
            r.at = start; r.skip(length + (length and 1))
        }
        if (!data) throw Wrong("no picture data")
        return Check.Whole("webp", width, height)
    }

    /** AVIF and HEIC. */
    private fun boxes(b: ByteArray, format: String): Check {
        val r = Reader(b, 0)
        var data = false; var meta = false
        while (r.at < b.size) {
            if (meta && data && b.size - r.at < 8) break // a line break the server has added
            val start = r.at; var length = r.be32(); val type = r.tag()
            if (length == 1L) length = (r.be32() shl 32) or r.be32() else if (length == 0L) length = (b.size - start).toLong()
            if (length < 8) throw Wrong("box of $length bytes")
            if (type == "mdat") data = true
            if (type == "meta") meta = true
            r.at = start; r.skip(length)
        }
        if (!meta || !data) throw RanOut()
        return Check.Whole(format, 0, 0)
    }

    private class RanOut : Exception()
    private class Wrong(m: String) : Exception(m)

    private class Reader(val b: ByteArray, var at: Int) {
        fun u8(): Int { if (at >= b.size) throw RanOut(); return b[at++].toInt() and 255 }
        fun be16() = (u8() shl 8) or u8()
        fun le16() = u8() or (u8() shl 8)
        fun be32() = (be16().toLong() shl 16) or be16().toLong()
        fun le32() = le16().toLong() or (le16().toLong() shl 16)
        fun skip(n: Long) { if (n < 0) throw Wrong("negative length"); if (n > b.size - at) throw RanOut(); at += n.toInt() }
        fun tag() = String(CharArray(4) { u8().toChar() })
    }

    private fun ByteArray.has(at: Int, s: String) = size >= at + s.length && s.indices.all { (this[at + it].toInt() and 255) == s[it].code }
}
