package io.github.abuctf.yomu

import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

/** Makes a backup file as Mihon does, with as many comics as a test needs. */
class MihonFile {
    private val out = ByteArrayOutputStream()
    private val sites = LinkedHashMap<String, Long>()

    /** The lists in the order that they have there. */
    private val lists = ArrayList<String>()

    /** @param read when each chapter was read last, and [time] for how long altogether. One with a page was only begun, and stopped there. */
    class Item(val name: String, val number: Float?, val read: Long = 0, val page: Long = 0, val time: Long = 0)

    /** What the services say that count what somebody reads: 1 is MyAnimeList and 2 is AniList, and each has its own words. */
    class Tracked(val service: Long, val word: Long)

    /** All the lists, also those that no comic is on. */
    fun lists(vararg names: String) = apply { lists += names }

    fun comic(title: String, site: String, vararg chapters: Item, on: List<String> = emptyList(), tracked: List<Tracked> = emptyList()) = apply {
        val source = sites.getOrPut(site) { 1000L + sites.size }
        fun url(item: Item) = "/c/${item.name}"
        val some = chapters.fold(ByteArray(0)) { all, one ->
            all + part(16, string(1, url(one)) + string(2, one.name) + (if (one.page > 0) whole(6, one.page) else whole(4, 1)) + (one.number?.let { decimal(9, it) } ?: ByteArray(0)))
        }
        val times = chapters.filter { it.read > 0 }.fold(ByteArray(0)) { all, one -> all + part(104, string(1, url(one)) + whole(2, one.read) + (if (one.time > 0) whole(3, one.time) else ByteArray(0))) }
        val more = on.fold(ByteArray(0)) { all, one -> all + whole(17, lists.indexOf(one).toLong()) } + tracked.fold(ByteArray(0)) { all, one -> all + part(18, whole(1, one.service) + string(5, title) + whole(9, one.word)) }
        out.write(part(1, whole(1, source) + string(2, "/m/$title") + string(3, title) + some + more + times))
    }

    fun make(): ByteArray {
        // The place of the first one is 0, and that is never written down.
        for ((i, name) in lists.withIndex()) out.write(part(2, string(1, name) + (if (i > 0) whole(2, i.toLong()) else ByteArray(0))))
        for ((name, id) in sites) out.write(part(101, string(1, name) + whole(2, id)))
        return ByteArrayOutputStream().also { file -> GZIPOutputStream(file).use { it.write(out.toByteArray()) } }.toByteArray()
    }

    private fun number(value: Long): ByteArray {
        val bytes = ByteArrayOutputStream()
        var left = value
        while (left and 0x7F.inv() != 0L) {
            bytes.write((left and 0x7F or 0x80).toInt())
            left = left ushr 7
        }
        bytes.write(left.toInt())
        return bytes.toByteArray()
    }

    private fun whole(field: Int, value: Long) = number(field.toLong() shl 3) + number(value)
    private fun part(field: Int, value: ByteArray) = number(field.toLong() shl 3 or 2) + number(value.size.toLong()) + value
    private fun string(field: Int, value: String) = part(field, value.encodeToByteArray())
    private fun decimal(field: Int, value: Float) = number(field.toLong() shl 3 or 5) + value.toRawBits().let { bits -> ByteArray(4) { (bits shr 8 * it).toByte() } }
}

/** The first so many chapters, all of them read, one each hour. The last one was read at that time. */
fun readUpTo(count: Int, at: Long, time: Long = 0) = Array(count) { i -> MihonFile.Item("Chapter ${i + 1}", i + 1f, at - (count - 1 - i) * 3_600_000L, time = time) }
