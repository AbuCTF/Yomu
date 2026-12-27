package yomu.comic

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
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
            ChapterElsewhere("Chapter 1", null, "1", true, 0, 1_700_000_000_000, time = 60_000),
            ChapterElsewhere("Chapter 2: Rain", null, "2", true, 0, 0),
            ChapterElsewhere("Chapter 3", null, "3", false, 11, 1_700_000_500_000, time = 60_000),
        ).inOrder()
    }

    @Test fun `a file that isn't packed is the same`() = assertThat(comics(lantern).single().chapters).hasSize(3)

    @Test fun `a comic that nobody has begun is there too`() {
        assertThat(comics(pack(comic("Later")))).containsExactly(ComicElsewhere("Later", null, emptyList()))
    }

    @Test fun `the lists of a comic are found by their place among the others, although their names come after it`() {
        val file = read(pack(comic("One", more = whole(17, 2) + whole(17, 0)) + comic("Two", more = part(17, number(1) + number(300))) + comic("Three", more = whole(17, 9)) + list("Rainy days", 2) + list("Favorites", null) + list("Later", 300) + list("Again", 1) + list("", 9)))
        file as LibraryElsewhere.Comics
        assertThat(file.comics.map { it.lists }).containsExactly(listOf("Favorites", "Rainy days"), listOf("Again", "Later"), emptyList<String>()).inOrder()
        assertThat(file.lists).containsExactly("Favorites", "Again", "Rainy days", "Later").inOrder()
        assertThat(file.isWhole).isTrue()
    }

    @Test fun `two lists with the same number are one, because nobody can tell them apart`() {
        val file = read(comic("One", more = whole(17, 0)) + comic("Two", more = whole(17, 1)) + list("Finished", null) + list("Favorites", null) + list("Favorites", null) + list("Winter", 1)) as LibraryElsewhere.Comics
        assertThat(file.lists).containsExactly("Finished, Favorites", "Winter").inOrder()
        assertThat(file.comics.map { it.lists.single() }).containsExactly("Finished, Favorites", "Winter").inOrder()
    }

    @Test fun `a chapter that was marked as not read is still one that somebody was in`() {
        val chapters = listOf(chapter("/1", "Chapter 1", 1f), chapter("/2", "Chapter 2", 2f), chapter("/3", "Chapter 3", 3f, read = true))
        val some = comics(comic("One", chapters = chapters, history = mapOf("/1" to 5L, "/3" to 6L))).single().chapters
        assertThat(some.map { it.number to it.isBegun }).containsExactly("1" to false, "3" to true).inOrder()
        assertThat(some.first().run { at to time }).isEqualTo(5L to 60_000L)
    }

    @Test fun `a comic that isn't on a list is on none, also if the first list has no number`() {
        val odd = part(17, ByteArray(0)) + bytes(17 shl 3 or 5) + ByteArray(4)
        assertThat((read(comic("One") + comic("Two", more = odd) + list("Favorites", null)) as LibraryElsewhere.Comics).comics.flatMap { it.lists }).isEmpty()
    }

    @Test fun `a damaged list costs no comic`() {
        val file = read(comic("One", more = whole(17, 0) + whole(17, 1)) + part(2, byteArrayOf(0x0A, 0x7F, 1)) + list("Favorites", 1)) as LibraryElsewhere.Comics
        assertThat(file.comics.single().lists).containsExactly("Favorites")
        assertThat(file.isWhole).isFalse()
    }

    @Test fun `what somebody means to do with a comic is what the services say that count what they read`() {
        fun aims(vararg said: Pair<Long, Long?>) = comics(comic("One", more = said.fold(ByteArray(0)) { all, (service, word) -> all + tracked(service, word) })).single().aims.map { it.name }
        val words = mapOf(
            // MyAnimeList, AniList, Kitsu, Shikimori, Bangumi, MangaUpdates, Hikka, MangaBaka and Comick
            1L to mapOf(1L to "READING", 2L to "READING", 3L to "PAUSED", 4L to "DROPPED", 6L to "LATER", 7L to "READING"),
            2L to mapOf(1L to "READING", 2L to "READING", 3L to "PAUSED", 4L to "DROPPED", 5L to "LATER", 6L to "READING"),
            3L to mapOf(1L to "READING", 2L to "READING", 3L to "PAUSED", 4L to "DROPPED", 5L to "LATER"),
            4L to mapOf(1L to "READING", 2L to "READING", 3L to "PAUSED", 4L to "DROPPED", 5L to "LATER", 6L to "READING"),
            5L to mapOf(1L to "LATER", 2L to "READING", 3L to "READING", 4L to "PAUSED", 5L to "DROPPED"),
            7L to mapOf(null to "READING", 1L to "LATER", 2L to "READING", 3L to "PAUSED", 4L to "PAUSED"),
            10L to mapOf(null to "READING", 1L to "READING", 2L to "PAUSED", 3L to "DROPPED", 4L to "LATER", 5L to "READING"),
            11L to mapOf(1L to "READING", 2L to "READING", 3L to "PAUSED", 4L to "DROPPED", 5L to "LATER", 6L to "READING", 7L to "LATER"),
            12L to mapOf(1L to "READING", 2L to "READING", 3L to "PAUSED", 4L to "DROPPED", 5L to "LATER"),
        )
        for ((service, all) in words) for ((word, aim) in all) assertWithMessage("$service says $word").that(aims(service to word)).containsExactly(aim)
        assertThat(aims(2L to 3L, 7L to null)).containsExactly("PAUSED", "READING")
        assertThat(aims(2L to 3L, 1L to 3L)).containsExactly("PAUSED")
        for (other in listOf(6L to 1L, 8L to 2L, 9L to 3L, 13L to 1L, 1L to null, 1L to 5L, 2L to -1L, 7L to 101L)) assertWithMessage("$other").that(aims(other)).isEmpty()
        assertThat(aims()).isEmpty()
    }

    @Test fun `a time that can't be is none`() {
        fun time(history: ByteArray) = comics(comic("One", chapters = listOf(chapter("/1", "Chapter 1", 1f, read = true)), more = part(104, string(1, "/1") + history))).single().chapters.single().run { at to time }
        assertThat(time(whole(2, 5) + whole(3, 90_000))).isEqualTo(5L to 90_000L)
        assertThat(time(whole(2, 5))).isEqualTo(5L to 0L)
        assertThat(time(whole(2, 5) + whole(3, -90_000))).isEqualTo(5L to 0L)
        assertThat(time(whole(3, 90_000))).isEqualTo(0L to 0L)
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

    @Test fun `a small file with a million chapters in one comic doesn't fill the memory`() {
        val one = part(16, whole(4, 1))
        val many = ByteArray(one.size * 1_000_000) { one[it % one.size] }
        assertThat(comics(pack(part(1, whole(1, 1) + string(2, "/m/one") + string(3, "One") + many))).single().chapters.size).isEqualTo(20_000)
    }

    @Test fun `a million lists don't fill the memory either`() {
        val file = read(pack(comic("One", more = part(17, ByteArray(1_000_000) { 5 }) + part(17, (0..200_000L).fold(ByteArrayOutputStream()) { all, i -> all.apply { write(number(i)) } }.toByteArray())) + (0..5_000L).fold(ByteArrayOutputStream()) { all, i -> all.apply { write(list("List $i", i)) } }.toByteArray()))
        file as LibraryElsewhere.Comics
        assertThat(file.lists).hasSize(1_000)
        assertThat(file.comics.single().lists).hasSize(1_000)

        // Or each of many comics on each of many lists. A small file is enough for that.
        val on = part(17, (0..999L).fold(ByteArrayOutputStream()) { all, i -> all.apply { write(number(i)) } }.toByteArray())
        val many = ByteArrayOutputStream().also { out -> repeat(3_000) { out.write(comic("Comic $it", more = on)) } }.toByteArray()
        val large = read(pack(many + (0..999L).fold(ByteArray(0)) { all, i -> all + list("List $i", i) })) as LibraryElsewhere.Comics
        assertThat(large.comics).hasSize(3_000)
        assertThat(large.comics.sumOf { it.lists.size }).isEqualTo(200_000)
    }

    /** It says that two gigabytes follow, and has ten bytes. */
    @Test fun `a length that isn't true takes no memory`() {
        val liar = bytes(1 shl 3 or 2) + number(Int.MAX_VALUE.toLong()) + ByteArray(10)
        assertThat(read(comic("One") + liar)).isInstanceOf(LibraryElsewhere.Comics::class.java)
        assertThat(read(comic("One") + bytes(1 shl 3 or 2) + number(-1) + ByteArray(10))).isInstanceOf(LibraryElsewhere.Comics::class.java)
    }

    @Test fun `a file that is broken anywhere never ends the app`() {
        val whole = lantern + comic("Two", more = whole(17, 0) + part(17, number(1) + number(2)) + tracked(2, 3)) + source(1, "A place") + list("Favorites", null) + list("Again", 1)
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

        fun comic(title: String, source: Long = 1, chapters: List<ByteArray> = emptyList(), history: Map<String, Long> = emptyMap(), inLibrary: Boolean = true, more: ByteArray = ByteArray(0)) = part(
            1, whole(1, source) + string(2, "/m/$title") + string(3, title) + string(7, "Action") + string(7, "Mystery") + whole(8, 1) + whole(13, 1_680_000_000_000) +
                chapters.fold(ByteArray(0)) { all, one -> all + one } + more + (if (inLibrary) ByteArray(0) else whole(100, 0)) +
                history.entries.fold(ByteArray(0)) { all, (url, at) -> all + part(104, string(1, url) + whole(2, at) + whole(3, 60_000)) },
        )

        /** The first list and whoever reads at MangaUpdates have the number 0, and that isn't written down. */
        fun list(name: String, place: Long?) = part(2, string(1, name) + (if (place != null) whole(2, place) else ByteArray(0)) + whole(3, 7) + whole(100, 0))
        fun tracked(service: Long, word: Long?) = part(18, whole(1, service) + whole(2, 5) + string(5, "One") + decimal(6, 12f) + (if (word != null) whole(9, word) else ByteArray(0)) + whole(100, 77))
        fun source(id: Long, name: String) = part(101, string(1, name) + whole(2, id))
    }
}
