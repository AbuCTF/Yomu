package yomu.comic

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.util.Random
import javax.imageio.ImageIO

class ImageTest {
    private val pages = mapOf(
        ImageType.JPEG to Samples.picture(120, 700),
        ImageType.PNG to Samples.picture(120, 700, "png"),
        ImageType.GIF to Samples.picture(120, 700, "gif"),
        ImageType.WEBP to Samples.webp,
        ImageType.AVIF to Samples.avif(),
    )
    private val sizes = mapOf(
        ImageType.JPEG to ImageSize(120, 700),
        ImageType.PNG to ImageSize(120, 700),
        ImageType.GIF to ImageSize(120, 700),
        ImageType.WEBP to ImageSize(1, 1),
        ImageType.AVIF to ImageSize(800, 2000),
    )

    @Test
    fun `whole pages of every kind pass, with their size`() {
        for ((type, bytes) in pages) {
            assertWithMessage("$type").that(checkPage(bytes)).isEqualTo(PageCheck.Whole(type, sizes[type]))
            assertWithMessage("$type").that(imageSize(bytes)).isEqualTo(sizes[type])
        }
    }

    @Test
    fun `the size is known from the first few bytes`() {
        assertThat(imageSize(pages.getValue(ImageType.JPEG).copyOf(700))).isEqualTo(ImageSize(120, 700))
        assertThat(imageSize(pages.getValue(ImageType.PNG).copyOf(64))).isEqualTo(ImageSize(120, 700))
        assertThat(imageSize("<html>".toByteArray())).isNull()
    }

    @Test
    fun `a page that was cut off anywhere is never taken for a whole one`() {
        for ((type, bytes) in pages) {
            for (length in 0 until bytes.size) {
                val check = checkPage(bytes.copyOf(length))
                assertWithMessage("$type, $length of ${bytes.size} bytes").that(check).isNotInstanceOf(PageCheck.Whole::class.java)
            }
        }
    }

    @Test
    fun `a cut page still says how large it is`() {
        val half = pages.getValue(ImageType.JPEG).let { it.copyOf(it.size / 2) }
        assertThat(checkPage(half)).isEqualTo(PageCheck.Cut(ImageType.JPEG, ImageSize(120, 700)))
    }

    @Test
    fun `an error page saved as a picture is not a page`() {
        assertThat(checkPage("<!DOCTYPE html><html>Too many requests</html>".toByteArray())).isEqualTo(PageCheck.NotAPicture("web page"))
        assertThat(checkPage("{\"error\":404}".toByteArray())).isEqualTo(PageCheck.NotAPicture("json"))
        assertThat(checkPage(ByteArray(0))).isEqualTo(PageCheck.NotAPicture("empty"))
        assertThat(checkPage(ByteArray(5000))).isEqualTo(PageCheck.NotAPicture("zeros"))
    }

    @Test
    fun `bytes after the end of a picture do no harm`() {
        val bytes = pages.getValue(ImageType.JPEG) + ByteArray(50)
        assertThat(checkPage(bytes)).isInstanceOf(PageCheck.Whole::class.java)
    }

    @Test
    fun `padding between the parts of a JPEG is no damage, because decoders skip it`() {
        val jpeg = pages.getValue(ImageType.JPEG)
        // Where each part begins, up to the picture data. Not the first, because the mark in front of it is how a JPEG is known.
        val parts = generateSequence(2) { at -> (at + 2 + jpeg.at(at + 2) * 256 + jpeg.at(at + 3)).takeIf { jpeg.at(at + 1) != 0xDA } }.drop(1).toList()
        assertThat(parts.size).isGreaterThan(4)
        for (at in parts) for (zeros in listOf(1, 2, 7)) {
            val padded = jpeg.copyOf(at) + ByteArray(zeros) + jpeg.copyOfRange(at, jpeg.size)
            assertWithMessage("$zeros zeros at $at").that(checkPage(padded)).isEqualTo(PageCheck.Whole(ImageType.JPEG, ImageSize(120, 700)))
            assertWithMessage("$zeros zeros at $at").that(imageSize(padded)).isEqualTo(ImageSize(120, 700))
            // A decoder is the witness. Java's is the same libjpeg as Android's.
            val shown = ImageIO.read(padded.inputStream())
            assertThat(shown.width to shown.height).isEqualTo(120 to 700)
        }
    }

    @Test
    fun `a JPEG that is nothing but zeros from some place on is still damaged`() {
        val jpeg = pages.getValue(ImageType.JPEG)
        for (from in listOf(4, 20, 160, 400, jpeg.size / 2)) {
            val lost = jpeg.copyOf(from).copyOf(jpeg.size)
            assertWithMessage("zeros from $from on").that(checkPage(lost)).isNotInstanceOf(PageCheck.Whole::class.java)
        }
        // And anything else than zeros between two parts is no padding.
        assertThat(checkPage(jpeg.copyOf(2) + byteArrayOf(7) + jpeg.copyOfRange(2, jpeg.size))).isInstanceOf(PageCheck.NotAPicture::class.java)
        val second = 4 + jpeg.at(4) * 256 + jpeg.at(5)
        assertThat(checkPage(jpeg.copyOf(second) + byteArrayOf(7) + jpeg.copyOfRange(second, jpeg.size))).isInstanceOf(PageCheck.Damaged::class.java)
    }

    private fun ByteArray.at(i: Int) = this[i].toInt() and 255

    @Test
    fun `random damage never crashes the check`() {
        val random = Random(2)
        for ((_, bytes) in pages) repeat(3000) {
            val broken = bytes.clone()
            repeat(1 + random.nextInt(6)) { broken[random.nextInt(minOf(broken.size, 400))] = random.nextInt(256).toByte() }
            checkPage(broken)
            imageSize(broken)
        }
    }

    @Test
    fun `a picture that claims an impossible size is refused`() {
        val png = pages.getValue(ImageType.PNG)
        fun claiming(width: Int, height: Int) = png.clone().also { b ->
            val at = java.nio.ByteBuffer.wrap(b)
            at.putInt(16, width).putInt(20, height)
            at.putInt(29, java.util.zip.CRC32().apply { update(b, 12, 17) }.value.toInt())
        }
        assertThat(checkPage(claiming(120, 700))).isEqualTo(PageCheck.Whole(ImageType.PNG, ImageSize(120, 700)))
        for ((width, height) in listOf(800 to 2_000_000_000, 60_000 to 60_000, 1 to 1_000_001)) {
            assertThat((checkPage(claiming(width, height)) as PageCheck.Damaged).size).isNull()
            assertThat(imageSize(claiming(width, height))).isNull()
        }
    }
}
