package yomu.comic

import java.util.zip.CRC32

enum class ImageType { JPEG, PNG, GIF, WEBP, AVIF }

data class ImageSize(val width: Int, val height: Int)

/** Larger than any page. Android sets memory aside by the size that a picture claims, so one that lies could use up all of it. */
const val MOST_PIXELS = 150_000_000L
private const val LONGEST_SIDE = 1_000_000

/** What a page is, from its bytes alone. No picture is decoded, so checking a whole chapter takes a moment. */
sealed interface PageCheck {
    data class Whole(val type: ImageType, val size: ImageSize?) : PageCheck

    /** It starts as a picture and stops before its end. What is there can still be shown. */
    data class Cut(val type: ImageType, val size: ImageSize?) : PageCheck

    data class Damaged(val type: ImageType, val size: ImageSize?, val why: String) : PageCheck

    /** Not a picture at all, such as an error page that was saved as one. */
    data class NotAPicture(val looksLike: String) : PageCheck
}

fun imageType(b: ByteArray): ImageType? = when {
    b.has(0, "\u00FF\u00D8\u00FF") -> ImageType.JPEG
    b.has(0, "\u0089PNG\r\n\u001A\n") -> ImageType.PNG
    b.has(0, "GIF87a") || b.has(0, "GIF89a") -> ImageType.GIF
    b.has(0, "RIFF") && b.has(8, "WEBP") -> ImageType.WEBP
    b.has(4, "ftypavif") || b.has(4, "ftypavis") || b.has(4, "ftypmif1") -> ImageType.AVIF
    else -> null
}

/** Goes through the whole file, from its first mark to its last. */
fun checkPage(b: ByteArray): PageCheck {
    val type = imageType(b) ?: return PageCheck.NotAPicture(describe(b))
    val walk = Walk(b)
    return try {
        walk.go(type)
        PageCheck.Whole(type, walk.size)
    } catch (_: Ended) {
        PageCheck.Cut(type, walk.size)
    } catch (e: Broken) {
        PageCheck.Damaged(type, walk.size, e.message.orEmpty())
    }
}

/** Width and height, from the first bytes of a file. Null if they stand further on, or if it isn't a picture. */
fun imageSize(start: ByteArray): ImageSize? {
    val type = imageType(start) ?: return null
    val walk = Walk(start, sizeOnly = true)
    try {
        walk.go(type)
    } catch (_: Ended) {
    } catch (_: Broken) {
    } catch (_: Found) {
    }
    return walk.size
}

private class Ended : Exception()
private class Found : Exception()
private class Broken(why: String) : Exception(why)

private class Walk(val b: ByteArray, val sizeOnly: Boolean = false) {
    var p = 0
    var size: ImageSize? = null

    fun go(type: ImageType) = when (type) {
        ImageType.JPEG -> jpeg()
        ImageType.PNG -> png()
        ImageType.GIF -> gif()
        ImageType.WEBP -> webp()
        ImageType.AVIF -> avif()
    }

    private fun found(width: Int, height: Int) {
        if (width <= 0 || height <= 0) throw Broken("a picture of $width by $height")
        if (width > LONGEST_SIDE || height > LONGEST_SIDE || width.toLong() * height > MOST_PIXELS) throw Broken("it says it is $width by $height")
        size = ImageSize(width, height)
        if (sizeOnly) throw Found()
    }

    private fun u8(): Int {
        if (p >= b.size) throw Ended()
        return b[p++].toInt() and 255
    }

    private fun be16() = (u8() shl 8) or u8()
    private fun le16() = u8() or (u8() shl 8)
    private fun le24() = le16() or (u8() shl 16)
    private fun be32() = (be16().toLong() shl 16) or be16().toLong()
    private fun le32() = le16().toLong() or (le16().toLong() shl 16)
    private fun tag() = String(CharArray(4) { u8().toChar() })

    private fun skip(n: Long) {
        if (n < 0) throw Broken("a negative length")
        if (p + n > b.size) throw Ended()
        p += n.toInt()
    }

    private fun jpeg() {
        p = 2
        var scans = 0
        while (true) {
            var mark = u8()
            while (mark == 0) mark = u8() // padding, which decoders skip. The downloader lets it through as well
            if (mark != 0xFF) throw Broken("no mark at ${p - 1}")
            while (mark == 0xFF) mark = u8()
            when (mark) {
                0xD9 -> if (scans == 0) throw Broken("no picture data") else return
                in 0xD0..0xD7, 0x01 -> {}
                0xDA -> {
                    if (size == null) throw Broken("picture data before its size")
                    skip(be16() - 2L)
                    scans++
                    skipPictureData()
                }
                else -> {
                    val at = p
                    val length = be16()
                    if (length < 2) throw Broken("a part of $length bytes")
                    if (mark in 0xC0..0xCF && mark != 0xC4 && mark != 0xC8 && mark != 0xCC) {
                        u8()
                        val height = be16()
                        found(be16(), height)
                    }
                    p = at
                    skip(length.toLong())
                }
            }
        }
    }

    /** Up to the next mark that isn't part of the picture data. */
    private fun skipPictureData() {
        var at = p
        while (at + 1 < b.size) {
            if (b[at] != 0xFF.toByte()) {
                at++
                continue
            }
            val next = b[at + 1].toInt() and 255
            when {
                next == 0xFF -> at++
                next == 0 || next in 0xD0..0xD7 -> at += 2
                else -> {
                    p = at
                    return
                }
            }
        }
        throw Ended()
    }

    private fun png() {
        p = 8
        var data = false
        while (true) {
            val length = be32()
            val at = p
            val name = tag()
            if (name == "IHDR") {
                val width = be32().toInt()
                found(width, be32().toInt())
            }
            p = at
            skip(4 + length)
            val crc = CRC32().apply { update(b, at, (4 + length).toInt()) }.value
            if (crc != be32()) throw Broken("$name doesn't match its checksum")
            if (name == "IDAT") data = true
            if (name == "IEND") if (data) return else throw Broken("no picture data")
        }
    }

    private fun gif() {
        p = 6
        val width = le16()
        found(width, le16())
        var pictures = 0
        val flags = u8()
        skip(2)
        gifColors(flags)
        while (true) {
            when (val block = u8()) {
                0x3B -> if (pictures == 0) throw Broken("no picture data") else return
                0x21 -> {
                    u8()
                    gifBlocks()
                }
                0x2C -> {
                    skip(8)
                    gifColors(u8())
                    u8()
                    gifBlocks()
                    pictures++
                }
                else -> throw Broken("unknown part $block")
            }
        }
    }

    private fun gifColors(flags: Int) {
        if (flags and 0x80 != 0) skip(3L shl ((flags and 7) + 1))
    }

    private fun gifBlocks() {
        while (true) {
            val n = u8()
            if (n == 0) return
            skip(n.toLong())
        }
    }

    private fun webp() {
        p = 4
        val end = le32() + 8
        p = 12
        var data = false
        while (p + 8 <= end) {
            val name = tag()
            val length = le32()
            val at = p
            when (name) {
                "VP8X" -> {
                    skip(4)
                    val width = 1 + le24()
                    found(width, 1 + le24())
                }
                "VP8 " -> {
                    data = true
                    if (size == null) {
                        skip(6)
                        val width = le16() and 0x3FFF
                        found(width, le16() and 0x3FFF)
                    }
                }
                "VP8L" -> {
                    data = true
                    if (size == null) {
                        skip(1)
                        val bits = le32()
                        found(1 + (bits and 0x3FFF).toInt(), 1 + ((bits shr 14) and 0x3FFF).toInt())
                    }
                }
                "ANMF" -> data = true
            }
            p = at
            // The last part may leave out the byte that makes its length even.
            skip(if (at + length == end && end == b.size.toLong()) length else length + (length and 1))
        }
        if (!data) throw Broken("no picture data")
    }

    private fun avif() {
        var data = false
        var meta = false
        while (p < b.size) {
            val at = p
            var length = be32()
            val name = tag()
            if (length == 1L) length = (be32() shl 32) or be32() else if (length == 0L) length = (b.size - at).toLong()
            if (length < 8) throw Broken("a part of $length bytes")
            if (name == "mdat") data = true
            if (name == "meta") {
                meta = true
                avifSize(p, minOf(at + length, b.size.toLong()).toInt())
            }
            p = at
            skip(length)
        }
        if (!meta || !data) throw Ended()
    }

    /** A large AVIF is made of tiles, each with a size of its own. The whole picture has the largest one. */
    private fun avifSize(from: Int, to: Int) {
        var width = 0
        var height = 0
        for (i in from..to - 16) {
            if (!b.has(i, "ispe")) continue
            p = i + 8
            val w = be32().toInt()
            val h = be32().toInt()
            if (w.toLong() * h > width.toLong() * height) {
                width = w
                height = h
            }
        }
        if (width > 0 && height > 0) found(width, height)
    }
}

private fun ByteArray.has(at: Int, text: String) =
    size >= at + text.length && text.indices.all { (this[at + it].toInt() and 255) == text[it].code }

private fun describe(b: ByteArray): String {
    if (b.isEmpty()) return "empty"
    if (b.all { it.toInt() == 0 }) return "zeros"
    val start = String(b, 0, minOf(b.size, 256), Charsets.ISO_8859_1).trimStart('\uFEFF', ' ', '\r', '\n', '\t', '\u00EF', '\u00BB', '\u00BF').lowercase()
    return when {
        start.startsWith("<svg") -> "svg"
        start.startsWith("<") -> "web page"
        start.startsWith("{") || start.startsWith("[") -> "json"
        else -> "unknown"
    }
}
