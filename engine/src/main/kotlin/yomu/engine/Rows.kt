package yomu.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import yomu.source.ChapterKey
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Where the engine keeps its notes: a plain table of text keys and text values.
 * Both calls may block, and are never made on the thread of the caller.
 */
interface Ledger {
    fun all(): Map<String, String>

    /** All of it or none of it, and on disk when it returns: one transaction, synchronous=FULL. A null value deletes the key. */
    fun write(changes: Map<String, String?>)
}

enum class State {
    /** Asked for, not whole yet. */
    WANTED,

    /** Whole and in the library. */
    READY,

    /** Was in the library, but its folder is gone. Never fetched again without being asked. */
    MISSING,

    /** Being deleted. The next start finishes it if it was cut off. */
    DELETED,
}

/** Who comes first. A chapter somebody has open beats everything else. */
enum class Lane { OPENED, NEXT_UP, BULK }

enum class Flaw {
    /** The source no longer has this page, or has failed to give it for so long that the other new pages of a saved chapter came without it. There is no file. */
    GONE,

    /** The source gives the same broken file every time. The file is kept as it is. */
    DAMAGED,

    /** A whole image that this phone cannot show. */
    CANNOT_SHOW,
}

@Serializable
data class Page(
    /** Null for a page that is [Flaw.GONE]. */
    val file: String?,
    val bytes: Int = 0,
    val sha256: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val name: String? = null,
    val flaw: Flaw? = null,
    /** It came in a file whose own checksum was right, so there is nothing better to be had. */
    val sure: Boolean = false,
)

/** The source's names for the things in a chapter, and the words to show for them. */
@Serializable
data class Label(
    val source: String,
    val series: String,
    val chapter: String,
    val seriesTitle: String = "",
    val chapterTitle: String = "",
    /** Text, because 10.1 and 10.10 are two chapters. */
    val number: String? = null,
) {
    constructor(key: ChapterKey, seriesTitle: String = "", chapterTitle: String = "", number: String? = null) :
        this(key.source, key.series, key.chapter, seriesTitle, chapterTitle, number)

    val key get() = ChapterKey(source, series, chapter)
}

/** Says what a chapter folder holds. The folder is worth nothing without it. */
@Serializable
data class Manifest(val v: Int = 1, val label: Label, val pages: List<Page>)

/** One page of the saved page list. Addresses are left out, because they expire. */
@Serializable
data class Want(val name: String? = null, val bytes: Long? = null, val sha256: String? = null, val width: Int? = null, val height: Int? = null)

/** What has gone wrong with one page so far. */
@Serializable
data class Trouble(
    val tries: Int = 0,
    val cuts: Int = 0,
    val askedAgain: Boolean = false,
    val brokenSha: String? = null,
    val brokenSince: Long = 0,
    /** When the source first said that it does not have this page. */
    val lostSince: Long = 0,
    /** After how many bytes it was cut, if that was the same place each time. Otherwise -1. */
    val cutAt: Long = 0,
    /**
     * When the source first failed to give the page in this place of a longer version, or its list, and the line was not to blame: refused, gone, broken, or cut at the same place each time.
     * Kept until it comes, also when the chapter steps aside, the line is another one, or the source adds pages and gives all of them new names.
     */
    val failsSince: Long = 0,
)

/** A chapter that comes as one CBZ or ZIP file. It is fetched in pieces, or in one go if the server cannot do pieces, and then unpacked. */
@Serializable
data class Packed(
    val size: Long = -1,
    /** The server's mark for this version of the file. Pieces of two versions must not be mixed. */
    val tag: String? = null,
    /** How often the file was another one halfway. After two times it is asked for in one go. */
    val changes: Int = 0,
    /** The file is here and safe on disk. From now on the page list is the list of its pages. */
    val here: Boolean = false,
    /** How often it was fetched and turned out to be damaged. */
    val damaged: Int = 0,
    /** Length and mark of a file that is of no use, so that it is not fetched again only to find that out. */
    val useless: String? = null,
    /** What is wrong with it if it is not damaged. */
    val noUse: Why? = null,
    /** Checksum over all pieces of this file, and of the one before it that was damaged. */
    val sum: String? = null,
    val before: String? = null,
    /** It was too long to come in one go, and is at least this long. Kept when [size] is forgotten, or it would be tried on mobile data every day. */
    val atLeast: Long = 0,
    /** Its pages take more room than there was, and so many bytes had come out by then. */
    val needs: Long = 0,
) {
    val whole get() = changes >= 2
}

@Serializable
data class Row(
    val label: Label,
    val state: State,
    val lane: Lane = Lane.BULK,
    val place: Long = 0,
    /** The user agreed to use mobile data for this one. */
    val onMobile: Boolean = false,
    val list: List<Want> = emptyList(),
    /** Pages that have arrived and passed, waiting in the staging folder. */
    val staged: Map<Int, Page> = emptyMap(),
    /** Pages of a [State.READY] chapter to fetch again. The number behind the last page stands for all the new ones, see [grows]. */
    val fix: Set<Int> = emptySet(),
    /** The source has changed its page list: fetch every page, then replace the saved version in one step. */
    val renew: Boolean = false,
    /** Pages being fetched once more only to see whether a picture that turns up everywhere is a stand-in. */
    val suspect: Map<Int, String> = emptyMap(),
    val packed: Packed? = null,
    val trouble: Map<Int, Trouble> = emptyMap(),
    val asideUntil: Long = 0,
    val asideFor: Long = 0,
    val why: Why? = null,
    val savedOnBoot: Int = -1,
    /** Read back in full once since the phone was restarted. */
    val settled: Boolean = false,
    /** Files of the version before the last repair are still in the folder. */
    val untidy: Boolean = false,
    val pages: Int = 0,
    val bytes: Long = 0,
    val gaps: Int = 0,
    val flawed: Int = 0,
    /** It came inside the app, or so its source said the last time. */
    val inside: Boolean = false,
    /** What its source had promised when this saved chapter was last asked to grow. The same promise isn't believed twice. */
    val grown: String? = null,
) {
    /** Who has to answer for this chapter: its source, or nobody but itself if it came inside the app. Then the queue has a name for it alone, and what happens to one says nothing about the other. */
    val from get() = if (inside) "inside\n${label.source}\n${label.series}\n${label.chapter}" else label.source

    /** A saved chapter with something still to fetch. */
    val busy get() = fix.isNotEmpty() || renew
    /** A saved chapter that is said to have more pages at its source by now. */
    val grows get() = state == State.READY && pages in fix
    val needsWork get() = state == State.WANTED || state == State.READY && busy
}

/** Why a chapter is waiting. */
enum class Why {
    NO_CONNECTION, NEEDS_WIFI, DISK_FULL, DISK_ERROR, SERVER_BUSY, SERVER_NOT_REACHABLE, PAGE_REFUSED, PAGES_GONE, FILE_DAMAGED,
    LINE_TOO_BAD, SIGN_IN, NOT_ALLOWED, SOURCE_MISSING, PAUSED,

    /** The file is whole, and no comic that can be opened: a RAR, 7-Zip or PDF file with another name, or one with a password. */
    NOT_A_CBZ,

    /** Reading ahead has used up the day's mobile data. It goes on the next day. */
    DAILY_LIMIT,
}

@Serializable
data class SourceRow(val blockedUntil: Long = 0, val blockedFor: Long = 0, val why: Why? = null)

/** The folder name of a chapter: safe on every file system, and the same for the same chapter for ever. */
val ChapterKey.id: String get() = sha256("$source\n$series\n$chapter".toByteArray()).take(24)

internal fun sha256(b: ByteArray) = hex(MessageDigest.getInstance("SHA-256").digest(b))

internal fun hex(d: ByteArray): String {
    val hex = "0123456789abcdef"
    return buildString(64) { for (x in d) { append(hex[(x.toInt() shr 4) and 15]); append(hex[x.toInt() and 15]) } }
}

internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

/** The rows in memory, written through to the [Ledger]. Reading rows is safe from any thread; only the engine writes. */
class Book(private val ledger: Ledger) {
    @Volatile var rows: Map<String, Row> = emptyMap(); private set
    var sources: Map<String, SourceRow> = emptyMap(); private set
    private val notes = HashMap<String, String>()
    private val waiting = HashMap<String, String?>()
    private val held = HashSet<String>()

    fun load() {
        val all = ledger.all()
        // A row that cannot be read is dropped: if its chapter is in the library, the manifest brings it back.
        fun <T> pick(prefix: String, read: (String) -> T) = all.filterKeys { it.startsWith(prefix) }
            .mapNotNull { (k, v) -> runCatching { k.removePrefix(prefix) to read(v) }.getOrNull() }.toMap()
        rows = pick(CHAPTER) { json.decodeFromString<Row>(loose(it)) }
        sources = pick(SOURCE) { json.decodeFromString<SourceRow>(it) }
        notes += pick(NOTE) { it }
    }

    fun put(id: String, row: Row) = put(mapOf(id to row))
    fun put(changed: Map<String, Row>) {
        val new = changed.filter { (id, row) -> rows[id] != row }
        if (new.isEmpty()) return
        write(new.entries.associate { (id, row) -> CHAPTER + id to text(row) }); rows = rows + new
    }

    /** Changes a row in memory only. It goes along with the next write. For work that can be done again if it is lost. */
    fun hold(id: String, row: Row) { rows = rows + (id to row); held += id }

    /** Writes what is held, before something is done that cannot be done again. */
    fun release() { if (held.isNotEmpty()) write(emptyMap()) }

    /** Writes what [jot] has put aside, before the app may be stopped for good. */
    fun flush() { if (waiting.isNotEmpty()) write(emptyMap()) }

    fun forget(ids: Collection<String>) { if (ids.isNotEmpty()) { write(ids.associate { CHAPTER + it to null }); rows = rows - ids.toSet() } }

    fun put(source: String, row: SourceRow) {
        if (sources[source] == row) return
        write(mapOf(SOURCE + source to json.encodeToString(row))); sources = sources + (source to row)
    }

    fun note(key: String): String? = notes[key]
    fun note(key: String, value: String) { write(mapOf(NOTE + key to value)); notes[key] = value }

    /** For small things that may be lost: goes along with the next write instead of costing one of its own. */
    fun jot(key: String, value: String) { waiting[NOTE + key] = value; notes[key] = value }

    /** Whatever a database throws, to the engine it is trouble with the disk. */
    private fun write(changes: Map<String, String?>) {
        val late = held.filter { CHAPTER + it !in changes && it in rows }.associate { CHAPTER + it to text(rows.getValue(it)) }
        try { ledger.write(waiting + late + changes) } catch (e: RuntimeException) { throw IOException("the database: ${e.message}", e) }
        waiting.clear(); held.clear()
    }

    /** A chapter of many thousand pages would be longer than what Android can read back from one row, which is 2 MB. */
    private fun text(row: Row): String {
        val plain = json.encodeToString(row); if (plain.length < 1 shl 20) return plain
        val out = ByteArrayOutputStream(); GZIPOutputStream(out).use { it.write(plain.toByteArray()) }
        return PACKED + Base64.getEncoder().encodeToString(out.toByteArray())
    }
    private fun loose(text: String) = if (!text.startsWith(PACKED)) text else GZIPInputStream(Base64.getDecoder().decode(text.removePrefix(PACKED)).inputStream()).use { it.readBytes().decodeToString() }

    private companion object { const val CHAPTER = "c/"; const val SOURCE = "s/"; const val NOTE = "n/"; const val PACKED = "gzip " }
}
