package yomu.comic

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.nio.file.FileSystems
import java.nio.file.Files
import java.util.Random
import kotlin.concurrent.thread

class ZipTest {
    @get:Rule val folder = TemporaryFolder()

    private val one = Samples.picture(80, 200, text = "1")
    private val two = Samples.picture(80, 220, text = "2")
    private val text = ByteArray(300_000) { (it % 7 + 'a'.code).toByte() }

    private fun open(bytes: ByteArray) = Zip.open(ArrayBytes(bytes))
    private fun trouble(block: () -> Unit) = assertThrows(ZipException::class.java) { block() }.trouble

    @Test
    fun `reads packed and unpacked files byte for byte`() {
        for (stored in listOf(true, false)) {
            val zip = open(Samples.zip("1.jpg" to one, "2.jpg" to two, "a.txt" to text, "empty.jpg" to ByteArray(0), stored = stored))
            assertThat(zip.cut).isFalse()
            assertThat(zip.entries.map { it.name }).containsExactly("1.jpg", "2.jpg", "a.txt", "empty.jpg").inOrder()
            assertThat(zip.read(zip.entries[0])).isEqualTo(one)
            assertThat(zip.read(zip.entries[1])).isEqualTo(two)
            assertThat(zip.read(zip.entries[2])).isEqualTo(text)
            assertThat(zip.read(zip.entries[3])).isEmpty()
            assertThat(zip.head(zip.entries[2], 100)).isEqualTo(text.copyOf(100))
        }
    }

    @Test
    fun `reads a file on disk from several threads at once`() {
        val file = folder.newFile("a.cbz").apply { writeBytes(Samples.zip("1.jpg" to one, "2.jpg" to two, "a.txt" to text)) }
        val random = RandomAccessFile(file, "r")
        val zip = Zip.open(ChannelBytes(random.channel, random))
        val wrong = java.util.concurrent.atomic.AtomicInteger()
        (1..8).map { n ->
            thread {
                repeat(50) {
                    val at = (it + n) % 3
                    if (!zip.read(zip.entries[at]).contentEquals(listOf(one, two, text)[at])) wrong.incrementAndGet()
                }
            }
        }.forEach { it.join() }
        zip.close()
        assertThat(wrong.get()).isEqualTo(0)
    }

    @Test
    fun `reads a ZIP with a comment and one with something in front of it`() {
        val zip = Samples.zip("1.jpg" to one, comment = "PK\u0005\u0006 drawn for a test")
        assertThat(open(zip).let { it.read(it.entries[0]) }).isEqualTo(one)
        val moved = ByteArray(1000) + Samples.zip("1.jpg" to one)
        assertThat(open(moved).let { it.read(it.entries[0]) }).isEqualTo(one)
    }

    @Test
    fun `reads names in Korean, Japanese and Chinese, however the ZIP wrote them down`() {
        val names = arrayOf("나 혼자만/01화 001.jpg", "第２話/００２.jpg", "独自/第3页.jpg")
        val flagged = Samples.zip(*names.map { it to one }.toTypedArray())
        assertThat(open(flagged).entries.map { it.name }).containsExactlyElementsIn(names).inOrder()

        // Many programs write UTF-8 and don't say so.
        val silent = flagged.copyOf()
        for (i in 0..silent.size - 10) {
            val at = if (silent[i] != 'P'.code.toByte() || silent[i + 1] != 'K'.code.toByte()) 0 else if (silent[i + 2].toInt() == 3) 7 else if (silent[i + 2].toInt() == 1) 9 else 0
            if (at > 0) silent[i + at] = (silent[i + at].toInt() and 0x08.inv()).toByte()
        }
        assertThat(silent).isNotEqualTo(flagged)
        assertThat(open(silent).entries.map { it.name }).containsExactlyElementsIn(names).inOrder()

        // Old Windows programs use the letters of their country. The names are lost then, but not the pages or their order.
        for ((charset, start) in listOf("Shift_JIS" to "第１話", "EUC-KR" to "일화", "GBK" to "第一话")) {
            val bytes = java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(bytes, java.nio.charset.Charset.forName(charset)).use { zip ->
                for ((i, page) in listOf(one, two).withIndex()) {
                    zip.putNextEntry(java.util.zip.ZipEntry("$start/00${i + 1}.jpg"))
                    zip.write(page)
                }
            }
            val zip = open(bytes.toByteArray())
            val pages = pagesOf(zip.entries) { it.name }.map { (it as Slot.File).file }
            assertThat(pages.map { zip.read(it).size }).containsExactly(one.size, two.size).inOrder()
        }
    }

    @Test
    fun `reads a ZIP made for large files`() {
        val path = folder.root.toPath().resolve("large.zip")
        FileSystems.newFileSystem(path, mapOf("create" to "true", "forceZIP64End" to "true")).use {
            Files.write(it.getPath("1.jpg"), one)
        }
        assertThat(open(Files.readAllBytes(path)).let { it.read(it.entries[0]) }).isEqualTo(one)
    }

    @Test
    fun `gives what is left of a ZIP that was cut off`() {
        for (stored in listOf(true, false)) {
            val whole = Samples.zip("1.jpg" to one, "2.jpg" to two, "3.jpg" to one, stored = stored)
            val zip = open(whole.copyOf(whole.size * 3 / 4))
            assertThat(zip.cut).isTrue()
            assertThat(zip.read(zip.entries[0])).isEqualTo(one)
            assertThat(zip.read(zip.entries[1])).isEqualTo(two)
            if (zip.entries.size > 2) assertThat(trouble { zip.read(zip.entries[2]) }).isEqualTo(ZipTrouble.CUT)
        }
    }

    @Test
    fun `knows a repaired comic from another one with the same names`() {
        val three = one.reversedArray()
        val hurt = open(Samples.zip("1.jpg" to one, "2.jpg" to two))
        assertThat(hurt.isMostlyIn(open(Samples.zip("001.jpg" to one, "002.jpg" to two, "003.jpg" to three)))).isTrue()
        assertThat(hurt.isMostlyIn(open(Samples.zip("1.jpg" to three, "2.jpg" to two.reversedArray())))).isFalse()
        // Half isn't most, and nothing isn't either.
        assertThat(hurt.isMostlyIn(open(Samples.zip("1.jpg" to one, "2.jpg" to three)))).isFalse()
        assertThat(open(Samples.zip("notes.txt" to one)).isMostlyIn(hurt)).isFalse()
    }

    @Test
    fun `one damaged page leaves the others alone`() {
        val bytes = Samples.zip("1.jpg" to one, "2.jpg" to two, stored = true)
        bytes[100] = (bytes[100] + 1).toByte()
        val zip = open(bytes)
        assertThat(trouble { zip.read(zip.entries[0]) }).isEqualTo(ZipTrouble.DAMAGED)
        assertThat(zip.read(zip.entries[1])).isEqualTo(two)
    }

    @Test
    fun `says what is wrong with a file that is no ZIP`() {
        assertThat(trouble { open(ByteArray(0)) }).isEqualTo(ZipTrouble.NOT_A_ZIP)
        assertThat(trouble { open(one) }).isEqualTo(ZipTrouble.NOT_A_ZIP)
        assertThat(trouble { open("Rar!\u001A\u0007".toByteArray()) }).isEqualTo(ZipTrouble.NOT_A_ZIP)
    }

    @Test
    fun `says that a page needs a password`() {
        val bytes = Samples.zip("1.jpg" to one, stored = true)
        val central = (0..bytes.size - 4).first { bytes[it] == 'P'.code.toByte() && bytes[it + 1] == 'K'.code.toByte() && bytes[it + 2] == 1.toByte() }
        bytes[central + 8] = 1
        assertThat(trouble { open(bytes).let { it.read(it.entries[0]) } }).isEqualTo(ZipTrouble.LOCKED)
    }

    @Test
    fun `a size that can't be true is refused before any memory is taken`() {
        // One entry that says how large it is in the long form, and lies.
        fun lying(size: Long, packed: Long): ByteArray {
            val zip = Samples.zip("1.jpg" to one, stored = true)
            val central = (0..zip.size - 46).last { zip[it] == 'P'.code.toByte() && zip[it + 1] == 'K'.code.toByte() && zip[it + 2].toInt() == 1 }
            val extra = java.nio.ByteBuffer.allocate(20).order(java.nio.ByteOrder.LITTLE_ENDIAN).putShort(1).putShort(16).putLong(size).putLong(packed).array()
            val end = zip.size - 22
            val out = java.nio.ByteBuffer.wrap(zip.copyOf(end) + extra + zip.copyOfRange(end, zip.size)).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            out.putInt(central + 20, -1).putInt(central + 24, -1).putShort(central + 30, 20)
            out.putInt(end + 20 + 12, end + 20 - central)
            return out.array()
        }
        val honest = open(lying(one.size.toLong(), one.size.toLong()))
        assertThat(honest.read(honest.entries[0])).isEqualTo(one)
        for ((size, packed) in listOf(-1L to one.size.toLong(), one.size.toLong() to -1L, Long.MIN_VALUE to Long.MAX_VALUE, 120_000_000L to one.size.toLong())) {
            val zip = open(lying(size, packed))
            assertThat(trouble { zip.read(zip.entries[0]) }).isEqualTo(ZipTrouble.DAMAGED)
            assertThat(trouble { zip.head(zip.entries[0], 100) }).isEqualTo(ZipTrouble.DAMAGED)
        }
        assertThat(assertThrows(ZipException::class.java) { honest.read(honest.entries[0], most = 100) }.trouble).isEqualTo(ZipTrouble.TOO_BIG)
    }

    @Test
    fun `an empty ZIP has no pages and no trouble`() {
        assertThat(open(Samples.zip()).entries).isEmpty()
    }

    /** Whatever happens to the bytes: a page is right, or there is a [ZipException]. Never another error, never a wrong page. */
    @Test
    fun `five thousand broken files never crash it and never give a wrong page`() {
        val random = Random(1)
        val whole = listOf(true, false).map { Samples.zip("1.jpg" to one, "2.jpg" to two, "3.txt" to text.copyOf(5000), stored = it) }
        val right = listOf(one, two, text.copyOf(5000))
        repeat(5000) { n ->
            var bytes = whole[n % 2].clone()
            repeat(1 + random.nextInt(4)) {
                // Half of the damage goes to the end, where the list of files is.
                val at = if (random.nextBoolean()) random.nextInt(bytes.size) else bytes.size - 1 - random.nextInt(minOf(250, bytes.size))
                bytes[at] = random.nextInt(256).toByte()
            }
            if (n % 5 == 0) bytes = bytes.copyOf(1 + random.nextInt(bytes.size))
            try {
                val zip = open(bytes)
                for (entry in zip.entries) {
                    try {
                        val page = zip.read(entry)
                        if (page.isNotEmpty()) assertThat(right.any { it.contentEquals(page) }).isTrue()
                    } catch (_: ZipException) {
                    }
                }
            } catch (_: ZipException) {
            }
        }
    }
}
