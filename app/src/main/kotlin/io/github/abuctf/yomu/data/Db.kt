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
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import yomu.comic.Shape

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
)

enum class Kind { ZIP, FOLDER }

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
}

@Entity(
    indices = [Index("seriesId", "key", unique = true)],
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
    /** Where it is, as an address that Android gave out. */
    val place: String,
    val bytes: Long = 0,
    val state: State = State.NEW,
    val pages: Int = 0,
    /** See [PageNotes]. Known once the chapter was looked at, so it opens without measuring it again. */
    val notes: String = "",
    val addedAt: Long,
    /** How often a look at it was started and not finished. A damaged picture can end the whole app, and must not do so at every start. */
    @ColumnInfo(defaultValue = "0") val tries: Int = 0,
)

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

/** A folder the user picked. Yomu looks into it again for new chapters. */
@Entity
data class Root(@PrimaryKey val uri: String, val name: String, val addedAt: Long)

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

data class SeriesRow(@Embedded val series: Series, val total: Int, val read: Int, val ready: Int, val flawed: Int, val broken: Int, val unchecked: Int)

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
}

@Dao
interface LibraryDao {
    @Query(
        """
        SELECT s.*, COUNT(c.id) AS total,
            IFNULL(SUM(IFNULL(p.finished, 0)), 0) AS read,
            IFNULL(SUM(c.state = 'READY' AND NOT IFNULL(p.finished, 0)), 0) AS ready,
            IFNULL(SUM(c.state = 'FLAWED' AND NOT IFNULL(p.finished, 0)), 0) AS flawed,
            IFNULL(SUM(c.state IN ('BROKEN', 'GONE') AND NOT IFNULL(p.finished, 0)), 0) AS broken,
            IFNULL(SUM(c.state = 'NEW'), 0) AS unchecked
        FROM Series s
        LEFT JOIN Chapter c ON c.seriesId = s.id
        LEFT JOIN Progress p ON p.seriesKey = s.`key` AND p.chapterKey = c.`key`
        WHERE NOT s.hidden
        GROUP BY s.id
        """,
    )
    fun shelf(): Flow<List<SeriesRow>>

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

    @Query("SELECT * FROM Chapter WHERE seriesId = :seriesId ORDER BY position")
    suspend fun chapters(seriesId: Long): List<Chapter>

    @Query("SELECT * FROM Chapter WHERE id = :id")
    suspend fun chapter(id: Long): Chapter?

    @Query("SELECT * FROM Chapter WHERE place = :place")
    suspend fun chapterAt(place: String): Chapter?

    @Query("SELECT c.id, c.seriesId, s.`key` AS seriesKey, c.place, c.state, c.number, c.fileName, c.bytes, c.kind, s.hidden FROM Chapter c JOIN Series s ON s.id = c.seriesId")
    suspend fun allFiles(): List<KnownFile>

    /**
     * The chapter to look at next: series that were just opened first, and in them the chapters in order.
     *
     * [busy] has to stay short. Up to Android 11 a query can't take more than 999 values.
     */
    @Query(
        """
        SELECT c.* FROM Chapter c JOIN Series s ON s.id = c.seriesId
        WHERE c.state = 'NEW' AND NOT s.hidden AND c.id NOT IN (:busy)
        ORDER BY s.cover = 0 DESC, s.openedAt DESC, s.addedAt DESC, c.position LIMIT 1
        """,
    )
    suspend fun nextUnchecked(busy: List<Long>): Chapter?

    @Query("SELECT COUNT(*) FROM Chapter c JOIN Series s ON s.id = c.seriesId WHERE c.state = 'NEW' AND NOT s.hidden")
    fun uncheckedCount(): Flow<Int>

    @Query("SELECT * FROM Progress WHERE seriesKey = :series AND chapterKey = :chapter")
    suspend fun progress(series: String, chapter: String): Progress?

    @Upsert
    suspend fun save(progress: Progress)

    @Upsert
    suspend fun save(progress: List<Progress>)

    @Query("UPDATE OR REPLACE Progress SET seriesKey = :new WHERE seriesKey = :old")
    suspend fun moveProgress(old: String, new: String)

    @Query("DELETE FROM Progress WHERE seriesKey = :series AND chapterKey IN (:chapters)")
    suspend fun forgetProgress(series: String, chapters: List<String>)

    @Insert
    suspend fun insert(series: Series): Long

    @Update
    suspend fun update(series: Series)

    @Query("UPDATE Series SET openedAt = :at WHERE id = :id")
    suspend fun opened(id: Long, at: Long)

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
    suspend fun checked(id: Long, place: String, bytes: Long, state: State, pages: Int, notes: String)

    /** The same for a file that went away while it was looked at. */
    @Query("UPDATE Chapter SET state = 'GONE', tries = 0 WHERE id = :id AND place = :place AND bytes = :bytes AND state = 'NEW'")
    suspend fun lost(id: Long, place: String, bytes: Long)

    @Query("UPDATE Chapter SET tries = tries + 1 WHERE id = :id")
    suspend fun trying(id: Long)

    @Query("UPDATE Chapter SET state = 'NEW', tries = 0 WHERE id = :id")
    suspend fun checkAgain(id: Long)

    /** Only if the chapter wasn't given another file in the meantime. */
    @Query("UPDATE Chapter SET state = :state WHERE id = :id AND place = :place")
    suspend fun mark(id: Long, place: String, state: State)

    /** All files under this address. */
    @Query("UPDATE Chapter SET state = 'GONE' WHERE substr(place, 1, length(:address)) = :address")
    suspend fun markUnder(address: String)

    @Upsert
    suspend fun save(root: Root)

    @Query("SELECT * FROM Root ORDER BY addedAt")
    suspend fun roots(): List<Root>

    @Query("SELECT * FROM Root ORDER BY addedAt")
    fun rootsFlow(): Flow<List<Root>>

    @Query("DELETE FROM Root WHERE uri = :uri")
    suspend fun forgetRoot(uri: String)
}

@Database(entities = [Series::class, Chapter::class, Progress::class, Root::class], version = 2)
abstract class Db : RoomDatabase() {
    abstract fun library(): LibraryDao

    companion object {
        fun open(context: Context): Db = Room.databaseBuilder(context, Db::class.java, "yomu.db").addMigrations(addTries).build()
        fun inMemory(context: Context): Db = Room.inMemoryDatabaseBuilder(context, Db::class.java).build()

        /** v0.1.4 had the column already, under the old number. */
        private val addTries = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val names = db.query("PRAGMA table_info(Chapter)").use { rows -> List(rows.count) { rows.moveToPosition(it); rows.getString(1) } }
                if ("tries" !in names) db.execSQL("ALTER TABLE Chapter ADD COLUMN tries INTEGER NOT NULL DEFAULT 0")
            }
        }
    }
}
