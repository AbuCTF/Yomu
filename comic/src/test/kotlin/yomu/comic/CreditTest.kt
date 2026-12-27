package yomu.comic

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import org.w3c.dom.Element

class CreditTest {
    private val credit = Credit(
        title = "Pepper&Carrot, episode 3, page 2",
        makers = listOf("David Revoy", "Craig <Maloney>"),
        rights = "Pepper&Carrot by David Revoy, CC BY 4.0",
        license = "https://creativecommons.org/licenses/by/4.0/",
        source = "https://www.peppercarrot.com/?a=1&b=2",
    )
    private val jpeg = Samples.picture(120, 300)
    private val png = Samples.picture(120, 300, "png")
    private val gif = Samples.picture(120, 300, "gif")

    /** What another app reads: the piece between the two marks, wherever it is. */
    private fun wordsIn(file: ByteArray): Element {
        val text = String(file, Charsets.ISO_8859_1)
        val from = text.indexOf("<x:xmpmeta")
        val to = text.indexOf("</x:xmpmeta>")
        assertWithMessage("there are words in it").that(from).isGreaterThan(0)
        assertWithMessage("only once").that(text.indexOf("<x:xmpmeta", from + 1)).isEqualTo(-1)
        val end = "</x:xmpmeta><?xpacket end=\"r\"?>"
        assertThat(text.substring(to, to + end.length)).isEqualTo(end)
        // In a GIF the tail comes right after that, and then its end.
        if (imageType(file) == ImageType.GIF) assertThat(file.size - to - end.length).isEqualTo(258 + 1)
        val part = file.copyOfRange(from, to + "</x:xmpmeta>".length)
        return DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(ByteArrayInputStream(part)).documentElement
    }

    private fun Element.all(name: String) = getElementsByTagName(name).let { found -> (0 until found.length).map { found.item(it).textContent } }

    private fun assertSaid(file: ByteArray) {
        val words = wordsIn(file)
        assertThat(words.all("dc:title")).containsExactly("Pepper&Carrot, episode 3, page 2")
        assertThat((words.getElementsByTagName("dc:creator").item(0) as Element).all("rdf:li")).containsExactly("David Revoy", "Craig <Maloney>").inOrder()
        assertThat(words.all("dc:rights")).containsExactly("Pepper&Carrot by David Revoy, CC BY 4.0")
        assertThat(words.all("dc:source")).containsExactly("https://www.peppercarrot.com/?a=1&b=2")
        assertThat(words.all("xmpRights:WebStatement")).containsExactly("https://creativecommons.org/licenses/by/4.0/")
        assertThat((words.getElementsByTagName("cc:license").item(0) as Element).getAttribute("rdf:resource")).isEqualTo("https://creativecommons.org/licenses/by/4.0/")
    }

    private fun said(page: ByteArray, credit: Credit) = withCredit(page, credit)!!
    private fun pixels(file: ByteArray) = ImageIO.read(ByteArrayInputStream(file)).let { it.getRGB(0, 0, it.width, it.height, null, 0, it.width) }

    @Test
    fun `a jpeg and a png say who made them, and not one pixel is different`() {
        for (page in listOf(jpeg, png, gif)) {
            val file = said(page, credit)
            assertSaid(file)
            assertThat(checkPage(file)).isEqualTo(PageCheck.Whole(imageType(page)!!, ImageSize(120, 300)))
            assertThat(pixels(file)).isEqualTo(pixels(page))
        }
    }

    @Test
    fun `the words stand behind the parts of a jpeg that have to be the first`() {
        val file = said(jpeg, credit)
        // JFIF is the first part and has 16 bytes.
        assertThat(file.copyOf(20)).isEqualTo(jpeg.copyOf(20))
        assertThat(String(file, 24, 28, Charsets.ISO_8859_1)).isEqualTo("http://ns.adobe.com/xap/1.0/")
        val exif = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, 10) + "Exif\u0000\u0000..".toByteArray()
        val fromCamera = jpeg.copyOf(20) + exif + jpeg.copyOfRange(20, jpeg.size)
        val said = said(fromCamera, credit)
        assertThat(said.copyOf(20 + exif.size)).isEqualTo(fromCamera.copyOf(20 + exif.size))
        assertSaid(said)
    }

    @Test
    fun `the simplest webp gets the part that says there are words at its end`() {
        val file = said(Samples.webp, credit)
        assertSaid(file)
        assertThat(checkPage(file)).isEqualTo(PageCheck.Whole(ImageType.WEBP, ImageSize(1, 1)))
        assertThat(String(file, 12, 4, Charsets.ISO_8859_1)).isEqualTo("VP8X")
        // Words, and pixels that one can see through, as the picture itself says.
        assertThat(file[20].toInt()).isEqualTo(4 or (Samples.webp[24].toInt() and 0x10))
        // The picture itself is the same.
        assertThat(file.copyOfRange(30, 30 + Samples.webp.size - 12)).isEqualTo(Samples.webp.copyOfRange(12, Samples.webp.size))
        // All of it is counted.
        assertThat((file[4].toInt() and 255) or ((file[5].toInt() and 255) shl 8)).isEqualTo(file.size - 8)
    }

    @Test
    fun `a webp that has such a part already keeps it`() {
        val first = "VP8X".toByteArray() + byteArrayOf(10, 0, 0, 0, 0x20, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        val whole = "RIFF".toByteArray() + byteArrayOf((Samples.webp.size - 8 + first.size).toByte(), 0, 0, 0) + "WEBP".toByteArray() + first + Samples.webp.copyOfRange(12, Samples.webp.size)
        assertThat(checkPage(whole)).isEqualTo(PageCheck.Whole(ImageType.WEBP, ImageSize(1, 1)))
        val file = said(whole, credit)
        assertSaid(file)
        assertThat(checkPage(file)).isEqualTo(PageCheck.Whole(ImageType.WEBP, ImageSize(1, 1)))
        assertThat(file[20].toInt()).isEqualTo(0x24)
        assertThat(String(file, Charsets.ISO_8859_1).split("VP8X")).hasSize(2)
    }

    @Test
    fun `a page that says who made it already keeps its own words`() {
        for (page in listOf(jpeg, png, gif, Samples.webp)) {
            val file = said(page, Credit("The first", listOf("Somebody")))
            assertThat(said(file, credit)).isSameInstanceAs(file)
        }
    }

    @Test
    fun `what a picture editor has written stays, and who made it is said beside it`() {
        val tool = Credit("A title of its own")
        for (page in listOf(jpeg, png, gif, Samples.webp)) {
            val file = said(said(page, tool), credit)
            val words = wordsIn(file)
            assertThat(words.all("dc:title")).containsExactly("A title of its own")
            assertThat(words.all("dc:rights")).containsExactly("Pepper&Carrot by David Revoy, CC BY 4.0")
            assertThat(checkPage(file)).isEqualTo(checkPage(said(page, credit)))
            assertThat(checkPage(file)).isInstanceOf(PageCheck.Whole::class.java)
        }
        // Words that aren't in the usual form say nothing to anybody.
        val odd = String(said(jpeg, tool), Charsets.ISO_8859_1).replace("rdf:RDF>", "rdf:Rdf>").toByteArray(Charsets.ISO_8859_1)
        assertSaid(said(odd, credit))
    }

    @Test
    fun `a gif still moves, and gets the words before its end`() {
        // Two pictures, each with its time, and the older name.
        val blocks = gif.copyOfRange(13 + 3 * (2 shl (gif[10].toInt() and 7)), gif.size - 1)
        val moving = gif.copyOf(gif.size - 1) + blocks + byteArrayOf(0x3B)
        "GIF87a".toByteArray().copyInto(moving)
        assertThat(checkPage(moving)).isInstanceOf(PageCheck.Whole::class.java)
        val file = said(moving, credit)
        assertSaid(file)
        assertThat(String(file, 0, 6, Charsets.ISO_8859_1)).isEqualTo("GIF89a")
        assertThat(file.copyOfRange(6, moving.size - 1)).isEqualTo(moving.copyOfRange(6, moving.size - 1))
        assertThat(file.last()).isEqualTo(0x3B)
        assertThat(checkPage(file)).isEqualTo(PageCheck.Whole(ImageType.GIF, ImageSize(120, 300)))
        val reader = ImageIO.getImageReadersByFormatName("gif").next().apply { input = ImageIO.createImageInputStream(ByteArrayInputStream(file)) }
        assertThat(reader.getNumImages(true)).isEqualTo(2)
    }

    @Test
    fun `whatever is behind the end of a png does no harm`() {
        val more = png + jpeg
        val file = said(more, credit)
        assertThat(file.copyOfRange(file.size - jpeg.size, file.size)).isEqualTo(jpeg)
        assertThat(pixels(file)).isEqualTo(pixels(png))
    }

    @Test
    fun `a page with no place for words, or a damaged one, says so`() {
        for (page in listOf(Samples.avif(), jpeg.copyOf(jpeg.size / 2), ByteArray(0), "<html>".toByteArray())) assertThat(withCredit(page, credit)).isNull()
    }

    @Test
    fun `odd characters and very long names do no harm`() {
        val odd = said(jpeg, Credit("Line one\nline \u0007two \"quoted\" 漫画 \uD83D\uDE00"))
        assertThat(wordsIn(odd).all("dc:title")).containsExactly("Line one line two \"quoted\" 漫画 \uD83D\uDE00")
        // More than one part of a jpeg can hold.
        assertThat(withCredit(jpeg, Credit("a".repeat(70_000)))).isNull()
        assertThat(wordsIn(said(png, Credit("a".repeat(70_000)))).all("dc:title").single()).hasLength(70_000)
    }

    @Test
    fun `nothing is said about what nobody knows`() {
        val words = wordsIn(said(jpeg, Credit("A title")))
        for (name in listOf("dc:creator", "dc:rights", "dc:source", "xmpRights:WebStatement", "cc:license")) assertThat(words.all(name)).isEmpty()
    }
}
