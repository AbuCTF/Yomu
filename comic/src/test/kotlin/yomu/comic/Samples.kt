package yomu.comic

import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry as JavaZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO

/** Pages and comic files for the tests. All drawn here, none of them from a real comic. */
object Samples {
    fun picture(width: Int, height: Int, format: String = "jpg", text: String = ""): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        for (y in 0 until height step 40) {
            g.color = Color.getHSBColor(y / 400f % 1f, 0.4f, 0.9f)
            g.fillRect(0, y, width, 40)
        }
        g.color = Color.BLACK
        g.font = Font(Font.SANS_SERIF, Font.BOLD, 30)
        g.drawString(text, 10, 40)
        g.dispose()
        return ByteArrayOutputStream().also { check(ImageIO.write(image, format, it)) }.toByteArray()
    }

    fun zip(vararg files: Pair<String, ByteArray>, stored: Boolean = false, comment: String? = null): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            comment?.let(zip::setComment)
            for ((name, bytes) in files) {
                val entry = JavaZipEntry(name)
                if (stored) {
                    entry.method = JavaZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.compressedSize = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** The smallest WebP there is: one pixel, lossless. */
    val webp: ByteArray = bytes("52 49 46 46 1A 00 00 00 57 45 42 50 56 50 38 4C 0D 00 00 00 2F 00 00 00 10 07 10 11 11 88 88 FE 07 00")

    /** The parts of an AVIF that say how large it is, with two tiles of 512 and a whole of 800 by 2000. */
    fun avif(): ByteArray {
        fun box(name: String, vararg parts: ByteArray): ByteArray {
            val body = parts.fold(ByteArray(0)) { a, b -> a + b }
            return int(body.size + 8) + name.toByteArray() + body
        }
        fun size(w: Int, h: Int) = box("ispe", int(0), int(w), int(h))
        return box("ftyp", "avif".toByteArray(), int(0)) +
            box("meta", int(0), box("iprp", box("ipco", size(512, 512), size(800, 2000)))) +
            box("mdat", ByteArray(500) { 7 })
    }

    private fun int(n: Int) = byteArrayOf((n shr 24).toByte(), (n shr 16).toByte(), (n shr 8).toByte(), n.toByte())
    private fun bytes(hex: String) = hex.split(' ').map { it.toInt(16).toByte() }.toByteArray()
}
