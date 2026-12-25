package io.github.abuctf.yomu.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Android found the library damaged, at [at]. Since then it is as it was at [from], or empty if that is null. With [isBack] it has what the backup file knew as well. */
class Damage(val at: Long, val from: Long?, val isSeen: Boolean, val isBack: Boolean = false)

/**
 * Two copies of the library, from two different days. If Android finds it damaged, it would only begin a new and empty one. So the last
 * copy that is whole takes its place.
 */
class Copies(context: Context, name: String = "yomu.db") {
    private val library = context.getDatabasePath(name)

    // Android doesn't take these along to another phone.
    private val folder = File(context.noBackupFilesDir, "copies of $name")
    private val both = listOf(File(folder, "one"), File(folder, "other"))
    private val note = File(folder, "damaged")

    /** At most once a day, and only with enough room for it. An empty library isn't worth a copy, and must not take the place of one. */
    suspend fun make(db: Db, now: Long, free: Long) = withContext(Dispatchers.IO) {
        if (free < ROOM || db.openHelper.databaseName == null || both.any { it.exists() && day(it.lastModified()) == day(now) } || !db.library().hasSeries()) return@withContext
        folder.mkdirs()
        val new = File(folder, "new")
        for (time in 1..3) {
            // The newest places are in a file beside it until then.
            db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
            // Nobody else can write for as long as this lasts. If somebody was quicker, their words are in the other file again.
            val isAll = db.withTransaction { (File(library.path + "-wal").length() == 0L).also { if (it) library.copyTo(new, overwrite = true) } }
            if (!isAll) continue
            // What was about to go when it was made may have been taken back a moment later.
            if (isWhole(new) && forgetPartings(new) && new.setLastModified(now)) new.takePlaceOf(oldest(now)) else new.delete()
            return@withContext
        }
    }

    /** A free place first. Then one with a time that hasn't come yet: it was made while the clock was ahead, and would count as the newest one until then. */
    private fun oldest(now: Long): File = both.firstOrNull { !it.exists() } ?: both.firstOrNull { it.lastModified() > now } ?: both.minBy { it.lastModified() }

    /**
     * The last copy that is whole takes the place of the library. [letGo] takes the damaged one away, and that is not before the copy is ready.
     * So whenever the app ends in here, the next start finds the damaged one again, or none, and does the same once more.
     */
    fun bringBack(now: Long = System.currentTimeMillis(), letGo: () -> Unit = {}) {
        synchronized(both) {
            folder.mkdirs()
            // First of all, because from now on the backup file has to stay as it is, also when there is no copy.
            say(now, null)
            // One from the time when the clock was ahead can be much older than it says.
            val last = both.filter { it.exists() }.sortedWith(compareBy<File> { it.lastModified() > now }.thenByDescending { it.lastModified() }).firstOrNull(::isWhole)
            val from = last?.lastModified()
            // On a full phone there is no room for a second one, and then the copy itself has to do.
            val back = last?.let { copied(it) ?: it }
            letGo()
            if (back == null) return
            say(now, from)
            // What the damaged one had in the files beside it would be written into this one.
            SQLiteDatabase.deleteDatabase(library)
            if (!back.renameTo(library)) say(now, null)
        }
    }

    /** All of it is on the disk after this, or a power cut could leave half of one. Null if it doesn't fit. */
    private fun copied(copy: File): File? {
        val back = File(folder, "back")
        return try {
            FileOutputStream(back).use { to ->
                copy.inputStream().use { it.copyTo(to) }
                to.fd.sync()
            }
            back
        } catch (_: IOException) {
            back.delete()
            null
        }
    }

    /** At once, so that one of the two is there at every moment. */
    private fun File.takePlaceOf(other: File) {
        Files.move(toPath(), other.toPath(), ATOMIC_MOVE)
    }

    private fun say(at: Long, from: Long?, more: String = "") {
        try {
            File(folder, "said").apply { writeText("$at ${from ?: 0}$more") }.takePlaceOf(note)
        } catch (_: IOException) {
            // Not even this fits. The library comes back all the same.
        }
    }

    /** A power cut can leave the note without its words. That something was damaged is still true. */
    fun damage(): Damage? = try {
        note.takeIf { it.exists() }?.readText()?.split(' ')?.let { said -> Damage(said[0].toLongOrNull() ?: note.lastModified(), said.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 }, isSeen = "seen" in said, isBack = "back" in said) }
    } catch (_: IOException) {
        null
    }

    /** Somebody has read about it. */
    @Synchronized
    fun seen() {
        val now = damage() ?: return
        if (now.isBack) note.delete() else if (!now.isSeen) say(now.at, now.from, " seen")
    }

    /** What the backup file knew is in the library again. Once is enough, or what somebody takes out later would come back every day. */
    @Synchronized
    fun back() {
        val now = damage() ?: return
        if (now.isSeen) note.delete() else if (!now.isBack) say(now.at, now.from, " back")
    }

    private fun isWhole(copy: File) = ask(copy) { db ->
        db.rawQuery("PRAGMA quick_check(1)", null).use { it.moveToFirst() && it.getString(0) == "ok" } && db.rawQuery("SELECT 1 FROM Series LIMIT 1", null).use { it.moveToFirst() }
    }

    private fun forgetPartings(copy: File) = ask(copy) { db ->
        db.delete("Parting", null, null)
        true
    }

    /** Without Android's own way of dealing with a damaged one, which is to delete it. */
    private fun ask(copy: File, what: (SQLiteDatabase) -> Boolean): Boolean = try {
        SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS) { }.use(what)
    } catch (_: SQLiteException) {
        false
    }

    /** Opens the library as always, and only does something else when it is damaged, or when the app ended while a damaged one was replaced. */
    inner class Opener : SupportSQLiteOpenHelper.Factory {
        override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper {
            // Otherwise Android would begin an empty one, and nobody would look at the copies any more. A new phone has none.
            if (!library.exists() && both.any { it.exists() }) bringBack()
            val usual = configuration.callback
            val callback = object : SupportSQLiteOpenHelper.Callback(usual.version) {
                @Volatile private var inUse: SupportSQLiteDatabase? = null
                private var replaced: SupportSQLiteDatabase? = null

                override fun onConfigure(db: SupportSQLiteDatabase) {
                    inUse = db
                    usual.onConfigure(db)
                }

                override fun onCreate(db: SupportSQLiteDatabase) = usual.onCreate(db)
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = usual.onUpgrade(db, oldVersion, newVersion)
                override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = usual.onDowngrade(db, oldVersion, newVersion)
                override fun onOpen(db: SupportSQLiteDatabase) = usual.onOpen(db)

                override fun onCorruption(db: SupportSQLiteDatabase) {
                    synchronized(both) {
                        // Another query has found the same a moment ago. What both have asked is closed by now, and a whole one is in its place, which has to stay.
                        if (!db.isOpen && (db === replaced || inUse?.isOpen == true)) return
                        bringBack { usual.onCorruption(db) }
                        replaced = db
                    }
                }
            }
            val helper = FrameworkSQLiteOpenHelperFactory().create(SupportSQLiteOpenHelper.Configuration.builder(configuration.context).name(configuration.name).callback(callback).noBackupDirectory(configuration.useNoBackupDirectory).allowDataLossOnRecovery(configuration.allowDataLossOnRecovery).build())
            // While a damaged one is replaced there is no file for a moment. Whoever opened the library then would begin an empty one, so they wait for the copy.
            return object : SupportSQLiteOpenHelper by helper {
                override val writableDatabase: SupportSQLiteDatabase get() = synchronized(both) { helper.writableDatabase }
                override val readableDatabase: SupportSQLiteDatabase get() = synchronized(both) { helper.readableDatabase }
            }
        }
    }

    companion object {
        private const val ROOM = 500_000_000L

        internal fun day(at: Long): LocalDate = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
    }
}
