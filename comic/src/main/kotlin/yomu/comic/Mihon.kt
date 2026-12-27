package yomu.comic

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.math.BigDecimal
import java.util.TreeMap
import java.util.zip.GZIPInputStream

/**
 * A comic in the library of another app. [source] is the name that the app has for where it came from, or null if the file doesn't say.
 * It is on these [lists] of somebody's own. [aims] is what they mean to do with it: each service that counts what they read has its own word for that, and they don't have to agree.
 */
data class ComicElsewhere(val title: String, val source: String?, val chapters: List<ChapterElsewhere>, val lists: List<String> = emptyList(), val aims: Set<AimElsewhere> = emptySet())

/**
 * A chapter that somebody has opened there. They have [finished] it, or stopped at a [page], and the first is 0. [at] is when that was, and [time] how
 * long they have read in it altogether. Both are in milliseconds, and 0 if the file doesn't say.
 */
data class ChapterElsewhere(val name: String, val volume: String?, val number: String?, val finished: Boolean, val page: Int, val at: Long, val time: Long = 0) {
    /** Otherwise they have only seen its first page, or marked it as not read later on. Then it is only known when they were in it. */
    val isBegun: Boolean get() = finished || page > 0
}

/** What somebody means to do with a comic. One that they have read to its end, or read again, isn't set aside either, so that is [READING] too. */
enum class AimElsewhere { READING, LATER, PAUSED, DROPPED }

/** What is in a file that is taken for a backup of another app. */
sealed interface LibraryElsewhere {
    /** Only what was in the library there. If the file [isWhole], nothing of it is missing. Otherwise it breaks off, and these came before that. [lists] are all of somebody's own in their order, also those without a comic. Two with the same number are one here, because the file doesn't say which of them a comic is on. */
    class Comics(val comics: List<ComicElsewhere>, val isWhole: Boolean, val lists: List<String> = emptyList()) : LibraryElsewhere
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
    val comics = ArrayList<Kept>()
    val sources = HashMap<Long, String>()
    // A comic only has the numbers of its lists, and what they are called comes after all the comics.
    val lists = TreeMap<Long, String>()
    var onLists = 0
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
            if (field.number != COMIC && field.number != SOURCE) hasOthers = true
            if (field.number != COMIC && field.number != SOURCE && field.number != LIST) {
                list.skip(field)
                continue
            }
            val bytes = list.bytes(field)
            try {
                when (field.number) {
                    SOURCE -> sourceOf(bytes)?.let { (id, name) -> sources[id] = name }
                    LIST -> listOf(bytes)?.let { (id, name) -> if (id in lists || lists.size < MOST_LISTS) lists[id] = lists[id].and(name) }
                    else -> comicOf(bytes)?.let { one ->
                        isOne = true
                        if (one.comic != null && comics.size < MOST_COMICS) {
                            onLists += one.lists.size
                            comics += if (onLists <= MOST_ON_LISTS) one else Kept(one.comic, one.source)
                        }
                    }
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
    return LibraryElsewhere.Comics(comics.mapNotNull { one -> one.comic?.copy(source = sources[one.source], lists = one.lists.sorted().mapNotNull(lists::get)) }, isWhole, lists.values.distinct())
}

private const val COMIC = 1
private const val LIST = 2
private const val SOURCE = 101

/** Nobody has that many. Somebody may have made a file to fill the phone's memory. */
private const val MOST_COMICS = 20_000
private const val MOST_CHAPTERS = 20_000
private const val MOST_LISTS = 1_000

/** So many comics on so many lists, all together. */
private const val MOST_ON_LISTS = 200_000

/** One comic with five thousand chapters has about a megabyte. */
private const val MOST_BYTES = 32 shl 20

/** A [comic] with the numbers that its source and its [lists] have in the file. Without one it is a comic that somebody only looked at there, and that was never in the library. */
private class Kept(val comic: ComicElsewhere?, val source: Long, val lists: Set<Long> = emptySet())

/** Null if it isn't one. */
private fun comicOf(bytes: ByteArray): Kept? {
    var source = 0L
    var url = ""
    var title = ""
    // It is only written down when it isn't so.
    var isInLibrary = true
    val chapters = ArrayList<ChapterElsewhere>()
    val times = HashMap<String, Time>()
    val lists = LinkedHashSet<Long>()
    val aims = LinkedHashSet<AimElsewhere>()
    // They come after the chapters, and one that isn't read now can still be one that somebody was in.
    Fields(bytes).forEach { field -> if (field.number == 104 && times.size < MOST_CHAPTERS) timeOf(field.fields())?.let { (chapter, time) -> times[chapter] = time.with(times[chapter]) } }
    Fields(bytes).forEach { field ->
        when (field.number) {
            1 -> source = field.whole
            2 -> url = field.text()
            3 -> title = field.text().trim()
            16 -> if (chapters.size < MOST_CHAPTERS) chapterOf(field.fields(), times)?.let(chapters::add)
            17 -> field.eachWhole { if (lists.size < MOST_LISTS) lists += it }
            18 -> aimOf(field.fields())?.let(aims::add)
            100 -> isInLibrary = field.whole != 0L
        }
    }
    if (url.isEmpty() || title.isEmpty()) return null
    if (!isInLibrary) return Kept(null, source)
    return Kept(ComicElsewhere(title.take(500), null, chapters, aims = aims), source, lists)
}

/** Null for one that nobody has opened. [times] say when they did, by the addresses of the chapters. */
private fun chapterOf(fields: Fields, times: Map<String, Time>): ChapterElsewhere? {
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
    val time = times[url]
    if (!finished && page <= 0 && time == null) return null
    val read = readChapterName(name)
    return ChapterElsewhere(name.take(500), read.volume, numberOf(read.number, number), finished, page.coerceIn(0, 100_000).toInt(), time?.at ?: 0, time?.time ?: 0)
}

/** The app keeps the number apart from the name, but only as a decimal, and for that 10.10 is the same as 10.1. So where both mean the same, it is as in the [name]. Below 0 it hasn't found one. */
private fun numberOf(name: String?, number: Float?): String? {
    if (number == null || !number.isFinite() || number < 0) return name
    if (name?.toFloatOrNull() == number) return name
    return BigDecimal(number.toString()).stripTrailingZeros().toPlainString().takeIf { it.length < 12 }
}

private class Time(val at: Long, val time: Long) {
    fun with(other: Time?) = if (other == null) this else Time(maxOf(at, other.at), maxOf(time, other.time))
}

private fun timeOf(fields: Fields): Pair<String, Time>? {
    var url = ""
    var at = 0L
    var time = 0L
    fields.forEach { field ->
        when (field.number) {
            1 -> url = field.text()
            2 -> at = field.whole
            3 -> time = field.whole
        }
    }
    return if (url.isEmpty() || at <= 0) null else url to Time(at, time.coerceAtLeast(0))
}

/** The app has no word of its own for what somebody means to do with a comic. It only knows what the services say where they count what they read. Null for one that isn't among these, and for a word that isn't either. */
private fun aimOf(fields: Fields): AimElsewhere? {
    // Whatever is 0 isn't written down.
    var service = 0L
    var word = 0L
    fields.forEach { field ->
        when (field.number) {
            1 -> service = field.whole
            9 -> word = field.whole
        }
    }
    return when (service) {
        MY_ANIME_LIST -> when (word) { 1L, 2L, 7L -> AimElsewhere.READING; 3L -> AimElsewhere.PAUSED; 4L -> AimElsewhere.DROPPED; 6L -> AimElsewhere.LATER; else -> null }
        ANI_LIST, KITSU, SHIKIMORI -> when (word) { 1L, 2L, 6L -> AimElsewhere.READING; 3L -> AimElsewhere.PAUSED; 4L -> AimElsewhere.DROPPED; 5L -> AimElsewhere.LATER; else -> null }
        BANGUMI -> when (word) { 2L, 3L -> AimElsewhere.READING; 4L -> AimElsewhere.PAUSED; 5L -> AimElsewhere.DROPPED; 1L -> AimElsewhere.LATER; else -> null }
        MANGA_UPDATES -> when (word) { 0L, 2L -> AimElsewhere.READING; 3L, 4L -> AimElsewhere.PAUSED; 1L -> AimElsewhere.LATER; else -> null }
        HIKKA -> when (word) { 0L, 1L, 5L -> AimElsewhere.READING; 2L -> AimElsewhere.PAUSED; 3L -> AimElsewhere.DROPPED; 4L -> AimElsewhere.LATER; else -> null }
        MANGA_BAKA -> when (word) { 1L, 2L, 6L -> AimElsewhere.READING; 3L -> AimElsewhere.PAUSED; 4L -> AimElsewhere.DROPPED; 5L, 7L -> AimElsewhere.LATER; else -> null }
        COMICK -> when (word) { 1L, 2L -> AimElsewhere.READING; 3L -> AimElsewhere.PAUSED; 4L -> AimElsewhere.DROPPED; 5L -> AimElsewhere.LATER; else -> null }
        else -> null
    }
}

private const val MY_ANIME_LIST = 1L
private const val ANI_LIST = 2L
private const val KITSU = 3L
private const val SHIKIMORI = 4L
private const val BANGUMI = 5L
private const val MANGA_UPDATES = 7L
private const val HIKKA = 10L
private const val MANGA_BAKA = 11L
private const val COMICK = 12L

/** Older versions have given the same number to two lists. What is on one of them is on both for all that anybody can tell, so it is one with both names. */
private fun String?.and(name: String) = if (this == null) name else if (name in split(", ")) this else "$this, $name".take(200)

private fun listOf(bytes: ByteArray): Pair<Long, String>? {
    var name = ""
    // Where it stands among the others, and that is also the number that its comics have for it. The first one has none in the file.
    var place = 0L
    Fields(bytes).forEach { field ->
        when (field.number) {
            1 -> name = field.text().trim()
            2 -> place = field.whole
        }
    }
    return if (name.isEmpty()) null else place to name.take(200)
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
    private var way = VARINT
    private var from = 0
    private var to = 0

    fun text(): String = bytes.decodeToString(from, to)
    fun fields() = Fields(bytes, from, to)

    /** The format allows several whole numbers in one field, and this app writes a field for each. */
    fun eachWhole(use: (Long) -> Unit) {
        if (way == VARINT) return use(whole)
        // There is nothing in a field of any other kind.
        val some = Fields(bytes, from, to)
        while (some.at < some.end) use(some.varint())
    }

    /** There is only one of it, for all fields. A comic can have many thousand of them. */
    inline fun forEach(use: (Fields) -> Unit) {
        while (next()) use(this)
    }

    fun next(): Boolean {
        if (at >= end) return false
        val tag = tagOf(varint())
        number = tag.number
        way = tag.way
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
