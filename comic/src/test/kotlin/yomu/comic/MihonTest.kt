package yomu.comic

import com.google.common.truth.Truth.assertThat
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.random.Random
import org.junit.Test

/** The files are made here, field by field, as the app writes them. */
class MihonTest {
    private fun read(bytes: ByteArray) = readMihonBackup(bytes.inputStream())
    private fun comics(bytes: ByteArray) = (read(bytes) as LibraryElsewhere.Comics).comics

    private val lantern = comic(
        "The Lantern Courier", source = 7_712_345_678_901_234_567,
        chapters = listOf(
            chapter("/c/1", "Chapter 1", 1f, read = true), chapter("/c/2", "Chapter 2: Rain", 2f, read = true), chapter("/c/3", "Chapter 3", 3f, page = 11),
            chapter("/c/4", "Chapter 4", 4f),
        ),
        history = mapOf("/c/1" to 1_700_000_000_000, "/c/3" to 1_700_000_500_000),
    )

    @Test fun `a comic comes with the chapters that somebody has opened, and when that was`() {
        val comic = comics(pack(lantern + source(7_712_345_678_901_234_567, "A place"))).single()
        assertThat(comic.title).isEqualTo("The Lantern Courier")
        assertThat(comic.source).isEqualTo("A place")
        assertThat(comic.chapters).containsExactly(
            ChapterElsewhere("Chapter 1", null, "1", true, 0, 1_700_000_000_000),
            ChapterElsewhere("Chapter 2: Rain", null, "2", true, 0, 0),
            ChapterElsewhere("Chapter 3", null, "3", false, 11, 1_700_000_500_000),
        ).inOrder()
    }

    @Test fun `a file that isn't packed is the same`() = assertThat(comics(lantern).single().chapters).hasSize(3)

    @Test fun `a comic that nobody has begun is there too`() {
        assertThat(comics(pack(comic("Later")))).containsExactly(ComicElsewhere("Later", null, emptyList()))
    }

    @Test fun `what somebody only looked at there isn't in the library`() {
        assertThat(comics(pack(comic("Mine") + comic("Seen once", inLibrary = false))).map { it.title }).containsExactly("Mine")
        assertThat(comics(pack(comic("Seen once", inLibrary = false)))).isEmpty()
    }

    @Test fun `the number of a chapter is as in its name where both mean the same`() {
        fun number(name: String, number: Float?) = comics(comic("One", chapters = listOf(chapter("/1", name, number, read = true)))).single().chapters.single().number
        assertThat(number("Chapter 10.10", 10.1f)).isEqualTo("10.10")
        assertThat(number("Chapter 010", 10f)).isEqualTo("10")
        assertThat(number("Season 2 Episode 5", 105f)).isEqualTo("105")
        assertThat(number("The wrong address", 12.5f)).isEqualTo("12.5")
        assertThat(number("Chapter 7", -1f)).isEqualTo("7")
        assertThat(number("Chapter 0", null)).isEqualTo("0")
        assertThat(number("Prologue", -1f)).isNull()
        assertThat(number("Prologue", Float.NaN)).isNull()
    }

    @Test fun `a library without a comic is still one`() = assertThat(comics(pack(part(2, string(1, "Favorites") + whole(2, 0))))).isEmpty()

    @Test fun `fields that nobody knows are left alone`() {
        val odd = whole(900, 5) + part(901, ByteArray(300)) + bytes(902 shl 3 or 5) + ByteArray(4) + bytes(903 shl 3 or 1) + ByteArray(8)
        assertThat(comics(pack(odd + part(1, string(2, "/m") + string(3, "One") + odd) + odd)).single().title).isEqualTo("One")
    }

    @Test fun `another file isn't one`() {
        for (other in listOf("", "\n", "\nOnce upon a time", """{"yomu":1,"savedAt":0,"places":[]}""", "PK\u0003\u0004", "<html></html>")) assertThat(read(other.encodeToByteArray())).isEqualTo(LibraryElsewhere.NotOne)
        assertThat(read(pack("Only words".encodeToByteArray()))).isEqualTo(LibraryElsewhere.NotOne)
        assertThat(read(byteArrayOf(0x1F, 0x8B.toByte()))).isEqualTo(LibraryElsewhere.NotOne)
    }

    @Test fun `a file that breaks off gives what came before that`() {
        val packed = pack(lantern + (1..200).fold(ByteArray(0)) { all, i -> all + comic("Comic $i ${Random(i).nextLong()}") })
        val half = read(packed.copyOf(packed.size / 2)) as LibraryElsewhere.Comics
        assertThat(half.isWhole).isFalse()
        assertThat(half.comics.first().title).isEqualTo("The Lantern Courier")
        assertThat(half.comics.size).isIn(20..180)
        assertThat((read(packed) as LibraryElsewhere.Comics).isWhole).isTrue()
    }

    @Test fun `one damaged comic doesn't cost the others`() {
        val file = read(comic("One") + part(1, byteArrayOf(0x12, 0x7F, 1, 2)) + comic("Two")) as LibraryElsewhere.Comics
        assertThat(file.comics.map { it.title }).containsExactly("One", "Two").inOrder()
        assertThat(file.isWhole).isFalse()
    }

    /** It says that two gigabytes follow, and has ten bytes. */
    @Test fun `a small file with a million chapters in one comic doesn't fill the memory`() {
        val one = part(16, whole(4, 1))
        val many = ByteArray(one.size * 1_000_000) { one[it % one.size] }
        assertThat(comics(pack(part(1, whole(1, 1) + string(2, "/m/one") + string(3, "One") + many))).single().chapters.size).isEqualTo(20_000)
    }

    @Test fun `a length that isn't true takes no memory`() {
        val liar = bytes(1 shl 3 or 2) + number(Int.MAX_VALUE.toLong()) + ByteArray(10)
        assertThat(read(comic("One") + liar)).isInstanceOf(LibraryElsewhere.Comics::class.java)
        assertThat(read(comic("One") + bytes(1 shl 3 or 2) + number(-1) + ByteArray(10))).isInstanceOf(LibraryElsewhere.Comics::class.java)
    }

    @Test fun `a file that is broken anywhere never ends the app`() {
        val whole = lantern + comic("Two") + source(1, "A place")
        val packed = pack(whole)
        repeat(4_000) { round ->
            val random = Random(round)
            val file = (if (round % 2 == 0) whole else packed).copyOf()
            repeat(random.nextInt(1, 6)) { file[random.nextInt(file.size)] = random.nextInt().toByte() }
            read(if (random.nextInt(4) == 0) file.copyOf(random.nextInt(file.size)) else file)
        }
    }

    private companion object {
        fun pack(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

        fun number(value: Long): ByteArray {
            val out = ByteArrayOutputStream()
            var left = value
            while (left and 0x7F.inv() != 0L) {
                out.write((left and 0x7F or 0x80).toInt())
                left = left ushr 7
            }
            out.write(left.toInt())
            return out.toByteArray()
        }

        fun bytes(tag: Int) = number(tag.toLong())
        fun whole(field: Int, value: Long) = bytes(field shl 3) + number(value)
        fun part(field: Int, value: ByteArray) = bytes(field shl 3 or 2) + number(value.size.toLong()) + value
        fun string(field: Int, value: String) = part(field, value.encodeToByteArray())
        fun decimal(field: Int, value: Float) = bytes(field shl 3 or 5) + value.toRawBits().let { bits -> ByteArray(4) { (bits shr 8 * it).toByte() } }

        fun chapter(url: String, name: String, number: Float?, read: Boolean = false, page: Long = 0) = part(
            16, string(1, url) + string(2, name) + string(3, "Somebody") + (if (read) whole(4, 1) else ByteArray(0)) + (if (page > 0) whole(6, page) else ByteArray(0)) +
                whole(7, 1_690_000_000_000) + (if (number != null) decimal(9, number) else ByteArray(0)) + whole(10, 3),
        )

        fun comic(title: String, source: Long = 1, chapters: List<ByteArray> = emptyList(), history: Map<String, Long> = emptyMap(), inLibrary: Boolean = true) = part(
            1, whole(1, source) + string(2, "/m/$title") + string(3, title) + string(7, "Action") + string(7, "Mystery") + whole(8, 1) + whole(13, 1_680_000_000_000) +
                chapters.fold(ByteArray(0)) { all, one -> all + one } + whole(17, 0) + (if (inLibrary) ByteArray(0) else whole(100, 0)) +
                history.entries.fold(ByteArray(0)) { all, (url, at) -> all + part(104, string(1, url) + whole(2, at) + whole(3, 60_000)) },
        )

        fun source(id: Long, name: String) = part(101, string(1, name) + whole(2, id))
    }
}
