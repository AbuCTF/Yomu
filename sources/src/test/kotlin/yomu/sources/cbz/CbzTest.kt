package yomu.sources.cbz

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import yomu.source.OtherFile
import yomu.source.Problem
import yomu.source.SourceException
import yomu.sources.cbz.Samples.jpeg
import yomu.sources.cbz.Samples.png

class CbzTest {
    @TempDir lateinit var temp: File
    private val file get() = File(temp, "comic.cbz")
    private val out get() = File(temp, "out")

    private fun names(comic: File) = openComic(comic).use { it.pages.map(ComicPage::name) }
    private fun refused(comic: File, limits: ComicLimits = ComicLimits()): String {
        val problem = assertFailsWith<SourceException> { openComic(comic, limits).close() }
        assertEquals(Problem.BROKEN, problem.problem)
        return problem.message!!
    }

    // Reading

    @Test fun `unpacks the pages in reading order under plain names`() {
        file.zip("p10.jpg" to jpeg("ten"), "p2.png" to png("two"), "p1.jpg" to jpeg("one"))
        val seen = mutableListOf<Int>()
        val done = openComic(file).use { comic -> comic.unpack(out) { seen += it.number } }
        assertEquals(listOf("0001.jpg", "0002.png", "0003.jpg"), done.map { it.file!!.name })
        assertEquals(listOf("p1.jpg", "p2.png", "p10.jpg"), done.map { it.page.name })
        assertEquals(listOf(1, 2, 3), seen)
        assertContentEquals(png("two"), File(out, "0002.png").readBytes())
        assertTrue(done.all { it.problem == null })
    }

    @Test fun `goes by what a file is, not by its ending`() {
        file.zip("1.jpg" to png(), "2" to jpeg(), "3.txt" to "notes".encodeToByteArray())
        openComic(file).use { comic -> assertEquals(listOf(ImageType.PNG, ImageType.JPEG), comic.pages.map { it.type }) }
    }

    @Test fun `leaves out what computers leave behind`() {
        file.zip(
            "__MACOSX/a/._1.jpg" to jpeg(), "a/.DS_Store" to jpeg(), "a/._1.jpg" to jpeg(), ".thumbnails/1.jpg" to jpeg(),
            "a/@eaDir/1.jpg/SYNOPHOTO_THUMB_M.jpg" to jpeg(), "#recycle/1.jpg" to jpeg(), "a/.AppleDouble/1.jpg" to jpeg(),
            ".Trash-1000/files/1.jpg" to jpeg(), "a/.@__thumb/default1.jpg" to jpeg(),
            "a/Thumbs.db" to jpeg(), "a/" to ByteArray(0), "a/1.jpg" to jpeg(), "ComicInfo.xml" to "<ComicInfo/>".encodeToByteArray(),
        )
        assertEquals(listOf("a/1.jpg"), names(file))
    }

    @Test fun `a folder may start with a dot`() {
        file.zip("Vol 1/1.jpg" to jpeg(), ".hack Vol 1/1.jpg" to jpeg(), "...and then/1.jpg" to jpeg())
        assertEquals(setOf("Vol 1/1.jpg", ".hack Vol 1/1.jpg", "...and then/1.jpg"), names(file).toSet())
    }

    @Test fun `names that climb out of the folder stay harmless`() {
        file.zip("../../evil.jpg" to jpeg(), "/etc/2.jpg" to jpeg(), "./3.jpg" to jpeg())
        val done = openComic(file).use { it.unpack(out) }
        assertEquals(setOf("evil.jpg", "etc/2.jpg", "3.jpg"), done.map { it.page.name }.toSet())
        assertEquals(setOf(out.canonicalFile), done.map { it.file!!.canonicalFile.parentFile }.toSet())
        assertEquals(setOf("comic.cbz", "out"), temp.list()!!.toSet())
    }

    @Test fun `page names use plain digits on every phone`() {
        val before = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"))
            file.zip("1.jpg" to jpeg())
            assertEquals("0001.jpg", openComic(file).use { it.unpack(out) }.single().file!!.name)
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test fun `folders split with a backslash are folders`() {
        file.zip("Ch 2\\1.jpg" to jpeg(), "Ch 1\\1.jpg" to jpeg())
        assertEquals(listOf("Ch 1/1.jpg", "Ch 2/1.jpg"), names(file))
    }

    @Test fun `names in an old alphabet do not stop the comic`() {
        file.zip("第2話.jpg" to jpeg("2"), "第1話.jpg" to jpeg("1"), charset = charset("windows-31j"))
        openComic(file).use { comic ->
            assertEquals(2, comic.pages.size)
            assertContentEquals(jpeg("1"), comic.open(comic.pages[0]).use { it.readBytes() })
        }
        // The second byte of this letter is also a backslash.
        file.zip("ソ1.jpg" to jpeg(), "ソ2.jpg" to jpeg(), charset = charset("windows-31j"))
        assertEquals(1, openComic(file).use { it.parts().size })
    }

    /** Each page holds its own name, so this is the order whatever the names look like. */
    private fun contents() = openComic(file).use { comic ->
        comic.pages.map { page -> comic.open(page).use { it.readBytes() }.drop(4).toByteArray().decodeToString() }
    }

    private fun put(names: List<String>, alphabet: String = "UTF-8") =
        file.zip(*names.map { it to jpeg(it) }.toTypedArray(), charset = charset(alphabet))

    private fun keepsOrder(alphabet: String, vararg names: String) {
        put(names.toList().shuffled(kotlin.random.Random(5)), alphabet)
        assertEquals(names.toList(), contents(), alphabet)
    }

    @Test fun `full-width digits count in an old alphabet too`() {
        for (alphabet in listOf("UTF-8", "windows-31j", "GBK", "EUC-JP")) {
            keepsOrder(alphabet, "第１話/1.jpg", "第２話/1.jpg", "第１０話/1.jpg", "第２０話/1.jpg")
        }
        keepsOrder("EUC-KR", "제１화/1.jpg", "제２화/1.jpg", "제１０화/1.jpg")
        // The second byte of one letter and the first of the next look like a digit here.
        keepsOrder("GBK", "停车１/1.jpg", "停车２/1.jpg", "停车１０/1.jpg")
    }

    // On a computer Java's ZipFile opens most of the next ones too. Android's does not, which is why Cbz has its own reader.

    @Test fun `chapters numbered in words in an old alphabet`() {
        for ((alphabet, chapters) in listOf("windows-31j" to listOf("第一話", "第二話"), "EUC-KR" to listOf("제이화", "제일화"))) {
            keepsOrder(alphabet, *chapters.flatMap { chapter -> (1..10).map { "$chapter/${it.toString().padStart(3, '0')}.jpg" } }.toTypedArray())
        }
        put(listOf("00.jpg", "表1.jpg", "ソウル1.jpg", "ソウル2.jpg"), "windows-31j")
        assertEquals(1, openComic(file).use { it.parts().size })
    }

    @Test fun `a wrong UTF-8 mark on a name does not stop the comic`() {
        put(listOf("第1話.jpg", "第2話.jpg")).patch { zip -> for (at in zip.tableEntries()) zip.put(at + 46, 0xFF.toByte()) }
        assertEquals(listOf("第1話.jpg", "第2話.jpg"), contents())
    }

    @Test fun `names in two alphabets in one file`() {
        // Marked as UTF-8 only where the old alphabet lacks a letter.
        file.zip("Ch 2 第/1.jpg" to jpeg("2"), "Ch 1 한/1.jpg" to jpeg("1")).patch { zip ->
            val name = "Ch 2 第/1.jpg".encodeToByteArray()
            var at = zip.find(name)
            while (at >= 0) {
                listOf(0x91, 0xE6, 'x'.code).forEachIndexed { i, byte -> zip.put(at + 5 + i, byte.toByte()) }
                at = zip.find(name)
            }
            zip.putShort(zip.tableEntries()[0] + 8, 0)
            zip.putShort(zip.localEntries()[0] + 6, 0)
        }
        assertEquals(listOf("1", "2"), contents())
    }

    @Test fun `something in front of the ZIP does no harm`() {
        put(listOf("1.jpg", "2.jpg"))
        file.writeBytes("MZ self-extracting".encodeToByteArray() + file.readBytes())
        assertEquals(listOf("1.jpg", "2.jpg"), contents())
    }

    @Test fun `two pages with one name are both kept, the same page twice is one`() {
        fun twins(second: String) = file.zip("1.jpg" to jpeg("first"), "2.jpg" to jpeg(second), stored = true).patch { zip ->
            val two = "2.jpg".encodeToByteArray()
            var at = zip.find(two)
            while (at >= 0) {
                zip.put(at, '1'.code.toByte())
                at = zip.find(two)
            }
        }
        twins("other")
        assertEquals(listOf("first", "other"), contents())
        assertTrue(openComic(file).use { it.unpack(out) }.all { it.file != null })
        twins("first")
        assertEquals(listOf("first"), contents())
    }

    @Test fun `a new label wins over the one it replaced`() {
        file.zip(
            "1.jpg" to jpeg(), "ComicInfo.xml" to "<ComicInfo><Title>Old</Title></ComicInfo>".encodeToByteArray(),
            "ComicInfo.XML" to "<ComicInfo><Title>New</Title></ComicInfo>".encodeToByteArray(),
        )
        assertEquals("New", openComic(file).use { it.info?.title })
    }

    @Test fun `reads the label, and a bad one does not matter`() {
        file.zip("Book/ComicInfo.xml" to "<ComicInfo><Title>Rain</Title></ComicInfo>".encodeToByteArray(), "Book/1.jpg" to jpeg())
        assertEquals("Rain", openComic(file).use { it.info?.title })
        file.zip("ComicInfo.xml" to "<ComicInfo><Title>".encodeToByteArray(), "1.jpg" to jpeg())
        openComic(file).use { comic ->
            assertNull(comic.info)
            assertEquals(1, comic.pages.size)
        }
    }

    // Chapters

    @Test fun `one folder around everything is one part`() {
        file.zip("Lantern Street/2.jpg" to jpeg(), "Lantern Street/1.jpg" to jpeg())
        val part = openComic(file).use { it.parts() }.single()
        assertEquals("Lantern Street", part.name)
        assertEquals(2, part.pages.size)
    }

    @Test fun `several folders are several parts, in order`() {
        file.zip(
            "Book/Ch 10/1.jpg" to jpeg(), "Book/Ch 2/1.jpg" to jpeg(), "Book/Ch 2/2.jpg" to jpeg(), "Book/cover.jpg" to jpeg(),
        )
        val parts = openComic(file).use { it.parts() }
        assertEquals(listOf("Ch 2" to 2, "Ch 10" to 1, null to 1), parts.map { it.name to it.pages.size })
    }

    @Test fun `a part can be unpacked on its own`() {
        file.zip("Ch 1/1.jpg" to jpeg("a"), "Ch 2/1.jpg" to jpeg("b"))
        val done = openComic(file).use { it.unpack(out, it.parts()[1].pages) }
        assertContentEquals(jpeg("b"), done.single().file!!.readBytes())
        assertEquals("0001.jpg", done.single().file!!.name)
    }

    // Damage

    @Test fun `a damaged page is reported and keeps its number`() {
        file.zip("1.jpg" to jpeg("one"), "2.jpg" to jpeg("broken"), "3.jpg" to jpeg("three"), stored = true)
            .patch { it.put(it.find("broken".encodeToByteArray()), 'x'.code.toByte()) }
        openComic(file).use { comic ->
            val done = comic.unpack(out)
            assertEquals(listOf("0001.jpg", null, "0003.jpg"), done.map { it.file?.name })
            assertContains(done[1].problem!!, "Page 2")
            assertEquals(setOf("0001.jpg", "0003.jpg"), out.list()!!.toSet())
            assertFailsWith<ZipException> { comic.open(comic.pages[1]).use { it.readBytes() } }
        }
    }

    @Test fun `a page cut short inside the file is damaged`() {
        val noise = ByteArray(5000) { (it * 31 + it / 7).toByte() }
        file.zip("1.jpg" to jpeg() + noise, "2.jpg" to jpeg()).patch { zip ->
            val entry = zip.tableEntries()[0]
            zip.putInt(entry + 20, zip.getInt(entry + 20) / 2)
        }
        openComic(file).use { comic ->
            assertNull(comic.unpack(out)[0].file)
            assertFailsWith<EOFException> { comic.open(comic.pages[0]).use { it.readBytes() } }
        }
    }

    @Test fun `a page that is no picture is reported, not left out`() {
        file.zip("1.jpg" to jpeg(), "2.jpg" to "<html>Not found</html>".encodeToByteArray(), "3.jpg" to ByteArray(0), "4.jxl" to ByteArray(9))
        val done = openComic(file).use { it.unpack(out) }
        assertEquals(listOf(true, false, false, false), done.map { it.file != null })
    }

    @Test fun `a damaged page is reported when the good ones have the same odd ending`() {
        file.zip("001" to jpeg("1"), "002" to ByteArray(0), "003" to jpeg("3"))
        assertEquals(listOf(true, false, true), openComic(file).use { it.unpack(out) }.map { it.file != null })
        file.zip("1.php" to jpeg(), "2.php" to "<html>".encodeToByteArray(), "README" to ByteArray(3))
        assertEquals(listOf("1.php", "2.php"), names(file))
        file.zip("1.jpg" to jpeg(), "README" to ByteArray(3), "notes.txt" to ByteArray(3))
        assertEquals(listOf("1.jpg"), names(file))
        file.zip("README" to "hello".encodeToByteArray())
        assertContains(refused(file), "no pictures")
    }

    @Test fun `closing the comic in the middle of a page is not damage`() {
        for (stored in listOf(true, false)) {
            // Noise, so that it does not shrink to something read in one go.
            file.zip("1.jpg" to jpeg() + kotlin.random.Random(1).nextBytes(500_000), stored = stored)
            val comic = openComic(file)
            val page = comic.open(comic.pages[0])
            page.read(ByteArray(10))
            comic.close()
            for (read in listOf({ page.readBytes() }, { comic.open(comic.pages[0]) })) {
                val thrown = assertFailsWith<IOException> { read() }
                assertTrue(thrown !is ZipException && thrown !is EOFException, "$thrown")
            }
            assertFailsWith<IOException> { comic.unpack(File(temp, "out$stored")) }
            assertEquals(emptyList(), File(temp, "out$stored").list()!!.toList())
        }
    }

    @Test fun `a file packed in an unknown way says so`() {
        file.zip("1.jpg" to jpeg(), "2.jpg" to jpeg()).patch { zip ->
            zip.putShort(zip.tableEntries()[1] + 10, 93)
            zip.putShort(zip.localEntries()[1] + 8, 93)
        }
        assertContains(refused(file), "packed in a way")
    }

    @Test fun `a file that is not a comic says why`() {
        file.writeBytes("Rar!".encodeToByteArray() + Samples.bytes(0x1A, 7, 1, 0) + ByteArray(40))
        assertContains(refused(file), "RAR")
        file.writeBytes(Samples.bytes(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) + ByteArray(40))
        assertContains(refused(file), "7-Zip")
        file.writeBytes("%PDF-1.7".encodeToByteArray())
        assertContains(refused(file), "PDF")
        file.writeBytes(ByteArray(0))
        assertContains(refused(file), "not a CBZ")
        file.zip("read me.txt" to ByteArray(4))
        assertContains(refused(file), "no pictures")
        file.zip("Vol 1.cbz" to ByteArray(4), "Vol 2.cbz" to ByteArray(4))
        assertContains(refused(file), "other comic files")
        file.zip("1.jpg" to ByteArray(4))
        assertContains(refused(file), "None of the pictures")
    }

    @Test fun `a whole file that is something else is told apart from a damaged one, which may be better the next time`() {
        fun opened(make: () -> Unit): SourceException { make(); return assertFailsWith<SourceException> { openComic(file) } }
        val locked = { file.zip("1.jpg" to jpeg()).patch { zip -> zip.putShort(zip.tableEntries()[0] + 8, 9) } }
        val packed = { file.zip("1.jpg" to jpeg()).patch { zip -> zip.putShort(zip.tableEntries()[0] + 10, 93) } }
        for (start in listOf("Rar!\u001A", "7z\u00BC\u00AF", "%PDF-1.7")) assertIs<OtherFile>(opened { file.writeBytes(start.toByteArray(Charsets.ISO_8859_1) + ByteArray(40)) }, start)
        for (make in listOf(locked, packed, { file.zip("read me.txt" to ByteArray(4)) }, { file.zip("Vol 1.cbz" to ByteArray(4)) })) assertIs<OtherFile>(opened { make() })

        val cut = { file.zip("1.jpg" to jpeg()); file.writeBytes(file.readBytes().let { it.copyOf(it.size / 2) }) }
        val unread = { file.zip("1" to jpeg()).patch { zip -> zip.putInt(zip.localEntries()[0], 0) } }
        for (make in listOf(cut, unread, { file.zip() }, { file.zip("1.jpg" to ByteArray(4)) }, { file.writeBytes(ByteArray(0)) })) assertFalse(opened { make() } is OtherFile)
    }

    @Test fun `a missing file is gone, not broken`() {
        assertEquals(Problem.GONE, assertFailsWith<SourceException> { openComic(File(temp, "nope.cbz")) }.problem)
    }

    @Test fun `a download that was cut short says so`() {
        file.zip("1.jpg" to jpeg("x".repeat(500)), "2.jpg" to jpeg("y".repeat(500)))
        val whole = file.readBytes()
        for (size in listOf(30, whole.size / 2, whole.size - 1)) {
            file.writeBytes(whole.copyOf(size))
            assertContains(refused(file), "its end is missing")
        }
    }

    @Test fun `a password is named as the reason`() {
        file.zip("1.jpg" to jpeg(), "2.jpg" to jpeg()).patch { zip ->
            zip.putShort(zip.tableEntries()[1] + 8, 9)
            zip.putShort(zip.localEntries()[1] + 6, 9)
        }
        assertContains(refused(file), "password")
    }

    @Test fun `a comment at the end does no harm`() {
        java.util.zip.ZipOutputStream(file.outputStream()).use { zip ->
            zip.setComment("made with care PK\u0005\u0006")
            zip.putNextEntry(java.util.zip.ZipEntry("1.jpg"))
            zip.write(jpeg())
        }
        assertEquals(listOf("1.jpg"), names(file))
    }

    @Test fun `random damage never escapes as anything but a plain answer`() {
        file.zip("Ch 1/1.jpg" to jpeg("one".repeat(40)), "Ch 1/2.png" to png("two".repeat(40)), "ComicInfo.xml" to "<ComicInfo/>".encodeToByteArray())
        val whole = file.readBytes()
        val random = kotlin.random.Random(3)
        repeat(1000) { round ->
            val bytes = whole.copyOf()
            repeat(random.nextInt(1, 4)) { bytes[random.nextInt(bytes.size)] = random.nextInt().toByte() }
            file.writeBytes(bytes)
            try {
                openComic(file).use { it.unpack(File(temp, "r$round")) }
            } catch (_: SourceException) {
            } catch (e: Throwable) {
                throw AssertionError("round $round", e)
            }
        }
    }

    // Files built to do harm

    @Test fun `a page that unpacks to far more than its size stops everything`() {
        file.zip("1.jpg" to jpeg(), "2.png" to zeros(40 * 1024 * 1024))
        val problem = assertFailsWith<SourceException> { openComic(file).use { it.unpack(out) } }
        assertContains(problem.message!!, "far more")
        assertEquals(emptyList(), out.list()!!.toList())
    }

    @Test fun `a page that lies about its size is still stopped`() {
        file.zip("1.png" to zeros(40 * 1024 * 1024)).patch { zip -> zip.putInt(zip.tableEntries()[0] + 24, 10) }
        assertFailsWith<SourceException> { openComic(file).use { it.unpack(out) } }
        assertEquals(emptyList(), out.list()!!.toList())
    }

    @Test fun `many pages may not add up to more than the limit`() {
        val page = zeros(10 * 1024 * 1024)
        file.zip(*Array(5) { "$it.png" to page })
        assertFailsWith<SourceException> { openComic(file).use { it.unpack(out) } }
        file.zip("1.png" to png("a".repeat(600)), "2.png" to png("b".repeat(600)), stored = true)
        assertFailsWith<SourceException> { openComic(file, ComicLimits(totalBytes = 1000)).use { it.unpack(out) } }
        assertEquals(2, openComic(file, ComicLimits(totalBytes = 2000)).use { it.unpack(out) }.size)
    }

    @Test fun `a blank page may shrink a lot`() {
        file.zip("1.png" to zeros(8 * 1024 * 1024))
        assertNotNull(openComic(file).use { it.unpack(out) }.single().file)
    }

    @Test fun `too many files are refused before they are loaded`() {
        file.zip(*Array(30) { "$it.jpg" to jpeg() })
        assertContains(refused(file, ComicLimits(files = 29)), "more than a comic")
        assertEquals(30, names(file).size)
        // A lie about the count does not help.
        file.patch { zip -> zip.putShort(zip.limit() - 12, 1) }
        assertContains(refused(file, ComicLimits(files = 2)), "more than a comic")
    }

    @Test fun `a label that unpacks to far too much is left out`() {
        file.zip("1.jpg" to jpeg(), "ComicInfo.xml" to ByteArray(6 * 1024 * 1024) { ' '.code.toByte() } + "<ComicInfo/>".encodeToByteArray())
        assertNull(openComic(file).use { it.info })
    }

    // Stopping

    @Test fun `stopping halfway leaves nothing behind`() {
        file.zip("1.jpg" to jpeg(), "2.jpg" to jpeg(), "3.jpg" to jpeg())
        assertFailsWith<IllegalStateException> { openComic(file).use { comic -> comic.unpack(out) { if (it.number == 2) error("stop") } } }
        assertEquals(emptyList(), out.list()!!.toList())
    }

    @Test fun `pages that are already there are left alone`() {
        file.zip("1.jpg" to jpeg("old"), "2.jpg" to jpeg())
        openComic(file).use { comic ->
            comic.unpack(out)
            assertFailsWith<IOException> { comic.unpack(out) }
        }
        assertEquals(setOf("0001.jpg", "0002.jpg"), out.list()!!.toSet())
        val prepared = File(temp, "prepared").apply { mkdirs() }
        File(prepared, ".nomedia").writeText("")
        assertEquals(2, openComic(file).use { it.unpack(prepared) }.size)
    }

    @Test fun `a full disk is not blamed on the page`() {
        val full = File("/dev/full")
        assumeTrue(full.exists(), "Only Linux has a disk that is always full")
        file.zip("1.jpg" to jpeg(), "2.jpg" to jpeg())
        openComic(file).use { comic ->
            assertFailsWith<IOException> {
                comic.unpack(out) { if (it.number == 1) makeLink(File(out, "0002.jpg").toPath(), full.toPath()) }
            }
        }
        assertEquals(emptyList(), out.list()!!.toList())
    }

    @Test fun `trouble with storage is not blamed on the page`() {
        file.zip("1.jpg" to jpeg())
        out.writeText("a file where the folder should go")
        assertFailsWith<IOException> { openComic(file).use { it.unpack(out) } }
        // Stands in for a full disk: the page's own file cannot be written.
        file.zip("1.jpg" to jpeg(), "2.jpg" to jpeg())
        val taken = File(temp, "taken")
        assertFailsWith<IOException> { openComic(file).use { comic -> comic.unpack(taken) { File(taken, "0002.jpg/x").mkdirs() } } }
    }
}
