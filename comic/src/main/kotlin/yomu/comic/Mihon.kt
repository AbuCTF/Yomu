package yomu.comic

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.math.BigDecimal
import java.util.zip.GZIPInputStream

/** A comic in the library of another app. [source] is the name that the app has for where it came from, or null if the file doesn't say. */
data class ComicElsewhere(val title: String, val source: String?, val chapters: List<ChapterElsewhere>)

/**
 * A chapter that somebody has begun there, or [finished]. [page] is the one they stopped at, and the first is 0. [at] is when that was, in
 * milliseconds, or 0 if the file doesn't say.
 */
data class ChapterElsewhere(val name: String, val volume: String?, val number: String?, val finished: Boolean, val page: Int, val at: Long)

/** What is in a file that is taken for a backup of another app. */
sealed interface LibraryElsewhere {
    /** Only what was in the library there. If the file [isWhole], nothing of it is missing. Otherwise it breaks off, and these came before that. */
    class Comics(val comics: List<ComicElsewhere>, val isWhole: Boolean) : LibraryElsewhere
    data object NotOne : LibraryElsewhere
}

/**
 * Reads a backup file of Mihon, of Tachiyomi before it, or of an app that was made from them. It ends in ".tachibk" or ".proto.gz", and is a
 * list in Google's protobuf format, nearly always packed with gzip.
 *
 * The file can be damaged, or be anything else that somebody has picked. Every length in it is only a claim: nothing sets memory aside before
 * that much is really there. One comic after the other is read, and of its chapters only those that were opened are kept.
 */
fun readMihonBackup(from: InputStream): LibraryElsewhere {
    val comics = ArrayList<Pair<ComicElsewhere, Long>>()
    val sources = HashMap<Long, String>()
    var isOne = false
    var hasOthers = false
    var isWhole = true
    try {
        val file = from.buffered()
        file.mark(2)
        val isPacked = file.read() == 0x1F && file.read() == 0x8B
        file.reset()
        val list = Stream(if (isPacked) GZIPInputStream(file, 1 shl 16).buffered() else file)
        while (true) {
            val field = list.next() ?: break
            if (field.number != COMIC && field.number != SOURCE) {
                list.skip(field)
                hasOthers = true
                continue
            }
            val bytes = list.bytes(field)
            try {
                if (field.number == SOURCE) sourceOf(bytes)?.let { (id, name) -> sources[id] = name }
                else comicOf(bytes)?.let { (comic, source) ->
                    isOne = true
                    if (comic != null && comics.size < MOST_COMICS) comics += comic to source
                }
            } catch (_: IOException) {
                // The next one begins where it should, so only this one is lost.
                isWhole = false
            }
        }
    } catch (_: IOException) {
        isWhole = false
    }
    // An empty library still has its lists and its settings. Something else that begins like one ends in the middle of a field.
    if (!isOne && !(isWhole && (hasOthers || sources.isNotEmpty()))) return LibraryElsewhere.NotOne
    return LibraryElsewhere.Comics(comics.map { (comic, source) -> comic.copy(source = sources[source]) }, isWhole)
}

private const val COMIC = 1
private const val SOURCE = 101

/** Nobody has that many. Somebody may have made a file to fill the phone's memory. */
private const val MOST_COMICS = 20_000
private const val MOST_CHAPTERS = 20_000

/** One comic with five thousand chapters has about a megabyte. */
private const val MOST_BYTES = 32 shl 20

/** Null if it isn't one. Without a comic it is one that only was looked at there, and never in the library. */
private fun comicOf(bytes: ByteArray): Pair<ComicElsewhere?, Long>? {
    var source = 0L
    var url = ""
    var title = ""
    // It is only written down when it isn't so.
    var isInLibrary = true
    val chapters = ArrayList<Read>()
    val readAt = HashMap<String, Long>()
    Fields(bytes).forEach { field ->
        when (field.number) {
            1 -> source = field.whole
            2 -> url = field.text()
            3 -> title = field.text().trim()
            16 -> if (chapters.size < MOST_CHAPTERS) chapterOf(field.fields())?.let(chapters::add)
            100 -> isInLibrary = field.whole != 0L
            104 -> if (readAt.size < MOST_CHAPTERS) timeOf(field.fields())?.let { (chapter, at) -> readAt[chapter] = maxOf(at, readAt[chapter] ?: 0) }
        }
    }
    if (url.isEmpty() || title.isEmpty()) return null
    if (!isInLibrary) return null to source
    return ComicElsewhere(title.take(500), null, chapters.map { it.chapter.copy(at = readAt[it.url] ?: 0) }) to source
}

private class Read(val url: String, val chapter: ChapterElsewhere)

/** Null for one that nobody has opened. */
private fun chapterOf(fields: Fields): Read? {
    var url = ""
    var name = ""
    var finished = false
    var page = 0L
    var number: Float? = null
    fields.forEach { field ->
        when (field.number) {
            1 -> url = field.text()
            2 -> name = field.text().trim()
            4 -> finished = field.whole != 0L
            6 -> page = field.whole
            9 -> number = field.float
        }
    }
    if (!finished && page <= 0) return null
    val read = readChapterName(name)
    return Read(url, ChapterElsewhere(name.take(500), read.volume, numberOf(read.number, number), finished, page.coerceIn(0, 100_000).toInt(), 0))
}

/** The app keeps the number apart from the name, but only as a decimal, and for that 10.10 is the same as 10.1. So where both mean the same, it is as in the [name]. Below 0 it hasn't found one. */
private fun numberOf(name: String?, number: Float?): String? {
    if (number == null || !number.isFinite() || number < 0) return name
    if (name?.toFloatOrNull() == number) return name
    return BigDecimal(number.toString()).stripTrailingZeros().toPlainString().takeIf { it.length < 12 }
}

private fun timeOf(fields: Fields): Pair<String, Long>? {
    var url = ""
    var at = 0L
    fields.forEach { field ->
        when (field.number) {
            1 -> url = field.text()
            2 -> at = field.whole
        }
    }
    return if (url.isEmpty() || at <= 0) null else url to at
}

private fun sourceOf(bytes: ByteArray): Pair<Long, String>? {
    var name = ""
    var id = 0L
    Fields(bytes).forEach { field ->
        when (field.number) {
            1 -> name = field.text().trim()
            2 -> id = field.whole
        }
    }
    return if (name.isEmpty()) null else id to name.take(200)
}

/** The start of a field: its number, and in which of four ways its value is written. */
private class Tag(val number: Int, val way: Int)

private const val VARINT = 0
private const val EIGHT_BYTES = 1
private const val COUNTED = 2
private const val FOUR_BYTES = 5

private fun tagOf(value: Long): Tag {
    val way = (value and 7).toInt()
    if (value ushr 3 !in 1..0x1FFFFFFF || way != VARINT && way != EIGHT_BYTES && way != COUNTED && way != FOUR_BYTES) throw IOException("Not a list of fields")
    return Tag((value ushr 3).toInt(), way)
}

/** The outermost list. It can be large, so it is read as it comes. */
private class Stream(private val from: InputStream) {
    /** Null at the end. */
    fun next(): Tag? {
        val first = from.read()
        return if (first < 0) null else tagOf(varint(first))
    }

    private fun byte(): Int = from.read().also { if (it < 0) throw EOFException() }

    private fun varint(first: Int = byte()): Long {
        var value = (first and 0x7F).toLong()
        var next = first
        var shift = 7
        while (next and 0x80 != 0) {
            if (shift > 63) throw IOException("Not a number")
            next = byte()
            value = value or ((next and 0x7F).toLong() shl shift)
            shift += 7
        }
        return value
    }

    fun bytes(tag: Tag): ByteArray {
        if (tag.way != COUNTED) throw IOException("Not a part of its own")
        val count = varint()
        if (count !in 0..MOST_BYTES) throw IOException("Too long")
        var bytes = ByteArray(minOf(count.toInt(), 1 shl 16))
        var at = 0
        while (at < count) {
            if (at == bytes.size) bytes = bytes.copyOf(minOf(count, bytes.size * 2L).toInt())
            val more = from.read(bytes, at, bytes.size - at)
            if (more < 0) throw EOFException()
            at += more
        }
        return bytes
    }

    fun skip(tag: Tag) {
        var left = when (tag.way) {
            VARINT -> 0L.also { varint() }
            EIGHT_BYTES -> 8
            FOUR_BYTES -> 4
            else -> varint()
        }
        if (left < 0) throw IOException("Too long")
        val some = ByteArray(1 shl 13)
        while (left > 0) {
            val more = from.read(some, 0, minOf(left, some.size.toLong()).toInt())
            if (more < 0) throw EOFException()
            left -= more
        }
    }
}

/** The fields of one part, that is in memory already. */
private class Fields(private val bytes: ByteArray, private var at: Int = 0, private val end: Int = bytes.size) {
    var number = 0
        private set

    /** The value of a field that is a whole number, and otherwise 0. */
    var whole = 0L
        private set
    var float: Float? = null
        private set
    private var from = 0
    private var to = 0

    fun text(): String = bytes.decodeToString(from, to)
    fun fields() = Fields(bytes, from, to)

    /** There is only one of it, for all fields. A comic can have many thousand of them. */
    inline fun forEach(use: (Fields) -> Unit) {
        while (next()) use(this)
    }

    fun next(): Boolean {
        if (at >= end) return false
        val tag = tagOf(varint())
        number = tag.number
        whole = 0
        float = null
        from = at
        to = at
        when (tag.way) {
            VARINT -> whole = varint()
            FOUR_BYTES -> float = Float.fromBits((0..3).fold(0) { bits, i -> bits or (bytes[take(4) + i].toInt() and 0xFF shl 8 * i) }).also { at += 4 }
            EIGHT_BYTES -> at = take(8) + 8
            else -> {
                val count = varint()
                if (count !in 0..(end - at)) throw IOException("Longer than what it is in")
                from = at
                at += count.toInt()
                to = at
            }
        }
        return true
    }

    private fun take(count: Int): Int = at.also { if (end - at < count) throw EOFException() }

    private fun varint(): Long {
        var value = 0L
        var shift = 0
        while (true) {
            if (at >= end) throw EOFException()
            if (shift > 63) throw IOException("Not a number")
            val next = bytes[at++].toInt()
            value = value or ((next and 0x7F).toLong() shl shift)
            if (next and 0x80 == 0) return value
            shift += 7
        }
    }
}
