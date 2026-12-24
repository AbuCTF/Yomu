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
}
