package yomu.sources.cbz

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.jupiter.api.io.TempDir
import yomu.source.Problem
import yomu.source.SourceException
import yomu.sources.cbz.Samples.jpeg
import yomu.sources.cbz.Samples.png

class ImageFolderTest {
    @TempDir lateinit var temp: File
    private val comic get() = File(temp, "comic")

    private fun put(name: String, bytes: ByteArray) = File(comic, name).apply { parentFile.mkdirs() }.writeBytes(bytes)
    private fun link(name: String, target: File) {
        val at = File(comic, name).apply { parentFile.mkdirs() }.toPath()
        makeLink(at, target.toPath())
    }

    @Test fun `reads folders in the same order as files`() {
        put("Ch 10/1.jpg", jpeg("ten"))
        put("Ch 9/2.png", png())
        put("Ch 9/1.jpg", jpeg("nine"))
        put("Ch 9/.nomedia", ByteArray(0))
        put("Ch 9/Thumbs.db", ByteArray(8))
        put("ComicInfo.xml", "<ComicInfo><Series>Lantern Street</Series></ComicInfo>".encodeToByteArray())
        openComic(comic).use { folder ->
            assertEquals(listOf("Ch 9/1.jpg", "Ch 9/2.png", "Ch 10/1.jpg"), folder.pages.map { it.name })
            assertEquals(listOf("Ch 9", "Ch 10"), folder.parts().map { it.name })
            assertEquals("Lantern Street", folder.info?.series)
            val done = folder.unpack(File(temp, "out"))
            assertContentEquals(jpeg("ten"), done[2].file!!.readBytes())
        }
    }

    @Test fun `a folder may start with a dot`() {
        put(".hack Vol 1/1.jpg", jpeg())
        put(".thumbnails/1.jpg", jpeg())
        put(".trashed-1735000000-2.jpg", jpeg())
        assertEquals(listOf(".hack Vol 1/1.jpg"), openComic(comic).use { it.pages.map(ComicPage::name) })
    }

    @Test fun `a link to a file elsewhere is refused`() {
        File(temp, "private.jpg").writeBytes(jpeg())
        put("1.jpg", jpeg())
        link("2.jpg", File(temp, "private.jpg"))
        val problem = assertFailsWith<SourceException> { openComic(comic) }
        assertEquals(Problem.BROKEN, problem.problem)
        assertContains(problem.message!!, "2.jpg")
    }

    @Test fun `a link to a folder elsewhere is refused`() {
        File(temp, "comic-private").mkdirs()
        put("1.jpg", jpeg())
        link("more", File(temp, "comic-private"))
        assertFailsWith<SourceException> { openComic(comic) }
    }

    @Test fun `a link in a circle ends`() {
        put("a/1.jpg", jpeg())
        link("a/again", comic)
        assertEquals(listOf("a/1.jpg"), openComic(comic).use { it.pages.map(ComicPage::name) })
    }

    @Test fun `an empty folder says so`() {
        comic.mkdirs()
        assertContains(assertFailsWith<SourceException> { openComic(comic) }.message!!, "no pictures")
    }

    @Test fun `pages and folders have the same limits`() {
        put("1.jpg", jpeg("x".repeat(100)))
        put("2.jpg", jpeg())
        assertFailsWith<SourceException> { openComic(comic, ComicLimits(files = 1)) }
        assertFailsWith<SourceException> { openComic(comic, ComicLimits(pageBytes = 50)).use { it.unpack(File(temp, "out")) } }
        assertEquals(emptyList(), File(temp, "out").list()!!.toList())
    }
}
