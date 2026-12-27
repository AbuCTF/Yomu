package io.github.abuctf.yomu.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.abuctf.yomu.look.ComicLight
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import yomu.comic.Shape
import yomu.source.Series as SourceSeries
import yomu.sources.ServerKind
import yomu.sources.open.PARTNERS

@Entity(indices = [Index("key", unique = true)])
data class Series(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** The title without its small differences in writing. The same title added again is the same series. */
    val key: String,
    val title: String,
    /** Strip or pages, as the pages look. Null until the first chapter was looked at. */
    val shape: Shape? = null,
    /** What the reader picked instead. */
    val chosenShape: Shape? = null,
    val rightToLeft: Boolean = false,
    /** Goes up when the cover changes, so an old one isn't shown from memory. 0 is no cover yet. */
    val cover: Int = 0,
    /** The chapter that the cover is from, or 0 if the folder has a picture for it. */
    val coverOf: Long? = null,
    val addedAt: Long,
    val openedAt: Long = 0,
    /** Taken out of the library. Its files and what was read of it stay, in case it comes back. */
    val hidden: Boolean = false,
    /** The same for its large picture, see [Chapter.picture]. */
    @ColumnInfo(defaultValue = "0") val scene: Int = 0,
    /** The large picture is the one that the list of free comics has for it: this is the name of that one, see [fileName]. Null if Yomu has cut it out of a chapter. */
    val sceneOf: String? = null,
    /** Two colors taken from its large picture, or from the cover if it has none: what the page of the series is in, and the light on it. Null until one of them was looked at. */
    @Embedded val tones: Tones? = null,
    /** Where the picture of the place that somebody left begins. Null for one from before v0.1.27, which has that place in its middle. */
    @Embedded val spot: Spot? = null,
    /** Somebody was asked whether the chapters before the one they began with were read somewhere else. Once is enough. */
    @ColumnInfo(defaultValue = "0") val earlierAsked: Boolean = false,
) {
    val light: ComicLight get() = tones?.light ?: ComicLight.of(title)
}

/** The four numbers of a [ComicLight]. [rule] says which version of Yomu's rule has made them, so that a better one can do it again. */
data class Tones(val pageHue: Float, val pageStrength: Float, val lightHue: Float, val lightStrength: Float, val rule: Int) {
    val light: ComicLight get() = ComicLight(pageHue, pageStrength, lightHue, lightStrength)
}

/** A place in a chapter: the page at the top of the screen, and which part of it was above that. */
data class Spot(val spotChapter: Long, val spotPage: Int, val spotInPage: Double)

fun ComicLight.tones() = Tones(page, pageStrength, lamp, lampStrength, ComicLight.RULE)

/** The same numbers for a cover that was only looked at, of a series that isn't in the library. [name] is the one of its [fileName]. */
@Entity
data class CoverLight(@PrimaryKey val name: String, @Embedded val tones: Tones)

enum class Kind {
    ZIP, FOLDER,

    /** Downloaded, or to be downloaded, page by page. */
    DOWNLOAD,
}

enum class State {
    /** Not looked at yet. */
    NEW,

    /** Every page is there and whole. */
    READY,

    /** Opens, but some pages are missing or damaged. */
    FLAWED,

    /** Can't be opened. */
    BROKEN,

    /** The file is gone from where it was. */
    GONE,

    /** It can be downloaded, and isn't on this phone. */
    AWAY,
}

@Entity(
    indices = [Index("seriesId", "key", unique = true), Index("place"), Index("seriesId", "state")],
    foreignKeys = [ForeignKey(Series::class, ["id"], ["seriesId"], onDelete = ForeignKey.CASCADE)],
)
data class Chapter(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val seriesId: Long,
    /** Volume and number if it has them, otherwise its name. What was read is kept under this. */
    val key: String,
    val position: Int,
    val volume: String? = null,
    val number: String? = null,
    val title: String? = null,
    val fileName: String,
    val kind: Kind,
    /** Where it is, as an address that Android gave out. For a download it is made of the names its source has for it. */
    val place: String,
    val bytes: Long = 0,
    val state: State = State.NEW,
    val pages: Int = 0,
    /** See [PageNotes]. Known once the chapter was looked at, so it opens without measuring it again. */
    val notes: String = "",
    val addedAt: Long,
    /** How often a look at it was started and not finished. A damaged picture can end the whole app, and must not do so at every start. */
    @ColumnInfo(defaultValue = "0") val tries: Int = 0,
    /** Taken off the phone by hand. So it isn't downloaded again until someone asks for it. */
    @ColumnInfo(defaultValue = "0") val dropped: Boolean = false,
    /** Goes up when its small picture changes. 0 is that nobody has looked for one yet, and -1 that it has none, because no page is good for one or none may be cut. It stays when the chapter is removed. */
    @ColumnInfo(defaultValue = "0") val picture: Int = 0,
    /** For a download: if the last list of its source had it. Null as long as nobody has looked. One that the list doesn't have couldn't come back. */
    val isListed: Boolean? = null,
    /** It would have come by itself, and waits because of the [Aim] of its comic. That says when it comes. 0, or since when it does: [IN_LINE], [AGAIN] or [NEW]. */
    @ColumnInfo(defaultValue = "0") val aside: Int = 0,
) {
    companion object {
        /** It stood in the line when its comic began to stand still. */
        const val IN_LINE = 1

        /** It came out since then, or it waits for others, see [Aim.GATHERS]. */
        const val NEW = 2

        /** It stood in the line as well, but had been read before: somebody wants to read it again. */
        const val AGAIN = 3
    }
}

/** Kept apart from the files, and never deleted with them. */
@Entity(primaryKeys = ["seriesKey", "chapterKey"])
data class Progress(
    val seriesKey: String,
    val chapterKey: String,
    val page: Int = 0,
    val inPage: Double = 0.0,
    val part: Double = 0.0,
    val finished: Boolean = false,
    val at: Long,
)

/** Which chapters of a series are downloaded without asking for each of them. */
enum class Keep { ALL, NEXT, PICKED }

/** What somebody means to do with a comic. It also says what of it is downloaded by itself, and never that anything is taken off the phone. */
enum class Aim {
    READING,

    /** Its new chapters wait for each other, and [GATHER] of them come at once. */
    GATHERS,

    /** Nothing comes before somebody begins with it. From then on it is [READING]. */
    LATER,

    /** Nothing comes until somebody goes on with it. */
    PAUSED,

    /** The same, and nobody has to hear of it any more. Its source is only asked when somebody wants that. */
    DROPPED;

    /** No chapter comes by itself. What somebody asks for still does. */
    val isStill: Boolean get() = this == LATER || this == PAUSED || this == DROPPED
}

/** So many new chapters come at once, see [Aim.GATHERS]. */
const val GATHER = 10

/** Kept apart from the comic for the same reason as [Progress]. A comic without one is being read. */
@Entity
data class Purpose(@PrimaryKey val seriesKey: String, val aim: Aim, val at: Long)

/**
 * That somebody has read in a chapter on one day, and for how long. Kept apart from the files like [Progress], and with the names of that day, because the
 * comic can be gone by the time somebody looks back.
 */
@Entity(primaryKeys = ["day", "seriesKey", "chapterKey"], indices = [Index("seriesKey", "time")])
data class Sitting(
    /** As the calendar had it where they were, counted from 1 January 1970. */
    val day: Long,
    val seriesKey: String,
    val chapterKey: String,
    val title: String,
    /** "Chapter 44" */
    val chapter: String,
    /** In milliseconds. 0 for what was read before Yomu measured it. */
    val time: Long,
    /** When they last read in it on that day. */
    val at: Long,
)

/** A reading list of somebody's own. It says nothing about what is downloaded, and nothing that is on it has to be on this phone. */
@Entity
data class OwnList(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String, val position: Int)

/** That a comic is on a list. By its key as in [Progress], so it is on it again when it comes back into the library. */
@Entity(
    primaryKeys = ["list", "seriesKey"], indices = [Index("seriesKey")],
    foreignKeys = [ForeignKey(OwnList::class, ["id"], ["list"], onDelete = ForeignKey.CASCADE)],
)
data class Listed(val list: Long, val seriesKey: String, val at: Long)

/** How long somebody has read on one day. */
data class DayTime(val day: Long, val time: Long)

/** Whether the library is empty, and if so, whether the places of a backup file wait there for their comics. */
enum class Empty { NO, YES, WAITS }

/** A [Note] that is there once a backup file has brought places. */
internal const val BROUGHT_BACK = "places are back"

/** Where a series can be downloaded from. One that is only in files has none. */
@Entity(
    indices = [Index("source", "series", unique = true)],
    foreignKeys = [ForeignKey(Series::class, ["id"], ["seriesId"], onDelete = ForeignKey.CASCADE)],
)
data class Origin(
    @PrimaryKey val seriesId: Long,
    val source: String,
    /** The name its source has for it. */
    val series: String,
    val sourceName: String,
    val authors: String = "",
    val finished: Boolean? = null,
    /** The line that the license of an open comic asks for. */
    val credit: String? = null,
    val licenseUrl: String? = null,
    val keep: Keep = Keep.ALL,
    /** How many [Keep.NEXT] is about. */
    val ahead: Int = 20,
    val newToo: Boolean = true,
    /** The number that was chosen the last time in "How many chapters?". Null as long as nobody did. */
    val wished: Int? = null,
    /** Makes the next look for new chapters cheap. */
    val marker: String? = null,
    /** When its source answered the last time. */
    val lookedAt: Long = 0,
    /** Null as long as its source wasn't asked for them, as for a comic from before v0.1.50. */
    @Embedded val details: Details? = null,
    /** Somebody wants to hear of new chapters that don't come by themselves. With [newToo] they are told of anyway. */
    val tellNew: Boolean = false,
) {
    /** False if the license allows no changes. Then its cover is shown whole. */
    val mayCrop: Boolean get() = licenseUrl?.contains("-nd/") != true

    /** Whoever reads on gets its next chapters without asking for them. One for later goes on as soon as somebody reads it, and one that is paused or dropped doesn't. */
    fun comesByItself(aim: Aim): Boolean = keep != Keep.PICKED && aim != Aim.PAUSED && aim != Aim.DROPPED

    /** Who made it, or nothing if nobody knows. Up to v0.1.50 a partner site stood in [authors] itself then, and in backup files it still does. */
    val makers: String get() = if (authors == PARTNERS[source]) "" else authors
}

/** What its source says about a comic, for its page. It is kept, so that all of it is there without internet too. [genres] and [otherTitles] have one name in each line. */
data class Details(val artist: String?, val publisher: String?, val status: String?, val description: String?, val genres: String, val otherTitles: String) {
    fun allGenres(): List<String> = genres.split('\n').filter { it.isNotEmpty() }

    fun allTitles(): List<String> = otherTitles.split('\n').filter { it.isNotEmpty() }

    /** The same, and what isn't said any more as it was [before]. A site that was built anew may only have moved it. */
    fun or(before: Details?): Details = if (before == null) this else Details(
        artist ?: before.artist, publisher ?: before.publisher, status ?: before.status, description ?: before.description,
        genres.ifEmpty { before.genres }, otherTitles.ifEmpty { before.otherTitles },
    )
}

/** Of what the source says. Nobody reads a longer text there, and Android can't hand out a row that is far too long. */
fun SourceSeries.details(): Details {
    fun String?.short(most: Int = 200) = this?.trim()?.take(most)?.ifEmpty { null }
    fun List<String>.lines() = mapNotNull { it.replace('\n', ' ').short() }.distinct().take(30).joinToString("\n")
    return Details(artist.short(), publisher.short(), status.short(), description.short(5_000), genres.lines(), card.otherTitles.lines())
}

/** A server the user added. What is needed to sign in is in [secret], sealed with a key that never leaves this phone. */
@Entity
data class Server(
    @PrimaryKey val id: String,
    val kind: ServerKind,
    val name: String,
    /** To tell two servers apart. Not the whole address, because that can hold a key. */
    val host: String,
    val secret: String,
    val addedAt: Long,
)

/** A chapter that is about to go, off the phone or out of the line, and can still be taken back. If the app ends before that is over, it goes at the next start. One that [comesBack] comes again by itself when it is its turn. */
@Entity
data class Parting(@PrimaryKey val chapterId: Long, val comesBack: Boolean)

/** How large a chapter is that isn't here yet, as far as its source has said. */
data class SizeAway(val place: String, val bytes: Long)

/** Comics that are in the library again without their chapters, from a backup file or because Android has moved the apps to a new phone. [ids] don't get any by themselves until somebody asks for one of them. */
class Waiting(val ids: Set<Long>, val why: String?) {
    companion object {
        const val FROM_FILE = "file"
        const val MOVED = "moved"

        /** The same once it was its turn to be shown. It stays until somebody has seen to it. */
        const val MOVED_TOLD = "moved, told"
    }
}

/** What the downloader writes down for itself. */
@Entity
data class Note(@PrimaryKey val key: String, val value: String)

/** A folder the user picked. Yomu looks into it again for new chapters. */
@Entity
data class Root(@PrimaryKey val uri: String, val name: String, val addedAt: Long) {
    /** Whether the file at this address was found by way of this folder. */
    fun holds(place: String): Boolean = place.startsWith("$uri/document/")
}

/** A file that Yomu knows, without what is in it. */
data class KnownFile(
    val id: Long,
    val seriesId: Long,
    val seriesKey: String,
    val place: String,
    val state: State,
    val number: String?,
    val fileName: String,
    val bytes: Long,
    val kind: Kind,
    val hidden: Boolean,
) {
    /** Kept by Yomu itself, because another app only lent it. */
    val isCopy: Boolean get() = place.startsWith("file:")
}

/** A downloaded chapter that takes up room. */
data class Stored(@ColumnInfo(name = "chapterId") val id: Long, val bytes: Long, val finished: Boolean?, @Embedded val series: Series)

/** A downloaded chapter that was read to its end, and what says whether it may go by itself. */
data class ReadHere(val id: Long, val seriesId: Long, val position: Int, val place: String, val bytes: Long, val isListed: Boolean?, val readAt: Long, val source: String, val lookedAt: Long)

data class SeriesRow(
    @Embedded val series: Series, val total: Int, val read: Int, val ready: Int, val flawed: Int, val broken: Int, val unchecked: Int, val away: Int = 0,
    /** Came after the series was last opened, and not with it. */
    val fresh: Int = 0,
    /** See [Origin.mayCrop]. */
    val mayCrop: Boolean = true,
    /** On this phone, read or not. */
    val here: Int = 0,
    /** Those of the [broken] ones whose file isn't there. */
    val gone: Int = 0,
    /** When the last of the [fresh] ones came, or 0. */
    val freshAt: Long = 0,
    val aim: Aim = Aim.READING,
    /** So many wait for each other, see [Aim.GATHERS]. */
    val gathered: Int = 0,
    /** How long somebody has read in it, in milliseconds. */
    val time: Long = 0,
)

/** Those that somebody goes on with. If all of them stand still, these are better than none. */
fun List<SeriesRow>.going(): List<SeriesRow> = filter { !it.aim.isStill }.ifEmpty { this }

data class ChapterRow(
    @Embedded val chapter: Chapter,
    val page: Int?,
    val inPage: Double?,
    val part: Double?,
    val finished: Boolean?,
    val readAt: Long?,
) {
    val isRead: Boolean get() = finished == true
    val isStarted: Boolean get() = !isRead && (part ?: 0.0) > 0.0

    /** It comes once its comic goes on, see [Chapter.aside]. Whoever has read it somewhere else in the meantime doesn't need it any more. */
    val isAside: Boolean get() = chapter.aside != 0 && chapter.state == State.AWAY && (!isRead || chapter.aside == Chapter.AGAIN)
}

/** Of the chapter c in the series s with the progress p and the purpose m. Nobody waits for one of a comic that stands still, and those that gather are told together. */
private const val IS_FRESH = "c.addedAt > s.openedAt AND c.addedAt > s.addedAt + 3600000 AND NOT IFNULL(p.finished, 0) AND IFNULL(m.aim, '') NOT IN ('LATER', 'PAUSED', 'DROPPED') AND NOT (IFNULL(m.aim, '') = 'GATHERS' AND c.aside)"

@Dao
interface LibraryDao {
    @Query(
        """
        SELECT s.*, COUNT(c.id) AS total,
            IFNULL(SUM(IFNULL(p.finished, 0)), 0) AS read,
            IFNULL(SUM(c.state = 'READY' AND NOT IFNULL(p.finished, 0)), 0) AS ready,
            IFNULL(SUM(c.state = 'FLAWED' AND NOT IFNULL(p.finished, 0)), 0) AS flawed,
            IFNULL(SUM(c.state IN ('BROKEN', 'GONE') AND NOT IFNULL(p.finished, 0)), 0) AS broken,
            IFNULL(SUM(c.state = 'NEW'), 0) AS unchecked,
            IFNULL(SUM(c.state = 'AWAY' AND NOT IFNULL(p.finished, 0)), 0) AS away,
            IFNULL(SUM($IS_FRESH), 0) AS fresh,
            NOT EXISTS (SELECT 1 FROM Origin o WHERE o.seriesId = s.id AND o.licenseUrl LIKE '%-nd/%') AS mayCrop,
            IFNULL(SUM(c.state NOT IN ('AWAY', 'GONE')), 0) AS here,
            IFNULL(SUM(c.state = 'GONE' AND NOT IFNULL(p.finished, 0)), 0) AS gone,
            IFNULL(MAX(CASE WHEN $IS_FRESH THEN c.addedAt END), 0) AS freshAt,
            IFNULL(m.aim, 'READING') AS aim,
            IFNULL(SUM(m.aim = 'GATHERS' AND c.aside AND c.state = 'AWAY' AND NOT IFNULL(p.finished, 0)), 0) AS gathered,
            (SELECT IFNULL(SUM(t.time), 0) FROM Sitting t WHERE t.seriesKey = s.`key`) AS time
        FROM Series s
        LEFT JOIN Chapter c ON c.seriesId = s.id
        LEFT JOIN Progress p ON p.seriesKey = s.`key` AND p.chapterKey = c.`key`
        LEFT JOIN Purpose m ON m.seriesKey = s.`key`
        WHERE NOT s.hidden
        GROUP BY s.id
        """,
    )
    fun shelf(): Flow<List<SeriesRow>>

    /**
     * For each series the chapter to go on with, the same one that `List<ChapterRow>.next()` finds. One that is read to its end has none.
     *
     * With a single MIN or MAX in it, SQLite takes the other columns of a group from the row that has it.
     */
    @Query(
        """
        WITH
            some AS (
                SELECT c.id, c.seriesId, c.position, IFNULL(p.finished, 0) AS isRead, NOT IFNULL(p.finished, 0) AND IFNULL(p.part, 0) > 0 AS isStarted, IFNULL(p.at, 0) AS at
                FROM Chapter c JOIN Series s ON s.id = c.seriesId
                LEFT JOIN Progress p ON p.seriesKey = s.`key` AND p.chapterKey = c.`key`
                WHERE NOT s.hidden
            ),
            started AS (SELECT seriesId, id, MAX(at) AS at FROM some WHERE isStarted GROUP BY seriesId),
            lastRead AS (SELECT seriesId, MAX(position) AS position, at FROM some WHERE isRead GROUP BY seriesId),
            after AS (SELECT o.seriesId, o.id, MIN(o.position) FROM some o LEFT JOIN lastRead l ON l.seriesId = o.seriesId WHERE NOT o.isRead AND o.position > IFNULL(l.position, -1) GROUP BY o.seriesId),
            unread AS (SELECT seriesId, id, MIN(position) FROM some WHERE NOT isRead GROUP BY seriesId)
        SELECT c.*, p.page AS page, p.inPage AS inPage, p.part AS part, p.finished AS finished, p.at AS readAt
        FROM unread u
        LEFT JOIN started t ON t.seriesId = u.seriesId
        LEFT JOIN lastRead l ON l.seriesId = u.seriesId
        LEFT JOIN after a ON a.seriesId = u.seriesId
        JOIN Chapter c ON c.id = CASE WHEN t.id IS NOT NULL AND (a.id IS NULL OR t.at >= IFNULL(l.at, 0)) THEN t.id ELSE IFNULL(a.id, u.id) END
        JOIN Series s ON s.id = c.seriesId
        LEFT JOIN Progress p ON p.seriesKey = s.`key` AND p.chapterKey = c.`key`
        """,
    )
    fun nexts(): Flow<List<ChapterRow>>

    @Query("SELECT EXISTS (SELECT 1 FROM Series WHERE NOT hidden)")
    suspend fun hasSeries(): Boolean

    /** Whether nothing is in the library, and a backup file has brought places in comics that aren't on this phone. */
    @Query(
        """
        SELECT CASE WHEN EXISTS (SELECT 1 FROM Series WHERE NOT hidden) THEN 'NO'
            WHEN EXISTS (SELECT 1 FROM Note WHERE `key` = '$BROUGHT_BACK')
                AND EXISTS (SELECT 1 FROM Progress p WHERE NOT EXISTS (SELECT 1 FROM Series s WHERE s.`key` = p.seriesKey)) THEN 'WAITS'
            ELSE 'YES' END
        """,
    )
    fun placesWait(): Flow<Empty>

    /** Also of those that were taken out. */
    @Query("SELECT `key` FROM Series")
    suspend fun allKeys(): List<String>

    @Query("SELECT * FROM Series WHERE id = :id")
    fun seriesFlow(id: Long): Flow<Series?>

    @Query("SELECT * FROM Series WHERE id = :id")
    suspend fun series(id: Long): Series?

    @Query("SELECT * FROM Series WHERE `key` = :key")
    suspend fun seriesByKey(key: String): Series?

    @Query(
        """
        SELECT c.*, p.page AS page, p.inPage AS inPage, p.part AS part, p.finished AS finished, p.at AS readAt
        FROM Chapter c JOIN Series s ON s.id = c.seriesId
        LEFT JOIN Progress p ON p.seriesKey = s.`key` AND p.chapterKey = c.`key`
        WHERE c.seriesId = :seriesId ORDER BY c.position
        """,
    )
    fun chapterRows(seriesId: Long): Flow<List<ChapterRow>>

    @Query(
        """
        SELECT c.* FROM Chapter c JOIN Series s ON s.id = c.seriesId
        LEFT JOIN Progress p ON p.seriesKey = s.`key` AND p.chapterKey = c.`key`
        WHERE c.seriesId = :seriesId AND c.state = 'READY' AND NOT IFNULL(p.finished, 0) ORDER BY c.position LIMIT 1
        """,
    )
    fun firstReady(seriesId: Long): Flow<Chapter?>

    @Query("SELECT * FROM Chapter WHERE seriesId = :seriesId ORDER BY position")
    suspend fun chapters(seriesId: Long): List<Chapter>

    @Query("SELECT * FROM Chapter WHERE id = :id")
    suspend fun chapter(id: Long): Chapter?

    @Query("SELECT * FROM Chapter WHERE place = :place")
    suspend fun chapterAt(place: String): Chapter?

    /** Not what Yomu downloaded, because the downloader looks after that. */
    @Query("SELECT c.id, c.seriesId, s.`key` AS seriesKey, c.place, c.state, c.number, c.fileName, c.bytes, c.kind, s.hidden FROM Chapter c JOIN Series s ON s.id = c.seriesId WHERE c.kind != 'DOWNLOAD'")
    suspend fun allFiles(): List<KnownFile>

    /**
     * The chapter to look at next: series that were just opened first, and in them the chapters in order. One without a cover comes
     * before all others, so this is asked anew for each chapter. It finds the series first, which is quick with many thousand chapters too.
     *
     * [busy] has to stay short. Up to Android 11 a query can't take more than 999 values.
     */
    @Query(
        """
        SELECT * FROM Chapter WHERE state = 'NEW' AND id NOT IN (:busy) AND seriesId = (
            SELECT s.id FROM Series s
            WHERE NOT s.hidden AND EXISTS (SELECT 1 FROM Chapter c WHERE c.seriesId = s.id AND c.state = 'NEW' AND c.id NOT IN (:busy))
            ORDER BY s.cover = 0 DESC, s.openedAt DESC, s.addedAt DESC LIMIT 1
        ) ORDER BY position LIMIT 1
        """,
    )
    suspend fun nextUnchecked(busy: List<Long>): Chapter?

    @Query("SELECT COUNT(*) FROM Chapter c JOIN Series s ON s.id = c.seriesId WHERE c.state = 'NEW' AND NOT s.hidden")
    fun uncheckedCount(): Flow<Int>

    @Query("SELECT * FROM Progress")
    suspend fun allProgress(): List<Progress>

    /** When somebody has read last, or 0. */
    @Query("SELECT IFNULL(MAX(at), 0) FROM Progress")
    suspend fun lastRead(): Long

    /** Somebody has read a page of anything. */
    @Query("SELECT EXISTS (SELECT 1 FROM Progress)")
    suspend fun hasRead(): Boolean

    @Query("SELECT * FROM Progress WHERE seriesKey = :series AND chapterKey = :chapter")
    suspend fun progress(series: String, chapter: String): Progress?

    @Query("SELECT * FROM Progress WHERE seriesKey = :series")
    suspend fun progress(series: String): List<Progress>

    @Upsert
    suspend fun save(progress: Progress)

    @Upsert
    suspend fun save(progress: List<Progress>)

    @Query("UPDATE OR REPLACE Progress SET seriesKey = :new WHERE seriesKey = :old")
    suspend fun moveProgress(old: String, new: String)

    @Query("DELETE FROM Progress WHERE seriesKey = :series AND chapterKey IN (:chapters)")
    suspend fun forgetProgress(series: String, chapters: List<String>)

    @Query("SELECT IFNULL((SELECT m.aim FROM Purpose m JOIN Series s ON s.`key` = m.seriesKey WHERE s.id = :id), 'READING')")
    fun aimFlow(id: Long): Flow<Aim>

    @Query("SELECT IFNULL((SELECT m.aim FROM Purpose m JOIN Series s ON s.`key` = m.seriesKey WHERE s.id = :id), 'READING')")
    suspend fun aim(id: Long): Aim

    @Query("INSERT OR REPLACE INTO Purpose (seriesKey, aim, at) SELECT `key`, :aim, :at FROM Series WHERE id = :id")
    suspend fun aim(id: Long, aim: Aim, at: Long)

    @Query("SELECT * FROM Purpose")
    suspend fun purposes(): List<Purpose>

    @Query("SELECT * FROM Purpose WHERE seriesKey = :key")
    suspend fun purpose(key: String): Purpose?

    @Upsert
    suspend fun savePurposes(purposes: List<Purpose>)

    @Query("DELETE FROM Purpose WHERE seriesKey = :key")
    suspend fun forgetPurpose(key: String)

    @Query("UPDATE OR REPLACE Purpose SET seriesKey = :new WHERE seriesKey = :old")
    suspend fun movePurpose(old: String, new: String)

    @Query("UPDATE Sitting SET time = time + :time, at = :at, title = :title, chapter = :name WHERE day = :day AND seriesKey = :series AND chapterKey = :chapter")
    suspend fun sitsOn(day: Long, series: String, chapter: String, title: String, name: String, time: Long, at: Long): Int

    @Upsert
    suspend fun saveSittings(sittings: List<Sitting>)

    @Query("SELECT * FROM Sitting")
    suspend fun allSittings(): List<Sitting>

    /** The last [days] days on which somebody has read. */
    @Query("SELECT * FROM Sitting WHERE day >= IFNULL((SELECT MIN(day) FROM (SELECT DISTINCT day FROM Sitting ORDER BY day DESC LIMIT :days)), 0)")
    fun sittings(days: Int): Flow<List<Sitting>>

    /** Every comic that somebody has read in, also one that has left the library. */
    @Query("SELECT * FROM Series WHERE `key` IN (SELECT seriesKey FROM Sitting)")
    fun satWith(): Flow<List<Series>>

    /** Only days on which Yomu has measured it. */
    @Query("SELECT day, SUM(time) AS time FROM Sitting GROUP BY day HAVING SUM(time) > 0 ORDER BY day")
    fun dayTimes(): Flow<List<DayTime>>

    @Query("SELECT IFNULL(SUM(t.time), 0) FROM Sitting t JOIN Series s ON s.`key` = t.seriesKey WHERE s.id = :id")
    fun timeIn(id: Long): Flow<Long>

    @Query("SELECT * FROM Sitting WHERE day = :day AND seriesKey = :series")
    suspend fun sittingsOf(day: Long, series: String): List<Sitting>

    @Query("SELECT * FROM Sitting WHERE seriesKey = :series")
    suspend fun sittingsOf(series: String): List<Sitting>

    @Query("DELETE FROM Sitting WHERE day = :day AND seriesKey = :series AND chapterKey IN (:chapters)")
    suspend fun forgetSittings(day: Long, series: String, chapters: List<String>)

    @Query("DELETE FROM Sitting")
    suspend fun forgetSittings()

    /** Somebody read for so much less in this chapter on that day, or not at all. */
    @Transaction
    suspend fun satLess(day: Long, series: String, chapter: String, time: Long) {
        forgetSitting(day, series, chapter, most = time)
        shortenSitting(day, series, chapter, time)
    }

    @Query("DELETE FROM Sitting WHERE day = :day AND seriesKey = :series AND chapterKey = :chapter AND time <= :most")
    suspend fun forgetSitting(day: Long, series: String, chapter: String, most: Long)

    @Query("UPDATE Sitting SET time = time - :time WHERE day = :day AND seriesKey = :series AND chapterKey = :chapter")
    suspend fun shortenSitting(day: Long, series: String, chapter: String, time: Long)

    /** If somebody has read under the new name on the same day as well, both times count. */
    @Transaction
    suspend fun moveSittings(old: String, new: String) {
        addSittings(old, new)
        putSittings(old, new)
    }

    @Query("UPDATE Sitting SET time = time + IFNULL((SELECT o.time FROM Sitting o WHERE o.day = Sitting.day AND o.seriesKey = :new AND o.chapterKey = Sitting.chapterKey), 0) WHERE seriesKey = :old")
    suspend fun addSittings(old: String, new: String)

    @Query("UPDATE OR REPLACE Sitting SET seriesKey = :new WHERE seriesKey = :old")
    suspend fun putSittings(old: String, new: String)

    /** The same for one chapter. */
    @Transaction
    suspend fun moveSittings(series: String, chapter: String, newSeries: String, newChapter: String) {
        addSittings(series, chapter, newSeries, newChapter)
        putSittings(series, chapter, newSeries, newChapter)
    }

    @Query("UPDATE Sitting SET time = time + IFNULL((SELECT o.time FROM Sitting o WHERE o.day = Sitting.day AND o.seriesKey = :newSeries AND o.chapterKey = :newChapter), 0) WHERE seriesKey = :series AND chapterKey = :chapter")
    suspend fun addSittings(series: String, chapter: String, newSeries: String, newChapter: String)

    @Query("UPDATE OR REPLACE Sitting SET seriesKey = :newSeries, chapterKey = :newChapter WHERE seriesKey = :series AND chapterKey = :chapter")
    suspend fun putSittings(series: String, chapter: String, newSeries: String, newChapter: String)

    @Query("SELECT * FROM OwnList ORDER BY position, id")
    fun listsFlow(): Flow<List<OwnList>>

    @Query("SELECT * FROM OwnList ORDER BY position, id")
    suspend fun lists(): List<OwnList>

    @Query("SELECT * FROM Listed")
    fun listedFlow(): Flow<List<Listed>>

    @Query("SELECT l.name FROM OwnList l JOIN Listed d ON d.list = l.id WHERE d.seriesKey = :series ORDER BY l.position, l.id")
    suspend fun listsOf(series: String): List<String>

    @Query("SELECT * FROM Listed ORDER BY at, seriesKey")
    suspend fun listed(): List<Listed>

    @Insert
    suspend fun insert(list: OwnList): Long

    @Query("UPDATE OwnList SET name = :name WHERE id = :id")
    suspend fun renameList(id: Long, name: String)

    @Query("UPDATE OwnList SET position = (SELECT MIN(position) FROM OwnList) - 1 WHERE id = :id")
    suspend fun firstList(id: Long)

    /** What is on it goes with it, and nothing else does. */
    @Query("DELETE FROM OwnList WHERE id = :id")
    suspend fun deleteList(id: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun putOn(listed: List<Listed>)

    @Query("DELETE FROM Listed WHERE list = :list AND seriesKey = :series")
    suspend fun takeOff(list: Long, series: String)

    @Query("INSERT OR IGNORE INTO Listed (list, seriesKey, at) SELECT list, :new, at FROM Listed WHERE seriesKey = :old")
    suspend fun alsoListed(old: String, new: String)

    @Query("UPDATE OR REPLACE Listed SET seriesKey = :new WHERE seriesKey = :old")
    suspend fun moveListed(old: String, new: String)

    /** The comics whose new chapters wait for each other. */
    @Query("SELECT s.id FROM Series s JOIN Purpose m ON m.seriesKey = s.`key` WHERE m.aim = 'GATHERS' AND NOT s.hidden")
    suspend fun gathering(): List<Long>

    @Insert
    suspend fun insert(series: Series): Long

    @Update
    suspend fun update(series: Series)

    /** It is the last one from now on, also if the clock was ahead when another one was opened. That one would stay at the top until its time has come. */
    @Transaction
    suspend fun opened(id: Long, at: Long) {
        openedBefore(id, at)
        openedLast(id, at)
        noneIsNew(id)
    }

    /**
     * The others were opened before this one, whatever the clock said then. With a time that hasn't come yet, none of their chapters would be new until then.
     * If most comics were added later than now, it is the clock of this moment that is wrong, and nobody loses the true time because of that. A few of them are from when it was ahead.
     */
    @Query("UPDATE Series SET openedAt = :at - 1 WHERE openedAt >= :at AND id != :id AND (SELECT COUNT(*) FROM Series WHERE addedAt > :at) * 2 <= (SELECT COUNT(*) FROM Series)")
    suspend fun openedBefore(id: Long, at: Long)

    @Query("UPDATE Series SET openedAt = MAX(:at, (SELECT IFNULL(MAX(openedAt), 0) + 1 FROM Series WHERE id != :id)) WHERE id = :id")
    suspend fun openedLast(id: Long, at: Long)

    /** Somebody has read in it at that time, somewhere else. */
    @Query("UPDATE Series SET openedAt = :at WHERE id = :id AND openedAt < :at")
    suspend fun openedOnce(id: Long, at: Long)

    /** Whoever opens a comic has seen all that is in it. A chapter that came while the clock was ahead would be new until that time. */
    @Query("UPDATE Chapter SET addedAt = (SELECT openedAt FROM Series WHERE id = :id) WHERE seriesId = :id AND addedAt > (SELECT openedAt FROM Series WHERE id = :id)")
    suspend fun noneIsNew(id: Long)

    /** Those that somebody has taken out, and whose files are still there. */
    @Query("SELECT * FROM Series WHERE hidden AND EXISTS (SELECT 1 FROM Chapter c WHERE c.seriesId = Series.id AND c.kind != 'DOWNLOAD' AND c.state != 'GONE') ORDER BY title COLLATE NOCASE")
    fun takenOut(): Flow<List<Series>>

    @Query("UPDATE Series SET hidden = :hidden WHERE id = :id")
    suspend fun hide(id: Long, hidden: Boolean)

    @Query("UPDATE Series SET chosenShape = :shape WHERE id = :id")
    suspend fun chooseShape(id: Long, shape: Shape)

    @Query("UPDATE Series SET rightToLeft = :rightToLeft WHERE id = :id")
    suspend fun chooseDirection(id: Long, rightToLeft: Boolean)

    /** Only the first guess counts, whether it comes from the check or from the reader. */
    @Query("UPDATE Series SET shape = :shape, rightToLeft = rightToLeft OR :rightToLeft WHERE id = :id AND shape IS NULL")
    suspend fun guessShape(id: Long, shape: Shape, rightToLeft: Boolean)

    @Query("UPDATE Series SET `key` = :key, title = :title WHERE id = :id")
    suspend fun rename(id: Long, key: String, title: String)

    @Query("UPDATE Series SET cover = cover + 1, coverOf = :of WHERE id = :id")
    suspend fun coverChanged(id: Long, of: Long)

    /** There is none any more, and the next one that turns up is the right one. */
    @Query("UPDATE Series SET cover = cover + 1, coverOf = NULL WHERE id = :id")
    suspend fun forgetCover(id: Long)

    @Query("SELECT id FROM Chapter WHERE seriesId = :seriesId ORDER BY position LIMIT 1")
    suspend fun firstChapter(seriesId: Long): Long?

    @Insert
    suspend fun insert(chapters: List<Chapter>)

    @Query("DELETE FROM Chapter WHERE id = :id")
    suspend fun deleteChapter(id: Long)

    /** What was read of it stays. */
    @Query("DELETE FROM Series WHERE id = :id AND NOT EXISTS (SELECT 1 FROM Chapter WHERE seriesId = :id)")
    suspend fun deleteIfEmpty(id: Long): Int

    @Update
    suspend fun update(chapters: List<Chapter>)

    /** Only if the chapter is still waiting for this, with the same file. */
    @Query("UPDATE Chapter SET state = :state, pages = :pages, notes = :notes, tries = 0 WHERE id = :id AND place = :place AND bytes = :bytes AND state = 'NEW'")
    suspend fun checked(id: Long, place: String, bytes: Long, state: State, pages: Int, notes: String): Int

    /** Somebody has read in a longer version than the one that Yomu has looked at. */
    @Query("UPDATE Chapter SET notes = :notes WHERE id = :id")
    suspend fun notes(id: Long, notes: String)

    /** Counts as one that has just come. */
    @Query("UPDATE Chapter SET addedAt = :now WHERE id = :id")
    suspend fun isNew(id: Long, now: Long)

    /** The same for a file that went away while it was looked at. */
    @Query("UPDATE Chapter SET state = 'GONE', tries = 0 WHERE id = :id AND place = :place AND bytes = :bytes AND state = 'NEW'")
    suspend fun lost(id: Long, place: String, bytes: Long)

    @Query("UPDATE Chapter SET picture = CASE WHEN :found THEN MAX(picture, 0) + 1 ELSE -1 END, tries = 0 WHERE id = :id")
    suspend fun pictureChanged(id: Long, found: Boolean)

    @Query("UPDATE Chapter SET tries = 0 WHERE id = :id AND state != 'NEW'")
    suspend fun forgetTries(id: Long)

    /** Those that nobody has looked for a picture in. The series that was opened last comes first, and in it the chapters in order. */
    @Query(
        """
        SELECT c.id FROM Chapter c JOIN Series s ON s.id = c.seriesId
        WHERE c.picture = 0 AND c.tries < 3 AND c.state IN ('READY', 'FLAWED') AND NOT s.hidden
        ORDER BY s.openedAt DESC, s.addedAt DESC, c.position
        """,
    )
    suspend fun withoutPicture(): List<Long>

    /** After this its pictures are -1 for what may not be cut, or 0 for Yomu to look again. */
    @Query("UPDATE Chapter SET picture = :to WHERE seriesId = :seriesId")
    suspend fun allPictures(seriesId: Long, to: Int)

    @Query("UPDATE Series SET scene = :to, sceneOf = NULL WHERE id = :id")
    suspend fun scene(id: Long, to: Int)

    @Query("UPDATE Series SET spotChapter = :chapter, spotPage = :page, spotInPage = :inPage WHERE id = :id")
    suspend fun spot(id: Long, chapter: Long, page: Int, inPage: Double)

    @Query("UPDATE Series SET earlierAsked = 1 WHERE id = :id")
    suspend fun earlierAsked(id: Long)

    /** Series whose two colors are missing, or come from an older rule, and that have something to take them from. The one that was read last comes first. */
    @Query("SELECT id FROM Series WHERE (cover > 0 OR scene > 0) AND (rule IS NULL OR rule != :rule) ORDER BY openedAt DESC")
    suspend fun withoutTones(rule: Int): List<Long>

    @Query("UPDATE Series SET pageHue = :page, pageStrength = :pageStrength, lightHue = :lamp, lightStrength = :lampStrength, rule = :rule WHERE id = :id")
    suspend fun tones(id: Long, page: Float, pageStrength: Float, lamp: Float, lampStrength: Float, rule: Int)

    @Query("SELECT * FROM CoverLight WHERE name = :name")
    suspend fun coverLight(name: String): CoverLight?

    @Upsert
    suspend fun save(light: CoverLight)

    /** Only the last [most] stay. */
    @Query("DELETE FROM CoverLight WHERE rowid <= (SELECT MAX(rowid) FROM CoverLight) - :most")
    suspend fun forgetCoverLights(most: Int)

    @Query("SELECT id FROM Chapter")
    suspend fun allChapterIds(): List<Long>

    /** Those that are on this phone, or were until their file went away. What somebody may read next comes first. */
    @Query(
        """
        SELECT c.id FROM Chapter c JOIN Series s ON s.id = c.seriesId
        LEFT JOIN Progress p ON p.seriesKey = s.`key` AND p.chapterKey = c.`key`
        WHERE c.state != 'AWAY'
        ORDER BY s.hidden, IFNULL(p.finished, 0), s.openedAt DESC, c.position
        """,
    )
    suspend fun onThisPhone(): List<Long>

    /** The same without those that can't be read right now. */
    @Query(
        """
        SELECT c.id FROM Chapter c JOIN Series s ON s.id = c.seriesId
        LEFT JOIN Progress p ON p.seriesKey = s.`key` AND p.chapterKey = c.`key`
        WHERE c.state IN ('READY', 'FLAWED')
        ORDER BY s.hidden, IFNULL(p.finished, 0), s.openedAt DESC, c.position
        """,
    )
    suspend fun readable(): List<Long>

    @Query("UPDATE Series SET scene = CASE WHEN :found THEN MAX(scene, 0) + 1 ELSE -1 END, sceneOf = :of WHERE id = :id")
    suspend fun sceneChanged(id: Long, found: Boolean, of: String? = null)

    @Query("UPDATE Chapter SET tries = tries + 1 WHERE id = :id")
    suspend fun trying(id: Long)

    @Query("UPDATE Chapter SET state = 'NEW', tries = 0 WHERE id = :id")
    suspend fun checkAgain(id: Long)

    /** Only if the chapter wasn't given another file in the meantime. */
    @Query("UPDATE Chapter SET state = :state WHERE id = :id AND place = :place")
    suspend fun mark(id: Long, place: String, state: State)

    @Upsert
    suspend fun save(root: Root)

    @Query("SELECT * FROM Root ORDER BY addedAt")
    suspend fun roots(): List<Root>

    @Query("SELECT * FROM Root ORDER BY addedAt")
    fun rootsFlow(): Flow<List<Root>>

    @Query("DELETE FROM Root WHERE uri = :uri")
    suspend fun forgetRoot(uri: String)
}

@Dao
interface DownloadDao {
    @Query("SELECT * FROM Origin WHERE seriesId = :seriesId")
    fun originFlow(seriesId: Long): Flow<Origin?>

    @Query("SELECT * FROM Origin WHERE seriesId = :seriesId")
    suspend fun origin(seriesId: Long): Origin?

    /** Those whose license allows no changes, see [Origin.mayCrop]. */
    @Query("SELECT seriesId FROM Origin WHERE licenseUrl LIKE '%-nd/%'")
    suspend fun keptWhole(): List<Long>

    @Query("SELECT * FROM Origin WHERE source = :source AND series = :series")
    suspend fun origin(source: String, series: String): Origin?

    @Query("SELECT o.* FROM Origin o JOIN Series s ON s.id = o.seriesId WHERE NOT s.hidden ORDER BY s.openedAt DESC, s.addedAt DESC")
    suspend fun origins(): List<Origin>

    @Query("SELECT o.* FROM Origin o JOIN Series s ON s.id = o.seriesId WHERE NOT s.hidden")
    fun originsFlow(): Flow<List<Origin>>

    /** Also of those that have left the library. */
    @Query("SELECT * FROM Origin")
    fun allOriginsFlow(): Flow<List<Origin>>

    @Upsert
    suspend fun save(origin: Origin)

    @Query("UPDATE Origin SET artist = :artist, publisher = :publisher, status = :status, description = :description, genres = :genres, otherTitles = :otherTitles WHERE seriesId = :seriesId")
    suspend fun details(seriesId: Long, artist: String?, publisher: String?, status: String?, description: String?, genres: String, otherTitles: String)

    @Query("UPDATE Origin SET keep = :keep, newToo = :newToo WHERE seriesId = :seriesId")
    suspend fun choose(seriesId: Long, keep: Keep, newToo: Boolean)

    @Query("UPDATE Origin SET tellNew = :yes WHERE seriesId = :seriesId")
    suspend fun tellNew(seriesId: Long, yes: Boolean)

    @Query("UPDATE Origin SET ahead = :ahead WHERE seriesId = :seriesId")
    suspend fun ahead(seriesId: Long, ahead: Int)

    @Query("UPDATE Origin SET wished = :wished WHERE seriesId = :seriesId")
    suspend fun wish(seriesId: Long, wished: Int?)

    /** The same if there is none yet. */
    @Query("UPDATE Origin SET wished = :wished WHERE seriesId = :seriesId AND wished IS NULL")
    suspend fun hasChosen(seriesId: Long, wished: Int)

    /** What came with a source, and the source. Files stay. */
    @Query("DELETE FROM Origin WHERE seriesId = :seriesId")
    suspend fun forget(seriesId: Long)

    @Query("DELETE FROM Chapter WHERE seriesId = :seriesId AND kind = 'DOWNLOAD'")
    suspend fun deleteDownloads(seriesId: Long)

    /** So that the next look brings the whole list again. */
    @Query("UPDATE Origin SET marker = NULL WHERE seriesId = :seriesId")
    suspend fun forgetMarker(seriesId: Long)

    /** All that the list of the look [at] this time had was asked for, and with its [marker] the next one can be cheap. Not if somebody else has looked since, or [forgetMarker] came in between. */
    @Query("UPDATE Origin SET marker = :marker WHERE seriesId = :seriesId AND marker = '' AND lookedAt = :at")
    suspend fun hasAsked(seriesId: Long, marker: String?, at: Long)

    @Query("SELECT * FROM Chapter WHERE kind = 'DOWNLOAD'")
    suspend fun chapters(): List<Chapter>

    @Query("SELECT place FROM Chapter WHERE kind = 'DOWNLOAD'")
    suspend fun places(): List<String>

    @Query("SELECT * FROM Chapter WHERE id IN (:ids)")
    suspend fun chapters(ids: List<Long>): List<Chapter>

    @Query("SELECT place, bytes FROM Chapter WHERE kind = 'DOWNLOAD' AND state = 'AWAY' AND bytes > 0")
    fun sizesAway(): Flow<List<SizeAway>>

    @Query("SELECT * FROM Parting")
    suspend fun partings(): List<Parting>

    @Insert
    suspend fun insert(partings: List<Parting>)

    @Query("DELETE FROM Parting")
    suspend fun forgetPartings()

    /** These are about to go now, and no others. */
    @Transaction
    suspend fun part(partings: List<Parting>) {
        forgetPartings()
        insert(partings)
    }

    @Query("SELECT COUNT(*) FROM Chapter WHERE kind = 'DOWNLOAD'")
    fun count(): Flow<Int>

    /** Also those of a series that isn't in the library any more, so that nothing takes up room where nobody sees it. */
    @Query(
        """
        SELECT c.id AS chapterId, c.bytes AS bytes, p.finished AS finished, s.*
        FROM Chapter c JOIN Series s ON s.id = c.seriesId
        LEFT JOIN Progress p ON p.seriesKey = s.`key` AND p.chapterKey = c.`key`
        WHERE c.kind = 'DOWNLOAD' AND c.state != 'AWAY'
        """,
    )
    fun stored(): Flow<List<Stored>>

    @Query(
        """
        SELECT c.id, c.seriesId, c.position, c.place, c.bytes, c.isListed, p.at AS readAt, o.source, o.lookedAt
        FROM Chapter c JOIN Series s ON s.id = c.seriesId JOIN Origin o ON o.seriesId = s.id
        JOIN Progress p ON p.seriesKey = s.`key` AND p.chapterKey = c.`key`
        WHERE c.kind = 'DOWNLOAD' AND c.state = 'READY' AND p.finished
        """,
    )
    suspend fun readHere(): List<ReadHere>

    @Query("SELECT * FROM Chapter WHERE place IN (:places)")
    suspend fun chaptersAt(places: List<String>): List<Chapter>

    /** Every page of it is on the phone. Now Yomu looks at them the same way as at any other file. One that was removed, and is only here to be read, still counts as removed. */
    @Query("UPDATE Chapter SET state = 'NEW', bytes = :bytes, tries = 0 WHERE place = :place AND kind = 'DOWNLOAD'")
    suspend fun arrived(place: String, bytes: Long)

    @Query("UPDATE Chapter SET state = 'AWAY', tries = 0 WHERE place IN (:places) AND kind = 'DOWNLOAD'")
    suspend fun left(places: List<String>)

    /** Or somebody has asked for them. Either way they don't wait for anything any more. */
    @Query("UPDATE Chapter SET dropped = :dropped, aside = 0 WHERE id IN (:ids)")
    suspend fun drop(ids: List<Long>, dropped: Boolean)

    /** See [Chapter.aside]. */
    @Query("UPDATE Chapter SET aside = :aside WHERE id IN (:ids)")
    suspend fun putAside(ids: List<Long>, aside: Int)

    @Query("UPDATE Chapter SET aside = 0 WHERE seriesId = :seriesId AND aside")
    suspend fun noneAside(seriesId: Long)

    @Query("SELECT * FROM Server ORDER BY addedAt")
    fun serversFlow(): Flow<List<Server>>

    @Query("SELECT * FROM Server ORDER BY addedAt")
    suspend fun servers(): List<Server>

    @Upsert
    suspend fun save(server: Server)

    @Query("DELETE FROM Server WHERE id = :id")
    suspend fun forgetServer(id: String)

    /** Without those that are too long: Android can't hand out a row above 2 MB, and one of them would keep all the others back. */
    @Query("SELECT * FROM Note WHERE length(CAST(value AS BLOB)) < 2000000")
    fun notes(): List<Note>

    @Query("SELECT value FROM Note WHERE `key` = :key")
    suspend fun note(key: String): String?

    @Query("SELECT value FROM Note WHERE `key` = :key")
    fun noteFlow(key: String): Flow<String?>

    @Upsert
    fun write(notes: List<Note>)

    @Query("DELETE FROM Note WHERE `key` = :key")
    fun erase(key: String)

    suspend fun waiting(): Set<Long> = note("waiting").ids()

    /** See [Waiting]. [why] is told in the library until somebody has seen to it. */
    @Transaction
    suspend fun wait(ids: Set<Long>, why: String) = write(listOf(Note("waiting", (waiting() + ids).joinToString(",")), Note("waiting why", why)))

    @Transaction
    suspend fun waitNoMore(id: Long) = waiting().let { if (id in it) write(listOf(Note("waiting", (it - id).joinToString(",")))) }

    /** Somebody didn't mean what they did with this one. The others wait for the same reason as before. */
    @Transaction
    suspend fun waitAgain(id: Long) = write(listOf(Note("waiting", (waiting() + id).joinToString(","))))

    /** Null while nothing waits. */
    @Query("SELECT * FROM Note WHERE `key` IN ('waiting', 'waiting why')")
    fun waitingNotes(): Flow<List<Note>>

    fun waitingFlow(): Flow<Waiting?> = waitingNotes().map { notes ->
        val said = notes.associate { it.key to it.value }
        said["waiting"].ids().takeIf { it.isNotEmpty() }?.let { Waiting(it, said["waiting why"]) }
    }

    /** All of it or none of it. */
    @Transaction
    fun change(changes: Map<String, String?>) {
        write(changes.mapNotNull { (key, value) -> value?.let { Note(key, it) } })
        for ((key, value) in changes) if (value == null) erase(key)
    }
}

private fun String?.ids(): Set<Long> = orEmpty().split(',').mapNotNullTo(LinkedHashSet()) { it.toLongOrNull() }

@Database(entities = [Series::class, Chapter::class, Progress::class, Root::class, Origin::class, Server::class, Note::class, CoverLight::class, Parting::class, Purpose::class, Sitting::class, OwnList::class, Listed::class], version = 13)
abstract class Db : RoomDatabase() {
    abstract fun library(): LibraryDao
    abstract fun downloads(): DownloadDao

    companion object {
        fun open(context: Context, name: String = "yomu.db"): Db =
            Room.databaseBuilder(context, Db::class.java, name).addMigrations(addTries, addDownloads, addAhead, addWished, addPictures, addPartings, addStateIndex, addDetails, addPurposes, addSittings, addLists, addTellNew).addCallback(careful).openHelperFactory(Copies(context, name).Opener()).build()

        fun inMemory(context: Context): Db = Room.inMemoryDatabaseBuilder(context, Db::class.java).build()

        /** What the downloader writes down has to be on the disk before it goes on, or a power cut leaves it with half a chapter. */
        private val careful = object : Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) = db.execSQL("PRAGMA synchronous=FULL")
        }

        /** v0.1.4 had the column already, under the old number. */
        private val addTries = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val names = db.query("PRAGMA table_info(Chapter)").use { rows -> List(rows.count) { rows.moveToPosition(it); rows.getString(1) } }
                if ("tries" !in names) db.execSQL("ALTER TABLE Chapter ADD COLUMN tries INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val addDownloads = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Chapter ADD COLUMN dropped INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_Chapter_place ON Chapter (place)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS Origin (seriesId INTEGER NOT NULL, source TEXT NOT NULL, series TEXT NOT NULL, sourceName TEXT NOT NULL, " +
                        "authors TEXT NOT NULL, finished INTEGER, credit TEXT, licenseUrl TEXT, keep TEXT NOT NULL, newToo INTEGER NOT NULL, marker TEXT, lookedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(seriesId), FOREIGN KEY(seriesId) REFERENCES Series(id) ON UPDATE NO ACTION ON DELETE CASCADE)",
                )
                db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_Origin_source_series ON Origin (source, series)")
                db.execSQL("CREATE TABLE IF NOT EXISTS Server (id TEXT NOT NULL, kind TEXT NOT NULL, name TEXT NOT NULL, host TEXT NOT NULL, secret TEXT NOT NULL, addedAt INTEGER NOT NULL, PRIMARY KEY(id))")
                db.execSQL("CREATE TABLE IF NOT EXISTS Note (`key` TEXT NOT NULL, value TEXT NOT NULL, PRIMARY KEY(`key`))")
            }
        }

        private val addAhead = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("ALTER TABLE Origin ADD COLUMN ahead INTEGER NOT NULL DEFAULT 20")
        }

        private val addPictures = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Series ADD COLUMN scene INTEGER NOT NULL DEFAULT 0")
                for (name in listOf("pageHue", "pageStrength", "lightHue", "lightStrength")) db.execSQL("ALTER TABLE Series ADD COLUMN $name REAL")
                db.execSQL("ALTER TABLE Series ADD COLUMN rule INTEGER")
                db.execSQL("ALTER TABLE Chapter ADD COLUMN picture INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val addPartings = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // v0.1.24 had numbers of an older rule, under the same number that the rule has now. So all of them are worked out again.
                db.execSQL("UPDATE Series SET pageHue = NULL, pageStrength = NULL, lightHue = NULL, lightStrength = NULL, rule = NULL")
                db.execSQL("ALTER TABLE Series ADD COLUMN sceneOf TEXT")
                db.execSQL("ALTER TABLE Series ADD COLUMN spotChapter INTEGER")
                db.execSQL("ALTER TABLE Series ADD COLUMN spotPage INTEGER")
                db.execSQL("ALTER TABLE Series ADD COLUMN spotInPage REAL")
                db.execSQL("ALTER TABLE Series ADD COLUMN earlierAsked INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE Chapter ADD COLUMN isListed INTEGER")
                db.execSQL("CREATE TABLE IF NOT EXISTS CoverLight (name TEXT NOT NULL, pageHue REAL NOT NULL, pageStrength REAL NOT NULL, lightHue REAL NOT NULL, lightStrength REAL NOT NULL, rule INTEGER NOT NULL, PRIMARY KEY(name))")
                db.execSQL("CREATE TABLE IF NOT EXISTS Parting (chapterId INTEGER NOT NULL, comesBack INTEGER NOT NULL, PRIMARY KEY(chapterId))")
            }
        }

        /** For the look at a large folder, which asks for the next chapter after each one. */
        private val addStateIndex = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("CREATE INDEX IF NOT EXISTS index_Chapter_seriesId_state ON Chapter (seriesId, state)")
        }

        private val addDetails = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                for (name in listOf("artist", "publisher", "status", "description", "genres", "otherTitles")) db.execSQL("ALTER TABLE Origin ADD COLUMN $name TEXT")
            }
        }

        private val addPurposes = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Chapter ADD COLUMN aside INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS Purpose (seriesKey TEXT NOT NULL, aim TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY(seriesKey))")
            }
        }

        private val addSittings = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS Sitting (day INTEGER NOT NULL, seriesKey TEXT NOT NULL, chapterKey TEXT NOT NULL, title TEXT NOT NULL, chapter TEXT NOT NULL, time INTEGER NOT NULL, at INTEGER NOT NULL, PRIMARY KEY(day, seriesKey, chapterKey))")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_Sitting_seriesKey_time ON Sitting (seriesKey, time)")
                // On which day somebody was last in a chapter is known already, though not for how long. One that they only marked as read has no place in it.
                val known = "SELECT p.seriesKey, p.chapterKey, p.at, s.title, c.number, c.volume, c.title, c.fileName FROM Progress p JOIN Series s ON s.`key` = p.seriesKey JOIN Chapter c ON c.seriesId = s.id AND c.`key` = p.chapterKey WHERE p.at > 0 AND (p.page > 0 OR p.inPage > 0) GROUP BY p.seriesKey, p.chapterKey"
                db.query(known).use { rows ->
                    fun text(column: Int) = if (rows.isNull(column)) null else rows.getString(column)
                    while (rows.moveToNext()) db.execSQL(
                        "INSERT OR IGNORE INTO Sitting (day, seriesKey, chapterKey, title, chapter, time, at) VALUES (?, ?, ?, ?, ?, 0, ?)",
                        arrayOf<Any>(dayOf(rows.getLong(2)), rows.getString(0), rows.getString(1), rows.getString(3), chapterLabel(text(4), text(5), text(6), rows.getString(7)), rows.getLong(2)),
                    )
                }
            }
        }

        private val addLists = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS OwnList (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, name TEXT NOT NULL, position INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS Listed (list INTEGER NOT NULL, seriesKey TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY(list, seriesKey), FOREIGN KEY(list) REFERENCES OwnList(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_Listed_seriesKey ON Listed (seriesKey)")
            }
        }

        private val addTellNew = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) = db.execSQL("ALTER TABLE Origin ADD COLUMN tellNew INTEGER NOT NULL DEFAULT 0")
        }

        private val addWished = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Origin ADD COLUMN wished INTEGER")
                db.execSQL("UPDATE Origin SET wished = CASE keep WHEN 'NEXT' THEN ahead ELSE 10 END")
                // From now on "Get new chapters too" holds for these as well, and nobody has asked them for that.
                db.execSQL("UPDATE Origin SET newToo = 0 WHERE keep = 'PICKED'")
            }
        }
    }
}
