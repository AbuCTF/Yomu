package yomu.engine

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.metadata.IIOMetadataNode
import kotlin.random.Random

/** Pictures drawn for the tests, so that none have to be kept in the repository. */
object Pictures {
    /** A real PNG of one grey pixel, with [size] bytes of noise in a chunk that viewers skip. Different for every [seed]. */
    fun png(seed: Int, size: Int = 40): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        fun chunk(type: String, data: ByteArray) {
            val body = type.toByteArray() + data
            out.write(ByteBuffer.allocate(4).putInt(data.size).array()); out.write(body)
            out.write(ByteBuffer.allocate(4).putInt(CRC32().apply { update(body) }.value.toInt()).array())
        }
        chunk("IHDR", ByteBuffer.allocate(13).putInt(1).putInt(1).put(byteArrayOf(8, 0, 0, 0, 0)).array())
        chunk("noIs", Random(seed).nextBytes(size))
        val packed = ByteArray(64); val n = Deflater().run { setInput(byteArrayOf(0, seed.toByte())); finish(); deflate(packed).also { end() } }
        chunk("IDAT", packed.copyOf(n)); chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    /** Panels with lines and a gradient, like a page. */
    fun drawing(width: Int, height: Int, seed: Int = 1, grey: Boolean = false): BufferedImage {
        val image = BufferedImage(width, height, if (grey) BufferedImage.TYPE_BYTE_GRAY else BufferedImage.TYPE_INT_RGB)
        val rnd = Random(seed); val g = image.createGraphics()
        g.color = Color.WHITE; g.fillRect(0, 0, width, height)
        repeat(60) {
            g.color = Color(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256))
            if (it % 3 == 0) g.fillOval(rnd.nextInt(width), rnd.nextInt(height), rnd.nextInt(width / 3) + 1, rnd.nextInt(height / 5) + 1)
            else g.drawLine(rnd.nextInt(width), rnd.nextInt(height), rnd.nextInt(width), rnd.nextInt(height))
        }
        g.dispose(); return image
    }

    fun encode(image: BufferedImage, format: String): ByteArray = ByteArrayOutputStream().also { check(ImageIO.write(image, format, it)) }.toByteArray()

    fun jpeg(image: BufferedImage, progressive: Boolean = false, restart: Int = 0): ByteArray {
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next(); val out = ByteArrayOutputStream()
        val param = writer.defaultWriteParam
        if (progressive) param.progressiveMode = ImageWriteParam.MODE_DEFAULT
        var meta = writer.getDefaultImageMetadata(javax.imageio.ImageTypeSpecifier(image), param)
        if (restart > 0) {
            val name = "javax_imageio_jpeg_image_1.0"; val root = meta.getAsTree(name)
            val sequence = (root as IIOMetadataNode).getElementsByTagName("markerSequence").item(0) as IIOMetadataNode
            sequence.insertBefore(IIOMetadataNode("dri").apply { setAttribute("interval", "$restart") }, sequence.firstChild)
            meta.setFromTree(name, root)
        }
        ImageIO.createImageOutputStream(out).use { writer.output = it; writer.write(null, IIOImage(image, null, meta), param) }
        writer.dispose(); return out.toByteArray()
    }

    private fun le(n: Int, bytes: Int = 4) = ByteArray(bytes) { (n shr (8 * it)).toByte() }
    private fun be(n: Int) = ByteBuffer.allocate(4).putInt(n).array()

    /** The Java library cannot write these two, so their boxes are put together by hand. The picture data is noise. */
    fun webp(kind: String, size: Int = 400): ByteArray {
        val noise = Random(size).nextBytes(size)
        val data = when (kind) {
            "VP8 " -> byteArrayOf(0x30, 1, 0, 0x9D.toByte(), 1, 0x2A) + le(800, 2) + le(1200, 2) + noise
            "VP8L" -> byteArrayOf(0x2F) + le(799 or (1199 shl 14)) + noise
            else -> error(kind)
        }
        fun chunk(type: String, d: ByteArray) = type.toByteArray() + le(d.size) + d + ByteArray(d.size % 2)
        val body = "WEBP".toByteArray() + chunk(kind, data)
        return "RIFF".toByteArray() + le(body.size) + body
    }

    fun webpExtended(): ByteArray {
        fun chunk(type: String, d: ByteArray) = type.toByteArray() + le(d.size) + d + ByteArray(d.size % 2)
        val body = "WEBP".toByteArray() + chunk("VP8X", ByteArray(4) + le(799, 3) + le(1199, 3)) + chunk("ALPH", ByteArray(33)) + webp("VP8 ").let { it.copyOfRange(12, it.size) } + chunk("EXIF", ByteArray(7))
        return "RIFF".toByteArray() + le(body.size) + body
    }

    fun avif(): ByteArray {
        fun box(type: String, d: ByteArray) = be(d.size + 8) + type.toByteArray() + d
        return box("ftyp", "avif".toByteArray() + ByteArray(4) + "mif1avif".toByteArray()) + box("meta", ByteArray(200) { 5 }) + box("mdat", Random(4).nextBytes(900))
    }
}
