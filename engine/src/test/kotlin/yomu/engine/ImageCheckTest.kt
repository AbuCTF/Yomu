package yomu.engine

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ImageCheckTest {
    private val page = Pictures.drawing(240, 700)
    private val whole = mapOf(
        "plain jpeg" to Pictures.jpeg(page), "progressive jpeg" to Pictures.jpeg(page, progressive = true), "jpeg with restarts" to Pictures.jpeg(page, restart = 8),
        "grey jpeg" to Pictures.jpeg(Pictures.drawing(240, 700, grey = true)), "png" to Pictures.encode(page, "png"), "small png" to Pictures.png(1), "gif" to Pictures.encode(page, "gif"),
        "webp" to Pictures.webp("VP8 "), "webp, odd length" to Pictures.webp("VP8 ", 401), "lossless webp" to Pictures.webp("VP8L"), "webp with extras" to Pictures.webpExtended(), "avif" to Pictures.avif(),
    )

    @Test fun `whole pictures pass, with their size`() {
        for ((name, bytes) in whole) {
            val c = assertIs<Check.Whole>(ImageCheck.check(bytes), name)
            val size = when { name == "avif" -> 0 to 0; name == "small png" -> 1 to 1; "webp" in name -> 800 to 1200; else -> 240 to 700 }
            assertEquals(size, c.width to c.height, name)
        }
    }

    @Test fun `a picture cut at any byte is noticed`() {
        for ((name, bytes) in whole) for (n in 0 until bytes.size) {
            // Only the padding byte after the last piece may be missing: nothing of the picture is.
            assertTrue(ImageCheck.check(bytes.copyOf(n)) !is Check.Whole, "$name cut to $n of ${bytes.size} bytes passed")
        }
    }

    @Test fun `extra bytes after the end do no harm`() { for ((name, bytes) in whole) if (name != "avif") assertIs<Check.Whole>(ImageCheck.check(bytes + ByteArray(9)), name) }

    @Test fun `what decoders forgive is forgiven`() {
        assertIs<Check.Whole>(ImageCheck.check(Pictures.avif() + "\r\n".toByteArray())); assertEquals("heic", assertIs<Check.Whole>(ImageCheck.check(Pictures.avif().also { "heic".toByteArray().copyInto(it, 8) })).format)
        val j = whole.getValue("plain jpeg"); val end = 4 + (j[4].toInt() and 255) * 256 + (j[5].toInt() and 255); assertIs<Check.Whole>(ImageCheck.check(j.copyOf(end) + ByteArray(3) + j.copyOfRange(end, j.size)))
        val g = whole.getValue("gif"); assertIs<Check.Whole>(ImageCheck.check(g.copyOf(g.size - 1) + byteArrayOf(0, 0x3B)))
    }

    @Test fun `one flipped bit in a png is noticed`() {
        val bytes = whole.getValue("png"); val rnd = Random(1)
        repeat(300) { val b = bytes.copyOf(); val i = rnd.nextInt(b.size); b[i] = (b[i].toInt() xor (1 shl rnd.nextInt(8))).toByte(); assertTrue(ImageCheck.check(b) !is Check.Whole, "bit in byte $i") }
    }

    @Test fun `what servers send instead of pictures is refused`() {
        assertEquals(Check.NotAnImage("a web page"), ImageCheck.check("<!DOCTYPE html><h1>Checking your browser</h1>".toByteArray()))
        assertEquals(Check.NotAnImage("a data reply"), ImageCheck.check("{\"error\":\"not found\"}".toByteArray()))
        assertEquals(Check.NotAnImage("nothing"), ImageCheck.check(ByteArray(0)))
        assertEquals(Check.NotAnImage("something unknown"), ImageCheck.check(ByteArray(500)))
    }

    @Test fun `noise never crashes it`() {
        val rnd = Random(7); val heads = whole.values.map { it.copyOf(minOf(40, it.size)) }
        repeat(20_000) { ImageCheck.check(heads[it % heads.size].copyOf(rnd.nextInt(4, 41)) + rnd.nextBytes(rnd.nextInt(200))) }
    }

    private val jpeg = Pictures.jpeg(page); private val gif = Pictures.encode(page, "gif"); private val avif = Pictures.avif()
    private fun le(n: Int, bytes: Int = 4) = ByteArray(bytes) { (n shr (8 * it)).toByte() }
    private fun ByteArray.find(s: String, from: Int = 0) = (from until size - s.length).first { i -> s.indices.all { this[i + it].toInt() and 255 == s[it].code } }
    private fun webp(vararg chunks: Pair<String, ByteArray>): ByteArray { val body = "WEBP".toByteArray() + chunks.map { (t, d) -> t.toByteArray() + le(d.size) + d + ByteArray(d.size % 2) }.fold(ByteArray(0), ByteArray::plus); return "RIFF".toByteArray() + le(body.size) + body }
    private val big = ByteArray(4) + le(799, 3) + le(1199, 3)

    @Test fun `a frame without a picture in it is no page`() {
        val scan = jpeg.find("\u00FF\u00DA"); val png = Pictures.png(1); val data = png.find("IDAT") - 4; val end = png.find("IEND") - 4
        val empty = mapOf("jpeg" to jpeg.copyOf(scan) + byteArrayOf(-1, 0xD9.toByte()), "png" to png.copyOf(data) + png.copyOfRange(end, png.size), "gif" to gif.copyOf(13).also { it[10] = 0 } + byteArrayOf(0x3B), "webp" to webp("VP8X" to big, "EXIF" to ByteArray(8)))
        for ((name, b) in empty) assertIs<Check.Corrupt>(ImageCheck.check(b), name)
    }

    @Test fun `less common pictures pass too`() {
        val scan = jpeg.find("\u00FF\u00DA"); val stuffed = jpeg.find("\u00FF\u0000", scan)
        assertIs<Check.Whole>(ImageCheck.check(jpeg.copyOf(scan) + byteArrayOf(-1, -1) + jpeg.copyOfRange(scan, jpeg.size)), "jpeg with filling before a marker")
        assertIs<Check.Whole>(ImageCheck.check(jpeg.copyOf(stuffed) + byteArrayOf(-1) + jpeg.copyOfRange(stuffed, jpeg.size)), "jpeg with filling in the data")
        val image = gif.find("\u002C\u0000\u0000\u0000\u0000") + 9; assertIs<Check.Whole>(ImageCheck.check(gif.copyOf(image) + byteArrayOf(0x87.toByte()) + ByteArray(768) + gif.copyOfRange(image + 1, gif.size)), "gif whose picture has its own colours")
        val moving = assertIs<Check.Whole>(ImageCheck.check(webp("VP8X" to big, "ANIM" to ByteArray(6), "ANMF" to ByteArray(300))), "moving webp"); assertEquals(800 to 1200, moving.width to moving.height)
        for ((brand, format) in mapOf("avis" to "avif", "mif1" to "avif", "heix" to "heic", "hevc" to "heic", "msf1" to "heic")) assertEquals(format, assertIs<Check.Whole>(ImageCheck.check(avif.copyOf().also { brand.toByteArray().copyInto(it, 8) }), brand).format)
        val data = avif.find("mdat") - 4
        assertIs<Check.Whole>(ImageCheck.check(avif.copyOf().also { ByteArray(4).copyInto(it, data) }), "avif whose data runs to the end")
        assertIs<Check.Whole>(ImageCheck.check(avif.copyOf(data) + byteArrayOf(0, 0, 0, 1) + "mdat".toByteArray() + byteArrayOf(0, 0, 0, 0) + java.nio.ByteBuffer.allocate(4).putInt(916).array() + avif.copyOfRange(data + 8, avif.size)), "avif with a long length")
    }
}
